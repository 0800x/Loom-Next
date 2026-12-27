package io.loom.next.session;

import io.loom.next.auth.AccountIdentity;
import io.loom.next.auth.DeviceBundle;
import io.loom.next.auth.MediaCipher;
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
public class RealNodeVideoIntegrationTest {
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

    @Test public void realRegularVideoRoundTrip() throws Exception {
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
                byte[] source;try(InputStream input=RealNodeVideoIntegrationTest.class.getResourceAsStream("loom-video-test.mp4")){assertNotNull(input);source=input.readAllBytes();}
                try(MediaCipher.Sealed sealed=MediaCipher.encrypt(source);FileAttachmentApi upload=new FileAttachmentApi(node,node.nodeId,alice.session,alice.signing);FileAttachmentApi download=new FileAttachmentApi(node,node.nodeId,bob.session,bob.signing)){
                    byte[] encrypted=sealed.ciphertext();try{
                        FileAttachmentApi.Receipt uploaded=upload.upload(conversation,encrypted,source.length);
                        String content=VerifiedFileAttachment.encodeVideo("ویدیو", "loom-video-test.mp4",uploaded.url,node.authority,sealed,128,96,1500);
                        String id=UUID.randomUUID().toString();ChatApi.PendingMessage pending=aliceChat.prepareText(conversation,aliceOwn,bobPeer,content,id,null);
                        ChatApi.SendReceipt send=aliceChat.send(pending);assertEquals(send.messageId,aliceChat.send(ChatApi.PendingMessage.restore(new JSONObject(pending.toJson().toString()))).messageId);
                        ChatApi.Event received=awaitEvent(bobChat,"message.created",id);assertFalse(received.payload.toString().contains(uploaded.url));assertFalse(received.payload.toString().contains("loom-video-test.mp4"));
                        String decoded=bobChat.decryptText(received,bobOwn,alicePeer,bob.agreement);assertEquals(content,decoded);
                        try(VerifiedFileAttachment video=VerifiedFileAttachment.parseMedia(decoded,node.authority)){
                            assertEquals(VerifiedFileAttachment.Kind.VIDEO,video.kind());assertEquals(128,video.width());assertEquals(96,video.height());assertEquals(1500,video.durationMillis());
                            byte[] actual=download.download(video);try{assertArrayEquals(encrypted,actual);byte[] clear=MediaCipher.decrypt(video,actual);try{assertArrayEquals(source,clear);}finally{Arrays.fill(clear,(byte)0);}}finally{Arrays.fill(actual,(byte)0);}
                        }
                    }finally{Arrays.fill(encrypted,(byte)0);}
                }finally{Arrays.fill(source,(byte)0);}
            }
        }finally{HttpsURLConnection.setDefaultSSLSocketFactory(original);}
    }
}
