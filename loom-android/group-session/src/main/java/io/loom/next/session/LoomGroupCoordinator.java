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
    public enum Status { READY, WAITING_WELCOME, CATCHING_UP, LOCAL_ONLY, INACTIVE, RETRY_PENDING, VERIFY_DEVICE, FAILED, BUSY, QUEUED, SENT, CREATED }
    public enum Action { PREPARE, REFRESH, DEVICE_CONFIRM, CREATE, SEND, READ, RETRY }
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
    }
    private static final long CHOICE_TTL_NANOS=TimeUnit.MINUTES.toNanos(2);
    private static final class Choice {final GroupTrustStore.Candidate candidate;final long expires,epoch;String confirmedDevice;Choice(GroupTrustStore.Candidate c,long epoch){candidate=c;this.epoch=epoch;expires=System.nanoTime()+CHOICE_TTL_NANOS;}}
    private final Context context;private final DiscoveryVerifier.Verified node;private final String nodePin;private final AccountEnrollment enrollment;private final Executor callbacks;private final Port port;
    private final ThreadPoolExecutor executor=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(8),r->{Thread t=new Thread(r,"Loom MLS worker");t.setDaemon(true);return t;});
    private final ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor(r->{Thread t=new Thread(r,"Loom MLS sync timer");t.setDaemon(true);return t;});
    private final AtomicBoolean active=new AtomicBoolean(),closed=new AtomicBoolean(),tickQueued=new AtomicBoolean();private final AtomicLong generation=new AtomicLong(),backoffUntil=new AtomicLong();
    private volatile GroupRef selected;private final Map<String,Choice> choices=new HashMap<>(); // worker only
    private static final class SyncEvidence {final long epoch,cursor;final Status status;SyncEvidence(long e,long c,Status s){epoch=e;cursor=c;status=s;}}
    private final Map<GroupRef,SyncEvidence> syncEvidence=new HashMap<>();private int roundRobin;private String boundScope;
    private void recordSync(GroupRef group,long epoch,long cursor,Status status){syncEvidence.put(group,new SyncEvidence(epoch,cursor,status));}

    public LoomGroupCoordinator(Context c,DiscoveryVerifier.Verified node,String confirmedPin,AccountEnrollment enrollment,Executor callbackExecutor,Port port){
        if(!DiscoveryVerifier.matchesPin(node,confirmedPin))throw new SecurityException("Group node pin required");context=c.getApplicationContext();this.node=node;nodePin=confirmedPin;this.enrollment=Objects.requireNonNull(enrollment);callbacks=Objects.requireNonNull(callbackExecutor);this.port=Objects.requireNonNull(port);
        timer.scheduleWithFixedDelay(()->{if(active.get()&&!closed.get()&&!backingOff()&&tickQueued.compareAndSet(false,true)){long epoch=generation.get();if(!submit(epoch,()->{try{GroupRef g=selected;if(g==null)refreshCatalogueJob(epoch,true);else refreshConversationJob(epoch,g,false);}finally{tickQueued.set(false);}})){tickQueued.set(false);}}},8,12,TimeUnit.SECONDS);
    }
    /** Foreground only. UI calls pause/close before signout or account navigation; stale callbacks are discarded. */
    public void start(){if(closed.get())return;if(active.compareAndSet(false,true)){generation.incrementAndGet();refreshCatalogue();}}
    public void pause(){active.set(false);generation.incrementAndGet();selected=null;executor.getQueue().clear();tickQueued.set(false);long epoch=generation.get();callbacks.execute(()->{if(generation.get()==epoch&&!active.get())port.clearSensitiveState();});}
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
    public void retryPending(GroupRef group){long epoch=generation.get();enqueue(epoch,Action.RETRY,group,()->{try(LoomGroupWorker w=worker()){w.drain();emit(epoch,Action.RETRY,Status.READY,group,null,null);}catch(Exception|LinkageError failure){emit(epoch,Action.RETRY,error(failure),group,null,null);}if(current(epoch)){if(group!=null&&group.equals(selected))refreshConversationJob(epoch,group,true);else refreshCatalogueJob(epoch,false);}});}
    public void markRead(GroupRef group){Objects.requireNonNull(group);long epoch=generation.get();enqueue(epoch,Action.READ,group,()->{if(!group.equals(selected))return;try(LoomGroupWorker w=worker()){w.markRead(group.raw);emit(epoch,Action.READ,Status.READY,group,null,null);}catch(Exception|LinkageError failure){emit(epoch,Action.READ,error(failure),group,null,null);}});}
}
