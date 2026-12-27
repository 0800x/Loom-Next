package io.loom.next.session;

import io.loom.next.auth.AccountIdentity;
import io.loom.next.auth.DeviceBundle;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.UUID;
import static org.junit.Assert.*;

/** Actual signalling only on original disposable Node. SDP and ICE strings
 * are synthetic protocol fixtures; no WebRTC, capture, TURN or call media. */
public class RealNodeDirectCallSignalTest {
    private static final String ORIGIN="https://127.0.0.1:17483";
    private static final String PASSWORD="local-disposable-call-"+UUID.randomUUID();
    private static final String OFFER="v=0\r\no=- 1 1 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\na=fingerprint:sha-256 AA:BB\r\n";
    private static final String ANSWER="v=0\r\no=- 2 2 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\na=fingerprint:sha-256 CC:DD\r\n";
    private static class Person{
        final byte[] entropy=DeviceBundle.generateSecret(),sign=DeviceBundle.generateSecret(),agree=DeviceBundle.generateSecret();
        final AccountIdentity key=AccountIdentity.fromEntropy(entropy);
        final AccountApi.Session session;
        Person(AccountApi api,String label)throws Exception{
            String username=label+UUID.randomUUID().toString().replace("-","").substring(0,12);
            AccountApi.Registration r=api.register(username,label,PASSWORD,"Call CI",key);assertNotNull(r.session);
            DeviceBundle bundle=DeviceBundle.create(entropy,sign,agree,r.session.deviceId,"Call CI",System.currentTimeMillis());
            AccountApi.PublishedDevice enrolled=api.publishInitialBundle(r.session,bundle,sign);session=api.refresh(r.session,enrolled,sign);
        }
    }
    private static DirectCallSignalApi.Incoming await(DirectCallSignalApi.Socket socket,DirectCallSignalApi.Kind expected)throws Exception{
        long deadline=System.nanoTime()+10_000_000_000L;
        while(System.nanoTime()<deadline){DirectCallSignalApi.Frame frame=socket.poll(500);
            if(frame==null)continue;if(frame.rejected!=null)throw new AssertionError("Node rejected call fixture: "+frame.rejected.code);
            if(frame.signal.kind==expected)return frame.signal;}
        throw new AssertionError("Missing signal "+expected);
    }
    private static void waitPending(DirectCallSignalApi api,String callId)throws Exception{
        for(int i=0;i<30;i++){if(api.pendingCalls().stream().anyMatch(x->callId.equals(x.callId)))return;Thread.sleep(150);}
        throw new AssertionError("No actual pending call");
    }
    @Test public void actualSignedWebSocketRouteAndPendingRecovery()throws Exception{
        assertEquals(ORIGIN,System.getenv("LOOM_TEST_NODE_URL"));
        KeyStore trust=KeyStore.getInstance("PKCS12");
        try(InputStream in=Files.newInputStream(Path.of(System.getenv("LOOM_TEST_NODE_TRUSTSTORE")))){trust.load(in,"changeit".toCharArray());}
        TrustManagerFactory managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());managers.init(trust);
        SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(null,managers.getTrustManagers(),null);
        SSLContext previous=SSLContext.getDefault();SSLSocketFactory previousHttps=HttpsURLConnection.getDefaultSSLSocketFactory();
        // Deliberately separate TLS defaults: the original Node CA is installed
        // only in the HTTPS factory, as Android instrumentation may have a
        // different generic SSLSocketFactory cached by the runtime. WSS must
        // use the same verified HTTPS trust rather than the generic default.
        SSLContext ordinary=SSLContext.getInstance("TLS");ordinary.init(null,null,null);
        SSLContext.setDefault(ordinary);HttpsURLConnection.setDefaultSSLSocketFactory(ssl.getSocketFactory());
        try{
            JSONObject raw=new JSONObject(NodeTransport.fetchDiscovery(ORIGIN));
            DiscoveryVerifier.Verified node=DiscoveryVerifier.verify(ORIGIN,raw.getString("endpoint"),raw.getString("protocol"),
                raw.getString("nodeId"),raw.getString("publicKey"),raw.getString("signature"));
            // A real unsigned/uncredentialed WebSocket upgrade is denied by the
            // original Node; no test-only authentication bypass.
            org.java_websocket.client.WebSocketClient unauth=new org.java_websocket.client.WebSocketClient(java.net.URI.create("wss://127.0.0.1:17483/realtime/v1")){
                public void onOpen(org.java_websocket.handshake.ServerHandshake h){}
                public void onMessage(String m){}
                public void onClose(int c,String r,boolean remote){}
                public void onError(Exception e){}
            };
            unauth.setSocketFactory(HttpsURLConnection.getDefaultSSLSocketFactory());unauth.setDaemon(true);
            try{assertFalse(unauth.connectBlocking(5,java.util.concurrent.TimeUnit.SECONDS));}
            finally{unauth.closeConnection(1000,"closed");}
            AccountApi accounts=new AccountApi(node,node.nodeId);Person alice=new Person(accounts,"callalice"),bob=new Person(accounts,"callbob");
            try(ChatApi aChat=new ChatApi(node,node.nodeId,alice.session,alice.sign);ChatApi bChat=new ChatApi(node,node.nodeId,bob.session,bob.sign)){
                ChatApi.Peer aOwn=aChat.resolvePeer(alice.session.address),bOwn=bChat.resolvePeer(bob.session.address),
                     bPeer=aChat.resolvePeer(bob.session.address),aPeer=bChat.resolvePeer(alice.session.address);
                aOwn.requirePin(alice.key.identityId,alice.key.publicKey);bOwn.requirePin(bob.key.identityId,bob.key.publicKey);
                bPeer.requirePin(bob.key.identityId,bob.key.publicKey);aPeer.requirePin(alice.key.identityId,alice.key.publicKey);
                VerifiedDevice aDevice=aOwn.requireDevice(alice.session.deviceId),bDevice=bOwn.requireDevice(bob.session.deviceId);
                assertThrows(SecurityException.class,()->new DirectCallSignalApi(node,node.nodeId,alice.session,bDevice,alice.sign));
                try(DirectCallSignalApi a=new DirectCallSignalApi(node,node.nodeId,alice.session,aDevice,alice.sign);
                    DirectCallSignalApi b=new DirectCallSignalApi(node,node.nodeId,bob.session,bDevice,bob.sign)){
                    DirectCallSignalApi.RtcConfiguration rtc=a.rtcConfiguration();
                    assertEquals(2,rtc.iceServers.size());assertNull(rtc.iceServers.get(0).credential);assertNotNull(rtc.iceServers.get(1).credential);
                    assertTrue(rtc.iceServers.get(1).username.endsWith(":"+alice.session.identityId+":"+alice.session.deviceId));
                    assertTrue(rtc.expiresAtMillis>System.currentTimeMillis());
                    String conversation=aChat.openDirect(bPeer).id;
                    assertThrows(SecurityException.class,()->a.bind(conversation,bPeer,alice.key.identityId,alice.key.publicKey));
                    DirectCallSignalApi.Binding aBind=a.bind(conversation,bPeer,bob.key.identityId,bob.key.publicKey);
                    String callId=DirectCallSignalApi.newCallId();
                    // Bob is deliberately disconnected; Node must retain real pending offer.
                    try(DirectCallSignalApi.Socket aSocket=a.connect()){
                        // Fixture Node explicitly disables video policy; correlate its
                        // real call.error to the exact sent ID/sequence, not a peer signal.
                        String deniedId=DirectCallSignalApi.newCallId();
                        aSocket.send(aBind,DirectCallSignalApi.Outgoing.offer(deniedId,1,DirectCallSignalApi.Media.VIDEO,OFFER));
                        DirectCallSignalApi.Frame denied=aSocket.poll(5000);assertNotNull(denied);assertNotNull(denied.rejected);
                        assertNull(denied.signal);assertEquals(deniedId,denied.rejected.callId);assertEquals(1,denied.rejected.sequence);
                        aSocket.send(aBind,DirectCallSignalApi.Outgoing.offer(callId,1,DirectCallSignalApi.Media.AUDIO,OFFER));
                        assertThrows(java.io.IOException.class,()->aSocket.send(aBind,DirectCallSignalApi.Outgoing.offer(callId,1,DirectCallSignalApi.Media.AUDIO,OFFER)));
                        waitPending(b,callId);DirectCallSignalApi.PendingCall pending=b.pendingCalls().stream().filter(x->callId.equals(x.callId)).findFirst().orElseThrow();
                        assertEquals(OFFER,pending.offerSdp);assertEquals(alice.session.address,pending.callerAddress);
                        assertNotEquals(conversation,pending.conversationId);
                        DirectCallSignalApi.Binding bBind=b.bind(pending.conversationId,aPeer,alice.key.identityId,alice.key.publicKey);
                        b.verify(bBind,pending);assertThrows(SecurityException.class,()->a.verify(aBind,pending));
                        String candidate="candidate:1 1 udp 2122260223 127.0.0.1 9999 typ host";
                        aSocket.send(aBind,DirectCallSignalApi.Outgoing.ice(callId,2,candidate,"0",0));
                        // Actual pre-answer WSS disconnect/reconnect, no synthetic
                        // replay in the client. Original Node retains same offer/ICE.
                        try(DirectCallSignalApi.Socket first=b.connect()){
                            DirectCallSignalApi.Incoming offer=await(first,DirectCallSignalApi.Kind.OFFER);b.verify(bBind,offer,callId);assertEquals(OFFER,offer.sdp);
                            DirectCallSignalApi.Incoming ice=await(first,DirectCallSignalApi.Kind.ICE);b.verify(bBind,ice,callId);assertEquals(candidate,ice.candidate);
                        }
                        assertTrue(b.pendingCalls().stream().anyMatch(x->callId.equals(x.callId)));
                        try(DirectCallSignalApi.Socket bSocket=b.connect()){
                            DirectCallSignalApi.Incoming offer=await(bSocket,DirectCallSignalApi.Kind.OFFER);b.verify(bBind,offer,callId);assertEquals(OFFER,offer.sdp);
                            DirectCallSignalApi.Incoming ice=await(bSocket,DirectCallSignalApi.Kind.ICE);b.verify(bBind,ice,callId);assertEquals(candidate,ice.candidate);assertEquals(Integer.valueOf(0),ice.sdpMLineIndex);
                            bSocket.send(bBind,DirectCallSignalApi.Outgoing.control(DirectCallSignalApi.Kind.RINGING,callId,1,null,null));
                            DirectCallSignalApi.Incoming ringing=await(aSocket,DirectCallSignalApi.Kind.RINGING);a.verify(aBind,ringing,callId);
                            bSocket.send(bBind,DirectCallSignalApi.Outgoing.answer(callId,2,DirectCallSignalApi.Media.AUDIO,ANSWER));
                            DirectCallSignalApi.Incoming answer=await(aSocket,DirectCallSignalApi.Kind.ANSWER);a.verify(aBind,answer,callId);assertEquals(ANSWER,answer.sdp);
                            assertTrue(b.pendingCalls().stream().noneMatch(x->callId.equals(x.callId)));
                            bSocket.send(bBind,DirectCallSignalApi.Outgoing.ice(callId,3,candidate,"0",0));
                            a.verify(aBind,await(aSocket,DirectCallSignalApi.Kind.ICE),callId);
                            aSocket.send(aBind,DirectCallSignalApi.Outgoing.control(DirectCallSignalApi.Kind.END,callId,3,null,"hangup"));aSocket.flushOutbound(1500);aSocket.closeGracefully(1500);
                            b.verify(bBind,await(bSocket,DirectCallSignalApi.Kind.END),callId);
                        }
                    }
                    assertThrows(IllegalArgumentException.class,()->DirectCallSignalApi.Outgoing.offer(callId,1,DirectCallSignalApi.Media.AUDIO,"bad\u0000sdp"));
                    assertThrows(IllegalArgumentException.class,()->DirectCallSignalApi.Outgoing.ice(callId,1,"bad\r\ncandidate","0",0));
                    for(String bad:new String[]{"https://example.invalid","turn:user@host:3478","turn:host:3478?transport=evil","turn:host:65536","stun:host?token=abc","turn:host/path","turns:host?transport=udp"})
                        assertThrows(Exception.class,()->DirectCallSignalApi.turnUrl(bad));
                }
            }finally{java.util.Arrays.fill(alice.entropy,(byte)0);java.util.Arrays.fill(alice.sign,(byte)0);java.util.Arrays.fill(alice.agree,(byte)0);java.util.Arrays.fill(bob.entropy,(byte)0);java.util.Arrays.fill(bob.sign,(byte)0);java.util.Arrays.fill(bob.agree,(byte)0);}
        }finally{SSLContext.setDefault(previous);HttpsURLConnection.setDefaultSSLSocketFactory(previousHttps);}
    }
}
