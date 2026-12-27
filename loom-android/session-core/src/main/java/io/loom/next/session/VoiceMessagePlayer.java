package io.loom.next.session;

import android.media.MediaDataSource;
import android.media.MediaPlayer;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Plays only a fully authenticated, validated in-memory voice source.
 * The current row and generation are captured before network/decoder work;
 * stale callbacks close their source instead of starting another conversation. */
public final class VoiceMessagePlayer implements AutoCloseable {
    public enum State { LOADING, PLAYING, PAUSED, FAILED, STOPPED }
    public interface Port { void changed(String conversation,String messageId,State state,float progress); }
    private static final ScheduledExecutorService WORKER=Executors.newSingleThreadScheduledExecutor(r->{Thread t=new Thread(r,"Loom voice playback");t.setDaemon(true);return t;});
    private final Executor callback;private final Port port;private final AtomicLong epoch=new AtomicLong();
    private volatile String conversation, messageId;private volatile boolean closed;
    private volatile State state;private MediaPlayer player;private MediaDataSource source;private int duration;private long active;
    public VoiceMessagePlayer(Executor callback,Port port){this.callback=callback;this.port=port;}
    /** New load request. Return immutable generation to correlate media result. */
    public synchronized long request(String conversation,String messageId){
        if(closed||conversation==null||messageId==null)throw new IllegalStateException("Voice player unavailable");
        stop();this.conversation=conversation;this.messageId=messageId;long token=epoch.incrementAndGet();
        state=State.LOADING;publish(token,conversation,messageId,state,0);return token;
    }
    private boolean matches(long token,String conversation,String messageId){return !closed&&epoch.get()==token&&conversation!=null&&conversation.equals(this.conversation)&&messageId!=null&&messageId.equals(this.messageId);}
    public long generation(String conversation,String messageId){long token=epoch.get();return matches(token,conversation,messageId)?token:-1;}
    public void loaded(long token,String conversation,String messageId,MediaDataSource incoming,int expectedDuration){loaded(token,conversation,messageId,incoming,expectedDuration,false);}
    public void loaded(long token,String conversation,String messageId,MediaDataSource incoming,int expectedDuration,boolean music){
        if(incoming==null){if(matches(token,conversation,messageId)){state=State.FAILED;publish(token,conversation,messageId,state,0);}return;}
        WORKER.execute(()->{
            if(!matches(token,conversation,messageId)){closeSource(incoming);return;}
            if(!release()){closeSource(incoming);state=State.FAILED;publish(token,conversation,messageId,state,0);return;}source=incoming;active=token;
            try{
                player=new MediaPlayer();player.setAudioAttributes(new android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(music?android.media.AudioAttributes.CONTENT_TYPE_MUSIC:android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build());
                player.setDataSource(source);player.prepare();duration=player.getDuration();
                if(duration<(music?1:VoicePreparation.MIN_MS)||duration>(music?MusicPreparation.MAX_DURATION_MS:VoicePreparation.MAX_MS+1000)||Math.abs((long)duration-expectedDuration)>(music?MusicPreparation.tolerance(expectedDuration):1500))throw new IllegalStateException("Voice duration invalid");
                if(!matches(token,conversation,messageId)){release();return;}
                player.start();state=State.PLAYING;publish(token,conversation,messageId,state,0);tick(token,conversation,messageId);
            }catch(Exception e){release();state=State.FAILED;publish(token,conversation,messageId,state,0);}
        });
    }
    /** Returns true only if this exact selected row can be toggled locally. */
    public boolean toggle(String conversation,String messageId){
        long token=generation(conversation,messageId);if(token<0||state==State.FAILED||state==State.STOPPED)return false;
        WORKER.execute(()->{
            if(!matches(token,conversation,messageId)||player==null)return;
            try{
                if(state==State.PLAYING){player.pause();state=State.PAUSED;publish(token,conversation,messageId,state,progress());}
                else if(state==State.PAUSED){player.start();state=State.PLAYING;publish(token,conversation,messageId,state,progress());tick(token,conversation,messageId);}
            }catch(Exception e){release();state=State.FAILED;publish(token,conversation,messageId,state,0);}
        });
        return true;
    }
    public void seek(String conversation,String messageId,float fraction){
        if(!Float.isFinite(fraction)||fraction<0||fraction>1)return;
        long token=generation(conversation,messageId);if(token<0)return;
        WORKER.execute(()->{if(!matches(token,conversation,messageId)||player==null)return;
            try{player.seekTo((int)(duration*fraction));publish(token,conversation,messageId,state,fraction);}catch(Exception e){release();state=State.FAILED;publish(token,conversation,messageId,state,0);}
        });
    }
    private float progress(){return Math.max(0,Math.min(1,player==null||duration<=0?0:(float)player.getCurrentPosition()/duration));}
    private void tick(long token,String conversation,String messageId){
        WORKER.schedule(()->{
            if(!matches(token,conversation,messageId)||active!=token||player==null||state!=State.PLAYING)return;
            try{
                if(!player.isPlaying()){release();state=State.STOPPED;publish(token,conversation,messageId,state,0);return;}
                publish(token,conversation,messageId,state,progress());tick(token,conversation,messageId);
            }catch(Exception e){release();state=State.FAILED;publish(token,conversation,messageId,state,0);}
        },150,TimeUnit.MILLISECONDS);
    }
    private void publish(long token,String conversation,String messageId,State s,float p){
        callback.execute(()->{if(matches(token,conversation,messageId))port.changed(conversation,messageId,s,p);});
    }
    public synchronized void stop(){
        String oldConversation=conversation,oldMessage=messageId;conversation=null;messageId=null;long token=epoch.incrementAndGet();
        WORKER.execute(()->{if(active<token)release();});
        if(oldConversation!=null)callback.execute(()->{if(epoch.get()==token&&!closed)port.changed(oldConversation,oldMessage,State.STOPPED,0);});
    }
    public synchronized void stopAndThen(Runnable completion){stop();WORKER.execute(()->callback.execute(completion));}
    private static void closeSource(MediaDataSource s){if(s!=null)try{s.close();}catch(Exception ignored){}}
    private boolean release(){if(player!=null){try{player.setVolume(0f,0f);}catch(RuntimeException ignored){}try{player.pause();}catch(RuntimeException ignored){}try{player.release();player=null;}catch(RuntimeException ignored){}}if(source!=null)try{source.close();source=null;}catch(Exception ignored){}duration=0;return player==null&&source==null;}
    public synchronized java.util.concurrent.CompletableFuture<Void> closeAndDrain(){close();java.util.concurrent.CompletableFuture<Void> done=new java.util.concurrent.CompletableFuture<>();WORKER.execute(()->{try{if(!release())throw new IllegalStateException("Voice player cleanup incomplete");done.complete(null);}catch(RuntimeException failure){done.completeExceptionally(new IllegalStateException("Voice player cleanup incomplete"));}});return done;}
    @Override public synchronized void close(){if(closed)return;stop();closed=true;epoch.incrementAndGet();WORKER.execute(()->release());}
}

