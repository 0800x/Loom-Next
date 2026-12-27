/* SPDX-License-Identifier: GPL-3.0-only */
package org.telegram.loom;

import android.app.Activity;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.session.AccountEnrollment;
import io.loom.next.session.DirectCallCoordinator;
import io.loom.next.session.DirectCallIceInspection;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;

/** Optional real audio-call candidate only. No automatic config discovery,
 * no default external ICE, no native activation until explicit approved review.
 * Host owns genuine VoIPFragment UI and runtime microphone consent. */
final class LoomCallBackend implements LoomCallFacade {
    private final Activity activity;private final DiscoveryVerifier.Verified node;private final String pin;private final AccountEnrollment enrollment;private final Port port;
    private final ExecutorService worker=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"Loom call ICE review");t.setDaemon(true);return t;});
    private final AtomicLong reviewTokens=new AtomicLong(),engineTokens=new AtomicLong();
    private volatile boolean foreground,closed,reconfiguring,approvalValid;private volatile DirectCallCoordinator engine;
    private long reviewToken,approvingToken;private volatile long pendingEngineToken;private DirectCallIceInspection pending;
    private CompletableFuture<Void> draining;
    LoomCallBackend(Activity activity,DiscoveryVerifier.Verified node,String pin,AccountEnrollment enrollment,Port port){
        if(activity==null||node==null||!DiscoveryVerifier.matchesPin(node,pin)||enrollment==null||port==null)throw new IllegalArgumentException("Pinned call context required");
        this.activity=activity;this.node=node;this.pin=pin;this.enrollment=enrollment;this.port=port;
    }
    private void ui(Runnable action){activity.runOnUiThread(()->{if(!closed&&!activity.isFinishing()&&!activity.isDestroyed())try{action.run();}catch(RuntimeException ignored){}});}
    private void run(Runnable task){try{worker.execute(task);}catch(RejectedExecutionException ignored){}}
    private boolean reviewing(long token){synchronized(this){return !closed&&foreground&&reviewToken==token;}}
    private static boolean terminal(DirectCallCoordinator.Phase phase){return phase==DirectCallCoordinator.Phase.IDLE||phase==DirectCallCoordinator.Phase.ENDED||phase==DirectCallCoordinator.Phase.FAILED;}
    private static Snapshot map(DirectCallCoordinator.Snapshot s){return new Snapshot(s.generation,s.revision,s.connectedAtMillis,s.conversationId,s.peerAddress,s.displayName,s.verificationDigits,s.verificationEmoji,
        s.incoming,s.video,s.microphone,s.camera,s.playout,s.microphoneAvailable,s.cameraAvailable,s.playoutAvailable,s.videoAvailable,Phase.valueOf(s.phase.name()),Failure.valueOf(s.failure.name()));}
    private void reviewResult(long token,IceReview review,Failure failure){ui(()->{if(reviewing(token))port.iceReview(token,review,failure);});}
    @Override public long inspectIce(){
        final long token=reviewTokens.incrementAndGet();final DirectCallCoordinator previous;
        synchronized(this){
            // Every review invalidates stale approval buttons. Never replace an active call.
            reviewToken=token;pending=null;
            if(closed||!foreground){reviewResult(token,null,Failure.AUTHORIZATION);return token;}
            previous=engine;if(previous!=null&&!terminal(previous.snapshot().phase)){reviewResult(token,null,Failure.BUSY);return token;}
            reconfiguring=true;approvalValid=false;approvingToken=0;
        }
        // Invalidate prior idle coordinator now so it cannot ring while the user reviews a changed endpoint policy.
        final CompletableFuture<Void> oldDrain=previous==null?CompletableFuture.completedFuture(null):previous.stopAndDrain();
        run(()->{
            try{
                oldDrain.get();if(previous!=null)previous.close();
                synchronized(this){if(engine==previous){engine=null;pendingEngineToken=engineTokens.incrementAndGet();}if(!reviewing(token)&&pending==null)reconfiguring=false;}
                if(!reviewing(token))return;
                DirectCallIceInspection review=DirectCallIceInspection.inspect(node,pin,enrollment);
                synchronized(this){if(!reviewing(token))return;pending=review;reconfiguring=false;}
                reviewResult(token,new IceReview(token,review.nodeId,review.authority,review.urls),Failure.NONE);
            }catch(Exception failure){
                synchronized(this){if(reviewToken==token){pending=null;reconfiguring=false;}}
                reviewResult(token,null,failure instanceof SecurityException?Failure.AUTHORIZATION:Failure.SIGNALING);
            }
        });
        return token;
    }
    @Override public void approveIce(long token,List<String> exactlyDisplayedUrls){
        final DirectCallIceInspection confirmed;
        synchronized(this){
            if(!reviewing(token)||pending==null||exactlyDisplayedUrls==null||!pending.urls.equals(new ArrayList<>(exactlyDisplayedUrls))||engine!=null||reconfiguring){
                ui(()->{if(reviewing(token))port.iceApproval(token,false,Failure.ICE_NOT_APPROVED);});return;
            }
            confirmed=pending;pending=null;reconfiguring=true;approvingToken=token;
        }
        run(()->{
            DirectCallCoordinator created=null;
            try{
                if(!reviewing(token))return;
                long engineToken=engineTokens.incrementAndGet();
                // Audio-only until genuine video surfaces are independently ported and accepted.
                created=new DirectCallCoordinator(activity.getApplicationContext(),node,pin,enrollment,confirmed,false,activity::runOnUiThread,s->{
                    if(closed||!foreground||!approvalValid||pendingEngineToken!=engineToken)return;
                    // A changed operator endpoint set or revoked enrollment
                    // invalidates approval; require fresh explicit review rather
                    // than ring again with stale policy. Deliver actual failure
                    // snapshot first and stop only this matching engine.
                    if(s.phase==DirectCallCoordinator.Phase.FAILED&&(s.failure==DirectCallCoordinator.Failure.ICE_NOT_APPROVED||s.failure==DirectCallCoordinator.Failure.AUTHORIZATION)){
                        DirectCallCoordinator current;
                        synchronized(this){if(pendingEngineToken!=engineToken)return;approvalValid=false;current=engine;}
                        try{if(s.generation<=0||s.peerAddress==null)port.callUnavailable(Failure.valueOf(s.failure.name()));else port.callSnapshot(map(s));}finally{if(current!=null)current.stopAndDrain();}
                    }else if(s.phase==DirectCallCoordinator.Phase.FAILED&&(s.generation<=0||s.peerAddress==null))port.callUnavailable(Failure.valueOf(s.failure.name()));else port.callSnapshot(map(s));
                });
                synchronized(this){
                    if(!reviewing(token)||engine!=null){created.close();return;}
                    pendingEngineToken=engineToken;engine=created;reconfiguring=false;
                    if(!created.foreground()){engine=null;created.close();throw new IllegalStateException("Previous call owner not drained");}
                    approvalValid=true;approvingToken=0;
                }
                ui(()->{if(reviewing(token)&&approved())port.iceApproval(token,true,Failure.NONE);});
            }catch(Exception failure){
                if(created!=null)created.close(); synchronized(this){if(engine==created){engine=null;approvalValid=false;}if(reviewToken==token){reconfiguring=false;approvingToken=0;}}
                ui(()->{if(reviewing(token))port.iceApproval(token,false,Failure.ICE_NOT_APPROVED);});
            }
        });
    }
    @Override public synchronized void cancelIce(long token){
        if(reviewToken==token&&approvingToken!=token&&!approvalValid){reviewToken=reviewTokens.incrementAndGet();pending=null;reconfiguring=false;}
    }
    @Override public boolean approved(){return !closed&&approvalValid&&!reconfiguring&&engine!=null;}
    @Override public Snapshot snapshot(){DirectCallCoordinator d=engine;return d==null?null:map(d.snapshot());}
    @Override public synchronized void foreground(){
        if(closed)return;foreground=true;DirectCallCoordinator d=engine;if(d==null||reconfiguring||!approvalValid)return;
        if(!d.foreground()&&draining!=null){CompletableFuture<Void> prior=draining;prior.whenComplete((v,e)->{if(e==null)ui(()->{synchronized(this){if(!closed&&foreground&&approvalValid&&engine==d&&!reconfiguring)d.foreground();}});});}
    }
    private DirectCallCoordinator usable(){DirectCallCoordinator d=engine;return !closed&&foreground&&approvalValid&&!reconfiguring?d:null;}
    @Override public void startOutgoing(String conversationId,boolean video){DirectCallCoordinator d=usable();if(d==null){ui(()->port.callUnavailable(Failure.ICE_NOT_APPROVED));return;}if(video){ui(()->port.callUnavailable(Failure.UNSUPPORTED_VIDEO));return;}d.startOutgoing(conversationId,false);}
    @Override public void accept(long generation){DirectCallCoordinator d=usable();if(d!=null)d.accept(generation);}
    @Override public void reject(long generation){DirectCallCoordinator d=engine;if(d!=null)d.reject(generation);}
    @Override public void end(long generation){DirectCallCoordinator d=engine;if(d!=null)d.end(generation);}
    @Override public void setMicrophone(long generation,boolean enabled){DirectCallCoordinator d=enabled?usable():engine;if(d!=null)d.setMicrophone(generation,enabled);}
    @Override public void setCamera(long generation,boolean enabled){if(enabled)ui(()->port.callUnavailable(Failure.UNSUPPORTED_VIDEO));else{DirectCallCoordinator d=engine;if(d!=null)d.setCamera(generation,false);}}
    @Override public void setPlayout(long generation,boolean enabled){DirectCallCoordinator d=enabled?usable():engine;if(d!=null)d.setPlayout(generation,enabled);}
    @Override public synchronized CompletableFuture<Void> stopAndDrain(){
        foreground=false;reviewToken=reviewTokens.incrementAndGet();pending=null;approvingToken=0;reconfiguring=false;
        if(draining!=null&&!draining.isDone())return draining;
        DirectCallCoordinator current=engine;CompletableFuture<Void> media=current==null?CompletableFuture.completedFuture(null):current.stopAndDrain();
        CompletableFuture<Void> result=new CompletableFuture<>();draining=result;
        // Drain the review worker too: actual enrollment lease may still be
        // held by signed HTTPS inspection. Never mutate credentials early.
        try{worker.execute(()->{try{media.get();synchronized(this){if(engine!=current&&engine!=null)throw new IllegalStateException("Call owner changed during drain");}result.complete(null);}catch(Exception e){result.completeExceptionally(new IllegalStateException("Call cleanup incomplete"));}});}
        catch(RejectedExecutionException stopped){if(current==null||media.isDone()&&!media.isCompletedExceptionally())result.complete(null);else result.completeExceptionally(new IllegalStateException("Call cleanup incomplete"));}
        return result;
    }
    @Override public synchronized void close(){
        if(closed)return;closed=true;approvalValid=false;stopAndDrain().whenComplete((v,e)->{if(e==null){DirectCallCoordinator d=engine;if(d!=null)d.close();engine=null;worker.shutdownNow();}});
    }
}
