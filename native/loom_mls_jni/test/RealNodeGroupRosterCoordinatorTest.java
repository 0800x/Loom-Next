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
import java.util.concurrent.*;
import java.util.function.Predicate;
import static org.junit.Assert.*;

/** Actual UI-facing roster+confirmation coordinator over original native MLS and real Node. */
public final class RealNodeGroupRosterCoordinatorTest {
    private static final String ORIGIN="https://127.0.0.1:17483";
    private static final class Port implements LoomGroupCoordinator.Port {
        final BlockingQueue<List<LoomGroupCoordinator.GroupRow>> groups=new LinkedBlockingQueue<>();final BlockingQueue<List<LoomGroupCoordinator.DeviceChoice>> devices=new LinkedBlockingQueue<>();final BlockingQueue<LoomGroupCoordinator.Roster> rosters=new LinkedBlockingQueue<>();final BlockingQueue<LoomGroupCoordinator.RemovalConfirmation> confirmations=new LinkedBlockingQueue<>();final BlockingQueue<LoomGroupCoordinator.ActionResult> actions=new LinkedBlockingQueue<>();
        public void catalogue(List<LoomGroupCoordinator.GroupRow> rows,LoomGroupCoordinator.Status s){if(s==LoomGroupCoordinator.Status.READY)groups.add(rows);}
        public void conversation(LoomGroupCoordinator.GroupRef g,List<LoomGroupCoordinator.MessageRow> rows,boolean canSend,LoomGroupCoordinator.Status s){}
        public void deviceChoices(String address,List<LoomGroupCoordinator.DeviceChoice> choices,LoomGroupCoordinator.Status s){if(s==LoomGroupCoordinator.Status.READY)devices.add(choices);}
        public void roster(LoomGroupCoordinator.Roster roster){rosters.add(roster);}
        public void removalConfirmation(LoomGroupCoordinator.RemovalConfirmation confirmation){confirmations.add(confirmation);}
        public void action(LoomGroupCoordinator.ActionResult result){actions.add(result);}
        public void clearSensitiveState(){}
    }
    private static <T>T waitFor(BlockingQueue<T> q,Predicate<T> p)throws Exception{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(25);for(;;){long left=end-System.nanoTime();if(left<=0)throw new AssertionError("Missing real roster callback");T v=q.poll(left,TimeUnit.NANOSECONDS);if(v==null)throw new AssertionError("Missing real roster callback");if(p.test(v))return v;}}
    private static LoomGroupCoordinator.ActionResult action(Port p,LoomGroupCoordinator.Action a,LoomGroupCoordinator.Status s)throws Exception{return waitFor(p.actions,x->x.action==a&&x.status==s);}
    private static LoomGroupCoordinator.Member byAddress(LoomGroupCoordinator.Roster r,String address){for(LoomGroupCoordinator.Member m:r.members)if(address.equals(m.address))return m;return null;}
    private static boolean containsGroup(List<LoomGroupCoordinator.GroupRow> rows,LoomGroupCoordinator.GroupRef ref){return rows.stream().anyMatch(x->ref.equals(x.group));}
    @Test public void actualRosterExplicitAddAndRemovalConfirmation()throws Exception{
        assertEquals(ORIGIN,System.getenv("LOOM_TEST_NODE_URL"));Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();KeyStore trust=KeyStore.getInstance("PKCS12");try(InputStream in=Files.newInputStream(Path.of(System.getenv("LOOM_TEST_NODE_TRUSTSTORE")))){trust.load(in,"changeit".toCharArray());}TrustManagerFactory managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());managers.init(trust);SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(null,managers.getTrustManagers(),null);SSLSocketFactory before=HttpsURLConnection.getDefaultSSLSocketFactory();HttpsURLConnection.setDefaultSSLSocketFactory(ssl.getSocketFactory());
        try{JSONObject raw=new JSONObject(NodeTransport.fetchDiscovery(ORIGIN));DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(ORIGIN,raw.getString("endpoint"),raw.getString("protocol"),raw.getString("nodeId"),raw.getString("publicKey"),raw.getString("signature"));AccountApi api=new AccountApi(n,n.nodeId);RealNodeGroupCoordinatorTest.Person a=new RealNodeGroupCoordinatorTest.Person(context,api,"rosteralice"),b=new RealNodeGroupCoordinatorTest.Person(context,api,"rosterbob");a.confirmDirectRoot(n,b);b.confirmDirectRoot(n,a);byte[] directA=a.directRecord(),directB=b.directRecord();Port pa=new Port(),pb=new Port();
            try(LoomGroupCoordinator ca=new LoomGroupCoordinator(context,n,n.nodeId,a.enrollment,Runnable::run,pa);LoomGroupCoordinator cb=new LoomGroupCoordinator(context,n,n.nodeId,b.enrollment,Runnable::run,pb)){
                ca.start();cb.start();waitFor(pa.groups,x->true);waitFor(pb.groups,x->true);ca.create("actual roster",null);LoomGroupCoordinator.GroupRef group=action(pa,LoomGroupCoordinator.Action.CREATE,LoomGroupCoordinator.Status.CREATED).group;ca.openRoster(group);
                LoomGroupCoordinator.Roster solo=waitFor(pa.rosters,r->r.canAdd&&r.members.size()==1);assertEquals(LoomGroupCoordinator.Role.OWNER,solo.selfRole);LoomGroupCoordinator.Member self=solo.members.get(0);assertTrue(self.currentDevice&&self.identityKnown);assertFalse(self.canRemove);assertNull(self.token);assertEquals(a.session.address,self.address);assertNotNull(self.deviceFingerprint);assertNotNull(self.mlsFingerprint);
                ca.inspectContactDevices(b.session.address);cb.inspectContactDevices(a.session.address);String ab=waitFor(pa.devices,x->!x.isEmpty()).get(0).token,ba=waitFor(pb.devices,x->!x.isEmpty()).get(0).token;
                ca.addMember(group,ab);action(pa,LoomGroupCoordinator.Action.ADD_MEMBER,LoomGroupCoordinator.Status.VERIFY_DEVICE);ca.confirmDevice(ab);cb.confirmDevice(ba);action(pa,LoomGroupCoordinator.Action.DEVICE_CONFIRM,LoomGroupCoordinator.Status.READY);action(pb,LoomGroupCoordinator.Action.DEVICE_CONFIRM,LoomGroupCoordinator.Status.READY);
                ca.addMember(group,ab);action(pa,LoomGroupCoordinator.Action.ADD_MEMBER,LoomGroupCoordinator.Status.QUEUED);action(pa,LoomGroupCoordinator.Action.ADD_MEMBER,LoomGroupCoordinator.Status.UPDATED);LoomGroupCoordinator.Roster owner=waitFor(pa.rosters,r->r.canAdd&&r.members.size()==2);assertEquals(2,owner.epoch);LoomGroupCoordinator.Member target=byAddress(owner,b.session.address);assertNotNull(target);assertEquals(LoomGroupCoordinator.Role.MEMBER,target.role);assertTrue(target.identityKnown&&target.canRemove);assertNotNull(target.token);assertNotNull(target.identityFingerprint);assertNotNull(target.deviceFingerprint);assertFalse(target.id.contains(b.session.deviceId));
                cb.refreshCatalogue();waitFor(pb.groups,x->containsGroup(x,group));cb.openRoster(group);LoomGroupCoordinator.Roster member=waitFor(pb.rosters,r->r.active&&r.members.size()==2&&r.status==LoomGroupCoordinator.Status.READY);assertEquals(LoomGroupCoordinator.Role.MEMBER,member.selfRole);assertFalse(member.canAdd);assertTrue(member.members.stream().noneMatch(m->m.canRemove||m.token!=null));cb.prepareRemoval(group,target.token);action(pb,LoomGroupCoordinator.Action.PREPARE_REMOVE,LoomGroupCoordinator.Status.VERIFY_DEVICE);
                // No network mutation just from requesting confirmation, and raw row token is not a confirmation.
                ca.confirmRemoval(group,target.token);action(pa,LoomGroupCoordinator.Action.REMOVE_MEMBER,LoomGroupCoordinator.Status.VERIFY_DEVICE);
                ca.prepareRemoval(group,target.token);LoomGroupCoordinator.RemovalConfirmation abandoned=waitFor(pa.confirmations,r->r.group.equals(group));assertEquals(target.id,abandoned.member.id);assertEquals(target.mlsFingerprint,abandoned.member.mlsFingerprint);assertNotEquals(target.token,abandoned.token);assertNull(abandoned.member.token);ca.closeRoster();pa.rosters.clear();ca.openRoster(group);LoomGroupCoordinator.Roster reopened=waitFor(pa.rosters,r->r.members.size()==2&&r.canAdd);assertEquals(2,reopened.epoch);LoomGroupCoordinator.Member newTarget=byAddress(reopened,b.session.address);assertNotEquals(target.token,newTarget.token);ca.confirmRemoval(group,abandoned.token);action(pa,LoomGroupCoordinator.Action.REMOVE_MEMBER,LoomGroupCoordinator.Status.VERIFY_DEVICE);
                ca.prepareRemoval(group,newTarget.token);LoomGroupCoordinator.RemovalConfirmation confirmation=waitFor(pa.confirmations,r->r.group.equals(group));assertNotEquals(abandoned.token,confirmation.token);ca.refreshRoster(group);LoomGroupCoordinator.Roster beforeRemove=waitFor(pa.rosters,r->r.members.size()==2&&r.canAdd);assertEquals(2,beforeRemove.epoch);
                ca.confirmRemoval(group,confirmation.token);action(pa,LoomGroupCoordinator.Action.REMOVE_MEMBER,LoomGroupCoordinator.Status.QUEUED);action(pa,LoomGroupCoordinator.Action.REMOVE_MEMBER,LoomGroupCoordinator.Status.UPDATED);LoomGroupCoordinator.Roster after=waitFor(pa.rosters,r->r.members.size()==1&&r.canAdd&&r.epoch==3);assertEquals(LoomGroupCoordinator.Role.OWNER,after.selfRole);assertNull(after.pending);
                ca.confirmRemoval(group,confirmation.token);action(pa,LoomGroupCoordinator.Action.REMOVE_MEMBER,LoomGroupCoordinator.Status.VERIFY_DEVICE);cb.refreshRoster(group);LoomGroupCoordinator.Roster removed=waitFor(pb.rosters,r->!r.active&&r.epoch==3);assertEquals(LoomGroupCoordinator.Role.NONE,removed.selfRole);assertFalse(removed.canAdd);assertTrue(removed.members.stream().noneMatch(m->m.canRemove));
                assertArrayEquals(directA,a.directRecord());assertArrayEquals(directB,b.directRecord());
            }
        }finally{HttpsURLConnection.setDefaultSSLSocketFactory(before);}
    }
}
