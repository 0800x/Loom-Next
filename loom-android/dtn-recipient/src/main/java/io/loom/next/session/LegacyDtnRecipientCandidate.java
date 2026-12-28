/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;

import io.loom.next.auth.DirectMessageCodec;
import io.loom.next.auth.LegacyCapsuleCodec;
import io.loom.next.auth.VerifiedDevice;
import io.loom.next.dtn.DtnWire;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;

/** Isolated recipient-only DTN candidate intake. Call exclusively on the
 * enrolled direct-store worker under its live enrollment mutation lease.
 * No normal conversation/message/receipt/order mutation except stageLegacy's
 * encrypted digest ledger. Do not start a second EncryptedChatStore writer. */
final class LegacyDtnRecipientCandidate {
    private LegacyDtnRecipientCandidate(){}
    enum Result {
        REJECTED, CANDIDATE_COMMITTED, ALREADY_AUTHENTICATED;
        boolean advisoryPositive(){return this!=REJECTED;}
    }
    static Result accept(byte[] exactOuter,AccountApi.Session scope,String localRoot,
                         VerifiedDevice local,byte[] localAgreement,EncryptedChatStore store,
                         LegacyRecipientDeviceCache devices,BooleanSupplier current,long now)throws Exception{
        if(current==null||!current.getAsBoolean()||scope==null||local==null||store==null||devices==null
            ||!scope.identityId.equals(local.identityId)||!scope.deviceId.equals(local.deviceId))return Result.REJECTED;
        store.requireRecipientCandidateScope(scope);devices.requireCandidateScope(scope,store);
        // Exact local scope is verified independently by the direct-store worker;
        // do not infer recipient from a peer-link fingerprint or advertised identity.
        VerifiedDevice checked=VerifiedDevice.verify(new JSONObject(local.signedBundleForCustody()),scope.identityId,localRoot);
        if(!checked.fingerprint.equals(local.fingerprint))return Result.REJECTED;
        DtnWire.Outer outer=DtnWire.decodeOuter(exactOuter);byte[] mailbox=outer.mailboxToken();
        try{
            LegacyCapsuleCodec.Capsule capsule=LegacyCapsuleCodec.open(exactOuter,outer.packetId,mailbox,local,localAgreement,now);
            String address=capsule.senderAddress;int ownColon=scope.address.indexOf(':',1),peerColon=address.indexOf(':',1);
            if(ownColon<1||peerColon<1||address.equals(scope.address)
               ||!address.substring(peerColon+1).equals(scope.address.substring(ownColon+1)))return Result.REJECTED;
            JSONObject pin=store.pinFor(address);
            if(pin==null||!address.equals(pin.getString("address"))||!scope.nodeId.equals(pin.getString("node")))return Result.REJECTED;
            String identity=pin.getString("identity"),root=pin.getString("publicKey");
            DirectMessageCodec.Header head=DirectMessageCodec.inspect(capsule.ciphertext);
            if(!identity.equals(head.senderIdentityId)||!address.equals(head.senderAddress)||scope.identityId.equals(identity))return Result.REJECTED;
            String conversation=null;
            for(JSONObject c:store.conversations())if(address.equals(c.getString("peer"))){
                if(conversation!=null)return Result.REJECTED; // ambiguous local mapping
                conversation=c.getString("id");
            }
            if(conversation==null)return Result.REJECTED;
            VerifiedDevice observed=devices.require(address,identity,root,scope.nodeId,head.senderDeviceId);
            if(observed==null)return Result.REJECTED;
            VerifiedDevice sender=VerifiedDevice.verify(new JSONObject(observed.signedBundleForCustody()),identity,root);
            if(!sender.deviceId.equals(head.senderDeviceId)||!sender.fingerprint.equals(observed.fingerprint))return Result.REJECTED;
            DirectMessageCodec.VerifiedEnvelope proof=DirectMessageCodec.decryptVerified(capsule.ciphertext,address,sender,local,localAgreement,identity,capsule.replyToMessageId);
            if(!current.getAsBoolean())return Result.REJECTED;
            EncryptedChatStore.LegacyStage status=store.stageLegacy(conversation,capsule.clientId,proof);
            if(!current.getAsBoolean())return Result.REJECTED;
            switch(status){
                case STAGED:case DUPLICATE_CANDIDATE:return Result.CANDIDATE_COMMITTED;
                case ALREADY_AUTHENTICATED:return Result.ALREADY_AUTHENTICATED;
                // Untrusted client hint conflicting or rewrapped: do not advertise
                // positive acceptance; digest ledger still safely reconciles later.
                default:return Result.REJECTED;
            }
        }finally{Arrays.fill(mailbox,(byte)0);}
    }
}
