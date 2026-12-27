package io.loom.next.session;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import io.loom.next.auth.MediaCipher;
import io.loom.next.auth.VerifiedFileAttachment;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;

/** Worker-only static photo preparation. Never write plaintext to a cache or
 * temporary file. Decode bounds before pixels; normalize outgoing orientation
 * and re-encode so source EXIF/location/other metadata is not transmitted.
 * Incoming preview only receives bytes after full GCM authentication. */
final class PhotoPreparation {
    static final int MAX_INPUT_DIMENSION=8192,MAX_INPUT_PIXELS=16000000,
        MAX_SEND_DIMENSION=1920,MAX_PREVIEW_DIMENSION=1024;
    private static final String JPEG="image/jpeg",PNG="image/png",WEBP="image/webp";
    static final class Prepared implements AutoCloseable {
        final String mime;final int width,height;
        private byte[] bytes;
        Prepared(String mime,int width,int height,byte[] bytes){this.mime=mime;this.width=width;this.height=height;this.bytes=bytes;}
        byte[] copyBytes()throws IOException{if(bytes==null)throw new IllegalStateException("Prepared image closed");try{return bytes.clone();}catch(OutOfMemoryError exhausted){throw new IOException("Insufficient memory for bounded photo");}}
        @Override public void close(){if(bytes!=null){Arrays.fill(bytes,(byte)0);bytes=null;}}
    }
    private static final class Bounds {
        final String mime;final int width,height;
        Bounds(String mime,int width,int height){this.mime=mime;this.width=width;this.height=height;}
    }
    private static Bounds checkBounds(byte[] bytes)throws IOException{
        if(bytes==null||bytes.length<12||bytes.length>MediaCipher.MAX_CLEAR_BYTES)throw new IOException("Unsupported photo size");
        BitmapFactory.Options options=new BitmapFactory.Options();options.inJustDecodeBounds=true;
        try{BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);}catch(RuntimeException|OutOfMemoryError failure){throw new IOException("Could not read bounded photo header");}
        String mime=options.outMimeType;int w=options.outWidth,h=options.outHeight;
        if(!JPEG.equals(mime)&&!PNG.equals(mime)&&!WEBP.equals(mime)||w<1||h<1||w>MAX_INPUT_DIMENSION||h>MAX_INPUT_DIMENSION||(long)w*h>MAX_INPUT_PIXELS)
            throw new IOException("Unsupported bounded static photo");
        if(WEBP.equals(mime)&&isAnimatedWebp(bytes))throw new IOException("Animated WebP is not a static photo");
        if(PNG.equals(mime)&&isAnimatedPng(bytes))throw new IOException("Animated PNG is not a static photo");
        return new Bounds(mime,w,h);
    }
    // Reject animation extensions rather than silently showing first frame.
    private static boolean isAnimatedWebp(byte[] b)throws IOException{
        if(b.length<12||!tag(b,0,"RIFF")||!tag(b,8,"WEBP"))throw new IOException("Invalid WebP container");
        long riff=le32(b,4)+8;
        if(riff!=b.length)throw new IOException("Invalid WebP container length");
        for(int p=12;p<b.length;){
            if(p>b.length-8)throw new IOException("Truncated WebP chunk");
            long len=le32(b,p+4),end=p+8L+len+(len&1);
            if(end>b.length)throw new IOException("Truncated WebP chunk");
            if(tag(b,p,"ANIM")||tag(b,p,"ANMF")||tag(b,p,"VP8X")&&len>0&&(b[p+8]&2)!=0)return true;
            p=(int)end;
        }
        return false;
    }
    private static boolean isAnimatedPng(byte[] b)throws IOException{
        if(b.length<33||!tag(b,12,"IHDR"))throw new IOException("Invalid PNG container");
        boolean ended=false;
        for(int p=8;p<b.length;){
            if(p>b.length-12)throw new IOException("Truncated PNG chunk");
            long len=be32(b,p),end=p+12L+len;
            if(end>b.length)throw new IOException("Truncated PNG chunk");
            if(tag(b,p+4,"acTL")||tag(b,p+4,"fcTL")||tag(b,p+4,"fdAT"))return true;
            if(tag(b,p+4,"IEND")){ended=len==0&&end==b.length;break;}
            p=(int)end;
        }
        if(!ended)throw new IOException("Incomplete PNG container");
        return false;
    }
    private static boolean tag(byte[] b,int at,String value){if(at<0||at+4>b.length)return false;for(int i=0;i<4;i++)if(b[at+i]!=(byte)value.charAt(i))return false;return true;}
    private static long le32(byte[] b,int p){return (b[p]&255L)|((b[p+1]&255L)<<8)|((b[p+2]&255L)<<16)|((b[p+3]&255L)<<24);}
    private static long be32(byte[] b,int p){return ((b[p]&255L)<<24)|((b[p+1]&255L)<<16)|((b[p+2]&255L)<<8)|(b[p+3]&255L);}
    private static int orientation(byte[] source,String mime){
        if(!JPEG.equals(mime))return ExifInterface.ORIENTATION_NORMAL;
        try(ByteArrayInputStream input=new ByteArrayInputStream(source)){
            return new ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_NORMAL);
        }catch(Exception ignored){return ExifInterface.ORIENTATION_NORMAL;}
    }
    private static Bitmap decoded(byte[] bytes,Bounds bounds,int maximum)throws IOException{
        int sample=1;
        while((bounds.width+sample-1)/sample>maximum||(bounds.height+sample-1)/sample>maximum||
                (long)((bounds.width+sample-1)/sample)*((bounds.height+sample-1)/sample)>(long)maximum*maximum)sample*=2;
        BitmapFactory.Options options=new BitmapFactory.Options();options.inSampleSize=sample;options.inPreferredConfig=Bitmap.Config.ARGB_8888;options.inMutable=false;
        if(android.os.Build.VERSION.SDK_INT>=26)options.inPreferredColorSpace=android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB);
        Bitmap bitmap;
        try{bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);}catch(RuntimeException|OutOfMemoryError failure){throw new IOException("Could not decode bounded photo");}
        if(bitmap==null||bitmap.getWidth()<1||bitmap.getHeight()<1||
                bitmap.getWidth()>maximum||bitmap.getHeight()>maximum||bitmap.getConfig()!=Bitmap.Config.ARGB_8888||
                (long)bitmap.getAllocationByteCount()>(long)maximum*maximum*4+65536){if(bitmap!=null)bitmap.recycle();throw new IOException("Could not decode bounded photo");}
        Matrix matrix=new Matrix();
        switch(orientation(bytes,bounds.mime)){
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:matrix.setScale(-1,1);break;
            case ExifInterface.ORIENTATION_ROTATE_180:matrix.setRotate(180);break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL:matrix.setRotate(180);matrix.postScale(-1,1);break;
            case ExifInterface.ORIENTATION_TRANSPOSE:matrix.setRotate(90);matrix.postScale(-1,1);break;
            case ExifInterface.ORIENTATION_ROTATE_90:matrix.setRotate(90);break;
            case ExifInterface.ORIENTATION_TRANSVERSE:matrix.setRotate(-90);matrix.postScale(-1,1);break;
            case ExifInterface.ORIENTATION_ROTATE_270:matrix.setRotate(-90);break;
        }
        float scale=Math.min(1f,(float)maximum/Math.max(bitmap.getWidth(),bitmap.getHeight()));
        matrix.postScale(scale,scale);
        try{
            if(!matrix.isIdentity()){Bitmap transformed=Bitmap.createBitmap(bitmap,0,0,bitmap.getWidth(),bitmap.getHeight(),matrix,true);if(transformed!=bitmap){bitmap.recycle();bitmap=transformed;}}
            if(bitmap.getWidth()>maximum||bitmap.getHeight()>maximum)throw new IOException("Photo preview dimension mismatch");
            return bitmap;
        }catch(RuntimeException|IOException|OutOfMemoryError e){bitmap.recycle();throw new IOException("Could not prepare bounded photo");}
    }
    static Prepared normalize(byte[] source)throws IOException{
        Bounds bounds=checkBounds(source);
        Bitmap bitmap=decoded(source,bounds,MAX_SEND_DIMENSION);
        LimitedBytes buffer=new LimitedBytes(MediaCipher.MAX_CLEAR_BYTES);
        try{
            boolean alpha=bitmap.hasAlpha();String mime=alpha?PNG:JPEG;
            if(!bitmap.compress(alpha?Bitmap.CompressFormat.PNG:Bitmap.CompressFormat.JPEG,88,buffer))
                throw new IOException("Could not normalize photo");
            byte[] result=buffer.copy();
            try{
                Bounds normalized=checkBounds(result);
                if(!mime.equals(normalized.mime)||normalized.width!=bitmap.getWidth()||normalized.height!=bitmap.getHeight())
                    throw new IOException("Normalized photo differs");
                return new Prepared(mime,normalized.width,normalized.height,result);
            }catch(Exception invalid){Arrays.fill(result,(byte)0);throw new IOException("Invalid normalized photo");}
        }catch(OutOfMemoryError exhausted){throw new IOException("Insufficient memory to normalize photo");}
        finally{buffer.wipe();bitmap.recycle();}
    }
    static void validateAuthenticated(VerifiedFileAttachment descriptor,byte[] authenticatedBytes)throws IOException{
        if(descriptor==null||descriptor.kind()!=VerifiedFileAttachment.Kind.PHOTO||authenticatedBytes.length!=descriptor.clearBytes())
            throw new IOException("Invalid authenticated photo");
        Bounds bounds=checkBounds(authenticatedBytes);
        if(descriptor.mime()!=null&&!descriptor.mime().equals(bounds.mime)||
                descriptor.width()>0&&(descriptor.width()!=bounds.width||descriptor.height()!=bounds.height))
            throw new IOException("Authenticated photo metadata differs from actual image");
    }
    static Bitmap authenticatedPreview(VerifiedFileAttachment descriptor,byte[] authenticatedBytes)throws IOException{
        validateAuthenticated(descriptor,authenticatedBytes);
        Bounds bounds=checkBounds(authenticatedBytes);
        Bitmap decoded=decoded(authenticatedBytes,bounds,MAX_PREVIEW_DIMENSION);
        if(!decoded.isMutable()&&decoded.getConfig()==Bitmap.Config.ARGB_8888)return decoded;
        try{Bitmap snapshot=decoded.copy(Bitmap.Config.ARGB_8888,false);if(snapshot==null)throw new IOException("Photo snapshot unavailable");return snapshot;}
        catch(OutOfMemoryError exhausted){throw new IOException("Insufficient memory for photo snapshot");}
        finally{decoded.recycle();}
    }
    static Bitmap preparedPreview(Prepared prepared)throws IOException{
        byte[] bytes=prepared.copyBytes();
        try{
            Bounds bounds=checkBounds(bytes);
            if(!prepared.mime.equals(bounds.mime)||prepared.width!=bounds.width||prepared.height!=bounds.height)
                throw new IOException("Prepared photo differs");
            Bitmap decoded=decoded(bytes,bounds,MAX_PREVIEW_DIMENSION);
            if(!decoded.isMutable()&&decoded.getConfig()==Bitmap.Config.ARGB_8888)return decoded;
            try{Bitmap snapshot=decoded.copy(Bitmap.Config.ARGB_8888,false);if(snapshot==null)throw new IOException("Photo snapshot unavailable");return snapshot;}
            finally{decoded.recycle();}
        }finally{Arrays.fill(bytes,(byte)0);}
    }
    private static final class LimitedBytes extends OutputStream {
        private final WipingBuffer buffer=new WipingBuffer();
        private final int limit;
        LimitedBytes(int limit){this.limit=limit;}
        @Override public void write(int value)throws IOException{if(buffer.size()>=limit)throw new IOException("Normalized photo too large");buffer.write(value);}
        @Override public void write(byte[] bytes,int off,int len)throws IOException{if(len<0||len>limit-buffer.size())throw new IOException("Normalized photo too large");buffer.write(bytes,off,len);}
        byte[] copy(){return buffer.toByteArray();}
        void wipe(){buffer.wipe();}
    }
    private static final class WipingBuffer extends ByteArrayOutputStream {void wipe(){Arrays.fill(buf,(byte)0);reset();}}
}
