/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;

import android.content.Context;
import io.loom.next.identity.DiscoveryVerifier;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Genuine group controller, deliberately separate from Direct-v1. One short-lived actual
 * enrollment/MLS worker lease per queued operation; UI receives only safe text/status and
 * explicit device fingerprints. No group media/invite/admin/call or fake success. */
public final class LoomGroupCoordinator implements AutoCloseable {
    public enum Status { READY, WAITING_WELCOME, CATCHING_UP, LOCAL_ONLY, INACTIVE, RETRY_PENDING, VERIFY_DEVICE, FAILED, BUSY, QUEUED, SENT, CREATED, UPDATED }
    public enum Action { PREPARE, REFRESH, DEVICE_CONFIRM, CREATE, SEND, READ, RETRY, MEMBERS, ADD_MEMBER, PREPARE_REMOVE, REMOVE_MEMBER }
    public enum Role { OWNER, ADMIN, MEMBER, NONE }
    public enum Delivery { RECEIVED, SENT, READ, QUEUED, FAILED }
    /** Typed group route, not a Direct conversation ID. Cannot be constructed from arbitrary UI string. */
    public static final class GroupRef {
        private final String raw;
        private GroupRef(String id){if(id==null||!id.matches("[A-Za-z0-9_-]{1,128}")||id.startsWith("conv_")||Arrays.asList("devices","invites","key-packages").contains(id))throw new IllegalArgumentException("Invalid MLS group route");raw=id;}
        public String key(){return "mls:"+raw;}
        @Override public boolean equals(Object o){return o instanceof GroupRef&&raw.equals(((GroupRef)o).raw);}
        @Override public int hashCode(){return raw.hashCode();}
    }
    public static final class GroupRow {
        public final GroupRef group;public final String title,preview;public final long lastServerCreatedAtMillis;public final Status status;public final Role role;public final boolean canSend,hasUnread,unreadUncertain;public final int pendingCount,failedCount,unreadIncomingCount;
        private GroupRow(GroupRef group,String title,String preview,long lastTime,Status status,Role role,boolean canSend,boolean hasUnread,boolean unreadUncertain,int unreadCount,int pending,int failed){this.group=group;this.title=title;this.preview=preview;this.lastServerCreatedAtMillis=lastTime;this.status=status;this.role=role;this.canSend=canSend;this.hasUnread=hasUnread;this.unreadUncertain=unreadUncertain;unreadIncomingCount=unreadCount;pendingCount=pending;failedCount=failed;}
    }
    public static final class MessageRow {
        public final String id,text,senderAddress;public final long sequence,serverCreatedAtMillis;public final boolean outgoing,unsupported;public final Delivery delivery;
        private MessageRow(LoomGroupWorker.Message m,String address,Delivery delivery){id="mls-message:"+m.operationId;text=m.text;senderAddress=address;sequence=m.sequence;serverCreatedAtMillis=m.serverCreatedAtMillis;outgoing=m.outgoing;unsupported=m.unsupported;this.delivery=delivery;}
    }
    public static final class DeviceChoice {
        public final String token,address,displayName,identityFingerprint,deviceFingerprint;public final boolean alreadyConfirmed;
        private DeviceChoice(String token,GroupTrustStore.Candidate c){this.token=token;address=c.address;displayName=c.displayName;identityFingerprint=c.identityFingerprint;deviceFingerprint=c.deviceFingerprint;alreadyConfirmed=c.alreadyConfirmed;}
    }
    public enum MembershipAction { ADD, REMOVE, CHANGE }
    public enum PendingStage { STAGED, AWAITING_ECHO }
    public static final class Member {
        public final String id,token,address,identityFingerprint,deviceFingerprint,mlsFingerprint;public final Role role;public final boolean currentDevice,identityKnown,canRemove;
        private Member(LoomGroupWorker.RosterMember m,String token,boolean canRemove){id=m.id;this.token=token;address=m.address;identityFingerprint=m.identityFingerprint;deviceFingerprint=m.deviceFingerprint;mlsFingerprint=m.mlsFingerprint;role=Role.valueOf(m.certificate.role.toUpperCase(Locale.ROOT));currentDevice=m.currentDevice;identityKnown=m.identityKnown;this.canRemove=canRemove;}
    }
    public static final class PendingMembership {
        public final MembershipAction action;public final PendingStage stage;public final String operation,address,deviceFingerprint,mlsFingerprint;
        private PendingMembership(LoomGroupWorker.PendingMembership p){action=MembershipAction.valueOf(p.kind);stage=PendingStage.valueOf(p.stage);operation=p.operation;address=p.target==null?null:p.target.address;deviceFingerprint=p.target==null?null:p.target.deviceFingerprint;mlsFingerprint=p.target==null?null:p.target.mlsFingerprint;}
    }
    public static final class Roster {
        public final GroupRef group;public final String title;public final long epoch,revision;public final Role selfRole;public final boolean active,canAdd;public final Status status;public final List<Member> members;public final PendingMembership pending;
        private Roster(GroupRef group,String title,long epoch,long revision,Role role,boolean active,boolean canAdd,Status status,List<Member> members,PendingMembership pending){this.group=group;this.title=title;this.epoch=epoch;this.revision=revision;selfRole=role;this.active=active;this.canAdd=canAdd;this.status=status;this.members=Collections.unmodifiableList(new ArrayList<>(members));this.pending=pending;}
    }
    public static final class RemovalConfirmation {
        public final GroupRef group;public final String token;public final Member member;public final long epoch,revision;
        private RemovalConfirmation(GroupRef group,String token,Member member,long epoch,long revision){this.group=group;this.token=token;this.member=member;this.epoch=epoch;this.revision=revision;}
    }
    public static final class ActionResult {
        public final Action action;public final Status status;public final GroupRef group;public final String operationId,deviceToken;
        private ActionResult(Action a,Status s,GroupRef g,String operation,String token){action=a;status=s;group=g;operationId=operation;deviceToken=token;}
    }
    public interface Port {
        void catalogue(List<GroupRow> rows,Status status);
        void conversation(GroupRef group,List<MessageRow> messages,boolean canSend,Status status);
        void deviceChoices(String address,List<DeviceChoice> choices,Status status);
        void action(ActionResult result);
        void clearSensitiveState();
        default void roster(Roster roster){}
        default void removalConfirmation(RemovalConfirmation confirmation){}
    }
    private static final long CHOICE_TTL_NANOS=TimeUnit.MINUTES.toNanos(2);
    private static final class Choice {final GroupTrustStore.Candidate candidate;final long expires,epoch;String confirmedDevice;Choice(GroupTrustStore.Candidate c,long epoch){candidate=c;this.epoch=epoch;expires=System.nanoTime()+CHOICE_TTL_NANOS;}}
    private final Context context;private final DiscoveryVerifier.Verified node;private final String nodePin;private final AccountEnrollment enrollment;private final Executor callbacks;private final Port port;
    private final ThreadPoolExecutor executor=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(8),r->{Thread t=new Thread(r,"Loom MLS worker");t.setDaemon(true);return t;});
    private final ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor(r->{Thread t=new Thread(r,"Loom MLS sync timer");t.setDaemon(true);return t;});
    private final AtomicBoolean active=new AtomicBoolean(),closed=new AtomicBoolean(),tickQueued=new AtomicBoolean();private final AtomicLong generation=new AtomicLong(),backoffUntil=new AtomicLong(),rosterNavigation=new AtomicLong();
    private volatile GroupRef selected,rosterSelected;private final Map<String,Choice> choices=new HashMap<>(); // worker only
    private static final class SyncEvidence {final long epoch,cursor;final Status status;SyncEvidence(long e,long c,Status s){epoch=e;cursor=c;status=s;}}
    private static final class MemberChoice {final GroupRef group;final GroupApi.Member certificate;final String id;final long epoch,revision,generation,navigation,expires;MemberChoice(GroupRef g,LoomGroupWorker.RosterMember m,long epoch,long revision,long gen,long nav){group=g;certificate=m.certificate;id=m.id;this.epoch=epoch;this.revision=revision;generation=gen;navigation=nav;expires=System.nanoTime()+CHOICE_TTL_NANOS;}}
    private static final class RemovalChoice {final MemberChoice member;final long expires;RemovalChoice(MemberChoice m){member=m;expires=System.nanoTime()+CHOICE_TTL_NANOS;}}
    private final Map<String,MemberChoice> memberChoices=new HashMap<>();private final Map<String,RemovalChoice> removalChoices=new HashMap<>();
    private final Map<GroupRef,SyncEvidence> syncEvidence=new HashMap<>();private int roundRobin;private String boundScope;
    private void recordSync(GroupRef group,long epoch,long cursor,Status status){syncEvidence.put(group,new SyncEvidence(epoch,cursor,status));}

    public LoomGroupCoordinator(Context c,DiscoveryVerifier.Verified node,String confirmedPin,AccountEnrollment enrollment,Executor callbackExecutor,Port port){
        if(!DiscoveryVerifier.matchesPin(node,confirmedPin))throw new SecurityException("Group node pin required");context=c.getApplicationContext();this.node=node;nodePin=confirmedPin;this.enrollment=Objects.requireNonNull(enrollment);callbacks=Objects.requireNonNull(callbackExecutor);this.port=Objects.requireNonNull(port);
        timer.scheduleWithFixedDelay(()->{if(active.get()&&!closed.get()&&!backingOff()&&tickQueued.compareAndSet(false,true)){long epoch=generation.get();if(!submit(epoch,()->{try{GroupRef roster=rosterSelected,g=selected;if(roster!=null)refreshRosterJob(epoch,roster,rosterNavigation.get());else if(g==null)refreshCatalogueJob(epoch,true);else refreshConversationJob(epoch,g,false);}finally{tickQueued.set(false);}})){tickQueued.set(false);}}},8,12,TimeUnit.SECONDS);
    }
    /** Foreground only. UI calls pause/close before signout or account navigation; stale callbacks are discarded. */
    public void start(){if(closed.get())return;if(active.compareAndSet(false,true)){generation.incrementAndGet();refreshCatalogue();}}
    public void pause(){active.set(false);generation.incrementAndGet();selected=null;rosterSelected=null;rosterNavigation.incrementAndGet();executor.getQueue().clear();tickQueued.set(false);long epoch=generation.get();callbacks.execute(()->{if(generation.get()==epoch&&!active.get())port.clearSensitiveState();});}
    @Override public void close(){if(!closed.compareAndSet(false,true))return;pause();timer.shutdownNow();executor.shutdownNow();}
    private boolean current(long epoch){return active.get()&&!closed.get()&&generation.get()==epoch;}
    private boolean submit(long epoch,Runnable job){if(!current(epoch))return false;try{executor.execute(()->{if(current(epoch))job.run();});return true;}catch(RejectedExecutionException full){return false;}}
    private void deliver(long epoch,Runnable output){callbacks.execute(()->{if(current(epoch))output.run();});}
    private void emit(long epoch,Action action,Status status,GroupRef group,String operation,String token){deliver(epoch,()->port.action(new ActionResult(action,status,group,operation,token)));}
    private boolean backingOff(){long until=backoffUntil.get();return until!=0&&until-System.nanoTime()>0;}
    private void enqueue(long epoch,Action action,GroupRef group,Runnable job){if(backingOff()||!submit(epoch,job))emit(epoch,action,Status.BUSY,group,null,null);}
    private LoomGroupWorker worker()throws Exception{LoomGroupWorker w=LoomGroupWorker.openStored(context,node,nodePin,enrollment);String scope=w.custodyBinding();if(boundScope==null)boundScope=scope;else if(!boundScope.equals(scope)){w.close();throw new SecurityException("Group controller enrollment changed");}return w;}
    private boolean recordRateLimit(Throwable e){boolean limited=e instanceof GroupApi.HttpError&&((GroupApi.HttpError)e).status==429||e instanceof AccountApi.HttpError&&((AccountApi.HttpError)e).status==429||e instanceof ChatApi.HttpError&&((ChatApi.HttpError)e).status==429;if(limited)backoffUntil.set(System.nanoTime()+TimeUnit.SECONDS.toNanos(15));return limited;}
    private Status error(Throwable e){if(recordRateLimit(e))return Status.BUSY;if(e instanceof SecurityException)return Status.VERIFY_DEVICE;if(e instanceof LoomGroupWorker.CatchUpRequired)return Status.CATCHING_UP;if(e instanceof IOException)return Status.LOCAL_ONLY;return Status.FAILED;}
    private static String preview(String text){if(text==null)return null;int points=text.codePointCount(0,text.length());return points>160?text.substring(0,text.offsetByCodePoints(0,160)):text;}
    public void refreshCatalogue(){long epoch=generation.get();enqueue(epoch,Action.REFRESH,null,()->refreshCatalogueJob(epoch,true));}
    private void refreshCatalogueJob(long epoch,boolean prepare){
        if(backingOff()){emit(epoch,Action.REFRESH,Status.BUSY,null,null,null);return;}
        try(LoomGroupWorker w=worker()){
            Set<String> remote=null;Status overall=Status.READY;try{if(prepare)w.prepareDeviceSlice(2);remote=new LinkedHashSet<>(w.groups());}catch(Exception e){overall=error(e);}
            // Group inboxes are device-specific. Poll one bounded group slice per catalogue tick,
            // not all groups under one long enrollment lease. Unknown Welcome stays pending.
            if(remote!=null&&!remote.isEmpty()&&!backingOff()){
                Map<String,LoomGroupWorker.LocalGroup> localById=new HashMap<>();for(LoomGroupWorker.LocalGroup local:w.localGroups())localById.put(local.id,local);
                List<GroupRef> candidates=new ArrayList<>();for(String id:remote)try{LoomGroupWorker.LocalGroup local=localById.get(id);if(local==null||local.active||local.awaitingEcho)candidates.add(new GroupRef(id));}catch(IllegalArgumentException ignored){}
                if(!candidates.isEmpty()){GroupRef next=candidates.get(Math.floorMod(roundRobin++,candidates.size()));try{boolean complete=w.syncSlice(next.raw);recordSync(next,epoch,w.cursor(next.raw),complete?Status.READY:Status.CATCHING_UP);}catch(Exception failed){recordSync(next,epoch,w.cursor(next.raw),error(failed));}}
            }
            Map<GroupRef,GroupRow> rows=new LinkedHashMap<>();for(LoomGroupWorker.LocalGroup local:w.localGroups()){
                GroupRef ref=new GroupRef(local.id);List<LoomGroupWorker.Message> history=w.latestHistory(local.id,16);String last=history.isEmpty()?null:preview(history.get(history.size()-1).text);LoomGroupWorker.UnreadProjection unread=w.unreadIncoming(local.id,local.read);SyncEvidence evidence=syncEvidence.get(ref);boolean known=evidence!=null&&evidence.epoch==epoch&&evidence.cursor==local.cursor&&evidence.status==Status.READY;boolean unreadUncertain=unread.uncertain||local.active&&!known;
                int pending=0,failed=0;for(LoomGroupWorker.PendingProjection p:w.pendingMessages(local.id)){if(p.failed)failed++;else pending++;}
                boolean listed=remote!=null&&remote.contains(local.id);Status state=local.pending?Status.RETRY_PENDING:local.awaitingEcho?Status.CATCHING_UP:!local.active?Status.INACTIVE:remote==null?Status.LOCAL_ONLY:!listed?Status.INACTIVE:known?Status.READY:evidence!=null&&evidence.epoch==epoch&&evidence.status!=Status.READY?evidence.status:Status.CATCHING_UP;boolean send=state==Status.READY&&known;
                rows.put(ref,new GroupRow(ref,local.title,last,history.isEmpty()?0:history.get(history.size()-1).serverCreatedAtMillis,state,local.role==null?Role.NONE:Role.valueOf(local.role.toUpperCase(Locale.ROOT)),send,unread.incoming>0,unreadUncertain,unread.incoming,pending,failed));}
            if(remote!=null)for(String id:remote){try{GroupRef ref=new GroupRef(id);if(!rows.containsKey(ref))rows.put(ref,new GroupRow(ref,null,null,0,Status.WAITING_WELCOME,Role.NONE,false,false,true,0,0,0));}catch(IllegalArgumentException unsupported){/* never route a direct/reserved ID */}}
            List<GroupRow> snapshot=Collections.unmodifiableList(new ArrayList<>(rows.values()));Status result=overall;deliver(epoch,()->port.catalogue(snapshot,result));
        }catch(Exception|LinkageError failure){deliver(epoch,()->port.catalogue(Collections.emptyList(),error(failure)));}
    }
    /** Real preparation: register native signer and replenish bounded key package stock. */
    public void prepareDevice(){long epoch=generation.get();enqueue(epoch,Action.PREPARE,null,()->{try(LoomGroupWorker w=worker()){w.prepareDevice();emit(epoch,Action.PREPARE,Status.READY,null,null,null);}catch(Exception|LinkageError failure){emit(epoch,Action.PREPARE,error(failure),null,null,null);}if(current(epoch))refreshCatalogueJob(epoch,false);});}
    public void inspectContactDevices(String address){long epoch=generation.get();enqueue(epoch,Action.DEVICE_CONFIRM,null,()->{
        try(LoomGroupWorker w=worker()){choices.clear();List<DeviceChoice> result=new ArrayList<>();for(GroupTrustStore.Candidate c:w.inspectContactDevices(address)){String token=UUID.randomUUID().toString();choices.put(token,new Choice(c,epoch));result.add(new DeviceChoice(token,c));}List<DeviceChoice> snapshot=Collections.unmodifiableList(result);deliver(epoch,()->port.deviceChoices(address,snapshot,Status.READY));}
        catch(Exception|LinkageError failure){choices.clear();deliver(epoch,()->port.deviceChoices(address,Collections.emptyList(),error(failure)));}});}
    private Choice choice(String token,long epoch)throws Exception{Choice c=choices.get(token);if(c==null||c.epoch!=epoch||!current(epoch)||System.nanoTime()-c.expires>=0)throw new SecurityException("Device selection expired");return c;}
    /** Must be called only after user explicitly selects/confirms the displayed device fingerprint. */
    public void confirmDevice(String token){long epoch=generation.get();enqueue(epoch,Action.DEVICE_CONFIRM,null,()->{try(LoomGroupWorker w=worker()){Choice c=choice(token,epoch);c.confirmedDevice=w.confirmContactDevice(c.candidate);emit(epoch,Action.DEVICE_CONFIRM,Status.READY,null,null,token);}catch(Exception|LinkageError failure){choices.remove(token);emit(epoch,Action.DEVICE_CONFIRM,error(failure),null,null,null);}});}
    /** Null token = explicitly chosen solo group. Other choice requires exact confirmed token. */
    public void create(String title,String confirmedDeviceToken){long epoch=generation.get();enqueue(epoch,Action.CREATE,null,()->{GroupRef staged=null;try(LoomGroupWorker w=worker()){
        String device=null;if(confirmedDeviceToken!=null){Choice c=choice(confirmedDeviceToken,epoch);if(c.confirmedDevice==null)throw new SecurityException("Device confirmation required");device=c.confirmedDevice;w.confirmContactDevice(c.candidate);choices.remove(confirmedDeviceToken);}
        staged=new GroupRef(w.queueCreate(title,device));try{w.drain();emit(epoch,Action.CREATE,Status.CREATED,staged,null,null);}catch(Exception failed){recordRateLimit(failed);boolean pending=true;try{pending=false;for(LoomGroupWorker.LocalGroup local:w.localGroups())if(local.id.equals(staged.raw)&&local.pending)pending=true;}catch(Exception uncertain){pending=true;}emit(epoch,Action.CREATE,pending?Status.RETRY_PENDING:Status.FAILED,staged,null,null);}
    }catch(Exception|LinkageError failure){emit(epoch,Action.CREATE,staged==null?error(failure):Status.RETRY_PENDING,staged,null,null);}if(current(epoch))refreshCatalogueJob(epoch,false);});}
    /** Group details use the same verified checkpoint as message membership; no server roster-only UI. */
    public void openRoster(GroupRef group){Objects.requireNonNull(group);rosterNavigation.incrementAndGet();rosterSelected=group;refreshRoster(group);}
    public void closeRoster(){rosterSelected=null;rosterNavigation.incrementAndGet();}
    public void refreshRoster(GroupRef group){Objects.requireNonNull(group);long epoch=generation.get(),nav=rosterNavigation.get();enqueue(epoch,Action.MEMBERS,group,()->refreshRosterJob(epoch,group,nav));}
    private boolean rosterCurrent(GroupRef group,long nav){return group.equals(rosterSelected)&&rosterNavigation.get()==nav;}
    private String memberToken(GroupRef group,LoomGroupWorker.RosterMember m,LoomGroupWorker.RosterSnapshot snap,long gen,long nav){
        long now=System.nanoTime();for(Iterator<Map.Entry<String,MemberChoice>> i=memberChoices.entrySet().iterator();i.hasNext();){MemberChoice c=i.next().getValue();if(c.generation!=gen||c.navigation!=nav||now-c.expires>=0||c.group.equals(group)&&(c.epoch!=snap.state.epoch||c.revision!=snap.state.revision))i.remove();}
        for(Map.Entry<String,MemberChoice> item:memberChoices.entrySet()){MemberChoice c=item.getValue();if(c.group.equals(group)&&c.id.equals(m.id)&&c.certificate.same(m.certificate))return item.getKey();}
        if(memberChoices.size()>=1024)throw new IllegalStateException("Group selection limit");String token=UUID.randomUUID().toString();memberChoices.put(token,new MemberChoice(group,m,snap.state.epoch,snap.state.revision,gen,nav));return token;
    }
    private static Role selfRole(LoomGroupWorker.RosterSnapshot r){return r.selfRole==null?Role.NONE:Role.valueOf(r.selfRole.toUpperCase(Locale.ROOT));}
    private Roster projectRoster(GroupRef group,LoomGroupWorker.RosterSnapshot snap,Status status,long gen,long nav){
        if(snap.pending!=null)status=snap.pending.stage.equals("STAGED")?Status.RETRY_PENDING:Status.CATCHING_UP;else if(snap.state==null&&status==Status.READY)status=Status.WAITING_WELCOME;else if(snap.state!=null&&!snap.active)status=Status.INACTIVE;
        boolean manage=snap.canManage&&status==Status.READY;List<Member> members=new ArrayList<>();for(LoomGroupWorker.RosterMember m:snap.members){boolean remove=manage&&m.removable;members.add(new Member(m,remove?memberToken(group,m,snap,gen,nav):null,remove));}
        return new Roster(group,snap.state==null?null:snap.state.title,snap.state==null?0:snap.state.epoch,snap.state==null?0:snap.state.revision,selfRole(snap),snap.active,manage,status,members,snap.pending==null?null:new PendingMembership(snap.pending));
    }
    private void refreshRosterJob(long epoch,GroupRef group,long nav){
        if(!rosterCurrent(group,nav))return;
        if(backingOff()){emit(epoch,Action.MEMBERS,Status.BUSY,group,null,null);return;}
        try(LoomGroupWorker w=worker()){
            boolean caughtUp=false;Status status=Status.READY;try{caughtUp=w.syncSlice(group.raw);if(!caughtUp)status=Status.CATCHING_UP;}catch(Exception failure){status=error(failure);}
            LoomGroupWorker.RosterSnapshot snapshot;try{snapshot=w.roster(group.raw,caughtUp);}catch(Exception failed){status=error(failed);snapshot=w.roster(group.raw,false);}
            Roster row=projectRoster(group,snapshot,status,epoch,nav);deliver(epoch,()->{if(rosterCurrent(group,nav))port.roster(row);});
        }catch(Exception|LinkageError failure){Roster row=new Roster(group,null,0,0,Role.NONE,false,false,error(failure),Collections.emptyList(),null);deliver(epoch,()->{if(rosterCurrent(group,nav))port.roster(row);});}
    }
    private MemberChoice requireMemberChoice(GroupRef group,String token,long epoch,long nav)throws Exception{MemberChoice c=memberChoices.get(token);if(c==null||!c.group.equals(group)||c.generation!=epoch||c.navigation!=nav||!current(epoch)||System.nanoTime()-c.expires>=0)throw new SecurityException("Membership selection expired");return c;}
    /** Step 1: actual current owner/admin/checkpoint revalidation; never stage a removal yet. */
    public void prepareRemoval(GroupRef group,String memberToken){Objects.requireNonNull(group);long epoch=generation.get(),nav=rosterNavigation.get();enqueue(epoch,Action.PREPARE_REMOVE,group,()->{
        try(LoomGroupWorker w=worker()){if(!rosterCurrent(group,nav))throw new SecurityException("Group roster closed");MemberChoice c=requireMemberChoice(group,memberToken,epoch,nav);if(!w.syncSlice(group.raw))throw new LoomGroupWorker.CatchUpRequired();LoomGroupWorker.RosterSnapshot snap=w.roster(group.raw,true);
            if(!snap.canManage||snap.state==null||snap.state.epoch!=c.epoch||snap.state.revision!=c.revision)throw new SecurityException("Group roster changed; review again");LoomGroupWorker.RosterMember target=null;for(LoomGroupWorker.RosterMember m:snap.members)if(m.id.equals(c.id)&&m.certificate.same(c.certificate)&&m.removable)target=m;
            if(target==null)throw new SecurityException("Group removal not authorized");removalChoices.entrySet().removeIf(x->x.getValue().member.generation!=epoch||x.getValue().member.navigation!=nav||System.nanoTime()-x.getValue().expires>=0);if(removalChoices.size()>=32)throw new IllegalStateException("Too many removal confirmations");String confirmation=UUID.randomUUID().toString();removalChoices.put(confirmation,new RemovalChoice(c));RemovalConfirmation result=new RemovalConfirmation(group,confirmation,new Member(target,null,true),c.epoch,c.revision);
            deliver(epoch,()->{if(rosterCurrent(group,nav))port.removalConfirmation(result);});emit(epoch,Action.PREPARE_REMOVE,Status.READY,group,null,null);
        }catch(Exception|LinkageError failure){emit(epoch,Action.PREPARE_REMOVE,error(failure),group,null,null);}});}
    /** Step 2: call only from explicit confirmation positive action. One-time token never accepts
     * raw device IDs, and exact group/epoch/revision/target certificate is checked again. */
    public void confirmRemoval(GroupRef group,String confirmationToken){Objects.requireNonNull(group);long epoch=generation.get(),nav=rosterNavigation.get();enqueue(epoch,Action.REMOVE_MEMBER,group,()->{String staged=null;
        try(LoomGroupWorker w=worker()){RemovalChoice removal=removalChoices.remove(confirmationToken);if(removal==null||!rosterCurrent(group,nav)||!group.equals(removal.member.group)||removal.member.generation!=epoch||removal.member.navigation!=nav||System.nanoTime()-removal.expires>=0)throw new SecurityException("Removal confirmation expired");MemberChoice c=removal.member;
            staged=w.queueRemoveConfirmedDevice(group.raw,c.certificate,c.epoch,c.revision);emit(epoch,Action.REMOVE_MEMBER,Status.QUEUED,group,staged,null);finishMembership(epoch,w,Action.REMOVE_MEMBER,group,staged);
        }catch(Exception|LinkageError failure){emit(epoch,Action.REMOVE_MEMBER,staged==null?error(failure):Status.RETRY_PENDING,group,staged,null);}if(current(epoch)&&rosterCurrent(group,nav))refreshRosterJob(epoch,group,nav);});}
    /** Explicit add selected device already confirmed using the same peer selection flow. */
    public void addMember(GroupRef group,String confirmedDeviceToken){Objects.requireNonNull(group);long epoch=generation.get(),nav=rosterNavigation.get();enqueue(epoch,Action.ADD_MEMBER,group,()->{String staged=null;
        try(LoomGroupWorker w=worker()){if(!rosterCurrent(group,nav))throw new SecurityException("Group roster closed");Choice c=choice(confirmedDeviceToken,epoch);if(c.confirmedDevice==null)throw new SecurityException("Device confirmation required");String device=w.confirmContactDevice(c.candidate);if(!device.equals(c.confirmedDevice))throw new SecurityException("Device selection changed");choices.remove(confirmedDeviceToken);staged=w.queueAddVerifiedDevice(group.raw,device);emit(epoch,Action.ADD_MEMBER,Status.QUEUED,group,staged,null);finishMembership(epoch,w,Action.ADD_MEMBER,group,staged);
        }catch(Exception|LinkageError failure){emit(epoch,Action.ADD_MEMBER,staged==null?error(failure):Status.RETRY_PENDING,group,staged,null);}if(current(epoch)&&rosterCurrent(group,nav))refreshRosterJob(epoch,group,nav);});}
    private void finishMembership(long epoch,LoomGroupWorker w,Action action,GroupRef group,String staged){try{w.drain();emit(epoch,action,Status.UPDATED,group,staged,null);}catch(Exception deliveryFailure){recordRateLimit(deliveryFailure);Status status=Status.RETRY_PENDING;try{LoomGroupWorker.PendingMembership p=w.pendingMembership(group.raw);if(p==null||!staged.equals(p.operation))status=Status.FAILED;}catch(Exception uncertain){}emit(epoch,action,status,group,staged,null);}}
    public void open(GroupRef group){Objects.requireNonNull(group);selected=group;refreshConversation(group);}
    public void closeConversation(){selected=null;}
    public void refreshConversation(GroupRef group){Objects.requireNonNull(group);long epoch=generation.get();enqueue(epoch,Action.REFRESH,group,()->refreshConversationJob(epoch,group,true));}
    private void refreshConversationJob(long epoch,GroupRef group,boolean explicit){
        if(backingOff()){emit(epoch,Action.REFRESH,Status.BUSY,group,null,null);return;}
        try(LoomGroupWorker w=worker()){
            Status state=Status.READY;boolean caughtUp=false;try{caughtUp=w.syncSlice(group.raw);if(!caughtUp)state=Status.CATCHING_UP;}catch(Exception e){state=error(e);}
            LoomGroupWorker.LocalGroup local=null;for(LoomGroupWorker.LocalGroup l:w.localGroups())if(l.id.equals(group.raw)){local=l;break;}
            recordSync(group,epoch,local==null?0:local.cursor,caughtUp?Status.READY:state);
            if(local==null){Status s=state==Status.READY?Status.WAITING_WELCOME:state;deliver(epoch,()->{if(group.equals(selected))port.conversation(group,Collections.emptyList(),false,s);});return;}
            if(local.pending)state=Status.RETRY_PENDING;else if(local.awaitingEcho)state=Status.CATCHING_UP;else if(!local.active)state=Status.INACTIVE;boolean canSend=state==Status.READY&&caughtUp&&local.active;
            Map<String,GroupApi.ReadReceipt> reads=new HashMap<>();if(canSend)try{for(GroupApi.ReadReceipt receipt:w.readReceipts(group.raw))reads.put(receipt.operationId,receipt);}catch(Exception ignored){recordRateLimit(ignored);/* no invented read status */}
            List<MessageRow> rows=new ArrayList<>();for(LoomGroupWorker.Message m:w.latestHistory(group.raw,100)){GroupApi.ReadReceipt receipt=reads.get(m.operationId);Delivery d=!m.outgoing?Delivery.RECEIVED:receipt!=null&&receipt.sequence==m.sequence&&receipt.totalRecipients>0&&receipt.readCount==receipt.totalRecipients?Delivery.READ:Delivery.SENT;rows.add(new MessageRow(m,w.senderAddress(m.senderDeviceId),d));}
            for(LoomGroupWorker.PendingProjection p:w.pendingMessages(group.raw))rows.add(new MessageRow(p.message,w.senderAddress(p.message.senderDeviceId),p.failed?Delivery.FAILED:Delivery.QUEUED));
            List<MessageRow> snapshot=Collections.unmodifiableList(rows);Status result=state;deliver(epoch,()->{if(group.equals(selected))port.conversation(group,snapshot,canSend,result);});
        }catch(Exception|LinkageError failure){deliver(epoch,()->{if(group.equals(selected))port.conversation(group,Collections.emptyList(),false,error(failure));});}
    }
    public void send(GroupRef group,String text){Objects.requireNonNull(group);long epoch=generation.get();enqueue(epoch,Action.SEND,group,()->{String staged=null;try(LoomGroupWorker w=worker()){staged=w.queueText(group.raw,text);emit(epoch,Action.SEND,Status.QUEUED,group,staged,null);try{w.drain();emit(epoch,Action.SEND,Status.SENT,group,staged,null);}catch(Exception deliveryFailure){recordRateLimit(deliveryFailure);Status status=Status.RETRY_PENDING;try{for(LoomGroupWorker.PendingProjection p:w.pendingMessages(group.raw))if(staged.equals(p.message.operationId)&&p.failed)status=Status.FAILED;}catch(Exception uncertain){}emit(epoch,Action.SEND,status,group,staged,null);}}catch(Exception|LinkageError failure){emit(epoch,Action.SEND,staged==null?error(failure):Status.RETRY_PENDING,group,staged,null);}if(current(epoch)&&group.equals(selected))refreshConversationJob(epoch,group,true);});}
    public void retryPending(GroupRef group){long epoch=generation.get();enqueue(epoch,Action.RETRY,group,()->{try(LoomGroupWorker w=worker()){w.drain();emit(epoch,Action.RETRY,Status.READY,group,null,null);}catch(Exception|LinkageError failure){emit(epoch,Action.RETRY,error(failure),group,null,null);}if(current(epoch)){if(group!=null&&group.equals(rosterSelected))refreshRosterJob(epoch,group,rosterNavigation.get());else if(group!=null&&group.equals(selected))refreshConversationJob(epoch,group,true);else refreshCatalogueJob(epoch,false);}});}
    public void markRead(GroupRef group){Objects.requireNonNull(group);long epoch=generation.get();enqueue(epoch,Action.READ,group,()->{if(!group.equals(selected))return;try(LoomGroupWorker w=worker()){w.markRead(group.raw);emit(epoch,Action.READ,Status.READY,group,null,null);}catch(Exception|LinkageError failure){emit(epoch,Action.READ,error(failure),group,null,null);}});}
}
