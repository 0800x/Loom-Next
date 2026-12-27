package io.loom.next.session;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaDataSource;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import io.loom.next.auth.MediaCipher;
import io.loom.next.auth.VerifiedFileAttachment;
import io.loom.next.identity.DiscoveryVerifier;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** File-only Loom content-v1 worker. No clear file is persisted. Account/device
 * scoped durable encrypted staging and network transfers do not depend on the
 * visible chat; explicit signout cancels authorization before credentials change. */
final class LoomFileTransfers {
    enum StageResult { ACCEPTED,REJECTED,REJECTED_CONSUMED,UNCERTAIN }
    interface Port {
        void stageResult(String conversation,StageResult result);
        default void voiceStageResult(String conversation,long requestToken,StageResult result){stageResult(conversation,result);}
        void changed();
        void ready(String draftId,String conversation);
        void transferError(String conversation);
        void exportResult(String conversation,String messageId,boolean accepted);
        void photoSelected(String conversation,String requestId,PhotoSelection selection);
        void photoPreview(String conversation,String messageId,Bitmap preview);
        default void videoSelected(String conversation,String requestId,VideoSelection selection){}
        default void videoLoaded(String conversation,String rowId,long token,VideoSelection selection,VideoPreparation.Loaded loaded){if(loaded!=null)loaded.close();}
        default void voiceLoaded(String conversation,String messageId,long requestToken,MediaDataSource source,int durationMillis){if(source!=null)try{source.close();}catch(IOException ignored){}}
        default void audioLoaded(String conversation,String messageId,long requestToken,MediaDataSource source,int durationMillis,boolean music){voiceLoaded(conversation,messageId,requestToken,source,durationMillis);}
        default void audioLoaded(String conversation,String messageId,long requestToken,MediaDataSource source,int durationMillis,boolean music,MusicPreparation.Info info){audioLoaded(conversation,messageId,requestToken,source,durationMillis,music);}
    }
    static final class VideoSelection {
        final String name;final int size;final VideoPreparation.Info info;final Bitmap preview;
        VideoSelection(String name,int size,VideoPreparation.Info info,Bitmap preview){this.name=name;this.size=size;this.info=info;this.preview=preview;}
    }
    private static final class SelectedVideo implements AutoCloseable {
        final Binding binding;final String conversation,requestId;final VideoSelection projection;private byte[] bytes;
        SelectedVideo(Binding binding,String conversation,String requestId,VideoSelection projection,byte[] exact){this.binding=binding;this.conversation=conversation;this.requestId=requestId;this.projection=projection;this.bytes=exact;}
        synchronized byte[] copy()throws IOException{if(bytes==null)throw new IOException("Video selection closed");return bytes.clone();}
        @Override public synchronized void close(){if(bytes!=null){Arrays.fill(bytes,(byte)0);bytes=null;}}
    }
    static final class PhotoSelection {
        final String name,mime;final int size,width,height;final Bitmap preview;
        PhotoSelection(String name,String mime,int size,int width,int height,Bitmap preview){this.name=name;this.mime=mime;this.size=size;this.width=width;this.height=height;this.preview=preview;}
    }
    private static final class SelectedPhoto implements AutoCloseable {
        final Binding binding;final String conversation,requestId,name;
        final PhotoPreparation.Prepared prepared;final Bitmap preview;
        SelectedPhoto(Binding binding,String conversation,String requestId,String name,PhotoPreparation.Prepared prepared,Bitmap preview){this.binding=binding;this.conversation=conversation;this.requestId=requestId;this.name=name;this.prepared=prepared;this.preview=preview;}
        @Override public void close(){prepared.close();}
    }
    static final class Binding {
        private final String node,account,device,identity;
        Binding(AccountApi.Session session){node=session.nodeId;account=session.accountId;device=session.deviceId;identity=session.identityId;}
        boolean same(Binding other){return other!=null&&node.equals(other.node)&&account.equals(other.account)&&device.equals(other.device)&&identity.equals(other.identity);}
        void require(AccountApi.Session session){
            if(!node.equals(session.nodeId)||!account.equals(session.accountId)||!device.equals(session.deviceId)||!identity.equals(session.identityId))
                throw new SecurityException("File transfer enrollment changed");
        }
    }
    private static final ExecutorService MEDIA=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"Loom file transfer worker");t.setDaemon(true);return t;});
    private static final ScheduledExecutorService DEADLINES=Executors.newSingleThreadScheduledExecutor(r->{Thread t=new Thread(r,"Loom file deadline");t.setDaemon(true);return t;});
    private static final ExecutorService CANCELLATIONS=Executors.newCachedThreadPool(r->{Thread t=new Thread(r,"Loom file cancellation");t.setDaemon(true);return t;});
    private static final long LOCAL_TIMEOUT_SECONDS=30;
    private static final class Operation implements AutoCloseable {
        final CancellationSignal signal=new CancellationSignal();
        private final AtomicBoolean canceled=new AtomicBoolean();
        private final AtomicReference<Closeable> resource=new AtomicReference<>();
        private final ScheduledFuture<?> deadline;
        Operation(){deadline=DEADLINES.schedule(this::cancel,LOCAL_TIMEOUT_SECONDS,TimeUnit.SECONDS);}
        void attach(Closeable closeable)throws IOException{
            if(!resource.compareAndSet(null,closeable)){closeQuietly(closeable);throw new IOException("File operation resource changed");}
            if(canceled.get()){closeQuietly(resource.getAndSet(null));throw new IOException("File operation canceled");}
        }
        void check()throws IOException{if(canceled.get())throw new IOException("File operation canceled");}
        void cancel(){
            if(canceled.compareAndSet(false,true))CANCELLATIONS.execute(()->{
                closeQuietly(resource.getAndSet(null));
                try{signal.cancel();}catch(RuntimeException ignored){}
            });
        }
        private static void closeQuietly(Closeable c){if(c!=null)try{c.close();}catch(Exception ignored){}}
        @Override public void close(){deadline.cancel(false);closeQuietly(resource.getAndSet(null));}
    }
    private final Context app;
    private final DiscoveryVerifier.Verified node;
    private final String pin;
    private final AccountEnrollment enrollment;
    private final Port port;
    private final AtomicBoolean closed=new AtomicBoolean(),revoked=new AtomicBoolean(),resumePending=new AtomicBoolean();
    private final AtomicReference<Operation> localOperation=new AtomicReference<>();
    private final PhotoSelectionGate requestedPhoto=new PhotoSelectionGate();
    private static final class PhotoRead {final String requestId;final Operation operation;PhotoRead(String requestId,Operation operation){this.requestId=requestId;this.operation=operation;}}
    private final AtomicReference<PhotoRead> photoRead=new AtomicReference<>();
    private final AtomicReference<SelectedPhoto> selectedPhoto=new AtomicReference<>();
    private final PhotoSelectionGate requestedVideo=new PhotoSelectionGate();
    private final AtomicReference<PhotoRead> videoRead=new AtomicReference<>();
    private final AtomicReference<SelectedVideo> selectedVideo=new AtomicReference<>();
    private final AtomicLong videoLoadToken=new AtomicLong(Long.MIN_VALUE);
    private final AtomicLong voiceLoadToken=new AtomicLong(Long.MIN_VALUE);
    private final AtomicReference<VoicePreparation.Prepared> pendingVoice=new AtomicReference<>();
    private final AtomicReference<PhotoCipherCache> photoCache=new AtomicReference<>();
    private final AtomicBoolean photoCacheCleared=new AtomicBoolean();
    // Process-wide barrier: a prior Activity may still be inside a provider write.
    private static final ProcessExportBarrier EXPORT_BARRIER=new ProcessExportBarrier();

    LoomFileTransfers(Context context,DiscoveryVerifier.Verified node,String pin,AccountEnrollment enrollment,Port port){
        this.app=context.getApplicationContext();this.node=node;this.pin=pin;this.enrollment=enrollment;this.port=port;
    }
    static String safeName(String name){return VerifiedFileAttachment.sanitizeName(name);}
    private static Uri contentUri(Uri uri){
        if(uri==null||!"content".equals(uri.getScheme()))throw new SecurityException("User document URI required");
        return uri;
    }
    boolean available(){return !closed.get()&&!revoked.get();}
    private void requireActive()throws IOException{if(closed.get()||revoked.get())throw new IOException("File transfer authorization ended");}
    private Operation beginLocal()throws IOException{
        requireActive();Operation operation=new Operation();
        if(!localOperation.compareAndSet(null,operation)){operation.close();throw new IOException("File operation already active");}
        if(closed.get()||revoked.get()){operation.cancel();localOperation.compareAndSet(operation,null);operation.close();throw new IOException("File transfer authorization ended");}
        return operation;
    }
    /** Activity recreation stops a local file operation; durably staged file
     * transfers can be resumed by the new controller for the same device. */
    void close(){closed.set(true);voiceLoadToken.set(Long.MIN_VALUE);clearPendingVoice();clearPhoto();clearVideo();videoLoadToken.set(Long.MIN_VALUE);PhotoCipherCache cache=photoCache.getAndSet(null);if(cache!=null)cache.close();Operation op=localOperation.get();if(op!=null)op.cancel();}
    /** Lock is not revocation: preserve encrypted accepted drafts/history, but
     * cancel provider writes and drain exact old media worker before re-opening. */
    java.util.concurrent.CompletableFuture<Void> closeAndDrain(){
        close();java.util.concurrent.CompletableFuture<Void> mediaDone=new java.util.concurrent.CompletableFuture<>(),exportDone=new java.util.concurrent.CompletableFuture<>();
        MEDIA.execute(()->mediaDone.complete(null));CANCELLATIONS.execute(()->{try{if(!EXPORT_BARRIER.cancelAndDrain(5,TimeUnit.SECONDS))throw new IOException("Export cleanup incomplete");exportDone.complete(null);}catch(Exception failure){exportDone.completeExceptionally(new IOException("Export cleanup incomplete"));}});
        java.util.concurrent.CompletableFuture<Void> done=java.util.concurrent.CompletableFuture.allOf(mediaDone,exportDone);ScheduledFuture<?> limit=DEADLINES.schedule(()->done.completeExceptionally(new IOException("Media cleanup deadline")),35,TimeUnit.SECONDS);done.whenComplete((unused,error)->limit.cancel(false));return done;
    }
    /** Explicit signout/recovery must not finish while old plaintext can still
     * be written. Fail without changing account credentials if provider won't stop. */
    void revokeAuthorization()throws IOException{
        revoked.set(true);voiceLoadToken.set(Long.MIN_VALUE);clearPendingVoice();clearPhoto();clearVideo();videoLoadToken.set(Long.MIN_VALUE);Operation op=localOperation.get();if(op!=null)op.cancel();
        try{
            if(!EXPORT_BARRIER.cancelAndDrain(5,TimeUnit.SECONDS))throw new IOException("File export cancellation still pending");
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new IOException("File export cancellation interrupted");}
        if(!photoCacheCleared.get()){
            PhotoCipherCache cache=photoCache.getAndSet(null);
            try{
                enrollment.cleanupRevocationScope((nodeId,account,device,identity)->
                    PhotoCipherCache.clearAuthorized(app.getNoBackupFilesDir(),nodeId,account,device,identity));
                photoCacheCleared.set(true);
            }catch(Exception failure){throw new IOException("Photo custody cleanup is incomplete");}
            finally{if(cache!=null)cache.close();}
        }
    }
    private byte[] read(Uri source,long declared)throws IOException{return read(source,declared,null);}
    private byte[] read(Uri source,long declared,String photoRequest)throws IOException{return read(source,declared,photoRequest,null);}
    private byte[] read(Uri source,long declared,String photoRequest,String videoRequest)throws IOException{
        contentUri(source);
        if(declared>MediaCipher.MAX_CLEAR_BYTES)throw new IOException("Selected file exceeds supported size");
        int cap=MediaCipher.MAX_CLEAR_BYTES;byte[] buffer;try{buffer=new byte[cap];}catch(OutOfMemoryError exhausted){throw new IOException("Insufficient memory for selected file");}int length=0;
        Operation op=beginLocal();
        PhotoRead reading=photoRequest==null?null:new PhotoRead(photoRequest,op);
        if(reading!=null){photoRead.set(reading);if(!photoRequested(photoRequest))op.cancel();}
        PhotoRead readingVideo=videoRequest==null?null:new PhotoRead(videoRequest,op);if(readingVideo!=null){videoRead.set(readingVideo);if(!videoRequested(videoRequest))op.cancel();}
        try(Operation ignored=op){
            op.check();ParcelFileDescriptor descriptor=app.getContentResolver().openFileDescriptor(source,"r",op.signal);
            if(descriptor==null)throw new IOException("File unavailable");
            op.attach(descriptor);
            try(InputStream in=new ParcelFileDescriptor.AutoCloseInputStream(descriptor)){
                while(length<cap){
                    op.check();int n=in.read(buffer,length,cap-length);
                    if(n<0)break;if(n==0){int next=in.read();if(next<0)break;buffer[length++]=(byte)next;}else length+=n;
                }
                op.check();if(in.read()!=-1)throw new IOException("Selected file exceeds supported size");
                op.check();if(length<1)throw new IOException("Empty file");
                try{return Arrays.copyOf(buffer,length);}catch(OutOfMemoryError exhausted){throw new IOException("Insufficient memory for selected file");}
            }
        }finally{if(reading!=null)photoRead.compareAndSet(reading,null);if(readingVideo!=null)videoRead.compareAndSet(readingVideo,null);localOperation.compareAndSet(op,null);Arrays.fill(buffer,(byte)0);}
    }
    private void clearPhoto(){
        String oldRequest=requestedPhoto.clear();
        cancelPhotoRead(oldRequest);
        SelectedPhoto old=selectedPhoto.getAndSet(null);if(old!=null)old.close();
    }
    private void cancelPhotoRead(String requestId){PhotoRead reading=photoRead.get();if(requestId!=null&&reading!=null&&requestId.equals(reading.requestId))reading.operation.cancel();}
    boolean photoRequested(String requestId){return requestedPhoto.matches(requestId)&&available();}
    void reservePhoto(String requestId){if(requestId==null||requestId.isEmpty())throw new IllegalArgumentException("Photo request required");clearPhoto();if(available())requestedPhoto.reserve(requestId);}
    void cancelPhoto(String requestId){
        if(requestedPhoto.cancel(requestId)){
            cancelPhotoRead(requestId);
            SelectedPhoto current=selectedPhoto.get();
            if(current!=null&&requestId.equals(current.requestId)&&selectedPhoto.compareAndSet(current,null))current.close();
        }
    }
    /** The user's preview and subsequent send use the SAME normalized bytes.
     * Do not reopen an untrusted content provider after visual confirmation. */
    void preparePhoto(Binding expected,String conversation,String requestId,Uri source){
        if(!photoRequested(requestId))return;
        MEDIA.execute(()->{
            byte[] original=null;PhotoPreparation.Prepared prepared=null;Bitmap bitmap=null;boolean accepted=false;
            try{
                requireActive();expected.require(enrollment.localSessionForCustody());
                if(!photoRequested(requestId))return;
                original=read(source,-1,requestId);prepared=PhotoPreparation.normalize(original);
                Arrays.fill(original,(byte)0);original=null;
                bitmap=PhotoPreparation.preparedPreview(prepared);
                requireActive();expected.require(enrollment.localSessionForCustody());
                if(!requestedPhoto.matches(requestId))return;
                String name="image/png".equals(prepared.mime)?"photo.png":"photo.jpg";
                byte[] exact=prepared.copyBytes();int size=exact.length;Arrays.fill(exact,(byte)0);
                SelectedPhoto value=new SelectedPhoto(expected,conversation,requestId,name,prepared,bitmap);
                if(!selectedPhoto.compareAndSet(null,value))throw new IOException("Photo selection changed");
                prepared=null;
                if(!requestedPhoto.matches(requestId)||closed.get()||revoked.get()){
                    if(selectedPhoto.compareAndSet(value,null))value.close();return;
                }
                PhotoSelection result=new PhotoSelection(name,value.prepared.mime,size,value.prepared.width,value.prepared.height,bitmap);
                accepted=true;bitmap=null;port.photoSelected(conversation,requestId,result);
            }catch(Exception ignored){}
            finally{
                if(original!=null)Arrays.fill(original,(byte)0);
                if(prepared!=null)prepared.close();
                if(bitmap!=null)bitmap.recycle();
                if(!accepted&&requestedPhoto.matches(requestId)){cancelPhoto(requestId);port.photoSelected(conversation,requestId,null);}
            }
        });
    }
    void stagePreparedPhoto(Binding expected,String conversation,String requestId,String caption){
        MEDIA.execute(()->{
            byte[] clear=null,ciphertext=null;StageResult result=StageResult.REJECTED_CONSUMED;
            String id=UUID.randomUUID().toString();
            SelectedPhoto slot=selectedPhoto.get();
            if(slot!=null&&requestId.equals(slot.requestId)&&requestedPhoto.matches(requestId)&&
                    selectedPhoto.compareAndSet(slot,null)){
                requestedPhoto.cancel(requestId);
                try(SelectedPhoto ignored=slot){
                    requireActive();AccountApi.Session local=enrollment.localSessionForCustody();expected.require(local);
                    if(!expected.same(slot.binding)||!conversation.equals(slot.conversation))throw new SecurityException("Photo scope changed");
                    MediaDraftStore store=new MediaDraftStore(app,local);clear=slot.prepared.copyBytes();
                    try(MediaCipher.Sealed sealed=MediaCipher.encrypt(clear)){
                        requireActive();expected.require(enrollment.localSessionForCustody());
                        ciphertext=sealed.ciphertext();
                        store.stage(id,conversation,slot.name,caption==null?"":caption,sealed.clearBytes(),ciphertext,
                            sealed.exportVaultMetadata(),slot.prepared.mime,slot.prepared.width,slot.prepared.height);
                    }
                    result=StageResult.ACCEPTED;
                }catch(MediaDraftStore.UncertainStage uncertain){result=StageResult.UNCERTAIN;}
                catch(Exception ignored){}
            }
            if(clear!=null)Arrays.fill(clear,(byte)0);if(ciphertext!=null)Arrays.fill(ciphertext,(byte)0);
            port.stageResult(conversation,result);
            if(result==StageResult.ACCEPTED){if(slot!=null)port.photoPreview(conversation,"draft:"+id,slot.preview);port.changed();drain(expected,id);}
            else if(result==StageResult.UNCERTAIN)port.changed();
            else port.transferError(conversation);
        });
    }
    private void clearVideo(){String old=requestedVideo.clear();cancelVideoRead(old);SelectedVideo slot=selectedVideo.getAndSet(null);if(slot!=null)slot.close();}
    private void cancelVideoRead(String id){PhotoRead read=videoRead.get();if(id!=null&&read!=null&&id.equals(read.requestId))read.operation.cancel();}
    boolean videoRequested(String id){return requestedVideo.matches(id)&&available();}
    void reserveVideo(String id){if(id==null||id.isEmpty())throw new IllegalArgumentException("Video request required");clearVideo();if(available())requestedVideo.reserve(id);}
    void cancelVideo(String id){if(requestedVideo.cancel(id)){cancelVideoRead(id);SelectedVideo slot=selectedVideo.get();if(slot!=null&&id.equals(slot.requestId)&&selectedVideo.compareAndSet(slot,null))slot.close();}}
    void prepareVideo(Binding expected,String conversation,String requestId,Uri source){
        if(!videoRequested(requestId))return;MEDIA.execute(()->{byte[] clear=null;Bitmap cover=null;boolean accepted=false;
            try{requireActive();expected.require(enrollment.localSessionForCustody());if(!videoRequested(requestId))return;
                clear=read(source,-1,null,requestId);VideoPreparation.Info info=VideoPreparation.validate(clear,0,0,0);cover=VideoPreparation.preview(clear,info);
                requireActive();expected.require(enrollment.localSessionForCustody());if(!videoRequested(requestId))return;
                VideoSelection projection=new VideoSelection("video.mp4",clear.length,info,cover);SelectedVideo slot=new SelectedVideo(expected,conversation,requestId,projection,clear);
                if(!selectedVideo.compareAndSet(null,slot))throw new IOException("Video selection changed");clear=null;
                if(!videoRequested(requestId)){if(selectedVideo.compareAndSet(slot,null))slot.close();return;}
                accepted=true;cover=null;port.videoSelected(conversation,requestId,projection);
            }catch(Exception|OutOfMemoryError ignored){}finally{if(clear!=null)Arrays.fill(clear,(byte)0);if(cover!=null)cover.recycle();if(!accepted&&videoRequested(requestId)){cancelVideo(requestId);port.videoSelected(conversation,requestId,null);}}
        });
    }
    void stagePreparedVideo(Binding expected,String conversation,String requestId,String caption){MEDIA.execute(()->{
        byte[] clear=null,ciphertext=null;StageResult result=StageResult.REJECTED_CONSUMED;String id=UUID.randomUUID().toString();SelectedVideo slot=selectedVideo.get();
        if(slot!=null&&requestId.equals(slot.requestId)&&requestedVideo.matches(requestId)&&selectedVideo.compareAndSet(slot,null)){requestedVideo.cancel(requestId);
            try(SelectedVideo ignored=slot){requireActive();AccountApi.Session local=enrollment.localSessionForCustody();expected.require(local);if(!expected.same(slot.binding)||!conversation.equals(slot.conversation))throw new SecurityException("Video scope changed");
                clear=slot.copy();VideoPreparation.Info info=slot.projection.info;VideoPreparation.validate(clear,info.width,info.height,info.durationMillis);
                MediaDraftStore store=new MediaDraftStore(app,local);try(MediaCipher.Sealed sealed=MediaCipher.encrypt(clear)){requireActive();expected.require(enrollment.localSessionForCustody());ciphertext=sealed.ciphertext();store.stageVideo(id,conversation,slot.projection.name,caption==null?"":caption,sealed.clearBytes(),ciphertext,sealed.exportVaultMetadata(),info.width,info.height,info.durationMillis);}result=StageResult.ACCEPTED;
            }catch(MediaDraftStore.UncertainStage uncertain){result=StageResult.UNCERTAIN;}catch(Exception|OutOfMemoryError ignored){}
        }if(clear!=null)Arrays.fill(clear,(byte)0);if(ciphertext!=null)Arrays.fill(ciphertext,(byte)0);
        port.stageResult(conversation,result);if(result==StageResult.ACCEPTED){port.changed();drain(expected,id);}else if(result==StageResult.UNCERTAIN)port.changed();else port.transferError(conversation);
    });}
    void reserveVideoLoad(long token){videoLoadToken.set(token);}
    void cancelVideoLoad(long token){videoLoadToken.compareAndSet(token,Long.MIN_VALUE);}
    private void requireVideoLoad(long token)throws IOException{requireActive();if(videoLoadToken.get()!=token)throw new IOException("Video playback canceled");}
    void loadDraftVideo(Binding expected,String conversation,String requestId,long token){MEDIA.execute(()->{byte[] clear=null;VideoPreparation.Loaded loaded=null;boolean delivered=false;
        try{requireVideoLoad(token);expected.require(enrollment.localSessionForCustody());SelectedVideo slot=selectedVideo.get();if(slot==null||!videoRequested(requestId)||!requestId.equals(slot.requestId)||!conversation.equals(slot.conversation)||!expected.same(slot.binding))throw new SecurityException("Video selection unavailable");clear=slot.copy();VideoPreparation.Info info=slot.projection.info;loaded=VideoPreparation.loadAuthenticated(clear,info.width,info.height,info.durationMillis);requireVideoLoad(token);expected.require(enrollment.localSessionForCustody());if(!videoRequested(requestId)||selectedVideo.get()!=slot)throw new IOException("Video selection changed");port.videoLoaded(conversation,requestId,token,slot.projection,loaded);delivered=true;loaded=null;}
        catch(Exception|OutOfMemoryError ignored){}finally{if(clear!=null)Arrays.fill(clear,(byte)0);if(loaded!=null)loaded.close();if(!delivered)port.videoLoaded(conversation,requestId,token,null,null);}
    });}
    void loadMessageVideo(Binding expected,String conversation,String rowId,String authenticatedContent,long token){MEDIA.execute(()->{byte[] clear=null,encrypted=null;VideoPreparation.Loaded loaded=null;Bitmap cover=null;boolean delivered=false;
        try{requireVideoLoad(token);expected.require(enrollment.localSessionForCustody());try(VerifiedFileAttachment descriptor=VerifiedFileAttachment.parseMedia(authenticatedContent,node.authority)){
            if(descriptor.kind()!=VerifiedFileAttachment.Kind.VIDEO)throw new SecurityException("Video descriptor required");PhotoCipherCache cache=photoCache.get();int size=descriptor.clearBytes()+MediaCipher.OVERHEAD_BYTES;
            if(cache!=null)try{encrypted=cache.get(rowId,size);}catch(IOException ignored){}
            if(encrypted!=null)try{clear=MediaCipher.decrypt(descriptor,encrypted);}catch(SecurityException bad){Arrays.fill(encrypted,(byte)0);encrypted=null;try{cache.remove(rowId);}catch(IOException ignored){}}
            if(encrypted==null)try(AccountEnrollment.DeviceContext context=enrollment.openDeviceContext();FileAttachmentApi api=new FileAttachmentApi(node,pin,context.session,context.signingSeed)){requireVideoLoad(token);expected.require(context.session);encrypted=api.download(descriptor);clear=MediaCipher.decrypt(descriptor,encrypted);}
            requireVideoLoad(token);loaded=VideoPreparation.loadAuthenticated(clear,descriptor.width(),descriptor.height(),descriptor.durationMillis());cover=VideoPreparation.preview(clear,loaded.info);
            requireVideoLoad(token);expected.require(enrollment.localSessionForCustody());if(cache!=null)try{cache.put(rowId,encrypted,size);}catch(IOException ignored){}
            requireVideoLoad(token);expected.require(enrollment.localSessionForCustody());port.videoLoaded(conversation,rowId,token,new VideoSelection(descriptor.name(),descriptor.clearBytes(),loaded.info,cover),loaded);delivered=true;loaded=null;cover=null;
        }}catch(Exception|OutOfMemoryError ignored){}finally{if(clear!=null)Arrays.fill(clear,(byte)0);if(encrypted!=null)Arrays.fill(encrypted,(byte)0);if(loaded!=null)loaded.close();if(cover!=null)cover.recycle();if(!delivered)port.videoLoaded(conversation,rowId,token,null,null);}
    });}
    /** Created once by the authorized current controller; delayed workers never
     * construct or reacquire a cache lease. */
    void attachPhotoCache(PhotoCipherCache cache){
        if(cache==null)throw new IllegalArgumentException("Photo cache required");
        if(!available()||!photoCache.compareAndSet(null,cache)){cache.close();return;}
        if(!available()&&photoCache.compareAndSet(cache,null))cache.close();
    }
    void cacheQueuedPhoto(Binding expected,String rowId,byte[] encrypted,int clearBytes){
        PhotoCipherCache cache=photoCache.get();if(cache==null)return;
        try{requireActive();expected.require(enrollment.localSessionForCustody());cache.put(rowId,encrypted,clearBytes+MediaCipher.OVERHEAD_BYTES);}
        catch(Exception ignored){}
    }
    private byte[] cachedPhoto(PhotoCipherCache cache,String rowId,int length)throws IOException{
        if(cache==null)return null;
        return cache.get(rowId,length);
    }
    void previewPhoto(Binding expected,String conversation,String messageId,String authenticatedContent){
        MEDIA.execute(()->{
            byte[] encrypted=null,clear=null;Bitmap bitmap=null;boolean delivered=false;
            try{
                requireActive();expected.require(enrollment.localSessionForCustody());
                try(VerifiedFileAttachment descriptor=VerifiedFileAttachment.parseMedia(authenticatedContent,node.authority)){
                    if(descriptor.kind()!=VerifiedFileAttachment.Kind.PHOTO)throw new SecurityException("Not a photo message");
                    PhotoCipherCache cache=photoCache.get();
                    if(cache!=null){try{encrypted=cachedPhoto(cache,messageId,descriptor.clearBytes()+MediaCipher.OVERHEAD_BYTES);}catch(IOException ignored){}}
                    if(encrypted!=null){
                        try{clear=MediaCipher.decrypt(descriptor,encrypted);}
                        catch(SecurityException corrupt){Arrays.fill(encrypted,(byte)0);encrypted=null;try{cache.remove(messageId);}catch(IOException ignored){}}
                    }
                    // A valid encrypted cache entry works offline. Only a miss
                    // needs fresh signed node/session establishment and network.
                    if(encrypted==null)try(AccountEnrollment.DeviceContext context=enrollment.openDeviceContext();
                        FileAttachmentApi api=new FileAttachmentApi(node,pin,context.session,context.signingSeed)){
                        requireActive();expected.require(context.session);
                        encrypted=api.download(descriptor);clear=MediaCipher.decrypt(descriptor,encrypted);
                    }
                    bitmap=PhotoPreparation.authenticatedPreview(descriptor,clear);
                    requireActive();expected.require(enrollment.localSessionForCustody());
                    if(cache!=null){try{cache.put(messageId,encrypted,descriptor.clearBytes()+MediaCipher.OVERHEAD_BYTES);}catch(IOException ignored){}}
                    requireActive();expected.require(enrollment.localSessionForCustody());
                    port.photoPreview(conversation,messageId,bitmap);delivered=true;bitmap=null;
                }
            }catch(Exception ignored){}
            finally{
                if(clear!=null)Arrays.fill(clear,(byte)0);if(encrypted!=null)Arrays.fill(encrypted,(byte)0);
                if(bitmap!=null)bitmap.recycle();
                if(!delivered)port.photoPreview(conversation,messageId,null);
            }
        });
    }
    /** Transfer ownership of the exact user-confirmed microphone take. */
    void stageVoice(Binding expected,String conversation,VoicePreparation.Prepared prepared,long requestToken){
        if(prepared==null)throw new IllegalArgumentException("Voice recording required");
        if(!available()){prepared.close();port.voiceStageResult(conversation,requestToken,StageResult.REJECTED_CONSUMED);return;}
        // Bound in-memory pending take; cancellation/revoke closes immediately,
        // even if an earlier transfer occupies the media worker.
        if(!pendingVoice.compareAndSet(null,prepared)){prepared.close();port.voiceStageResult(conversation,requestToken,StageResult.REJECTED_CONSUMED);return;}
        if(!available()&&pendingVoice.compareAndSet(prepared,null)){prepared.close();port.voiceStageResult(conversation,requestToken,StageResult.REJECTED_CONSUMED);return;}
        MEDIA.execute(()->{
            byte[] clear=null,ciphertext=null;StageResult result=StageResult.REJECTED_CONSUMED;String id=UUID.randomUUID().toString();
            if(pendingVoice.compareAndSet(prepared,null))try(VoicePreparation.Prepared owned=prepared){
                requireActive();AccountApi.Session local=enrollment.localSessionForCustody();expected.require(local);
                clear=owned.copyBytes();int duration=VoicePreparation.validateAuthenticated(clear,owned.durationMillis());double[] waveform=owned.waveform();
                MediaDraftStore store=new MediaDraftStore(app,local);
                try(MediaCipher.Sealed sealed=MediaCipher.encrypt(clear)){
                    requireActive();expected.require(enrollment.localSessionForCustody());ciphertext=sealed.ciphertext();
                    store.stageVoice(id,conversation,"voice.m4a",sealed.clearBytes(),ciphertext,sealed.exportVaultMetadata(),duration,waveform);
                }
                result=StageResult.ACCEPTED;
            }catch(MediaDraftStore.UncertainStage uncertain){result=StageResult.UNCERTAIN;}catch(Exception ignored){}
            finally{if(clear!=null)Arrays.fill(clear,(byte)0);if(ciphertext!=null)Arrays.fill(ciphertext,(byte)0);}
            port.voiceStageResult(conversation,requestToken,result);
            if(result==StageResult.ACCEPTED){port.changed();drain(expected,id);}else if(result==StageResult.UNCERTAIN)port.changed();else port.transferError(conversation);
        });
    }
    private void clearPendingVoice(){VoicePreparation.Prepared take=pendingVoice.getAndSet(null);if(take!=null)take.close();}
    /** Load fully authenticated bounded audio; source ownership transfers to
     * coordinator only after current enrollment recheck. Caller closes stale callbacks. */
    void cancelVoiceLoad(long requestToken){voiceLoadToken.compareAndSet(requestToken,Long.MIN_VALUE);}
    private void requireVoiceLoad(long requestToken)throws IOException{requireActive();if(voiceLoadToken.get()!=requestToken)throw new IOException("Voice playback request canceled");}
    void loadVoice(Binding expected,String conversation,String messageId,String authenticatedContent,long requestToken){
        if(requestToken==Long.MIN_VALUE)throw new IllegalArgumentException("Voice request token required");
        voiceLoadToken.set(requestToken);
        MEDIA.execute(()->{
            byte[] encrypted=null,clear=null;MediaDataSource audio=null;boolean delivered=false;
            try{
                requireVoiceLoad(requestToken);expected.require(enrollment.localSessionForCustody());
                try(VerifiedFileAttachment descriptor=VerifiedFileAttachment.parseMedia(authenticatedContent,node.authority)){
                    boolean music=descriptor.kind()==VerifiedFileAttachment.Kind.MUSIC;
                    if(!music&&descriptor.kind()!=VerifiedFileAttachment.Kind.VOICE)throw new SecurityException("Not a supported audio message");
                    PhotoCipherCache cache=photoCache.get();int size=descriptor.clearBytes()+MediaCipher.OVERHEAD_BYTES;
                    if(cache!=null)try{encrypted=cache.get(messageId,size);}catch(IOException ignored){}
                    if(encrypted!=null)try{clear=MediaCipher.decrypt(descriptor,encrypted);}catch(SecurityException corrupt){Arrays.fill(encrypted,(byte)0);encrypted=null;try{cache.remove(messageId);}catch(IOException ignored){}}
                    if(encrypted==null)try(AccountEnrollment.DeviceContext context=enrollment.openDeviceContext();FileAttachmentApi api=new FileAttachmentApi(node,pin,context.session,context.signingSeed)){
                        requireVoiceLoad(requestToken);expected.require(context.session);encrypted=api.download(descriptor);clear=MediaCipher.decrypt(descriptor,encrypted);
                    }
                    requireVoiceLoad(requestToken);MusicPreparation.Info musicInfo=null;
                    if(music){try(MusicPreparation.Loaded loaded=MusicPreparation.loadAuthenticated(clear,descriptor.durationMillis())){musicInfo=loaded.info;audio=loaded.takeSource();}}
                    else audio=VoicePreparation.authenticatedSource(clear,descriptor.durationMillis());
                    requireVoiceLoad(requestToken);expected.require(enrollment.localSessionForCustody());
                    if(cache!=null)try{cache.put(messageId,encrypted,size);}catch(IOException ignored){}
                    requireVoiceLoad(requestToken);expected.require(enrollment.localSessionForCustody());
                    port.audioLoaded(conversation,messageId,requestToken,audio,descriptor.durationMillis(),music,musicInfo);delivered=true;audio=null;
                }
            }catch(Exception ignored){}
            finally{if(encrypted!=null)Arrays.fill(encrypted,(byte)0);if(clear!=null)Arrays.fill(clear,(byte)0);if(audio!=null)try{audio.close();}catch(IOException ignored){}if(!delivered)port.audioLoaded(conversation,messageId,requestToken,null,0,false);}
        });
    }
    /** User selected an actual MediaStore track; revalidate exact bounded
     * stream and declared duration before encrypting and durable staging. */
    void stageMusic(Binding expected,String conversation,Uri source,String fileName,long declared,String caption,int expectedDurationMillis){
        MEDIA.execute(()->{
            byte[] clear=null,ciphertext=null;StageResult result=StageResult.REJECTED;String id=UUID.randomUUID().toString();
            try{
                requireActive();AccountApi.Session local=enrollment.localSessionForCustody();expected.require(local);
                MediaDraftStore store=new MediaDraftStore(app,local);clear=read(source,declared);
                MusicPreparation.Info info=MusicPreparation.validate(clear,expectedDurationMillis);
                try(MediaCipher.Sealed sealed=MediaCipher.encrypt(clear)){
                    requireActive();expected.require(enrollment.localSessionForCustody());ciphertext=sealed.ciphertext();
                    store.stageMusic(id,conversation,safeName(fileName),caption==null?"":caption,sealed.clearBytes(),ciphertext,sealed.exportVaultMetadata(),info.durationMillis);
                }
                result=StageResult.ACCEPTED;
            }catch(MediaDraftStore.UncertainStage uncertain){result=StageResult.UNCERTAIN;}catch(Exception ignored){}
            finally{if(clear!=null)Arrays.fill(clear,(byte)0);if(ciphertext!=null)Arrays.fill(ciphertext,(byte)0);}
            port.stageResult(conversation,result);
            if(result==StageResult.ACCEPTED){port.changed();drain(expected,id);}
            else if(result==StageResult.UNCERTAIN)port.changed();else port.transferError(conversation);
        });
    }
    void stage(Binding expected,String conversation,Uri source,String fileName,long declared,String caption){
        MEDIA.execute(()->{
            byte[] clear=null,ciphertext=null;StageResult result=StageResult.REJECTED;String id=UUID.randomUUID().toString();
            try{
                requireActive();
                AccountApi.Session local=enrollment.localSessionForCustody();expected.require(local);
                MediaDraftStore store=new MediaDraftStore(app,local);clear=read(source,declared);
                try(MediaCipher.Sealed sealed=MediaCipher.encrypt(clear)){
                    requireActive();expected.require(enrollment.localSessionForCustody());
                    ciphertext=sealed.ciphertext();
                    store.stage(id,conversation,safeName(fileName),caption==null?"":caption,sealed.clearBytes(),ciphertext,sealed.exportVaultMetadata());
                }
                result=StageResult.ACCEPTED;
            }catch(MediaDraftStore.UncertainStage uncertain){result=StageResult.UNCERTAIN;}
            catch(Exception ignored){}
            finally{if(clear!=null)Arrays.fill(clear,(byte)0);if(ciphertext!=null)Arrays.fill(ciphertext,(byte)0);}
            port.stageResult(conversation,result);
            if(result==StageResult.ACCEPTED){port.changed();drain(expected,id);}
            else if(result==StageResult.UNCERTAIN)port.changed();
            else port.transferError(conversation);
        });
    }
    void resume(Binding expected){
        if(closed.get()||revoked.get()||!resumePending.compareAndSet(false,true))return;
        MEDIA.execute(()->{try{drain(expected,null);}finally{resumePending.set(false);}});
    }
    void retry(Binding expected,String id){
        MEDIA.execute(()->{
            try{
                requireActive();AccountApi.Session local=enrollment.localSessionForCustody();expected.require(local);
                MediaDraftStore store=new MediaDraftStore(app,local);store.setFailed(id,false);port.changed();
            }catch(Exception e){port.transferError(null);return;}
            drain(expected,id);
        });
    }
    private void drain(Binding expected,String only){
        try{
            requireActive();AccountApi.Session local=enrollment.localSessionForCustody();expected.require(local);
            MediaDraftStore store=new MediaDraftStore(app,local);store.cleanOrphans();
            for(MediaDraftStore.Draft draft:store.drafts()){
                if(only!=null&&!only.equals(draft.id)||draft.failed)continue;
                requireActive();expected.require(enrollment.localSessionForCustody());
                byte[] ciphertext=null;boolean attempted=false;
                try{
                    if(draft.content==null){
                        // Use fresh scoped credentials for each actual upload. If
                        // refresh is offline, leave the durable draft pending.
                        try(AccountEnrollment.DeviceContext context=enrollment.openDeviceContext();
                                FileAttachmentApi api=new FileAttachmentApi(node,pin,context.session,context.signingSeed)){
                            expected.require(context.session);requireActive();attempted=true;
                            ciphertext=store.ciphertext(draft);
                            try(MediaCipher.Sealed sealed=MediaCipher.restoreFromVault(ciphertext,draft.vaultAuthenticatedSeal())){
                                FileAttachmentApi.Receipt receipt=api.upload(draft.conversation,ciphertext,draft.clearBytes);
                                String wire=draft.photo?VerifiedFileAttachment.encodePhoto(draft.caption,receipt.url,node.authority,sealed,draft.mime,draft.width,draft.height):draft.voice?VerifiedFileAttachment.encodeVoice(draft.caption,draft.name,receipt.url,node.authority,sealed,draft.durationMillis,draft.waveform):draft.music?VerifiedFileAttachment.encodeMusic(draft.caption,draft.name,receipt.url,node.authority,sealed,draft.durationMillis,draft.waveform):draft.video?VerifiedFileAttachment.encodeVideo(draft.caption,draft.name,receipt.url,node.authority,sealed,draft.width,draft.height,draft.durationMillis):VerifiedFileAttachment.encode(draft.caption,draft.name,receipt.url,node.authority,sealed);
                                // A closed Activity may have a successor; preserve
                                // its confirmed receipt if the device remains enrolled.
                                if(revoked.get())throw new SecurityException("File transfer authorization ended");
                                expected.require(enrollment.localSessionForCustody());
                                store.uploaded(draft.id,wire);
                            }
                        }
                    }
                    port.ready(draft.id,draft.conversation);
                }catch(Exception e){
                    if(attempted&&!revoked.get()){try{expected.require(enrollment.localSessionForCustody());store.setFailed(draft.id,true);}catch(Exception ignored){}}
                    port.transferError(draft.conversation);
                }finally{if(ciphertext!=null)Arrays.fill(ciphertext,(byte)0);}
                port.changed();
            }
        }catch(Exception ignored){}
    }
    void export(Binding expected,String conversation,String messageId,String authenticatedContent,Uri destination){
        MEDIA.execute(()->{
            byte[] encrypted=null,clear=null;boolean ok=false;
            try{
                requireActive();expected.require(enrollment.localSessionForCustody());contentUri(destination);
                try(AccountEnrollment.DeviceContext context=enrollment.openDeviceContext();
                    FileAttachmentApi api=new FileAttachmentApi(node,pin,context.session,context.signingSeed);
                    VerifiedFileAttachment descriptor=VerifiedFileAttachment.parseMedia(authenticatedContent,node.authority)){
                requireActive();expected.require(context.session);contentUri(destination);
                encrypted=api.download(descriptor);clear=MediaCipher.decrypt(descriptor,encrypted);
                if(descriptor.kind()==VerifiedFileAttachment.Kind.PHOTO)PhotoPreparation.validateAuthenticated(descriptor,clear);
                else if(descriptor.kind()==VerifiedFileAttachment.Kind.VOICE)VoicePreparation.validateAuthenticated(clear,descriptor.durationMillis());
                else if(descriptor.kind()==VerifiedFileAttachment.Kind.MUSIC)MusicPreparation.validate(clear,descriptor.durationMillis());
                else if(descriptor.kind()==VerifiedFileAttachment.Kind.VIDEO)VideoPreparation.validate(clear,descriptor.width(),descriptor.height(),descriptor.durationMillis());
                // Recheck local enrollment before touching user-selected
                // plaintext destination and serialize with explicit signout.
                expected.require(enrollment.localSessionForCustody());requireActive();
                Operation op=beginLocal();
                try(ProcessExportBarrier.Guard barrier=EXPORT_BARRIER.enter(op::cancel); Operation ignored=op){
                        requireActive();expected.require(enrollment.localSessionForCustody());op.check();
                        ParcelFileDescriptor dest=app.getContentResolver().openFileDescriptor(destination,"wt",op.signal);
                        if(dest==null)throw new IOException("Export destination unavailable");
                        op.attach(dest);
                        try(OutputStream out=new ParcelFileDescriptor.AutoCloseOutputStream(dest)){
                            for(int offset=0;offset<clear.length;){
                                op.check();requireActive();int count=Math.min(8192,clear.length-offset);
                                out.write(clear,offset,count);offset+=count;
                            }
                            op.check();requireActive();out.flush();
                        }
                        op.check();ok=true;
                }finally{localOperation.compareAndSet(op,null);}
                }
            }catch(Exception ignored){}
            finally{
                if(clear!=null)Arrays.fill(clear,(byte)0);
                if(encrypted!=null)Arrays.fill(encrypted,(byte)0);
                port.exportResult(conversation,messageId,ok);
            }
        });
    }
}

