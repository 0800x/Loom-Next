/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;
import android.media.MediaDataSource;
import android.media.MediaPlayer;
import android.media.AudioAttributes;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;
import java.io.IOException;

/** One foreground, generation-owned, fully authenticated media source. Surface
 * is borrowed from the actual PhotoViewer, never released by the backend. No
 * automatic start or background playback, no URI or network media source. */
public final class VideoPlaybackSession implements AutoCloseable {
    public enum State { LOADING,READY,PLAYING,PAUSED,ENDED,FAILED }
    public interface Port {void changed(State state,long positionMillis,long durationMillis,boolean canSeek);}
    private final Handler main=new Handler(Looper.getMainLooper());private final Port port;private final int expectedDuration;
    private MediaDataSource source;private MediaPlayer player;private Surface surface;private State state=State.LOADING;private int duration;private boolean closed,cleanupComplete=true;
    private final Runnable tick=new Runnable(){@Override public void run(){if(closed||state!=State.PLAYING)return;publish();main.postDelayed(this,150);}};
    public VideoPlaybackSession(VideoPreparation.Loaded loaded,Port port){
        requireMain();if(loaded==null||port==null)throw new IllegalArgumentException("Authenticated source required");this.port=port;this.expectedDuration=loaded.info.durationMillis;
        try{source=loaded.takeSource();}finally{loaded.close();}
    }
    private static void requireMain(){if(Looper.myLooper()!=Looper.getMainLooper())throw new IllegalStateException("Video player requires main thread");}
    public void startPreparation(){requireMain();if(closed||player!=null)return;publish();try{
        MediaPlayer p=new MediaPlayer();player=p;p.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build());p.setDataSource(source);
        if(surface!=null&&surface.isValid())p.setSurface(surface);
        p.setOnPreparedListener(actual->{if(closed||actual!=player)return;try{duration=actual.getDuration();if(duration<1||duration>300000||Math.abs((long)duration-expectedDuration)>Math.max(1000,Math.min(3000,expectedDuration/100)))throw new IllegalStateException("Video duration mismatch");state=State.READY;publish();}catch(RuntimeException invalid){fail();}});
        p.setOnCompletionListener(actual->{if(!closed&&actual==player){state=State.ENDED;main.removeCallbacks(tick);publish();}});
        p.setOnErrorListener((actual,what,extra)->{if(!closed&&actual==player)fail();return true;});
        p.prepareAsync();
    }catch(Exception|OutOfMemoryError failure){fail();}}
    public void surfaceChanged(Surface next){requireMain();if(closed)return;surface=next;if(player==null)return;try{if(next==null||!next.isValid()){if(state==State.PLAYING){player.pause();state=State.PAUSED;main.removeCallbacks(tick);}player.setSurface(null);publish();}else player.setSurface(next);}catch(RuntimeException failure){fail();}}
    public State state(){return state;}
    public void toggle(){requireMain();if(closed||player==null||surface==null||!surface.isValid())return;try{
        if(state==State.PLAYING){player.pause();state=State.PAUSED;main.removeCallbacks(tick);publish();}
        else if(state==State.READY||state==State.PAUSED||state==State.ENDED){if(state==State.ENDED)player.seekTo(0);player.start();state=State.PLAYING;publish();main.removeCallbacks(tick);main.postDelayed(tick,150);}
    }catch(RuntimeException failure){fail();}}
    public void seek(float progress){requireMain();if(closed||player==null||duration<=0||!Float.isFinite(progress)||progress<0||progress>1||!canSeek())return;try{player.seekTo((int)(duration*progress));if(state==State.ENDED)state=State.PAUSED;publish();}catch(RuntimeException failure){fail();}}
    private boolean canSeek(){return state==State.READY||state==State.PLAYING||state==State.PAUSED||state==State.ENDED;}
    private void publish(){if(closed)return;long pos=0;if(canSeek()&&player!=null)try{pos=Math.max(0,Math.min(duration,player.getCurrentPosition()));}catch(RuntimeException ignored){}if(state==State.ENDED)pos=duration;port.changed(state,pos,duration,canSeek());}
    private void fail(){release();state=State.FAILED;publish();}
    private void release(){
        main.removeCallbacks(tick);MediaPlayer p=player;
        if(p!=null){try{p.setOnPreparedListener(null);p.setOnErrorListener(null);p.setOnCompletionListener(null);}catch(RuntimeException ignored){}
            // Silence and detach first, even if an unusual vendor release fails.
            try{p.setVolume(0f,0f);}catch(RuntimeException ignored){}try{p.pause();}catch(RuntimeException ignored){}try{p.setSurface(null);}catch(RuntimeException ignored){}
            try{p.release();player=null;cleanupComplete=true;}catch(RuntimeException incomplete){cleanupComplete=false;}
        }
        MediaDataSource s=source;source=null;if(s!=null)try{s.close();}catch(IOException ignored){}
    }
    public boolean closeAndDrain(){requireMain();closed=true;surface=null;release();return cleanupComplete;}
    @Override public void close(){closeAndDrain();}
}
