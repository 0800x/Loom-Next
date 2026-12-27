package io.loom.next.session;

import android.content.Context;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Single-worker encrypted inbox/outbox, address pins and sync cursor. A page is
 * durably staged before advancing the cursor, and delivery is acknowledged only
 * after decrypted content is committed. Never evicts history or replay evidence
 * silently. An alpha-sized 4 MiB limit fails closed instead of losing records. */
final class EncryptedChatStore {
    static final class StorageFull extends IOException{StorageFull(){super("Encrypted local chat store is full");}}
    private final KeystoreVault vault;
    private JSONObject root;
    private java.util.Map<String,String> replyServerIndex;
    private final String ownIdentity,ownAddress;
    EncryptedChatStore(Context context,AccountApi.Session session)throws Exception{
        this(new KeystoreVault(context,namespace(session.deviceId),"LoomNextChatVault-v1:"+session.deviceId,4*1024*1024),session);
    }
    private static String namespace(String deviceId)throws Exception{
        byte[] digest=java.security.MessageDigest.getInstance("SHA-256").digest(deviceId.getBytes(StandardCharsets.UTF_8));
        StringBuilder name=new StringBuilder("chat-");for(int i=0;i<16;i++)name.append(String.format(Locale.ROOT,"%02x",digest[i]&255));return name.toString();
    }
    EncryptedChatStore(KeystoreVault vault,AccountApi.Session session)throws Exception{
        this.vault=vault;ownIdentity=session.identityId;ownAddress=session.address;
        byte[] bytes=vault.load();
        if(bytes!=null){
            try{root=new JSONObject(new String(bytes,StandardCharsets.UTF_8));}
            finally{Arrays.fill(bytes,(byte)0);}
            if(root.getInt("version")!=1||!session.nodeId.equals(root.getString("node"))||!session.accountId.equals(root.getString("account"))||
               !session.deviceId.equals(root.getString("device"))||!session.identityId.equals(root.getString("identity")))
                throw new SecurityException("Chat store belongs to another account/device");
        }else{
            root=new JSONObject().put("version",1).put("node",session.nodeId).put("account",session.accountId)
              .put("device",session.deviceId).put("identity",session.identityId).put("cursor",JSONObject.NULL)
              .put("pins",new JSONObject()).put("conversations",new JSONObject()).put("messages",new JSONObject())
              .put("events",new JSONObject()).put("quarantine",new JSONObject()).put("reads",new JSONObject());
            commit(root);
        }
    }
    private JSONObject copy()throws JSONException{return new JSONObject(root.toString());}
    private void commit(JSONObject next)throws IOException,GeneralSecurityException{
        byte[] bytes=next.toString().getBytes(StandardCharsets.UTF_8);
        try{if(bytes.length>4*1024*1024)throw new StorageFull();vault.save(bytes);root=next;replyServerIndex=null;}finally{Arrays.fill(bytes,(byte)0);}
    }
    private static String key(String address){return address.toLowerCase(Locale.ROOT);}
    private static List<JSONObject> values(JSONObject x)throws JSONException{
        ArrayList<JSONObject> result=new ArrayList<>();Iterator<String> keys=x.keys();
        while(keys.hasNext())result.add(new JSONObject(x.getJSONObject(keys.next()).toString()));
        return result;
    }
    /** Narrow, read-only verified contact root projection. Does not instantiate a chat store,
     * create a missing vault, update direct history/cursor or expose message contents to groups. */
    static final class ConfirmedIdentityPin {
        final String address,identityId,publicKey,nodeId;
        private ConfirmedIdentityPin(String a,String i,String p,String n){address=a;identityId=i;publicKey=p;nodeId=n;}
        void require(ChatApi.Peer peer){if(!address.equals(peer.address)||!nodeId.equals(peer.nodeId))throw new SecurityException("Confirmed contact moved nodes or addresses");peer.requirePin(identityId,publicKey);}
    }
    static ConfirmedIdentityPin confirmedIdentityPin(Context context,AccountApi.Session session,String address)throws Exception{
        KeystoreVault vault=new KeystoreVault(context,namespace(session.deviceId),"LoomNextChatVault-v1:"+session.deviceId,4*1024*1024);byte[] bytes=vault.load();if(bytes==null)return null;
        try{JSONObject record=new JSONObject(new String(bytes,StandardCharsets.UTF_8));
            if(record.getInt("version")!=1||!session.nodeId.equals(record.getString("node"))||!session.accountId.equals(record.getString("account"))||!session.deviceId.equals(record.getString("device"))||!session.identityId.equals(record.getString("identity")))throw new SecurityException("Direct pins belong to another account/device");
            JSONObject pin=record.getJSONObject("pins").optJSONObject(key(address));if(pin==null)return null;
            if(!address.equals(pin.getString("address"))||!session.nodeId.equals(pin.getString("node")))throw new SecurityException("Direct contact pin mismatch");
            return new ConfirmedIdentityPin(address,pin.getString("identity"),pin.getString("publicKey"),pin.getString("node"));
        }finally{Arrays.fill(bytes,(byte)0);}
    }
    String cursor(){return root.isNull("cursor")?null:root.optString("cursor",null);}
    JSONObject pinFor(String address)throws JSONException{
        JSONObject p=root.getJSONObject("pins").optJSONObject(key(address));return p==null?null:new JSONObject(p.toString());
    }
    boolean isPinned(String address,String identity,String publicKey,String nodeId)throws JSONException{
        JSONObject p=pinFor(address);
        if(p==null)return false;
        if(!identity.equals(p.getString("identity"))||!publicKey.equals(p.getString("publicKey"))||!nodeId.equals(p.getString("node")))
            throw new SecurityException("Pinned contact identity changed");
        return true;
    }
    void pin(String address,String identity,String publicKey,String nodeId)throws Exception{
        if(isPinned(address,identity,publicKey,nodeId))return;
        JSONObject n=copy();n.getJSONObject("pins").put(key(address),new JSONObject().put("address",address)
                .put("identity",identity).put("publicKey",publicKey).put("node",nodeId));commit(n);
    }
    void conversation(String id,String peer,String title)throws Exception{
        JSONObject n=copy(), cs=n.getJSONObject("conversations"),old=cs.optJSONObject(id);
        if(old!=null&&!key(peer).equals(key(old.getString("peer"))))throw new SecurityException("Conversation peer changed");
        if(old!=null&&title.equals(old.optString("title"))&&peer.equals(old.optString("peer")))return;
        cs.put(id,new JSONObject().put("id",id).put("peer",peer).put("title",title));commit(n);
    }
    JSONObject conversation(String id)throws JSONException{
        JSONObject c=root.getJSONObject("conversations").optJSONObject(id);return c==null?null:new JSONObject(c.toString());
    }
    List<JSONObject> conversations()throws JSONException{return values(root.getJSONObject("conversations"));}
    List<JSONObject> pins()throws JSONException{return values(root.getJSONObject("pins"));}
    List<JSONObject> messages()throws JSONException{return values(root.getJSONObject("messages"));}
    List<JSONObject> events()throws JSONException{return values(root.getJSONObject("events"));}
    List<JSONObject> queued()throws JSONException{
        ArrayList<JSONObject> list=new ArrayList<>();for(JSONObject m:messages())if(m.getBoolean("outgoing")&&"QUEUED".equals(m.getString("status")))list.add(m);return list;
    }
    /** Stage all relevant events and move the cursor atomically. No plaintext or
      * server data is trusted merely because it was in a TLS response. */
    void stage(String nextCursor,List<JSONObject> incoming)throws Exception{
        if(nextCursor==null||nextCursor.length()>256)throw new IOException("Malformed sync cursor");
        JSONObject n=copy(), events=n.getJSONObject("events"), rejected=n.getJSONObject("quarantine");
        for(JSONObject event:incoming){
            String id=event.getString("eventId");
            if(id.isEmpty()||id.length()>512)throw new IOException("Invalid event ID");
            if(events.has(id)||rejected.has(id))continue;
            String kind=event.getString("kind");
            if("message.created".equals(kind)||"message.delivered".equals(kind)||"message.read".equals(kind))
                events.put(id,new JSONObject(event.toString()));
        }
        n.put("cursor",nextCursor);commit(n);
    }
    void discardEvent(String eventId)throws Exception{
        JSONObject n=copy();n.getJSONObject("events").remove(eventId);commit(n);
    }
    void quarantine(String eventId,String reason)throws Exception{
        JSONObject n=copy(), es=n.getJSONObject("events");JSONObject ev=es.optJSONObject(eventId);
        if(ev==null)return;ev.put("reason",reason);n.getJSONObject("quarantine").put(eventId,ev);es.remove(eventId);commit(n);
    }
    private static String messageKey(String identity,String clientId){return identity+"|"+clientId;}
    private static JSONObject replay(JSONObject messages,String identity,String signature)throws JSONException{
        Iterator<String> keys=messages.keys();
        while(keys.hasNext()){JSONObject m=messages.getJSONObject(keys.next());if(identity.equals(m.optString("senderIdentity"))&&signature.equals(m.optString("signature")))return m;}
        return null;
    }
    JSONObject outgoing(String clientId)throws JSONException{
        JSONObject m=root.getJSONObject("messages").optJSONObject(messageKey(ownIdentity,clientId));
        return m==null?null:new JSONObject(m.toString());
    }
    JSONObject message(String id)throws JSONException{
        JSONObject m=root.getJSONObject("messages").optJSONObject(id);
        return m==null?null:new JSONObject(m.toString());
    }
    /** Worker-only authenticated reply target. Never return raw content or
     * the server ID through a UI DTO; the UI gets only the opaque rowId. */
    static final class ReplyTarget {
        final String rowId,serverId,clientId,senderAddress,rawText;
        ReplyTarget(String rowId,String serverId,String clientId,String senderAddress,String rawText){
            this.rowId=rowId;this.serverId=serverId;this.clientId=clientId;this.senderAddress=senderAddress;this.rawText=rawText;
        }
    }
    private JSONObject uniqueServerTarget(String conversation,String serverId,boolean aliasAllowed)throws JSONException{
        String suffix=LoomReplyBinding.suffix(serverId);
        if(suffix==null)return null;
        JSONObject messages=root.getJSONObject("messages");
        // Rebuild at most once per authenticated vault revision, so rendering
        // N reply affordances does not repeatedly scan all N history rows.
        if(replyServerIndex==null){
            java.util.Map<String,String> index=new java.util.HashMap<>();
            Iterator<String> keys=messages.keys();
            while(keys.hasNext()){
                String key=keys.next();JSONObject row=messages.getJSONObject(key);
                String part=LoomReplyBinding.suffix(row.optString("messageId",null));
                if(part==null)continue;
                // Any duplicate UUID, even one in a different conversation,
                // makes this target ambiguous. Never search across conversations.
                index.put(part,index.containsKey(part)?null:key);
            }
            replyServerIndex=index;
        }
        String id=replyServerIndex.get(suffix);
        JSONObject result=id==null?null:messages.optJSONObject(id);
        if(result==null||!conversation.equals(result.getString("conversation"))||
            (!aliasAllowed&&!serverId.equals(result.getString("messageId"))))return null;
        return new JSONObject(result.toString());
    }
    private ReplyTarget verifiedTarget(String conversation,JSONObject row)throws Exception{
        if(row==null||!conversation.equals(row.getString("conversation"))||!LoomReplyBinding.eligible(row))
            throw new SecurityException("Reply target is not a confirmed message in this conversation");
        JSONObject c=conversation(conversation);
        if(c==null)throw new SecurityException("Unknown reply conversation");
        String peerAddress=c.getString("peer"),rowId=row.getString("id"),clientId=row.getString("clientId"),senderIdentity=row.getString("senderIdentity");
        JSONObject pinned=pinFor(peerAddress);
        boolean outgoing=row.getBoolean("outgoing");
        if(pinned==null||!rowId.equals(messageKey(senderIdentity,clientId))||
           !senderIdentity.equals(outgoing?ownIdentity:pinned.getString("identity")))
            throw new SecurityException("Reply target sender is not pinned in this conversation");
        if(clientId.isEmpty()||clientId.length()>256||clientId.indexOf('\r')>=0||clientId.indexOf('\n')>=0||clientId.indexOf('\0')>=0)
            throw new SecurityException("Invalid verified reply client ID");
        io.loom.next.auth.DirectMessageCodec.Header h=LoomReplyBinding.authenticatedHeader(row);
        if(!h.senderAddress.equals(outgoing?ownAddress:peerAddress))throw new SecurityException("Reply target sender address changed");
        return new ReplyTarget(rowId,row.getString("messageId"),clientId,h.senderAddress,row.getString("text"));
    }
    ReplyTarget requireReplyTarget(String conversation,String targetRowId)throws Exception{
        if(targetRowId==null||targetRowId.isEmpty()||targetRowId.length()>1024||targetRowId.startsWith("draft:"))
            throw new SecurityException("Select a confirmed reply message");
        JSONObject selected=message(targetRowId);
        ReplyTarget target=verifiedTarget(conversation,selected);
        JSONObject unique=uniqueServerTarget(conversation,target.serverId,false);
        if(unique==null||!target.rowId.equals(unique.getString("id")))throw new SecurityException("Ambiguous reply target");
        return target;
    }
    boolean canReply(String conversation,String targetRowId){
        try{requireReplyTarget(conversation,targetRowId);return true;}catch(Exception invalid){return false;}
    }
    /** The signed reply ID may be the peer's rmsg_/msg_ counterpart; resolve
     * only an earlier confirmed, uniquely identified row in this conversation.
     * Incoming quote fallback strings are never used as presentation data. */
    ReplyTarget resolveReplyTarget(String conversation,JSONObject replyRow)throws Exception{
        if(replyRow==null||!conversation.equals(replyRow.getString("conversation")))return null;
        if(replyRow.has("replyId")&&replyRow.isNull("replyId"))return null;
        io.loom.next.auth.DirectMessageCodec.Header h=LoomReplyBinding.authenticatedHeader(replyRow);
        if(!LoomReplyBinding.isServerId(h.replyToMessageId))return null;
        boolean outgoing=replyRow.getBoolean("outgoing");
        JSONObject target=uniqueServerTarget(conversation,h.replyToMessageId,!outgoing);
        if(target==null||replyRow.getString("id").equals(target.getString("id"))||
            !LoomReplyBinding.targetPrecedes(replyRow,target))return null;
        ReplyTarget verified=verifiedTarget(conversation,target);
        // The original content-v1 encrypted quote carries additional stable
        // sender/client ID metadata. If present, require consistency, but
        // never display a sender-provided fallback excerpt.
        if(!LoomContentProjection.replyMatches(replyRow.getString("text"),verified.clientId,verified.senderAddress))return null;
        return verified;
    }
    private void requireQueuedReply(String conversation,String replyId,String ciphertext,String signature,String plaintext)throws Exception{
        ReplyTarget target=verifiedTarget(conversation,uniqueServerTarget(conversation,replyId,false));
        io.loom.next.auth.DirectMessageCodec.Header h=io.loom.next.auth.DirectMessageCodec.inspect(ciphertext);
        if(!replyId.equals(h.replyToMessageId)||!ownIdentity.equals(h.senderIdentityId)||!ownAddress.equals(h.senderAddress)||
           !signature.equals(h.signature)||!LoomContentProjection.replyMatches(plaintext,target.clientId,target.senderAddress))
            throw new SecurityException("Queued reply target differs from signed envelope");
    }
    void queue(String conversation,String clientId,String ciphertext,String signature,String plaintext,String deviceSet,String replyId,long time)throws Exception{
        if(replyId!=null)requireQueuedReply(conversation,replyId,ciphertext,signature,plaintext);
        JSONObject n=copy(), ms=n.getJSONObject("messages");
        if(!n.getJSONObject("conversations").has(conversation))throw new SecurityException("Unknown conversation");
        String id=messageKey(ownIdentity,clientId);
        if(ms.has(id)||replay(ms,ownIdentity,signature)!=null)throw new SecurityException("Duplicate outgoing message");
        ms.put(id,new JSONObject().put("id",id).put("clientId",clientId).put("conversation",conversation).put("senderIdentity",ownIdentity)
            .put("ciphertext",ciphertext).put("signature",signature).put("text",plaintext).put("deviceSet",deviceSet)
            .put("replyId",replyId==null?JSONObject.NULL:replyId).put("time",time).put("order",0).put("outgoing",true).put("status","QUEUED").put("acknowledged",true));
        commit(n);
    }
    void sent(String clientId,String messageId,long order,long time)throws Exception{
        JSONObject n=copy(),m=n.getJSONObject("messages").optJSONObject(messageKey(ownIdentity,clientId));
        if(m==null)throw new SecurityException("Unknown sent message");
        if(m.has("messageId")&&!messageId.equals(m.getString("messageId")))throw new SecurityException("Server message ID changed");
        JSONObject all=n.getJSONObject("messages");Iterator<String> ids=all.keys();
        while(ids.hasNext()){JSONObject other=all.getJSONObject(ids.next());if(!other.getString("id").equals(m.getString("id"))&&
            (messageId.equals(other.optString("messageId",null))||LoomReplyBinding.sameServerMessage(messageId,other.optString("messageId",null))))
                throw new SecurityException("Server reply identifier reused");}
        m.put("messageId",messageId).put("order",order).put("time",time);
        if("QUEUED".equals(m.getString("status")))m.put("status","SENT");
        commit(n);
    }
    void failQueued(String clientId)throws Exception{
        JSONObject n=copy(),m=n.getJSONObject("messages").optJSONObject(messageKey(ownIdentity,clientId));
        if(m!=null&&"QUEUED".equals(m.getString("status"))){m.put("status","FAILED");commit(n);}
    }
    /** Save authenticated/decrypted content and remove staged event in one durable
     * transaction. Replays with changed routing/IDs are retained in quarantine. */
    boolean receive(String eventId,String conversation,String senderIdentity,String clientId,String messageId,
                    String ciphertext,String signature,String plaintext,boolean outgoing,long order,long time)throws Exception{
        return receive(eventId,conversation,senderIdentity,clientId,messageId,ciphertext,signature,plaintext,outgoing,order,time,null);
    }
    boolean receive(String eventId,String conversation,String senderIdentity,String clientId,String messageId,
                    String ciphertext,String signature,String plaintext,boolean outgoing,long order,long time,String replyId)throws Exception{
        if(replyId!=null){
            io.loom.next.auth.DirectMessageCodec.Header h=io.loom.next.auth.DirectMessageCodec.inspect(ciphertext);
            if(!replyId.equals(h.replyToMessageId)||!senderIdentity.equals(h.senderIdentityId)||!signature.equals(h.signature))
                throw new SecurityException("Received reply metadata differs from verified envelope");
        }
        JSONObject n=copy(),ms=n.getJSONObject("messages"),events=n.getJSONObject("events");
        if(!n.getJSONObject("conversations").has(conversation))throw new SecurityException("Unknown conversation");
        if(outgoing!=ownIdentity.equals(senderIdentity))throw new SecurityException("Sender direction mismatch");
        String id=messageKey(senderIdentity,clientId);
        JSONObject old=ms.optJSONObject(id),duplicate=replay(ms,senderIdentity,signature);
        boolean conflictingServerId=false;Iterator<String> messageIds=ms.keys();
        while(messageIds.hasNext()){JSONObject m=ms.getJSONObject(messageIds.next());if((messageId.equals(m.optString("messageId",""))||LoomReplyBinding.sameServerMessage(messageId,m.optString("messageId",null)))&&!id.equals(m.getString("id")))conflictingServerId=true;}
        if(conflictingServerId||(duplicate!=null&&!id.equals(duplicate.getString("id")))||
           (old!=null&&(!ciphertext.equals(old.getString("ciphertext"))||!conversation.equals(old.getString("conversation"))||
             !plaintext.equals(old.getString("text"))||(old.has("messageId")&&!messageId.equals(old.getString("messageId")))||
             (old.has("replyId")&&!java.util.Objects.equals(replyId,old.isNull("replyId")?null:old.getString("replyId")))))){
            JSONObject ev=events.optJSONObject(eventId);if(ev!=null)n.getJSONObject("quarantine").put(eventId,ev.put("reason","replay-or-message-conflict"));
            events.remove(eventId);commit(n);return false;
        }
        if(old==null){
            old=new JSONObject().put("id",id).put("clientId",clientId).put("conversation",conversation).put("senderIdentity",senderIdentity)
               .put("ciphertext",ciphertext).put("signature",signature).put("text",plaintext).put("outgoing",outgoing)
               .put("status",outgoing?"SENT":"RECEIVED").put("acknowledged",outgoing);
            ms.put(id,old);
        }else if(outgoing&&"QUEUED".equals(old.getString("status")))old.put("status","SENT");
        // Persist the verified signed reply ID on all new rows. Legacy rows
        // without replyId remain compatible through authenticatedHeader().
        old.put("replyId",replyId==null?JSONObject.NULL:replyId).put("messageId",messageId).put("order",order).put("time",time);
        events.remove(eventId);commit(n);return true;
    }
    void receipt(String eventId,String clientId,String messageId,boolean read)throws Exception{
        JSONObject n=copy(),m=n.getJSONObject("messages").optJSONObject(messageKey(ownIdentity,clientId));
        if(m==null||!messageId.equals(m.optString("messageId","")))return; // retry after own message.created
        if(read||!"READ".equals(m.getString("status")))m.put("status",read?"READ":"DELIVERED");
        n.getJSONObject("events").remove(eventId);commit(n);
    }
    List<String> pendingAcks()throws JSONException{
        List<String> ids=new ArrayList<>();java.util.HashMap<String,Integer> counts=new java.util.HashMap<>();
        List<JSONObject> all=messages();
        for(JSONObject m:all)if(!m.getBoolean("outgoing")){String id=m.getString("clientId");Integer n=counts.get(id);counts.put(id,n==null?1:n+1);}
        java.util.HashSet<String> uncertain=new java.util.HashSet<>();
        for(String section:new String[]{"events","quarantine"})for(JSONObject e:values(root.getJSONObject(section)))
            if("message.created".equals(e.optString("kind"))){String id=e.getJSONObject("payload").optString("clientId","");if(!id.isEmpty())uncertain.add(id);}
        for(JSONObject m:all)if(!m.getBoolean("outgoing")&&!m.getBoolean("acknowledged")&&ids.size()<50&&Integer.valueOf(1).equals(counts.get(m.getString("clientId")))&&!uncertain.contains(m.getString("clientId")))ids.add(m.getString("clientId"));
        return ids;
    }
    void acknowledge(List<String> ids)throws Exception{
        JSONObject n=copy(),ms=n.getJSONObject("messages");Iterator<String> all=ms.keys();
        while(all.hasNext()){JSONObject m=ms.getJSONObject(all.next());if(!m.getBoolean("outgoing")&&ids.contains(m.getString("clientId")))m.put("acknowledged",true);}
        commit(n);
    }
    boolean hasUnverified(String conversation)throws JSONException{
        for(String section:new String[]{"events","quarantine"})for(JSONObject e:values(root.getJSONObject(section)))
            if("message.created".equals(e.optString("kind"))&&conversation.equals(e.getJSONObject("payload").optString("conversationId")))return true;
        return false;
    }
    /** The server uses through-order read receipts, so never advance past an
     * unverified message. Valid messages before the barrier can still be marked read. */
    long readCeiling(String conversation)throws JSONException{
        long ceiling=Long.MAX_VALUE;
        for(String section:new String[]{"events","quarantine"})for(JSONObject e:values(root.getJSONObject(section))){
            if(!"message.created".equals(e.optString("kind")))continue;
            JSONObject payload=e.getJSONObject("payload");if(!conversation.equals(payload.optString("conversationId")))continue;
            long order=payload.optLong("serverOrder",0);ceiling=Math.min(ceiling,order<=0?0:order-1);
        }
        return ceiling;
    }
    boolean hasQuarantine(String conversation)throws JSONException{
        for(JSONObject e:values(root.getJSONObject("quarantine")))if("message.created".equals(e.optString("kind"))&&conversation.equals(e.getJSONObject("payload").optString("conversationId")))return true;
        return false;
    }
    long readOrder(String conversation)throws JSONException{return root.getJSONObject("reads").optLong(conversation,0);}
    void markRead(String conversation,long order)throws Exception{
        if(order<=readOrder(conversation))return;JSONObject n=copy();n.getJSONObject("reads").put(conversation,order);commit(n);
    }
}
