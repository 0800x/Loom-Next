package io.loom.next.session;

import android.content.Context;
import android.media.MediaDataSource;
import android.media.MediaPlayer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Foreground voice-composer controller. Capture and playback never run on
 * the main thread. All UI snapshots contain only measured/sanitized values,
 * and a generation invalidates queued capture, preview and ownership handoff
 * on navigation, permission loss, account change or Activity destruction. */
public final class VoiceDraftController implements AutoCloseable {
    public enum Phase { STARTING, RECORDING, STOPPING, READY, SENDING, FAILED }
    public static final class Snapshot {
        public final Phase phase; public final int durationMillis;
        public final boolean locked,playing,canPreview;
        public final float progress; public final float[] peaks;
        Snapshot(Phase phase,int durationMillis,boolean locked,boolean playing,boolean canPreview,float progress,float[] peaks){
            this.phase=phase;this.durationMillis=durationMillis;this.locked=locked;this.playing=playing;
            this.canPreview=canPreview;this.progress=progress;this.peaks=peaks.clone();
        }
    }
    public interface Port {
        void changed(String conversation,Snapshot snapshot);
        /** Transfers Prepared ownership; the recipient must always close it. */
        void stage(String conversation,long requestToken,VoicePreparation.Prepared prepared);
    }
    private final Context context;private final Executor callback;private final Port port;
    private static final ScheduledExecutorService DRAIN_DEADLINE=Executors.newSingleThreadScheduledExecutor(r->{Thread t=new Thread(r,"Loom voice cleanup deadline");t.setDaemon(true);return t;});
    private static final ScheduledExecutorService WORKER=Executors.newSingleThreadScheduledExecutor(r->{Thread t=new Thread(r,"Loom voice");t.setDaemon(true);return t;});
    private final AtomicLong epoch=new AtomicLong();
    private volatile String selected;private volatile boolean closed;
    // Worker only except generation and selected; no raw media in UI.
    private VoicePreparation.Recorder recorder;private VoicePreparation.Prepared prepared;
    private MediaPlayer player;private MediaDataSource source;
    private Phase phase;private boolean locked,playing;private long workEpoch;
    private int duration;private float progress;private final ArrayList<Float> livePeaks=new ArrayList<>(64);
    public VoiceDraftController(Context context,Executor callback,Port port){
        this.context=context.getApplicationContext();this.callback=callback;this.port=port;
    }
    public boolean active(String conversation){return conversation!=null&&conversation.equals(selected)&&!closed;}
    private boolean current(long token,String conversation){return !closed&&epoch.get()==token&&conversation!=null&&conversation.equals(selected);}
    public synchronized boolean start(String conversation,boolean locked){
        if(closed||conversation==null||conversation.isEmpty()||selected!=null)return false;
        selected=conversation;long token=epoch.incrementAndGet();
        WORKER.execute(()->{
            if(!current(token,conversation))return;
            if(!cleanup()){workEpoch=token;phase=Phase.FAILED;publish(token,conversation);return;}workEpoch=token;this.locked=locked;phase=Phase.STARTING;publish(token,conversation);
            try{
                recorder=new VoicePreparation.Recorder(context);recorder.start();
                if(!current(token,conversation)){cleanup();return;}
                phase=Phase.RECORDING;publish(token,conversation);tick(token,conversation);
            }catch(Exception e){fail(token,conversation);}
        });return true;
    }
    private void tick(long token,String conversation){
        WORKER.schedule(()->{
            if(!current(token,conversation)||token!=workEpoch)return;
            if(phase==Phase.RECORDING&&recorder!=null){
                duration=recorder.elapsedMillis();if(livePeaks.size()==64)livePeaks.remove(0);
                livePeaks.add((float)Math.max(0,Math.min(1,recorder.amplitude())));
                if(recorder.isReady()||!recorder.isRecording()){finishCapture(token,conversation);return;}
                publish(token,conversation);tick(token,conversation);
            }else if(phase==Phase.READY&&player!=null&&playing){
                try{progress=Math.max(0f,Math.min(1f,(float)player.getCurrentPosition()/Math.max(1,duration)));
                    if(!player.isPlaying()){releasePlayback();progress=0;}publish(token,conversation);
                    if(playing)tick(token,conversation);
                }catch(Exception e){releasePlayback();publish(token,conversation);}
            }
        },150,TimeUnit.MILLISECONDS);
    }
    public void stop(String conversation){long token=epoch.get();WORKER.execute(()->{if(current(token,conversation)&&phase==Phase.RECORDING)finishCapture(token,conversation);});}
    private void finishCapture(long token,String conversation){
        phase=Phase.STOPPING;publish(token,conversation);
        try{
            if(recorder==null)throw new IllegalStateException("Recorder absent");
            prepared=recorder.stop();if(!recorder.closeAndDrain())throw new IllegalStateException("Microphone cleanup incomplete");recorder=null;
            if(!current(token,conversation)){cleanup();return;}
            if(prepared==null)throw new IllegalStateException("Capture absent");
            duration=prepared.durationMillis();phase=Phase.READY;publish(token,conversation);
        }catch(Exception e){fail(token,conversation);}
    }
    public void lock(String conversation){long token=epoch.get();WORKER.execute(()->{if(current(token,conversation)&&phase==Phase.RECORDING){locked=true;publish(token,conversation);}});}
    public void togglePreview(String conversation){long token=epoch.get();WORKER.execute(()->{
        if(!current(token,conversation)||phase!=Phase.READY||prepared==null)return;
        if(playing){releasePlayback();progress=0;publish(token,conversation);return;}
        if(!releasePlayback()){fail(token,conversation);return;}byte[] raw=null;
        try{
            raw=prepared.copyBytes();source=VoicePreparation.authenticatedSource(raw,duration);
            player=new MediaPlayer();player.setAudioAttributes(new android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build());
            player.setDataSource(source);player.prepare();
            if(!current(token,conversation)){cleanup();return;}
            player.start();playing=true;progress=0;publish(token,conversation);tick(token,conversation);
        }catch(Exception e){releasePlayback();publish(token,conversation);}
        finally{if(raw!=null)Arrays.fill(raw,(byte)0);}
    });}
    public void send(String conversation){long token=epoch.get();WORKER.execute(()->{
        if(!current(token,conversation)||phase!=Phase.READY||prepared==null)return;
        if(!releasePlayback()){fail(token,conversation);return;}VoicePreparation.Prepared take=prepared;prepared=null;phase=Phase.SENDING;publish(token,conversation);
        callback.execute(()->{if(current(token,conversation)){try{port.stage(conversation,token,take);}catch(RuntimeException e){take.close();WORKER.execute(()->fail(token,conversation));}}else take.close();});
    });}
    public void finishSend(String conversation,long token,boolean accepted){WORKER.execute(()->{
            if(!current(token,conversation)||phase!=Phase.SENDING)return;
            if(accepted){cancel(conversation);return;}fail(token,conversation);
        });
    }
    public synchronized void cancel(String conversation){
        if(!active(conversation))return;
        selected=null;long token=epoch.incrementAndGet();
        WORKER.execute(()->{if(workEpoch<token)cleanup();});
        callback.execute(()->{if(epoch.get()==token&&!closed)port.changed(conversation,null);});
    }
    public synchronized void cancelCurrent(){String c=selected;if(c!=null)cancel(c);}
    /** Credentials must not be changed before capture/player cleanup completes. */
    public synchronized void cancelAndThen(Runnable completion){
        cancelCurrent();WORKER.execute(()->callback.execute(completion));
    }
    /** Bound old capture generation and drain actual native cleanup before unlocking. */
    public synchronized java.util.concurrent.CompletableFuture<Void> cancelAndDrain(){
        cancelCurrent();java.util.concurrent.CompletableFuture<Void> done=new java.util.concurrent.CompletableFuture<>();WORKER.execute(()->{try{if(!cleanup())throw new IllegalStateException("Voice draft cleanup incomplete");done.complete(null);}catch(RuntimeException failure){done.completeExceptionally(new IllegalStateException("Voice draft cleanup incomplete"));}});java.util.concurrent.ScheduledFuture<?> limit=DRAIN_DEADLINE.schedule(()->done.completeExceptionally(new IllegalStateException("Voice draft cleanup deadline")),45,TimeUnit.SECONDS);done.whenComplete((unused,error)->limit.cancel(false));return done;
    }
    private void fail(long token,String conversation){
        cleanup();if(!current(token,conversation))return;
        workEpoch=token;phase=Phase.FAILED;publish(token,conversation);
    }
    private void publish(long token,String conversation){
        if(!current(token,conversation)||phase==null)return;
        float[] peaks;
        if(prepared!=null&&phase==Phase.READY){double[] d=prepared.waveform();peaks=new float[d.length];for(int i=0;i<d.length;i++)peaks[i]=(float)d[i];}
        else {peaks=new float[livePeaks.size()];for(int i=0;i<peaks.length;i++)peaks[i]=livePeaks.get(i);}
        Snapshot snap=new Snapshot(phase,duration,locked,playing,phase==Phase.READY&&prepared!=null,progress,peaks);
        callback.execute(()->{if(current(token,conversation))port.changed(conversation,snap);});
    }
    private boolean releasePlayback(){
        playing=false;if(player!=null){try{player.setVolume(0f,0f);}catch(RuntimeException ignored){}try{player.pause();}catch(RuntimeException ignored){}try{player.release();player=null;}catch(RuntimeException ignored){}}
        if(source!=null){try{source.close();source=null;}catch(Exception ignored){}}
        return player==null&&source==null;
    }
    private boolean cleanup(){
        boolean playerClean=releasePlayback();if(recorder!=null&&recorder.closeAndDrain())recorder=null;
        if(prepared!=null){prepared.close();prepared=null;}livePeaks.clear();duration=0;progress=0;phase=null;locked=false;return playerClean&&recorder==null;
    }
    @Override public synchronized void close(){if(closed)return;cancelCurrent();closed=true;epoch.incrementAndGet();WORKER.execute(()->cleanup());}
}
