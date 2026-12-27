package io.loom.next.session;

import io.loom.next.auth.AccountIdentity;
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
    @Test public void refusesUnpinnedEndpoint() { assertThrows(SecurityException.class,()->new AccountApi(node(),null)); }
    @Test public void emitsRegistrationWireFieldsAndValidatesReceipt() throws Exception {
        AccountIdentity key=AccountIdentity.fromEntropy(new byte[32]);
        AccountApi client=new AccountApi(node(),PIN,(uri,body,h,created)->{
            assertEquals("/api/v1/auth/register",uri.getPath()); assertTrue(h.isEmpty()); assertTrue(created);
            JSONObject json=new JSONObject(new String(body,StandardCharsets.UTF_8));
            assertEquals("alice",json.getString("username")); assertEquals("Alice",json.getString("displayName"));
            assertEquals("Android",json.getString("deviceName")); assertEquals("Loom-Identity-v1",json.getString("protocolVersion"));
            assertEquals(key.identityId,json.getJSONObject("identity").getString("identityId"));
            assertEquals(key.publicKey,json.getJSONObject("identity").getString("publicKey"));
            assertEquals(key.fingerprint,json.getJSONObject("identity").getString("fingerprint"));
            return response();
        });
        assertEquals(key.identityId,client.register("alice","Alice","test-password-long","Android",key).identityId);
    }
    @Test public void loginThenRefreshUsesDeviceProofAndSameSession() throws Exception {
        AccountApi client=new AccountApi(node(),PIN,(uri,body,h,created)->{
            assertFalse(created);
            if(uri.getPath().endsWith("/login")) {
                assertTrue(h.isEmpty());
                assertEquals("alice",new JSONObject(new String(body,StandardCharsets.UTF_8)).getString("username"));
                return response().put("identityId","chn:example");
            }
            assertEquals("/api/v1/auth/refresh",uri.getPath());
            assertEquals("refresh-example",new JSONObject(new String(body,StandardCharsets.UTF_8)).getString("refreshToken"));
            assertEquals(5,h.size()); assertNotNull(h.get("X-Loom-Request-Signature"));
            return response().put("accessToken","replacement");
        });
        AccountApi.Session session=client.login(" Alice ","test-password-long");
        assertEquals("replacement",client.refresh(session,new byte[32]).accessToken);
    }
    @Test public void rejectsWrongAddressAndLifetime() throws Exception {
        AccountApi client=new AccountApi(node(),PIN,(uri,body,h,created)->response().put("identityId","chn:test").put("address","@mallory:node.example:8443"));
        assertThrows(IOException.class,()->client.login("alice","test-password-long"));
        AccountApi invalid=new AccountApi(node(),PIN,(uri,body,h,created)->response().put("identityId","chn:test").put("accessTokenExpiresInSeconds",1.5));
        assertThrows(IOException.class,()->invalid.login("alice","test-password-long"));
    }
}
