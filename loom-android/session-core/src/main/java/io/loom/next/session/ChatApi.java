package io.loom.next.session;

import io.loom.next.auth.DeviceProofSigner;
import io.loom.next.auth.DirectMessageCodec;
import io.loom.next.auth.VerifiedDevice;
import io.loom.next.identity.DiscoveryVerifier;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.net.ssl.HttpsURLConnection;

/**
 * Same-node direct text API for Loom-Direct-v1. Every request is signed using the
 * enrolled device; HTTPS platform trust is retained. The controller owns persistent
 * peer pins, exact encrypted outbox bytes, cursor, and authenticated replay dedupe.
 * This class does not persist keys, tokens, or plaintext. Call on a worker thread.
 */
public final class ChatApi implements AutoCloseable {
    private static final int SMALL_RESPONSE = 256 * 1024;
    // Profile contains a bounded canonical PNG (up to 450,000 base64 chars),
    // in addition to the signed device list. Do not truncate legitimate profiles.
    private static final int PROFILE_RESPONSE = 1024 * 1024;
    private static final int SYNC_RESPONSE = 8 * 1024 * 1024;
    private static final int REQUEST_LIMIT = 1024 * 1024;
    private static final long SAFE_INTEGER=9007199254740991L;
    private static final byte[] EMPTY = new byte[0];
    private final DiscoveryVerifier.Verified node;
    private final AccountApi.Session session;
    private final AccountApi accountApi;
    private boolean verifiedLive;
    private byte[] signingSeed;

    public ChatApi(DiscoveryVerifier.Verified node,String confirmedPin,AccountApi.Session session,byte[] signingSeed) {
        if(node==null || !DiscoveryVerifier.matchesPin(node,confirmedPin) || session==null ||
           !node.nodeId.equals(session.nodeId) || !validIdentity(session.identityId) ||
           !validDevice(session.deviceId) || !localAddress(session.address,node.authority) ||
           signingSeed==null || signingSeed.length!=32)
            throw new SecurityException("A verified node and enrolled account are required");
        this.node=node; this.session=session; this.accountApi=new AccountApi(node,confirmedPin); this.signingSeed=signingSeed.clone();
    }

    /** Profile identity is cryptographically consistent, but initial trust still needs explicit user confirmation. */
    public static final class Peer {
        public final String address,displayName,identityId,publicKey,fingerprint,nodeId,homeAuthority;
        public final boolean federated;private final String verifiedByHomeNode,verifiedByHomeAuthority;
        public final List<VerifiedDevice> devices;
        private Peer(String address,String displayName,String identity,String key,String fp,String node,String authority,String verifiedBy,String verifiedAuthority,List<VerifiedDevice> devices){
            this.address=address;this.displayName=displayName;identityId=identity;publicKey=key;fingerprint=fp;nodeId=node;homeAuthority=authority;verifiedByHomeNode=verifiedBy;verifiedByHomeAuthority=verifiedAuthority;federated=!node.equals(verifiedBy);
            this.devices=Collections.unmodifiableList(new ArrayList<>(devices));
        }
        public void requirePin(String expectedIdentityId,String expectedPublicKey) {
            if(federated)throw new SecurityException("Federated pin must include verified remote home Node ID");
            requirePin(expectedIdentityId,expectedPublicKey,nodeId);
        }
        public void requirePin(String expectedIdentityId,String expectedPublicKey,String expectedHomeNodeId){
            if(!identityId.equals(expectedIdentityId)||!publicKey.equals(expectedPublicKey)||!nodeId.equals(expectedHomeNodeId))throw new SecurityException("Peer identity or home Node changed; verify before continuing");
        }
        public VerifiedDevice requireDevice(String id) {
            for(VerifiedDevice d:devices)if(d.deviceId.equals(id))return d;
            throw new SecurityException("Sender device not in verified device list");
        }
    }

    public static final class Conversation {
        public final String id,kind,title,peerAddress;
        public final long updatedOrder,unreadCount;
        private Conversation(String id,String kind,String title,String peer,long order,long unread) {
            this.id=id;this.kind=kind;this.title=title;peerAddress=peer;updatedOrder=order;unreadCount=unread;
        }
    }

    /** Use the exact same ciphertext/clientId if retrying a failed or uncertain send. */
    public static final class PendingMessage {
        public final String conversationId,clientId,ciphertext,replyToMessageId,deviceSet,type;
        private PendingMessage(String conversationId,String clientId,String ciphertext,String reply,String devices,String type) {
            this.conversationId=conversationId;this.clientId=clientId;this.ciphertext=ciphertext;replyToMessageId=reply;deviceSet=devices;this.type=type;
        }
        public static PendingMessage restore(String conversationId,String clientId,String ciphertext,String reply) {return restore(conversationId,clientId,ciphertext,reply,"TEXT");}
        public static PendingMessage restore(String conversationId,String clientId,String ciphertext,String reply,String type) {
            if(!"TEXT".equals(type)&&!"SYSTEM".equals(type)||"SYSTEM".equals(type)&&reply!=null)throw new SecurityException("Unsupported message type or reply binding");
            requireConversation(conversationId);
            requireOpaque(clientId,256,"client message ID");
            if(reply!=null)requireOpaque(reply,256,"reply ID");
            DirectMessageCodec.Header header=DirectMessageCodec.inspect(ciphertext);
            if(!Objects.equals(header.replyToMessageId,reply))throw new SecurityException("Encrypted reply binding mismatch");
            return new PendingMessage(conversationId,clientId,ciphertext,reply,null,type);
        }
        public static PendingMessage restore(JSONObject value) throws JSONException,IOException {
            PendingMessage core=restore(string(value,"conversationId",256),string(value,"clientId",256),
                string(value,"ciphertext",DirectMessageCodec.MAX_ENVELOPE_BYTES),nullableString(value,"replyToMessageId",256),value.has("type")?string(value,"type",32):"TEXT");
            String snapshot=value.isNull("deviceSet")?null:value.getString("deviceSet");
            if(snapshot!=null&&(snapshot.isEmpty()||snapshot.length()>32*1024))throw new IOException("Invalid saved device snapshot");
            return new PendingMessage(core.conversationId,core.clientId,core.ciphertext,core.replyToMessageId,snapshot,core.type);
        }
        public JSONObject toJson() throws JSONException {
            return new JSONObject().put("conversationId",conversationId).put("clientId",clientId)
                .put("ciphertext",ciphertext).put("type",type).put("replyToMessageId",replyToMessageId==null?JSONObject.NULL:replyToMessageId)
                .put("deviceSet",deviceSet==null?JSONObject.NULL:deviceSet);
        }
    }

    public static final class SendReceipt {
        public final String messageId,clientId,createdAt,routing;
        public final long serverOrder;
        private final PendingMessage accepted;private final String acceptedNode,acceptedAccount,acceptedIdentity,acceptedDevice;
        private SendReceipt(JSONObject j,PendingMessage pending,AccountApi.Session scope) throws IOException,JSONException {
            accepted=pending;acceptedNode=scope.nodeId;acceptedAccount=scope.accountId;acceptedIdentity=scope.identityId;acceptedDevice=scope.deviceId;
            messageId=string(j,"messageId",256);clientId=string(j,"clientId",256);
            createdAt=string(j,"createdAt",64);routing=string(j,"routing",64);
            serverOrder=number(j,"serverOrder");
            if(!"durably_queued".equals(routing)||serverOrder<1)throw new IOException("Unexpected send receipt");
        }
        /** Unforgeable-in-process proof from the exact authenticated HTTP 201 send, not a restored local row. */
        public void requireExactAccepted(PendingMessage pending,AccountApi.Session scope) {
            if(pending==null||scope==null||!acceptedNode.equals(scope.nodeId)||!acceptedAccount.equals(scope.accountId)||!acceptedIdentity.equals(scope.identityId)||!acceptedDevice.equals(scope.deviceId)||!clientId.equals(pending.clientId)||!accepted.conversationId.equals(pending.conversationId)||!accepted.ciphertext.equals(pending.ciphertext)||!accepted.type.equals(pending.type)||!Objects.equals(accepted.replyToMessageId,pending.replyToMessageId)||!Objects.equals(accepted.deviceSet,pending.deviceSet))throw new SecurityException("Accepted message scope/envelope mismatch");
        }
    }
    public static final class Event {
        public final String eventId,kind;
        public final long order;
        /** Untrusted sync data. Only decryptText authenticates a direct text message. */
        public final JSONObject payload;
        private Event(JSONObject j) throws IOException,JSONException {
            eventId=string(j,"eventId",512);kind=string(j,"kind",128);order=number(j,"order");
            payload=new JSONObject(j.getJSONObject("payload").toString());
            if(order<1)throw new IOException("Invalid event order");
        }
        public static Event restore(String kind,JSONObject payload,long order,String id) throws IOException,JSONException {
            return new Event(new JSONObject().put("eventId",id).put("kind",kind).put("order",order).put("payload",payload));
        }
    }
    public static final class SyncPage {
        public final String nextCursor;
        public final List<Event> events;
        public final boolean hasMore;
        private SyncPage(String c,List<Event> e,boolean more){nextCursor=c;events=Collections.unmodifiableList(e);hasMore=more;}
    }

    public Peer resolvePeer(String address) throws IOException,JSONException {
        if(!localAddress(address,node.authority))throw new IllegalArgumentException("Only accounts on your connected node are supported");
        JSONObject response=request("POST","/api/v1/users/resolve",new JSONObject().put("address",address),200,PROFILE_RESPONSE);
        return parsePeer(response,address,true);
    }
    /** Explicit public-avatar presentation lookup for an already confirmed SAME
     * home peer. Never called by routine discovery/ordinary chat sync, never
     * uses remote addresses or reads avatar data before exact root/Node pin check.
     * Return null for the original directory's absent optional avatar field. */
    JSONObject requestPinnedLocalPeerAvatar(String address,String pinnedIdentity,String pinnedKey,String pinnedNode)throws IOException,JSONException {
        if(!node.nodeId.equals(pinnedNode)||!localAddress(address,node.authority)||session.address.equals(address))throw new SecurityException("Only confirmed local peer avatars supported");
        JSONObject response=request("POST","/api/v1/users/resolve",new JSONObject().put("address",address),200,PROFILE_RESPONSE);
        Peer verified=parsePeer(response,address,true);requirePeer(verified);verified.requirePin(pinnedIdentity,pinnedKey,pinnedNode);
        if(verified.federated)throw new SecurityException("Federated avatars not supported");
        if(!response.has("avatar"))return null;
        Object raw=response.get("avatar");if(!(raw instanceof JSONObject))throw new IOException("Malformed public avatar");
        return new JSONObject(raw.toString());
    }
    /** Only direct text uses this explicit federation-aware directory. All legacy resolvePeer
     * callers remain local-only (groups/calls/media/other modules cannot silently opt in). The
     * pinned home Node verifies original signed remote discovery/profile and strips the remote
     * signature in its response; we trust that home assertion over authenticated HTTPS, verify
     * root fingerprint and both bundle signatures independently, and persist exact remote nodeId.
     * Never dial any peer URL/address from this client or transfer account credentials off home. */
    public Peer resolveDirectPeer(String address)throws IOException,JSONException{
        FederatedAddress.parse(address);JSONObject response=request("POST","/api/v1/users/resolve",new JSONObject().put("address",address),200,PROFILE_RESPONSE);return parsePeer(response,address,true);
    }
    private Peer parsePeer(JSONObject j,String expectedAddress,boolean includeDevices) throws IOException,JSONException {
        String address=string(j,"address",512);
        FederatedAddress parsed=FederatedAddress.parse(address);if(!address.equals(expectedAddress))throw new SecurityException("Unexpected peer address");
        JSONObject identity=j.getJSONObject("identity"),home=j.getJSONObject("homeNode");
        String id=string(identity,"identityId",256),key=string(identity,"publicKey",64),fp=string(identity,"fingerprint",128);
        String homeId=string(home,"nodeId",256),domain=string(home,"domain",320);
        if(!validIdentity(id)||!parsed.authority.equals(domain)||!FederatedAddress.validPeerNode(address,homeId,node.authority,node.nodeId))throw new SecurityException("Unexpected peer node or identity");
        byte[] raw=decodeKey(key),digest=sha256(raw);
        if(!id.equals("chn:"+base64(digest).replace('+','-').replace('/','_').replace("=",""))||!fp.equals(fingerprint(digest)))
            throw new SecurityException("Peer identity key does not match fingerprint");
        List<VerifiedDevice> devices=new ArrayList<>();
        boolean remote=!node.nodeId.equals(homeId);if(remote){string(j,"version",128);String updated=string(j,"updatedAt",64);if(!updated.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\\.[0-9]{3}Z"))throw new SecurityException("Malformed delegated federation metadata");}
        if(includeDevices){
            JSONArray bundles=j.getJSONArray("devices");
            if(bundles.length()>(remote?64:DirectMessageCodec.MAX_DEVICES))throw new IOException("Too many active peer devices");
            Set<String> seen=new HashSet<>();
            for(int i=0;i<bundles.length();i++){
                VerifiedDevice verified=VerifiedDevice.verify(bundles.getJSONObject(i),id,key);
                if(!seen.add(verified.deviceId))throw new SecurityException("Duplicate active device");
                devices.add(verified);
            }
        }
        return new Peer(address,string(j,"displayName",256),id,key,fp,homeId,domain,node.nodeId,node.authority,devices);
    }
    private void requirePeer(Peer peer) {
        if(peer==null||!node.nodeId.equals(peer.verifiedByHomeNode)||!node.authority.equals(peer.verifiedByHomeAuthority)||!FederatedAddress.parse(peer.address).authority.equals(peer.homeAuthority)||!FederatedAddress.validPeerNode(peer.address,peer.nodeId,node.authority,node.nodeId))throw new SecurityException("Peer belongs to a different verified home context");
    }
    /** The caller must pass a profile compared to its persistent, explicitly confirmed identity pin. */
    public Conversation openDirect(Peer pinnedPeer) throws IOException,JSONException {
        requirePeer(pinnedPeer);
        if(session.address.equals(pinnedPeer.address))throw new IllegalArgumentException("Choose another account");
        JSONObject result=request("POST","/api/v1/conversations",new JSONObject().put("address",pinnedPeer.address),201,PROFILE_RESPONSE);
        if(!pinnedPeer.address.equals(string(result,"peerAddress",512)))throw new SecurityException("Conversation peer mismatch");
        Peer profile=parsePeer(result.getJSONObject("profile"),pinnedPeer.address,false);
        profile.requirePin(pinnedPeer.identityId,pinnedPeer.publicKey,pinnedPeer.nodeId);
        if(pinnedPeer.federated){Peer fresh=resolveDirectPeer(pinnedPeer.address);fresh.requirePin(pinnedPeer.identityId,pinnedPeer.publicKey,pinnedPeer.nodeId);if(fresh.devices.isEmpty())throw new SecurityException("No active federated recipient device");}
        String id=string(result,"conversationId",256);requireConversation(id);
        return new Conversation(id,"direct",pinnedPeer.displayName,pinnedPeer.address,0,0);
    }
    public List<Conversation> listConversations() throws IOException,JSONException {
        JSONArray array=request("GET","/api/v1/conversations",null,200,SMALL_RESPONSE).getJSONArray("conversations");
        if(array.length()>4096)throw new IOException("Too many conversations");
        List<Conversation> out=new ArrayList<>();
        Set<String> ids=new HashSet<>();
        for(int i=0;i<array.length();i++){
            JSONObject row=array.getJSONObject(i);String id=string(row,"id",256);requireConversation(id);
            if(!ids.add(id))throw new IOException("Duplicate conversation");
            out.add(new Conversation(id,string(row,"kind",64),nullableString(row,"title",256),
                nullableString(row,"peerAddress",512),number(row,"updatedOrder"),number(row,"unreadCount")));
        }
        return Collections.unmodifiableList(out);
    }
    /** Call on fresh resolved/pin-checked profiles. Outbox stores this immutable snapshot to
     * stop retries after enrollment/revocation changes; never re-encrypt an existing clientId. */
    public static String deviceSet(Peer own,Peer peer) {
        if(own==null||peer==null||own.federated||!own.verifiedByHomeNode.equals(peer.verifiedByHomeNode)||!own.verifiedByHomeAuthority.equals(peer.verifiedByHomeAuthority)||own.identityId.equals(peer.identityId))throw new IllegalArgumentException("Expected two distinct verified identities");
        List<String> rows=new ArrayList<>();
        for(VerifiedDevice d:own.devices)rows.add(d.identityId+"|"+d.deviceId+"|"+d.fingerprint);
        for(VerifiedDevice d:peer.devices)rows.add(d.identityId+"|"+d.deviceId+"|"+d.fingerprint);
        Collections.sort(rows);
        if(peer.federated)rows.add(0,"remote-home|"+peer.homeAuthority+"|"+peer.nodeId);
        StringBuilder snapshot=new StringBuilder();for(String row:rows){if(snapshot.length()>0)snapshot.append('\n');snapshot.append(row);}
        return snapshot.toString();
    }
    public static boolean isFederatedSnapshot(String snapshot){return snapshot!=null&&snapshot.startsWith("remote-home|");}
    private void requireOwn(Peer own) {
        requirePeer(own);
        if(own.federated||!session.address.equals(own.address)||!session.identityId.equals(own.identityId))throw new SecurityException("Own account identity mismatch");
    }
    /** Resolve fresh device sets and bind the selected conversation to the pinned peer before encrypting. */
    public PendingMessage prepareText(String conversationId,Peer own,Peer pinnedPeer,String plaintext,String clientId,String replyId) throws IOException,JSONException {return prepare(conversationId,own,pinnedPeer,plaintext,clientId,replyId,"TEXT");}
    public PendingMessage prepareControl(String conversationId,Peer own,Peer pinnedPeer,io.loom.next.auth.DirectControl control,String clientId)throws IOException,JSONException{if(control==null)throw new IllegalArgumentException("Control required");return prepare(conversationId,own,pinnedPeer,control.encode(),clientId,null,"SYSTEM");}
    private PendingMessage prepare(String conversationId,Peer own,Peer pinnedPeer,String plaintext,String clientId,String replyId,String type)throws IOException,JSONException{
        requireOwn(own);requirePeer(pinnedPeer);requireConversation(conversationId);
        if(session.address.equals(pinnedPeer.address)||session.identityId.equals(pinnedPeer.identityId))throw new IllegalArgumentException("Direct peer must be another identity");
        if(pinnedPeer.federated)RemoteTextPolicy.require(plaintext,replyId,type);
        requireConversationPeer(conversationId,pinnedPeer.address);
        Peer freshOwn=resolvePeer(own.address),freshPeer=pinnedPeer.federated?resolveDirectPeer(pinnedPeer.address):resolvePeer(pinnedPeer.address);
        freshOwn.requirePin(own.identityId,own.publicKey,own.nodeId);freshPeer.requirePin(pinnedPeer.identityId,pinnedPeer.publicKey,pinnedPeer.nodeId);
        VerifiedDevice local=freshOwn.requireDevice(session.deviceId);
        List<VerifiedDevice> recipients=new ArrayList<>(freshOwn.devices);recipients.addAll(freshPeer.devices);
        byte[] seed=copySeed();
        try {
            String ciphertext=DirectMessageCodec.encrypt(session.address,local,seed,pinnedPeer.identityId,recipients,plaintext,replyId);
            PendingMessage core=PendingMessage.restore(conversationId,clientId,ciphertext,replyId,type);
            return new PendingMessage(core.conversationId,core.clientId,core.ciphertext,core.replyToMessageId,deviceSet(freshOwn,freshPeer),core.type);
        }finally{Arrays.fill(seed,(byte)0);}
    }
    private String requireConversationPeer(String conversation,String expected)throws IOException,JSONException{
        requireConversation(conversation);for(Conversation c:listConversations())if(c.id.equals(conversation)&&"direct".equals(c.kind)&&c.peerAddress!=null&&(expected==null||expected.equals(c.peerAddress))){FederatedAddress.parse(c.peerAddress);return c.peerAddress;}throw new SecurityException("Conversation does not belong to the pinned peer");
    }
    /** Preserve local media/control behavior, but never let restored untyped pending bytes bypass
     * remote content policy. The authenticated home conversation determines whether route is local. */
    public SendReceipt send(PendingMessage pending) throws IOException,JSONException {
        if(pending==null)throw new IllegalArgumentException("Missing encrypted message");
        if(!localAddress(requireConversationPeer(pending.conversationId,null),node.authority)||isFederatedSnapshot(pending.deviceSet))throw new SecurityException("Federated text requires verified remote send path");return sendInternal(pending);
    }
    /** Freshly revalidate both independently pinned identities, exact remote home node and
     * recipient snapshot; decrypt the existing own-recipient box to enforce literal text policy.
     * Supports immutable outbox restart/retry without trusting serialized claims or re-encrypting. */
    public SendReceipt sendFederatedText(PendingMessage pending,Peer own,Peer pinnedPeer,byte[] agreementSeed)throws IOException,JSONException{
        if(pending==null)throw new IllegalArgumentException("Missing encrypted message");requireOwn(own);requirePeer(pinnedPeer);if(!pinnedPeer.federated||!"TEXT".equals(pending.type)||pending.replyToMessageId!=null)throw new SecurityException("Federated direct supports literal text only");requireConversationPeer(pending.conversationId,pinnedPeer.address);
        Peer freshOwn=resolvePeer(own.address),freshPeer=resolveDirectPeer(pinnedPeer.address);freshOwn.requirePin(own.identityId,own.publicKey,own.nodeId);freshPeer.requirePin(pinnedPeer.identityId,pinnedPeer.publicKey,pinnedPeer.nodeId);
        if(!Objects.equals(deviceSet(freshOwn,freshPeer),pending.deviceSet)||freshPeer.devices.isEmpty())throw new SecurityException("Federated recipient device set changed; do not re-encrypt or retry");
        VerifiedDevice local=freshOwn.requireDevice(session.deviceId);String plaintext=DirectMessageCodec.decrypt(pending.ciphertext,session.address,local,local,agreementSeed,freshPeer.identityId,null);RemoteTextPolicy.require(plaintext,null,pending.type);RemoteTextPolicy.requireRecipients(pending.ciphertext,freshOwn.devices,freshPeer.devices);return sendInternal(pending);
    }
    private SendReceipt sendInternal(PendingMessage pending) throws IOException,JSONException {
        DirectMessageCodec.Header header=DirectMessageCodec.inspect(pending.ciphertext);
        if(!session.address.equals(header.senderAddress)||!session.identityId.equals(header.senderIdentityId)||!session.deviceId.equals(header.senderDeviceId))
            throw new SecurityException("Encrypted message belongs to another device");
        JSONObject body=new JSONObject().put("conversationId",pending.conversationId).put("clientId",pending.clientId).put("type",pending.type)
            .put("ciphertext",pending.ciphertext).put("protocolVersion",DirectMessageCodec.PROTOCOL_VERSION)
            .put("metadata",new JSONObject().put("e2ee",true));
        if(pending.replyToMessageId!=null)body.put("replyToMessageId",pending.replyToMessageId);
        SendReceipt receipt=new SendReceipt(request("POST","/api/v1/messages",body,201,SMALL_RESPONSE),pending,session);
        if(!pending.clientId.equals(receipt.clientId))throw new SecurityException("Send receipt mismatch");
        return receipt;
    }
    public SyncPage sync(String cursor,int limit) throws IOException,JSONException {
        if(limit<1||limit>200||(cursor!=null&&!cursor.matches("[A-Za-z0-9_-]{1,128}")))throw new IllegalArgumentException("Invalid sync cursor or page size");
        String path="/api/v1/sync?limit="+limit+(cursor==null?"":"&cursor="+cursor);
        JSONObject result=request("GET",path,null,200,SYNC_RESPONSE);
        String next=string(result,"nextCursor",128);
        if(!next.matches("[A-Za-z0-9_-]{1,128}"))throw new IOException("Invalid returned cursor");
        Object rawMore=result.get("hasMore");
        if(!(rawMore instanceof Boolean))throw new IOException("Invalid sync page flag");
        boolean more=(Boolean)rawMore;
        JSONArray array=result.getJSONArray("events");
        if(array.length()>limit||(more&&(array.length()==0||next.equals(cursor))))throw new IOException("Invalid sync page length");
        List<Event> events=new ArrayList<>();long last=0;
        for(int i=0;i<array.length();i++){
            Event event=new Event(array.getJSONObject(i));
            if(event.order<=last)throw new IOException("Unordered sync events");
            last=event.order;events.add(event);
        }
        return new SyncPage(next,events,more);
    }
    /** Verify sender and recipient device bindings before returning plaintext. Persist replay dedupe BEFORE ack. */
    public String decryptText(Event event,Peer own,Peer pinnedPeer,byte[] agreementSeed) throws IOException,JSONException {return decryptTyped(event,own,pinnedPeer,agreementSeed,"TEXT");}
    /** Authenticates SYSTEM ciphertext; caller folds only strict recognised controls. Unknown authenticated SYSTEM is hidden. */
    public String decryptControl(Event event,Peer own,Peer pinnedPeer,byte[] agreementSeed)throws IOException,JSONException{return decryptTyped(event,own,pinnedPeer,agreementSeed,"SYSTEM");}
    private String decryptTyped(Event event,Peer own,Peer pinnedPeer,byte[] agreementSeed,String type)throws IOException,JSONException{
        requireOwn(own);requirePeer(pinnedPeer);
        if(event==null||!"message.created".equals(event.kind))throw new IllegalArgumentException("Not a message event");
        JSONObject payload=event.payload;
        if(!type.equals(string(payload,"type",32))||!DirectMessageCodec.PROTOCOL_VERSION.equals(string(payload,"protocolVersion",128)))
            throw new SecurityException("Unsupported or unauthenticated message type");
        String sender=string(payload,"senderAddress",512),ciphertext=string(payload,"ciphertext",DirectMessageCodec.MAX_ENVELOPE_BYTES);
        String reply=nullableString(payload,"replyToMessageId",256);if("SYSTEM".equals(type)&&reply!=null)throw new SecurityException("Control reply binding forbidden");if(pinnedPeer.federated&&(!"TEXT".equals(type)||reply!=null))throw new SecurityException("Federated direct supports literal text only");
        DirectMessageCodec.Header header=DirectMessageCodec.inspect(ciphertext);
        Peer actualSender;
        if(own.address.equals(sender))actualSender=own;
        else if(pinnedPeer.address.equals(sender))actualSender=pinnedPeer;
        else throw new SecurityException("Unexpected sender address");
        if(!actualSender.identityId.equals(header.senderIdentityId))throw new SecurityException("Unexpected sender identity");
        String plaintext=DirectMessageCodec.decrypt(ciphertext,sender,actualSender.requireDevice(header.senderDeviceId),own.requireDevice(session.deviceId),agreementSeed,pinnedPeer.identityId,reply);if(pinnedPeer.federated)RemoteTextPolicy.require(plaintext,reply,type);return plaintext;
    }
    public void ackReceived(List<String> clientIds) throws IOException,JSONException {
        if(clientIds==null||clientIds.isEmpty()||clientIds.size()>50)throw new IllegalArgumentException("Invalid receipt batch");
        JSONArray ids=new JSONArray();
        for(String id:clientIds){requireOpaque(id,256,"client message ID");ids.put(id);}
        requireOk(request("POST","/api/v1/messages/received",new JSONObject().put("clientIds",ids),200,SMALL_RESPONSE));
    }
    public void markRead(String conversationId,long throughOrder) throws IOException,JSONException {
        requireConversation(conversationId);
        if(throughOrder<0||throughOrder>SAFE_INTEGER)throw new IllegalArgumentException("Invalid read order");
        requireOk(request("POST","/api/v1/conversations/"+conversationId+"/read",new JSONObject().put("throughOrder",throughOrder),200,SMALL_RESPONSE));
    }
    private static void requireOk(JSONObject result)throws IOException,JSONException{
        if(!Boolean.TRUE.equals(result.get("ok")))throw new IOException("Node did not acknowledge operation");
    }
    /** Explicit sign-out action. Success is known only after the server confirms the exact device. */
    public void revokeCurrentDevice() throws IOException,JSONException {
        JSONObject result=request("POST","/api/v1/devices/"+session.deviceId+"/revoke",new JSONObject(),200,SMALL_RESPONSE);
        if(!Boolean.TRUE.equals(result.get("revoked"))||!session.deviceId.equals(string(result,"deviceId",256)))
            throw new IOException("Node did not confirm device revocation");
        close();
    }
    /** Status only, deliberately excludes server body, headers, tokens or ciphertext. */
    public static final class HttpError extends IOException {
        private static final long serialVersionUID=1L;
        public final int status;
        HttpError(int status){super("Loom request failed (HTTP "+status+")");this.status=status;}
    }
    /** Package-private, exact own-profile endpoint used by ProfileApi. */
    JSONObject requestOwnProfile(JSONObject update)throws IOException,JSONException {
        return request(update==null?"GET":"PUT","/api/v1/profile",update,200,PROFILE_RESPONSE);
    }
    private JSONObject request(String method,String path,JSONObject json,int expected,int maxResponse) throws IOException,JSONException {
        ensureLiveNode();
        byte[] body=json==null?EMPTY:json.toString().getBytes(StandardCharsets.UTF_8);
        if(body.length>REQUEST_LIMIT)throw new IOException("Encrypted request exceeds node size limit");
        URI target=URI.create(node.endpoint).resolve(path);
        if(!"https".equals(target.getScheme())||!node.authority.equals(target.getRawAuthority().toLowerCase(Locale.ROOT))||target.getRawUserInfo()!=null||target.getRawFragment()!=null)
            throw new SecurityException("Untrusted request origin");
        byte[] seed=copySeed();
        Map<String,String> proof;
        try{proof=DeviceProofSigner.headers(seed,method,target,body,session.deviceId,session.accessToken);}
        finally{Arrays.fill(seed,(byte)0);}
        HttpsURLConnection c=(HttpsURLConnection)target.toURL().openConnection();
        c.setRequestMethod(method);c.setInstanceFollowRedirects(false);c.setUseCaches(false);
        c.setConnectTimeout(8000);c.setReadTimeout(12000);
        c.setRequestProperty("Accept","application/json");c.setRequestProperty("Authorization","Bearer "+session.accessToken);
        for(Map.Entry<String,String> h:proof.entrySet())c.setRequestProperty(h.getKey(),h.getValue());
        try {
            if(json!=null){c.setDoOutput(true);c.setFixedLengthStreamingMode(body.length);c.setRequestProperty("Content-Type","application/json");try(OutputStream out=c.getOutputStream()){out.write(body);}}
            int status=c.getResponseCode();
            if(status!=expected)throw new HttpError(status);
            String type=c.getContentType();
            if(type==null||!"application/json".equalsIgnoreCase(type.split(";",2)[0].trim())||c.getContentLength()>maxResponse)
                throw new IOException("Unexpected response type or size");
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            try(InputStream in=c.getInputStream()){
                byte[] buffer=new byte[4096];int n;
                while((n=in.read(buffer))!=-1){if(n>maxResponse-bytes.size())throw new IOException("Node response exceeds bound");bytes.write(buffer,0,n);}
            }
            String text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
            checkDepth(text);
            JSONTokener tokener=new JSONTokener(text);Object value=tokener.nextValue();
            if(!(value instanceof JSONObject)||tokener.nextClean()!=0)throw new IOException("Invalid JSON object");
            return (JSONObject)value;
        }finally{c.disconnect();}
    }
    private synchronized void ensureLiveNode() throws IOException,JSONException {
        if(signingSeed==null)throw new IllegalStateException("Session closed");
        if(!verifiedLive){accountApi.verifyLiveNode();verifiedLive=true;}
    }
    private synchronized byte[] copySeed(){
        if(signingSeed==null)throw new IllegalStateException("Session closed");
        return signingSeed.clone();
    }
    @Override public synchronized void close(){if(signingSeed!=null){Arrays.fill(signingSeed,(byte)0);signingSeed=null;verifiedLive=false;}}
    private static void checkDepth(String json)throws IOException{
        int depth=0;boolean quoted=false,escaped=false;
        for(int i=0;i<json.length();i++){
            char c=json.charAt(i);
            if(quoted){if(escaped)escaped=false;else if(c=='\\')escaped=true;else if(c=='"')quoted=false;continue;}
            if(c=='"')quoted=true;
            else if(c=='{'||c=='['){if(++depth>32)throw new IOException("JSON nesting exceeds bound");}
            else if(c=='}'||c==']'){if(--depth<0)throw new IOException("Invalid JSON nesting");}
        }
        if(depth!=0||quoted)throw new IOException("Invalid JSON");
    }
    private static boolean validIdentity(String v){return v!=null&&v.matches("chn:[A-Za-z0-9_-]{43}");}
    private static boolean validDevice(String v){return v!=null&&v.matches("dev_[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");}
    private static boolean localAddress(String v,String authority){
        if(v==null||!v.startsWith("@"))return false;int split=v.indexOf(':',1);
        return split>1&&v.substring(1,split).matches("[a-z0-9_][a-z0-9_.-]{2,31}")&&v.substring(split+1).equals(authority);
    }
    private static void requireConversation(String v){
        if(v==null||!v.matches("conv_[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw new IllegalArgumentException("Invalid conversation ID");
    }
    private static void requireOpaque(String v,int bound,String field){
        if(v==null||v.isEmpty()||v.length()>bound||!v.equals(v.trim())||v.indexOf('\r')>=0||v.indexOf('\n')>=0||v.indexOf('\0')>=0)
            throw new IllegalArgumentException("Invalid "+field);
    }
    private static String string(JSONObject j,String key,int bound)throws IOException,JSONException{
        Object v=j.get(key);
        if(!(v instanceof String))throw new IOException("Invalid response field: "+key);
        String s=(String)v;
        try{requireOpaque(s,bound,key);}catch(IllegalArgumentException ex){throw new IOException("Invalid response field: "+key);}
        return s;
    }
    private static String nullableString(JSONObject j,String key,int bound)throws IOException,JSONException{
        return j.isNull(key)?null:string(j,key,bound);
    }
    private static long number(JSONObject j,String key)throws IOException,JSONException{
        Object v=j.get(key);
        if(!(v instanceof Integer||v instanceof Long))throw new IOException("Invalid response order");
        long n=((Number)v).longValue();if(n<0||n>SAFE_INTEGER)throw new IOException("Invalid response order");return n;
    }
    private static final String B64="ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    private static byte[] decodeKey(String key){
        if(!key.matches("[A-Za-z0-9+/]{43}="))throw new SecurityException("Malformed public key");
        byte[] out=new byte[32];int a=0,bits=0,pos=0;
        for(int i=0;i<43;i++){a=(a<<6)|B64.indexOf(key.charAt(i));bits+=6;if(bits>=8){bits-=8;out[pos++]=(byte)(a>>>bits);}}
        if(pos!=32||!base64(out).equals(key))throw new SecurityException("Noncanonical public key");
        return out;
    }
    private static String base64(byte[] value){
        StringBuilder out=new StringBuilder();int a=0,bits=0;
        for(byte b:value){a=(a<<8)|(b&255);bits+=8;while(bits>=6){bits-=6;out.append(B64.charAt((a>>>bits)&63));}}
        if(bits>0)out.append(B64.charAt((a<<(6-bits))&63));while(out.length()%4!=0)out.append('=');
        return out.toString();
    }
    private static byte[] sha256(byte[] input){try{return MessageDigest.getInstance("SHA-256").digest(input);}catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}}
    private static String fingerprint(byte[] digest){
        StringBuilder s=new StringBuilder();for(int i=0;i<digest.length;i++){if(i>0&&i%2==0)s.append(' ');s.append(String.format(Locale.ROOT,"%02X",digest[i]&255));}return s.toString();
    }
}
