package io.loom.next.session;

import android.content.Context;
import io.loom.next.identity.DiscoveryVerifier;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Predicate;
import static org.junit.Assert.*;

/** Disposable second participant, using actual Android Keystore/SQLite and ORIGINAL MLS coordinator. */
public final class GroupPeerFixture implements AutoCloseable, LoomGroupCoordinator.Port {
    private final Context context;
    private final DiscoveryVerifier.Verified node;
    private final AccountEnrollment enrollment;
    private final LoomGroupCoordinator coordinator;
    public final String address, identityFingerprint, deviceFingerprint;
    private final BlockingQueue<List<LoomGroupCoordinator.GroupRow>> catalogues=new LinkedBlockingQueue<>();
    private final BlockingQueue<List<LoomGroupCoordinator.DeviceChoice>> choices=new LinkedBlockingQueue<>();
    private final BlockingQueue<LoomGroupCoordinator.ActionResult> actions=new LinkedBlockingQueue<>();
    private final BlockingQueue<Conversation> conversations=new LinkedBlockingQueue<>();
    private final BlockingQueue<LoomGroupCoordinator.Roster> rosters=new LinkedBlockingQueue<>();
    private static final class Conversation {
        final LoomGroupCoordinator.GroupRef group;final List<LoomGroupCoordinator.MessageRow> rows;final boolean ready;
        Conversation(LoomGroupCoordinator.GroupRef g,List<LoomGroupCoordinator.MessageRow> r,boolean c){group=g;rows=r;ready=c;}
    }
    public GroupPeerFixture(Context context,DiscoveryVerifier.Verified node,String username,String label)throws Exception{
        this.context=context;this.node=node;
        String namespace="group-"+UUID.randomUUID().toString().replace("-","");
        enrollment=new AccountEnrollment(new KeystoreVault(context,namespace,"group-ci-enrollment",64*1024),new AccountApi(node,node.nodeId));
        enrollment.prepareRegistrationIdentity(username);
        assertEquals(AccountEnrollment.State.ENROLLED,enrollment.registerDeferred(username,label,("disposable-mls-"+username).toCharArray(),"CI remote MLS").state);
        try(AccountEnrollment.DeviceContext mine=enrollment.openDeviceContext()){
            address=mine.session.address;identityFingerprint=mine.identityFingerprint;deviceFingerprint=mine.local.fingerprint;
        }
        coordinator=new LoomGroupCoordinator(context,node,node.nodeId,enrollment,Runnable::run,this);
        coordinator.start();coordinator.prepareDevice();
        action(LoomGroupCoordinator.Action.PREPARE,LoomGroupCoordinator.Status.READY);
    }
    public void confirmNative(String nativeAddress)throws Exception{
        // Test-only peer obtains independently known *public* material from the actual
        // disposable app enrollment. DeviceContext zeroes its transient seed buffers;
        // no recovery words or secret material enters UI assertions, logs or artifacts.
        AccountEnrollment nativeEnrollment=new AccountEnrollment(new KeystoreVault(context),new AccountApi(node,node.nodeId));
        String nativeIdentity,nativeKey,nativeFingerprint,nativeDevice;
        try(AccountEnrollment.DeviceContext actual=nativeEnrollment.openDeviceContext()){
            assertEquals(nativeAddress,actual.session.address);
            nativeIdentity=actual.session.identityId;nativeKey=actual.identityPublicKey;
            nativeFingerprint=actual.identityFingerprint;nativeDevice=actual.local.fingerprint;
        }
        String expectedDevice;
        try(AccountEnrollment.DeviceContext mine=enrollment.openDeviceContext();ChatApi chat=new ChatApi(node,node.nodeId,mine.session,mine.signingSeed)){
            ChatApi.Peer verified=chat.resolvePeer(nativeAddress);verified.requirePin(nativeIdentity,nativeKey);
            assertEquals(1,verified.devices.size());expectedDevice=verified.devices.get(0).fingerprint;assertEquals(nativeDevice,expectedDevice);
            new EncryptedChatStore(context,mine.session).pin(verified.address,verified.identityId,verified.publicKey,verified.nodeId);
        }
        coordinator.inspectContactDevices(nativeAddress);
        List<LoomGroupCoordinator.DeviceChoice> found=await(choices,r->r.size()==1);
        LoomGroupCoordinator.DeviceChoice d=found.get(0);
        assertEquals(nativeAddress,d.address);assertEquals(nativeFingerprint,d.identityFingerprint);assertEquals(expectedDevice,d.deviceFingerprint);
        coordinator.confirmDevice(d.token);action(LoomGroupCoordinator.Action.DEVICE_CONFIRM,LoomGroupCoordinator.Status.READY);
    }
    public void assertNoGroupBeforeCreation()throws Exception{
        catalogues.clear();
        coordinator.refreshCatalogue();
        List<LoomGroupCoordinator.GroupRow> rows=await(catalogues,r->true);
        assertTrue("Fresh authenticated peer must not have a pre-existing group",rows.isEmpty());
    }
    public LoomGroupCoordinator.GroupRef awaitWelcome(String expectedGroupKey)throws Exception{
        catalogues.clear();
        coordinator.refreshCatalogue();
        List<LoomGroupCoordinator.GroupRow> rows=await(catalogues,r->r.size()==1&&r.get(0).group!=null);
        LoomGroupCoordinator.GroupRow row=rows.get(0);
        assertEquals("Native and remote must open the same actual MLS group",expectedGroupKey,row.group.key());
        // Catalogue sync may already have verified and durably accepted the native
        // Welcome. Before that happens an unknown group must remain non-sendable.
        if(row.status==LoomGroupCoordinator.Status.WAITING_WELCOME){
            assertFalse(row.canSend);assertEquals(LoomGroupCoordinator.Role.NONE,row.role);
        }else{
            assertEquals(LoomGroupCoordinator.Status.READY,row.status);
            assertTrue(row.canSend);assertEquals(LoomGroupCoordinator.Role.MEMBER,row.role);
        }
        coordinator.open(row.group);
        await(conversations,c->c.group.equals(row.group)&&c.ready);
        return row.group;
    }
    public void awaitIncoming(LoomGroupCoordinator.GroupRef group,String text,String from)throws Exception{
        coordinator.refreshConversation(group);
        Conversation c=await(conversations,x->x.group.equals(group)&&x.rows.stream().anyMatch(m->text.equals(m.text)));
        LoomGroupCoordinator.MessageRow match=c.rows.stream().filter(m->text.equals(m.text)).findFirst().get();
        assertFalse(match.outgoing);assertEquals(from,match.senderAddress);assertEquals(LoomGroupCoordinator.Delivery.RECEIVED,match.delivery);
        assertTrue(match.sequence>0);
    }
    public void send(LoomGroupCoordinator.GroupRef group,String text)throws Exception{coordinator.send(group,text);action(LoomGroupCoordinator.Action.SEND,LoomGroupCoordinator.Status.SENT);}
    public LoomGroupCoordinator.Roster currentMembership(LoomGroupCoordinator.GroupRef group)throws Exception{
        rosters.clear();coordinator.openRoster(group);
        return await(rosters,r->group.equals(r.group)&&r.active&&r.status==LoomGroupCoordinator.Status.READY&&r.members.size()==2&&r.pending==null);
    }
    public void assertRemoved(LoomGroupCoordinator.GroupRef group,long priorEpoch,String expectedOwner)throws Exception{
        rosters.clear();coordinator.refreshRoster(group);
        LoomGroupCoordinator.Roster after=await(rosters,r->group.equals(r.group)&&!r.active&&r.epoch>priorEpoch&&r.status==LoomGroupCoordinator.Status.INACTIVE);
        assertEquals(LoomGroupCoordinator.Role.NONE,after.selfRole);assertFalse(after.canAdd);
        assertEquals(1,after.members.size());assertEquals(expectedOwner,after.members.get(0).address);assertEquals(LoomGroupCoordinator.Role.OWNER,after.members.get(0).role);assertTrue(after.members.stream().noneMatch(m->m.currentDevice||m.canRemove));
        // Real worker must reject staging/sending after applied authenticated removal.
        // A bounded queue or server challenge-quota backoff can first return BUSY.
        // This is not sufficient proof: retry only that explicit, unstaged refusal
        // until the actual worker supplies the definitive membership denial.
        coordinator.closeRoster();coordinator.closeConversation();
        actions.clear();long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(120);
        while(System.nanoTime()<deadline){
            coordinator.send(group,"synthetic removed-device rejection probe");
            LoomGroupCoordinator.ActionResult denied=null;
            while(System.nanoTime()<deadline){
                LoomGroupCoordinator.ActionResult response=actions.poll(250,TimeUnit.MILLISECONDS);
                if(response!=null&&response.action==LoomGroupCoordinator.Action.SEND&&group.equals(response.group)){denied=response;break;}
            }
            assertNotNull("Actual removed-device send refusal missing",denied);
            assertNull("Removed device must never stage a send operation",denied.operationId);
            if(denied.status==LoomGroupCoordinator.Status.VERIFY_DEVICE)return;
            assertEquals("Only an explicit unstaged BUSY may be retried",LoomGroupCoordinator.Status.BUSY,denied.status);
            long remaining=deadline-System.nanoTime();
            if(remaining<=0)break;
            TimeUnit.NANOSECONDS.sleep(Math.min(remaining,TimeUnit.SECONDS.toNanos(16)));
        }
        fail("Removed device never reached an authenticated membership denial");
    }
    @Override public void roster(LoomGroupCoordinator.Roster r){rosters.add(r);}
    private void action(LoomGroupCoordinator.Action a,LoomGroupCoordinator.Status s)throws Exception{await(actions,x->x.action==a&&x.status==s);}
    private static <T>T await(BlockingQueue<T> q,Predicate<T> predicate)throws Exception{
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(120);
        while(System.nanoTime()<end){T v=q.poll(250,TimeUnit.MILLISECONDS);if(v!=null&&predicate.test(v))return v;}
        throw new AssertionError("Expected actual remote MLS coordinator result missing");
    }
    @Override public void catalogue(List<LoomGroupCoordinator.GroupRow> r,LoomGroupCoordinator.Status s){if(s==LoomGroupCoordinator.Status.READY)catalogues.add(r);}
    @Override public void conversation(LoomGroupCoordinator.GroupRef g,List<LoomGroupCoordinator.MessageRow> r,boolean c,LoomGroupCoordinator.Status s){conversations.add(new Conversation(g,r,c));}
    @Override public void deviceChoices(String a,List<LoomGroupCoordinator.DeviceChoice> r,LoomGroupCoordinator.Status s){if(s==LoomGroupCoordinator.Status.READY)choices.add(r);}
    @Override public void action(LoomGroupCoordinator.ActionResult r){actions.add(r);}
    @Override public void clearSensitiveState(){}
    @Override public void close(){coordinator.close();}
}
