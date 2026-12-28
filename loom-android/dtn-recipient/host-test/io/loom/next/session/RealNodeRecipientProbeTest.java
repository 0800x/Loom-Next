/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;
import android.content.Context;
import androidx.test.platform.app.InstrumentationRegistry;
import io.loom.next.auth.*;
import io.loom.next.dtn.*;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.transport.NodeTransport;
import java.io.*;
import java.nio.file.*;
import java.security.KeyStore;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.*;
import org.json.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Actual original staging Node and two authenticated nearby session endpoints;
 * desktop test-only AndroidKeyStore/AtomicFile adapters, no physical radio. */
public final class RealNodeRecipientProbeTest {
    private static final String ORIGIN="https://127.0.0.1:17483";
    private static final class Person {
        final byte[] identity=DeviceBundle.generateSecret(),sign=DeviceBundle.generateSecret(),agree=DeviceBundle.generateSecret();
        final AccountIdentity key=AccountIdentity.fromEntropy(identity);final AccountApi.Session session;
        Person(AccountApi api,String label)throws Exception{String name=label+UUID.randomUUID().toString().replace("-","").substring(0,12);AccountApi.Registration r=api.register(name,label,"disposable-probe-"+UUID.randomUUID(),"CI device",key);assertNotNull(r.session);DeviceBundle bundle=DeviceBundle.create(identity,sign,agree,r.session.deviceId,"CI device",System.currentTimeMillis());session=api.refresh(r.session,api.publishInitialBundle(r.session,bundle,sign),sign);}
        LegacyDtnBridge.Pin pin(){return new LegacyDtnBridge.Pin(session.address,key.identityId,key.publicKey);}
        DtnNearbySession.Signer signer(){return new DtnNearbySession.Signer(){public byte[] devicePublicKey(){return java.util.Base64.getDecoder().decode(AccountIdentity.fromEntropy(sign).publicKey);}public byte[] sign(byte[] data){return AccountIdentity.sign(sign,data);}};}
    }
    private static final class Time implements LegacyRecipientDeviceCache.TimeSource {long wall=System.currentTimeMillis(),mono=100000;public long wall(){return wall;}public long monotonic(){return mono;}}
    private static ChatApi.Event await(ChatApi api,String kind,String client)throws Exception{long end=System.nanoTime()+15_000_000_000L;String cursor=null;do{ChatApi.SyncPage p=api.sync(cursor,200);for(ChatApi.Event e:p.events)if(kind.equals(e.kind)&&client.equals(e.payload.optString("clientId")))return e;cursor=p.nextCursor;if(!p.hasMore)Thread.sleep(150);}while(System.nanoTime()<end);throw new AssertionError("No actual Node event");}
    private static boolean probe(DtnNearbySession a,DtnNearbySession b,byte[] exact,DtnNearbySession.RecipientCandidateAcceptor acceptor){
        byte[] before=exact.clone(),wire=a.sendRecipientProbe(exact);
        DtnNearbySession.Incoming result=b.receiveDuplex(wire,acceptor);
        assertArrayEquals(before,exact);assertFalse(a.recipientAuthorized());assertFalse(b.recipientAuthorized());
        return a.receiveRecipientProbeReply(result.protectedProbeResponse());
    }
    @Test public void actualVerifiedCandidateAdvisoryProbeWithCacheExpiryAndRevocation()throws Exception{
        assertEquals(ORIGIN,System.getenv("LOOM_TEST_NODE_URL"));KeyStore trust=KeyStore.getInstance("PKCS12");try(InputStream in=Files.newInputStream(Path.of(System.getenv("LOOM_TEST_NODE_TRUSTSTORE")))){trust.load(in,"changeit".toCharArray());}TrustManagerFactory tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());tm.init(trust);SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(null,tm.getTrustManagers(),null);SSLSocketFactory before=HttpsURLConnection.getDefaultSSLSocketFactory();HttpsURLConnection.setDefaultSSLSocketFactory(ssl.getSocketFactory());
        Context ctx=InstrumentationRegistry.getInstrumentation().getTargetContext();String ns="test-"+UUID.randomUUID().toString().replace("-","");String cs="test-"+UUID.randomUUID().toString().replace("-","");
        try{JSONObject raw=new JSONObject(NodeTransport.fetchDiscovery(ORIGIN));DiscoveryVerifier.Verified node=DiscoveryVerifier.verify(ORIGIN,raw.getString("endpoint"),raw.getString("protocol"),raw.getString("nodeId"),raw.getString("publicKey"),raw.getString("signature"));AccountApi api=new AccountApi(node,node.nodeId);Person a=new Person(api,"alice"),b=new Person(api,"bob");Time clock=new Time();AtomicBoolean current=new AtomicBoolean(true);
            try(ChatApi ac=new ChatApi(node,node.nodeId,a.session,a.sign);ChatApi bc=new ChatApi(node,node.nodeId,b.session,b.sign)){
                ChatApi.Peer ao=ac.resolvePeer(a.session.address),bp=ac.resolvePeer(b.session.address),bo=bc.resolvePeer(b.session.address);
                String conv=ac.openDirect(bp).id,client=UUID.randomUUID().toString(),text="پیام واقعی 🌿";ChatApi.PendingMessage pending=ac.prepareText(conv,ao,bp,text,client,null);ChatApi.SendReceipt receipt=ac.send(pending);long now=System.currentTimeMillis();ChatApi.Event online=await(bc,"message.created",client);String localConv=online.payload.getString("conversationId");
                EncryptedChatStore store=new EncryptedChatStore(new KeystoreVault(ctx,ns,"probe-direct",4*1024*1024),b.session);store.pin(a.session.address,a.key.identityId,a.key.publicKey,node.nodeId);store.conversation(localConv,a.session.address,"Alice");
                KeystoreVault vault=new KeystoreVault(ctx,cs,"probe-cache",LegacyRecipientDeviceCache.MAX_BYTES);LegacyRecipientDeviceCache cache=new LegacyRecipientDeviceCache(vault,b.session,store,current::get,clock);
                LegacyDtnBridge.Outbound item=LegacyDtnBridge.mirrorAccepted(ac,a.session,pending,receipt,a.pin(),b.pin(),now,k->null).get(0);
                byte[] outer=item.exactOuter();DtnWire.Outer exact=DtnWire.decodeOuter(outer);byte[] oneCopy=DtnWire.encodeOuter(new DtnWire.Outer(exact.packetId,exact.scope,exact.mailboxToken(),exact.expiresAtMillis,exact.priority,exact.initialHopLimit,exact.hopsUsed,1,exact.encryptedPayload()));
                VerifiedDevice local=bo.requireDevice(b.session.deviceId);
                try(DtnNearbySession.Initiator init=DtnNearbySession.initiate(a.signer(),false,now);DtnNearbySession.Response response=DtnNearbySession.respond(init.hello(),b.signer(),false,now);DtnNearbySession send=init.finish(response.hello(),now)){
                    DtnNearbySession receive=response.session;send.enableDuplex(true);receive.enableDuplex(false);
                    DtnNearbySession.RecipientCandidateAcceptor intake=packet->LegacyDtnRecipientCandidate.accept(packet,b.session,b.key.publicKey,local,b.agree,store,cache,current::get,now).advisoryPositive();
                    assertFalse(probe(send,receive,oneCopy,null));assertFalse(probe(send,receive,oneCopy,intake));assertEquals(0,store.legacyCandidateCount());
                    cache.observeFromHome(bc,a.session.address);assertTrue(probe(send,receive,oneCopy,intake));assertEquals(1,store.legacyCandidateCount());assertEquals(0,store.messages().size());assertTrue(store.pendingAcks().isEmpty());assertEquals(0,store.readOrder(localConv));assertEquals(1,DtnWire.decodeOuter(oneCopy).copiesRemaining);
                    assertTrue(probe(send,receive,oneCopy,intake));assertEquals(1,store.legacyCandidateCount());
                    LegacyCapsuleCodec.Draft attack=LegacyCapsuleCodec.seal(new LegacyCapsuleCodec.Capsule("untrusted-conversation",UUID.randomUUID().toString(),a.session.address,pending.ciphertext,null,receipt.createdAt),bp.requireDevice(b.session.deviceId),now,0);
                    assertFalse(probe(send,receive,attack.exactOuter(now),intake));assertEquals(1,store.legacyCandidateCount());
                    clock.wall-=1;assertFalse(probe(send,receive,oneCopy,intake));clock.wall+=1;cache.observeFromHome(bc,a.session.address);
                    clock.wall+=LegacyRecipientDeviceCache.MAX_AGE_MS+1;clock.mono+=LegacyRecipientDeviceCache.MAX_AGE_MS+1;assertFalse(probe(send,receive,oneCopy,intake));cache.observeFromHome(bc,a.session.address);
                    current.set(false);assertFalse(probe(send,receive,oneCopy,intake));current.set(true);
                    // Only genuine HTTP event supplies canonical row, server ID and order.
                    ChatApi.Peer ap=bc.resolvePeer(a.session.address);String verified=bc.decryptText(online,bo,ap,b.agree);DirectMessageCodec.Header head=DirectMessageCodec.inspect(online.payload.getString("ciphertext"));store.stage("cursor-probe",Collections.singletonList(new JSONObject().put("eventId",online.eventId).put("kind",online.kind).put("order",online.order).put("payload",online.payload)));
                    assertTrue(store.receive(online.eventId,localConv,head.senderIdentityId,online.payload.getString("clientId"),online.payload.getString("id"),online.payload.getString("ciphertext"),head.signature,verified,false,online.payload.getLong("serverOrder"),LegacyCapsuleCodec.parseTime(online.payload.getString("createdAt")),head.replyToMessageId));
                    assertEquals(0,store.legacyCandidateCount());assertEquals(1,store.messages().size());assertTrue(probe(send,receive,oneCopy,intake));assertEquals(Collections.singletonList(client),store.pendingAcks());
                    LegacyRecipientDeviceCache replacement=new LegacyRecipientDeviceCache(vault,b.session,store,current::get,clock);
                    assertNull(replacement.require(a.session.address,a.key.identityId,a.key.publicKey,node.nodeId,a.session.deviceId));
                    assertFalse(probe(send,receive,oneCopy,intake));replacement.observeFromHome(bc,a.session.address);
                    assertNotNull(replacement.require(a.session.address,a.key.identityId,a.key.publicKey,node.nodeId,a.session.deviceId));
                    ac.revokeCurrentDevice();replacement.observeFromHome(bc,a.session.address);assertNull(replacement.require(a.session.address,a.key.identityId,a.key.publicKey,node.nodeId,a.session.deviceId));
                    assertFalse(probe(send,receive,oneCopy,packet->LegacyDtnRecipientCandidate.accept(packet,b.session,b.key.publicKey,local,b.agree,store,replacement,current::get,now).advisoryPositive()));
                    assertEquals(0,receive.receiveDuplex(send.sendDuplexTurn(0)).turnBudget);assertEquals(1,DtnWire.decodeOuter(oneCopy).copiesRemaining);
                }
            }
        }finally{HttpsURLConnection.setDefaultSSLSocketFactory(before);KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);ks.deleteEntry("loom.next."+ns+".vault.v1");ks.deleteEntry("loom.next."+cs+".vault.v1");File[] fs=ctx.getNoBackupFilesDir().listFiles();if(fs!=null)for(File f:fs)if(f.getName().startsWith("loom-"+ns+"-v1.enc")||f.getName().startsWith("loom-"+cs+"-v1.enc"))f.delete();}
        System.out.println("\nACTUAL_RECIPIENT_PROBE_CANDIDATE_ADVISORY_ONLY_PASS");
    }
}
