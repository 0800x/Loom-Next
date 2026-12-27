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
        ReplyFixture f=new ReplyFixture();AccountApi.Session session=f.session;
        EncryptedChatStore s=new EncryptedChatStore(vault,session);
        String peer=f.peerAddress,conv=REPLY_CONVERSATION;f.setup(s);
        try{s.pin(peer,"unexpected-key",AccountIdentity.fromEntropy(seed(3)).publicKey,session.nodeId);fail("Pin silently replaced");}catch(SecurityException expected){}
        String ownCt=f.envelope(true,"canonical message",null),inCt=f.envelope(false,"verified incoming",null),collisionCt=f.envelope(false,"another incoming",null);
        String ownSig=io.loom.next.auth.DirectMessageCodec.inspect(ownCt).signature,inSig=io.loom.next.auth.DirectMessageCodec.inspect(inCt).signature,collisionSig=io.loom.next.auth.DirectMessageCodec.inspect(collisionCt).signature;
        s.queue(conv,"client-own",ownCt,ownSig,"canonical message","set",null,100L);
        s.stage("cursor1",Collections.singletonList(event("e1",conv)));
        EncryptedChatStore reopened=new EncryptedChatStore(new KeystoreVault(context,ns,"chat-store-test",4*1024*1024),session);
        assertEquals("cursor1",reopened.cursor());assertEquals(1,reopened.queued().size());
        assertEquals(ownCt,reopened.queued().get(0).getString("ciphertext"));
        assertTrue(reopened.hasUnverified(conv));
        assertTrue(reopened.receive("e1",conv,session.identityId,"client-own",serverId(false,90),ownCt,ownSig,"canonical message",true,1,100L));
        assertEquals(0,reopened.queued().size());assertFalse(reopened.hasUnverified(conv));
        reopened.stage("cursor2",Collections.singletonList(event("e2",conv)));
        assertTrue(reopened.receive("e2",conv,f.peer.identityId,"client-in",serverId(true,91),inCt,inSig,"verified incoming",false,2,200L));
        assertEquals(Collections.singletonList("client-in"),reopened.pendingAcks());
        reopened.acknowledge(Collections.singletonList("client-in"));
        reopened.stage("cursor3",Collections.singletonList(event("e3",conv)));
        assertFalse(reopened.receive("e3",conv,f.peer.identityId,"changed-client",serverId(true,92),inCt,inSig,"verified incoming",false,3,200L));
        reopened.stage("cursor4",Collections.singletonList(event("e4",conv)));
        assertTrue(reopened.receive("e4",conv,f.peer.identityId,"client-collision",serverId(true,93),collisionCt,collisionSig,"another incoming",false,4,300L));
        assertEquals(Collections.singletonList("client-collision"),reopened.pendingAcks());
        JSONObject collision=event("e5",conv);collision.getJSONObject("payload").put("clientId","client-collision").put("serverOrder",5);
        reopened.stage("cursor5",Collections.singletonList(collision));assertTrue(reopened.pendingAcks().isEmpty());
        reopened.quarantine("e5","unverified sender");assertTrue(reopened.pendingAcks().isEmpty());
        EncryptedChatStore after=new EncryptedChatStore(vault,session);
        assertTrue("Replay quarantine must block read through invalid content",after.hasUnverified(conv));
        assertEquals(3,after.messages().size());assertTrue(after.pendingAcks().isEmpty());assertEquals("cursor5",after.cursor());
        assertEquals(0,after.readCeiling(conv));
    }

    private static final String REPLY_CONVERSATION="conv_00000000-0000-4000-8000-000000000001";
    private static final String OTHER_CONVERSATION="conv_00000000-0000-4000-8000-000000000002";
    private static String serverId(boolean received,int index){
        return (received?"rmsg_":"msg_")+"00000000-0000-4000-8000-"+String.format(java.util.Locale.ROOT,"%012d",index);
    }
    private static byte[] seed(int value){byte[] b=new byte[32];java.util.Arrays.fill(b,(byte)value);return b;}
    private static final class ReplyFixture {
        final AccountApi.Session session;
        final io.loom.next.auth.VerifiedDevice own,peer;
        final String peerAddress="@bob:node.example:8443";
        final byte[] ownSign=seed(1),ownAgreement=seed(2),peerSign=seed(4),peerAgreement=seed(5);
        ReplyFixture()throws Exception{
            session=session();
            own=bundle(new byte[32],ownSign,ownAgreement,session.deviceId);
            peer=bundle(seed(3),peerSign,peerAgreement,"dev_00000000-0000-4000-8000-000000000002");
        }
        private static io.loom.next.auth.VerifiedDevice bundle(byte[] identity,byte[] sign,byte[] agreement,String id)throws Exception{
            io.loom.next.auth.DeviceBundle b=io.loom.next.auth.DeviceBundle.create(identity,sign,agreement,id,"Test",1760000000000L);
            AccountIdentity k=AccountIdentity.fromEntropy(identity);
            return io.loom.next.auth.VerifiedDevice.verify(new JSONObject(new String(b.wireBytes(),java.nio.charset.StandardCharsets.UTF_8)),k.identityId,k.publicKey);
        }
        String envelope(boolean outgoing,String text,String reply){
            return io.loom.next.auth.DirectMessageCodec.encrypt(outgoing?session.address:peerAddress,
                outgoing?own:peer,outgoing?ownSign:peerSign,outgoing?peer.identityId:own.identityId,
                java.util.Arrays.asList(own,peer),text,reply);
        }
        void setup(EncryptedChatStore store)throws Exception{
            store.pin(peerAddress,peer.identityId,AccountIdentity.fromEntropy(seed(3)).publicKey,session.nodeId);
            store.conversation(REPLY_CONVERSATION,peerAddress,"Bob");store.conversation(OTHER_CONVERSATION,peerAddress,"Bob");
        }
        String verifiedReceive(EncryptedChatStore store,String conversation,boolean outgoing,String clientId,String serverId,String text,String reply,long order)throws Exception{
            String ct=envelope(outgoing,text,reply);
            io.loom.next.auth.DirectMessageCodec.Header h=io.loom.next.auth.DirectMessageCodec.inspect(ct);
            assertEquals(text,io.loom.next.auth.DirectMessageCodec.decrypt(ct,outgoing?session.address:peerAddress,
                outgoing?own:peer,own,ownAgreement,peer.identityId,reply));
            assertTrue(store.receive("event-"+clientId,conversation,outgoing?own.identityId:peer.identityId,clientId,serverId,ct,h.signature,text,outgoing,order,100L+order,reply));
            return (outgoing?own.identityId:peer.identityId)+"|"+clientId;
        }
    }
    @Test public void authenticatedReplyAliasesMigrationAndImmutableQueueSurviveRestart()throws Exception{
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        String ns="test-"+UUID.randomUUID().toString().replace("-","");
        KeystoreVault vault=new KeystoreVault(context,ns,"reply-store-test",4*1024*1024);
        ReplyFixture f=new ReplyFixture();EncryptedChatStore s=new EncryptedChatStore(vault,f.session);f.setup(s);
        String ownTarget=f.verifiedReceive(s,REPLY_CONVERSATION,true,"own-target",serverId(false,1),"Original from Alice",null,1);
        String peerTarget=f.verifiedReceive(s,REPLY_CONVERSATION,false,"peer-target",serverId(true,2),"اصل از بابک",null,2);
        // Same-node peer sees our msg_UUID as rmsg_UUID. Quote string supplied
        // by the peer is deliberately false: only local original is returned.
        String remoteReply=LoomContentProjection.encodeReply("پاسخ","own-target","FAKE EXCERPT",f.session.address);
        String replyRow=f.verifiedReceive(s,REPLY_CONVERSATION,false,"reply-in",serverId(true,3),remoteReply,serverId(true,1),3);
        assertEquals(ownTarget,s.resolveReplyTarget(REPLY_CONVERSATION,s.message(replyRow)).rowId);
        assertEquals("Original from Alice",s.resolveReplyTarget(REPLY_CONVERSATION,s.message(replyRow)).rawText);
        // Outgoing replies use our actual local rmsg_UUID, never guessed msg_UUID
        // or UI local row ID. Keep exact ciphertext and replyId across reopen.
        EncryptedChatStore.ReplyTarget selected=s.requireReplyTarget(REPLY_CONVERSATION,peerTarget);
        assertEquals(serverId(true,2),selected.serverId);
        String document=LoomContentProjection.encodeReply("new reply",selected.clientId,selected.rawText,selected.senderAddress);
        String ct=f.envelope(true,document,selected.serverId);
        io.loom.next.auth.DirectMessageCodec.Header h=io.loom.next.auth.DirectMessageCodec.inspect(ct);
        s.queue(REPLY_CONVERSATION,"queued-reply",ct,h.signature,document,"snapshot",selected.serverId,200L);
        String queued=f.own.identityId+"|queued-reply";
        assertFalse(s.canReply(REPLY_CONVERSATION,queued));
        assertEquals(peerTarget,s.resolveReplyTarget(REPLY_CONVERSATION,s.message(queued)).rowId);

        // Simulate an existing pre-upgrade vault: incoming rows lacked replyId.
        byte[] raw=vault.load();
        JSONObject old=new JSONObject(new String(raw,java.nio.charset.StandardCharsets.UTF_8));java.util.Arrays.fill(raw,(byte)0);
        old.getJSONObject("messages").getJSONObject(replyRow).remove("replyId");
        vault.save(old.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        EncryptedChatStore reopened=new EncryptedChatStore(new KeystoreVault(context,ns,"reply-store-test",4*1024*1024),f.session);
        assertEquals(ownTarget,reopened.resolveReplyTarget(REPLY_CONVERSATION,reopened.message(replyRow)).rowId);
        JSONObject q=reopened.queued().get(0);
        assertEquals(ct,q.getString("ciphertext"));assertEquals(selected.serverId,q.getString("replyId"));
        ChatApi.PendingMessage restored=ChatApi.PendingMessage.restore(REPLY_CONVERSATION,"queued-reply",q.getString("ciphertext"),q.getString("replyId"));
        assertEquals(ct,restored.ciphertext);assertEquals(selected.serverId,restored.replyToMessageId);
        assertThrows(SecurityException.class,()->ChatApi.PendingMessage.restore(REPLY_CONVERSATION,"queued-reply",ct,serverId(false,2)));
        reopened.sent("queued-reply",serverId(false,4),4,300L);
        assertTrue(reopened.canReply(REPLY_CONVERSATION,queued));
    }
    @Test public void unknownCrossChatFutureAndMismatchedQuotesNeverBecomeTargets()throws Exception{
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        KeystoreVault vault=new KeystoreVault(context,"test-"+UUID.randomUUID().toString().replace("-",""),"reply-negative-test",4*1024*1024);
        ReplyFixture f=new ReplyFixture();EncryptedChatStore s=new EncryptedChatStore(vault,f.session);f.setup(s);
        String other=f.verifiedReceive(s,OTHER_CONVERSATION,true,"other",serverId(false,5),"Other chat",null,1);
        String target=f.verifiedReceive(s,REPLY_CONVERSATION,true,"target",serverId(false,6),"Real text",null,2);
        assertFalse(s.canReply(REPLY_CONVERSATION,other));
        assertThrows(SecurityException.class,()->s.requireReplyTarget(REPLY_CONVERSATION,"draft:abc"));
        assertThrows(SecurityException.class,()->s.requireReplyTarget(REPLY_CONVERSATION,serverId(false,6)));
        assertThrows(SecurityException.class,()->s.requireReplyTarget(REPLY_CONVERSATION,other));
        String cross=f.verifiedReceive(s,REPLY_CONVERSATION,false,"cross",serverId(true,7),
            LoomContentProjection.encodeReply("Reply","other","wrong",f.session.address),serverId(true,5),3);
        assertNull(s.resolveReplyTarget(REPLY_CONVERSATION,s.message(cross)));
        String mismatch=f.verifiedReceive(s,REPLY_CONVERSATION,false,"mismatch",serverId(true,8),
            LoomContentProjection.encodeReply("Reply","not-target","wrong",f.session.address),serverId(true,6),4);
        assertNull(s.resolveReplyTarget(REPLY_CONVERSATION,s.message(mismatch)));
        String wrongSender=f.verifiedReceive(s,REPLY_CONVERSATION,false,"wrong-sender",serverId(true,9),
            LoomContentProjection.encodeReply("Reply","target","wrong",f.peerAddress),serverId(true,6),5);
        assertNull(s.resolveReplyTarget(REPLY_CONVERSATION,s.message(wrongSender)));
        String local=f.verifiedReceive(s,REPLY_CONVERSATION,false,"local",serverId(true,10),"Reply","draft:abc",6);
        assertNull(s.resolveReplyTarget(REPLY_CONVERSATION,s.message(local)));
        String future=f.verifiedReceive(s,REPLY_CONVERSATION,false,"future-reply",serverId(true,11),"Reply",serverId(true,12),7);
        assertNull(s.resolveReplyTarget(REPLY_CONVERSATION,s.message(future)));
        f.verifiedReceive(s,REPLY_CONVERSATION,true,"future",serverId(false,12),"Future target",null,8);
        assertNull(s.resolveReplyTarget(REPLY_CONVERSATION,s.message(future)));
        assertTrue(s.canReply(REPLY_CONVERSATION,target));
        // A changed prefix cannot be used for outgoing local selection.
        String ct=f.envelope(true,"Reply",serverId(true,6));
        String sig=io.loom.next.auth.DirectMessageCodec.inspect(ct).signature;
        assertThrows(SecurityException.class,()->s.queue(REPLY_CONVERSATION,"bad-local-alias",ct,sig,"Reply","set",serverId(true,6),9));
    }
}
