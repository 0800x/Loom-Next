package io.loom.next.session;

import io.loom.next.auth.AccountIdentity;
import io.loom.next.auth.DeviceBundle;
import io.loom.next.auth.GroupWire;
import io.loom.next.auth.VerifiedDevice;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class GroupApiValidationTest {
    private static byte[] utf8(String value){return value.getBytes(StandardCharsets.UTF_8);}
    private static final String ACCOUNT="acc_00000000-0000-0000-0000-000000000001";
    private static final String DEVICE="dev_00000000-0000-0000-0000-000000000002";
    private static final String DEVICE2="dev_00000000-0000-0000-0000-000000000003";
    private static final String IDENTITY="chn:"+"A".repeat(43);

    @Test public void strictJsonRejectsAmbiguousAndMalformedEncoding()throws Exception{
        assertEquals("سلام 🌱",GroupApi.parse(utf8("{\"text\":\"سلام 🌱\"}")).getString("text"));
        for(String invalid:new String[]{
            "{\"a\":1,\"a\":2}","{\"a\":1,\"\\u0061\":2}","{'a':1}","{a:1}",
            "{\"a\":1,}","{\"a\":[1,]}","{\"a\":01}","{\"a\":1.}","{\"a\":-}","{\"a\":1e}",
            "{\"a\":\"\\uD800\"}","{\"a\":\"\\uDC00\"}","{\"a\":\"\\x41\"}","{\"a\":1}{}",
            "{\"a\":/* comment */1}","{\"a\":"+ "[".repeat(30)+"0"+"]".repeat(30)+"}"
        })assertThrows(invalid,IOException.class,()->GroupApi.parse(utf8(invalid)));
        assertThrows(IOException.class,()->GroupApi.parse(new byte[]{'{','"',(byte)0xc3,0x28,'"','}',0}));
    }
    private static JSONObject member(String account,String device,String identity,String role)throws Exception{
        return new JSONObject().put("accountId",account).put("deviceId",device).put("identityId",identity).put("role",role)
            .put("mlsSignatureKey",GroupWire.base64(new byte[32])).put("mlsSignature",GroupWire.base64(new byte[64]));
    }
    private static JSONObject state(JSONArray members)throws Exception{
        return new JSONObject().put("id","mls_fixture").put("title","گروه").put("epoch",1).put("revision",1).put("sequence",1).put("members",members);
    }
    @Test public void normalizesTitleExactlyBeforeMutation(){
        assertEquals("گروه 🌱",GroupApi.normalizeTitle("  گروه 🌱  "));
        assertThrows(IllegalArgumentException.class,()->GroupApi.normalizeTitle("bad\u0000title"));
        assertThrows(IllegalArgumentException.class,()->GroupApi.normalizeTitle("a\u202eb"));
        assertThrows(IllegalArgumentException.class,()->GroupApi.normalizeTitle("x".repeat(101)));
    }
    @Test public void groupRosterLimitsAndBindings(){
        try{
            JSONObject owner=member(ACCOUNT,DEVICE,IDENTITY,"owner"),second=member(ACCOUNT,DEVICE2,IDENTITY,"owner");
            GroupApi.State valid=GroupApi.State.fromJson(state(new JSONArray().put(second).put(owner)));
            assertEquals(2,valid.members.size());assertEquals(DEVICE,valid.members.get(0).deviceId);
            assertThrows(IOException.class,()->GroupApi.State.fromJson(state(new JSONArray().put(owner).put(owner))));
            assertThrows(SecurityException.class,()->GroupApi.State.fromJson(state(new JSONArray().put(owner).put(member(ACCOUNT,DEVICE2,IDENTITY,"member")))));
            assertThrows(SecurityException.class,()->GroupApi.State.fromJson(state(new JSONArray().put(owner).put(member("acc_00000000-0000-0000-0000-000000000004",DEVICE2,IDENTITY,"member")))));
            assertThrows(IOException.class,()->GroupApi.State.fromJson(state(new JSONArray().put(owner)).put("epoch",2)));
            assertThrows(IOException.class,()->GroupApi.State.fromJson(state(new JSONArray().put(owner)).put("sequence",0)));
            assertThrows(IOException.class,()->GroupApi.State.fromJson(state(new JSONArray().put(owner)).put("extra",1)));
        }catch(Exception e){throw new AssertionError(e);}
    }
    @Test public void originalCertificateAndPackageCanonicalSignatures()throws Exception{
        byte[] entropy=DeviceBundle.generateSecret(),sign=DeviceBundle.generateSecret(),agree=DeviceBundle.generateSecret();
        AccountIdentity key=AccountIdentity.fromEntropy(entropy);
        DeviceBundle bundle=DeviceBundle.create(entropy,sign,agree,DEVICE,"MLS test",System.currentTimeMillis());
        VerifiedDevice trusted=VerifiedDevice.verify(new JSONObject(new String(bundle.wireBytes(),StandardCharsets.UTF_8)),key.identityId,key.publicKey);
        // Use actual 32-byte independent MLS signing public key fixture.
        String mlsKey=AccountIdentity.fromEntropy(DeviceBundle.generateSecret()).publicKey;
        byte[] binding=GroupWire.credentialBinding(key.identityId,DEVICE,mlsKey);
        assertEquals("{\"protocol\":\"Loom-MLSDevice-v1\",\"identityId\":\""+key.identityId+"\",\"deviceId\":\""+DEVICE+"\",\"mlsSignatureKey\":\""+mlsKey+"\"}",new String(binding,StandardCharsets.UTF_8));
        JSONObject raw=member(ACCOUNT,DEVICE,key.identityId,"owner").put("mlsSignatureKey",mlsKey).put("mlsSignature",GroupWire.sign(sign,binding));
        GroupApi.Member m=GroupApi.Member.fromJson(raw);m.verify(trusted);
        assertThrows(SecurityException.class,()->GroupApi.Member.fromJson(new JSONObject(raw.toString()).put("mlsSignatureKey",GroupWire.base64(new byte[32]))).verify(trusted));
        assertThrows(SecurityException.class,()->GroupApi.Member.fromJson(new JSONObject(raw.toString()).put("mlsSignature",GroupWire.base64(new byte[64]))).verify(trusted));
        assertThrows(SecurityException.class,()->GroupApi.Member.fromJson(new JSONObject(raw.toString()).put("mlsSignatureKey",mlsKey.substring(0,43)+"_")));
        byte[] pkg=GroupWire.packageBinding(key.identityId,DEVICE,"test",GroupWire.base64(utf8("abc")),"2027-01-01T00:00:00.000Z");
        assertTrue(new String(pkg,StandardCharsets.UTF_8).contains("\"sha256\":\"ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad\""));
        GroupWire.verify(pkg,GroupWire.sign(sign,pkg),trusted.signingPublicKey);
    }
}
