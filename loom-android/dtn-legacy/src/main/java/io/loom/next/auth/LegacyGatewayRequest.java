/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.auth;
import io.loom.next.dtn.DtnWire;
import java.security.SecureRandom;
import java.util.Arrays;
import static io.loom.next.auth.DirectWire.*;

/** Original legacy message HTTP transport proof only. No transport execution or receipt trust.
 * This separate wire primitive is not authorization to send or to bypass an online rejection. */
public final class LegacyGatewayRequest {
    private LegacyGatewayRequest(){}
    private static String u(byte[] bytes){return b64(bytes).replace('+','-').replace('/','_').replace("=","");}
    public static byte[] encode(String authority,String account,String identity,String device,String address,String conversation,String client,String ciphertext,String reply,VerifiedDevice local,byte[] signingSeed,long now){
        if(local==null||signingSeed==null||signingSeed.length!=32||!identity.equals(local.identityId)||!device.equals(local.deviceId))throw fail("Invalid legacy request signing scope");
        byte[] publicKey=b64(AccountIdentity.fromEntropy(signingSeed).publicKey,32,32);if(!b64(publicKey).equals(local.signingPublicKey))throw fail("Signing key mismatch");
        String domain=DtnWire.normalizeAuthority(authority);if(!domain.equals(authority)||!address.endsWith(":"+domain))throw fail("Invalid legacy destination binding");
        token(account,256);token(identity,256);token(device,256);token(address,512);token(conversation,256);token(client,256);token(ciphertext,1024*1024);if(reply!=null)token(reply,256);
        DirectMessageCodec.Header header=DirectMessageCodec.inspect(ciphertext);if(!address.equals(header.senderAddress)||!identity.equals(header.senderIdentityId)||!device.equals(header.senderDeviceId)||!java.util.Objects.equals(reply,header.replyToMessageId))throw fail("Legacy request envelope mismatch");
        byte[] payload=utf8("{\"conversationId\":"+q(conversation)+",\"clientId\":"+q(client)+",\"type\":\"TEXT\",\"ciphertext\":"+q(ciphertext)+",\"protocolVersion\":\"Loom-Direct-v1\""+(reply==null?"":",\"replyToMessageId\":"+q(reply))+",\"metadata\":{\"e2ee\":true}}");if(payload.length>1024*1024)throw fail("Legacy request payload too large");
        byte[] nonceBytes=new byte[24];new SecureRandom().nextBytes(nonceBytes);String key=u(publicKey),issued=LegacyCapsuleCodec.isoMillis(now),nonce=u(nonceBytes),body=u(payload);Arrays.fill(nonceBytes,(byte)0);
        byte[] canonical=utf8("[\"loom-nearby-message-gateway-v1\","+q(domain)+","+q(account)+","+q(identity)+","+q(device)+","+q(address)+","+q(key)+","+q(issued)+","+q(nonce)+","+q(body)+"]");String signature=u(AccountIdentity.sign(signingSeed,canonical));
        return utf8("{\"homeNodeDomain\":"+q(domain)+",\"accountId\":"+q(account)+",\"identityId\":"+q(identity)+",\"deviceId\":"+q(device)+",\"senderAddress\":"+q(address)+",\"payloadBase64\":"+q(body)+",\"transportProof\":{\"devicePublicKey\":"+q(key)+",\"issuedAt\":"+q(issued)+",\"nonce\":"+q(nonce)+",\"signature\":"+q(signature)+"}}");
    }
}
