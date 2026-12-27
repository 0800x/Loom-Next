package io.loom.next.session;

import io.loom.next.auth.AccountIdentity;
import io.loom.next.auth.DeviceBundle;
import io.loom.next.auth.DirectControl;
import io.loom.next.auth.VerifiedFileAttachment;
import io.loom.next.auth.VerifiedDevice;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.transport.NodeTransport;
import org.json.JSONObject;
import org.junit.Test;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import java.io.InputStream;
import java.io.IOException;
import java.net.URI;
import java.security.SecureRandom;
import java.util.Arrays;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** JVM integration against a genuine isolated Loom server, never a production URL. */
public class RealNodeDirectControlIntegrationTest {
    private static final String ORIGIN = "https://127.0.0.1:17483";
    private static final String PASSWORD = "local-disposable-account-" + UUID.randomUUID();

    private static class Person {
        final byte[] identity = DeviceBundle.generateSecret();
        final byte[] signing = DeviceBundle.generateSecret();
        final byte[] agreement = DeviceBundle.generateSecret();
        final String username;
        final AccountIdentity key = AccountIdentity.fromEntropy(identity);
        AccountApi.Session session;
        Person(AccountApi api, String label) throws Exception {
            username = label + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            AccountApi.Registration r = api.register(username,label,PASSWORD,"CI Device",key);
            assertNotNull(r.session);
            session = r.session;
            DeviceBundle bundle = DeviceBundle.create(identity,signing,agreement,session.deviceId,"CI Device",System.currentTimeMillis());
            AccountApi.PublishedDevice enrolled = api.publishInitialBundle(session,bundle,signing);
            // Republish identical bytes with an authenticated proof: retry after a lost response.
            api.publishInitialBundle(session,bundle,signing);
            session = api.refresh(session,enrolled,signing);
            assertEquals(key.identityId,session.identityId);
        }
    }

    private static ChatApi.Event awaitEvent(ChatApi api,String kind,String clientId) throws Exception {
        long deadline=System.nanoTime()+15_000_000_000L;
        String cursor=null;
        do {
            ChatApi.SyncPage page=api.sync(cursor,200);
            for(ChatApi.Event event:page.events)
                if(kind.equals(event.kind)&&clientId.equals(event.payload.optString("clientId")))return event;
            cursor=page.nextCursor;
            if(!page.hasMore)Thread.sleep(150);
        }while(System.nanoTime()<deadline);
        throw new AssertionError("Missing real Node event: "+kind);
    }

    private static String rowId(ChatApi.Event event,String author)throws Exception{return author+"|"+event.payload.getString("clientId");}
    private static JSONObject row(ChatApi.Event e,String author,String text)throws Exception{return new JSONObject().put("id",rowId(e,author)).put("clientId",e.payload.getString("clientId")).put("senderIdentity",author).put("conversation",e.payload.getString("conversationId")).put("order",e.payload.getLong("serverOrder")).put("type",e.payload.getString("type")).put("text",text);}
    @Test public void realOriginalSystemControlRoundTrip() throws Exception {
        String endpoint = System.getenv("LOOM_TEST_NODE_URL");
        assumeTrue("Set by scripts/with-staging-node.sh only",endpoint != null);
        assertEquals("Production URLs are forbidden",ORIGIN,endpoint);
        KeyStore trust = KeyStore.getInstance("PKCS12");
        try(InputStream in = Files.newInputStream(Path.of(System.getenv("LOOM_TEST_NODE_TRUSTSTORE")))) { trust.load(in,"changeit".toCharArray()); }
        TrustManagerFactory managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        managers.init(trust);
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(null,managers.getTrustManagers(),null);
        SSLSocketFactory original = HttpsURLConnection.getDefaultSSLSocketFactory();
        HttpsURLConnection.setDefaultSSLSocketFactory(ssl.getSocketFactory());
        try {
            JSONObject raw = new JSONObject(NodeTransport.fetchDiscovery(ORIGIN));
            DiscoveryVerifier.Verified node = DiscoveryVerifier.verify(ORIGIN,raw.getString("endpoint"),raw.getString("protocol"),
                raw.getString("nodeId"),raw.getString("publicKey"),raw.getString("signature"));
            AccountApi api = new AccountApi(node,node.nodeId);
            Person alice = new Person(api,"alice");
            Person bob = new Person(api,"bob");

            try(ChatApi aliceChat=new ChatApi(node,node.nodeId,alice.session,alice.signing);
                ChatApi bobChat=new ChatApi(node,node.nodeId,bob.session,bob.signing)) {
                ChatApi.Peer aliceOwn=aliceChat.resolvePeer(alice.session.address);
                ChatApi.Peer bobPeer=aliceChat.resolvePeer(bob.session.address);
                ChatApi.Peer bobOwn=bobChat.resolvePeer(bob.session.address);
                ChatApi.Peer alicePeer=bobChat.resolvePeer(alice.session.address);
                aliceOwn.requirePin(alice.key.identityId,alice.key.publicKey);
                bobPeer.requirePin(bob.key.identityId,bob.key.publicKey);
                bobOwn.requirePin(bob.key.identityId,bob.key.publicKey);
                alicePeer.requirePin(alice.key.identityId,alice.key.publicKey);
                assertThrows(SecurityException.class,()->bobPeer.requirePin(alice.key.identityId,alice.key.publicKey));
                String conversation=aliceChat.openDirect(bobPeer).id;
                assertTrue(aliceChat.listConversations().stream().anyMatch(c->conversation.equals(c.id)&&bob.session.address.equals(c.peerAddress)));
                java.util.ArrayList<JSONObject> rows=new java.util.ArrayList<>();String target=UUID.randomUUID().toString();
                ChatApi.PendingMessage base=aliceChat.prepareText(conversation,aliceOwn,bobPeer,"original",target,null);aliceChat.send(base);
                ChatApi.Event baseEvent=awaitEvent(bobChat,"message.created",target);rows.add(row(baseEvent,alice.key.identityId,bobChat.decryptText(baseEvent,bobOwn,alicePeer,bob.agreement)));String bobConversation=baseEvent.payload.getString("conversationId");
                // Non-author edit is cryptographically genuine but unauthorized against Alice's target.
                String attack=UUID.randomUUID().toString();ChatApi.PendingMessage evil=bobChat.prepareControl(bobConversation,bobOwn,alicePeer,DirectControl.edit(target,"attack"),attack);bobChat.send(evil);ChatApi.Event evilEvent=awaitEvent(bobChat,"message.created",attack);rows.add(row(evilEvent,bob.key.identityId,bobChat.decryptControl(evilEvent,bobOwn,alicePeer,bob.agreement)));assertTrue(DirectControlFold.fold(rows,bobConversation,bob.key.identityId,alice.key.identityId).isEmpty());
                String reaction=UUID.randomUUID().toString();ChatApi.PendingMessage react=bobChat.prepareControl(bobConversation,bobOwn,alicePeer,DirectControl.react(target,"❤️"),reaction);bobChat.send(react);ChatApi.Event re=awaitEvent(bobChat,"message.created",reaction);rows.add(row(re,bob.key.identityId,bobChat.decryptControl(re,bobOwn,alicePeer,bob.agreement)));assertEquals("❤️",DirectControlFold.fold(rows,bobConversation,bob.key.identityId,alice.key.identityId).get(rowId(baseEvent,alice.key.identityId)).reactionOf(bob.key.identityId));
                String edit=UUID.randomUUID().toString();ChatApi.PendingMessage pending=aliceChat.prepareControl(conversation,aliceOwn,bobPeer,DirectControl.edit(target,"متن جدید"),edit);ChatApi.SendReceipt receipt=aliceChat.send(pending);ChatApi.PendingMessage restored=ChatApi.PendingMessage.restore(new JSONObject(pending.toJson().toString()));assertEquals("SYSTEM",restored.type);assertEquals(receipt.messageId,aliceChat.send(restored).messageId);receipt.requireExactAccepted(restored,alice.session);
                ChatApi.Event received=awaitEvent(bobChat,"message.created",edit);assertEquals("SYSTEM",received.payload.getString("type"));assertFalse(received.payload.toString().contains("متن جدید"));assertThrows(SecurityException.class,()->bobChat.decryptText(received,bobOwn,alicePeer,bob.agreement));rows.add(row(received,alice.key.identityId,bobChat.decryptControl(received,bobOwn,alicePeer,bob.agreement)));assertEquals("متن جدید",DirectControlFold.fold(rows,bobConversation,bob.key.identityId,alice.key.identityId).get(rowId(baseEvent,alice.key.identityId)).editedText);
                String del=UUID.randomUUID().toString();aliceChat.send(aliceChat.prepareControl(conversation,aliceOwn,bobPeer,DirectControl.delete(target),del));ChatApi.Event de=awaitEvent(bobChat,"message.created",del);rows.add(row(de,alice.key.identityId,bobChat.decryptControl(de,bobOwn,alicePeer,bob.agreement)));assertTrue(DirectControlFold.fold(rows,bobConversation,bob.key.identityId,alice.key.identityId).get(rowId(baseEvent,alice.key.identityId)).deleted);
                bobChat.ackReceived(java.util.Arrays.asList(target,edit,del));bobChat.markRead(bobConversation,de.payload.getLong("serverOrder"));assertEquals("recipient-device",awaitEvent(aliceChat,"message.delivered",edit).payload.getString("deliveryEvidence"));awaitEvent(aliceChat,"message.read",del);

            }
        }finally{HttpsURLConnection.setDefaultSSLSocketFactory(original);}
    }
}
