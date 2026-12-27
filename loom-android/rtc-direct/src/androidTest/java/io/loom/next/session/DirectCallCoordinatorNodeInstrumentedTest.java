/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import io.loom.next.auth.AccountIdentity;
import io.loom.next.auth.DeviceBundle;
import io.loom.next.auth.VerifiedDevice;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.rtc.DirectRtcPeer;
import io.loom.next.transport.NodeTransport;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import static org.junit.Assert.*;

/** Real Keystore enrollment, original disposable Node WSS and real Android
 * native DTLS-SRTP peer on both sides. No UI, synthetic SDP/ICE, microphone,
 * camera, test-only data channel or production endpoint. Requires explicit
 * staging Node args; absent args fail (never skipped/faked). */
@RunWith(AndroidJUnit4.class)
public final class DirectCallCoordinatorNodeInstrumentedTest {
    private static final String ORIGIN="https://127.0.0.1:17483";
    private static final Set<String> APPROVED=Set.of("stun:127.0.0.1:3478","turn:127.0.0.1:3478?transport=udp","turns:127.0.0.1:5349?transport=tcp");
    private static <T>T get(CompletableFuture<T> task)throws Exception{return task.get(25,TimeUnit.SECONDS);}
    private static String unique(String prefix){return prefix+UUID.randomUUID().toString().replace("-","").substring(0,12);}
    private static final class Remote implements AutoCloseable {
        final byte[] entropy=DeviceBundle.generateSecret(),sign=DeviceBundle.generateSecret(),agree=DeviceBundle.generateSecret();
        final AccountIdentity identity=AccountIdentity.fromEntropy(entropy);final AccountApi.Session session;
        Remote(AccountApi account)throws Exception{
            AccountApi.Registration r=account.register(unique("rtcpeer"),"RTC test peer","disposable-rtc-peer-password","CI Device",identity);assertNotNull(r.session);
            DeviceBundle bundle=DeviceBundle.create(entropy,sign,agree,r.session.deviceId,"CI Device",System.currentTimeMillis());
            AccountApi.PublishedDevice published=account.publishInitialBundle(r.session,bundle,sign);session=account.refresh(r.session,published,sign);
        }
        @Override public void close(){Arrays.fill(entropy,(byte)0);Arrays.fill(sign,(byte)0);Arrays.fill(agree,(byte)0);}
    }
    private static final class NativeRemote implements DirectRtcPeer.Authority,DirectRtcPeer.Listener,AutoCloseable {
        final DirectCallSignalApi api;final DirectCallSignalApi.Socket socket;final DirectCallSignalApi.Binding binding;final String id;
        final ArrayBlockingQueue<DirectRtcPeer.Candidate> ice=new ArrayBlockingQueue<>(256);
        volatile boolean live=true;volatile DirectRtcPeer.Failure failed;DirectRtcPeer peer;long seq;
        NativeRemote(DirectCallSignalApi api,DirectCallSignalApi.Socket socket,DirectCallSignalApi.Binding binding,String id){this.api=api;this.socket=socket;this.binding=binding;this.id=id;}
        public boolean active(){return live;}
        public boolean allowIceEndpoint(String url){return APPROVED.contains(url);}
        public boolean microphoneAllowed(){return false;}
        public boolean cameraAllowed(){return false;}
        public void onLocalIce(DirectRtcPeer.Candidate candidate){if(!ice.offer(candidate))failed=DirectRtcPeer.Failure.OVERSIZE;}
        public void onState(DirectRtcPeer.State state){}
        public void onFailure(DirectRtcPeer.Failure failure){failed=failure;}
        void open(Context context)throws Exception{peer=get(DirectRtcPeer.open(context,api,binding,id,false,api.rtcConfiguration(),this,this));assertFalse(peer.captureActive());}
        void control(DirectCallSignalApi.Kind kind)throws Exception{socket.send(binding,DirectCallSignalApi.Outgoing.control(kind,id,seq++,null,null));}
        void offer()throws Exception{DirectRtcPeer.Description sdp=get(peer.createOffer());assertTrue(sdp.offer);socket.send(binding,DirectCallSignalApi.Outgoing.offer(id,seq++,DirectCallSignalApi.Media.AUDIO,sdp.sdp));}
        void answer(DirectCallSignalApi.Incoming offer)throws Exception{DirectRtcPeer.Description sdp=get(peer.acceptOffer(offer));assertFalse(sdp.offer);socket.send(binding,DirectCallSignalApi.Outgoing.answer(id,seq++,DirectCallSignalApi.Media.AUDIO,sdp.sdp));}
        void pumpIce()throws Exception{DirectRtcPeer.Candidate c;while((c=ice.poll())!=null)socket.send(binding,DirectCallSignalApi.Outgoing.ice(id,seq++,c.sdp,c.sdpMid,c.mline));}
        void receive(DirectCallSignalApi.Frame frame)throws Exception{
            if(frame==null)return;if(frame.rejected!=null)throw new AssertionError("Real Node rejected call: "+frame.rejected.code);
            DirectCallSignalApi.Incoming s=frame.signal;if(!id.equals(s.callId))return;api.verify(binding,s,id);
            if(s.kind==DirectCallSignalApi.Kind.ICE)get(peer.acceptIce(s));else if(s.kind==DirectCallSignalApi.Kind.ANSWER)get(peer.acceptAnswer(s));
            else if(s.kind==DirectCallSignalApi.Kind.REJECT||s.kind==DirectCallSignalApi.Kind.BUSY||s.kind==DirectCallSignalApi.Kind.END)throw new AssertionError("Call ended before native connection: "+s.kind);
        }
        @Override public void close()throws Exception{live=false;if(peer!=null){peer.close();get(peer.closed());peer=null;}}
    }
    private static DirectCallSignalApi.Incoming awaitSignal(DirectCallSignalApi.Socket socket,DirectCallSignalApi.Kind kind,String id)throws Exception{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(25);
        while(System.nanoTime()<deadline){DirectCallSignalApi.Frame frame=socket.poll(300);if(frame==null)continue;if(frame.rejected!=null)throw new AssertionError("Real Node signal rejected: "+frame.rejected.code);if(frame.signal.kind==kind&&(id==null||id.equals(frame.signal.callId)))return frame.signal;}
        throw new AssertionError("Missing actual Node signal "+kind);
    }
    private static DirectCallCoordinator.Snapshot awaitPhase(DirectCallCoordinator coordinator,DirectCallCoordinator.Phase phase)throws Exception{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(35);
        while(System.nanoTime()<deadline){DirectCallCoordinator.Snapshot s=coordinator.snapshot();if(s.phase==phase)return s;if(s.phase==DirectCallCoordinator.Phase.FAILED)throw new AssertionError("Real coordinator failed: "+s.failure);Thread.sleep(100);}
        throw new AssertionError("Missing actual phase "+phase+" (last="+coordinator.snapshot().phase+", "+coordinator.snapshot().failure+")");
    }
    private static long assertConnected(DirectCallCoordinator coordinator,NativeRemote remote)throws Exception{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(35);
        while(System.nanoTime()<deadline){remote.pumpIce();remote.receive(remote.socket.poll(100));assertNull(remote.failed);
            DirectCallCoordinator.Snapshot s=coordinator.snapshot();if(s.phase==DirectCallCoordinator.Phase.FAILED)throw new AssertionError("Real coordinator failed: "+s.failure);
            if(s.phase==DirectCallCoordinator.Phase.CONNECTED&&remote.peer.state()==DirectRtcPeer.State.CONNECTED){
                assertNotNull(s.verificationDigits);CallVerification actual=get(remote.peer.verification());assertNotNull(actual);assertEquals(actual.digits,s.verificationDigits);assertEquals(actual.emoji,s.verificationEmoji);
                DirectRtcPeer.Stats stats=get(remote.peer.stats());assertTrue(stats.dtlsConnected);assertTrue(stats.selectedPairSucceeded);
                assertFalse(s.microphone);assertFalse(s.camera);assertFalse(remote.peer.captureActive());return s.generation;
            }
        }throw new AssertionError("Actual two-peer DTLS never connected");
    }
    @Test public void actualSignedNodeDirectCallsAndDrain()throws Exception{
        Bundle args=InstrumentationRegistry.getArguments();assertEquals(ORIGIN,args.getString("loomTestNode"));String ca=args.getString("loomTestCa");assertNotNull(ca);
        Context app=InstrumentationRegistry.getInstrumentation().getTargetContext();assertNotEquals(PackageManager.PERMISSION_GRANTED,app.checkSelfPermission(Manifest.permission.RECORD_AUDIO));assertNotEquals(PackageManager.PERMISSION_GRANTED,app.checkSelfPermission(Manifest.permission.CAMERA));
        KeyStore trust=KeyStore.getInstance(KeyStore.getDefaultType());trust.load(null);try(InputStream input=new FileInputStream(ca)){trust.setCertificateEntry("disposable",CertificateFactory.getInstance("X.509").generateCertificate(input));}
        TrustManagerFactory managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());managers.init(trust);SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(null,managers.getTrustManagers(),null);
        SSLContext oldSsl=SSLContext.getDefault();SSLSocketFactory oldHttps=HttpsURLConnection.getDefaultSSLSocketFactory();SSLContext.setDefault(ssl);HttpsURLConnection.setDefaultSSLSocketFactory(ssl.getSocketFactory());
        DirectCallCoordinator coordinator=null;
        try{
            JSONObject raw=new JSONObject(NodeTransport.fetchDiscovery(ORIGIN));DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(ORIGIN,raw.getString("endpoint"),raw.getString("protocol"),raw.getString("nodeId"),raw.getString("publicKey"),raw.getString("signature"));
            AccountApi account=new AccountApi(n,n.nodeId);String user=unique("rtclocal");AccountEnrollment enrollment=new AccountEnrollment(new KeystoreVault(app,unique("rtctest"),"LoomRTCInstrumentation",64*1024),account);
            enrollment.prepareRegistrationIdentity(user);assertEquals(AccountEnrollment.State.ENROLLED,enrollment.registerDeferred(user,"RTC test native","disposable-rtc-native-password".toCharArray(),"CI Device").state);
            try(Remote bob=new Remote(account);ChatApi bChat=new ChatApi(n,n.nodeId,bob.session,bob.sign)){
                String nativeConv,nativeAddress,nativeIdentity,nativeKey;
                try(AccountEnrollment.DeviceContext local=enrollment.openDeviceContext();ChatApi nativeChat=new ChatApi(n,n.nodeId,local.session,local.signingSeed)){
                    nativeAddress=local.session.address;nativeIdentity=local.session.identityId;nativeKey=local.identityPublicKey;
                    ChatApi.Peer bPeer=nativeChat.resolvePeer(bob.session.address);bPeer.requirePin(bob.identity.identityId,bob.identity.publicKey);nativeConv=nativeChat.openDirect(bPeer).id;
                    EncryptedChatStore store=new EncryptedChatStore(app,local.session);store.pin(bPeer.address,bPeer.identityId,bPeer.publicKey,bPeer.nodeId);store.conversation(nativeConv,bPeer.address,bPeer.displayName);
                }
                ChatApi.Peer bOwn=bChat.resolvePeer(bob.session.address),nativePeer=bChat.resolvePeer(nativeAddress);nativePeer.requirePin(nativeIdentity,nativeKey);VerifiedDevice bobDevice=bOwn.requireDevice(bob.session.deviceId);
                try(DirectCallSignalApi bApi=new DirectCallSignalApi(n,n.nodeId,bob.session,bobDevice,bob.sign);DirectCallSignalApi.Socket socket=bApi.connect()){
                    DirectCallIceInspection review=DirectCallIceInspection.inspect(n,n.nodeId,enrollment);
                    assertEquals(n.nodeId,review.nodeId);assertEquals(n.authority,review.authority);assertEquals(APPROVED,new HashSet<>(review.urls));
                    assertThrows(SecurityException.class,()->review.requireScope(bob.session));
                    // Fixture explicitly accepts this exact loopback set; genuine
                    // candidate separately requires the real user approval dialog.
                    coordinator=new DirectCallCoordinator(app,n,n.nodeId,enrollment,review,false,Runnable::run,s->{});assertTrue(coordinator.foreground());
                    coordinator.startOutgoing(nativeConv,false);
                    DirectCallSignalApi.Incoming offer=awaitSignal(socket,DirectCallSignalApi.Kind.OFFER,null);DirectCallSignalApi.Binding bBind=bApi.bind(offer.conversationId,nativePeer,nativeIdentity,nativeKey);
                    try(NativeRemote remote=new NativeRemote(bApi,socket,bBind,offer.callId)){
                        remote.open(app);remote.control(DirectCallSignalApi.Kind.RINGING);remote.answer(offer);
                        long first=assertConnected(coordinator,remote);
                        // Permission absence must never result in capture.
                        coordinator.setMicrophone(first,true);Thread.sleep(300);assertFalse(coordinator.snapshot().microphone);
                        // Exclusive enrollment mutation cannot pass a live call lease.
                        assertThrows(IOException.class,enrollment::prepareDeviceRecovery);
                        coordinator.end(first);awaitPhase(coordinator,DirectCallCoordinator.Phase.ENDED);bApi.verify(bBind,awaitSignal(socket,DirectCallSignalApi.Kind.END,offer.callId),offer.callId);
                    }
                    // Real Bob offer, Alice explicit incoming acceptance, no automatic answer.
                    String incomingId=DirectCallSignalApi.newCallId();
                    try(NativeRemote caller=new NativeRemote(bApi,socket,bBind,incomingId)){
                        caller.open(app);caller.offer();caller.pumpIce();
                        DirectCallCoordinator.Snapshot ringing=awaitPhase(coordinator,DirectCallCoordinator.Phase.INCOMING);assertTrue(ringing.incoming);assertFalse(ringing.microphone);assertNull(ringing.verificationDigits);
                        assertNotEquals(DirectRtcPeer.State.CONNECTED,caller.peer.state());coordinator.accept(ringing.generation);
                        long second=assertConnected(coordinator,caller);assertNotEquals(0,second);
                        // Actual foreground/revocation barrier: don't mutate credentials until native closure.
                        get(coordinator.stopAndDrain());assertEquals(DirectCallCoordinator.Phase.IDLE,coordinator.snapshot().phase);
                        bApi.verify(bBind,awaitSignal(socket,DirectCallSignalApi.Kind.END,incomingId),incomingId);
                        coordinator.accept(ringing.generation);coordinator.setMicrophone(ringing.generation,true);Thread.sleep(200);assertEquals(DirectCallCoordinator.Phase.IDLE,coordinator.snapshot().phase);
                    }
                    // Reopen foreground, then explicitly reject a separate real incoming offer.
                    assertTrue(coordinator.foreground());
                    for(int attempt=0;attempt<3;attempt++){
                        String rejectedId=DirectCallSignalApi.newCallId();
                        try(NativeRemote caller=new NativeRemote(bApi,socket,bBind,rejectedId)){
                            caller.open(app);caller.offer();caller.pumpIce();DirectCallCoordinator.Snapshot ringing=awaitPhase(coordinator,DirectCallCoordinator.Phase.INCOMING);
                            // More genuine ICE may reach the caller socket and queue
                            // behind the ringing signal during immediate rejection.
                            caller.pumpIce();coordinator.reject(ringing.generation);
                            awaitPhase(coordinator,DirectCallCoordinator.Phase.ENDED);
                            bApi.verify(bBind,awaitSignal(socket,DirectCallSignalApi.Kind.REJECT,rejectedId),rejectedId);
                            try(AccountEnrollment.DeviceContext local=enrollment.openDeviceContext();
                                DirectCallSignalApi localApi=new DirectCallSignalApi(n,n.nodeId,local.session,local.local,local.signingSeed)){
                                assertFalse(localApi.pendingCalls().stream().anyMatch(p->rejectedId.equals(p.callId)));
                            }
                            coordinator.accept(ringing.generation);Thread.sleep(200);assertNotEquals(DirectCallCoordinator.Phase.CONNECTED,coordinator.snapshot().phase);
                        }
                    }
                    get(coordinator.stopAndDrain());enrollment.prepareDeviceRecovery(); // lease proven relinquished
                    Bundle markers=new Bundle();for(String marker:new String[]{"LoomRtcCoordinatorOutgoing","LoomRtcCoordinatorIncoming","LoomRtcCoordinatorReject","LoomRtcCoordinatorVerifiedDtls","LoomRtcCoordinatorNoCapture","LoomRtcCoordinatorEnrollmentDrain"})markers.putString(marker,"pass");
                    InstrumentationRegistry.getInstrumentation().sendStatus(0,markers);
                }
            }
        }finally{if(coordinator!=null){get(coordinator.stopAndDrain());coordinator.close();}SSLContext.setDefault(oldSsl);HttpsURLConnection.setDefaultSSLSocketFactory(oldHttps);}
    }
}
