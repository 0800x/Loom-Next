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
public class RealNodeIntegrationTest {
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

    /** Actual same-Node routing rewrites only the msg_/rmsg_ prefix.
     * Both directions preserve the source-side signed replyId in transport
     * and in encrypted content. Retry is byte-identical and idempotent. */
    private static void replyRoundTrip(Person alice,Person bob,ChatApi aliceChat,ChatApi bobChat,
            ChatApi.Peer aliceOwn,ChatApi.Peer bobPeer,ChatApi.Peer bobOwn,ChatApi.Peer alicePeer,
            String aliceConversation,String originalClient,String originalText,ChatApi.SendReceipt originalReceipt,ChatApi.Event originalIncoming)throws Exception{
        String bobConversation=originalIncoming.payload.getString("conversationId"),bobTargetId=originalIncoming.payload.getString("id");
        assertEquals(LoomReplyBinding.alias(originalReceipt.messageId),bobTargetId);
        String replyClient=UUID.randomUUID().toString();
        String replyDoc=LoomContentProjection.encodeReply("پاسخ واقعی 🌱",originalClient,originalText,alice.session.address);
        ChatApi.PendingMessage reply=bobChat.prepareText(bobConversation,bobOwn,alicePeer,replyDoc,replyClient,bobTargetId);
        ChatApi.SendReceipt bobReceipt=bobChat.send(reply);
        ChatApi.PendingMessage restored=ChatApi.PendingMessage.restore(new JSONObject(reply.toJson().toString()));
        assertEquals(bobTargetId,restored.replyToMessageId);assertEquals(reply.ciphertext,restored.ciphertext);
        assertEquals(bobReceipt.messageId,bobChat.send(restored).messageId);
        ChatApi.Event aliceIncoming=awaitEvent(aliceChat,"message.created",replyClient);
        assertEquals(aliceConversation,aliceIncoming.payload.getString("conversationId"));
        assertEquals(LoomReplyBinding.alias(bobReceipt.messageId),aliceIncoming.payload.getString("id"));
        assertEquals(bobTargetId,aliceIncoming.payload.getString("replyToMessageId"));
        assertEquals(originalReceipt.messageId,LoomReplyBinding.alias(aliceIncoming.payload.getString("replyToMessageId")));
        assertFalse(aliceIncoming.payload.toString().contains(originalText));
        assertEquals(replyDoc,aliceChat.decryptText(aliceIncoming,aliceOwn,bobPeer,alice.agreement));
        assertTrue(LoomContentProjection.replyMatches(replyDoc,originalClient,alice.session.address));
        assertFalse(LoomContentProjection.replyMatches(replyDoc,"another-client",alice.session.address));
        JSONObject tampered=new JSONObject(aliceIncoming.payload.toString()).put("replyToMessageId",bobReceipt.messageId);
        ChatApi.Event invalid=ChatApi.Event.restore(aliceIncoming.kind,tampered,aliceIncoming.order,aliceIncoming.eventId);
        assertThrows(SecurityException.class,()->aliceChat.decryptText(invalid,aliceOwn,bobPeer,alice.agreement));

        // Reply to the reply in the opposite direction, using Alice's rmsg
        // identifier. Bob resolves its exact msg counterpart.
        String backClient=UUID.randomUUID().toString();
        String aliceTarget=aliceIncoming.payload.getString("id");
        String backDoc=LoomContentProjection.encodeReply("second reply",replyClient,"پاسخ واقعی 🌱",bob.session.address);
        ChatApi.PendingMessage back=aliceChat.prepareText(aliceConversation,aliceOwn,bobPeer,backDoc,backClient,aliceTarget);
        aliceChat.send(back);
        ChatApi.Event bobIncoming=awaitEvent(bobChat,"message.created",backClient);
        assertEquals(bobConversation,bobIncoming.payload.getString("conversationId"));
        assertEquals(aliceTarget,bobIncoming.payload.getString("replyToMessageId"));
        assertEquals(bobReceipt.messageId,LoomReplyBinding.alias(bobIncoming.payload.getString("replyToMessageId")));
        assertEquals(backDoc,bobChat.decryptText(bobIncoming,bobOwn,alicePeer,bob.agreement));
    }

    /** The same actual production binary transport on the real Node used by direct text. */
    private static void fileRoundTrip(DiscoveryVerifier.Verified node,Person alice,Person bob,
            ChatApi aliceChat,ChatApi bobChat,ChatApi.Peer aliceOwn,ChatApi.Peer bobPeer,
            ChatApi.Peer bobOwn,ChatApi.Peer alicePeer,String conversation)throws Exception{
        // Deliberately larger than the Node JSON message/request cap: only the
        // small content-v1 manifest is encrypted into the direct text envelope.
        byte[] source=new byte[2*1024*1024+71];
        new SecureRandom().nextBytes(source);
        String filename="پرونده-آزمایشی.bin",caption="فایل رمزگذاری‌شده";
        try(MediaCipher.Sealed sealed=MediaCipher.encrypt(source);
            FileAttachmentApi upload=new FileAttachmentApi(node,node.nodeId,alice.session,alice.signing);
            FileAttachmentApi download=new FileAttachmentApi(node,node.nodeId,bob.session,bob.signing)) {
            assertTrue(upload.maxMediaBytes()>=source.length);
            byte[] encrypted=sealed.ciphertext();
            assertEquals(source.length+MediaCipher.OVERHEAD_BYTES,encrypted.length);
            try{
                assertThrows(IllegalArgumentException.class,()->upload.upload(conversation,encrypted,source.length-1));
                try(FileAttachmentApi wrongSigner=new FileAttachmentApi(node,node.nodeId,alice.session,DeviceBundle.generateSecret())){
                    assertThrows(IOException.class,()->wrongSigner.upload(conversation,encrypted,source.length));
                }
                FileAttachmentApi.Receipt receipt=upload.upload(conversation,encrypted,source.length);
                assertTrue(receipt.attachmentId.matches("att_[a-f0-9]{64}"));
                assertTrue(receipt.sha256.matches("[a-f0-9]{64}"));
                assertEquals(encrypted.length,receipt.sizeBytes);
                assertEquals("application/octet-stream",receipt.contentType);

                String content=VerifiedFileAttachment.encode(caption,filename,receipt.url,node.authority,sealed);
                String id=UUID.randomUUID().toString();
                ChatApi.PendingMessage pending=aliceChat.prepareText(conversation,aliceOwn,bobPeer,content,id,null);
                ChatApi.SendReceipt sent=aliceChat.send(pending);
                assertEquals(sent.messageId,aliceChat.send(ChatApi.PendingMessage.restore(new JSONObject(pending.toJson().toString()))).messageId);
                ChatApi.Event event=awaitEvent(bobChat,"message.created",id);
                // The raw Node event never exposes the URL, filename, caption or key.
                String raw=event.payload.toString();
                assertFalse(raw.contains(receipt.url));assertFalse(raw.contains(filename));assertFalse(raw.contains(caption));
                assertFalse(raw.contains("attachment"));assertFalse(raw.contains("loom.content.v1"));
                String decoded=bobChat.decryptText(event,bobOwn,alicePeer,bob.agreement);
                assertEquals(content,decoded);
                try(VerifiedFileAttachment descriptor=VerifiedFileAttachment.parse(decoded,node.authority)){
                    assertEquals(filename,descriptor.name());assertEquals(caption,descriptor.caption());
                    byte[] received=download.download(descriptor);
                    try{
                        assertArrayEquals(encrypted,received);
                        byte[] clear=MediaCipher.decrypt(descriptor,received);
                        try{assertArrayEquals(source,clear);}finally{Arrays.fill(clear,(byte)0);}
                        received[received.length-1]^=1;
                        assertThrows(SecurityException.class,()->MediaCipher.decrypt(descriptor,received));
                    }finally{Arrays.fill(received,(byte)0);}
                }
                String goodPath="/api/v1/attachments/"+receipt.attachmentId;
                for(String hostile:new String[]{
                    "http://127.0.0.1:17483"+goodPath,
                    "https://127.0.0.1:17484"+goodPath,
                    "https://attacker@127.0.0.1:17483"+goodPath,
                    ORIGIN+goodPath+"?leak=1",
                    ORIGIN+goodPath+"#fragment",
                    ORIGIN+"/api/v1/attachments/%2e%2e/"+receipt.attachmentId
                }) assertThrows(SecurityException.class,()->download.validateCapability(URI.create(hostile)));
                String nonexistent=VerifiedFileAttachment.encode(caption,filename,
                    ORIGIN+"/api/v1/attachments/att_"+"0".repeat(64),node.authority,sealed);
                try(VerifiedFileAttachment missing=VerifiedFileAttachment.parse(nonexistent,node.authority)){
                    assertEquals(404,assertThrows(FileAttachmentApi.HttpError.class,()->download.download(missing)).status);
                }
                bobChat.ackReceived(List.of(id));awaitEvent(aliceChat,"message.delivered",id);
                bobChat.markRead(event.payload.getString("conversationId"),event.payload.getLong("serverOrder"));
                awaitEvent(aliceChat,"message.read",id);
            }finally{Arrays.fill(encrypted,(byte)0);}
        }finally{Arrays.fill(source,(byte)0);}
    }

    private static void photoRoundTrip(DiscoveryVerifier.Verified node,Person alice,Person bob,
            ChatApi aliceChat,ChatApi bobChat,ChatApi.Peer aliceOwn,ChatApi.Peer bobPeer,
            ChatApi.Peer bobOwn,ChatApi.Peer alicePeer,String conversation)throws Exception{
        byte[] source=java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");
        try(MediaCipher.Sealed sealed=MediaCipher.encrypt(source);
                FileAttachmentApi upload=new FileAttachmentApi(node,node.nodeId,alice.session,alice.signing);
                FileAttachmentApi download=new FileAttachmentApi(node,node.nodeId,bob.session,bob.signing)){
            byte[] encrypted=sealed.ciphertext();
            try{
                FileAttachmentApi.Receipt receipt=upload.upload(conversation,encrypted,source.length);
                String content=VerifiedFileAttachment.encodePhoto("عکس واقعی",receipt.url,node.authority,sealed,"image/png",1,1);
                String id=UUID.randomUUID().toString();
                ChatApi.PendingMessage pending=aliceChat.prepareText(conversation,aliceOwn,bobPeer,content,id,null);
                ChatApi.SendReceipt send=aliceChat.send(pending);
                assertEquals(send.messageId,aliceChat.send(ChatApi.PendingMessage.restore(new JSONObject(pending.toJson().toString()))).messageId);
                ChatApi.Event received=awaitEvent(bobChat,"message.created",id);
                assertFalse(received.payload.toString().contains(receipt.url));
                assertFalse(received.payload.toString().contains("image/png"));
                String decoded=bobChat.decryptText(received,bobOwn,alicePeer,bob.agreement);
                assertEquals(content,decoded);assertThrows(SecurityException.class,()->VerifiedFileAttachment.parse(decoded,node.authority));
                try(VerifiedFileAttachment photo=VerifiedFileAttachment.parseMedia(decoded,node.authority)){
                    assertEquals(VerifiedFileAttachment.Kind.PHOTO,photo.kind());assertEquals("image/png",photo.mime());
                    assertEquals(1,photo.width());assertEquals(1,photo.height());
                    byte[] actual=download.download(photo);
                    try{assertArrayEquals(encrypted,actual);byte[] clear=MediaCipher.decrypt(photo,actual);try{assertArrayEquals(source,clear);}finally{Arrays.fill(clear,(byte)0);}}
                    finally{Arrays.fill(actual,(byte)0);}
                }
            }finally{Arrays.fill(encrypted,(byte)0);}
        }finally{Arrays.fill(source,(byte)0);}
    }

    private static void voiceRoundTrip(DiscoveryVerifier.Verified node,Person alice,Person bob,
            ChatApi aliceChat,ChatApi bobChat,ChatApi.Peer aliceOwn,ChatApi.Peer bobPeer,
            ChatApi.Peer bobOwn,ChatApi.Peer alicePeer,String conversation)throws Exception{
        byte[] source;try(InputStream input=RealNodeIntegrationTest.class.getResourceAsStream("loom-voice-test.m4a")){assertNotNull(input);source=input.readAllBytes();}
        double[] peaks={0,0.31,1,0.000002};
        try(MediaCipher.Sealed sealed=MediaCipher.encrypt(source);FileAttachmentApi upload=new FileAttachmentApi(node,node.nodeId,alice.session,alice.signing);FileAttachmentApi download=new FileAttachmentApi(node,node.nodeId,bob.session,bob.signing)){
            byte[] encrypted=sealed.ciphertext();try{
                FileAttachmentApi.Receipt receipt=upload.upload(conversation,encrypted,source.length);
                String content=VerifiedFileAttachment.encodeVoice("صدای واقعی", "voice.m4a",receipt.url,node.authority,sealed,1200,peaks);
                String id=UUID.randomUUID().toString();ChatApi.PendingMessage pending=aliceChat.prepareText(conversation,aliceOwn,bobPeer,content,id,null);
                ChatApi.SendReceipt send=aliceChat.send(pending);assertEquals(send.messageId,aliceChat.send(ChatApi.PendingMessage.restore(new JSONObject(pending.toJson().toString()))).messageId);
                ChatApi.Event received=awaitEvent(bobChat,"message.created",id);assertFalse(received.payload.toString().contains(receipt.url));assertFalse(received.payload.toString().contains("voice.m4a"));
                String decoded=bobChat.decryptText(received,bobOwn,alicePeer,bob.agreement);assertEquals(content,decoded);
                try(VerifiedFileAttachment voice=VerifiedFileAttachment.parseMedia(decoded,node.authority)){
                    assertEquals(VerifiedFileAttachment.Kind.VOICE,voice.kind());assertEquals(1200,voice.durationMillis());assertArrayEquals(peaks,voice.waveform(),0);
                    byte[] actual=download.download(voice);try{assertArrayEquals(encrypted,actual);byte[] clear=MediaCipher.decrypt(voice,actual);try{assertArrayEquals(source,clear);}finally{Arrays.fill(clear,(byte)0);}}finally{Arrays.fill(actual,(byte)0);}
                }
            }finally{Arrays.fill(encrypted,(byte)0);}
        }finally{Arrays.fill(source,(byte)0);}
    }

    private static void musicRoundTrip(DiscoveryVerifier.Verified node,Person alice,Person bob,
            ChatApi aliceChat,ChatApi bobChat,ChatApi.Peer aliceOwn,ChatApi.Peer bobPeer,
            ChatApi.Peer bobOwn,ChatApi.Peer alicePeer,String conversation,String fixture)throws Exception{
        byte[] source;try(InputStream input=RealNodeIntegrationTest.class.getResourceAsStream(fixture)){assertNotNull(input);source=input.readAllBytes();}
        double[] peaks={};
        try(MediaCipher.Sealed sealed=MediaCipher.encrypt(source);FileAttachmentApi upload=new FileAttachmentApi(node,node.nodeId,alice.session,alice.signing);FileAttachmentApi download=new FileAttachmentApi(node,node.nodeId,bob.session,bob.signing)){
            byte[] encrypted=sealed.ciphertext();try{
                FileAttachmentApi.Receipt receipt=upload.upload(conversation,encrypted,source.length);
                String content=VerifiedFileAttachment.encodeMusic("آهنگ آزمایشی", fixture,receipt.url,node.authority,sealed,1500,peaks);
                String id=UUID.randomUUID().toString();ChatApi.PendingMessage pending=aliceChat.prepareText(conversation,aliceOwn,bobPeer,content,id,null);
                ChatApi.SendReceipt send=aliceChat.send(pending);assertEquals(send.messageId,aliceChat.send(ChatApi.PendingMessage.restore(new JSONObject(pending.toJson().toString()))).messageId);
                ChatApi.Event received=awaitEvent(bobChat,"message.created",id);assertFalse(received.payload.toString().contains(receipt.url));assertFalse(received.payload.toString().contains(fixture));
                String decoded=bobChat.decryptText(received,bobOwn,alicePeer,bob.agreement);assertEquals(content,decoded);
                try(VerifiedFileAttachment voice=VerifiedFileAttachment.parseMedia(decoded,node.authority)){
                    assertEquals(VerifiedFileAttachment.Kind.MUSIC,voice.kind());assertEquals(1500,voice.durationMillis());assertArrayEquals(peaks,voice.waveform(),0);
                    byte[] actual=download.download(voice);try{assertArrayEquals(encrypted,actual);byte[] clear=MediaCipher.decrypt(voice,actual);try{assertArrayEquals(source,clear);}finally{Arrays.fill(clear,(byte)0);}}finally{Arrays.fill(actual,(byte)0);}
                }
            }finally{Arrays.fill(encrypted,(byte)0);}
        }finally{Arrays.fill(source,(byte)0);}
    }

    /** Actual signed own-profile traffic against the isolated original server.
     * Raw request seam below is test-only setup of an existing avatar; the public
     * production API intentionally does not expose arbitrary image upload. */
    private static void ownProfileRoundTrip(DiscoveryVerifier.Verified node,Person alice,Person bob,
            ChatApi aliceChat,ChatApi bobChat)throws Exception{
        VerifiedDevice aliceLocal=aliceChat.resolvePeer(alice.session.address).requireDevice(alice.session.deviceId);
        VerifiedDevice bobLocal=bobChat.resolvePeer(bob.session.address).requireDevice(bob.session.deviceId);
        assertThrows(SecurityException.class,()->new ProfileApi(node,node.nodeId,alice.session,alice.key.publicKey,bobLocal,alice.signing));
        assertThrows(SecurityException.class,()->new ProfileApi(node,node.nodeId,alice.session,alice.key.publicKey,aliceLocal,bob.signing));
        try(ProfileApi a=new ProfileApi(node,node.nodeId,alice.session,alice.key.publicKey,aliceLocal,alice.signing);
            ProfileApi b=new ProfileApi(node,node.nodeId,bob.session,bob.key.publicKey,bobLocal,bob.signing)){
            ProfileApi.Snapshot initial=a.read(),bobBefore=b.read();
            assertEquals(alice.session.address,initial.address);assertEquals("alice",initial.displayName);
            assertNull(initial.revision);assertFalse(initial.hasAvatar);assertEquals(0,initial.avatarColor);
            assertThrows(SecurityException.class,()->a.updateDisplayName(bobBefore,"not allowed"));
            assertThrows(IllegalArgumentException.class,()->a.updateDisplayName(initial,"bad\u0000name"));
            ProfileApi.Snapshot first=a.updateDisplayName(initial,"امیر‌حسین 🌱");
            assertEquals("امیر‌حسین 🌱",first.displayName);assertNotNull(first.revision);
            assertEquals(first.displayName,bobChat.resolvePeer(alice.session.address).displayName);
            assertEquals(first.revision,a.updateDisplayName(first,first.displayName).revision);
            assertThrows(ProfileApi.StaleProfileException.class,()->a.updateDisplayName(initial,"stale edit"));
            assertEquals(first.revision,a.read().revision);

            String exact=ProfileApiValidationTest.png(256,256,0,"sBIT");
            assertTrue(exact.length()>256*1024);
            JSONObject avatar=ProfileApiValidationTest.avatar(exact,4);
            aliceChat.requestOwnProfile(new JSONObject().put("displayName","Existing avatar").put("avatar",avatar));
            ProfileApi.Snapshot existing=a.read();
            assertTrue(existing.hasAvatar);assertEquals(4,existing.avatarColor);
            ProfileApi.Snapshot renamed=a.updateDisplayName(existing,"New public name");
            assertTrue(renamed.hasAvatar);assertEquals(4,renamed.avatarColor);
            assertNotEquals(existing.revision,renamed.revision);
            assertEquals(exact,aliceChat.requestOwnProfile(null).getJSONObject("avatar").getString("png"));
            assertEquals(renamed.displayName,bobChat.resolvePeer(alice.session.address).displayName);
            assertEquals(bobBefore.revision,b.read().revision);assertEquals(bobBefore.displayName,b.read().displayName);
        }
    }

    @Test public void signedEnrollmentRefreshAndEncryptedRoundTrip() throws Exception {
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
                ownProfileRoundTrip(node,alice,bob,aliceChat,bobChat);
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
                String plaintext="سلام از تست واقعی 🌱 "+UUID.randomUUID();
                String clientId=UUID.randomUUID().toString();
                ChatApi.PendingMessage outgoing=aliceChat.prepareText(conversation,aliceOwn,bobPeer,plaintext,clientId,null);
                assertFalse(outgoing.ciphertext.contains(plaintext));
                ChatApi.SendReceipt receipt=aliceChat.send(outgoing);
                assertEquals("durably_queued",receipt.routing);
                ChatApi.PendingMessage restored=ChatApi.PendingMessage.restore(new JSONObject(outgoing.toJson().toString()));
                assertEquals(ChatApi.deviceSet(aliceOwn,bobPeer),restored.deviceSet);
                assertEquals(receipt.messageId,aliceChat.send(restored).messageId);
                ChatApi.Event incoming=awaitEvent(bobChat,"message.created",clientId);
                assertFalse(conversation.equals(incoming.payload.getString("conversationId")));
                assertEquals(alice.session.address,incoming.payload.getString("senderAddress"));
                assertEquals(outgoing.ciphertext,incoming.payload.getString("ciphertext"));
                ChatApi.Event recovered=ChatApi.Event.restore(incoming.kind,incoming.payload,incoming.order,incoming.eventId);
                assertEquals(plaintext,bobChat.decryptText(recovered,bobOwn,alicePeer,bob.agreement));
                assertThrows(SecurityException.class,()->bobChat.decryptText(recovered,bobOwn,alicePeer,alice.agreement));
                bobChat.ackReceived(List.of(clientId));
                assertEquals("recipient-device",awaitEvent(aliceChat,"message.delivered",clientId).payload.getString("deliveryEvidence"));
                bobChat.markRead(incoming.payload.getString("conversationId"),incoming.payload.getLong("serverOrder"));
                awaitEvent(aliceChat,"message.read",clientId);
                replyRoundTrip(alice,bob,aliceChat,bobChat,aliceOwn,bobPeer,bobOwn,alicePeer,conversation,clientId,plaintext,receipt,incoming);
                fileRoundTrip(node,alice,bob,aliceChat,bobChat,aliceOwn,bobPeer,bobOwn,alicePeer,conversation);
                photoRoundTrip(node,alice,bob,aliceChat,bobChat,aliceOwn,bobPeer,bobOwn,alicePeer,conversation);
                voiceRoundTrip(node,alice,bob,aliceChat,bobChat,aliceOwn,bobPeer,bobOwn,alicePeer,conversation);
                musicRoundTrip(node,alice,bob,aliceChat,bobChat,aliceOwn,bobPeer,bobOwn,alicePeer,conversation,"loom-music-test.mp3");
                musicRoundTrip(node,alice,bob,aliceChat,bobChat,aliceOwn,bobPeer,bobOwn,alicePeer,conversation,"loom-music-test.m4a");
                bobChat.revokeCurrentDevice();
                assertEquals(0,aliceChat.resolvePeer(bob.session.address).devices.size());
                assertNotEquals(restored.deviceSet,ChatApi.deviceSet(aliceOwn,aliceChat.resolvePeer(bob.session.address)));
                assertThrows(IllegalStateException.class,()->bobChat.sync(null,20));
            }
        } finally { HttpsURLConnection.setDefaultSSLSocketFactory(original); }
    }
}
