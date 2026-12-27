/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;

import android.media.MediaDataSource;
import android.media.MediaMetadataRetriever;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import io.loom.next.auth.VerifiedFileAttachment;
import java.io.IOException;
import java.util.Arrays;

/** Bounded, seekable, authenticated music playback without plaintext files or
 * arbitrary providers. MediaStore metadata is a selection hint, never a proof
 * that bytes are audio. The platform extractor validates the actual stream. */
public final class MusicPreparation {
    private MusicPreparation(){}
    public static final int MAX_BYTES=VerifiedFileAttachment.MAX_MUSIC_BYTES;
    public static final int MAX_DURATION_MS=VerifiedFileAttachment.MAX_MUSIC_MS;
    public static final class Info {
        public final int durationMillis;public final String codec,title,artist;
        public final Artwork artwork;
        Info(int durationMillis,String codec,String title,String artist,Artwork artwork){this.durationMillis=durationMillis;this.codec=codec;this.title=title;this.artist=artist;this.artwork=artwork;}
    }
    public static final class Artwork {
        public final int width,height;private final int[] argb;
        private Artwork(int w,int h,int[] pixels){width=w;height=h;argb=pixels;}
        public int[] copyArgb(){return argb.clone();}
    }
    public static final class Loaded implements AutoCloseable {
        public final Info info;private MediaDataSource source;
        private Loaded(Info info,MediaDataSource source){this.info=info;this.source=source;}
        public synchronized MediaDataSource takeSource(){if(source==null)throw new IllegalStateException("Music source unavailable");MediaDataSource result=source;source=null;return result;}
        @Override public synchronized void close()throws IOException{if(source!=null){try{source.close();}finally{source=null;}}}
    }
    public static Info validate(byte[] bytes,int expectedDurationMillis)throws IOException{
        if(bytes==null||bytes.length<1||bytes.length>MAX_BYTES)throw new IOException("Music source exceeds local bound");
        if(expectedDurationMillis<0||expectedDurationMillis>MAX_DURATION_MS)throw new IOException("Invalid selected music duration");
        try(BytesSource source=new BytesSource(bytes)){
            MediaExtractor extractor=new MediaExtractor();
            try{
                extractor.setDataSource(source);int tracks=extractor.getTrackCount();
                if(tracks<1||tracks>16)throw new IOException("Unsupported music track count");
                String codec=null;long micros=-1;
                for(int i=0;i<tracks;i++){
                    MediaFormat format=extractor.getTrackFormat(i);String type=format.getString(MediaFormat.KEY_MIME);
                    if(type==null)throw new IOException("Missing media type");
                    // Embedded bounded artwork is metadata only; never render it here.
                    if(type.startsWith("image/"))continue;
                    if(!type.startsWith("audio/")||codec!=null||!audioCodec(type)||!format.containsKey(MediaFormat.KEY_DURATION))
                        throw new IOException("Unsupported music audio container");
                    codec=type;micros=format.getLong(MediaFormat.KEY_DURATION);
                }
                if(codec==null||micros<1000||micros>(long)MAX_DURATION_MS*1000L)throw new IOException("Invalid audio duration");
                int duration=(int)((micros+500L)/1000L);
                if(expectedDurationMillis>0&&Math.abs((long)duration-expectedDurationMillis)>tolerance(expectedDurationMillis))
                    throw new IOException("Selected audio duration changed");
                return metadata(bytes,duration,codec);
            }catch(RuntimeException malformed){throw new IOException("Could not validate music stream");}
            finally{try{extractor.release();}catch(RuntimeException ignored){}}
        }
    }
    private static Info metadata(byte[] bytes,int duration,String codec){
        String title=null,artist=null;Artwork artwork=null;
        // Metadata parsing is optional; a valid track must still play if tags or artwork fail.
        try(BytesSource source=new BytesSource(bytes)){
            MediaMetadataRetriever retriever=new MediaMetadataRetriever();
            try{
                retriever.setDataSource(source);
                title=cleanTag(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE));
                artist=cleanTag(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST));
                byte[] embedded=retriever.getEmbeddedPicture();
                if(embedded!=null){try{artwork=decodeArtwork(embedded);}finally{Arrays.fill(embedded,(byte)0);}}
            }finally{try{retriever.release();}catch(Exception ignored){}}
        }catch(Exception|OutOfMemoryError ignored){}
        return new Info(duration,codec,title,artist,artwork);
    }
    static String cleanTag(String raw){
        if(raw==null)return null;StringBuilder safe=new StringBuilder();
        for(int i=0;i<raw.length()&&safe.length()<200;){int cp=raw.codePointAt(i);i+=Character.charCount(cp);
            int type=Character.getType(cp);
            if(type==Character.CONTROL||type==Character.FORMAT||type==Character.SURROGATE||type==Character.LINE_SEPARATOR||type==Character.PARAGRAPH_SEPARATOR)continue;
            if(safe.length()+Character.charCount(cp)>200)break;safe.appendCodePoint(cp);
        }
        String result=safe.toString().trim();return result.isEmpty()?null:result;
    }
    private static Artwork decodeArtwork(byte[] raw){
        if(raw.length<1||raw.length>8*1024*1024)return null;
        BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(raw,0,raw.length,bounds);
        int w=bounds.outWidth,h=bounds.outHeight;
        if(w<1||h<1||w>8192||h>8192||(long)w*h>16L*1024*1024||bounds.outMimeType==null||!(bounds.outMimeType.equals("image/jpeg")||bounds.outMimeType.equals("image/png")||bounds.outMimeType.equals("image/webp")))return null;
        int sample=1;while((w+sample-1)/sample>256||(h+sample-1)/sample>256)sample*=2;
        BitmapFactory.Options options=new BitmapFactory.Options();options.inSampleSize=sample;options.inPreferredConfig=Bitmap.Config.ARGB_8888;options.inScaled=false;
        Bitmap bitmap=BitmapFactory.decodeByteArray(raw,0,raw.length,options);
        if(bitmap==null)return null;
        try{int bw=bitmap.getWidth(),bh=bitmap.getHeight();if(bw<1||bh<1||bw>256||bh>256||(long)bw*bh>65536)return null;int[] pixels=new int[bw*bh];bitmap.getPixels(pixels,0,bw,0,0,bw,bh);return new Artwork(bw,bh,pixels);}
        finally{bitmap.recycle();}
    }
    private static boolean audioCodec(String type){
        switch(type){
            case "audio/mpeg":case "audio/mp4a-latm":case "audio/aac":case "audio/flac":
            case "audio/vorbis":case "audio/opus":case "audio/raw":case "audio/wav":case "audio/x-wav":
                return true;default:return false;
        }
    }
    static int tolerance(int duration){return Math.max(1500,Math.min(5000,duration/100));}
    /** Caller must fully authenticate AES-GCM and exact clear length first. */
    public static MediaDataSource authenticatedSource(byte[] gcmVerified,int expectedDurationMillis)throws IOException{
        if(expectedDurationMillis<1)throw new IOException("Missing authenticated music duration");
        try(Loaded loaded=loadAuthenticated(gcmVerified,expectedDurationMillis)){return loaded.takeSource();}
    }
    public static Loaded loadAuthenticated(byte[] gcmVerified,int expectedDurationMillis)throws IOException{
        if(expectedDurationMillis<1)throw new IOException("Missing authenticated music duration");
        Info info=validate(gcmVerified,expectedDurationMillis);return new Loaded(info,new BytesSource(gcmVerified));
    }
    private static final class BytesSource extends MediaDataSource {
        private byte[] bytes;
        BytesSource(byte[] raw){bytes=raw.clone();}
        @Override public synchronized int readAt(long position,byte[] buffer,int offset,int size)throws IOException{
            if(bytes==null)throw new IOException("Music source closed");
            if(position<0||buffer==null||offset<0||size<0||offset>buffer.length-size)throw new IOException("Invalid music read range");
            if(size==0)return 0;if(position>=bytes.length)return -1;
            int n=(int)Math.min(size,bytes.length-position);System.arraycopy(bytes,(int)position,buffer,offset,n);return n;
        }
        @Override public synchronized long getSize()throws IOException{if(bytes==null)throw new IOException("Music source closed");return bytes.length;}
        @Override public synchronized void close(){if(bytes!=null){Arrays.fill(bytes,(byte)0);bytes=null;}}
    }
}

