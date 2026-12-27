package io.loom.next.session;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.MediaCodecInfo;
import android.media.MediaDataSource;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaRecorder;
import android.os.SystemClock;
import android.system.Os;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Actual microphone -> AAC-LC/M4A. No plaintext path leaves this class. All
 * recording operations should be dispatched by the host off the UI thread;
 * permission, foreground lifecycle, selected chat/account authorization remain
 * host responsibilities. Always close on cancel, pause/revoke or controller disposal. */
public final class VoicePreparation {
    public static final int MIN_MS=700, MAX_MS=300000, MAX_BYTES=4*1024*1024;
    private static final int BITRATE=64000, SAMPLE_RATE=44100, PEAK_INTERVAL=120, MAX_PEAKS=64;
    private static final Object LOCK=new Object();
    private static final ScheduledExecutorService TIMER=Executors.newSingleThreadScheduledExecutor(r->{Thread t=new Thread(r,"Loom voice capture timer");t.setDaemon(true);return t;});
    private static Recorder active;
    private VoicePreparation(){}

    /** Exact confirmed, bounded recording; no filesystem path or URI. Ownership
     * transfers to caller on stop; stage its bytes without reopening microphone/file. */
    public static final class Prepared implements AutoCloseable {
        private byte[] bytes;
        private final int durationMillis;
        private final double[] waveform;
        private Prepared(byte[] bytes,int durationMillis,double[] waveform){this.bytes=bytes;this.durationMillis=durationMillis;this.waveform=waveform.clone();}
        public synchronized byte[] copyBytes(){if(bytes==null)throw new IllegalStateException("Voice take closed");return bytes.clone();}
        public int durationMillis(){return durationMillis;}
        public double[] waveform(){return waveform.clone();}
        public synchronized int sizeBytes(){if(bytes==null)throw new IllegalStateException("Voice take closed");return bytes.length;}
        @Override public synchronized void close(){if(bytes!=null){Arrays.fill(bytes,(byte)0);bytes=null;}}
    }

    /** PCM amplitude from real MediaRecorder peaks; original Flutter normalizes
     * dBFS [-60,0] to [0,1] and transmits at most 64 finite samples. */
    static double normalizedAmplitude(int peak){
        if(peak<=0)return 0;double db=20*Math.log10(Math.min(32767,peak)/32767.0);
        return Math.max(0,Math.min(1,(db+60)/60));
    }
    static double[] waveform(ArrayList<Double> samples){
        int n=Math.min(MAX_PEAKS,samples.size());double[] result=new double[n];
        for(int i=0;i<n;i++){
            int start=i*samples.size()/n,end=(i+1)*samples.size()/n;double peak=0;
            for(int j=start;j<end;j++)peak=Math.max(peak,samples.get(j));result[i]=peak;
        }
        return result;
    }

    public static final class Recorder implements AutoCloseable {
        private final Context app;
        private MediaRecorder recorder;
        private RandomAccessFile output;
        private final ArrayList<Double> peaks=new ArrayList<>();
        private ScheduledFuture<?> timer;
        private long started;
        private int stoppedMillis;
        private double amplitude;
        private Prepared ready;
        private IOException failure;
        private boolean closed,recording,startedOnce;
        public Recorder(Context context){app=context.getApplicationContext();}
        /** Does not request permission, start foreground services or retain a URI. */
        public void start()throws IOException{
            synchronized(LOCK){
                if(closed||startedOnce)throw new IllegalStateException("Voice recorder already used");
                if(app.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)throw new SecurityException("Microphone permission required");
                if(active!=null&&active!=this){active.cancelLocked();if(active!=null)throw new IOException("Previous microphone cleanup incomplete");}
                startedOnce=true;active=this;
                try{
                    output=openPrivateUnlinked(app);
                    // Constructor without Context remains supported on minSdk 24.
                    recorder=new MediaRecorder();
                    recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
                    recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
                    recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
                    recorder.setAudioEncodingBitRate(BITRATE);recorder.setAudioSamplingRate(SAMPLE_RATE);recorder.setAudioChannels(1);
                    recorder.setMaxDuration(MAX_MS);recorder.setMaxFileSize(MAX_BYTES);
                    recorder.setOutputFile(output.getFD());
                    recorder.setOnErrorListener((r,what,extra)->{synchronized(LOCK){if(recording&&r==recorder){failure=new IOException("Voice capture failed");abortLocked();}}});
                    recorder.setOnInfoListener((r,what,extra)->{synchronized(LOCK){if(recording&&r==recorder&&(what==MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED||what==MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED)){failure=new IOException("Voice capture limit reached");abortLocked();}}});
                    recorder.prepare();recorder.start();started=SystemClock.elapsedRealtime();recording=true;
                    timer=TIMER.scheduleAtFixedRate(this::sample,PEAK_INTERVAL,PEAK_INTERVAL,TimeUnit.MILLISECONDS);
                }catch(Exception e){failure=new IOException("Could not begin voice capture");abortLocked();throw failure;}
            }
        }
        private void sample(){synchronized(LOCK){
            if(!recording||active!=this)return;
            try{
                amplitude=normalizedAmplitude(recorder.getMaxAmplitude());
                if(peaks.size()<MAX_MS/PEAK_INTERVAL+2)peaks.add(amplitude);
                // Stop a little before the platform asynchronous hard cap,
                // which otherwise may stop/close the writer independently.
                if(SystemClock.elapsedRealtime()-started>=MAX_MS-500)finishLocked();
            }catch(Exception e){failure=new IOException("Voice capture failed");abortLocked();}
        }}
        public boolean isRecording(){synchronized(LOCK){return recording;}}
        public boolean isReady(){synchronized(LOCK){return ready!=null;}}
        public int elapsedMillis(){synchronized(LOCK){return recording?(int)Math.min(MAX_MS,SystemClock.elapsedRealtime()-started):stoppedMillis;}}
        public double amplitude(){synchronized(LOCK){return recording?amplitude:0;}}
        /** Stop once, or take an automatic limit-stopped result; caller owns
         * exact bytes only after full container/track validation. */
        public Prepared stop()throws IOException{synchronized(LOCK){
            if(recording)finishLocked();
            if(failure!=null)throw failure;
            if(ready==null)throw new IOException("No completed voice take");
            Prepared result=ready;ready=null;if(active==this&&recorder==null&&output==null)active=null;return result;
        }}
        private void finishLocked()throws IOException{
            if(!recording)return;
            stoppedMillis=(int)Math.min(Integer.MAX_VALUE,SystemClock.elapsedRealtime()-started);
            recording=false;cancelTimer();byte[] bytes=null;
            try{
                if(stoppedMillis<MIN_MS||stoppedMillis>MAX_MS)throw new IOException("Voice duration outside supported range");
                if(peaks.size()<MAX_MS/PEAK_INTERVAL+2)peaks.add(normalizedAmplitude(recorder.getMaxAmplitude()));
                recorder.stop();if(!releaseRecorder())throw new IOException("Microphone cleanup incomplete");
                long n=output.length();if(n<1||n>MAX_BYTES)throw new IOException("Voice size outside supported range");
                bytes=new byte[(int)n];output.seek(0);output.readFully(bytes);if(output.read()!=-1)throw new IOException("Voice size changed");
                if(!closeOutput())throw new IOException("Voice output cleanup incomplete");
                int duration=validateAuthenticated(bytes,0);
                // Hardware timestamps may differ slightly from monotonic elapsed.
                if(Math.abs(duration-stoppedMillis)>2000)throw new IOException("Voice track duration differs from capture");
                ready=new Prepared(bytes,duration,waveform(peaks));bytes=null;
            }catch(Exception e){failure=new IOException("Could not finish bounded voice take");throw failure;}
            finally{if(bytes!=null)Arrays.fill(bytes,(byte)0);releaseRecorder();closeOutput();peaks.clear();amplitude=0;}
        }
        private void cancelTimer(){if(timer!=null){timer.cancel(false);timer=null;}}
        private boolean releaseRecorder(){if(recorder!=null){try{recorder.reset();}catch(RuntimeException ignored){}try{recorder.release();recorder=null;}catch(RuntimeException incomplete){return false;}}return true;}
        private boolean closeOutput(){if(output!=null){try{output.close();output=null;}catch(IOException incomplete){return false;}}return true;}
        private void abortLocked(){recording=false;cancelTimer();releaseRecorder();closeOutput();peaks.clear();amplitude=0;}
        private void cancelLocked(){closed=true;abortLocked();if(ready!=null){ready.close();ready=null;}if(active==this&&recorder==null&&output==null)active=null;}
        public void cancel(){synchronized(LOCK){cancelLocked();}}
        public boolean closeAndDrain(){synchronized(LOCK){cancelLocked();return recorder==null&&output==null&&ready==null;}}
        @Override public void close(){closeAndDrain();}
    }

    /** File is seekable but unlinked BEFORE any microphone bytes exist. Even
     * process death cannot leave a named plaintext media file. No other process
     * can open by path, and the inode disappears upon final FD release. */
    private static RandomAccessFile openPrivateUnlinked(Context context)throws IOException{
        File base=context.getNoBackupFilesDir().getCanonicalFile();
        File requested=new File(base,"loom-voice-capture-v1"),dir=requested.getCanonicalFile();
        if(!requested.equals(dir)||!base.equals(dir.getParentFile()))throw new SecurityException("Invalid voice capture root");
        if(!dir.isDirectory()&&!dir.mkdir())throw new IOException("Cannot create voice capture root");
        File[] old=dir.listFiles();if(old==null)throw new IOException("Cannot inspect voice capture root");
        // Only this feature's private directory, no recursive deletions.
        for(File f:old)if(!f.delete()&&f.exists())throw new IOException("Cannot clear stale voice capture");
        File temp=File.createTempFile("voice-",".m4a",dir);RandomAccessFile file=null;boolean success=false;
        try{
            Os.chmod(temp.getPath(),0600);file=new RandomAccessFile(temp,"rw");
            // File.delete is the public Android/Java unlink path on this local
            // Linux filesystem; retaining the opened FD preserves the inode.
            if(!temp.delete()||temp.exists())throw new IOException("Could not unlink private capture");success=true;return file;
        }catch(Exception e){throw new IOException("Private voice capture unavailable");}
        finally{if(!success){if(file!=null)try{file.close();}catch(IOException ignored){}temp.delete();}}
    }

    /** Authenticate all media with GCM before calling this method. Validate
     * bounded MP4 structure and actual extractor track settings, not extension. */
    public static int validateAuthenticated(byte[] bytes,int expectedDurationMillis)throws IOException{
        checkContainer(bytes);
        try(BytesSource source=new BytesSource(bytes)){return validateSource(source,expectedDurationMillis);}
    }
    private static int validateSource(BytesSource source,int expectedDurationMillis)throws IOException{
        MediaExtractor extractor=new MediaExtractor();
        try{
            extractor.setDataSource(source);
            if(extractor.getTrackCount()!=1)throw new IOException("Voice requires exactly one audio track");
            MediaFormat format=extractor.getTrackFormat(0);
            if(!"audio/mp4a-latm".equals(format.getString(MediaFormat.KEY_MIME))||format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)!=1||format.getInteger(MediaFormat.KEY_SAMPLE_RATE)!=SAMPLE_RATE)
                throw new IOException("Unsupported voice audio track");
            if(format.containsKey(MediaFormat.KEY_AAC_PROFILE)&&format.getInteger(MediaFormat.KEY_AAC_PROFILE)!=MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                throw new IOException("Unsupported voice codec profile");
            // AAC AudioSpecificConfig object type in first five bits. Extractor
            // profile key is not populated consistently across Android builds.
            ByteBuffer csd=format.getByteBuffer("csd-0");
            if(csd==null||csd.remaining()<2||((csd.get(csd.position())&255)>>>3)!=MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                throw new IOException("Unsupported AAC configuration");
            long micros=format.getLong(MediaFormat.KEY_DURATION);long millis=(micros+500)/1000;
            if(micros<=0||millis<MIN_MS||millis>MAX_MS||expectedDurationMillis!=0&&(expectedDurationMillis<MIN_MS||expectedDurationMillis>MAX_MS||Math.abs(millis-expectedDurationMillis)>1000))
                throw new IOException("Invalid voice duration");
            return (int)millis;
        }catch(RuntimeException e){throw new IOException("Invalid bounded voice recording");}
        finally{extractor.release();}
    }
    static void checkContainer(byte[] b)throws IOException{
        if(b==null||b.length<24||b.length>MAX_BYTES)throw new IOException("Invalid voice size");
        boolean ftyp=false,moov=false,mdat=false;int boxes=0;
        for(int p=0;p<b.length;){
            if(++boxes>128||p>b.length-8)throw new IOException("Invalid MP4 framing");
            long n=u32(b,p);int header=8;
            if(n==1){if(p>b.length-16||u32(b,p+8)!=0)throw new IOException("Invalid MP4 extended size");n=u32(b,p+12);header=16;}
            if(n==0)n=b.length-p;
            if(n<header||n>b.length-p)throw new IOException("Invalid MP4 box size");
            if(tag(b,p+4,"ftyp")){if(ftyp||p!=0||n<header+8)throw new IOException("Invalid MP4 file type");ftyp=true;}
            if(tag(b,p+4,"moov")){if(moov||n<=header)throw new IOException("Invalid MP4 metadata");moov=true;}
            if(tag(b,p+4,"mdat")){if(mdat||n<=header)throw new IOException("Invalid MP4 payload");mdat=true;}
            p+=(int)n;
        }
        if(!ftyp||!moov||!mdat)throw new IOException("Incomplete MP4 voice");
    }
    private static long u32(byte[] b,int p){return ((b[p]&255L)<<24)|((b[p+1]&255L)<<16)|((b[p+2]&255L)<<8)|(b[p+3]&255L);}
    private static boolean tag(byte[] b,int p,String t){for(int i=0;i<4;i++)if(b[p+i]!=(byte)t.charAt(i))return false;return true;}

    /** Player must close this after release (and on revoke/pause). Only accepts
     * already GCM-authenticated and track-validated bytes. Never uses a file/URI. */
    public static MediaDataSource authenticatedSource(byte[] gcmVerifiedM4a,int expectedDurationMillis)throws IOException{
        if(gcmVerifiedM4a==null||gcmVerifiedM4a.length<1||gcmVerifiedM4a.length>MAX_BYTES)throw new IOException("Invalid voice size");
        byte[] snapshot=gcmVerifiedM4a.clone();
        try{
            checkContainer(snapshot);
            try(BytesSource source=new BytesSource(snapshot)){validateSource(source,expectedDurationMillis);}
            return new BytesSource(snapshot);
        }finally{if(snapshot!=null)Arrays.fill(snapshot,(byte)0);}
    }
    static final class BytesSource extends MediaDataSource {
        private byte[] bytes;
        BytesSource(byte[] data){if(data==null||data.length<1||data.length>MAX_BYTES)throw new IllegalArgumentException("Invalid voice source size");bytes=data.clone();}
        @Override public synchronized int readAt(long position,byte[] buffer,int offset,int size)throws IOException{
            if(bytes==null)throw new IOException("Voice source closed");
            if(position<0||buffer==null||offset<0||size<0||offset>buffer.length-size)throw new IOException("Invalid voice read");
            if(size==0)return 0;if(position>=bytes.length)return -1;
            int count=(int)Math.min(size,bytes.length-position);System.arraycopy(bytes,(int)position,buffer,offset,count);return count;
        }
        @Override public synchronized long getSize()throws IOException{if(bytes==null)throw new IOException("Voice source closed");return bytes.length;}
        @Override public synchronized void close(){if(bytes!=null){Arrays.fill(bytes,(byte)0);bytes=null;}}
    }
}
