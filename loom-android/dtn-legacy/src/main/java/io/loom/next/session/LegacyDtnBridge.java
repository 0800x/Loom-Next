/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;

import io.loom.next.auth.*;
import io.loom.next.dtn.DtnWire;
import java.util.*;

/** No direct store, networking gateway, UI, or radio linkage. Integration must hold the real
 * enrollment-generation barrier and serialize with authoritative direct storage. */
public final class LegacyDtnBridge {
    private LegacyDtnBridge(){}
    /** Caller passes an immutable, independently stored pin from accepted user trust, never an
     * identity learned by inspecting a capsule. A fresh online directory must match this pin. */
    public static final class Pin {
        public final String address,identityId,publicKey;
        public Pin(String address,String identity,String key){this.address=Objects.requireNonNull(address);identityId=Objects.requireNonNull(identity);publicKey=Objects.requireNonNull(key);}
        public void require(ChatApi.Peer peer){if(peer==null||!address.equals(peer.address))throw new SecurityException("Pinned peer address mismatch");peer.requirePin(identityId,publicKey);}
        @Override public String toString(){return "LegacyPeerPin[opaque]";}
    }
    public static final class Outbound {
        public final String packetId,previousPacketId,operationId,clientId;public final boolean reused;private final byte[] exact;
        private Outbound(String id,String previous,String op,String client,byte[] bytes,boolean reused){packetId=id;previousPacketId=previous;operationId=op;clientId=client;exact=bytes.clone();this.reused=reused;}
        public byte[] exactOuter(){return exact.clone();}
        @Override public String toString(){return "LegacyMirror[opaque]";}
    }
    /** Narrow future adapter over encrypted DtnCustody read, under the same enrollment lease.
     * Never populate from network input or an untrusted cache. A current terminal tombstone is
     * returned to caller but not overwritten; a live prior generation is reused exactly. */
    public interface MirrorLedger { ExistingPacket read(String packetId)throws Exception; }
    public static final class ExistingPacket {
        public final String operationId,clientId;public final boolean localOutbound,live;
        private final byte[] exact;
        public ExistingPacket(String op,String client,boolean localOutbound,boolean live,byte[] exact){operationId=op;clientId=client;this.localOutbound=localOutbound;this.live=live;this.exact=Objects.requireNonNull(exact).clone();}
        public byte[] exactOuter(){return exact.clone();}
        @Override public String toString(){return "LegacyExisting[opaque]";}
    }
    private static Outbound reuse(ExistingPacket old,String packet,String previous,String operation,String client,long now,boolean mustBeLive){
        if(old==null)return null;if(!old.localOutbound||!operation.equals(old.operationId)||!client.equals(old.clientId))throw new SecurityException("Existing DTN mirror correlation conflict");DtnWire.Outer outer=DtnWire.decodeOuter(old.exact);if(!packet.equals(outer.packetId)||outer.scope!=DtnWire.Scope.GLOBAL_RELAY||outer.hopsUsed!=0||outer.copiesRemaining!=4)throw new SecurityException("Existing DTN mirror outer mismatch");if(mustBeLive&&(!old.live||outer.expiredAt(now)))return null;return new Outbound(packet,previous,operation,client,old.exact,true);
    }
    private static String operation(String client,String device,int generation){String op="legacy-dtn:"+client+":"+device+":g"+generation;if(op.length()>256)throw new SecurityException("Native custody correlation too long");return op;}
    /** Actual online authenticated receipt bound to exact pending envelope; freshly re-resolve and
     * pin both identities. A changed device set refuses mirror rather than re-encrypting/replacing
     * original accepted ciphertext. Never invoke for queued/uncertain/4xx send. Six-day replay
     * window matches original accepted-send mirror; no self-chat path in current native app. */
    public static List<Outbound> mirrorAccepted(ChatApi api,AccountApi.Session scope,ChatApi.PendingMessage pending,ChatApi.SendReceipt receipt,Pin ownPin,Pin peerPin,long now,MirrorLedger existing)throws Exception {
        Objects.requireNonNull(existing);
        Objects.requireNonNull(api);Objects.requireNonNull(receipt);receipt.requireExactAccepted(pending,scope);if(ChatApi.isFederatedSnapshot(pending.deviceSet))throw new SecurityException("Federated legacy custody/gateway unsupported");if(!"TEXT".equals(pending.type))throw new SecurityException("Legacy capsule has no authoritative SYSTEM type");
        if(!scope.address.equals(ownPin.address)||!scope.identityId.equals(ownPin.identityId)||scope.identityId.equals(peerPin.identityId))throw new SecurityException("Invalid mirror identity binding");
        long created=LegacyCapsuleCodec.parseTime(receipt.createdAt);if(created>now+5*60*1000||now-created>6L*86400000)throw new SecurityException("Accepted message outside mirror window");
        ChatApi.Peer own=api.resolvePeer(ownPin.address),peer=api.resolvePeer(peerPin.address);ownPin.require(own);peerPin.require(peer);if(!scope.nodeId.equals(own.nodeId)||!scope.nodeId.equals(peer.nodeId))throw new SecurityException("Legacy peer node mismatch");
        if(!Objects.equals(pending.deviceSet,ChatApi.deviceSet(own,peer)))throw new SecurityException("Accepted device set changed; do not mirror stale envelope");
        DirectMessageCodec.Header header=DirectMessageCodec.inspect(pending.ciphertext);if(!scope.address.equals(header.senderAddress)||!scope.identityId.equals(header.senderIdentityId)||!scope.deviceId.equals(header.senderDeviceId)||!Objects.equals(pending.replyToMessageId,header.replyToMessageId))throw new SecurityException("Accepted envelope mismatch");own.requireDevice(scope.deviceId);
        boolean conversation=false;for(ChatApi.Conversation c:api.listConversations())if(c.id.equals(pending.conversationId)&&"direct".equals(c.kind)&&peerPin.address.equals(c.peerAddress))conversation=true;if(!conversation)throw new SecurityException("Accepted conversation unavailable");
        LegacyCapsuleCodec.Capsule capsule=new LegacyCapsuleCodec.Capsule(pending.conversationId,pending.clientId,scope.address,pending.ciphertext,pending.replyToMessageId,receipt.createdAt);int generation=LegacyCapsuleCodec.generation(now);List<Outbound> out=new ArrayList<>();
        for(VerifiedDevice recipient:peer.devices){String packet=LegacyCapsuleCodec.deterministicPacketId(pending.clientId,recipient.deviceId,generation),previous=generation>0?LegacyCapsuleCodec.deterministicPacketId(pending.clientId,recipient.deviceId,generation-1):null,op=operation(pending.clientId,recipient.deviceId,generation);Outbound reused=reuse(existing.read(packet),packet,previous,op,pending.clientId,now,false);
            if(reused==null&&previous!=null)reused=reuse(existing.read(previous),previous,null,operation(pending.clientId,recipient.deviceId,generation-1),pending.clientId,now,true);
            if(reused!=null){out.add(reused);continue;}LegacyCapsuleCodec.Draft draft=LegacyCapsuleCodec.seal(capsule,recipient,now,generation);if(!packet.equals(draft.packetId))throw new SecurityException("Unstable packet derivation");out.add(new Outbound(packet,previous,op,pending.clientId,draft.exactOuter(now),false));}
        return Collections.unmodifiableList(out);
    }
    /** Construct only a signed legacy request from already accepted exact online evidence. No
     * endpoint is invoked or gateway authority granted. Sending this later requires separate
     * authenticated gateway policy; never treat an unsigned gateway reply as an online receipt. */
    public static byte[] signedAcceptedRequest(AccountApi.Session scope,ChatApi.PendingMessage pending,ChatApi.SendReceipt receipt,Pin ownPin,ChatApi.Peer freshOwn,String pinnedAuthority,byte[] signingSeed,long now){
        receipt.requireExactAccepted(pending,scope);if(ChatApi.isFederatedSnapshot(pending.deviceSet))throw new SecurityException("Federated legacy custody/gateway unsupported");if(!"TEXT".equals(pending.type))throw new SecurityException("Legacy capsule has no authoritative SYSTEM type");ownPin.require(freshOwn);if(!scope.address.equals(ownPin.address)||!scope.identityId.equals(ownPin.identityId)||!scope.nodeId.equals(freshOwn.nodeId))throw new SecurityException("Legacy proof enrollment mismatch");
        return LegacyGatewayRequest.encode(pinnedAuthority,scope.accountId,scope.identityId,scope.deviceId,scope.address,pending.conversationId,pending.clientId,pending.ciphertext,pending.replyToMessageId,freshOwn.requireDevice(scope.deviceId),signingSeed,now);
    }
    /** Recipient-only first step. Capsule server IDs/time/metadata aren't sender-authenticated. For
     * offline intake, resolve sender only from an already-verified pin and verified device cache;
     * unknown/changed pin or absent conversation must remain unaccepted. No synthetic node event. */
    public static final class VerifiedIncoming {
        public final String senderAddress,conversationId,untrustedClientId,envelopeDigest,replyToMessageId;
        private final DirectMessageCodec.VerifiedEnvelope proof;
        private VerifiedIncoming(LegacyCapsuleCodec.Capsule c,String localConversation,DirectMessageCodec.VerifiedEnvelope proof){senderAddress=c.senderAddress;conversationId=localConversation;untrustedClientId=c.clientId;envelopeDigest=proof.digest;replyToMessageId=c.replyToMessageId;this.proof=proof;}
        public String exactCiphertext(){return proof.exactCiphertext();}public String verifiedPlaintext(){return proof.verifiedPlaintext();}
        /** Unforgeable-in-process native crypto proof, independent of untrusted capsule identifiers. */
        public DirectMessageCodec.VerifiedEnvelope verification(){return proof;}
        @Override public String toString(){return "VerifiedLegacyIncoming[opaque]";}
    }
    /** Recipient intake independently verifies actual Direct-v1 signature and local decrypt. No
     * createdAt/clientId/server ID trust: durable writer must atomically dedup (scope+sender+
     * envelope digest), reconcile matching online event, reject conflicting clientId, and avoid
     * ACK/mark-recipient-confirmed until durable commit. Sender-side clientId is not authenticated;
     * do not emit clientId-based delivered/read receipts until reconciled with ordinary server event.
     * Exact conversation must come from local
     * trusted mapping, not capsule. */
    public static VerifiedIncoming verifyIncoming(byte[] outer,String expectedPacket,byte[] expectedMailbox,AccountApi.Session scope,Pin ownPin,Pin senderPin,ChatApi.Peer ownVerified,ChatApi.Peer senderVerified,String knownConversation,byte[] agreementSeed,long now)throws Exception {
        ownPin.require(ownVerified);senderPin.require(senderVerified);if(!scope.nodeId.equals(ownVerified.nodeId)||!scope.nodeId.equals(senderVerified.nodeId)||!scope.address.equals(ownPin.address)||!scope.identityId.equals(ownPin.identityId)||scope.identityId.equals(senderPin.identityId)||knownConversation==null)throw new SecurityException("Invalid recipient trust context");
        VerifiedDevice local=ownVerified.requireDevice(scope.deviceId);LegacyCapsuleCodec.Capsule capsule=LegacyCapsuleCodec.open(outer,expectedPacket,expectedMailbox,local,agreementSeed,now);
        // Original same-node server creates distinct conversation IDs per participant. Source capsule
        // conversation ID is unsigned; deliberately never use it to pick a receiver conversation.
        if(!senderPin.address.equals(capsule.senderAddress))throw new SecurityException("Legacy capsule routing mismatch");DirectMessageCodec.Header h=DirectMessageCodec.inspect(capsule.ciphertext);if(!senderPin.identityId.equals(h.senderIdentityId))throw new SecurityException("Legacy sender identity mismatch");VerifiedDevice sender=senderVerified.requireDevice(h.senderDeviceId);
        DirectMessageCodec.VerifiedEnvelope proof=DirectMessageCodec.decryptVerified(capsule.ciphertext,senderPin.address,sender,local,agreementSeed,senderPin.identityId,capsule.replyToMessageId);return new VerifiedIncoming(capsule,knownConversation,proof);
    }
}
