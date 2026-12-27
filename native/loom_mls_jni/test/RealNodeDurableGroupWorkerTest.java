/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;
import android.content.Context;
import androidx.test.platform.app.InstrumentationRegistry;
import io.loom.next.auth.*;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.transport.NodeTransport;
import io.loom.next.mls.MlsCustody;
import org.json.JSONObject;
import org.junit.Test;
import javax.net.ssl.*;
import java.io.InputStream;
import java.nio.file.*;
import java.security.KeyStore;
import java.util.*;
import static org.junit.Assert.*;

/** Host integration against genuine isolated original Node, actual original Rust/JNI + actual
 * SQLite JDBC, test-only in-memory AndroidKeyStore and Context adapter. No Android runtime claim. */
public final class RealNodeDurableGroupWorkerTest {
    private static final String ORIGIN="https://127.0.0.1:17483";
    private static final String PASSWORD="disposable-durable-mls-"+UUID.randomUUID();
    private static final class Person implements AutoCloseable{
        final AccountEnrollment enrollment;final AccountApi.Session session;final KeystoreVault vault;final String username;
        final Map<String,LoomGroupWorker.PeerPin> pins=new HashMap<>();
        Person(Context ctx,AccountApi api,String label)throws Exception{username=label+UUID.randomUUID().toString().replace("-","").substring(0,12);String ns="test-"+UUID.randomUUID().toString().replace("-","");vault=new KeystoreVault(ctx,ns,"real-mls-enrollment",64*1024);enrollment=new AccountEnrollment(vault,api);enrollment.prepareRegistrationIdentity(username);assertEquals(AccountEnrollment.State.ENROLLED,enrollment.registerDeferred(username,label,PASSWORD.toCharArray(),"MLS durable CI").state);session=enrollment.session();}
        void confirm(DiscoveryVerifier.Verified n,Person peer)throws Exception{try(AccountEnrollment.DeviceContext mine=enrollment.openDeviceContext();AccountEnrollment.DeviceContext theirs=peer.enrollment.openDeviceContext();ChatApi c=new ChatApi(n,n.nodeId,mine.session,mine.signingSeed)){ChatApi.Peer p=c.resolvePeer(peer.session.address);p.requirePin(peer.session.identityId,theirs.identityPublicKey);VerifiedDevice d=p.requireDevice(peer.session.deviceId);pins.put(d.deviceId,LoomGroupWorker.PeerPin.restoreConfirmed(new LoomGroupWorker.PeerPin(p,d).confirmedRecord()));}}
        LoomGroupWorker open(Context c,DiscoveryVerifier.Verified n)throws Exception{return LoomGroupWorker.open(c,n,n.nodeId,enrollment,pins::get);}
        public void close(){}
    }
    private static byte[] lostAck(Context context,DiscoveryVerifier.Verified n,Person p,MlsCustody.Kind expected)throws Exception{
        try(AccountEnrollment.GroupDeviceContext lease=p.enrollment.openGroupDeviceContext();MlsCustody store=MlsCustody.open(context,LoomGroupWorker.scope(lease.device.session),requested->lease.current()&&LoomGroupWorker.scope(lease.device.session).equals(requested));GroupApi api=new GroupApi(n,n.nodeId,lease.device.session,lease.device.local,lease.device.signingSeed)){
            List<MlsCustody.Outbox> pending=store.listOutbox();assertEquals(1,pending.size());try(MlsCustody.Outbox item=pending.get(0)){assertEquals(expected,item.kind);byte[] exact=item.body();GroupApi.PreparedOperation op=api.restoreOperation(item.path,exact);if(expected==MlsCustody.Kind.CREATE)api.submitChange(op);else api.submitApplication(op);assertEquals(1,store.listOutbox().size());return exact;}
        }
    }
    @Test public void actualDurableGroupCreateRestartWelcomeApplication()throws Exception{
        assertEquals(ORIGIN,System.getenv("LOOM_TEST_NODE_URL"));Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();KeyStore trust=KeyStore.getInstance("PKCS12");try(InputStream in=Files.newInputStream(Path.of(System.getenv("LOOM_TEST_NODE_TRUSTSTORE")))){trust.load(in,"changeit".toCharArray());}
        TrustManagerFactory managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());managers.init(trust);SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(null,managers.getTrustManagers(),null);SSLSocketFactory before=HttpsURLConnection.getDefaultSSLSocketFactory();HttpsURLConnection.setDefaultSSLSocketFactory(ssl.getSocketFactory());
        try{JSONObject raw=new JSONObject(NodeTransport.fetchDiscovery(ORIGIN));DiscoveryVerifier.Verified node=DiscoveryVerifier.verify(ORIGIN,raw.getString("endpoint"),raw.getString("protocol"),raw.getString("nodeId"),raw.getString("publicKey"),raw.getString("signature"));AccountApi account=new AccountApi(node,node.nodeId);
            try(Person a=new Person(context,account,"durablealice");Person b=new Person(context,account,"durablebob")){
                a.confirm(node,b);b.confirm(node,a);try(LoomGroupWorker w=b.open(context,node)){w.prepareDevice();}
                String group;try(LoomGroupWorker w=a.open(context,node)){assertThrows(IllegalStateException.class,()->a.enrollment.prepareDeviceRecovery());assertEquals(a.session.deviceId,a.enrollment.session().deviceId);group=w.queueCreate("گروه آزمایشی پایدار",b.session.deviceId);assertEquals(0,w.cursor(group));}
                lostAck(context,node,a,MlsCustody.Kind.CREATE);
                try(LoomGroupWorker w=a.open(context,node)){w.drain();assertEquals(1,w.cursor(group));assertTrue(w.groups().contains(group));}
                LoomGroupWorker.PeerPin confirmed=b.pins.remove(a.session.deviceId);try(LoomGroupWorker w=b.open(context,node)){assertThrows(SecurityException.class,()->w.sync(group));assertEquals(0,w.cursor(group));}b.pins.put(a.session.deviceId,confirmed);
                try(LoomGroupWorker w=b.open(context,node)){assertTrue(w.groups().contains(group));w.sync(group);assertEquals(1,w.cursor(group));assertTrue(w.history(group,0,20).isEmpty());}
                String clear="پیام واقعی فارسی 🌱",first;try(LoomGroupWorker w=a.open(context,node)){first=w.queueText(group,clear);assertTrue(w.history(group,0,20).isEmpty());}
                byte[] ciphertext=lostAck(context,node,a,MlsCustody.Kind.MESSAGE);assertFalse(new String(ciphertext,java.nio.charset.StandardCharsets.UTF_8).contains(clear));
                try(LoomGroupWorker w=a.open(context,node)){w.drain();w.sync(group);assertEquals(2,w.cursor(group));List<LoomGroupWorker.Message> h=w.history(group,0,20);assertEquals(1,h.size());assertEquals(first,h.get(0).operationId);assertEquals(clear,h.get(0).text);assertTrue(h.get(0).outgoing);}
                String answer="پاسخ رمزگذاری‌شده ✅",second;try(LoomGroupWorker w=b.open(context,node)){w.sync(group);assertEquals(2,w.cursor(group));List<LoomGroupWorker.Message> h=w.history(group,0,20);assertEquals(1,h.size());assertEquals(clear,h.get(0).text);assertEquals(a.session.deviceId,h.get(0).senderDeviceId);assertFalse(h.get(0).outgoing);w.markRead(group);second=w.sendText(group,answer);w.sync(group);assertEquals(3,w.cursor(group));}
                try(LoomGroupWorker w=a.open(context,node)){w.sync(group);assertEquals(3,w.cursor(group));List<LoomGroupWorker.Message> h=w.history(group,0,20);assertEquals(2,h.size());assertEquals(second,h.get(1).operationId);assertEquals(answer,h.get(1).text);assertEquals(b.session.deviceId,h.get(1).senderDeviceId);assertFalse(h.get(1).outgoing);w.sync(group);assertEquals(2,w.history(group,0,20).size());}
                try(LoomGroupWorker w=a.open(context,node)){String solo=w.create("Solo test",null);assertEquals(1,w.cursor(solo));w.sendText(solo,"solo text");w.sync(solo);assertEquals(2,w.cursor(solo));assertEquals("solo text",w.history(solo,0,10).get(0).text);}
                // Revocation/session replacement gate must prevent any stale worker from opening.
                java.util.concurrent.ExecutorService executor=java.util.concurrent.Executors.newSingleThreadExecutor();try{
                    java.util.concurrent.CountDownLatch started=new java.util.concurrent.CountDownLatch(1);java.util.concurrent.Future<?> revoke;
                    try(LoomGroupWorker w=a.open(context,node)){revoke=executor.submit(()->{started.countDown();a.enrollment.revokeCurrentDevice(node,node.nodeId);return null;});assertTrue(started.await(1,java.util.concurrent.TimeUnit.SECONDS));assertThrows(java.util.concurrent.TimeoutException.class,()->revoke.get(200,java.util.concurrent.TimeUnit.MILLISECONDS));assertEquals(AccountEnrollment.State.ENROLLED,a.enrollment.state());assertTrue(w.groups().contains(group));}
                    revoke.get(10,java.util.concurrent.TimeUnit.SECONDS);assertEquals(AccountEnrollment.State.SIGNED_OUT,a.enrollment.state());assertThrows(IllegalStateException.class,()->a.open(context,node));
                }finally{executor.shutdownNow();}
                // Simulate server already accepted revoke while the local acknowledgement was lost.
                // Raw internal transport here is test setup ONLY; production uses enrollment wrapper.
                try(AccountEnrollment.DeviceContext credentials=b.enrollment.openDeviceContext();ChatApi rawRevoke=new ChatApi(node,node.nodeId,credentials.session,credentials.signingSeed)){rawRevoke.revokeCurrentDevice();}
                assertThrows(java.io.IOException.class,()->b.enrollment.revokeCurrentDevice(node,node.nodeId));
                assertTrue(new JSONObject(new String(b.vault.load(),java.nio.charset.StandardCharsets.UTF_8)).getBoolean("revocationPending"));
                assertThrows(SecurityException.class,()->b.enrollment.session());assertThrows(SecurityException.class,()->b.open(context,node));
                b.enrollment.prepareDeviceRecovery();assertEquals(AccountEnrollment.State.RECOVERY_REQUIRED,b.enrollment.state());
            }
        }finally{HttpsURLConnection.setDefaultSSLSocketFactory(before);}
    }
}
