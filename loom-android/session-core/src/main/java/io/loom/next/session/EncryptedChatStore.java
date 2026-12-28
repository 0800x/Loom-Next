package io.loom.next.session;

import android.content.Context;
import io.loom.next.auth.DirectMessageCodec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.HashSet;
import java.security.MessageDigest;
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
    private final java.util.Map<String,java.util.Map<String,DirectControlFold.State>> controlCache=new java.util.HashMap<>();
    private final java.util.Map<String,java.util.Map<String,Integer>> controlCounts=new java.util.HashMap<>();
    private final String ownIdentity,ownAddress,ownDevice,ownNode;
    private boolean poisoned;
    private static final int MAX_LEGACY_CANDIDATES=64,MAX_LEGACY_BYTES=512*1024;
    enum LegacyStage { STAGED, STAGED_HINT_CONFLICT, DUPLICATE_CANDIDATE, REWRAPPED_CANDIDATE, ALREADY_AUTHENTICATED, REWRAPPED_AUTHENTICATED, CAPACITY }
    EncryptedChatStore(Context context,AccountApi.Session session)throws Exception{
        this(new KeystoreVault(context,namespace(session.deviceId),"LoomNextChatVault-v1:"+session.deviceId,4*1024*1024),session);
    }
    private static String namespace(String deviceId)throws Exception{
        byte[] digest=java.security.MessageDigest.getInstance("SHA-256").digest(deviceId.getBytes(StandardCharsets.UTF_8));
        StringBuilder name=new StringBuilder("chat-");for(int i=0;i<16;i++)name.append(String.format(Locale.ROOT,"%02x",digest[i]&255));return name.toString();
    }
    EncryptedChatStore(KeystoreVault vault,AccountApi.Session session)throws Exception{
        this.vault=vault;ownIdentity=session.identityId;ownAddress=session.address;ownDevice=session.deviceId;ownNode=session.nodeId;
        byte[] bytes=vault.load();
        if(bytes!=null){
            try{root=new JSONObject(new String(bytes,StandardCharsets.UTF_8));}
            finally{Arrays.fill(bytes,(byte)0);}
            if(root.getInt("version")!=1||!session.nodeId.equals(root.getString("node"))||!session.accountId.equals(root.getString("account"))||
               !session.deviceId.equals(root.getString("device"))||!session.identityId.equals(root.getString("identity")))
                throw new SecurityException("Chat store belongs to another account/device");
            migrateDigestIndex();
        }else{
            root=new JSONObject().put("version",1).put("node",session.nodeId).put("account",session.accountId)
              .put("device",session.deviceId).put("identity",session.identityId).put("cursor",JSONObject.NULL)
              .put("pins",new JSONObject()).put("conversations",new JSONObject()).put("messages",new JSONObject())
              .put("events",new JSONObject()).put("quarantine",new JSONObject()).put("reads",new JSONObject()).put("legacyCandidates",new JSONObject());
            commit(root);
        }
    }
    private void requireUsable(){if(poisoned)throw new IllegalStateException("Chat vault write uncertain; reopen before continuing");}
    /** Exact worker custody scope; no additional writer or credential exposure. */
    void requireRecipientCandidateScope(AccountApi.Session scope)throws JSONException{
        requireUsable();if(scope==null||!scope.nodeId.equals(root.getString("node"))||!scope.accountId.equals(root.getString("account"))||!scope.identityId.equals(root.getString("identity"))||!scope.deviceId.equals(root.getString("device"))||!scope.address.equals(ownAddress))throw new SecurityException("Recipient candidate scope changed");
    }
    private JSONObject copy()throws JSONException{requireUsable();return new JSONObject(root.toString());}
    private void commit(JSONObject next)throws IOException,GeneralSecurityException{
        byte[] bytes=next.toString().getBytes(StandardCharsets.UTF_8);
        try{requireUsable();if(bytes.length>4*1024*1024)throw new StorageFull();try{vault.save(bytes);}catch(IOException|GeneralSecurityException|RuntimeException|Error uncertain){poisoned=true;throw uncertain;}root=next;replyServerIndex=null;controlCache.clear();controlCounts.clear();}finally{Arrays.fill(bytes,(byte)0);}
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
    String cursor(){requireUsable();return root.isNull("cursor")?null:root.optString("cursor",null);}
    JSONObject pinFor(String address)throws JSONException{
        requireUsable();JSONObject p=root.getJSONObject("pins").optJSONObject(key(address));return p==null?null:new JSONObject(p.toString());
    }
    boolean isPinned(String address,String identity,String publicKey,String nodeId)throws JSONException{
        JSONObject p=pinFor(address);
        if(p==null)return false;
        if(!identity.equals(p.getString("identity"))||!publicKey.equals(p.getString("publicKey"))||!nodeId.equals(p.getString("node")))
            throw new SecurityException("Pinned contact identity changed");
        return true;
    }
    void pin(String address,String identity,String publicKey,String nodeId)throws Exception{
        if(!FederatedAddress.validPeerNode(address,nodeId,FederatedAddress.parse(ownAddress).authority,ownNode))throw new SecurityException("Invalid peer home-node pin");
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
        requireUsable();JSONObject c=root.getJSONObject("conversations").optJSONObject(id);return c==null?null:new JSONObject(c.toString());
    }
    List<JSONObject> conversations()throws JSONException{requireUsable();return values(root.getJSONObject("conversations"));}
    List<JSONObject> pins()throws JSONException{return values(root.getJSONObject("pins"));}
    List<JSONObject> messages()throws JSONException{requireUsable();return values(root.getJSONObject("messages"));}
    List<JSONObject> events()throws JSONException{requireUsable();return values(root.getJSONObject("events"));}
    List<JSONObject> queued()throws JSONException{
        ArrayList<JSONObject> list=new ArrayList<>();for(JSONObject m:messages())if(m.getBoolean("outgoing")&&"QUEUED".equals(m.getString("status"))&&!m.optBoolean("liveJournal",false))list.add(m);return list;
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
    private static JSONObject replay(JSONObject messages,String identity,String signature,String digest)throws JSONException{
        Iterator<String> keys=messages.keys();
        while(keys.hasNext()){JSONObject m=messages.getJSONObject(keys.next());if(identity.equals(m.optString("senderIdentity"))&&(signature.equals(m.optString("signature"))||digest.equals(m.optString("envelopeDigest"))))return m;}
        return null;
    }
    private static int encodedLength(JSONObject json){byte[] b=json.toString().getBytes(StandardCharsets.UTF_8);try{return b.length;}finally{Arrays.fill(b,(byte)0);}}
    private static String hash(String value){
        byte[] bytes=value.getBytes(StandardCharsets.UTF_8);try{byte[] hash=MessageDigest.getInstance("SHA-256").digest(bytes);char[] out=new char[hash.length*2];String hex="0123456789abcdef";for(int i=0;i<hash.length;i++){out[i*2]=hex.charAt((hash[i]&255)>>>4);out[i*2+1]=hex.charAt(hash[i]&15);}return new String(out);}
        catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}finally{Arrays.fill(bytes,(byte)0);}
    }
    private static String id(String value,int max){if(value==null||value.isEmpty()||value.length()>max||value.indexOf('\r')>=0||value.indexOf('\n')>=0||value.indexOf('\0')>=0)throw new SecurityException("Invalid direct identifier");return value;}
    private static String digestKey(String sender,String digest){return sender+"|"+digest;}
    private static String optional(JSONObject row,String field)throws JSONException{return row.isNull(field)?null:row.getString(field);}
    private static String stableBinding(String a,String b){if(a.equals(b)||a.indexOf('|')>=0||b.indexOf('|')>=0)throw new SecurityException("Invalid direct participant binding");return "Loom-Direct-Participants-v1|"+(a.compareTo(b)<0?a+"|"+b:b+"|"+a);}
    /** Store consumes only canonical envelopes already cryptographically authenticated/generated by
     * the worker. Validate all row/pin routing again; migration trusts prior AEAD-authenticated vault
     * records, not an arbitrary envelope supplied by a transport. */
    private DirectMessageCodec.Header requireEnvelope(JSONObject snapshot,String conversation,String senderIdentity,String ciphertext,String signature,String reply,boolean outgoing)throws JSONException{
        DirectMessageCodec.Header h=DirectMessageCodec.inspect(ciphertext);JSONObject c=snapshot.getJSONObject("conversations").optJSONObject(conversation);
        if(c==null||outgoing!=ownIdentity.equals(senderIdentity))throw new SecurityException("Unknown direct conversation or sender direction");String peer=c.getString("peer");JSONObject p=snapshot.getJSONObject("pins").optJSONObject(key(peer));
        if(p==null||!FederatedAddress.validPeerNode(peer,p.getString("node"),FederatedAddress.parse(ownAddress).authority,ownNode)||!peer.equals(p.getString("address"))||!senderIdentity.equals(outgoing?ownIdentity:p.getString("identity"))||!h.senderIdentityId.equals(senderIdentity)||!h.senderAddress.equals(outgoing?ownAddress:peer)||!h.signature.equals(signature)||!Objects.equals(h.replyToMessageId,reply)||!stableBinding(ownIdentity,p.getString("identity")).equals(h.conversationId))throw new SecurityException("Direct envelope does not match stored participant pin");return h;
    }
    private boolean remoteConversation(JSONObject snapshot,String conversation)throws JSONException{
        JSONObject c=snapshot.getJSONObject("conversations").optJSONObject(conversation);if(c==null)throw new SecurityException("Unknown direct conversation");return !FederatedAddress.isLocal(c.getString("peer"),FederatedAddress.parse(ownAddress).authority);
    }
    private void requireRemoteText(JSONObject snapshot,String conversation,String plaintext,String reply,String type)throws JSONException{if(remoteConversation(snapshot,conversation))RemoteTextPolicy.require(plaintext,reply,type);}
    private static String candidateOutcome(JSONObject candidate,String conversation,String digest,String ciphertext,String plaintext,String signature,String reply,String client)throws JSONException{
        if(!conversation.equals(candidate.getString("conversation"))||!digest.equals(candidate.getString("envelopeDigest"))||!ciphertext.equals(candidate.getString("ciphertext"))||!hash(plaintext).equals(candidate.getString("textDigest"))||!signature.equals(candidate.getString("signature"))||!Objects.equals(reply,optional(candidate,"replyId")))return "REJECTED_CANDIDATE_CONTEXT";
        return client.equals(candidate.getString("untrustedClientId"))?"RECONCILED_MATCHED_HINT":"RECONCILED_DIFFERENT_HINT";
    }
    /** Additive schema v1 migration. Existing real native rows are canonical Direct-v1 and previously
     * authenticated by the coordinator. Keep all existing IDs, statuses, cursor, pending outbox and
     * read/receipt state unchanged. Never silently reset or delete malformed old history. */
    private void migrateDigestIndex()throws Exception{
        JSONObject n=copy(),ms=n.getJSONObject("messages");boolean changed=false;
        if(!n.has("legacyCandidates")){n.put("legacyCandidates",new JSONObject());changed=true;}
        JSONObject candidates=n.getJSONObject("legacyCandidates");HashSet<String> digests=new HashSet<>(),signatures=new HashSet<>();Iterator<String> rows=ms.keys();
        while(rows.hasNext()){
            String rowKey=rows.next();JSONObject row=ms.getJSONObject(rowKey);String sender=row.getString("senderIdentity"),client=id(row.getString("clientId"),256),ct=row.getString("ciphertext"),sig=row.getString("signature"),conversation=row.getString("conversation");
            if(!rowKey.equals(messageKey(sender,client))||!rowKey.equals(row.getString("id")))throw new SecurityException("Invalid existing direct row identity");
            DirectMessageCodec.Header h=DirectMessageCodec.inspect(ct);String reply=row.has("replyId")?optional(row,"replyId"):h.replyToMessageId;requireEnvelope(n,conversation,sender,ct,sig,reply,row.getBoolean("outgoing"));requireRemoteText(n,conversation,row.getString("text"),reply,row.optString("type","TEXT"));String digest=hash(ct);
            if(!digests.add(digestKey(sender,digest))||!signatures.add(digestKey(sender,sig)))throw new SecurityException("Existing canonical direct replay conflict");
            if(row.has("envelopeDigest")){if(!digest.equals(row.getString("envelopeDigest")))throw new SecurityException("Existing direct digest mismatch");}else{row.put("envelopeDigest",digest);changed=true;}
            String ck=digestKey(sender,digest);JSONObject candidate=candidates.optJSONObject(ck);
            if(candidate!=null){validateCandidate(n,ck,candidate);row.put("legacyReconciliation",candidateOutcome(candidate,conversation,digest,ct,row.getString("text"),sig,reply,client));candidates.remove(ck);changed=true;}
        }
        Iterator<String> staged=candidates.keys();while(staged.hasNext()){String k=staged.next();validateCandidate(n,k,candidates.getJSONObject(k));}
        if(candidates.length()>MAX_LEGACY_CANDIDATES||encodedLength(candidates)>MAX_LEGACY_BYTES)throw new SecurityException("Existing DTN candidate bounds exceeded");
        // Earlier versions quarantined unsupported SYSTEM before authentication.
        // Retry only those exact encrypted authoritative events against current pins.
        JSONObject quarantined=n.getJSONObject("quarantine"),events=n.getJSONObject("events");java.util.List<String> retry=new java.util.ArrayList<>();java.util.Iterator<String> q=quarantined.keys();while(q.hasNext()){String k=q.next();JSONObject event=quarantined.optJSONObject(k),payload=event==null?null:event.optJSONObject("payload");if(payload!=null&&"unsupported-message".equals(event.optString("reason"))&&"message.created".equals(event.optString("kind"))&&"SYSTEM".equals(payload.optString("type"))&&DirectMessageCodec.PROTOCOL_VERSION.equals(payload.optString("protocolVersion"))&&!events.has(k))retry.add(k);}for(String k:retry){JSONObject event=quarantined.getJSONObject(k);event.remove("reason");events.put(k,event);quarantined.remove(k);changed=true;}
        if(changed)commit(n);
    }
    private void validateCandidate(JSONObject snapshot,String candidateKey,JSONObject c)throws JSONException{
        String sender=c.getString("senderIdentity"),digest=c.getString("envelopeDigest"),ciphertext=c.getString("ciphertext"),sig=c.getString("signature"),conversation=c.getString("conversation");
        id(c.getString("untrustedClientId"),256);if(c.length()!=10||!digest.matches("[0-9a-f]{64}")||!c.getString("textDigest").matches("[0-9a-f]{64}")||!candidateKey.equals(digestKey(sender,digest))||!digest.equals(hash(ciphertext))||!ownDevice.equals(c.getString("localDevice")))throw new SecurityException("Invalid durable DTN candidate");
        if(remoteConversation(snapshot,conversation))throw new SecurityException("Federated legacy recipient custody unsupported");DirectMessageCodec.Header h=requireEnvelope(snapshot,conversation,sender,ciphertext,sig,optional(c,"replyId"),false);if(!h.senderAddress.equals(c.getString("senderAddress")))throw new SecurityException("Candidate sender mismatch");
    }
    /** Worker-only speculative legacy intake. No row enters messages or receipt/read/cursor paths.
     * Outer clientId is an untrusted hint, never a uniqueness reservation; different verified
     * envelopes may legitimately carry colliding hints. No plaintext, server ID, time/order or
     * status is added to the candidate ledger. Same verified ciphertext is one durable candidate
     * across packet IDs, retry generations and process restarts. */
    LegacyStage stageLegacy(String conversation,String untrustedClientId,DirectMessageCodec.VerifiedEnvelope proof)throws Exception{
        requireUsable();id(untrustedClientId,256);if(proof==null||!ownIdentity.equals(proof.localIdentityId)||!ownDevice.equals(proof.localDeviceId)||ownIdentity.equals(proof.header.senderIdentityId)||!proof.peerIdentityId.equals(proof.header.senderIdentityId))throw new SecurityException("Legacy proof enrollment/direction mismatch");
        JSONObject n=copy(),ms=n.getJSONObject("messages"),candidates=n.getJSONObject("legacyCandidates");if(remoteConversation(n,conversation))throw new SecurityException("Federated legacy recipient custody unsupported");String ct=proof.exactCiphertext(),digest=hash(ct),sender=proof.header.senderIdentityId,sig=proof.header.signature,reply=proof.header.replyToMessageId;
        if(!digest.equals(proof.digest))throw new SecurityException("Legacy proof canonical digest mismatch");requireEnvelope(n,conversation,sender,ct,sig,reply,false);String ck=digestKey(sender,digest);JSONObject current=replay(ms,sender,sig,digest);
        if(current!=null){if(!digest.equals(current.getString("envelopeDigest"))||!ct.equals(current.getString("ciphertext"))||!conversation.equals(current.getString("conversation"))||!proof.verifiedPlaintext().equals(current.getString("text")))throw new SecurityException("Legacy envelope conflicts with authenticated message");return untrustedClientId.equals(current.getString("clientId"))?LegacyStage.ALREADY_AUTHENTICATED:LegacyStage.REWRAPPED_AUTHENTICATED;}
        JSONObject existing=candidates.optJSONObject(ck);if(existing!=null){validateCandidate(n,ck,existing);if(!conversation.equals(existing.getString("conversation"))||!ct.equals(existing.getString("ciphertext"))||!hash(proof.verifiedPlaintext()).equals(existing.getString("textDigest")))throw new SecurityException("Legacy candidate context conflict");return untrustedClientId.equals(existing.getString("untrustedClientId"))?LegacyStage.DUPLICATE_CANDIDATE:LegacyStage.REWRAPPED_CANDIDATE;}
        boolean hintConflict=false;Iterator<String> ids=ms.keys();while(ids.hasNext()){JSONObject row=ms.getJSONObject(ids.next());if(untrustedClientId.equals(row.getString("clientId")))hintConflict=true;}
        Iterator<String> other=candidates.keys();while(other.hasNext()){JSONObject candidate=candidates.getJSONObject(other.next());if(untrustedClientId.equals(candidate.getString("untrustedClientId")))hintConflict=true;if(sender.equals(candidate.getString("senderIdentity"))&&sig.equals(candidate.getString("signature")))throw new SecurityException("Legacy signed envelope replay conflict");}
        JSONObject candidate=new JSONObject().put("senderIdentity",sender).put("senderAddress",proof.header.senderAddress).put("conversation",conversation).put("envelopeDigest",digest).put("signature",sig).put("ciphertext",ct).put("textDigest",hash(proof.verifiedPlaintext())).put("replyId",reply==null?JSONObject.NULL:reply).put("localDevice",ownDevice).put("untrustedClientId",untrustedClientId);candidates.put(ck,candidate);
        if(candidates.length()>MAX_LEGACY_CANDIDATES||encodedLength(candidates)>MAX_LEGACY_BYTES||encodedLength(n)>4*1024*1024)return LegacyStage.CAPACITY;
        commit(n);return hintConflict?LegacyStage.STAGED_HINT_CONFLICT:LegacyStage.STAGED;
    }
    int legacyCandidateCount()throws JSONException{requireUsable();return root.getJSONObject("legacyCandidates").length();}
    JSONObject outgoing(String clientId)throws JSONException{
        requireUsable();JSONObject m=root.getJSONObject("messages").optJSONObject(messageKey(ownIdentity,clientId));
        return m==null?null:new JSONObject(m.toString());
    }
    JSONObject message(String id)throws JSONException{
        requireUsable();JSONObject m=root.getJSONObject("messages").optJSONObject(id);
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
    private ReplyTarget verifiedTarget(String conversation,JSONObject row)throws Exception{return verifiedTarget(conversation,row,false);}
    private ReplyTarget verifiedTarget(String conversation,JSONObject row,boolean control)throws Exception{
        if(remoteConversation(root,conversation))throw new SecurityException("Federated direct replies and controls unsupported");
        if(row==null||!conversation.equals(row.getString("conversation"))||!DirectControlFold.normal(row)||!LoomReplyBinding.eligible(row)||isDeleted(conversation,row.getString("id")))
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
        DirectControlFold.State mutation=controlFolds(conversation).get(rowId);if(!control&&mutation!=null&&mutation.edited)throw new SecurityException("Edited source is not forwardable or quotable in this client");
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
    java.util.Map<String,DirectControlFold.State> controlFolds(String conversation)throws Exception{
        requireUsable();java.util.Map<String,DirectControlFold.State> folded=controlCache.get(conversation);if(folded!=null)return folded;JSONObject c=conversation(conversation),p=c==null?null:pinFor(c.getString("peer"));if(p==null)return java.util.Collections.emptyMap();folded=DirectControlFold.fold(messages(),conversation,ownIdentity,p.getString("identity"));controlCache.put(conversation,folded);return folded;
    }
    String ownIdentityForControl(){return ownIdentity;}
    boolean isDeleted(String conversation,String rowId)throws Exception{DirectControlFold.State state=controlFolds(conversation).get(rowId);return state!=null&&state.deleted;}
    ReplyTarget requireControlTarget(String conversation,String rowId,io.loom.next.auth.DirectControl.Op op)throws Exception{JSONObject selected=message(rowId);ReplyTarget target=verifiedTarget(conversation,selected,true);JSONObject unique=uniqueServerTarget(conversation,target.serverId,false);if(unique==null||!target.rowId.equals(unique.getString("id")))throw new SecurityException("Ambiguous control server target");if(target.clientId.length()>160||op!=io.loom.next.auth.DirectControl.Op.REACT&&!ownIdentity.equals(selected.getString("senderIdentity")))throw new SecurityException("Control target author mismatch");java.util.Map<String,Integer> counts=controlCounts.get(conversation);if(counts==null){counts=new java.util.HashMap<>();for(JSONObject m:messages())if(conversation.equals(m.getString("conversation"))){String client="c:"+m.getString("clientId"),order="o:"+m.optLong("order",0);counts.put(client,counts.getOrDefault(client,0)+1);counts.put(order,counts.getOrDefault(order,0)+1);}controlCounts.put(conversation,counts);}if(counts.getOrDefault("c:"+target.clientId,0)!=1||counts.getOrDefault("o:"+selected.getLong("order"),0)!=1)throw new SecurityException("Ambiguous control target client ID");return target;}
    boolean canControl(String conversation,String rowId,io.loom.next.auth.DirectControl.Op op){try{requireControlTarget(conversation,rowId,op);return true;}catch(Exception invalid){return false;}}
    void queueControl(String conversation,String clientId,String ciphertext,String signature,String plaintext,String deviceSet,long time)throws Exception{io.loom.next.auth.DirectControl control=io.loom.next.auth.DirectControl.parse(plaintext);JSONObject target=null;for(JSONObject row:messages())if(conversation.equals(row.getString("conversation"))&&control.target.equals(row.getString("clientId"))){if(target!=null)throw new SecurityException("Ambiguous control target");target=row;}if(target==null)throw new SecurityException("Unknown control target");for(JSONObject pending:queued())if(conversation.equals(pending.getString("conversation"))&&DirectControlFold.system(pending)){try{if(control.target.equals(io.loom.next.auth.DirectControl.parse(pending.getString("text")).target))throw new IllegalStateException("Another control for this target is still queued");}catch(SecurityException malformed){throw new SecurityException("Invalid pending control record");}}requireControlTarget(conversation,target.getString("id"),control.op);queueTyped(conversation,clientId,ciphertext,signature,plaintext,deviceSet,null,time,"SYSTEM");}
    void queue(String conversation,String clientId,String ciphertext,String signature,String plaintext,String deviceSet,String replyId,long time)throws Exception{queueTyped(conversation,clientId,ciphertext,signature,plaintext,deviceSet,replyId,time,"TEXT");}
    /** Live sender only. The durable journal is the sole authority that may
     * offer these rows for transmission; ordinary outbox flush NEVER does. */
    void queueLiveLocation(ChatApi.PendingMessage pending,String plaintext,String role,long time)throws Exception{
        io.loom.next.auth.LocationContentCodec.Point point=io.loom.next.auth.LocationContentCodec.decode(plaintext);
        if(pending==null||point==null||point.kind!=io.loom.next.auth.LocationContentCodec.Kind.LIVE||!"TEXT".equals(pending.type)||pending.replyToMessageId!=null||pending.deviceSet==null||ChatApi.isFederatedSnapshot(pending.deviceSet)||(!"START".equals(role)&&!"UPDATE".equals(role)&&!"STOP".equals(role))||point.stopped!="STOP".equals(role))throw new SecurityException("Invalid live location outbox record");
        DirectMessageCodec.Header header=DirectMessageCodec.inspect(pending.ciphertext);
        queueTyped(pending.conversationId,pending.clientId,pending.ciphertext,header.signature,plaintext,pending.deviceSet,null,time,"TEXT",role,point.sessionId());
    }
    void cancelUnacceptedLive(String clientId)throws Exception{JSONObject n=copy(),m=n.getJSONObject("messages").optJSONObject(messageKey(ownIdentity,clientId));if(m==null)return;if(!m.optBoolean("liveJournal",false))throw new SecurityException("Not a live journal row");if(m.optLong("order",0)==0&&"QUEUED".equals(m.getString("status"))){m.put("status","FAILED");commit(n);}}
    private void queueTyped(String conversation,String clientId,String ciphertext,String signature,String plaintext,String deviceSet,String replyId,long time,String type)throws Exception{queueTyped(conversation,clientId,ciphertext,signature,plaintext,deviceSet,replyId,time,type,null,null);}
    private void queueTyped(String conversation,String clientId,String ciphertext,String signature,String plaintext,String deviceSet,String replyId,long time,String type,String liveRole,String liveSession)throws Exception{
        if(replyId!=null)requireQueuedReply(conversation,replyId,ciphertext,signature,plaintext);
        JSONObject n=copy(), ms=n.getJSONObject("messages");requireEnvelope(n,conversation,ownIdentity,ciphertext,signature,replyId,true);requireRemoteText(n,conversation,plaintext,replyId,type);if(remoteConversation(n,conversation)!=ChatApi.isFederatedSnapshot(deviceSet))throw new SecurityException("Direct outbox recipient scope mismatch");String digest=hash(ciphertext);id(clientId,256);
        if(!n.getJSONObject("conversations").has(conversation))throw new SecurityException("Unknown conversation");
        String id=messageKey(ownIdentity,clientId);
        if(ms.has(id)||replay(ms,ownIdentity,signature,digest)!=null)throw new SecurityException("Duplicate outgoing message");
        ms.put(id,new JSONObject().put("id",id).put("clientId",clientId).put("conversation",conversation).put("senderIdentity",ownIdentity)
            .put("ciphertext",ciphertext).put("signature",signature).put("envelopeDigest",digest).put("text",plaintext).put("deviceSet",deviceSet)
            .put("type",type).put("replyId",replyId==null?JSONObject.NULL:replyId).put("time",time).put("order",0).put("outgoing",true).put("status","QUEUED").put("acknowledged",true));
        if(liveRole!=null)ms.getJSONObject(id).put("liveJournal",true).put("liveRole",liveRole).put("liveSession",liveSession);
        commit(n);
    }
    void sent(String clientId,String messageId,long order,long time)throws Exception{
        JSONObject n=copy(),m=n.getJSONObject("messages").optJSONObject(messageKey(ownIdentity,clientId));
        if(m==null)throw new SecurityException("Unknown sent message");
        if(order<1||m.optLong("order",0)>0&&order!=m.getLong("order"))throw new SecurityException("Server message order changed");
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
                    String ciphertext,String signature,String plaintext,boolean outgoing,long order,long time,String replyId)throws Exception{return receiveTyped(eventId,conversation,senderIdentity,clientId,messageId,ciphertext,signature,plaintext,outgoing,order,time,replyId,"TEXT");}
    boolean receiveTyped(String eventId,String conversation,String senderIdentity,String clientId,String messageId,String ciphertext,String signature,String plaintext,boolean outgoing,long order,long time,String replyId,String type)throws Exception{
        if(!"TEXT".equals(type)&&!"SYSTEM".equals(type)||"SYSTEM".equals(type)&&replyId!=null)throw new SecurityException("Unsupported authenticated record type");
        id(clientId,256);id(messageId,256);if(order<1)throw new SecurityException("Invalid authenticated server order");
        JSONObject n=copy(),ms=n.getJSONObject("messages"),events=n.getJSONObject("events");
        requireEnvelope(n,conversation,senderIdentity,ciphertext,signature,replyId,outgoing);requireRemoteText(n,conversation,plaintext,replyId,type);String digest=hash(ciphertext);
        if(!n.getJSONObject("conversations").has(conversation))throw new SecurityException("Unknown conversation");
        if(outgoing!=ownIdentity.equals(senderIdentity))throw new SecurityException("Sender direction mismatch");
        String id=messageKey(senderIdentity,clientId);
        JSONObject old=ms.optJSONObject(id),duplicate=replay(ms,senderIdentity,signature,digest);
        boolean conflictingServerId=false;Iterator<String> messageIds=ms.keys();
        while(messageIds.hasNext()){JSONObject m=ms.getJSONObject(messageIds.next());if((messageId.equals(m.optString("messageId",""))||LoomReplyBinding.sameServerMessage(messageId,m.optString("messageId",null)))&&!id.equals(m.getString("id")))conflictingServerId=true;}
        if(conflictingServerId||(duplicate!=null&&!id.equals(duplicate.getString("id")))||
           (old!=null&&(!digest.equals(old.getString("envelopeDigest"))||!signature.equals(old.getString("signature"))||!ciphertext.equals(old.getString("ciphertext"))||!conversation.equals(old.getString("conversation"))||
             !plaintext.equals(old.getString("text"))||!type.equals(old.optString("type","TEXT"))||(old.optLong("order",0)>0&&old.getLong("order")!=order)||(old.has("messageId")&&!messageId.equals(old.getString("messageId")))||
             (old.has("replyId")&&!java.util.Objects.equals(replyId,old.isNull("replyId")?null:old.getString("replyId")))))){
            JSONObject ev=events.optJSONObject(eventId);if(ev!=null)n.getJSONObject("quarantine").put(eventId,ev.put("reason","replay-or-message-conflict"));
            events.remove(eventId);commit(n);return false;
        }
        if(old==null){
            old=new JSONObject().put("id",id).put("clientId",clientId).put("conversation",conversation).put("senderIdentity",senderIdentity)
               .put("ciphertext",ciphertext).put("signature",signature).put("envelopeDigest",digest).put("text",plaintext).put("outgoing",outgoing)
               .put("status",outgoing?"SENT":"RECEIVED").put("acknowledged",outgoing);
            ms.put(id,old);
        }else if(outgoing&&("QUEUED".equals(old.getString("status"))||old.optBoolean("liveJournal",false)&&"FAILED".equals(old.getString("status"))))old.put("status","SENT");
        // Persist the verified signed reply ID on all new rows. Legacy rows
        // without replyId remain compatible through authenticatedHeader().
        old.put("type",type).put("replyId",replyId==null?JSONObject.NULL:replyId).put("messageId",messageId).put("order",order).put("time",time);
        // Actual authenticated server event wins over capsule hint. Remove only exact digest's
        // candidate atomically with the authoritative insert; no client-hint reservation or ACK.
        String candidateKey=digestKey(senderIdentity,digest);JSONObject candidates=n.getJSONObject("legacyCandidates"),candidate=candidates.optJSONObject(candidateKey);
        if(candidate!=null){validateCandidate(n,candidateKey,candidate);old.put("legacyReconciliation",candidateOutcome(candidate,conversation,digest,ciphertext,plaintext,signature,replyId,clientId));candidates.remove(candidateKey);}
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
        requireUsable();for(String section:new String[]{"events","quarantine"})for(JSONObject e:values(root.getJSONObject(section)))
            if("message.created".equals(e.optString("kind"))&&conversation.equals(e.getJSONObject("payload").optString("conversationId")))return true;
        return false;
    }
    /** The server uses through-order read receipts, so never advance past an
     * unverified message. Valid messages before the barrier can still be marked read. */
    long readCeiling(String conversation)throws JSONException{
        requireUsable();long ceiling=Long.MAX_VALUE;
        for(String section:new String[]{"events","quarantine"})for(JSONObject e:values(root.getJSONObject(section))){
            if(!"message.created".equals(e.optString("kind")))continue;
            JSONObject payload=e.getJSONObject("payload");if(!conversation.equals(payload.optString("conversationId")))continue;
            long order=payload.optLong("serverOrder",0);ceiling=Math.min(ceiling,order<=0?0:order-1);
        }
        return ceiling;
    }
    boolean hasQuarantine(String conversation)throws JSONException{
        requireUsable();for(JSONObject e:values(root.getJSONObject("quarantine")))if("message.created".equals(e.optString("kind"))&&conversation.equals(e.getJSONObject("payload").optString("conversationId")))return true;
        return false;
    }
    long readOrder(String conversation)throws JSONException{requireUsable();return root.getJSONObject("reads").optLong(conversation,0);}
    void markRead(String conversation,long order)throws Exception{
        if(order<=readOrder(conversation))return;JSONObject n=copy();n.getJSONObject("reads").put(conversation,order);commit(n);
    }
}
