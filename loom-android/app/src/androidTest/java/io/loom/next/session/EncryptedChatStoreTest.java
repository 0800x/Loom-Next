package io.loom.next.session;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import io.loom.next.auth.AccountIdentity;
import io.loom.next.identity.DiscoveryVerifier;
import java.util.Collections;
import java.util.UUID;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class EncryptedChatStoreTest {
    private static AccountApi.Session session()throws Exception{
        String origin="https://node.example:8443",pin="node:If4x36FUomFia_hUBG_SJxt77UtqvkWqWId-9H-XIbk";
        DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(origin,origin,DiscoveryVerifier.PROTOCOL,pin,
            "11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=",
            "aHYow2J8DVnDod9hS16oU6gc+4KXyn6vlyEUlao3bH9Zcf2IammCaUYluxg4vMgIQXoj+Tv0MUYQqjMM+4+9CA==");
        AccountApi a=new AccountApi(n,pin);
        return a.restoreSession(new JSONObject().put("username","alice").put("identityId",AccountIdentity.fromEntropy(new byte[32]).identityId)
             .put("accountId","acc-test").put("deviceId","dev_00000000-0000-0000-0000-000000000001").put("address","@alice:node.example:8443")
             .put("accessToken","access-test").put("refreshToken","refresh-test"));
    }
    private static JSONObject event(String id,String conversation)throws Exception{
        return new JSONObject().put("eventId",id).put("kind","message.created").put("order",1)
            .put("payload",new JSONObject().put("conversationId",conversation));
    }
    @Test public void atomicQueueCursorReplayAndQuarantineSurviveReopen()throws Exception{
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        String ns="test-"+UUID.randomUUID().toString().replace("-","");
        KeystoreVault vault=new KeystoreVault(context,ns,"chat-store-test",4*1024*1024);
        AccountApi.Session session=session();
        EncryptedChatStore s=new EncryptedChatStore(vault,session);
        String peer="@bob:node.example:8443",conv="conv-test";
        s.pin(peer,"peer-identity","peer-key",session.nodeId);s.conversation(conv,peer,"Bob");
        try{s.pin(peer,"unexpected-key","peer-key",session.nodeId);fail("Pin silently replaced");}catch(SecurityException expected){}
        s.queue(conv,"client-own","opaque-own","signature-own","canonical message","set",null,100L);
        s.stage("cursor1",Collections.singletonList(event("e1",conv)));
        EncryptedChatStore reopened=new EncryptedChatStore(new KeystoreVault(context,ns,"chat-store-test",4*1024*1024),session);
        assertEquals("cursor1",reopened.cursor());assertEquals(1,reopened.queued().size());
        assertEquals("opaque-own",reopened.queued().get(0).getString("ciphertext"));
        assertTrue(reopened.hasUnverified(conv));
        assertTrue(reopened.receive("e1",conv,session.identityId,"client-own","msg-own","opaque-own","signature-own","canonical message",true,1,100L));
        assertEquals(0,reopened.queued().size());assertFalse(reopened.hasUnverified(conv));
        reopened.stage("cursor2",Collections.singletonList(event("e2",conv)));
        assertTrue(reopened.receive("e2",conv,"peer-identity","client-in","msg-in","opaque-in","sig-in","verified incoming",false,2,200L));
        assertEquals(Collections.singletonList("client-in"),reopened.pendingAcks());
        reopened.acknowledge(Collections.singletonList("client-in"));
        reopened.stage("cursor3",Collections.singletonList(event("e3",conv)));
        assertFalse(reopened.receive("e3",conv,"peer-identity","changed-client","msg-replay","opaque-in","sig-in","verified incoming",false,3,200L));
        reopened.stage("cursor4",Collections.singletonList(event("e4",conv)));
        assertTrue(reopened.receive("e4",conv,"peer-identity","client-collision","msg-collision","opaque-collision","sig-collision","another incoming",false,4,300L));
        assertEquals(Collections.singletonList("client-collision"),reopened.pendingAcks());
        JSONObject collision=event("e5",conv);collision.getJSONObject("payload").put("clientId","client-collision").put("serverOrder",5);
        reopened.stage("cursor5",Collections.singletonList(collision));assertTrue(reopened.pendingAcks().isEmpty());
        reopened.quarantine("e5","unverified sender");assertTrue(reopened.pendingAcks().isEmpty());
        EncryptedChatStore after=new EncryptedChatStore(vault,session);
        assertTrue("Replay quarantine must block read through invalid content",after.hasUnverified(conv));
        assertEquals(3,after.messages().size());assertTrue(after.pendingAcks().isEmpty());assertEquals("cursor5",after.cursor());
        assertEquals(0,after.readCeiling(conv));
    }
}
