package io.loom.next.auth;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;
import static io.loom.next.auth.DirectWire.*;

public class DirectMessageCodecTest {
    private final JSONObject vector;
    private final VerifiedDevice alice,bob;
    private final byte[] aSign,aAgreement,bAgreement;
    private final String ciphertext,text,reply,address;

    public DirectMessageCodecTest() throws Exception {
        try(InputStream in=getClass().getResourceAsStream("/io/loom/next/auth/direct-v1-vector.json")){
            vector=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        JSONObject a=vector.getJSONObject("alice"),b=vector.getJSONObject("bob");
        alice=verified(a);bob=verified(b);
        aSign=b64(a.getString("signingSeed"),32,32);aAgreement=b64(a.getString("agreementSeed"),32,32);
        bAgreement=b64(b.getString("agreementSeed"),32,32);
        ciphertext=vector.getString("envelope");text=vector.getString("text");reply=vector.getString("reply");address=vector.getString("address");
    }
    private static VerifiedDevice verified(JSONObject fixture) throws Exception {
        JSONObject bundle=fixture.getJSONObject("bundle");
        return VerifiedDevice.verify(bundle,bundle.getString("identityId"),fixture.getString("identityPublicKey"));
    }
    private String decrypt(String envelope){
        return DirectMessageCodec.decrypt(envelope,address,alice,bob,bAgreement,alice.identityId,reply);
    }
    private String encrypt(String plaintext,List<VerifiedDevice> devices){
        return DirectMessageCodec.encrypt(address,alice,aSign,bob.identityId,devices,plaintext,reply);
    }
    @Test public void opensIndependentKnownAnswerAndOwnHistory(){
        assertEquals(text,decrypt(ciphertext));
        assertEquals(text,DirectMessageCodec.decrypt(ciphertext,address,alice,alice,aAgreement,bob.identityId,reply));
        DirectMessageCodec.Header h=DirectMessageCodec.inspect(ciphertext);
        assertEquals(alice.deviceId,h.senderDeviceId);
        assertEquals(alice.identityId,h.senderIdentityId);
        assertEquals(reply,h.replyToMessageId);
    }
    @Test public void opensActualDartReferenceOutput() throws Exception {
        try(InputStream in=getClass().getResourceAsStream("/io/loom/next/auth/direct-v1-dart-envelope.json")){
            assertEquals(text,decrypt(new String(in.readAllBytes(),StandardCharsets.UTF_8)));
        }
    }
    @Test public void roundTripsFreshBoxesAndUnicode(){
        String a=encrypt("  "+text+"  ",Arrays.asList(bob,alice));
        String b=encrypt(text,Arrays.asList(alice,bob));
        assertNotEquals(a,b);
        assertEquals(text,decrypt(a));
        assertEquals(text,decrypt(b));
        assertFalse(a.contains(text));
    }
    @Test public void rejectsWrongConversationRoutingKeysAndRecipients(){
        assertThrows(SecurityException.class,()->DirectMessageCodec.decrypt(ciphertext,"@mallory:node.test",alice,bob,bAgreement,alice.identityId,reply));
        assertThrows(SecurityException.class,()->DirectMessageCodec.decrypt(ciphertext,address,alice,bob,bAgreement,"chn:mallory",reply));
        assertThrows(SecurityException.class,()->DirectMessageCodec.decrypt(ciphertext,address,alice,bob,bAgreement,alice.identityId,null));
        assertThrows(SecurityException.class,()->DirectMessageCodec.decrypt(ciphertext,address,alice,bob,aAgreement,alice.identityId,reply));
        assertThrows(SecurityException.class,()->encrypt(text,List.of(alice)));
        assertThrows(SecurityException.class,()->encrypt(text,List.of(bob)));
        assertThrows(SecurityException.class,()->encrypt(text,List.of(alice,bob,bob)));
    }
    @Test public void rejectsTamperedSignatureCipherAndUnsafeShape() throws Exception {
        JSONObject envelope=new JSONObject(ciphertext);
        String signature=envelope.getString("signature");
        assertThrows(SecurityException.class,()->decrypt(ciphertext.replace(signature,b64(new byte[64]))));
        JSONObject box=envelope.getJSONArray("boxes").getJSONObject(0).getJSONObject("sealed");
        String ct=box.getString("ciphertext");
        byte[] raw=b64(ct,1,65536);raw[0]^=1;
        String invalid=ciphertext.replace(ct,b64(raw));
        assertThrows(SecurityException.class,()->decrypt(invalid));
        assertThrows(SecurityException.class,()->decrypt(ciphertext.replace("\"v\":1","\"v\":1,\"v\":1")));
        assertThrows(SecurityException.class,()->decrypt(ciphertext+"\""));
        assertThrows(SecurityException.class,()->decrypt("[".repeat(5000)+"]".repeat(5000)));
        assertThrows(SecurityException.class,()->encrypt("A".repeat(65536),List.of(alice,bob)));
    }
    @Test public void rejectsTamperedGcmEvenWithValidSignature() throws Exception{
        JSONObject envelope=new JSONObject(ciphertext);
        org.json.JSONArray boxes=envelope.getJSONArray("boxes");String invalid=null;
        for(int i=0;i<boxes.length();i++){
            JSONObject box=boxes.getJSONObject(i);
            if(!box.getString("deviceId").equals(bob.deviceId)) continue;
            String mac=box.getJSONObject("sealed").getString("mac");
            byte[] raw=b64(mac,16,16);raw[0]^=1;
            invalid=ciphertext.replace(mac,b64(raw));
        }
        assertNotNull(invalid);
        String unsigned=invalid.substring(0,invalid.lastIndexOf(",\"signature\":"))+"}";
        String signed=unsigned.substring(0,unsigned.length()-1)+",\"signature\":"+q(b64(AccountIdentity.sign(aSign,utf8(unsigned))))+"}";
        assertThrows(SecurityException.class,()->decrypt(signed));
    }
    @Test public void verifiesIdentityAndBothDeviceSignatures() throws Exception {
        JSONObject original=vector.getJSONObject("alice");
        JSONObject raw=original.getJSONObject("bundle");
        JSONObject changed=new JSONObject(raw.toString()).put("agreementPublicKey",bob.agreementPublicKey);
        String key=original.getString("identityPublicKey");
        assertThrows(SecurityException.class,()->VerifiedDevice.verify(changed,alice.identityId,key));
        assertThrows(SecurityException.class,()->VerifiedDevice.verify(raw,bob.identityId,key));
        assertThrows(SecurityException.class,()->VerifiedDevice.verify(raw,alice.identityId,vector.getJSONObject("bob").getString("identityPublicKey")));
    }
}
