package io.loom.next.session;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import io.loom.next.auth.DirectMessageCodec;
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
    public static final class MessageRow {
        public final String id,text;public final long epochMillis;public final boolean outgoing;public final Status status;
        public MessageRow(String id,String text,long epochMillis,boolean outgoing,Status status){this.id=id;this.text=text;this.epochMillis=epochMillis;this.outgoing=outgoing;this.status=status;}
    }
    public interface Port {
        void showChats(List<ChatRow> chats,boolean loading,CharSequence error);
        void showConversation(String id,CharSequence title,List<MessageRow> messages,boolean loading,CharSequence error,boolean canSend);
        void navigateToConversation(String id,CharSequence title);
        void sendFinished(String id,boolean ok,CharSequence error);
        void clearSensitiveState();
    }
    private final Activity activity;
    private final DiscoveryVerifier.Verified node;
    private final String pin;
    private final AccountEnrollment enrollment;
    private final Runnable signedOut;
    private final Port view;
    // A process-global serialized worker ensures an activity being recreated cannot
    // race its replacement's encrypted store snapshot. Old operations may finish,
    // but no new controller reads until the previous mutation is durably complete.
    private static final ExecutorService WORKER=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"Loom direct-message worker");t.setDaemon(true);return t;});
    private final Handler main=new Handler(Looper.getMainLooper());
    private final java.util.HashSet<String> blockedPeers=new java.util.HashSet<>();
    private final AtomicBoolean syncRunning=new AtomicBoolean(),promptOpen=new AtomicBoolean();
    private volatile boolean active=true,closed;
    private volatile String selected;
    private EncryptedChatStore store;
    private final Runnable tick=new Runnable(){@Override public void run(){if(active&&!closed){synchronize();main.postDelayed(this,8000);}}};
    public LoomMessengerCoordinator(Activity activity,DiscoveryVerifier.Verified node,String pin,AccountEnrollment enrollment,Runnable signedOut,Port view){
        this.activity=activity;this.node=node;this.pin=pin;this.enrollment=enrollment;this.signedOut=signedOut;this.view=java.util.Objects.requireNonNull(view);
    }
    public void start(){active=true;main.removeCallbacks(tick);main.post(tick);}
    public void pause(){active=false;main.removeCallbacks(tick);}
    private void ui(Runnable r){main.post(()->{if(!closed&&!activity.isFinishing()&&!activity.isDestroyed())r.run();});}
    private String label(int res){return activity.getString(res);}
    private void submit(Runnable r){if(!closed)WORKER.submit(()->{if(!closed)r.run();});}
    private EncryptedChatStore store(AccountApi.Session session)throws Exception{
        if(store==null)store=new EncryptedChatStore(activity,session);return store;
    }
    private ChatApi api(AccountEnrollment.DeviceContext context){return new ChatApi(node,pin,context.session,context.signingSeed);}
    private ChatApi.Peer own(ChatApi api,AccountEnrollment.DeviceContext context)throws Exception{
        ChatApi.Peer own=api.resolvePeer(context.session.address);
        own.requirePin(context.session.identityId,context.identityPublicKey);
        if(!context.local.fingerprint.equals(own.requireDevice(context.session.deviceId).fingerprint))throw new SecurityException("Local device key differs from publication");
        return own;
    }
    private ChatApi.Peer trusted(ChatApi api,String address)throws Exception{
        try{
            ChatApi.Peer peer=api.resolvePeer(address);
            if(!store.isPinned(peer.address,peer.identityId,peer.publicKey,peer.nodeId))throw new SecurityException("Unverified contact");
            blockedPeers.remove(address);return peer;
        }catch(SecurityException e){blockedPeers.add(address);throw e;}
    }
    private String address(String raw){
        String s=raw.trim().toLowerCase(Locale.ROOT);
        if(!s.startsWith("@"))s="@"+s;
        if(!s.contains(":"))s=s+":"+node.authority;
        if(!s.endsWith(":"+node.authority)||!s.substring(0,s.indexOf(':')).matches("@[a-z0-9_][a-z0-9_.-]{2,31}"))
            throw new IllegalArgumentException("Only local Loom addresses supported");
        return s;
    }
    private boolean local(String address){try{return address!=null&&address.equals(address(address));}catch(Exception e){return false;}}
    public void refreshChats(){selected=null;synchronize();}
    public void refreshMessages(String conversationId){selected=conversationId;synchronize();}
    private void synchronize(){
        if(closed||!active||!syncRunning.compareAndSet(false,true))return;
        submit(()->{
            try(AccountEnrollment.DeviceContext context=enrollment.openDeviceContext();ChatApi api=api(context)){
                store(context.session);
                ChatApi.Peer own=own(api,context);
                for(ChatApi.Conversation c:api.listConversations()){
                    if("direct".equals(c.kind)&&local(c.peerAddress)&&!c.peerAddress.equals(context.session.address)){
                        JSONObject existing=store.conversation(c.id);
                        String title=existing==null?c.peerAddress:existing.getString("title");
                        store.conversation(c.id,c.peerAddress,title);
                    }
                }
                // Small pages and bounded iterations; persist event+cursor before processing.
                processEvents(api,own,context);
                int pageSize=3;boolean caughtUp=false;
                for(int pageNumber=0;pageNumber<4;pageNumber++){
                    ChatApi.SyncPage page=api.sync(store.cursor(),pageSize);
                    ArrayList<JSONObject> rows=new ArrayList<>();
                    for(ChatApi.Event e:page.events)rows.add(new JSONObject().put("eventId",e.eventId).put("kind",e.kind).put("order",e.order).put("payload",e.payload));
                    try{if(!rows.isEmpty()||!page.nextCursor.equals(store.cursor()))store.stage(page.nextCursor,rows);}
                    catch(EncryptedChatStore.StorageFull full){if(pageSize>1){pageSize=1;pageNumber--;continue;}throw full;}
                    processEvents(api,own,context);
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
                }
                render(null);
            }catch(EncryptedChatStore.StorageFull e){safeRender(label(R.string.loom_chat_storage_full));}
            catch(SecurityException e){safeRender(label(R.string.loom_chat_security_blocked));}
            catch(Exception e){safeRender(label(R.string.loom_chat_connection_error));}
            finally{syncRunning.set(false);}
        });
    }
    private void processEvents(ChatApi api,ChatApi.Peer own,AccountEnrollment.DeviceContext context)throws Exception{
        HashMap<String,ChatApi.Peer> peers=new HashMap<>();
        List<JSONObject> events=store.events();
        Collections.sort(events,(a,b)->Long.compare(a.optLong("order"),b.optLong("order")));
        for(JSONObject row:events){
            String eventId=row.getString("eventId"),kind=row.getString("kind");
            JSONObject p=row.getJSONObject("payload");
            try{
                if("message.delivered".equals(kind)||"message.read".equals(kind)){
                    if("message.delivered".equals(kind)&&!"recipient-device".equals(p.optString("deliveryEvidence"))){store.discardEvent(eventId);continue;}
                    store.receipt(eventId,p.getString("clientId"),p.getString("messageId"),"message.read".equals(kind));continue;
                }
                if(!"TEXT".equals(p.optString("type"))||!DirectMessageCodec.PROTOCOL_VERSION.equals(p.optString("protocolVersion"))){store.quarantine(eventId,"unsupported-message");continue;}
                String conversation=p.getString("conversationId"), sender=p.getString("senderAddress");
                JSONObject c=store.conversation(conversation);
                if(c==null)continue; // next list sync may discover recipient-side conversation ID
                String peerAddress=c.getString("peer");
                if(store.pinFor(peerAddress)==null)continue; // require explicit identity confirmation
                ChatApi.Peer peer=peers.get(peerAddress);
                if(peer==null){peer=trusted(api,peerAddress);peers.put(peerAddress,peer);}
                ChatApi.Event event=ChatApi.Event.restore(kind,p,row.getLong("order"),eventId);
                String text=api.decryptText(event,own,peer,context.agreementSeed);
                String ciphertext=p.getString("ciphertext");
                DirectMessageCodec.Header header=DirectMessageCodec.inspect(ciphertext);
                long order=p.getLong("serverOrder");if(order<1)throw new SecurityException("Invalid message order");
                String clientId=p.getString("clientId"),messageId=p.getString("id");
                if(clientId.isEmpty()||clientId.length()>256||messageId.isEmpty()||messageId.length()>256)throw new SecurityException("Invalid message identifier");
                store.receive(eventId,conversation,header.senderIdentityId,clientId,messageId,ciphertext,header.signature,
                     text,sender.equals(context.session.address),order,timestamp(p.getString("createdAt")));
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
            if(c==null){store.failQueued(id);continue;}
            ChatApi.Peer peer;
            try{peer=trusted(api,c.getString("peer"));}
            catch(SecurityException blocked){store.failQueued(id);continue;}
            catch(ChatApi.HttpError lookup){if(lookup.status==404){blockedPeers.add(c.getString("peer"));store.failQueued(id);continue;}throw lookup;}
            ChatApi.Peer freshOwn=own(api,context);
            if(!ChatApi.deviceSet(freshOwn,peer).equals(m.getString("deviceSet"))){
                // Do not deliver old ciphertext after active devices change; do not
                // re-encrypt under the same idempotence key. User sees explicit failure.
                store.failQueued(id);continue;
            }
            String reply=m.isNull("replyId")?null:m.getString("replyId");
            ChatApi.PendingMessage pending=ChatApi.PendingMessage.restore(conversation,id,m.getString("ciphertext"),reply);
            try{
                ChatApi.SendReceipt receipt=api.send(pending);
                store.sent(id,receipt.messageId,receipt.serverOrder,timestamp(receipt.createdAt));
            }catch(ChatApi.HttpError error){if(error.status==400||error.status==403||error.status==404||error.status==409)store.failQueued(id);else throw error;}
        }
    }
    public void openSearch(String query){
        submit(()->{
            try(AccountEnrollment.DeviceContext context=enrollment.openDeviceContext();ChatApi api=api(context)){
                store(context.session);
                ChatApi.Peer peer=api.resolvePeer(address(query));
                if(peer.address.equals(context.session.address))throw new IllegalArgumentException("Choose another user");
                if(store.isPinned(peer.address,peer.identityId,peer.publicKey,peer.nodeId))openDirect(api,peer);
                else confirm(peer,()->{
                    try(AccountEnrollment.DeviceContext next=enrollment.openDeviceContext();ChatApi pinnedApi=api(next)){
                        ChatApi.Peer fresh=pinnedApi.resolvePeer(peer.address);fresh.requirePin(peer.identityId,peer.publicKey);
                        store.pin(fresh.address,fresh.identityId,fresh.publicKey,fresh.nodeId);openDirect(pinnedApi,fresh);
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
        selected=conversationId;
        submit(()->{
            try(AccountEnrollment.DeviceContext context=enrollment.openDeviceContext();ChatApi api=api(context)){
                store(context.session);JSONObject c=store.conversation(conversationId);
                if(c==null)throw new SecurityException("Unknown conversation");
                ChatApi.Peer peer=api.resolvePeer(c.getString("peer"));
                if(!store.isPinned(peer.address,peer.identityId,peer.publicKey,peer.nodeId)){
                    render(label(R.string.loom_chat_verify_peer));
                    confirm(peer,()->{
                        try(AccountEnrollment.DeviceContext next=enrollment.openDeviceContext();ChatApi a=api(next)){
                            ChatApi.Peer fresh=a.resolvePeer(peer.address);fresh.requirePin(peer.identityId,peer.publicKey);
                            store.pin(fresh.address,fresh.identityId,fresh.publicKey,fresh.nodeId);
                            store.conversation(conversationId,fresh.address,fresh.displayName);render(null);synchronize();
                        }catch(Exception e){safeRender(label(R.string.loom_chat_security_blocked));}
                    });
                    return;
                }
                store.conversation(conversationId,peer.address,peer.displayName);render(null);synchronize();
            }catch(Exception e){safeRender(label(R.string.loom_chat_security_blocked));}
        });
    }
    private void confirm(ChatApi.Peer peer,Runnable approved){
        if(!promptOpen.compareAndSet(false,true))return;
        ui(()->{
            new AlertDialog.Builder(activity).setTitle(R.string.loom_chat_verify_peer)
                .setMessage(activity.getString(R.string.loom_chat_peer_fingerprint,peer.address,peer.fingerprint))
                .setPositiveButton(R.string.loom_chat_pin_peer,(d,w)->submit(approved))
                .setNegativeButton(android.R.string.cancel,null)
                .setOnDismissListener(d->promptOpen.set(false)).show();
        });
    }
    public void sendText(String conversationId,String plaintext){
        if(!active||closed){ui(()->view.sendFinished(conversationId,false,label(R.string.loom_chat_connection_error)));return;}
        submit(()->{
            boolean queued=false;
            try(AccountEnrollment.DeviceContext context=enrollment.openDeviceContext();ChatApi api=api(context)){
                store(context.session);JSONObject c=store.conversation(conversationId);
                if(c==null)throw new SecurityException("Unknown conversation");
                ChatApi.Peer own=own(api,context), peer=trusted(api,c.getString("peer"));
                ChatApi.PendingMessage pending=api.prepareText(conversationId,own,peer,LoomContentProjection.encodeLiteral(plaintext),UUID.randomUUID().toString(),null);
                if(pending.deviceSet==null)throw new SecurityException("Missing recipient snapshot");
                DirectMessageCodec.Header header=DirectMessageCodec.inspect(pending.ciphertext);
                String canonical=DirectMessageCodec.decrypt(pending.ciphertext,context.session.address,context.local,context.local,context.agreementSeed,peer.identityId,null);
                store.queue(conversationId,pending.clientId,pending.ciphertext,header.signature,canonical,pending.deviceSet,null,System.currentTimeMillis());
                queued=true;ui(()->view.sendFinished(conversationId,true,null));render(null);
                // Flush exactly the durable envelope immediately. The next sync will
                // repeat a failed or uncertain send using the original client ID.
                flush(api,own,context);render(null);
            }catch(Exception e){
                int message=e instanceof EncryptedChatStore.StorageFull?R.string.loom_chat_storage_full:R.string.loom_chat_connection_error;
                if(!queued)ui(()->view.sendFinished(conversationId,false,label(message)));
                safeRender(label(message));
            }
        });
    }
    private void markRead(ChatApi api,String conversation)throws Exception{
        if(store.conversation(conversation)==null)return;
        // Never skip over a staged, unverified message in the same conversation.
        long ceiling=store.readCeiling(conversation);
        long max=0;for(JSONObject m:store.messages())if(conversation.equals(m.getString("conversation"))&&!m.getBoolean("outgoing"))max=Math.max(max,m.getLong("order"));
        max=Math.min(max,ceiling);
        if(max>store.readOrder(conversation)){api.markRead(conversation,max);store.markRead(conversation,max);}
    }
    private void render(String error)throws Exception{
        if(store==null){ui(()->view.showChats(Collections.emptyList(),false,error));return;}
        List<JSONObject> conversations=store.conversations(),messages=store.messages(),events=store.events();
        List<ChatRow> chats=new ArrayList<>();
        List<MessageRow> visible=new ArrayList<>();
        String id=selected;String title=null;boolean canSend=false;String reason=error;
        Collections.sort(messages,(a,b)->{int t=Long.compare(a.optLong("time"),b.optLong("time"));return t!=0?t:Long.compare(a.optLong("order"),b.optLong("order"));});
        for(JSONObject c:conversations){
            String conversation=c.getString("id"),peer=c.getString("peer"),name=c.getString("title");
            long latest=0,read=store.readOrder(conversation);String preview="";int unread=0;
            boolean verified=store.pinFor(peer)!=null;
            for(JSONObject m:messages){
                if(!conversation.equals(m.getString("conversation")))continue;
                long time=m.getLong("time");boolean outgoing=m.getBoolean("outgoing");
                String projected=LoomContentProjection.display(m.getString("text"),label(R.string.loom_content_attachment),label(R.string.loom_content_location),label(R.string.loom_content_unsupported));
                if(projected==null)continue; // original Flutter controls are not chat bubbles
                if(time>=latest){latest=time;preview=projected;}
                if(!outgoing&&m.getLong("order")>read)unread++;
                if(conversation.equals(id))visible.add(new MessageRow(m.getString("id"),projected,time,outgoing,Status.valueOf(m.getString("status"))));
            }
            if(!verified){for(JSONObject e:events)if(conversation.equals(e.getJSONObject("payload").optString("conversationId"))){preview=label(R.string.loom_chat_verify_peer);break;}}
            chats.add(new ChatRow(conversation,name,preview,latest,unread));
            if(conversation.equals(id)){title=name;canSend=verified&&!blockedPeers.contains(peer);if(!verified)reason=label(R.string.loom_chat_verify_peer);else if(!canSend)reason=label(R.string.loom_chat_security_blocked);else if(reason==null&&store.hasQuarantine(conversation))reason=label(R.string.loom_chat_quarantined);}
        }
        Collections.sort(chats,(a,b)->Long.compare(b.epochMillis,a.epochMillis));
        String currentTitle=title,currentReason=reason;boolean ready=canSend;
        ui(()->{view.showChats(chats,false,error);if(id!=null)view.showConversation(id,currentTitle,visible,false,currentReason,ready);});
    }
    private void safeRender(String error){try{render(error);}catch(Exception e){ui(()->view.showChats(null,false,error));}}
    private static long timestamp(String value){
        try{
            if(value==null||!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\\.[0-9]{3}Z"))return 0;
            SimpleDateFormat format=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",Locale.ROOT);format.setLenient(false);format.setTimeZone(TimeZone.getTimeZone("UTC"));
            Date date=format.parse(value);return date==null?0:date.getTime();
        }catch(Exception e){return 0;}
    }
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
    public void recoverSession(){
        new AlertDialog.Builder(activity).setTitle(R.string.loom_chat_recover_session)
             .setMessage(R.string.loom_chat_recovery_confirm)
             .setPositiveButton(R.string.loom_chat_recover_session,(d,w)->submit(()->{
                 try{enrollment.prepareDeviceRecovery();ui(()->{view.clearSensitiveState();signedOut.run();});}
                 catch(Exception e){safeRender(label(R.string.loom_chat_signout_failed));}
             })).setNegativeButton(android.R.string.cancel,null).show();
    }
    public void signOut(){
        // Second, explicit confirmation describes the consequences. No destructive
        // removal of local history; revoke this device and remove its auth receipt.
        new AlertDialog.Builder(activity).setTitle(R.string.loom_msg_sign_out)
             .setMessage(R.string.loom_chat_revoke_confirm)
             .setPositiveButton(R.string.loom_chat_revoke,(d,w)->submit(()->{
                 try(AccountEnrollment.DeviceContext context=enrollment.openDeviceContext();ChatApi api=api(context)){
                     api.revokeCurrentDevice();enrollment.finishSignOut(context.session.deviceId);
                     ui(()->{view.clearSensitiveState();signedOut.run();});
                 }catch(Exception e){safeRender(label(R.string.loom_chat_signout_failed));}
             }))
             .setNegativeButton(android.R.string.cancel,null).show();
    }
    @Override public void close(){closed=true;pause();}
}
