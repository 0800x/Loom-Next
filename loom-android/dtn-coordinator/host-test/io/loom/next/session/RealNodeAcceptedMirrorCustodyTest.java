/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;
import io.loom.next.auth.*;
import io.loom.next.dtn.DtnWire;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.transport.NodeTransport;
import java.io.*;
import java.net.URI;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.*;
import javax.net.ssl.*;
import org.json.*;
import org.junit.Test;
import static org.junit.Assert.*;
/** Actual pinned disposable unmodified Node only. No production URL or production credential. */
public final class RealNodeAcceptedMirrorCustodyTest {
    private static final String ORIGIN="https://127.0.0.1:17483";
    private static final class Person {final byte[] identity=DeviceBundle.generateSecret(),sign=DeviceBundle.generateSecret(),agree=DeviceBundle.generateSecret();final AccountIdentity key=AccountIdentity.fromEntropy(identity);final AccountApi.Session session;Person(AccountApi api,String label)throws Exception{String name=label+UUID.randomUUID().toString().replace("-","").substring(0,12);AccountApi.Registration r=api.register(name,label,"disposable-legacy-"+UUID.randomUUID(),"CI device",key);assertNotNull(r.session);DeviceBundle bundle=DeviceBundle.create(identity,sign,agree,r.session.deviceId,"CI device",System.currentTimeMillis());session=api.refresh(r.session,api.publishInitialBundle(r.session,bundle,sign),sign);}LegacyDtnBridge.Pin pin(){return new LegacyDtnBridge.Pin(session.address,key.identityId,key.publicKey);}}
    private static ChatApi.Event await(ChatApi api,String client)throws Exception{long end=System.nanoTime()+15_000_000_000L;String cursor=null;do{ChatApi.SyncPage p=api.sync(cursor,200);for(ChatApi.Event e:p.events)if("message.created".equals(e.kind)&&client.equals(e.payload.optString("clientId")))return e;cursor=p.nextCursor;if(!p.hasMore)Thread.sleep(150);}while(System.nanoTime()<end);throw new AssertionError("No actual Node incoming event");}
    private static JSONObject direct(byte[] bytes,int expected)throws Exception{HttpsURLConnection connection=(HttpsURLConnection)new URI(ORIGIN+"/api/v1/messages/direct").toURL().openConnection();try{connection.setRequestMethod("POST");connection.setInstanceFollowRedirects(false);connection.setConnectTimeout(5000);connection.setReadTimeout(10000);connection.setDoOutput(true);connection.setRequestProperty("Content-Type","application/json");connection.setFixedLengthStreamingMode(bytes.length);try(OutputStream out=connection.getOutputStream()){out.write(bytes);}assertEquals(expected,connection.getResponseCode());try(InputStream in=expected<400?connection.getInputStream():connection.getErrorStream()){return new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));}}finally{connection.disconnect();}}
    @Test public void actualAcceptedMirrorPersistsAndNeverResetsTombstone()throws Exception{
        assertEquals("Only local staging origin allowed",ORIGIN,System.getenv("LOOM_TEST_NODE_URL"));KeyStore trust=KeyStore.getInstance("PKCS12");try(InputStream in=Files.newInputStream(Path.of(System.getenv("LOOM_TEST_NODE_TRUSTSTORE")))){trust.load(in,"changeit".toCharArray());}TrustManagerFactory tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());tm.init(trust);SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(null,tm.getTrustManagers(),null);SSLSocketFactory before=HttpsURLConnection.getDefaultSSLSocketFactory();HttpsURLConnection.setDefaultSSLSocketFactory(ssl.getSocketFactory());
        try{JSONObject raw=new JSONObject(NodeTransport.fetchDiscovery(ORIGIN));DiscoveryVerifier.Verified node=DiscoveryVerifier.verify(ORIGIN,raw.getString("endpoint"),raw.getString("protocol"),raw.getString("nodeId"),raw.getString("publicKey"),raw.getString("signature"));AccountApi api=new AccountApi(node,node.nodeId);Person a=new Person(api,"alice"),b=new Person(api,"bob");
            try(ChatApi ac=new ChatApi(node,node.nodeId,a.session,a.sign);ChatApi bc=new ChatApi(node,node.nodeId,b.session,b.sign)){
                ChatApi.Peer ao=ac.resolvePeer(a.session.address),bp=ac.resolvePeer(b.session.address),bo=bc.resolvePeer(b.session.address),ap=bc.resolvePeer(a.session.address);String conv=ac.openDirect(bp).id,client=UUID.randomUUID().toString(),text="سلام واقعی 🌿",nonce=UUID.randomUUID().toString();ChatApi.PendingMessage pending=ac.prepareText(conv,ao,bp,text,client,null);ChatApi.SendReceipt receipt=ac.send(pending);long now=System.currentTimeMillis();
                assertThrows(SecurityException.class,()->receipt.requireExactAccepted(ChatApi.PendingMessage.restore(conv,nonce,pending.ciphertext,null),a.session));assertThrows(SecurityException.class,()->receipt.requireExactAccepted(pending,b.session));
                ChatApi.PendingMessage other=ac.prepareText(conv,ao,bp,"different",client,null);assertThrows(SecurityException.class,()->receipt.requireExactAccepted(other,a.session));
                android.content.Context context=androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().getTargetContext();
                io.loom.next.dtn.DtnCustody.Scope scope=new io.loom.next.dtn.DtnCustody.Scope(a.session.nodeId,a.session.accountId,a.session.identityId,a.session.deviceId);
                String packetId;byte[] first;
                try(io.loom.next.dtn.DtnCustody custody=io.loom.next.dtn.DtnCustody.open(context,scope,scope::equals)){
                    DtnAcceptedMirrorCustody.Result created=DtnAcceptedMirrorCustody.persistAccepted(custody,ac,a.session,pending,receipt,a.pin(),b.pin(),now);
                    assertEquals(1,created.newlyStored);assertEquals(0,created.existing);
                    java.util.List<io.loom.next.dtn.DtnCustody.Packet> eligible=custody.eligible(now,8);assertEquals(1,eligible.size());
                    io.loom.next.dtn.DtnCustody.Packet item=eligible.get(0);assertEquals(client,item.messageId);assertEquals(4,item.copiesRemaining);packetId=item.packetId;first=item.exactSourceBytes();
                }
                try(io.loom.next.dtn.DtnCustody custody=io.loom.next.dtn.DtnCustody.open(context,scope,scope::equals)){
                    DtnAcceptedMirrorCustody.Result repeated=DtnAcceptedMirrorCustody.persistAccepted(custody,ac,a.session,pending,receipt,a.pin(),b.pin(),now);
                    assertEquals(0,repeated.newlyStored);assertEquals(1,repeated.existing);assertArrayEquals(first,custody.read(packetId).exactSourceBytes());assertEquals(4,custody.read(packetId).copiesRemaining);
                    custody.cancelLocal(packetId,now+1);
                    DtnAcceptedMirrorCustody.Result tombstone=DtnAcceptedMirrorCustody.persistAccepted(custody,ac,a.session,pending,receipt,a.pin(),b.pin(),now+1);
                    assertEquals(0,tombstone.newlyStored);assertEquals(1,tombstone.existing);assertEquals(io.loom.next.dtn.DtnCustody.State.CANCELLED_LOCAL,custody.read(packetId).state);assertTrue(custody.eligible(now+1,8).isEmpty());
                    ChatApi.Event online=await(bc,client);String localConv=online.payload.getString("conversationId");DtnWire.Outer outer=DtnWire.decodeOuter(first);
                    LegacyDtnBridge.VerifiedIncoming incoming=LegacyDtnBridge.verifyIncoming(first,packetId,outer.mailboxToken(),b.session,b.pin(),a.pin(),bo,ap,localConv,b.agree,now);
                    assertEquals(text,incoming.verifiedPlaintext());
                    assertThrows(SecurityException.class,()->DtnAcceptedMirrorCustody.persistAccepted(custody,ac,b.session,pending,receipt,a.pin(),b.pin(),now));
                }finally{java.util.Arrays.fill(first,(byte)0);}
            }
        }finally{HttpsURLConnection.setDefaultSSLSocketFactory(before);}
    }
    @Test public void actualEnrollmentLeaseAndExplicitConsent()throws Exception{
        assertEquals(ORIGIN,System.getenv("LOOM_TEST_NODE_URL"));KeyStore trust=KeyStore.getInstance("PKCS12");try(InputStream in=Files.newInputStream(Path.of(System.getenv("LOOM_TEST_NODE_TRUSTSTORE")))){trust.load(in,"changeit".toCharArray());}TrustManagerFactory tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());tm.init(trust);SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(null,tm.getTrustManagers(),null);SSLSocketFactory before=HttpsURLConnection.getDefaultSSLSocketFactory();HttpsURLConnection.setDefaultSSLSocketFactory(ssl.getSocketFactory());
        try{JSONObject raw=new JSONObject(NodeTransport.fetchDiscovery(ORIGIN));DiscoveryVerifier.Verified node=DiscoveryVerifier.verify(ORIGIN,raw.getString("endpoint"),raw.getString("protocol"),raw.getString("nodeId"),raw.getString("publicKey"),raw.getString("signature"));AccountApi api=new AccountApi(node,node.nodeId);
            android.content.Context context=androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().getTargetContext();
            String suffix=UUID.randomUUID().toString().replace("-","");AccountEnrollment enrollment=new AccountEnrollment(new KeystoreVault(context,"mirror-"+suffix,"DtnMirrorLease-test",65536),api);
            String user="mirror"+suffix.substring(0,12);enrollment.prepareRegistrationIdentity(user);char[] password=("local-test-"+UUID.randomUUID()).toCharArray();
            try{assertEquals(AccountEnrollment.State.ENROLLED,enrollment.registerDeferred(user,"Mirror",password,"CI Device").state);}finally{java.util.Arrays.fill(password,'\0');}
            Person b=new Person(api,"bob");
            try(AccountEnrollment.DeviceContext a=enrollment.openDeviceContext();ChatApi ac=new ChatApi(node,node.nodeId,a.session,a.signingSeed)){
                LegacyDtnBridge.Pin own=new LegacyDtnBridge.Pin(a.session.address,a.session.identityId,a.identityPublicKey);
                ChatApi.Peer ao=ac.resolvePeer(a.session.address),bp=ac.resolvePeer(b.session.address);ao.requirePin(own.identityId,own.publicKey);bp.requirePin(b.key.identityId,b.key.publicKey);
                String conv=ac.openDirect(bp).id;ChatApi.PendingMessage pending=ac.prepareText(conv,ao,bp,"Scoped receipt",UUID.randomUUID().toString(),null);ChatApi.SendReceipt receipt=ac.send(pending);long now=System.currentTimeMillis();
                assertThrows(SecurityException.class,()->DtnAcceptedMirrorCustody.stage(context,enrollment,false,ac,a.session,pending,receipt,own,b.pin(),now));
                assertEquals(1,DtnAcceptedMirrorCustody.stage(context,enrollment,true,ac,a.session,pending,receipt,own,b.pin(),now).newlyStored);
                assertEquals(1,DtnAcceptedMirrorCustody.stage(context,enrollment,true,ac,a.session,pending,receipt,own,b.pin(),now).existing);
                enrollment.prepareDeviceRecovery();
                assertThrows(Exception.class,()->DtnAcceptedMirrorCustody.stage(context,enrollment,true,ac,a.session,pending,receipt,own,b.pin(),now));
            }
        }finally{HttpsURLConnection.setDefaultSSLSocketFactory(before);}
    }

}
