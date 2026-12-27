/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.rtc.DirectRtcPeer;
import livekit.org.webrtc.VideoSink;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Actual foreground-only direct call orchestration. Owns signed Home Node WSS
 * signaling and the native DTLS-SRTP peer. No UI, push, automatic redial, default
 * external ICE, server-side media fallback, persistable SDP or credentials.
 * Original wire authenticates sender ROOT identity via device-proof WSS, not
 * a sender device field or an E2EE signed SDP. Therefore one active verified
 * published device per participant is required in this initial slice, and the
 * actual DTLS verification code is exposed for independent comparison. */
public final class DirectCallCoordinator implements AutoCloseable {
    public enum Phase { IDLE, INCOMING, DIALING, RINGING, CONNECTING, CONNECTED, DISCONNECTED, ENDING, ENDED, FAILED }
    public enum Failure { NONE, UNTRUSTED_PEER, MULTIPLE_DEVICES, ICE_NOT_APPROVED, UNSUPPORTED_VIDEO, SIGNALING, TIMEOUT, NATIVE, NEGOTIATION, MEDIA_PERMISSION, MEDIA, AUTHORIZATION, CLEANUP_INCOMPLETE, DECLINED, BUSY, REMOTE_ENDED }
    public interface Port { void onCallSnapshot(Snapshot snapshot); }
    public static final class Snapshot {
        public final long generation,revision,connectedAtMillis;
        public final String conversationId,peerAddress,displayName,verificationDigits;
        public final List<String> verificationEmoji;
        public final boolean incoming,video,microphone,camera,playout,microphoneAvailable,cameraAvailable,playoutAvailable,videoAvailable;
        public final Phase phase;public final Failure failure;
        private Snapshot(long generation,long revision,String conversationId,String peerAddress,String displayName,
                boolean incoming,boolean video,Phase phase,Failure failure,boolean microphone,boolean camera,
                boolean playout,boolean microphoneAvailable,boolean cameraAvailable,boolean playoutAvailable,
                boolean videoAvailable,long connectedAtMillis,String verificationDigits,List<String> verificationEmoji){
            this.generation=generation;this.revision=revision;this.conversationId=conversationId;this.peerAddress=peerAddress;this.displayName=displayName;
            this.incoming=incoming;this.video=video;this.phase=phase;this.failure=failure;this.microphone=microphone;this.camera=camera;this.playout=playout;
            this.microphoneAvailable=microphoneAvailable;this.cameraAvailable=cameraAvailable;this.playoutAvailable=playoutAvailable;
            this.videoAvailable=videoAvailable;this.connectedAtMillis=connectedAtMillis;this.verificationDigits=verificationDigits;
            this.verificationEmoji=Collections.unmodifiableList(new ArrayList<>(verificationEmoji));
        }
    }
    private static final long RING_TIMEOUT_MS=45000,CONNECT_TIMEOUT_MS=35000,IDLE_POLL_MS=2500,TRUST_INTERVAL_MS=10000;
    private static final int MAX_SIGNALS=1024,MAX_ICE=256;
    private static final long RTC_AUTH_HEARTBEAT_NANOS=TimeUnit.SECONDS.toNanos(45);
    private static final AtomicReference<DirectCallCoordinator> OWNER=new AtomicReference<>();
    private static final AtomicLong CALL_GENERATIONS=new AtomicLong();
    private final Context app;private final DiscoveryVerifier.Verified node;private final String pin;private final AccountEnrollment enrollment;
    private final Port port;private final Executor callback;private final Set<String> approvedIce;private final boolean videoSupported;private final DirectCallIceInspection iceApproval;
    private final ScheduledThreadPoolExecutor worker=new ScheduledThreadPoolExecutor(1,r->{Thread t=new Thread(r,"Loom direct call orchestrator");t.setDaemon(true);return t;});
    private final AtomicBoolean foreground=new AtomicBoolean(),closed=new AtomicBoolean(),draining=new AtomicBoolean();
    private final AtomicLong lifecycle=new AtomicLong();
    private volatile Active active;private volatile Snapshot snapshot;private CompletableFuture<Void> drainInFlight;private long revision,nextIdlePoll;
    private final Set<String> recentlyFinished=new HashSet<>(); // process-only, never restores a live/accepted call
    private static final class PolicyFailure extends IOException {final Failure failure;PolicyFailure(Failure f){super(f.name());failure=f;}}

    /** Approved ICE URLs are exact strings chosen by the user/operator policy.
     * An empty set permits only a Node configuration with zero ICE servers;
     * an unauthorized server is not silently stripped or contacted. */
    public DirectCallCoordinator(Context context,DiscoveryVerifier.Verified node,String confirmedPin,AccountEnrollment enrollment,
            Set<String> approvedIceUrls,boolean videoSupported,Executor callback,Port port){
        this(context,node,confirmedPin,enrollment,approvedIceUrls,null,videoSupported,callback,port);
    }
    /** Genuine app uses the exact inspected and explicitly accepted configuration,
     * scoped to the enrolled device. Isolated native fixture retains Set overload. */
    public DirectCallCoordinator(Context context,DiscoveryVerifier.Verified node,String confirmedPin,AccountEnrollment enrollment,
            DirectCallIceInspection approved,boolean videoSupported,Executor callback,Port port){
        this(context,node,confirmedPin,enrollment,checkedReview(approved,node,confirmedPin),approved,videoSupported,callback,port);
    }
    private static Set<String> checkedReview(DirectCallIceInspection approved,DiscoveryVerifier.Verified node,String pin){
        if(approved==null)throw new SecurityException("Explicit ICE review required");approved.requireNodeAndFresh(node,pin);return approved.approvedUrls();
    }
    private DirectCallCoordinator(Context context,DiscoveryVerifier.Verified node,String confirmedPin,AccountEnrollment enrollment,
            Set<String> approvedIceUrls,DirectCallIceInspection iceApproval,boolean videoSupported,Executor callback,Port port){
        if(context==null||node==null||!DiscoveryVerifier.matchesPin(node,confirmedPin)||enrollment==null||callback==null||port==null||approvedIceUrls==null||approvedIceUrls.size()>256)
            throw new IllegalArgumentException("Missing verified call context");
        this.app=context.getApplicationContext();this.node=node;this.pin=confirmedPin;this.enrollment=enrollment;this.callback=callback;this.port=port;
        Set<String> urls=new HashSet<>();for(String url:approvedIceUrls){if(url==null||url.length()>2048)throw new IllegalArgumentException("Invalid approved ICE endpoint");urls.add(url);}this.approvedIce=Collections.unmodifiableSet(urls);this.iceApproval=iceApproval;this.videoSupported=videoSupported;
        worker.setRemoveOnCancelPolicy(true);snapshot=empty(Phase.IDLE,Failure.NONE);
        worker.scheduleWithFixedDelay(this::tick,0,200,TimeUnit.MILLISECONDS);
    }
    public Snapshot snapshot(){return snapshot;}
    /** Must be called only on actual foreground entry. A previous controller
     * cannot be replaced until its native/media cleanup and lease closed. */
    public synchronized boolean foreground(){
        if(closed.get()||draining.get())return false;
        DirectCallCoordinator existing=OWNER.get();if(existing!=this&&!OWNER.compareAndSet(null,this))return false;
        if(foreground.compareAndSet(false,true))lifecycle.incrementAndGet();
        return true;
    }
    private boolean lifecycleCurrent(long token){return !closed.get()&&foreground.get()&&OWNER.get()==this&&lifecycle.get()==token;}
    private boolean current(Active call){return call!=null&&active==call&&call.live.get()&&lifecycleCurrent(call.lifecycle)&&System.nanoTime()-call.heartbeat<RTC_AUTH_HEARTBEAT_NANOS;}
    private void require(Active call)throws IOException{if(!current(call))throw new PolicyFailure(Failure.AUTHORIZATION);if(call.lease!=null)call.lease.requireCurrent();call.heartbeat=System.nanoTime();}
    private void enqueue(Runnable action){try{worker.execute(action);}catch(java.util.concurrent.RejectedExecutionException ignored){}}
    private void publish(Snapshot value){snapshot=value;try{callback.execute(()->{if(!closed.get()&&snapshot==value)try{port.onCallSnapshot(value);}catch(RuntimeException ignored){}});}catch(RuntimeException ignored){}}
    private Snapshot empty(Phase phase,Failure failure){return new Snapshot(0,++revision,null,null,null,false,false,phase,failure,false,false,false,false,false,false,videoSupported,0,null,Collections.emptyList());}
    private void emit(Active call,Phase phase,Failure failure){
        if(active!=call)return;boolean connected=phase==Phase.CONNECTED&&current(call)&&call.peer!=null&&call.peer.state()==DirectRtcPeer.State.CONNECTED;
        if(phase==Phase.CONNECTED&&!connected)phase=Phase.DISCONNECTED;call.phase=phase;
        boolean microphone=connected&&call.peer.microphoneActive(),camera=connected&&call.peer.cameraActive(),playout=connected&&call.playout;
        CallVerification verify=connected?call.verification:null;
        publish(new Snapshot(call.generation,++revision,call.conversation,call.peerAddress,call.displayName,call.incoming,call.video,phase,failure,
                microphone,camera,playout,connected,connected&&call.video&&videoSupported,connected,videoSupported,connected?call.connectedAt:0,
                verify==null?null:verify.digits,verify==null?Collections.emptyList():verify.emoji));
    }
    private final class Active implements DirectRtcPeer.Authority, DirectRtcPeer.Listener {
        final long generation=CALL_GENERATIONS.incrementAndGet(),lifecycle;final String id,conversation;final boolean incoming,video;
        final AtomicBoolean live=new AtomicBoolean(true),micRequested=new AtomicBoolean(),cameraRequested=new AtomicBoolean();
        final AtomicLong micIntent=new AtomicLong(),cameraIntent=new AtomicLong(),playoutIntent=new AtomicLong();
        final AtomicReference<Failure> requestedEnd=new AtomicReference<>();
        volatile DirectRtcPeer peer;volatile long heartbeat=System.nanoTime();AccountEnrollment.GroupDeviceContext lease;DirectCallSignalApi api;volatile DirectCallSignalApi.Socket socket;DirectCallSignalApi.Binding binding;
        String peerAddress,displayName,peerIdentity,peerPublicKey,peerDevice,peerFingerprint;DirectCallSignalApi.PendingCall pending;
        boolean accepted,localDescriptionSent,remoteAnswer,playout,cleanupUnconfirmed;long sequence,highestRemote=-1,deadline,nextTrust,connectedAt;
        int reconnects;String originalOffer;volatile Phase phase;CallVerification verification;
        final Set<Long> received=new HashSet<>();final List<DirectCallSignalApi.Incoming> queuedRemoteIce=new ArrayList<>();final List<DirectRtcPeer.Candidate> queuedLocalIce=new ArrayList<>();
        Active(long lifecycle,String id,String conversation,boolean incoming,boolean video){this.lifecycle=lifecycle;this.id=id;this.conversation=conversation;this.incoming=incoming;this.video=video;}
        public boolean active(){DirectCallSignalApi.Socket transport=socket;DirectRtcPeer nativePeer=peer;
            return current(this)&&transport!=null&&transport.connected()&&(phase!=Phase.CONNECTED||nativePeer!=null&&nativePeer.state()==DirectRtcPeer.State.CONNECTED);}
        public boolean allowIceEndpoint(String exactUrl){return active()&&approvedIce.contains(exactUrl);}
        public boolean microphoneAllowed(){return active()&&micRequested.get();}
        public boolean cameraAllowed(){return active()&&cameraRequested.get()&&video&&videoSupported;}
        public void onLocalIce(DirectRtcPeer.Candidate c){enqueue(()->{if(!current(this))return;try{if(queuedLocalIce.size()>=MAX_ICE)throw new IOException("ICE capacity");if(localDescriptionSent)sendIce(this,c);else queuedLocalIce.add(c);}catch(Exception e){finish(this,Failure.SIGNALING,true);}});}
        public void onState(DirectRtcPeer.State state){enqueue(()->nativeState(this,state));}
        public void onFailure(DirectRtcPeer.Failure failure){enqueue(()->{if(current(this))finish(this,failure==DirectRtcPeer.Failure.AUTHORIZATION?Failure.AUTHORIZATION:failure==DirectRtcPeer.Failure.MEDIA?Failure.MEDIA:Failure.NATIVE,true);});}
        void invalidate(){live.set(false);micRequested.set(false);cameraRequested.set(false);DirectRtcPeer p=peer;if(p!=null)p.close();}
    }
    private static <T>T await(CompletableFuture<T> task)throws Exception{
        // Transaction lifetime is held until actual native result/cleanup. Do
        // not release enrollment lease after an arbitrary UI timeout while a
        // native peer might still be alive. Host can time out its own waiting
        // and must keep account mutation blocked until stopAndDrain succeeds.
        try{return task.get();}catch(ExecutionException e){Throwable root=e.getCause();if(root instanceof Exception)throw (Exception)root;throw new IOException("Native call operation failed");}
    }
    private void openLease(Active call)throws Exception{
        require(call);call.lease=enrollment.openGroupDeviceContext();require(call);
        AccountEnrollment.DeviceContext d=call.lease.device;if(iceApproval!=null)iceApproval.requireScope(d.session);
        call.api=new DirectCallSignalApi(node,pin,d.session,d.local,d.signingSeed);
    }
    private void resolve(Active call,String expectedAddress)throws Exception{
        require(call);AccountEnrollment.DeviceContext d=call.lease.device;
        try(ChatApi chat=new ChatApi(node,pin,d.session,d.signingSeed)){
            require(call);ChatApi.Peer own=chat.resolvePeer(d.session.address);own.requirePin(d.session.identityId,d.identityPublicKey);
            if(own.devices.size()!=1)throw new PolicyFailure(Failure.MULTIPLE_DEVICES);
            if(!d.local.fingerprint.equals(own.requireDevice(d.session.deviceId).fingerprint))throw new PolicyFailure(Failure.UNTRUSTED_PEER);
            require(call);String address=null;for(ChatApi.Conversation cv:chat.listConversations())if(call.conversation.equals(cv.id)&&"direct".equals(cv.kind))address=cv.peerAddress;
            if(address==null||expectedAddress!=null&&!expectedAddress.equals(address))throw new PolicyFailure(Failure.UNTRUSTED_PEER);
            EncryptedChatStore.ConfirmedIdentityPin confirmed=EncryptedChatStore.confirmedIdentityPin(app,d.session,address);
            if(confirmed==null)throw new PolicyFailure(Failure.UNTRUSTED_PEER);
            require(call);ChatApi.Peer fresh=chat.resolvePeer(address);confirmed.require(fresh);
            if(fresh.devices.size()!=1)throw new PolicyFailure(Failure.MULTIPLE_DEVICES);
            String device=fresh.devices.get(0).deviceId,fingerprint=fresh.devices.get(0).fingerprint;
            if(call.peerAddress!=null&&(!call.peerAddress.equals(address)||!call.peerIdentity.equals(fresh.identityId)||!call.peerPublicKey.equals(fresh.publicKey)||!call.peerDevice.equals(device)||!call.peerFingerprint.equals(fingerprint)))
                throw new PolicyFailure(Failure.UNTRUSTED_PEER);
            call.peerAddress=address;call.displayName=fresh.displayName;call.peerIdentity=fresh.identityId;call.peerPublicKey=fresh.publicKey;call.peerDevice=device;call.peerFingerprint=fingerprint;
            if(call.binding==null){require(call);call.binding=call.api.bind(call.conversation,fresh,confirmed.identityId,confirmed.publicKey);}
        }
        require(call);call.nextTrust=System.currentTimeMillis()+TRUST_INTERVAL_MS;
    }
    private DirectCallSignalApi.RtcConfiguration configuration(Active call)throws Exception{
        require(call);DirectCallSignalApi.RtcConfiguration config=call.api.rtcConfiguration();
        Set<String> actual=new HashSet<>();for(DirectCallSignalApi.IceServer server:config.iceServers)for(String url:server.urls){if(!approvedIce.contains(url))throw new PolicyFailure(Failure.ICE_NOT_APPROVED);actual.add(url);}
        if(iceApproval!=null&&!actual.equals(approvedIce))throw new PolicyFailure(Failure.ICE_NOT_APPROVED);
        require(call);return config;
    }
    private void connect(Active call)throws Exception{require(call);call.socket=call.api.connect();require(call);}
    private void startPeer(Active call,DirectCallSignalApi.RtcConfiguration config)throws Exception{
        require(call);
        try{call.peer=await(DirectRtcPeer.open(app,call.api,call.binding,call.id,call.video,config,call,call));}
        catch(DirectRtcPeer.StartFailure failure){if(!failure.cleanupComplete)call.cleanupUnconfirmed=true;throw new PolicyFailure(Failure.NATIVE);}
        require(call);
    }
    private long nextSequence(Active call)throws IOException{if(call.sequence>=MAX_SIGNALS)throw new IOException("Call sequence bound");return call.sequence++;}
    private void send(Active call,DirectCallSignalApi.Outgoing outgoing)throws Exception{require(call);call.socket.send(call.binding,outgoing);require(call);}
    private void signalControl(Active call,DirectCallSignalApi.Kind kind)throws Exception{send(call,DirectCallSignalApi.Outgoing.control(kind,call.id,nextSequence(call),null,null));}
    private void sendIce(Active call,DirectRtcPeer.Candidate c)throws Exception{send(call,DirectCallSignalApi.Outgoing.ice(call.id,nextSequence(call),c.sdp,c.sdpMid,c.mline));}
    private void localDescription(Active call)throws Exception{call.localDescriptionSent=true;for(DirectRtcPeer.Candidate c:call.queuedLocalIce)sendIce(call,c);call.queuedLocalIce.clear();}
    private DirectCallSignalApi.Media media(Active call){return call.video?DirectCallSignalApi.Media.VIDEO:DirectCallSignalApi.Media.AUDIO;}
    private Failure failure(Exception e,Failure fallback){if(e instanceof PolicyFailure)return ((PolicyFailure)e).failure;if(e instanceof SecurityException)return Failure.UNTRUSTED_PEER;return fallback;}

    public void startOutgoing(String conversationId,boolean video){
        if(conversationId==null||conversationId.isEmpty())return;long token=lifecycle.get();
        enqueue(()->{
            if(!lifecycleCurrent(token)||active!=null)return;
            Active call=new Active(token,DirectCallSignalApi.newCallId(),conversationId,false,video);active=call;call.phase=Phase.DIALING;
            try{
                if(video&&!videoSupported)throw new PolicyFailure(Failure.UNSUPPORTED_VIDEO);
                openLease(call);resolve(call,null);emit(call,Phase.DIALING,Failure.NONE);DirectCallSignalApi.RtcConfiguration config=configuration(call);connect(call);
                startPeer(call,config);DirectRtcPeer.Description offer=await(call.peer.createOffer());require(call);
                if(!offer.offer)throw new PolicyFailure(Failure.NEGOTIATION);call.originalOffer=offer.sdp;
                send(call,DirectCallSignalApi.Outgoing.offer(call.id,nextSequence(call),media(call),offer.sdp));localDescription(call);
                call.deadline=System.currentTimeMillis()+RING_TIMEOUT_MS;emit(call,Phase.DIALING,Failure.NONE);
            }catch(Exception e){finish(call,failure(e,Failure.SIGNALING),true);}
        });
    }
    /** Discover only still-pending original Node offers in foreground. Unknown
     * or changed identities never ring. No RTC/media created during discovery. */
    private void pollIncoming(long token)throws Exception{
        if(!lifecycleCurrent(token)||active!=null)return;
        AccountEnrollment.GroupDeviceContext lease=enrollment.openGroupDeviceContext();DirectCallSignalApi api=null;boolean transferred=false;
        try{
            if(!lifecycleCurrent(token))return;lease.requireCurrent();AccountEnrollment.DeviceContext d=lease.device;if(iceApproval!=null)iceApproval.requireScope(d.session);
            api=new DirectCallSignalApi(node,pin,d.session,d.local,d.signingSeed);
            for(DirectCallSignalApi.PendingCall pending:api.pendingCalls()){
                if(!lifecycleCurrent(token)||recentlyFinished.contains(pending.callId))continue;
                Active call=new Active(token,pending.callId,pending.conversationId,true,pending.media==DirectCallSignalApi.Media.VIDEO);
                if(call.video&&!videoSupported)continue;
                active=call;call.lease=lease;call.api=api;call.pending=pending;call.originalOffer=pending.offerSdp;
                try{
                    resolve(call,pending.callerAddress);call.api.verify(call.binding,pending);if(iceApproval!=null)configuration(call);connect(call);
                    // Server replays pending offer/ICE after WSS connect. Ring
                    // only after independent root/device/conversation admission.
                    verifyPending(call);signalControl(call,DirectCallSignalApi.Kind.RINGING);
                    call.deadline=pending.expiresAtMillis;transferred=true;emit(call,Phase.INCOMING,Failure.NONE);return;
                }catch(Exception e){
                    // No native peer exists, never reflect untrusted incoming
                    // data or attempt an automatic answer; release the lease.
                    transferred=true;finish(call,failure(e,Failure.SIGNALING),false);return;
                }
            }
        }finally{if(!transferred){if(api!=null)api.close();lease.close();}}
    }
    private void verifyPending(Active call)throws Exception{
        require(call);DirectCallSignalApi.PendingCall same=null;
        for(DirectCallSignalApi.PendingCall p:call.api.pendingCalls())if(call.id.equals(p.callId))same=p;
        if(same==null)throw new PolicyFailure(Failure.REMOTE_ENDED);
        call.api.verify(call.binding,same);
        if(same.media!=media(call)||!call.originalOffer.equals(same.offerSdp))throw new PolicyFailure(Failure.UNTRUSTED_PEER);
        call.pending=same;
    }
    public void accept(long generation){enqueue(()->{
        Active call=active;if(!current(call)||call.generation!=generation||call.phase!=Phase.INCOMING||!call.incoming||call.accepted)return;
        try{
            resolve(call,call.peerAddress);verifyPending(call);if(call.socket==null||!call.socket.connected())reconnectPending(call);
            call.accepted=true;emit(call,Phase.CONNECTING,Failure.NONE);DirectCallSignalApi.RtcConfiguration config=configuration(call);
            startPeer(call,config);
            DirectRtcPeer.Description answer=await(call.peer.acceptPending(call.pending));require(call);
            if(answer.offer)throw new PolicyFailure(Failure.NEGOTIATION);
            for(DirectCallSignalApi.Incoming ice:call.queuedRemoteIce)await(call.peer.acceptIce(ice));call.queuedRemoteIce.clear();
            send(call,DirectCallSignalApi.Outgoing.answer(call.id,nextSequence(call),media(call),answer.sdp));localDescription(call);
            call.deadline=System.currentTimeMillis()+CONNECT_TIMEOUT_MS;
        }catch(Exception e){finish(call,failure(e,Failure.NEGOTIATION),true);}
    });}
    private void reconnectPending(Active call)throws Exception{
        // Original server only retains unaccepted pending offer + ICE. Never
        // pretend connected/answered calls can be restored or auto-redial.
        if(!call.incoming||call.accepted||call.reconnects++>=1)throw new PolicyFailure(Failure.SIGNALING);
        verifyPending(call);resolve(call,call.peerAddress);if(call.socket!=null)call.socket.close();connect(call);verifyPending(call);
    }
    public void reject(long generation){terminate(generation,true);}
    public void end(long generation){terminate(generation,false);}
    private void terminate(long generation,boolean reject){
        Active call=active;if(call==null||call.generation!=generation||reject&&(!call.incoming||call.phase!=Phase.INCOMING))return;
        call.requestedEnd.compareAndSet(null,reject?Failure.DECLINED:Failure.NONE);call.invalidate();enqueue(()->{if(active==call)finish(call,reject?Failure.DECLINED:Failure.NONE,true);});
    }
    private void frame(Active call,DirectCallSignalApi.Frame frame)throws Exception{
        require(call);if(frame.rejected!=null){if(call.id.equals(frame.rejected.callId))throw new PolicyFailure(Failure.SIGNALING);return;}
        DirectCallSignalApi.Incoming signal=frame.signal;if(signal==null||!call.id.equals(signal.callId))return; // busy/foreign offer never opens media
        call.api.verify(call.binding,signal,call.id);
        if(call.received.contains(signal.sequence))return;
        if(call.received.size()>=MAX_SIGNALS||signal.sequence<=call.highestRemote)throw new PolicyFailure(Failure.NEGOTIATION);
        call.received.add(signal.sequence);call.highestRemote=signal.sequence;
        switch(signal.kind){
            case OFFER: if(!call.incoming||signal.media!=media(call)||!call.originalOffer.equals(signal.sdp))throw new PolicyFailure(Failure.UNTRUSTED_PEER);break;
            case RINGING: if(!call.incoming&&call.phase==Phase.DIALING)emit(call,Phase.RINGING,Failure.NONE);break;
            case ANSWER:
                if(call.incoming||call.remoteAnswer||call.peer==null||(call.phase!=Phase.DIALING&&call.phase!=Phase.RINGING)||signal.media!=null&&signal.media!=media(call))throw new PolicyFailure(Failure.NEGOTIATION);
                resolve(call,call.peerAddress);call.remoteAnswer=true;emit(call,Phase.CONNECTING,Failure.NONE);
                await(call.peer.acceptAnswer(signal));require(call);call.deadline=System.currentTimeMillis()+CONNECT_TIMEOUT_MS;break;
            case ICE:
                if(call.peer!=null)await(call.peer.acceptIce(signal));
                else {if(!call.incoming||call.queuedRemoteIce.size()>=MAX_ICE)throw new PolicyFailure(Failure.NEGOTIATION);call.queuedRemoteIce.add(signal);}break;
            case REJECT: finish(call,Failure.DECLINED,false);break;
            case BUSY: finish(call,Failure.BUSY,false);break;
            case END: finish(call,Failure.REMOTE_ENDED,false);break;
            case MEDIA: break; // No remote permission toggle or fake video upgrade.
        }
    }
    private void nativeState(Active call,DirectRtcPeer.State state){
        if(!current(call))return;
        try{
            switch(state){
                case CONNECTED:
                    if(call.peer==null||!call.localDescriptionSent||!(call.incoming?call.accepted:call.remoteAnswer))throw new PolicyFailure(Failure.NEGOTIATION);
                    // Verification only after actual native connected signal.
                    CallVerification verification=await(call.peer.verification());require(call);
                    if(verification==null)throw new PolicyFailure(Failure.NEGOTIATION);
                    call.verification=verification;if(call.connectedAt==0)call.connectedAt=System.currentTimeMillis();call.deadline=0;
                    emit(call,Phase.CONNECTED,Failure.NONE);break;
                case CONNECTING: if(call.phase==Phase.CONNECTED||call.phase==Phase.DISCONNECTED)emit(call,Phase.CONNECTING,Failure.NONE);break;
                case DISCONNECTED:
                    // Disable capture immediately and require explicit new call;
                    // no ambiguous media reconnect or auto-redial.
                    emit(call,Phase.DISCONNECTED,Failure.SIGNALING);finish(call,Failure.SIGNALING,true);break;
                case FAILED: case CLOSED: finish(call,Failure.NATIVE,true);break;
                default:break;
            }
        }catch(Exception e){finish(call,failure(e,Failure.NATIVE),true);}
    }
    private void tick(){
        if(!foreground.get()||closed.get()||OWNER.get()!=this)return;
        Active call=active;long now=System.currentTimeMillis();
        try{
            if(call==null){if(now>=nextIdlePoll){nextIdlePoll=now+IDLE_POLL_MS;pollIncoming(lifecycle.get());}return;}
            if(call.cleanupUnconfirmed)return;
            if(!current(call)){finish(call,Failure.AUTHORIZATION,true);return;}
            require(call);
            if(call.deadline!=0&&now>=call.deadline){finish(call,Failure.TIMEOUT,true);return;}
            if(call.socket==null||!call.socket.connected())reconnectPending(call);
            for(int i=0;i<32&&current(call);i++){
                DirectCallSignalApi.Frame frame;
                try{frame=call.socket.poll(0);}catch(IOException disconnected){if(call.incoming&&!call.accepted&&!call.socket.connected()){reconnectPending(call);break;}throw disconnected;}
                if(frame==null)break;frame(call,frame);
            }
            if(!current(call))return;
            if(now>=call.nextTrust){resolve(call,call.peerAddress);if(call.incoming&&!call.accepted)verifyPending(call);}
            if(call.phase==Phase.CONNECTED&&call.peer!=null){Snapshot previous=snapshot;if(previous.microphone!=call.peer.microphoneActive()||previous.camera!=call.peer.cameraActive())emit(call,Phase.CONNECTED,Failure.NONE);}
        }catch(Exception e){
            if(call!=null&&active==call)finish(call,failure(e,Failure.SIGNALING),true);
            else if(call==null&&iceApproval!=null&&e instanceof SecurityException){
                // No scoped credentials/media retained by a failed idle poll.
                // Stop polling rather than silently retaining obsolete approval.
                foreground.set(false);lifecycle.incrementAndGet();OWNER.compareAndSet(this,null);publish(empty(Phase.FAILED,Failure.AUTHORIZATION));
            }
        }
    }
    public void setMicrophone(long generation,boolean enabled){toggle(generation,enabled,0);}
    public void setCamera(long generation,boolean enabled){toggle(generation,enabled,1);}
    public void setPlayout(long generation,boolean enabled){toggle(generation,enabled,2);}
    private void toggle(long generation,boolean enabled,int kind){
        Active candidate=active;if(candidate==null||candidate.generation!=generation)return;
        AtomicLong intent=kind==0?candidate.micIntent:kind==1?candidate.cameraIntent:candidate.playoutIntent;long request=intent.incrementAndGet();
        if(!enabled){if(kind==0)candidate.micRequested.set(false);if(kind==1)candidate.cameraRequested.set(false);}
        enqueue(()->{
            Active call=active;if(call!=candidate||!current(call)||call.generation!=generation||call.phase!=Phase.CONNECTED||call.peer==null||intent.get()!=request)return;
            try{
                require(call);if(call.peer.state()!=DirectRtcPeer.State.CONNECTED)throw new PolicyFailure(Failure.AUTHORIZATION);if(kind==0){if(enabled&&app.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)throw new PolicyFailure(Failure.MEDIA_PERMISSION);call.micRequested.set(enabled);await(call.peer.microphone(enabled));}
                else if(kind==1){if(!call.video||!videoSupported||enabled&&app.checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)throw new PolicyFailure(Failure.MEDIA_PERMISSION);call.cameraRequested.set(enabled);await(call.peer.camera(enabled));}
                else{await(call.peer.playout(enabled));call.playout=enabled;}
                require(call);
                if(call.peer.state()!=DirectRtcPeer.State.CONNECTED){finish(call,Failure.SIGNALING,true);return;}
                if(intent.get()!=request){
                    if(kind==0){call.micRequested.set(false);await(call.peer.microphone(false));}
                    else if(kind==1){call.cameraRequested.set(false);await(call.peer.camera(false));}
                    else{await(call.peer.playout(false));call.playout=false;}
                    return;
                }
                emit(call,Phase.CONNECTED,Failure.NONE);
            }catch(Exception e){if(kind==0)call.micRequested.set(false);if(kind==1)call.cameraRequested.set(false);if(current(call)&&intent.get()==request)emit(call,Phase.CONNECTED,failure(e,Failure.MEDIA));}
        });
    }
    /** Render surface owned by future native UI, never raw RTC credentials. */
    public void setRemoteVideoSink(long generation,VideoSink sink){enqueue(()->{
        Active call=active;if(!current(call)||call.generation!=generation||!call.video||!videoSupported||call.peer==null)return;
        try{await(call.peer.remoteVideoSink(sink));}catch(Exception e){if(current(call))emit(call,call.phase,Failure.MEDIA);}
    });}
    private void rememberFinished(String id){if(recentlyFinished.size()>=128)recentlyFinished.remove(recentlyFinished.iterator().next());recentlyFinished.add(id);}
    /** The original Node serializes received WSS frames through an async
     * per-connection queue and drops queued work when that connection closes.
     * Client send/flush is not a server processing acknowledgment. Keep this
     * authenticated socket open for a bounded grace period. For pending incoming
     * reject, also observe the actual pending offer disappear, without claiming
     * it was delivered to the remote peer or that our reject alone caused it. */
    private void settleTerminal(Active call,DirectCallSignalApi.Kind kind)throws Exception{
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(1800);
        boolean pendingReject=kind==DirectCallSignalApi.Kind.REJECT;
        while(call.socket.connected()&&System.nanoTime()<deadline){
            call.lease.requireCurrent();
            if(pendingReject){
                boolean present=false;for(DirectCallSignalApi.PendingCall p:call.api.pendingCalls()){
                    if(call.id.equals(p.callId)){call.api.verify(call.binding,p);present=true;break;}
                }
                // Do not immediately close even when pending state disappears:
                // the server removes it before asynchronous target routing.
                if(!present)pendingReject=false;
            }
            // Drain incoming observations, never apply them to retired media
            // state. An error for the terminal operation is not success.
            DirectCallSignalApi.Frame frame=call.socket.poll(100);
            if(frame!=null&&frame.rejected!=null&&call.id.equals(frame.rejected.callId))
                throw new IOException("Terminal signaling rejected");
        }
    }
    private void finish(Active call,Failure reason,boolean sendTerminal){
        if(active!=call)return;
        Failure requested=call.requestedEnd.get();if(requested!=null)reason=requested;
        if(call.cleanupUnconfirmed){emit(call,Phase.FAILED,Failure.CLEANUP_INCOMPLETE);return;}
        call.invalidate();emit(call,Phase.ENDING,reason);
        // Stop real media first; retain enrollment lease when cleanup cannot be
        // proven. A failed drain prevents signout/recovery/new active calls.
        try{
            if(call.cleanupUnconfirmed)throw new IOException("RTC start cleanup unconfirmed");
            if(call.peer!=null){await(call.peer.closed());call.peer=null;}
        }catch(Exception e){call.cleanupUnconfirmed=true;emit(call,Phase.FAILED,Failure.CLEANUP_INCOMPLETE);return;}
        if(sendTerminal&&call.socket!=null&&call.socket.connected()&&call.binding!=null&&call.lease!=null){
            try{call.lease.requireCurrent();DirectCallSignalApi.Kind kind=call.incoming&&!call.accepted&&reason==Failure.DECLINED?DirectCallSignalApi.Kind.REJECT:DirectCallSignalApi.Kind.END;
                call.socket.send(call.binding,DirectCallSignalApi.Outgoing.control(kind,call.id,nextSequence(call),null,null));call.socket.flushOutbound(1500);
                settleTerminal(call,kind);call.socket.closeGracefully(1500);
            }catch(Exception ignored){/* no remote receipt claim */}
        }
        try{if(call.api!=null){call.api.close();call.api=null;}if(call.lease!=null){call.lease.close();call.lease=null;}}
        catch(Exception e){call.cleanupUnconfirmed=true;emit(call,Phase.FAILED,Failure.CLEANUP_INCOMPLETE);return;}
        call.pending=null;call.originalOffer=null;call.verification=null;call.queuedLocalIce.clear();call.queuedRemoteIce.clear();call.received.clear();
        rememberFinished(call.id);boolean normal=reason==Failure.NONE||reason==Failure.DECLINED||reason==Failure.BUSY||reason==Failure.REMOTE_ENDED;
        emit(call,normal?Phase.ENDED:Phase.FAILED,reason);active=null;nextIdlePoll=System.currentTimeMillis()+IDLE_POLL_MS;
    }
    /** Immediately revokes capture authorization on caller thread; returned
     * future succeeds only after actual native cleanup and credential lease
     * release. Host MUST await before enrollment mutation or new owner activation. */
    public synchronized CompletableFuture<Void> stopAndDrain(){
        if(drainInFlight!=null&&!drainInFlight.isDone())return drainInFlight;
        draining.set(true);foreground.set(false);lifecycle.incrementAndGet();Active call=active;if(call!=null){call.requestedEnd.compareAndSet(null,Failure.NONE);call.invalidate();}
        CompletableFuture<Void> done=new CompletableFuture<>();drainInFlight=done;
        try{worker.execute(()->{
            Active current=active;if(current!=null)finish(current,Failure.NONE,true);
            if(active!=null){done.completeExceptionally(new IOException("Direct RTC cleanup incomplete; enrollment unchanged"));return;}
            synchronized(this){OWNER.compareAndSet(this,null);if(!closed.get())publish(empty(Phase.IDLE,Failure.NONE));draining.set(false);done.complete(null);}
        });}catch(java.util.concurrent.RejectedExecutionException e){if(active==null&&OWNER.get()!=this)done.complete(null);else done.completeExceptionally(new IOException("Call drain unavailable"));}
        return done;
    }
    @Override public void close(){if(closed.compareAndSet(false,true))stopAndDrain().whenComplete((none,error)->{if(error==null)worker.shutdownNow();});}
}
