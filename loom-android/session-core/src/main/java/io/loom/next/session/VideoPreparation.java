package io.loom.next.session;

import android.media.MediaDataSource;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.graphics.Bitmap;
import android.os.Build;
import io.loom.next.auth.VerifiedFileAttachment;
import java.io.IOException;
import java.util.Arrays;

/** A bounded regular MP4 local preparation path. No URL/URI/network access;
 * callers authenticate the complete AEAD and count before inbound validation.
 * Do not enable a viewer or send until actual validation succeeds. */
public final class VideoPreparation {
    private VideoPreparation(){}
    public static final class Info {
        public final int width,height,durationMillis;
        private Info(int w,int h,int d){width=w;height=h;durationMillis=d;}
    }
    /** Authenticated private byte ownership transfers only once to the player. */
    public static final class Loaded implements AutoCloseable {
        public final Info info;
        private MediaDataSource source;
        private Loaded(Info info,MediaDataSource source){this.info=info;this.source=source;}
        public synchronized MediaDataSource takeSource(){if(source==null)throw new IllegalStateException("Video source closed");MediaDataSource v=source;source=null;return v;}
        @Override public synchronized void close(){if(source!=null){try{source.close();}catch(IOException ignored){}source=null;}}
    }
    private static boolean mp4(byte[] bytes){
        if(bytes==null||bytes.length<16||bytes.length>VerifiedFileAttachment.MAX_VIDEO_BYTES)return false;
        // ISO BMFF must declare its file type, not a disguised external playlist.
        long length=((bytes[0]&255L)<<24)|((bytes[1]&255L)<<16)|((bytes[2]&255L)<<8)|(bytes[3]&255L);
        return length>=16&&length<=bytes.length&&bytes[4]=='f'&&bytes[5]=='t'&&bytes[6]=='y'&&bytes[7]=='p';
    }
    public static Info validate(byte[] bytes,int expectedWidth,int expectedHeight,int expectedDuration)throws IOException {
        if(!mp4(bytes))throw new IOException("Unsupported bounded MP4 video");
        int width=0,height=0,duration=0,rotation=0,video=0,audio=0;
        try(BytesSource source=new BytesSource(bytes)){
            MediaExtractor extractor=new MediaExtractor();
            try{
                extractor.setDataSource(source);
                int count=extractor.getTrackCount();if(count<1||count>2)throw new IOException("Unsupported video track layout");
                for(int i=0;i<count;i++){
                    MediaFormat f=extractor.getTrackFormat(i);String mime=f.getString(MediaFormat.KEY_MIME);
                    if("video/avc".equals(mime)){
                        if(++video!=1)throw new IOException("Multiple video tracks");
                        width=f.getInteger(MediaFormat.KEY_WIDTH);height=f.getInteger(MediaFormat.KEY_HEIGHT);
                        long micros=f.getLong(MediaFormat.KEY_DURATION);if(micros<1000||micros>VerifiedFileAttachment.MAX_VIDEO_MS*1000L)throw new IOException("Video duration exceeds limit");
                        duration=(int)((micros+500)/1000);
                        if(f.containsKey(MediaFormat.KEY_ROTATION))rotation=f.getInteger(MediaFormat.KEY_ROTATION);
                        if(rotation!=0&&rotation!=90&&rotation!=180&&rotation!=270)throw new IOException("Invalid video rotation");
                        VerifiedFileAttachment.requireVideoInfo(bytes.length,width,height,duration);
                        extractor.selectTrack(i);if(extractor.getSampleTime()<0)throw new IOException("Empty video track");extractor.unselectTrack(i);
                    }else if("audio/mp4a-latm".equals(mime)){
                        if(++audio!=1)throw new IOException("Multiple audio tracks");
                        int channels=f.getInteger(MediaFormat.KEY_CHANNEL_COUNT),rate=f.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                        if(channels<1||channels>2||rate<8000||rate>48000)throw new IOException("Unsupported video audio layout");
                        if(f.containsKey(MediaFormat.KEY_DURATION)&&f.getLong(MediaFormat.KEY_DURATION)>VerifiedFileAttachment.MAX_VIDEO_MS*1000L+1000000L)throw new IOException("Audio track exceeds duration limit");
                    }else throw new IOException("Unsupported video media codec");
                }
            }finally{extractor.release();}
        }catch(IllegalArgumentException|IllegalStateException|SecurityException e){throw new IOException("Invalid bounded regular video",e);}
        if(video!=1)throw new IOException("Missing H264 video track");
        if(rotation==90||rotation==270){int x=width;width=height;height=x;}
        VerifiedFileAttachment.requireVideoInfo(bytes.length,width,height,duration);
        if(expectedWidth>0&&(width!=expectedWidth||height!=expectedHeight))throw new IOException("Authenticated video dimensions differ");
        if(expectedDuration>0&&Math.abs((long)expectedDuration-duration)>Math.max(1000,Math.min(3000,expectedDuration/100)))throw new IOException("Authenticated video duration differs");
        return new Info(width,height,duration);
    }
    /** Optional first-frame preview only after actual bounded track validation.
     * API27's scaled decode avoids a full-size allocation. Never decode remote cover32. */
    public static Bitmap preview(byte[] verified,Info info)throws IOException {
        if(info==null||Build.VERSION.SDK_INT<27)return null;
        Info actual=validate(verified,info.width,info.height,info.durationMillis);
        int max=Math.max(actual.width,actual.height);int w=Math.max(1,(int)((long)actual.width*Math.min(max,1024)/max)),h=Math.max(1,(int)((long)actual.height*Math.min(max,1024)/max));
        try(BytesSource source=new BytesSource(verified)){
            MediaMetadataRetriever r=new MediaMetadataRetriever();
            try{
                r.setDataSource(source);Bitmap frame=r.getScaledFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,w,h);
                if(frame==null)return null;
                try{if(frame.getWidth()<1||frame.getHeight()<1||frame.getWidth()>1024||frame.getHeight()>1024)return null;return frame.copy(Bitmap.Config.ARGB_8888,false);}
                finally{frame.recycle();}
            }finally{try{r.release();}catch(Exception ignored){}}
        }catch(RuntimeException|OutOfMemoryError unavailable){return null;}
    }
    public static Loaded loadAuthenticated(byte[] gcmVerified,int width,int height,int duration)throws IOException {
        if(width<1||height<1||duration<1)throw new IOException("Missing authenticated video metadata");
        Info info=validate(gcmVerified,width,height,duration);return new Loaded(info,new BytesSource(gcmVerified));
    }
    private static final class BytesSource extends MediaDataSource {
        private byte[] bytes;
        BytesSource(byte[] raw){bytes=raw.clone();}
        @Override public synchronized long getSize()throws IOException{if(bytes==null)throw new IOException("Source closed");return bytes.length;}
        @Override public synchronized int readAt(long position,byte[] buffer,int offset,int size)throws IOException{
            if(bytes==null)throw new IOException("Source closed");if(position<0||offset<0||size<0||offset>buffer.length-size)throw new IOException("Invalid video read");
            if(size==0)return 0;if(position>=bytes.length)return -1;int count=(int)Math.min(size,bytes.length-position);System.arraycopy(bytes,(int)position,buffer,offset,count);return count;
        }
        @Override public synchronized void close(){if(bytes!=null){Arrays.fill(bytes,(byte)0);bytes=null;}}
    }
}
