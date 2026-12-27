/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;
import android.content.Context;
import androidx.test.platform.app.InstrumentationRegistry;
import io.loom.next.auth.*;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.transport.NodeTransport;
import org.json.JSONObject;
import org.junit.Test;
import javax.net.ssl.*;
import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Predicate;
import static org.junit.Assert.*;

/** Actual asynchronous UI-facing coordinator with real persisted direct root pin and separately
 * confirmed group-device pin, original JNI/SQLite and genuine isolated original TLS server. */
public final class RealNodeGroupCoordinatorTest {
    private static final String ORIGIN="https://127.0.0.1:17483";
    static final class Person {
        final AccountEnrollment enrollment;final AccountApi.Session session;final Context context;
        Person(Context c,AccountApi api,String label)throws Exception{context=c;String u=label+UUID.randomUUID().toString().replace("-","").substring(0,12);String ns="test-"+UUID.randomUUID().toString().replace("-","");enrollment=new AccountEnrollment(new KeystoreVault(c,ns,"real-coordinator-enrollment",64*1024),api);enrollment.prepareRegistrationIdentity(u);assertEquals(AccountEnrollment.State.ENROLLED,enrollment.registerDeferred(u,label,("disposable-password-"+u).toCharArray(),"MLS UI CI").state);session=enrollment.session();}
        void confirmDirectRoot(DiscoveryVerifier.Verified n,Person p)throws Exception{try(AccountEnrollment.DeviceContext mine=enrollment.openDeviceContext();AccountEnrollment.DeviceContext target=p.enrollment.openDeviceContext();ChatApi chat=new ChatApi(n,n.nodeId,mine.session,mine.signingSeed)){ChatApi.Peer verified=chat.resolvePeer(p.session.address);verified.requirePin(p.session.identityId,target.identityPublicKey);new EncryptedChatStore(context,mine.session).pin(verified.address,verified.identityId,verified.publicKey,verified.nodeId);}}
        byte[] directRecord()throws Exception{byte[] hash=MessageDigest.getInstance("SHA-256").digest(session.deviceId.getBytes(StandardCharsets.UTF_8));StringBuilder name=new StringBuilder("chat-");for(int i=0;i<16;i++)name.append(String.format(Locale.ROOT,"%02x",hash[i]&255));return new KeystoreVault(context,name.toString(),"LoomNextChatVault-v1:"+session.deviceId,4*1024*1024).load();}
        LoomGroupCoordinator open(DiscoveryVerifier.Verified n,Port port){return new LoomGroupCoordinator(context,n,n.nodeId,enrollment,Runnable::run,port);}
    }
    private static final class Catalogue {final List<LoomGroupCoordinator.GroupRow> rows;final LoomGroupCoordinator.Status status;Catalogue(List<LoomGroupCoordinator.GroupRow> r,LoomGroupCoordinator.Status s){rows=r;status=s;}}
    private static final class Conversation {final LoomGroupCoordinator.GroupRef group;final List<LoomGroupCoordinator.MessageRow> rows;final boolean canSend;final LoomGroupCoordinator.Status status;Conversation(LoomGroupCoordinator.GroupRef g,List<LoomGroupCoordinator.MessageRow> r,boolean c,LoomGroupCoordinator.Status s){group=g;rows=r;canSend=c;status=s;}}
    private static final class Choices {final List<LoomGroupCoordinator.DeviceChoice> choices;final LoomGroupCoordinator.Status status;Choices(List<LoomGroupCoordinator.DeviceChoice> c,LoomGroupCoordinator.Status s){choices=c;status=s;}}
    private static final class Port implements LoomGroupCoordinator.Port {
        final BlockingQueue<Catalogue> catalogues=new LinkedBlockingQueue<>();final BlockingQueue<Conversation> conversations=new LinkedBlockingQueue<>();final BlockingQueue<Choices> choices=new LinkedBlockingQueue<>();final BlockingQueue<LoomGroupCoordinator.ActionResult> actions=new LinkedBlockingQueue<>();final AtomicIntegerShim clears=new AtomicIntegerShim();
        public void catalogue(List<LoomGroupCoordinator.GroupRow> r,LoomGroupCoordinator.Status s){catalogues.add(new Catalogue(r,s));}
        public void conversation(LoomGroupCoordinator.GroupRef g,List<LoomGroupCoordinator.MessageRow> r,boolean c,LoomGroupCoordinator.Status s){conversations.add(new Conversation(g,r,c,s));}
        public void deviceChoices(String a,List<LoomGroupCoordinator.DeviceChoice> c,LoomGroupCoordinator.Status s){choices.add(new Choices(c,s));}
        public void action(LoomGroupCoordinator.ActionResult r){actions.add(r);}
        public void clearSensitiveState(){clears.inc();}
    }
    private static final class AtomicIntegerShim{private final java.util.concurrent.atomic.AtomicInteger n=new java.util.concurrent.atomic.AtomicInteger();void inc(){n.incrementAndGet();}int get(){return n.get();}}
    private static <T> T waitFor(BlockingQueue<T> q,Predicate<T> p)throws Exception{long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(25);for(;;){long left=until-System.nanoTime();if(left<=0)throw new AssertionError("Timed out waiting for actual coordinator callback");T v=q.poll(left,TimeUnit.NANOSECONDS);if(v==null)throw new AssertionError("Coordinator callback missing");if(p.test(v))return v;}}
    private static LoomGroupCoordinator.ActionResult action(Port p,LoomGroupCoordinator.Action a,LoomGroupCoordinator.Status s)throws Exception{return waitFor(p.actions,x->x.action==a&&x.status==s);}
    private static Catalogue ready(Port p)throws Exception{return waitFor(p.catalogues,x->x.status==LoomGroupCoordinator.Status.READY);}
    private static LoomGroupCoordinator.GroupRow row(Catalogue c,LoomGroupCoordinator.GroupRef g){for(LoomGroupCoordinator.GroupRow r:c.rows)if(r.group.equals(g))return r;return null;}
    private static Conversation message(Port p,LoomGroupCoordinator.GroupRef g,String value)throws Exception{return waitFor(p.conversations,x->g.equals(x.group)&&x.rows.stream().anyMatch(m->value.equals(m.text)));}
    @Test public void actualCoordinatorRootAndExplicitDeviceTrustGroupRowsCreateAndText()throws Exception{
        assertEquals(ORIGIN,System.getenv("LOOM_TEST_NODE_URL"));Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();KeyStore trust=KeyStore.getInstance("PKCS12");try(InputStream in=Files.newInputStream(Path.of(System.getenv("LOOM_TEST_NODE_TRUSTSTORE")))){trust.load(in,"changeit".toCharArray());}TrustManagerFactory managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());managers.init(trust);SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(null,managers.getTrustManagers(),null);SSLSocketFactory before=HttpsURLConnection.getDefaultSSLSocketFactory();HttpsURLConnection.setDefaultSSLSocketFactory(ssl.getSocketFactory());
        try{JSONObject raw=new JSONObject(NodeTransport.fetchDiscovery(ORIGIN));DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(ORIGIN,raw.getString("endpoint"),raw.getString("protocol"),raw.getString("nodeId"),raw.getString("publicKey"),raw.getString("signature"));AccountApi api=new AccountApi(n,n.nodeId);Person a=new Person(context,api,"groupuia"),b=new Person(context,api,"groupuib");Port pa=new Port(),pb=new Port();LoomGroupCoordinator.GroupRef group;byte[] directA,directB;
            try(LoomGroupCoordinator ca=a.open(n,pa);LoomGroupCoordinator cb=b.open(n,pb)){
                ca.start();cb.start();ready(pa);ready(pb);
                assertNull(a.directRecord());ca.inspectContactDevices(b.session.address);Choices denied=waitFor(pa.choices,x->x.status==LoomGroupCoordinator.Status.VERIFY_DEVICE);assertTrue(denied.choices.isEmpty());assertNull(a.directRecord()); // read-only no fake pin/vault
                a.confirmDirectRoot(n,b);b.confirmDirectRoot(n,a);directA=a.directRecord();directB=b.directRecord();assertNotNull(directA);
                ca.inspectContactDevices(b.session.address);cb.inspectContactDevices(a.session.address);LoomGroupCoordinator.DeviceChoice ac=waitFor(pa.choices,x->x.status==LoomGroupCoordinator.Status.READY).choices.get(0),bc=waitFor(pb.choices,x->x.status==LoomGroupCoordinator.Status.READY).choices.get(0);
                assertFalse(ac.alreadyConfirmed);assertFalse(bc.alreadyConfirmed);assertEquals(b.session.address,ac.address);assertFalse(ac.deviceFingerprint.isEmpty());
                ca.create("blocked before confirm",ac.token);action(pa,LoomGroupCoordinator.Action.CREATE,LoomGroupCoordinator.Status.VERIFY_DEVICE);
                ca.confirmDevice(ac.token);action(pa,LoomGroupCoordinator.Action.DEVICE_CONFIRM,LoomGroupCoordinator.Status.READY);
                ca.create("گروه واقعی",ac.token);group=action(pa,LoomGroupCoordinator.Action.CREATE,LoomGroupCoordinator.Status.CREATED).group;assertTrue(group.key().startsWith("mls:mls_"));assertNotNull(group);
                cb.refreshCatalogue();Catalogue remote=waitFor(pb.catalogues,x->row(x,group)!=null);assertEquals(LoomGroupCoordinator.Status.WAITING_WELCOME,row(remote,group).status);assertNull(row(remote,group).title);assertFalse(row(remote,group).canSend);
                cb.confirmDevice(bc.token);action(pb,LoomGroupCoordinator.Action.DEVICE_CONFIRM,LoomGroupCoordinator.Status.READY);
                cb.open(group);waitFor(pb.conversations,x->group.equals(x.group)&&x.canSend&&x.status==LoomGroupCoordinator.Status.READY);
                ca.open(group);waitFor(pa.conversations,x->group.equals(x.group)&&x.canSend);
                String first="پیام واقعی گروه 🌱";ca.send(group,first);action(pa,LoomGroupCoordinator.Action.SEND,LoomGroupCoordinator.Status.QUEUED);action(pa,LoomGroupCoordinator.Action.SEND,LoomGroupCoordinator.Status.SENT);
                cb.refreshConversation(group);Conversation incoming=message(pb,group,first);LoomGroupCoordinator.MessageRow received=incoming.rows.stream().filter(m->first.equals(m.text)).findFirst().get();assertFalse(received.outgoing);assertEquals(a.session.address,received.senderAddress);assertEquals(LoomGroupCoordinator.Delivery.RECEIVED,received.delivery);assertTrue(received.serverCreatedAtMillis>0);
                cb.refreshCatalogue();Catalogue unreadCatalog=waitFor(pb.catalogues,x->row(x,group)!=null&&row(x,group).unreadIncomingCount==1&&!row(x,group).unreadUncertain);assertTrue(row(unreadCatalog,group).hasUnread);
                cb.markRead(group);action(pb,LoomGroupCoordinator.Action.READ,LoomGroupCoordinator.Status.READY);cb.refreshCatalogue();waitFor(pb.catalogues,x->row(x,group)!=null&&row(x,group).unreadIncomingCount==0&&!row(x,group).unreadUncertain);ca.refreshConversation(group);Conversation seenRead=waitFor(pa.conversations,x->x.rows.stream().anyMatch(m->first.equals(m.text)&&m.delivery==LoomGroupCoordinator.Delivery.READ));assertEquals(received.serverCreatedAtMillis,seenRead.rows.stream().filter(m->first.equals(m.text)).findFirst().get().serverCreatedAtMillis);
                String second="پاسخ واقعی ✅";cb.send(group,second);action(pb,LoomGroupCoordinator.Action.SEND,LoomGroupCoordinator.Status.SENT);ca.refreshConversation(group);Conversation replied=message(pa,group,second);assertTrue(replied.rows.stream().anyMatch(m->second.equals(m.text)&&b.session.address.equals(m.senderAddress)&&m.serverCreatedAtMillis>0));
                assertArrayEquals(directA,a.directRecord());assertArrayEquals(directB,b.directRecord()); // no group worker writes into direct store
                ca.inspectContactDevices(b.session.address);LoomGroupCoordinator.DeviceChoice old=waitFor(pa.choices,x->x.status==LoomGroupCoordinator.Status.READY).choices.get(0);assertTrue(old.alreadyConfirmed);ca.pause();assertTrue(pa.clears.get()>0);ca.start();ready(pa);ca.create("stale selection",old.token);action(pa,LoomGroupCoordinator.Action.CREATE,LoomGroupCoordinator.Status.VERIFY_DEVICE);
            }
            Port reopened=new Port();try(LoomGroupCoordinator c=a.open(n,reopened)){c.start();Catalogue local=waitFor(reopened.catalogues,x->row(x,group)!=null);assertEquals("گروه واقعی",row(local,group).title);c.open(group);assertTrue(message(reopened,group,"پاسخ واقعی ✅").rows.stream().anyMatch(m->"پاسخ واقعی ✅".equals(m.text)&&m.serverCreatedAtMillis>0));c.inspectContactDevices(b.session.address);assertTrue(waitFor(reopened.choices,x->x.status==LoomGroupCoordinator.Status.READY).choices.get(0).alreadyConfirmed);assertArrayEquals(directA,a.directRecord());}

        }finally{HttpsURLConnection.setDefaultSSLSocketFactory(before);}
    }
}
