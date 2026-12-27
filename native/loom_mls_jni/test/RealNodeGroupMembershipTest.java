/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;
import android.content.Context;
import androidx.test.platform.app.InstrumentationRegistry;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.transport.NodeTransport;
import org.json.JSONObject;
import org.junit.Test;
import javax.net.ssl.*;
import java.io.InputStream;
import java.nio.file.*;
import java.security.KeyStore;
import java.util.*;
import static org.junit.Assert.*;

/** Separate disposable Node run to respect original Node crypto challenge quota (120/min). */
public final class RealNodeGroupMembershipTest {
    private static final String ORIGIN="https://127.0.0.1:17483";
    @Test public void actualAddRemoveAndLostCommitAcknowledgement()throws Exception{
        assertEquals(ORIGIN,System.getenv("LOOM_TEST_NODE_URL"));Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();KeyStore trust=KeyStore.getInstance("PKCS12");try(InputStream in=Files.newInputStream(Path.of(System.getenv("LOOM_TEST_NODE_TRUSTSTORE")))){trust.load(in,"changeit".toCharArray());}TrustManagerFactory managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());managers.init(trust);SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(null,managers.getTrustManagers(),null);SSLSocketFactory before=HttpsURLConnection.getDefaultSSLSocketFactory();HttpsURLConnection.setDefaultSSLSocketFactory(ssl.getSocketFactory());
        try{JSONObject raw=new JSONObject(NodeTransport.fetchDiscovery(ORIGIN));DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(ORIGIN,raw.getString("endpoint"),raw.getString("protocol"),raw.getString("nodeId"),raw.getString("publicKey"),raw.getString("signature"));AccountApi api=new AccountApi(n,n.nodeId);RealNodeGroupCoordinatorTest.Person a=new RealNodeGroupCoordinatorTest.Person(context,api,"groupaddalice"),b=new RealNodeGroupCoordinatorTest.Person(context,api,"groupaddbob");
            a.confirmDirectRoot(n,b);b.confirmDirectRoot(n,a);
            try(LoomGroupWorker w=LoomGroupWorker.openStored(context,n,n.nodeId,a.enrollment)){w.confirmContactDevice(w.inspectContactDevices(b.session.address).get(0));}
            try(LoomGroupWorker w=LoomGroupWorker.openStored(context,n,n.nodeId,b.enrollment)){w.confirmContactDevice(w.inspectContactDevices(a.session.address).get(0));}
            // Future admin UI is deliberately not exposed; exercise actual internal membership
            // add/remove and current-user role projection through genuine Node/native state.
            String solo;try(LoomGroupWorker w=LoomGroupWorker.openStored(context,n,n.nodeId,b.enrollment)){w.prepareDevice();}
            try(LoomGroupWorker w=LoomGroupWorker.openStored(context,n,n.nodeId,a.enrollment)){solo=w.create("membership test",null);assertEquals("owner",w.localGroups().stream().filter(g->solo.equals(g.id)).findFirst().get().role);w.queueAddVerifiedDevice(solo,b.session.deviceId);}
            // Native candidate + exact request persisted, then server accepts but local ACK is lost.
            try(AccountEnrollment.GroupDeviceContext lease=a.enrollment.openGroupDeviceContext();io.loom.next.mls.MlsCustody custody=io.loom.next.mls.MlsCustody.open(context,LoomGroupWorker.scope(lease.device.session),requested->lease.current()&&LoomGroupWorker.scope(lease.device.session).equals(requested));GroupApi rawGroup=new GroupApi(n,n.nodeId,lease.device.session,lease.device.local,lease.device.signingSeed)){
                List<io.loom.next.mls.MlsCustody.Outbox> pending=custody.listOutbox();assertEquals(1,pending.size());try(io.loom.next.mls.MlsCustody.Outbox item=pending.get(0)){assertEquals(io.loom.next.mls.MlsCustody.Kind.COMMIT,item.kind);rawGroup.submitChange(rawGroup.restoreOperation(item.path,item.body()));}}
            try(LoomGroupWorker w=LoomGroupWorker.openStored(context,n,n.nodeId,a.enrollment)){w.drain();assertTrue(w.localGroups().stream().filter(g->solo.equals(g.id)).findFirst().get().awaitingEcho);w.sync(solo);assertFalse(w.localGroups().stream().filter(g->solo.equals(g.id)).findFirst().get().awaitingEcho);}
            try(LoomGroupWorker w=LoomGroupWorker.openStored(context,n,n.nodeId,b.enrollment)){w.sync(solo);LoomGroupWorker.LocalGroup joined=w.localGroups().stream().filter(g->solo.equals(g.id)).findFirst().get();assertTrue(joined.active);assertEquals("member",joined.role);assertEquals(2,w.cursor(solo));assertThrows(SecurityException.class,()->w.queueRemoveVerifiedDevice(solo,a.session.deviceId));w.sendText(solo,"member test");assertEquals(0,w.latestHistory(solo,10).get(0).serverCreatedAtMillis);}
            try(LoomGroupWorker w=LoomGroupWorker.openStored(context,n,n.nodeId,a.enrollment)){w.sync(solo);assertEquals("member test",w.latestHistory(solo,10).get(0).text);assertTrue(w.latestHistory(solo,10).get(0).serverCreatedAtMillis>0);w.removeVerifiedDevice(solo,b.session.deviceId);assertTrue(w.localGroups().stream().filter(g->solo.equals(g.id)).findFirst().get().awaitingEcho);w.sync(solo);}
            try(LoomGroupWorker w=LoomGroupWorker.openStored(context,n,n.nodeId,b.enrollment)){w.sync(solo);LoomGroupWorker.LocalGroup removed=w.localGroups().stream().filter(g->solo.equals(g.id)).findFirst().get();assertFalse(removed.active);assertNull(removed.role);assertTrue("Original Node list retains history recipients",w.groups().contains(solo));assertThrows(SecurityException.class,()->w.sendText(solo,"forbidden"));assertEquals("member test",w.latestHistory(solo,10).get(0).text);assertTrue(w.latestHistory(solo,10).get(0).serverCreatedAtMillis>0);}
        }finally{HttpsURLConnection.setDefaultSSLSocketFactory(before);}
    }
}
