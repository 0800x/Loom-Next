package io.loom.next.session;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.os.Handler;
import android.net.Uri;
import android.os.Looper;
import io.loom.next.auth.DirectMessageCodec;
import io.loom.next.auth.VerifiedFileAttachment;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.session.core.R;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

/** Authenticated, direct-text-only client controller. All transport, trust and
 * encrypted persistence are serialized off the UI thread. No sample data. */
public final class LoomMessengerCoordinator implements AutoCloseable {
    /** Actual immutable snapshots; view implementations must render only these. */
    public enum Status { QUEUED,SENDING,SENT,DELIVERED,READ,FAILED,RECEIVED }
    public static final class ChatRow {
        public final String id,title,preview;public final long epochMillis;public final int unreadCount;
        public ChatRow(String id,String title,String preview,long epochMillis,int unreadCount){this.id=id;this.title=title;this.preview=preview;this.epochMillis=epochMillis;this.unreadCount=unreadCount;}
    }
    public static final class ContactRow {
        public final String address,displayName,conversationId;public final boolean blocked;
        ContactRow(String address,String displayName,String conversationId,boolean blocked){
            this.address=address;this.displayName=displayName;this.conversationId=conversationId;this.blocked=blocked;
        }
    }
    public enum AttachmentKind { FILE,PHOTO,VOICE,MUSIC,VIDEO }
    public enum AttachmentState { AVAILABLE,TRANSFERRING,FAILED,SAVED,UNAVAILABLE }
    /** Presentation metadata only: no capability URL, file key or raw content. */
    public static final class AttachmentRow {
        public final String displayName,status;public final long sizeBytes;public final AttachmentState state;
        public final int progressPercent;
        public final AttachmentKind kind;public final Bitmap preview;public final String mime;
        public final int durationMillis,width,height;public final double[] waveform;public final MusicPreparation.Info musicInfo;
        AttachmentRow(String displayName,long sizeBytes,AttachmentState state,int progressPercent,String status){this(displayName,sizeBytes,state,progressPercent,status,AttachmentKind.FILE,null,null);}
        AttachmentRow(String displayName,long sizeBytes,AttachmentState state,int progressPercent,String status,AttachmentKind kind,Bitmap preview,String mime){
            this(displayName,sizeBytes,state,progressPercent,status,kind,preview,mime,0,new double[0]);
        }
        AttachmentRow(String displayName,long sizeBytes,AttachmentState state,int progressPercent,String status,AttachmentKind kind,Bitmap preview,String mime,int durationMillis,double[] waveform){
            this(displayName,sizeBytes,state,progressPercent,status,kind,preview,mime,durationMillis,waveform,null);
        }
        AttachmentRow(String displayName,long sizeBytes,AttachmentState state,int progressPercent,String status,AttachmentKind kind,Bitmap preview,String mime,int durationMillis,double[] waveform,MusicPreparation.Info musicInfo){
            this(displayName,sizeBytes,state,progressPercent,status,kind,preview,mime,durationMillis,waveform,musicInfo,0,0);
        }
        AttachmentRow(String displayName,long sizeBytes,AttachmentState state,int progressPercent,String status,AttachmentKind kind,Bitmap preview,String mime,int durationMillis,double[] waveform,MusicPreparation.Info musicInfo,int width,int height){
            this.displayName=displayName;this.sizeBytes=sizeBytes;this.state=state;this.progressPercent=progressPercent;this.status=status;this.kind=kind;this.preview=preview;this.mime=mime;this.durationMillis=durationMillis;this.waveform=waveform.clone();this.musicInfo=musicInfo;this.width=width;this.height=height;
        }
    }
    /** Local, verified quoted-message projection. The targetId is an opaque
     * local row ID, never a server message ID or a media capability. */
    public static final class ReplyRow {
        public final String targetId,sender,preview;
        public ReplyRow(String targetId,String sender,String preview){this.targetId=targetId;this.sender=sender;this.preview=preview;}
    }
    public enum LocationStatus { STATIC,FORWARDED_SNAPSHOT,UNKNOWN,ACTIVE,STALE,STOPPED,EXPIRED }
    public static final class LocationRow {
        public final double latitude,longitude;public final long reportedAtMillis,expiresAtMillis;public final LocationStatus state;public final boolean canOpenMaps,canStop;
        LocationRow(double lat,double lon,long at,long expires,LocationStatus state,boolean open){latitude=lat;longitude=lon;reportedAtMillis=at;expiresAtMillis=expires;this.state=state;canOpenMaps=open;canStop=false;}
        @Override public String toString(){return "LocationRow[private]";}
    }
    public enum ControlAction { REACT, EDIT, DELETE }
    public static final class ReactionRow {public final String emoji;public final int count;public final boolean mine;ReactionRow(String emoji,int count,boolean mine){this.emoji=emoji;this.count=count;this.mine=mine;}}
    public static final class MessageRow {
        public final String id,text;public final long epochMillis;public final boolean outgoing;public final Status status;public final AttachmentRow attachment;
        public final boolean canReply,forwarded,canForward,edited,deleted,canReact,canEdit,canDelete;public final ReplyRow reply;public final List<ReactionRow> reactions;public final LocationRow location;
        public MessageRow(String id,String text,long epochMillis,boolean outgoing,Status status){this(id,text,epochMillis,outgoing,status,null);}
        public MessageRow(String id,String text,long epochMillis,boolean outgoing,Status status,AttachmentRow attachment){this(id,text,epochMillis,outgoing,status,attachment,false,null);}
        public MessageRow(String id,String text,long epochMillis,boolean outgoing,Status status,AttachmentRow attachment,boolean canReply,ReplyRow reply){
            this(id,text,epochMillis,outgoing,status,attachment,canReply,reply,false,false);
        }
        public MessageRow(String id,String text,long epochMillis,boolean outgoing,Status status,AttachmentRow attachment,boolean canReply,ReplyRow reply,boolean forwarded,boolean canForward){
            this(id,text,epochMillis,outgoing,status,attachment,canReply,reply,forwarded,canForward,false,false,false,false,false,Collections.emptyList());
        }
        MessageRow(String id,String text,long epochMillis,boolean outgoing,Status status,AttachmentRow attachment,boolean canReply,ReplyRow reply,boolean forwarded,boolean canForward,boolean edited,boolean deleted,boolean canReact,boolean canEdit,boolean canDelete,List<ReactionRow> reactions){
            this(id,text,epochMillis,outgoing,status,attachment,canReply,reply,forwarded,canForward,edited,deleted,canReact,canEdit,canDelete,reactions,null);
        }
        MessageRow(String id,String text,long epochMillis,boolean outgoing,Status status,AttachmentRow attachment,boolean canReply,ReplyRow reply,boolean forwarded,boolean canForward,boolean edited,boolean deleted,boolean canReact,boolean canEdit,boolean canDelete,List<ReactionRow> reactions,LocationRow location){
            this.id=id;this.text=text;this.epochMillis=epochMillis;this.outgoing=outgoing;this.status=status;this.attachment=attachment;this.canReply=canReply;this.reply=reply;this.forwarded=forwarded;this.canForward=canForward;this.edited=edited;this.deleted=deleted;this.canReact=canReact;this.canEdit=canEdit;this.canDelete=canDelete;this.reactions=Collections.unmodifiableList(new ArrayList<>(reactions));this.location=location;
        }
    }
    public static final class ForwardTarget {
        public final String id,title,address;
        ForwardTarget(String id,String title,String address){this.id=id;this.title=title;this.address=address;}
    }
    public interface Port {
        void showChats(List<ChatRow> chats,boolean loading,CharSequence error);
        void showConversation(String id,CharSequence title,List<MessageRow> messages,boolean loading,CharSequence error,boolean canSend);
        void navigateToConversation(String id,CharSequence title);
        void sendFinished(String id,boolean ok,CharSequence error);
        void clearSensitiveState();
        /** Foreground generic notification signal only; no sender, routing, plaintext or row data. */
        default void privateMessageAvailable() {}
        default void showForwardTargets(String sourceConversation,String sourceRow,List<ForwardTarget> targets,CharSequence error) {}
        default void forwardFinished(String sourceConversation,String sourceRow,String targetConversation,boolean queued,CharSequence error) {}
        default void controlFinished(String conversation,String rowId,ControlAction action,boolean accepted,CharSequence error) {}
        default void directMessageDeleted(String conversation,String rowId) {}
        default void locationSendFinished(String conversation,long token,boolean accepted,CharSequence error) {}
        default void locationPresentation(String conversation,String rowId,long token,boolean openMaps,LocationRow row,CharSequence error) {}
        default void showContacts(List<ContactRow> contacts,boolean loading,CharSequence error) {}
        default void directCapabilitiesChanged(String conversationId,boolean richAllowed,boolean federatedTextOnly) {}
        default void peerPresentationChanged(String conversationId,String displayName,String address,boolean profileAllowed) {}
        default void openPeerProfile(String conversationId,String displayName,String address,String fingerprint,boolean canMessage) {}
        default void accountPresentationChanged(String displayName,String address) {}
        default void openOwnProfileEditor(String displayName) {}
        default void profileEditResult(boolean accepted,String displayName,CharSequence error) {}
        default void fileDraftFinished(String conversation,boolean accepted,boolean clearSelection,CharSequence error) {}
        default void photoSelected(String conversation,String requestId,AttachmentRow photo) {}
        default void videoSelected(String conversation,String requestId,AttachmentRow video) {}
        default void videoLoaded(String conversation,String rowId,long token,AttachmentRow video,VideoPreparation.Loaded loaded){if(loaded!=null)loaded.close();}
        default void voiceStageFinished(String conversation,long token,boolean accepted,CharSequence error) {}
        default void voicePlaybackChanged(String conversation,String messageId,VoiceMessagePlayer.State state,float progress) {}
        /** Optional foreground native media must actually drain before changing credentials. */
        default void beforeEnrollmentChange(Runnable ready){ready.run();}
    }
    private final Activity activity;
    private final DiscoveryVerifier.Verified node;
    private final String pin;
    private final AccountEnrollment enrollment;
    private final Runnable signedOut;
    private final Port view;
    private final LoomFileTransfers files;
    private final VoiceMessagePlayer voicePlayer;
    private volatile String videoRequestedRow;
    private final java.util.HashSet<String> deletionNotified=new java.util.HashSet<>();
    private final java.util.concurrent.atomic.AtomicLong videoAcceptedToken=new java.util.concurrent.atomic.AtomicLong();
    private final java.util.LinkedHashMap<String,Bitmap> videoCovers=new java.util.LinkedHashMap<>(4,0.75f,true);
    private final java.util.concurrent.atomic.AtomicLong videoLoadToken=new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong voiceLoadToken=new java.util.concurrent.atomic.AtomicLong();
    private MediaDraftStore mediaStore;
    private LoomFileTransfers.Binding binding;
    private final java.util.HashMap<String,AttachmentState> exportStates=new java.util.HashMap<>();
    private final java.util.LinkedHashMap<String,MusicPreparation.Info> musicInfo=new java.util.LinkedHashMap<>(8,0.75f,true);
    private final java.util.LinkedHashMap<String,Bitmap> photoPreviews=new java.util.LinkedHashMap<>(8,0.75f,true);
    private final java.util.HashSet<String> photoLoading=new java.util.HashSet<>(),photoFailed=new java.util.HashSet<>();
    private boolean photoCacheAttempted;
    // A process-global serialized worker ensures an activity being recreated cannot
    // race its replacement's encrypted store snapshot. Old operations may finish,
    // but no new controller reads until the previous mutation is durably complete.
    private static final ExecutorService WORKER=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"Loom direct-message worker");t.setDaemon(true);return t;});
    private final Handler main=new Handler(Looper.getMainLooper());
    private final java.util.HashSet<String> blockedPeers=new java.util.HashSet<>();
    private final AtomicBoolean syncRunning=new AtomicBoolean(),promptOpen=new AtomicBoolean();
    private volatile boolean active=true,closed;
    private static final class NoticeEpoch {final ForegroundNotificationPolicy policy=new ForegroundNotificationPolicy();boolean caughtUp;}
    private volatile boolean noticesOptedIn;
    private volatile NoticeEpoch noticeEpoch;
    public void setForegroundNotifications(boolean enabled){noticesOptedIn=enabled;if(!enabled||closed||!active)noticeEpoch=null;else if(noticeEpoch==null)noticeEpoch=new NoticeEpoch();}

    private java.util.concurrent.CompletableFuture<Void> closing;
    private static final java.util.concurrent.ScheduledExecutorService LOCK_DEADLINES=java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r->{Thread t=new Thread(r,"Loom lock cleanup deadline");t.setDaemon(true);return t;});
    private volatile String selected;
    private volatile boolean contactsOpen;
    private String ownDisplayName,ownAddress;
    private ProfileApi.Snapshot profileSnapshot;
    private EncryptedChatStore store;
    private final Runnable tick=new Runnable(){@Override public void run(){if(active&&!closed){synchronize();main.postDelayed(this,8000);}}};
    public LoomMessengerCoordinator(Activity activity,DiscoveryVerifier.Verified node,String pin,AccountEnrollment enrollment,Runnable signedOut,Port view){
        this.activity=activity;this.node=node;this.pin=pin;this.enrollment=enrollment;this.signedOut=signedOut;this.view=java.util.Objects.requireNonNull(view);
        voicePlayer=new VoiceMessagePlayer(r->WORKER.execute(r),(conversation,messageId,state,progress)->ui(()->{if(conversation.equals(selected))view.voicePlaybackChanged(conversation,messageId,state,progress);}));
        files=new LoomFileTransfers(activity,node,pin,enrollment,new LoomFileTransfers.Port(){
            @Override public void stageResult(String conversation,LoomFileTransfers.StageResult result){ui(()->view.fileDraftFinished(conversation,result==LoomFileTransfers.StageResult.ACCEPTED,result!=LoomFileTransfers.StageResult.REJECTED,result==LoomFileTransfers.StageResult.ACCEPTED?null:label(result==LoomFileTransfers.StageResult.UNCERTAIN?R.string.loom_file_stage_uncertain:R.string.loom_file_failed)));}
            @Override public void voiceStageResult(String conversation,long token,LoomFileTransfers.StageResult result){ui(()->view.voiceStageFinished(conversation,token,result==LoomFileTransfers.StageResult.ACCEPTED,result==LoomFileTransfers.StageResult.ACCEPTED?null:label(result==LoomFileTransfers.StageResult.UNCERTAIN?R.string.loom_file_stage_uncertain:R.string.loom_file_failed)));}
            @Override public void audioLoaded(String conversation,String messageId,long token,android.media.MediaDataSource source,int durationMillis,boolean music){audioLoaded(conversation,messageId,token,source,durationMillis,music,null);}
            @Override public void audioLoaded(String conversation,String messageId,long token,android.media.MediaDataSource source,int durationMillis,boolean music,MusicPreparation.Info info){
                boolean current=voiceLoadToken.compareAndSet(token,0);
                if(!current||closed||!active||!conversation.equals(selected)||voicePlayer.generation(conversation,messageId)!=token){if(source!=null)try{source.close();}catch(java.io.IOException ignored){}return;}
                if(music&&info!=null)submit(()->{if(!closed&&active&&conversation.equals(selected)&&voicePlayer.generation(conversation,messageId)==token){musicInfo.put(messageId,info);while(musicInfo.size()>8)musicInfo.remove(musicInfo.keySet().iterator().next());safeRender(null);}});
                voicePlayer.loaded(token,conversation,messageId,source,durationMillis,music);
            }
            @Override public void changed(){submit(()->safeRender(null));}
            @Override public void ready(String id,String conversation){submit(()->queueUploaded(id,conversation));}
            @Override public void transferError(String conversation){submit(()->safeRender(label(R.string.loom_file_failed)));}
            @Override public void videoSelected(String conversation,String requestId,LoomFileTransfers.VideoSelection selection){ui(()->{if(active&&conversation.equals(selected))view.videoSelected(conversation,requestId,videoRow(selection));});}
            @Override public void videoLoaded(String conversation,String rowId,long token,LoomFileTransfers.VideoSelection selection,VideoPreparation.Loaded loaded){
                // A normal UI callback silently drops closed Activities. Explicit ownership cleanup instead.
                main.post(()->{if(closed||!active||!conversation.equals(selected)||!videoLoadToken.compareAndSet(token,0)||activity.isFinishing()||activity.isDestroyed()){if(loaded!=null)loaded.close();return;}videoAcceptedToken.set(token);if(selection!=null&&selection.preview!=null)submit(()->{if(active&&conversation.equals(selected)&&videoAcceptedToken.get()==token){videoCovers.put(rowId,selection.preview);while(videoCovers.size()>3)videoCovers.remove(videoCovers.keySet().iterator().next());safeRender(null);}});view.videoLoaded(conversation,rowId,token,videoRow(selection),loaded);});
            }
            @Override public void photoSelected(String conversation,String requestId,LoomFileTransfers.PhotoSelection selection){
                ui(()->view.photoSelected(conversation,requestId,selection==null?null:new AttachmentRow(selection.name,selection.size,
                    AttachmentState.AVAILABLE,-1,"",AttachmentKind.PHOTO,selection.preview,selection.mime)));
            }
            @Override public void photoPreview(String conversation,String messageId,Bitmap preview){submit(()->{
                photoLoading.remove(messageId);
                if(!conversation.equals(selected))return;
                if(preview==null)photoFailed.add(messageId);
                else {photoFailed.remove(messageId);rememberPhoto(messageId,preview);}
                safeRender(preview==null?label(R.string.loom_photo_preview_failed):null);
            });}
            @Override public void exportResult(String conversation,String messageId,boolean accepted){submit(()->{
                setExportState(messageId,accepted?AttachmentState.SAVED:AttachmentState.FAILED);
                safeRender(accepted?null:label(R.string.loom_file_export_failed));
            });}
        });
    }
    public void start(){active=true;if(noticesOptedIn&&noticeEpoch==null&&!closed)noticeEpoch=new NoticeEpoch();main.removeCallbacks(tick);main.post(tick);submit(()->{
        try{store(enrollment.localSessionForCustody());files.resume(binding);}catch(Exception ignored){}
    });}
    public void pause(){cancelVideoLoad();active=false;noticeEpoch=null;main.removeCallbacks(tick);stopVoicePlayback();}
    private void ui(Runnable r){main.post(()->{if(!closed&&!activity.isFinishing()&&!activity.isDestroyed())r.run();});}
    private String label(int res){return activity.getString(res);}
    private void submit(Runnable r){if(!closed)WORKER.submit(()->{if(!closed)r.run();});}
    private EncryptedChatStore store(AccountApi.Session session)throws Exception{
        if(binding==null)binding=new LoomFileTransfers.Binding(session);else binding.require(session);
        if(store==null)store=new EncryptedChatStore(activity,session);
        if(mediaStore==null){try{mediaStore=new MediaDraftStore(activity,session);}catch(Exception ignored){}}
        if(!photoCacheAttempted){photoCacheAttempted=true;try{files.attachPhotoCache(new PhotoCipherCache(activity,session));}catch(Exception ignored){}}
        return store;
    }
    private ChatApi api(AccountEnrollment.DeviceContext context){return new ChatApi(node,pin,context.session,context.signingSeed);}
    private ChatApi.Peer own(ChatApi api,AccountEnrollment.DeviceContext context)throws Exception{
        ChatApi.Peer own=api.resolvePeer(context.session.address);
        own.requirePin(context.session.identityId,context.identityPublicKey);
        if(!context.local.fingerprint.equals(own.requireDevice(context.session.deviceId).fingerprint))throw new SecurityException("Local device key differs from publication");
        if(!java.util.Objects.equals(ownDisplayName,own.displayName)||!java.util.Objects.equals(ownAddress,own.address)){
            ownDisplayName=own.displayName;ownAddress=own.address;
            ui(()->view.accountPresentationChanged(own.displayName,own.address));
        }
        return own;
    }
    private ChatApi.Peer trusted(ChatApi api,String address)throws Exception{
        try{
            ChatApi.Peer peer=api.resolveDirectPeer(address);
            if(!store.isPinned(peer.address,peer.identityId,peer.publicKey,peer.nodeId))throw new SecurityException("Unverified contact");
            blockedPeers.remove(address);return peer;
        }catch(SecurityException e){blockedPeers.add(address);throw e;}catch(ChatApi.HttpError e){if(!local(address)&&(e.status==400||e.status==403||e.status==404||e.status==409))blockedPeers.add(address);throw e;}
    }
    private String address(String raw){
        String s=raw.trim().toLowerCase(Locale.ROOT);
        if(!s.startsWith("@"))s="@"+s;
        if(!s.contains(":"))s=s+":"+node.authority;
        return FederatedAddress.parse(s).canonical;
    }
    private boolean validAddress(String address){try{FederatedAddress.parse(address);return true;}catch(Exception invalid){return false;}}
    private boolean local(String address){try{return FederatedAddress.isLocal(address,node.authority);}catch(Exception invalid){return false;}}
    public boolean localRichAddress(String address){return local(address);}
    private boolean richConversation(JSONObject c)throws Exception{return c!=null&&local(c.getString("peer"))&&store.pinFor(c.getString("peer"))!=null&&!blockedPeers.contains(c.getString("peer"));}
    public boolean attachmentsAllowed(){return files.available();}
    public void refreshChats(){cancelVideoLoad();stopVoicePlayback();selected=null;submit(()->{deletionNotified.clear();videoCovers.clear();musicInfo.clear();photoPreviews.clear();photoLoading.clear();photoFailed.clear();});synchronize();}
    public void refreshContacts(){cancelVideoLoad();stopVoicePlayback();contactsOpen=true;selected=null;submit(()->{musicInfo.clear();videoCovers.clear();try{renderContacts(null);}catch(Exception e){ui(()->view.showContacts(Collections.emptyList(),false,label(R.string.loom_chat_connection_error)));}synchronize();});}
    public void closeContacts(){contactsOpen=false;}
    public void refreshMessages(String conversationId){if(!java.util.Objects.equals(selected,conversationId)){cancelVideoLoad();stopVoicePlayback();submit(()->{musicInfo.clear();videoCovers.clear();});}selected=conversationId;synchronize();}
    private void synchronize(){
        if(closed||!active||!syncRunning.compareAndSet(false,true))return;
        final NoticeEpoch notices=noticeEpoch;
        submit(()->{
            final java.util.LinkedHashSet<String> freshRows=new java.util.LinkedHashSet<>();
            try(AccountEnrollment.DeviceContext context=enrollment.openDeviceContext();ChatApi api=api(context)){
                store(context.session);
                ChatApi.Peer own=own(api,context);
                for(ChatApi.Conversation c:api.listConversations()){
                    if("direct".equals(c.kind)&&validAddress(c.peerAddress)&&!c.peerAddress.equals(context.session.address)){
                        JSONObject existing=store.conversation(c.id);
                        String title=existing==null?c.peerAddress:existing.getString("title");
                        store.conversation(c.id,c.peerAddress,title);
                    }
                }
                // Small pages and bounded iterations; persist event+cursor before processing.
                processEvents(api,own,context,java.util.Collections.emptySet(),freshRows);
                int pageSize=3;boolean caughtUp=false;
                for(int pageNumber=0;pageNumber<4;pageNumber++){
                    ChatApi.SyncPage page=api.sync(store.cursor(),pageSize);
                    ArrayList<JSONObject> rows=new ArrayList<>();
                    java.util.HashSet<String> freshEvents=new java.util.HashSet<>();
                    if(notices!=null&&notices.caughtUp&&notices==noticeEpoch){
                        java.util.HashSet<String> staged=new java.util.HashSet<>();for(JSONObject old:store.events())staged.add(old.getString("eventId"));
                        for(ChatApi.Event e:page.events)if("message.created".equals(e.kind)&&!staged.contains(e.eventId))freshEvents.add(e.eventId);
                    }
                    for(ChatApi.Event e:page.events)rows.add(new JSONObject().put("eventId",e.eventId).put("kind",e.kind).put("order",e.order).put("payload",e.payload));
                    try{if(!rows.isEmpty()||!page.nextCursor.equals(store.cursor()))store.stage(page.nextCursor,rows);}
                    catch(EncryptedChatStore.StorageFull full){if(pageSize>1){pageSize=1;pageNumber--;continue;}throw full;}
                    processEvents(api,own,context,freshEvents,freshRows);
                    if(!page.hasMore){caughtUp=true;break;}
                }
                flush(api,own,context);
                // The v1 receipt endpoint keys by client ID only. Don't acknowledge
                // until caught up with currently available events; known collisions
                // in pending or quarantined messages are excluded by the store.
                if(caughtUp){
                    List<String> acks=store.pendingAcks();if(!acks.isEmpty()){api.ackReceived(acks);store.acknowledge(acks);}
                    String id=selected;
                    if(active&&id!=null)markRead(api,id);
                    finishNoticeBatch(notices,freshRows,context.session);
                }
                render(null);files.resume(binding);
            }catch(EncryptedChatStore.StorageFull e){safeRender(label(R.string.loom_chat_storage_full));}
            catch(SecurityException e){safeRender(label(R.string.loom_chat_security_blocked));}
            catch(Exception e){safeRender(label(R.string.loom_chat_connection_error));}
            finally{syncRunning.set(false);}
        });
    }
    /** Worker only; no new alert on incomplete sync, old pinned/staged events, or historical catchup.
     * Delay decision until all current controls are folded; a tombstone never alerts. */
    private void finishNoticeBatch(NoticeEpoch epoch,java.util.Set<String> freshRows,AccountApi.Session scope){
        if(epoch==null||epoch!=noticeEpoch||!active||closed||!noticesOptedIn)return;
        try{
            if(!epoch.caughtUp){for(JSONObject old:store.messages())epoch.policy.shouldNotify(old,false,false,true,false,false);epoch.policy.caughtUp();epoch.caughtUp=true;return;}
            java.util.HashSet<String> candidateConversations=new java.util.HashSet<>();
            for(String rowId:freshRows){JSONObject m=store.message(rowId);if(m==null)continue;String conversation=m.getString("conversation");if(m.getLong("order")<=store.readOrder(conversation)||store.isDeleted(conversation,rowId))continue;
                JSONObject c=store.conversation(conversation);if(c==null||blockedPeers.contains(c.getString("peer")))continue;
                // No notification for a live update, invalid location or previous session anchor.
                String wire=m.getString("text");if(wire.startsWith(LoomContentProjection.PREFIX)){
                    io.loom.next.auth.LocationContentCodec.Point point=io.loom.next.auth.LocationContentCodec.decode(wire);
                    if(point==null&&LoomContentProjection.forwardableText(wire)==null){try(VerifiedFileAttachment ignored=VerifiedFileAttachment.parseMedia(wire,node.authority)){}catch(RuntimeException malformed){continue;}}
                    if(point!=null&&point.kind==io.loom.next.auth.LocationContentCodec.Kind.LIVE){boolean anchor=false;for(LocationFold.Anchor a:LocationFold.fromStore(store,scope,conversation,0).anchors)if(a.rowId.equals(rowId)&&a.status!=LocationFold.Status.STOPPED&&a.status!=LocationFold.Status.EXPIRED)anchor=true;if(!anchor)continue;}
                }
                boolean muted=c.optBoolean("muted",false)||c.optBoolean("isMuted",false);
                if(epoch.policy.shouldNotify(m,true,true,conversation.equals(selected),muted,false))candidateConversations.add(conversation);
            }
            // No raw sender or even conversation identifier crosses the host notification boundary.
            if(!candidateConversations.isEmpty()){final java.util.Set<String> internal=java.util.Collections.unmodifiableSet(candidateConversations);ui(()->{if(epoch==noticeEpoch&&active&&noticesOptedIn&&internal.stream().anyMatch(c->!c.equals(selected)))view.privateMessageAvailable();});}
        }catch(Exception invalidOrUnavailable){/* Notification is optional; never break delivery/custody. */}
    }
    private void processEvents(ChatApi api,ChatApi.Peer own,AccountEnrollment.DeviceContext context,java.util.Set<String> freshEvents,java.util.Set<String> freshRows)throws Exception{
        HashMap<String,ChatApi.Peer> peers=new HashMap<>();
        List<JSONObject> events=store.events();
        Collections.sort(events,(a,b)->Long.compare(a.optLong("order"),b.optLong("order")));
        for(JSONObject row:events){
            String eventId=row.getString("eventId"),kind=row.getString("kind");
            JSONObject p=row.getJSONObject("payload");
            try{
                if("message.delivered".equals(kind)||"message.read".equals(kind)){
                    if("message.delivered".equals(kind)&&!"recipient-device".equals(p.optString("deliveryEvidence"))){store.discardEvent(eventId);continue;}
                    JSONObject outgoing=store.outgoing(p.getString("clientId"));
                    if(outgoing!=null){JSONObject c=store.conversation(outgoing.getString("conversation"));
                        if(c!=null&&!local(c.getString("peer"))&&("message.read".equals(kind)||!c.getString("peer").equals(p.optString("recipientAddress")))){store.discardEvent(eventId);continue;}}
                    store.receipt(eventId,p.getString("clientId"),p.getString("messageId"),"message.read".equals(kind));continue;
                }
                String type=p.optString("type");if(!"TEXT".equals(type)&&!"SYSTEM".equals(type)||!DirectMessageCodec.PROTOCOL_VERSION.equals(p.optString("protocolVersion"))){store.quarantine(eventId,"unsupported-message");continue;}
                String conversation=p.getString("conversationId"), sender=p.getString("senderAddress");
                JSONObject c=store.conversation(conversation);
                if(c==null)continue; // next list sync may discover recipient-side conversation ID
                String peerAddress=c.getString("peer");
                if(store.pinFor(peerAddress)==null)continue; // require explicit identity confirmation
                ChatApi.Peer peer=peers.get(peerAddress);
                if(peer==null){peer=trusted(api,peerAddress);peers.put(peerAddress,peer);}
                ChatApi.Event event=ChatApi.Event.restore(kind,p,row.getLong("order"),eventId);
                if(peer.federated&&!"TEXT".equals(type))throw new SecurityException("Federated text only");
                String text="SYSTEM".equals(type)?api.decryptControl(event,own,peer,context.agreementSeed):api.decryptText(event,own,peer,context.agreementSeed);
                String ciphertext=p.getString("ciphertext");
                DirectMessageCodec.Header header=DirectMessageCodec.inspect(ciphertext);
                long order=p.getLong("serverOrder");if(order<1)throw new SecurityException("Invalid message order");
                String clientId=p.getString("clientId"),messageId=p.getString("id");
                if(clientId.isEmpty()||clientId.length()>256||messageId.isEmpty()||messageId.length()>256)throw new SecurityException("Invalid message identifier");
                String rowKey=header.senderIdentityId+"|"+clientId;
                boolean newIncoming=false;if(freshEvents.contains(eventId)&&"TEXT".equals(type)&&!sender.equals(context.session.address))try{newIncoming=store.message(rowKey)==null;}catch(Exception ignored){/* optional alert cannot affect message custody */}
                boolean committed=store.receiveTyped(eventId,conversation,header.senderIdentityId,clientId,messageId,ciphertext,header.signature,
                     text,sender.equals(context.session.address),order,timestamp(p.getString("createdAt")),header.replyToMessageId,type);
                if(committed&&newIncoming)freshRows.add(rowKey);
            }catch(SecurityException|IllegalArgumentException|org.json.JSONException invalid){
                // Cryptographic failures are never rendered or acknowledged. Keep the
                // original staged encrypted event for audit, don't spin on it forever.
                store.quarantine(eventId,"authentication-or-format-failed");
            }
        }
    }
    private void flush(ChatApi api,ChatApi.Peer own,AccountEnrollment.DeviceContext context)throws Exception{
        List<JSONObject> rows=store.queued();Collections.sort(rows,(a,b)->Long.compare(a.optLong("time"),b.optLong("time")));
        int count=0;
        for(JSONObject m:rows){
            if(++count>10)break;
            String id=m.getString("clientId"),conversation=m.getString("conversation");
            JSONObject c=store.conversation(conversation);
            if(c==null){failQueuedRow(m);continue;}
            ChatApi.Peer peer;
            try{peer=trusted(api,c.getString("peer"));}
            catch(SecurityException blocked){failQueuedRow(m);continue;}
            catch(ChatApi.HttpError lookup){if(lookup.status==404||!local(c.getString("peer"))&&(lookup.status==400||lookup.status==403||lookup.status==409)){blockedPeers.add(c.getString("peer"));failQueuedRow(m);continue;}throw lookup;}
            ChatApi.Peer freshOwn=own(api,context);
            if(!ChatApi.deviceSet(freshOwn,peer).equals(m.getString("deviceSet"))){
                // Do not deliver old ciphertext after active devices change; do not
                // re-encrypt under the same idempotence key. User sees explicit failure.
                failQueuedRow(m);continue;
            }
            String reply=m.isNull("replyId")?null:m.getString("replyId");
            ChatApi.PendingMessage pending=ChatApi.PendingMessage.restore(new JSONObject().put("conversationId",conversation).put("clientId",id).put("ciphertext",m.getString("ciphertext")).put("replyToMessageId",reply==null?JSONObject.NULL:reply).put("deviceSet",m.getString("deviceSet")).put("type",m.optString("type","TEXT")));
            try{
                ChatApi.SendReceipt receipt=peer.federated?api.sendFederatedText(pending,freshOwn,peer,context.agreementSeed):api.send(pending);receipt.requireExactAccepted(pending,context.session);
                store.sent(id,receipt.messageId,receipt.serverOrder,timestamp(receipt.createdAt));
            }catch(SecurityException blocked){blockedPeers.add(c.getString("peer"));failQueuedRow(m);}catch(ChatApi.HttpError error){if(error.status==400||error.status==403||error.status==404||error.status==409)failQueuedRow(m);else throw error;}
        }
    }
    private void failQueuedRow(JSONObject m)throws Exception{store.failQueued(m.getString("clientId"));if(!DirectControlFold.system(m))return;try{io.loom.next.auth.DirectControl control=io.loom.next.auth.DirectControl.parse(m.getString("text"));String conversation=m.getString("conversation"),rowId=null;for(JSONObject row:store.messages())if(conversation.equals(row.getString("conversation"))&&control.target.equals(row.getString("clientId"))){if(rowId!=null)return;rowId=row.getString("id");}if(rowId!=null){String target=rowId;ui(()->view.controlFinished(conversation,target,ControlAction.valueOf(control.op.name()),false,label(R.string.loom_control_failed)));}}catch(SecurityException ignored){}}
    public void openSearch(String query){
        submit(()->{
            try(AccountEnrollment.DeviceContext context=enrollment.openDeviceContext();ChatApi api=api(context)){
                store(context.session);
                ChatApi.Peer peer=api.resolveDirectPeer(address(query));
                if(peer.address.equals(context.session.address))throw new IllegalArgumentException("Choose another user");
                if(store.isPinned(peer.address,peer.identityId,peer.publicKey,peer.nodeId)){blockedPeers.remove(peer.address);openDirect(api,peer);}else if(store.pinFor(peer.address)!=null){blockedPeers.add(peer.address);throw new SecurityException("Existing pin changed");}
                else confirm(peer,()->{
                    try(AccountEnrollment.DeviceContext next=enrollment.openDeviceContext();ChatApi pinnedApi=api(next)){
                        if(!active||closed)return;store(next.session);ChatApi.Peer fresh=pinnedApi.resolveDirectPeer(peer.address);fresh.requirePin(peer.identityId,peer.publicKey,peer.nodeId);
                        store.pin(fresh.address,fresh.identityId,fresh.publicKey,fresh.nodeId);blockedPeers.remove(fresh.address);openDirect(pinnedApi,fresh);
                    }catch(Exception e){safeRender(label(R.string.loom_chat_security_blocked));}
                });
            }catch(Exception e){safeRender(label(R.string.loom_chat_lookup_failed));}
        });
    }
    private void openDirect(ChatApi api,ChatApi.Peer peer)throws Exception{
        ChatApi.Conversation conversation=api.openDirect(peer);store.conversation(conversation.id,peer.address,peer.displayName);
        ui(()->view.navigateToConversation(conversation.id,peer.displayName));
    }
    public void openChat(String conversationId){
        boolean changed=!java.util.Objects.equals(selected,conversationId);if(changed){cancelVideoLoad();stopVoicePlayback();}selected=conversationId;
        submit(()->{
            if(changed){deletionNotified.clear();videoCovers.clear();musicInfo.clear();photoPreviews.clear();photoLoading.clear();photoFailed.clear();}
            String attempted=null;try(AccountEnrollment.DeviceContext context=enrollment.openDeviceContext();ChatApi api=api(context)){
                store(context.session);JSONObject c=store.conversation(conversationId);
                if(c==null)throw new SecurityException("Unknown conversation");
                attempted=c.getString("peer");ChatApi.Peer peer=store.pinFor(attempted)==null?api.resolveDirectPeer(attempted):trusted(api,attempted);
                if(!store.isPinned(peer.address,peer.identityId,peer.publicKey,peer.nodeId)){
                    if(store.pinFor(peer.address)!=null){blockedPeers.add(peer.address);render(label(R.string.loom_chat_security_blocked));return;}
                    render(label(R.string.loom_chat_verify_peer));
                    confirm(peer,()->{
                        try(AccountEnrollment.DeviceContext next=enrollment.openDeviceContext();ChatApi a=api(next)){
                            if(!active||closed||!conversationId.equals(selected))return;store(next.session);ChatApi.Peer fresh=a.resolveDirectPeer(peer.address);fresh.requirePin(peer.identityId,peer.publicKey,peer.nodeId);
                            store.pin(fresh.address,fresh.identityId,fresh.publicKey,fresh.nodeId);blockedPeers.remove(fresh.address);
                            store.conversation(conversationId,fresh.address,fresh.displayName);render(null);synchronize();
                        }catch(Exception e){safeRender(label(R.string.loom_chat_security_blocked));}
                    });
                    return;
                }
                blockedPeers.remove(peer.address);store.conversation(conversationId,peer.address,peer.displayName);render(null);synchronize();
            }catch(Exception e){if(attempted!=null&&!local(attempted))blockedPeers.add(attempted);safeRender(label(R.string.loom_chat_security_blocked));}
        });
    }
    private void confirm(ChatApi.Peer peer,Runnable approved){
        if(!promptOpen.compareAndSet(false,true))return;
        ui(()->{
            if(!active){promptOpen.set(false);return;}
            String explanation=activity.getString(R.string.loom_chat_peer_fingerprint,peer.address,peer.fingerprint);
            if(peer.federated)explanation+="\n\n"+activity.getString(R.string.loom_federated_pin_explanation,peer.homeAuthority,peer.nodeId);
            new AlertDialog.Builder(activity).setTitle(R.string.loom_chat_verify_peer)
                .setMessage(explanation)
                .setPositiveButton(R.string.loom_chat_pin_peer,(d,w)->{if(active&&!closed)submit(approved);})
                .setNegativeButton(android.R.string.cancel,null)
                .setOnDismissListener(d->promptOpen.set(false)).show();
        });
    }
    public void sendText(String conversationId,String plaintext){sendText(conversationId,plaintext,null);}
    /** replyTargetRowId comes from the current verified UI row, not a Node
     * identifier or user supplied quote. Re-resolve against encrypted history. */
    public void sendText(String conversationId,String plaintext,String replyTargetRowId){
        if(!active||closed){ui(()->view.sendFinished(conversationId,false,label(R.string.loom_chat_connection_error)));return;}
        submit(()->{
            boolean queued=false;
            try(AccountEnrollment.DeviceContext context=enrollment.openDeviceContext();ChatApi api=api(context)){
                store(context.session);JSONObject c=store.conversation(conversationId);
                if(c==null)throw new SecurityException("Unknown conversation");
                ChatApi.Peer own=own(api,context), peer=trusted(api,c.getString("peer"));
                String replyId=null,document;
                if(replyTargetRowId!=null){
                    if(peer.federated)throw new SecurityException("Federated literal text only");
                    EncryptedChatStore.ReplyTarget target=store.requireReplyTarget(conversationId,replyTargetRowId);
                    String excerpt=quotePreview(target.rawText);
                    if(excerpt==null)throw new SecurityException("Cannot reply to non-message control content");
                    replyId=target.serverId;
                    document=LoomContentProjection.encodeReply(plaintext,target.clientId,excerpt,target.senderAddress);
                }else document=LoomContentProjection.encodeLiteral(plaintext);
                ChatApi.PendingMessage pending=api.prepareText(conversationId,own,peer,document,UUID.randomUUID().toString(),replyId);
                if(pending.deviceSet==null)throw new SecurityException("Missing recipient snapshot");
                DirectMessageCodec.Header header=DirectMessageCodec.inspect(pending.ciphertext);
                String canonical=DirectMessageCodec.decrypt(pending.ciphertext,context.session.address,context.local,context.local,context.agreementSeed,peer.identityId,replyId);
                store.queue(conversationId,pending.clientId,pending.ciphertext,header.signature,canonical,pending.deviceSet,replyId,System.currentTimeMillis());
                queued=true;ui(()->view.sendFinished(conversationId,true,null));render(null);
                // Flush exactly the durable envelope immediately. The next sync will
                // repeat a failed or uncertain send using the original client ID.
                flush(api,own,context);render(null);
            }catch(Exception e){
                int message=e instanceof EncryptedChatStore.StorageFull?R.string.loom_chat_storage_full:e instanceof SecurityException&&replyTargetRowId!=null?R.string.loom_reply_unavailable:R.string.loom_chat_connection_error;
                if(!queued)ui(()->view.sendFinished(conversationId,false,label(message)));
                safeRender(label(message));
            }
        });
    }
    private AttachmentRow videoRow(LoomFileTransfers.VideoSelection v){return v==null?null:new AttachmentRow(v.name,v.size,AttachmentState.AVAILABLE,-1,"",AttachmentKind.VIDEO,v.preview,"video/mp4",v.info.durationMillis,new double[0],null,v.info.width,v.info.height);}
    public void prepareVideo(String conversation,Uri source,String requestId){if(closed||!active)return;files.reserveVideo(requestId);submit(()->{try{if(!files.videoRequested(requestId))return;store(enrollment.localSessionForCustody());JSONObject c=store.conversation(conversation);if(!richConversation(c)||!conversation.equals(selected)||store.pinFor(c.getString("peer"))==null||blockedPeers.contains(c.getString("peer"))||mediaStore==null)throw new SecurityException("Video conversation unavailable");files.prepareVideo(binding,conversation,requestId,source);}catch(Exception e){files.cancelVideo(requestId);ui(()->view.videoSelected(conversation,requestId,null));}});}
    public void cancelPreparedVideo(String requestId){files.cancelVideo(requestId);}
    public void sendPreparedVideo(String conversation,String requestId,String caption){if(!active||closed){files.cancelVideo(requestId);ui(()->view.fileDraftFinished(conversation,false,true,label(R.string.loom_file_failed)));return;}submit(()->{try{store(enrollment.localSessionForCustody());JSONObject c=store.conversation(conversation);if(!richConversation(c)||!conversation.equals(selected)||store.pinFor(c.getString("peer"))==null||blockedPeers.contains(c.getString("peer"))||mediaStore==null)throw new SecurityException("Video conversation unavailable");files.stagePreparedVideo(binding,conversation,requestId,caption);}catch(Exception e){files.cancelVideo(requestId);ui(()->view.fileDraftFinished(conversation,false,true,label(R.string.loom_file_failed)));}});}
    public void cancelVideoLoad(){videoRequestedRow=null;videoAcceptedToken.set(0);long token=videoLoadToken.getAndSet(0);if(token>0)files.cancelVideoLoad(token);}
    public void requestVideo(String conversation,String rowId,long token,boolean draft){if(closed||!active||token<=0||!conversation.equals(selected))return;cancelVideoLoad();stopVoicePlayback();videoLoadToken.set(token);videoRequestedRow=rowId;files.reserveVideoLoad(token);submit(()->{try{if(videoLoadToken.get()!=token||!conversation.equals(selected))return;store(enrollment.localSessionForCustody());JSONObject c=store.conversation(conversation);if(!richConversation(c)||store.pinFor(c.getString("peer"))==null||blockedPeers.contains(c.getString("peer")))throw new SecurityException("Video conversation unavailable");if(draft){files.loadDraftVideo(binding,conversation,rowId,token);return;}JSONObject message=store.message(rowId);if(message==null||!conversation.equals(message.getString("conversation"))||store.isDeleted(conversation,rowId))throw new SecurityException("Unknown verified video");String content=message.getString("text");try(VerifiedFileAttachment descriptor=VerifiedFileAttachment.parseMedia(content,node.authority)){if(descriptor.kind()!=VerifiedFileAttachment.Kind.VIDEO)throw new SecurityException("Video required");}files.loadMessageVideo(binding,conversation,rowId,content,token);}catch(Exception e){main.post(()->{if(!closed&&active&&conversation.equals(selected)&&videoLoadToken.compareAndSet(token,0))view.videoLoaded(conversation,rowId,token,null,null);});}});}
    /** Selector projection is local only; fresh pinned directory validation is
     * mandatory in the separate explicitly confirmed send operation. */
    /** Only an actual current foreground provider fix may enter typed location send. */
    public void sendCurrentLocation(String conversation,long token,ForegroundLocationSource.Fix fix){
        if(closed||!active||!conversation.equals(selected)||fix==null||!fix.fresh()){ui(()->view.locationSendFinished(conversation,token,false,label(R.string.loom_location_stale)));return;}
        submit(()->{boolean queued=false;try(AccountEnrollment.DeviceContext context=enrollment.openDeviceContext();ChatApi api=api(context)){
            store(context.session);JSONObject c=store.conversation(conversation);if(!richConversation(c)||!active||!conversation.equals(selected)||blockedPeers.contains(c.getString("peer"))||!fix.fresh())throw new SecurityException("Location conversation or measurement unavailable");
            ChatApi.Peer own=own(api,context),peer=trusted(api,c.getString("peer"));String document=io.loom.next.auth.LocationContentCodec.encodeStatic(fix.latitude,fix.longitude,fix.capturedAtMillis,"");ChatApi.PendingMessage pending=api.prepareText(conversation,own,peer,document,java.util.UUID.randomUUID().toString(),null);if(pending.deviceSet==null||!active||!conversation.equals(selected)||!fix.fresh())throw new SecurityException("Location measurement no longer current");
            DirectMessageCodec.Header h=DirectMessageCodec.inspect(pending.ciphertext);String canonical=DirectMessageCodec.decrypt(pending.ciphertext,context.session.address,context.local,context.local,context.agreementSeed,peer.identityId,null);if(!document.equals(canonical))throw new SecurityException("Location content changed");
            store.queue(conversation,pending.clientId,pending.ciphertext,h.signature,canonical,pending.deviceSet,null,System.currentTimeMillis());queued=true;ui(()->view.locationSendFinished(conversation,token,true,null));render(null);flush(api,own,context);render(null);
        }catch(Exception e){String reason=label(e instanceof EncryptedChatStore.StorageFull?R.string.loom_chat_storage_full:!fix.fresh()?R.string.loom_location_stale:R.string.loom_location_failed);if(!queued)ui(()->view.locationSendFinished(conversation,token,false,reason));safeRender(reason);}});
    }
    private LocationRow locationRow(String conversation,LocationFold.Anchor anchor)throws Exception{if(anchor==null||store.isDeleted(conversation,anchor.rowId)||store.isDeleted(conversation,anchor.positionRowId))return null;return new LocationRow(anchor.latitude,anchor.longitude,anchor.reportedAtMillis,anchor.expiresAtMillis,LocationStatus.valueOf(anchor.status.name()),true);}
    public void requestLocationPresentation(String conversation,String rowId,long token,boolean openMaps){if(closed||!active||!conversation.equals(selected))return;submit(()->{LocationRow projected=null;try{AccountApi.Session scope=enrollment.localSessionForCustody();store(scope);JSONObject c=store.conversation(conversation);if(!richConversation(c)||blockedPeers.contains(c.getString("peer"))||!conversation.equals(selected))throw new SecurityException("Location conversation unavailable");for(LocationFold.Anchor anchor:LocationFold.fromStore(store,scope,conversation,0).anchors)if(anchor.rowId.equals(rowId)){projected=locationRow(conversation,anchor);break;}}catch(Exception ignored){}LocationRow result=projected;ui(()->{if(active&&conversation.equals(selected))view.locationPresentation(conversation,rowId,token,openMaps,result,result==null?label(R.string.loom_location_failed):null);});});}
    public void reactToMessage(String conversation,String rowId,String emoji){sendControl(conversation,rowId,ControlAction.REACT,emoji);}
    public void editMessage(String conversation,String rowId,String newText){sendControl(conversation,rowId,ControlAction.EDIT,newText);}
    public void deleteMessageForEveryone(String conversation,String rowId){sendControl(conversation,rowId,ControlAction.DELETE,"");}
    private void sendControl(String conversation,String rowId,ControlAction action,String value){
        if(closed||!active||!conversation.equals(selected)){ui(()->view.controlFinished(conversation,rowId,action,false,label(R.string.loom_control_failed)));return;}
        submit(()->{boolean queued=false;try(AccountEnrollment.DeviceContext context=enrollment.openDeviceContext();ChatApi api=api(context)){
            store(context.session);JSONObject c=store.conversation(conversation);if(!richConversation(c)||!conversation.equals(selected)||blockedPeers.contains(c.getString("peer")))throw new SecurityException("Control conversation unavailable");
            io.loom.next.auth.DirectControl.Op op=io.loom.next.auth.DirectControl.Op.valueOf(action.name());EncryptedChatStore.ReplyTarget target=store.requireControlTarget(conversation,rowId,op);io.loom.next.auth.DirectControl control;
            if(action==ControlAction.REACT){if(value==null||value.isEmpty())throw new SecurityException("Choose a reaction");DirectControlFold.State state=store.controlFolds(conversation).get(rowId);control=io.loom.next.auth.DirectControl.react(target.clientId,state!=null&&value.equals(state.reactionOf(context.session.identityId))?"":value);}
            else if(action==ControlAction.EDIT){if(LoomContentProjection.forwardableText(target.rawText)==null)throw new SecurityException("Only text edits supported");control=io.loom.next.auth.DirectControl.edit(target.clientId,DirectMessageCodec.trimDart(value));}
            else control=io.loom.next.auth.DirectControl.delete(target.clientId);
            ChatApi.Peer own=own(api,context),peer=trusted(api,c.getString("peer"));String document=control.encode();ChatApi.PendingMessage pending=api.prepareControl(conversation,own,peer,control,java.util.UUID.randomUUID().toString());if(pending.deviceSet==null)throw new SecurityException("Missing control recipient snapshot");DirectMessageCodec.Header h=DirectMessageCodec.inspect(pending.ciphertext);String canonical=DirectMessageCodec.decrypt(pending.ciphertext,context.session.address,context.local,context.local,context.agreementSeed,peer.identityId,null);if(!document.equals(canonical))throw new SecurityException("Control content changed");
            store.queueControl(conversation,pending.clientId,pending.ciphertext,h.signature,canonical,pending.deviceSet,System.currentTimeMillis());queued=true;ui(()->view.controlFinished(conversation,rowId,action,true,null));render(null);flush(api,own,context);render(null);
        }catch(Exception e){String reason=label(e instanceof EncryptedChatStore.StorageFull?R.string.loom_chat_storage_full:R.string.loom_control_failed);if(!queued)ui(()->view.controlFinished(conversation,rowId,action,false,reason));safeRender(reason);}});
    }
    private List<ReactionRow> reactions(DirectControlFold.State state,String own){if(state==null||state.deleted)return Collections.emptyList();java.util.Map<String,Integer> counts=new java.util.LinkedHashMap<>();for(String emoji:state.reactions().values())counts.put(emoji,counts.getOrDefault(emoji,0)+1);List<ReactionRow> rows=new ArrayList<>();for(java.util.Map.Entry<String,Integer> entry:counts.entrySet())rows.add(new ReactionRow(entry.getKey(),entry.getValue(),entry.getKey().equals(state.reactionOf(own))));return rows;}
    public void forwardTargets(String sourceConversation,String sourceRow){
        if(!active||closed||sourceConversation==null||!sourceConversation.equals(selected))return;
        submit(()->{
            List<ForwardTarget> result=new ArrayList<>();String failure=null;
            try{
                store(enrollment.localSessionForCustody());
                if(!sourceConversation.equals(selected))return;
                JSONObject source=store.conversation(sourceConversation);
                if(!richConversation(source)||blockedPeers.contains(source.getString("peer")))throw new SecurityException("Blocked source conversation");
                EncryptedChatStore.ReplyTarget verified=store.requireReplyTarget(sourceConversation,sourceRow);
                if(LoomContentProjection.forwardableText(verified.rawText)==null)throw new SecurityException("Unsupported forward source");
                for(JSONObject row:store.conversations()){
                    String id=row.getString("id"),address=row.getString("peer");
                    if(!sourceConversation.equals(id)&&local(address)&&store.pinFor(address)!=null&&!blockedPeers.contains(address)){
                        result.add(new ForwardTarget(id,row.getString("title"),address));if(result.size()>=256)break;
                    }
                }
            }catch(Exception e){result.clear();failure=label(R.string.loom_forward_unavailable);}
            String reason=failure;ui(()->{if(sourceConversation.equals(selected))view.showForwardTargets(sourceConversation,sourceRow,result,reason);});
        });
    }
    public void forwardConfirmed(String sourceConversation,String sourceRow,String targetConversation){
        if(!active||closed||sourceConversation==null||!sourceConversation.equals(selected)||sourceConversation.equals(targetConversation)){
            ui(()->view.forwardFinished(sourceConversation,sourceRow,targetConversation,false,label(R.string.loom_forward_unavailable)));return;
        }
        submit(()->{
            boolean queued=false;
            try(AccountEnrollment.DeviceContext context=enrollment.openDeviceContext();ChatApi api=api(context)){
                store(context.session);if(!sourceConversation.equals(selected))throw new SecurityException("Stale source");
                JSONObject source=store.conversation(sourceConversation),target=store.conversation(targetConversation);
                if(!richConversation(source)||!richConversation(target)||sourceConversation.equals(targetConversation))throw new SecurityException("Invalid forward route");
                EncryptedChatStore.ReplyTarget verified=store.requireReplyTarget(sourceConversation,sourceRow);
                String document=LoomContentProjection.encodeForward(verified.rawText);
                ChatApi.Peer own=own(api,context);trusted(api,source.getString("peer"));ChatApi.Peer peer=trusted(api,target.getString("peer"));
                ChatApi.PendingMessage pending=api.prepareText(targetConversation,own,peer,document,UUID.randomUUID().toString(),null);
                if(pending.deviceSet==null)throw new SecurityException("Missing verified recipient snapshot");
                DirectMessageCodec.Header head=DirectMessageCodec.inspect(pending.ciphertext);
                String canonical=DirectMessageCodec.decrypt(pending.ciphertext,context.session.address,context.local,context.local,context.agreementSeed,peer.identityId,null);
                store.queue(targetConversation,pending.clientId,pending.ciphertext,head.signature,canonical,pending.deviceSet,null,System.currentTimeMillis());
                queued=true;ui(()->view.forwardFinished(sourceConversation,sourceRow,targetConversation,true,null));render(null);flush(api,own,context);render(null);
            }catch(Exception error){String reason=label(error instanceof EncryptedChatStore.StorageFull?R.string.loom_chat_storage_full:R.string.loom_forward_unavailable);
                if(!queued)ui(()->view.forwardFinished(sourceConversation,sourceRow,targetConversation,false,reason));safeRender(reason);}
        });
    }
    public void preparePhoto(String conversation,Uri source,String requestId){
        if(closed)return;
        // Synchronous reservation makes cancellation effective before the worker
        // is ever scheduled; a stale queued selection cannot reopen a URI.
        files.reservePhoto(requestId);
        submit(()->{try{
            if(!files.photoRequested(requestId))return;
            store(enrollment.localSessionForCustody());JSONObject c=store.conversation(conversation);
            if(!richConversation(c)||!conversation.equals(selected)||store.pinFor(c.getString("peer"))==null||blockedPeers.contains(c.getString("peer"))||mediaStore==null)
                throw new SecurityException("Verified conversation and photo custody required");
            files.preparePhoto(binding,conversation,requestId,source);
        }catch(Exception e){files.cancelPhoto(requestId);ui(()->view.photoSelected(conversation,requestId,null));}});
    }
    public void cancelPreparedPhoto(String requestId){files.cancelPhoto(requestId);}
    public void sendPreparedPhoto(String conversation,String requestId,String caption){
        if(!active||closed){files.cancelPhoto(requestId);ui(()->view.fileDraftFinished(conversation,false,true,label(R.string.loom_file_failed)));return;}
        submit(()->{try{
            store(enrollment.localSessionForCustody());JSONObject c=store.conversation(conversation);
            if(!richConversation(c)||!conversation.equals(selected)||store.pinFor(c.getString("peer"))==null||blockedPeers.contains(c.getString("peer"))||mediaStore==null)
                throw new SecurityException("Verified conversation and photo custody required");
            files.stagePreparedPhoto(binding,conversation,requestId,caption);
        }catch(Exception e){files.cancelPhoto(requestId);ui(()->view.fileDraftFinished(conversation,false,true,label(R.string.loom_file_failed)));}});
    }
    public void requestPhotoPreview(String conversation,String messageId){
        if(closed||!active||!conversation.equals(selected)||messageId==null||messageId.startsWith("draft:"))return;
        submit(()->{
            try{
                if(!conversation.equals(selected)||photoPreviews.containsKey(messageId)||!photoLoading.add(messageId))return;
                store(enrollment.localSessionForCustody());JSONObject message=store.message(messageId),c=store.conversation(conversation);
                if(message==null||!richConversation(c)||!conversation.equals(message.getString("conversation"))||store.isDeleted(conversation,messageId)||store.pinFor(c.getString("peer"))==null||blockedPeers.contains(c.getString("peer")))
                    throw new SecurityException("Unknown verified photo");
                String content=message.getString("text");
                try(VerifiedFileAttachment pic=VerifiedFileAttachment.parseMedia(content,node.authority)){
                    if(pic.kind()!=VerifiedFileAttachment.Kind.PHOTO)throw new SecurityException("Not a photo message");
                }
                photoFailed.remove(messageId);safeRender(null);
                files.previewPhoto(binding,conversation,messageId,content);
            }catch(Exception e){photoLoading.remove(messageId);photoFailed.add(messageId);safeRender(label(R.string.loom_photo_preview_failed));}
        });
    }
    private void rememberPhoto(String id,Bitmap preview){
        photoPreviews.put(id,preview);
        while(photoPreviews.size()>3)photoPreviews.remove(photoPreviews.keySet().iterator().next());
    }
    private void retainSentPhoto(MediaDraftStore.Draft draft,JSONObject message)throws Exception{
        if((!draft.photo&&!draft.voice&&!draft.music&&!draft.video)||message==null)return;
        String rowId=message.getString("id");byte[] ciphertext=null;
        try{ciphertext=mediaStore.ciphertext(draft);files.cacheQueuedPhoto(binding,rowId,ciphertext,draft.clearBytes);}
        catch(Exception ignored){}finally{if(ciphertext!=null)java.util.Arrays.fill(ciphertext,(byte)0);}
        Bitmap preview=photoPreviews.remove("draft:"+draft.id);if(preview!=null)rememberPhoto(rowId,preview);
    }
    public void stageVoice(String conversation,long token,VoicePreparation.Prepared take){
        if(take==null)return;
        if(closed||!active||!conversation.equals(selected)){take.close();ui(()->view.voiceStageFinished(conversation,token,false,label(R.string.loom_file_failed)));return;}
        WORKER.execute(()->{
            boolean handed=false;
            try{
                if(closed||!active||!conversation.equals(selected))throw new SecurityException("Voice selection expired");
                store(enrollment.localSessionForCustody());JSONObject c=store.conversation(conversation);
                if(!richConversation(c)||store.pinFor(c.getString("peer"))==null||blockedPeers.contains(c.getString("peer"))||mediaStore==null)
                    throw new SecurityException("Verified voice conversation required");
                files.stageVoice(binding,conversation,take,token);handed=true;
            }catch(Exception e){ui(()->view.voiceStageFinished(conversation,token,false,label(R.string.loom_file_failed)));}
            finally{if(!handed)take.close();}
        });
    }
    public void toggleVoicePlayback(String conversation,String messageId){
        if(closed||!active||!conversation.equals(selected)||messageId==null||messageId.startsWith("draft:"))return;
        if(voicePlayer.toggle(conversation,messageId))return;
        long pending=voiceLoadToken.getAndSet(0);if(pending>0)files.cancelVoiceLoad(pending);
        long token=voicePlayer.request(conversation,messageId);voiceLoadToken.set(token);
        submit(()->{
            try{
                if(!conversation.equals(selected)||voicePlayer.generation(conversation,messageId)!=token)return;
                store(enrollment.localSessionForCustody());JSONObject message=store.message(messageId),c=store.conversation(conversation);
                if(message==null||!richConversation(c)||!conversation.equals(message.getString("conversation"))||store.isDeleted(conversation,messageId)||store.pinFor(c.getString("peer"))==null||blockedPeers.contains(c.getString("peer")))
                    throw new SecurityException("Unknown verified voice");
                String content=message.getString("text");
                try(VerifiedFileAttachment voice=VerifiedFileAttachment.parseMedia(content,node.authority)){
                    if(voice.kind()!=VerifiedFileAttachment.Kind.VOICE&&voice.kind()!=VerifiedFileAttachment.Kind.MUSIC)throw new SecurityException("Not a supported audio message");
                }
                files.loadVoice(binding,conversation,messageId,content,token);
            }catch(Exception e){voicePlayer.loaded(token,conversation,messageId,null,0);}
        });
    }
    public void seekVoicePlayback(String conversation,String messageId,float fraction){if(active&&!closed&&conversation.equals(selected))voicePlayer.seek(conversation,messageId,fraction);}
    public void stopVoicePlayback(){long token=voiceLoadToken.getAndSet(0);if(token>0)files.cancelVoiceLoad(token);voicePlayer.stop();}
    public void sendMusicAttachment(String conversationId,Uri source,String fileName,long declared,String caption,int expectedDurationMillis){
        if(!active||closed){ui(()->view.fileDraftFinished(conversationId,false,false,label(R.string.loom_chat_connection_error)));return;}
        submit(()->{
            try{
                store(enrollment.localSessionForCustody());JSONObject c=store.conversation(conversationId);
                if(!richConversation(c)||store.pinFor(c.getString("peer"))==null||blockedPeers.contains(c.getString("peer"))||mediaStore==null)
                    throw new SecurityException("Verified music conversation required");
                files.stageMusic(binding,conversationId,source,fileName,declared,caption,expectedDurationMillis);
            }catch(Exception e){ui(()->view.fileDraftFinished(conversationId,false,false,label(R.string.loom_file_failed)));}
        });
    }
    public void sendAttachment(String conversationId,Uri source,String fileName,long declared,String caption){
        if(!active||closed){ui(()->view.fileDraftFinished(conversationId,false,false,label(R.string.loom_chat_connection_error)));return;}
        submit(()->{
            try{
                store(enrollment.localSessionForCustody());JSONObject c=store.conversation(conversationId);
                if(!richConversation(c)||store.pinFor(c.getString("peer"))==null||mediaStore==null)
                    throw new SecurityException("Verified conversation and media custody required");
                files.stage(binding,conversationId,source,fileName,declared,caption);
            }catch(Exception e){ui(()->view.fileDraftFinished(conversationId,false,false,label(R.string.loom_file_failed)));}
        });
    }
    private MediaDraftStore.Draft draft(String id)throws Exception{
        if(mediaStore==null)return null;
        for(MediaDraftStore.Draft draft:mediaStore.drafts())if(id.equals(draft.id))return draft;
        return null;
    }
    private void queueUploaded(String id,String conversation){
        boolean queued=false;
        try(AccountEnrollment.DeviceContext context=enrollment.openDeviceContext();ChatApi api=api(context)){
            store(context.session);MediaDraftStore.Draft draft=draft(id);
            if(draft==null||draft.content==null||!conversation.equals(draft.conversation))return;
            try(VerifiedFileAttachment file=VerifiedFileAttachment.parseMedia(draft.content,node.authority)){
                if(file.clearBytes()!=draft.clearBytes||!file.name().equals(draft.name)||draft.photo!=(file.kind()==VerifiedFileAttachment.Kind.PHOTO)||draft.voice!=(file.kind()==VerifiedFileAttachment.Kind.VOICE)||draft.music!=(file.kind()==VerifiedFileAttachment.Kind.MUSIC)||draft.video!=(file.kind()==VerifiedFileAttachment.Kind.VIDEO)||draft.video&&(draft.width!=file.width()||draft.height!=file.height()||draft.durationMillis!=file.durationMillis())||draft.photo&&(!draft.mime.equals(file.mime())||draft.width!=file.width()||draft.height!=file.height())||(draft.voice||draft.music)&&(draft.durationMillis!=file.durationMillis()||!java.util.Arrays.equals(draft.waveform,file.waveform())))throw new SecurityException("Media draft does not match verified descriptor");
            }
            JSONObject existing=store.outgoing(id);
            if(existing!=null){
                if(!conversation.equals(existing.getString("conversation"))||!draft.content.equals(existing.getString("text")))
                    throw new SecurityException("File draft client identifier reused");
                if(!richConversation(store.conversation(conversation)))throw new SecurityException("Nonlocal draft");
                retainSentPhoto(draft,existing);mediaStore.complete(id);safeRender(null);return;
            }
            JSONObject c=store.conversation(conversation);
            if(!richConversation(c))throw new SecurityException("Unknown local conversation");
            ChatApi.Peer own=own(api,context),peer=trusted(api,c.getString("peer"));
            // This typed, validated content document is intentionally NOT escaped
            // as literal user text. The existing Direct-v1 envelope protects key+URL.
            ChatApi.PendingMessage pending=api.prepareText(conversation,own,peer,draft.content,id,null);
            if(pending.deviceSet==null)throw new SecurityException("Missing recipient snapshot");
            DirectMessageCodec.Header header=DirectMessageCodec.inspect(pending.ciphertext);
            String canonical=DirectMessageCodec.decrypt(pending.ciphertext,context.session.address,context.local,context.local,context.agreementSeed,peer.identityId,null);
            if(!draft.content.equals(canonical))throw new SecurityException("Attachment document changed");
            store.queue(conversation,pending.clientId,pending.ciphertext,header.signature,canonical,pending.deviceSet,null,draft.createdAt);
            queued=true;retainSentPhoto(draft,store.outgoing(id));mediaStore.complete(id);safeRender(null);flush(api,own,context);safeRender(null);
        }catch(Exception e){
            if(!queued&&mediaStore!=null)try{mediaStore.setFailed(id,true);}catch(Exception ignored){}
            safeRender(label(R.string.loom_file_failed));
        }
    }
    public void retryAttachment(String conversation,String messageId){
        if(closed||!active||messageId==null||!messageId.startsWith("draft:"))return;
        submit(()->{
            try{
                MediaDraftStore.Draft draft=draft(messageId.substring("draft:".length()));
                if(draft==null||!conversation.equals(draft.conversation)||!draft.failed)throw new SecurityException("Unknown failed file transfer");
                JSONObject c=store.conversation(conversation);if(!richConversation(c)||store.pinFor(c.getString("peer"))==null||blockedPeers.contains(c.getString("peer")))throw new SecurityException("Verify peer before retry");
                files.retry(binding,draft.id);
            }catch(Exception e){safeRender(label(R.string.loom_file_failed));}
        });
    }
    public void discardAttachment(String conversation,String messageId){
        if(closed||!active||messageId==null||!messageId.startsWith("draft:"))return;
        submit(()->{
            try{
                store(enrollment.localSessionForCustody());
                MediaDraftStore.Draft draft=draft(messageId.substring("draft:".length()));
                if(draft==null||!conversation.equals(draft.conversation)||!draft.failed||store.outgoing(draft.id)!=null)
                    throw new SecurityException("Cannot discard an existing message or active transfer");
                mediaStore.discardFailed(draft.id);safeRender(null);
            }catch(Exception e){safeRender(label(R.string.loom_file_failed));}
        });
    }
    private void setExportState(String messageId,AttachmentState state){
        if(exportStates.size()>=128&&!exportStates.containsKey(messageId))exportStates.clear();
        exportStates.put(messageId,state);
    }
    public void exportAttachment(String conversation,String messageId,Uri destination){
        if(closed)return; // SAF result can arrive just before Activity.onResume
        submit(()->{
            try{
                JSONObject message=store==null?null:store.message(messageId);
                if(message==null||!richConversation(store.conversation(conversation))||!conversation.equals(message.getString("conversation"))||store.isDeleted(conversation,messageId))
                    throw new SecurityException("Unknown authenticated file");
                String content=message.getString("text");
                try(VerifiedFileAttachment ignored=VerifiedFileAttachment.parseMedia(content,node.authority)){}
                setExportState(messageId,AttachmentState.TRANSFERRING);safeRender(null);
                files.export(binding,conversation,messageId,content,destination);
            }catch(Exception e){setExportState(messageId,AttachmentState.FAILED);safeRender(label(R.string.loom_file_export_failed));}
        });
    }
    private String attachmentStatus(AttachmentState state){
        switch(state){
            case TRANSFERRING:return label(R.string.loom_file_transferring);
            case FAILED:return label(R.string.loom_file_failed);
            case SAVED:return label(R.string.loom_file_saved);
            case UNAVAILABLE:return label(R.string.loom_file_unavailable);
            default:return label(R.string.loom_file_available);
        }
    }
    private void markRead(ChatApi api,String conversation)throws Exception{
        if(store.conversation(conversation)==null)return;
        // Never skip over a staged, unverified message in the same conversation.
        long ceiling=store.readCeiling(conversation);
        long max=0;for(JSONObject m:store.messages())if(conversation.equals(m.getString("conversation"))&&!m.getBoolean("outgoing"))max=Math.max(max,m.getLong("order"));
        max=Math.min(max,ceiling);
        if(max>store.readOrder(conversation)){api.markRead(conversation,max);store.markRead(conversation,max);}
    }
    private String quotePreview(String raw){
        return LoomContentProjection.quotePreview(raw,node.authority,label(R.string.loom_content_attachment),label(R.string.loom_content_location),label(R.string.loom_content_unsupported));
    }
    private ReplyRow replyProjection(String conversation,JSONObject row){
        try{
            EncryptedChatStore.ReplyTarget target=store.resolveReplyTarget(conversation,row);
            if(target==null)return null;
            String preview=quotePreview(target.rawText);
            return preview==null?null:new ReplyRow(target.rowId,target.senderAddress,preview);
        }catch(Exception invalid){return null;}
    }
    private void render(String error)throws Exception{
        if(store==null){ui(()->view.showChats(Collections.emptyList(),false,error));renderContacts(error);return;}
        List<JSONObject> conversations=store.conversations(),messages=store.messages(),events=store.events();AccountApi.Session locationScope=null;try{locationScope=enrollment.localSessionForCustody();}catch(Exception ignored){}
        List<MediaDraftStore.Draft> drafts=Collections.emptyList();
        if(mediaStore!=null){try{drafts=mediaStore.drafts();}catch(Exception ignored){}}
        List<ChatRow> chats=new ArrayList<>();
        List<MessageRow> visible=new ArrayList<>();
        String id=selected;String title=null,peerAddress=null;boolean canSend=false;String reason=error;
        Collections.sort(messages,(a,b)->{int t=Long.compare(a.optLong("time"),b.optLong("time"));return t!=0?t:Long.compare(a.optLong("order"),b.optLong("order"));});
        for(JSONObject c:conversations){
            String conversation=c.getString("id"),peer=c.getString("peer"),name=c.getString("title");
            long latest=0,read=store.readOrder(conversation);String preview="";int unread=0;
            boolean verified=store.pinFor(peer)!=null,localRich=local(peer);java.util.Map<String,DirectControlFold.State> folds=localRich?store.controlFolds(conversation):Collections.emptyMap();java.util.Map<String,LocationFold.Anchor> locationAnchors=new java.util.HashMap<>();java.util.Set<String> suppressedLocations=java.util.Collections.emptySet();if(localRich&&verified&&locationScope!=null)try{LocationFold.Result result=LocationFold.fromStore(store,locationScope,conversation,0);suppressedLocations=result.suppressedRowIds;for(LocationFold.Anchor anchor:result.anchors)locationAnchors.put(anchor.rowId,anchor);}catch(Exception ignored){}
            for(JSONObject m:messages){
                if(!conversation.equals(m.getString("conversation"))||!DirectControlFold.normal(m))continue;
                long time=m.getLong("time");boolean outgoing=m.getBoolean("outgoing");
                String raw=m.getString("text"),mid=m.getString("id");if(suppressedLocations.contains(mid))continue;if(!localRich)try{RemoteTextPolicy.require(raw,m.isNull("replyId")?null:m.getString("replyId"),m.optString("type","TEXT"));}catch(Exception invalid){continue;}DirectControlFold.State fold=folds.get(mid);boolean deleted=fold!=null&&fold.deleted,edited=fold!=null&&fold.edited&&!deleted;
                String projected=LoomContentProjection.display(raw,label(R.string.loom_content_attachment),label(R.string.loom_content_location),label(R.string.loom_content_unsupported));
                if(projected==null)continue; // original Flutter controls are not chat bubbles
                AttachmentRow attachment=null;LocationRow location=null;
                if(localRich&&!deleted){LocationFold.Anchor anchor=locationAnchors.get(mid);if(anchor!=null){location=locationRow(conversation,anchor);projected=location==null?label(R.string.loom_location_failed):anchor.caption;}
                    else if(outgoing&&m.optLong("order",0)==0)try{io.loom.next.auth.LocationContentCodec.Point pending=io.loom.next.auth.LocationContentCodec.decode(raw);if(pending!=null&&pending.kind==io.loom.next.auth.LocationContentCodec.Kind.STATIC){location=new LocationRow(pending.latitude,pending.longitude,pending.atMillis,0,LocationStatus.STATIC,false);projected=pending.caption();}}catch(SecurityException ignored){}
                }
                if(localRich&&!deleted&&location==null&&raw.startsWith(VerifiedFileAttachment.PREFIX)){
                    try(VerifiedFileAttachment file=VerifiedFileAttachment.parseMedia(raw,node.authority)){
                        AttachmentState state=exportStates.get(mid);
                        if(state==null)state=AttachmentState.AVAILABLE;
                        boolean photo=file.kind()==VerifiedFileAttachment.Kind.PHOTO,voice=file.kind()==VerifiedFileAttachment.Kind.VOICE,music=file.kind()==VerifiedFileAttachment.Kind.MUSIC,video=file.kind()==VerifiedFileAttachment.Kind.VIDEO;
                        if(photo&&photoLoading.contains(mid))state=AttachmentState.TRANSFERRING;
                        else if(photo&&photoFailed.contains(mid)&&state==AttachmentState.AVAILABLE)state=AttachmentState.FAILED;
                        attachment=new AttachmentRow(file.name(),file.clearBytes(),state,-1,attachmentStatus(state),photo?AttachmentKind.PHOTO:voice?AttachmentKind.VOICE:music?AttachmentKind.MUSIC:video?AttachmentKind.VIDEO:AttachmentKind.FILE,photo?photoPreviews.get(mid):video?videoCovers.get(mid):null,video?"video/mp4":file.mime(),file.durationMillis(),file.waveform(),music?musicInfo.get(mid):null,video?file.width():0,video?file.height():0);
                        projected=file.caption();
                    }catch(IllegalArgumentException|SecurityException ignored){}
                }
                if(deleted){projected=label(R.string.loom_control_deleted);attachment=null;location=null;if(conversation.equals(id)&&deletionNotified.add(mid)){if(voicePlayer.generation(conversation,mid)>0)stopVoicePlayback();if(mid.equals(videoRequestedRow))cancelVideoLoad();photoPreviews.remove(mid);videoCovers.remove(mid);musicInfo.remove(mid);ui(()->view.directMessageDeleted(conversation,mid));}}else if(edited)projected=fold.editedText;
                if(time>=latest){latest=time;preview=location!=null?label(R.string.loom_content_location):attachment==null?projected:label(R.string.loom_content_attachment)+" "+attachment.displayName;}
                if(!deleted&&!outgoing&&m.getLong("order")>read)unread++;
                if(conversation.equals(id)){
                    boolean canReply=localRich&&!deleted&&!edited&&verified&&!blockedPeers.contains(peer)&&store.canReply(conversation,mid);boolean canReact=localRich&&!deleted&&verified&&!blockedPeers.contains(peer)&&store.canControl(conversation,mid,io.loom.next.auth.DirectControl.Op.REACT);boolean canDelete=canReact&&outgoing&&store.canControl(conversation,mid,io.loom.next.auth.DirectControl.Op.DELETE);boolean canEdit=canDelete&&attachment==null&&LoomContentProjection.forwardableText(raw)!=null;
                    visible.add(new MessageRow(mid,projected,time,outgoing,Status.valueOf(m.getString("status")),attachment,canReply,!localRich||deleted?null:replyProjection(conversation,m),localRich&&!deleted&&LoomContentProjection.isForwardedText(raw),canReply&&attachment==null&&LoomContentProjection.forwardableText(raw)!=null,edited,deleted,canReact,canEdit,canDelete,reactions(fold,store.ownIdentityForControl()),location));
                }
            }
            for(MediaDraftStore.Draft draft:drafts){
                if(!localRich||!conversation.equals(draft.conversation)||store.outgoing(draft.id)!=null)continue;
                AttachmentState state=draft.failed?AttachmentState.FAILED:AttachmentState.TRANSFERRING;
                AttachmentRow attachment=new AttachmentRow(draft.name,draft.clearBytes,state,-1,draft.failed?attachmentStatus(state):label(R.string.loom_file_queued),draft.photo?AttachmentKind.PHOTO:draft.voice?AttachmentKind.VOICE:draft.music?AttachmentKind.MUSIC:draft.video?AttachmentKind.VIDEO:AttachmentKind.FILE,draft.photo?photoPreviews.get("draft:"+draft.id):null,draft.video?"video/mp4":draft.mime,draft.durationMillis,draft.waveform,null,draft.video?draft.width:0,draft.video?draft.height:0);
                if(draft.createdAt>=latest){latest=draft.createdAt;preview=label(R.string.loom_content_attachment)+" "+draft.name;}
                if(conversation.equals(id))visible.add(new MessageRow("draft:"+draft.id,draft.caption,draft.createdAt,true,draft.failed?Status.FAILED:Status.QUEUED,attachment));
            }
            if(!verified){for(JSONObject e:events)if(conversation.equals(e.getJSONObject("payload").optString("conversationId"))){preview=label(R.string.loom_chat_verify_peer);break;}}
            chats.add(new ChatRow(conversation,name,preview,latest,unread));
            if(conversation.equals(id)){title=name;peerAddress=peer;canSend=verified&&!blockedPeers.contains(peer);if(!verified)reason=label(R.string.loom_chat_verify_peer);else if(!canSend)reason=label(R.string.loom_chat_security_blocked);else if(reason==null&&store.hasQuarantine(conversation))reason=label(R.string.loom_chat_quarantined);else if(reason==null&&!localRich)reason=label(R.string.loom_federated_text_only);}
        }
        Collections.sort(chats,(a,b)->Long.compare(b.epochMillis,a.epochMillis));
        Collections.sort(visible,(a,b)->Long.compare(a.epochMillis,b.epochMillis));
        String currentTitle=title,currentReason=reason,currentPeer=peerAddress;boolean ready=canSend,rich=ready&&local(currentPeer),remote=validAddress(currentPeer)&&!local(currentPeer);
        ui(()->{view.showChats(chats,false,error);if(id!=null&&id.equals(selected)){view.directCapabilitiesChanged(id,rich,remote);view.peerPresentationChanged(id,currentTitle,ready?currentPeer:"",ready);view.showConversation(id,currentTitle,visible,false,currentReason,ready);}});
        renderContacts(error);
    }
    private void renderContacts(String error)throws Exception{
        if(!contactsOpen)return;
        List<ContactRow> rows=store==null?Collections.emptyList():
            LoomContactProjection.project(store.pins(),store.conversations(),blockedPeers);
        ui(()->{if(contactsOpen)view.showContacts(rows,false,error);});
    }
    private void safeRender(String error){try{render(error);}catch(Exception e){ui(()->view.showChats(null,false,error));}}
    private static long timestamp(String value){
        try{
            if(value==null||!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\\.[0-9]{3}Z"))return 0;
            SimpleDateFormat format=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",Locale.ROOT);format.setLenient(false);format.setTimeZone(TimeZone.getTimeZone("UTC"));
            Date date=format.parse(value);return date==null?0:date.getTime();
        }catch(Exception e){return 0;}
    }
    public void openPeerProfile(String conversationId){
        if(conversationId==null||!conversationId.equals(selected))return;
        submit(()->{
            if(!conversationId.equals(selected))return;
            try(AccountEnrollment.DeviceContext context=enrollment.openDeviceContext();ChatApi api=api(context)){
                store(context.session);
                JSONObject conversation=store.conversation(conversationId);
                if(conversation==null)throw new SecurityException("Unknown conversation");
                ChatApi.Peer peer=trusted(api,conversation.getString("peer"));
                store.conversation(conversationId,peer.address,peer.displayName);
                ui(()->{if(conversationId.equals(selected))view.openPeerProfile(conversationId,peer.displayName,peer.address,peer.fingerprint,true);});
            }catch(Exception e){safeRender(label(R.string.loom_chat_security_blocked));}
        });
    }
    public void openProfileEditor(){
        submit(()->{
            profileSnapshot=null;
            try(AccountEnrollment.DeviceContext context=enrollment.openDeviceContext();
                    ProfileApi api=new ProfileApi(node,pin,context.session,context.identityPublicKey,context.local,context.signingSeed)){
                ProfileApi.Snapshot current=api.read();profileSnapshot=current;
                ui(()->view.openOwnProfileEditor(current.displayName));
            }catch(Exception e){ui(()->view.profileEditResult(false,null,label(R.string.loom_profile_load_failed)));}
        });
    }
    public void saveProfileName(String name){
        submit(()->{
            ProfileApi.Snapshot expected=profileSnapshot;
            if(expected==null){ui(()->view.profileEditResult(false,null,label(R.string.loom_profile_refresh_required)));return;}
            try(AccountEnrollment.DeviceContext context=enrollment.openDeviceContext();
                    ProfileApi api=new ProfileApi(node,pin,context.session,context.identityPublicKey,context.local,context.signingSeed)){
                ProfileApi.Snapshot updated=api.updateDisplayName(expected,name);profileSnapshot=updated;
                ownDisplayName=updated.displayName;ownAddress=updated.address;
                ui(()->{view.accountPresentationChanged(updated.displayName,updated.address);view.profileEditResult(true,updated.displayName,null);});
            }catch(IllegalArgumentException invalid){ui(()->view.profileEditResult(false,null,label(R.string.loom_profile_invalid_name)));}
            catch(ProfileApi.StaleProfileException|ProfileApi.UncertainUpdateException uncertain){
                profileSnapshot=null;ui(()->view.profileEditResult(false,null,label(R.string.loom_profile_refresh_required)));
            }catch(Exception e){ui(()->view.profileEditResult(false,null,label(R.string.loom_profile_load_failed)));}
        });
    }
    public void closeProfileEditor(){submit(()->profileSnapshot=null);}
    public void showOwnIdentity(){
        submit(()->{
            try(AccountEnrollment.DeviceContext context=enrollment.openDeviceContext()){
                String publicDetails=context.session.address+"\n\n"+context.identityFingerprint;
                ui(()->new AlertDialog.Builder(activity).setTitle(R.string.loom_chat_own_identity).setMessage(publicDetails)
                    .setPositiveButton(R.string.loom_chat_copy_fingerprint,(d,w)->{
                        android.content.ClipboardManager clipboard=(android.content.ClipboardManager)activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                        if(clipboard!=null)clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Loom public identity",publicDetails));
                    }).setNegativeButton(android.R.string.cancel,null).show());
            }catch(Exception e){safeRender(label(R.string.loom_chat_security_blocked));}
        });
    }
    private void stopVoiceAndThen(Runnable completion){cancelVideoLoad();submit(()->{musicInfo.clear();videoCovers.clear();});long token=voiceLoadToken.getAndSet(0);if(token>0)files.cancelVoiceLoad(token);voicePlayer.stopAndThen(completion);}
    public void recoverSession(){
        new AlertDialog.Builder(activity).setTitle(R.string.loom_chat_recover_session)
             .setMessage(R.string.loom_chat_recovery_confirm)
             .setPositiveButton(R.string.loom_chat_recover_session,(d,w)->view.beforeEnrollmentChange(()->stopVoiceAndThen(()->submit(()->{
                 try{files.revokeAuthorization();enrollment.prepareDeviceRecovery();ui(()->{view.clearSensitiveState();signedOut.run();});}
                 catch(Exception e){safeRender(label(R.string.loom_chat_signout_failed));}
             })))).setNegativeButton(android.R.string.cancel,null).show();
    }
    public void signOut(){
        // Second, explicit confirmation describes the consequences. No destructive
        // removal of local history; revoke this device and remove its auth receipt.
        new AlertDialog.Builder(activity).setTitle(R.string.loom_msg_sign_out)
             .setMessage(R.string.loom_chat_revoke_confirm)
             .setPositiveButton(R.string.loom_chat_revoke,(d,w)->view.beforeEnrollmentChange(()->stopVoiceAndThen(()->submit(()->{
                 try{
                     files.revokeAuthorization();
                     enrollment.revokeCurrentDevice(node,pin);
                     ui(()->{view.clearSensitiveState();signedOut.run();});
                 }catch(Exception e){safeRender(label(R.string.loom_chat_signout_failed));}
             }))))
             .setNegativeButton(android.R.string.cancel,null).show();
    }
    /** UI and authorization are revoked synchronously; queued prior worker tasks
     * cannot open a new controller until old network/media/native cleanup completes. */
    public synchronized java.util.concurrent.CompletableFuture<Void> closeAndDrain(){
        if(closing!=null)return closing;closing=new java.util.concurrent.CompletableFuture<>();closed=true;active=false;noticeEpoch=null;noticesOptedIn=false;main.removeCallbacks(tick);cancelVideoLoad();stopVoicePlayback();voicePlayer.close();files.close();
        java.util.concurrent.CompletableFuture<Void> workerDone=new java.util.concurrent.CompletableFuture<>();WORKER.execute(()->{try{musicInfo.clear();videoCovers.clear();photoPreviews.clear();photoLoading.clear();photoFailed.clear();exportStates.clear();deletionNotified.clear();profileSnapshot=null;store=null;mediaStore=null;binding=null;ownAddress=null;ownDisplayName=null;workerDone.complete(null);}catch(RuntimeException failure){workerDone.completeExceptionally(new IllegalStateException("Direct worker cleanup incomplete"));}});
        workerDone.thenCompose(unused->files.closeAndDrain()).thenCompose(unused->voicePlayer.closeAndDrain()).whenComplete((unused,error)->{if(error==null)closing.complete(null);else closing.completeExceptionally(new IllegalStateException("Direct cleanup incomplete"));});
        java.util.concurrent.ScheduledFuture<?> limit=LOCK_DEADLINES.schedule(()->closing.completeExceptionally(new IllegalStateException("Direct cleanup deadline")),45,java.util.concurrent.TimeUnit.SECONDS);closing.whenComplete((unused,error)->limit.cancel(false));return closing;
    }
    @Override public void close(){closeAndDrain();}
}

