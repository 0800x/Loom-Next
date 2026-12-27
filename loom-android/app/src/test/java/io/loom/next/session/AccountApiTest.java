package io.loom.next.session;

import io.loom.next.auth.AccountIdentity;
import io.loom.next.auth.DeviceBundle;
import io.loom.next.identity.DiscoveryVerifier;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class AccountApiTest {
    private static final String ORIGIN="https://node.example:8443";
    private static final String KEY="11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=";
    private static final String PIN="node:If4x36FUomFia_hUBG_SJxt77UtqvkWqWId-9H-XIbk";
    private static final String SIG="aHYow2J8DVnDod9hS16oU6gc+4KXyn6vlyEUlao3bH9Zcf2IammCaUYluxg4vMgIQXoj+Tv0MUYQqjMM+4+9CA==";
    private static DiscoveryVerifier.Verified node() { return DiscoveryVerifier.verify(ORIGIN,ORIGIN,DiscoveryVerifier.PROTOCOL,PIN,KEY,SIG); }
    private static JSONObject response() throws org.json.JSONException {
        return new JSONObject().put("accountId","account-example").put("deviceId","dev_00000000-0000-0000-0000-000000000001").put("address","@alice:node.example:8443").put("accessToken","access-example").put("refreshToken","refresh-example").put("accessTokenExpiresInSeconds",300);
    }
    private static AccountApi.Response challenge(byte[] body) throws org.json.JSONException {
        String challenge=new JSONObject(new String(body,StandardCharsets.UTF_8)).getString("challenge");
        String hex="9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60";
        byte[] seed=new byte[32]; for(int i=0;i<32;i++) seed[i]=(byte)Integer.parseInt(hex.substring(i*2,i*2+2),16);
        byte[] signature=AccountIdentity.sign(seed,("loom-node-challenge-v1\n"+challenge).getBytes(StandardCharsets.UTF_8));
        return new AccountApi.Response(200,new JSONObject().put("nodeId",PIN).put("challenge",challenge).put("signature",java.util.Base64.getEncoder().encodeToString(signature)));
    }
    @Test public void refusesUnpinnedEndpoint() { assertThrows(SecurityException.class,()->new AccountApi(node(),null)); }
    @Test public void emitsRegistrationWireFieldsAndValidatesReceipt() throws Exception {
        AccountIdentity key=AccountIdentity.fromEntropy(new byte[32]);
        AccountApi client=new AccountApi(node(),PIN,(method,uri,body,h,created)->{
            if(uri.getPath().endsWith("/challenge")) return challenge(body);
            assertEquals("/api/v1/auth/register",uri.getPath()); assertTrue(h.isEmpty()); assertTrue(created);
            JSONObject json=new JSONObject(new String(body,StandardCharsets.UTF_8));
            assertEquals("alice",json.getString("username")); assertEquals("Alice",json.getString("displayName"));
            assertEquals("Android",json.getString("deviceName")); assertEquals("Loom-Identity-v1",json.getString("protocolVersion"));
            assertEquals(key.identityId,json.getJSONObject("identity").getString("identityId"));
            assertEquals(key.publicKey,json.getJSONObject("identity").getString("publicKey"));
            assertEquals(key.fingerprint,json.getJSONObject("identity").getString("fingerprint"));
            return new AccountApi.Response(201,response());
        });
        assertEquals(key.identityId,client.register("alice","Alice","test-password-long","Android",key).session.identityId);
    }
    @Test public void loginThenBundleThenRefreshChecksDeviceBinding() throws Exception {
        byte[] identity=new byte[32], signing=new byte[32], agreement=new byte[32];
        signing[0]=1; agreement[0]=2;
        String identityId=AccountIdentity.fromEntropy(identity).identityId;
        AccountApi client=new AccountApi(node(),PIN,(method,uri,body,h,created)->{
            if(uri.getPath().endsWith("/challenge")) return challenge(body);
            assertFalse(created);
            if(uri.getPath().endsWith("/login")) {
                assertTrue(h.isEmpty());
                assertEquals("alice",new JSONObject(new String(body,StandardCharsets.UTF_8)).getString("username"));
                return new AccountApi.Response(200,response().put("identityId",identityId));
            }
            if("PUT".equals(method)) {
                assertEquals("/api/v1/devices/dev_00000000-0000-0000-0000-000000000001/key-bundle",uri.getPath());
                assertEquals("Bearer access-example",h.get("Authorization")); assertEquals(6,h.size()); assertNotNull(h.get("X-Loom-Request-Signature"));
                assertEquals(identityId,new JSONObject(new String(body,StandardCharsets.UTF_8)).getString("identityId"));
                return new AccountApi.Response(204,new JSONObject());
            }
            assertEquals("/api/v1/auth/refresh",uri.getPath());
            assertEquals("refresh-example",new JSONObject(new String(body,StandardCharsets.UTF_8)).getString("refreshToken"));
            assertEquals(5,h.size()); assertNotNull(h.get("X-Loom-Request-Signature"));
            return new AccountApi.Response(200,response().put("accessToken","replacement"));
        });
        AccountApi.Session session=client.login(" Alice ","test-password-long");
        assertThrows(SecurityException.class,()->client.refresh(session,null,signing));
        DeviceBundle bundle=DeviceBundle.create(identity,signing,agreement,session.deviceId,"Loom Android",1760000000123L);
        assertThrows(SecurityException.class,()->client.publishInitialBundle(session,bundle,agreement));
        AccountApi.PublishedDevice enrolled=client.publishInitialBundle(session,bundle,signing);
        // Same immutable key bundle can be retried after a lost response; each request is signed.
        client.publishInitialBundle(session,bundle,signing);
        assertThrows(SecurityException.class,()->client.refresh(session,enrolled,agreement));
        assertEquals("replacement",client.refresh(session,enrolled,signing).accessToken);
    }
    @Test public void rejectsWrongAddressAndLifetime() throws Exception {
        AccountApi client=new AccountApi(node(),PIN,(method,uri,body,h,created)->uri.getPath().endsWith("/challenge")?challenge(body):new AccountApi.Response(200,response().put("identityId","chn:test").put("address","@mallory:node.example:8443")));
        assertThrows(IOException.class,()->client.login("alice","test-password-long"));
        AccountApi invalid=new AccountApi(node(),PIN,(method,uri,body,h,created)->uri.getPath().endsWith("/challenge")?challenge(body):new AccountApi.Response(200,response().put("identityId","chn:test").put("accessTokenExpiresInSeconds",1.5)));
        assertThrows(IOException.class,()->invalid.login("alice","test-password-long"));
    }
    @Test public void pendingRegistrationIsNotSession() throws Exception {
        AccountApi client=new AccountApi(node(),PIN,(method,uri,body,h,created)->uri.getPath().endsWith("/challenge")?challenge(body):new AccountApi.Response(202,new JSONObject().put("requestId","reg_00000000-0000-0000-0000-000000000001").put("status","pending").put("username","alice")));
        AccountApi.Registration r=client.register("alice","Alice","test-password-long","Android",AccountIdentity.fromEntropy(new byte[32]));
        assertNull(r.session); assertEquals("reg_00000000-0000-0000-0000-000000000001",r.requestId); assertEquals("pending",r.status);
    }
    @Test public void pollsExistingApprovalWithoutRegisteringAgain() throws Exception {
        String id="reg_00000000-0000-0000-0000-000000000001";
        AccountApi client=new AccountApi(node(),PIN,(method,uri,body,h,created)->{
            if(uri.getPath().endsWith("/challenge"))return challenge(body);
            assertEquals("GET",method); assertEquals(0,body.length);assertEquals("/api/v1/auth/registrations/"+id,uri.getPath());
            return new AccountApi.Response(200,new JSONObject().put("requestId",id).put("username","alice").put("status","approved").put("address","@alice:node.example:8443"));
        });
        assertEquals("approved",client.registrationStatus(id,"alice"));
    }
    @Test public void invalidChallengeBlocksCredentialRequest() {
        AccountApi client=new AccountApi(node(),PIN,(method,uri,body,h,created)->{
            assertEquals("/api/v1/server/challenge",uri.getPath());
            return new AccountApi.Response(200,new JSONObject().put("nodeId",PIN).put("challenge","replayed").put("signature",SIG));
        });
        assertThrows(SecurityException.class,()->client.login("alice","test-password-long"));
    }
}
