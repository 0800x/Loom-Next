/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;

import android.content.Context;
import io.loom.next.auth.VerifiedDevice;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.mls.MlsCustody;
import org.json.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.text.SimpleDateFormat;
import java.util.*;

/** First real text-only MLS vertical slice. No UI, implicit trust, MTProto, groups fallback,
 * recovery export or fake success. The enrollment owner supplies the same process-wide barrier
 * for all mutations and a persistent explicitly confirmed device/root pin source. */
public final class LoomGroupWorker implements AutoCloseable {
    public static final int MAX_TEXT_BYTES=32000;
    public static final class PeerPin {
        public final String address,identityId,rootPublicKey,deviceId,deviceSigningKey,deviceAgreementKey,deviceFingerprint;
        public PeerPin(ChatApi.Peer confirmed,VerifiedDevice selected){
            Objects.requireNonNull(confirmed);Objects.requireNonNull(selected);VerifiedDevice actual=confirmed.requireDevice(selected.deviceId);
            if(!actual.identityId.equals(selected.identityId)||!actual.signingPublicKey.equals(selected.signingPublicKey)||!actual.agreementPublicKey.equals(selected.agreementPublicKey)||!actual.fingerprint.equals(selected.fingerprint))throw new SecurityException("Invalid confirmed device");
            address=confirmed.address;identityId=confirmed.identityId;rootPublicKey=confirmed.publicKey;deviceId=selected.deviceId;deviceSigningKey=selected.signingPublicKey;deviceAgreementKey=selected.agreementPublicKey;deviceFingerprint=selected.fingerprint;
        }
        /** Deserialize exclusively from already explicitly confirmed, scope-bound local encrypted storage. */
        public static PeerPin restoreConfirmed(JSONObject record)throws Exception{return new PeerPin(record);}
        private PeerPin(JSONObject record)throws Exception{
            if(record.length()!=7)throw new SecurityException("Invalid persisted group pin");address=record.getString("address");identityId=record.getString("identityId");rootPublicKey=record.getString("rootPublicKey");deviceId=record.getString("deviceId");deviceSigningKey=record.getString("deviceSigningKey");deviceAgreementKey=record.getString("deviceAgreementKey");deviceFingerprint=record.getString("deviceFingerprint");
            if(address.length()>512||!identityId.matches("chn:[A-Za-z0-9_-]{43}")||!deviceId.matches("dev_[0-9a-f-]{36}")||rootPublicKey.length()!=44||deviceSigningKey.length()!=44||deviceAgreementKey.length()!=44||deviceFingerprint.length()>128)throw new SecurityException("Invalid persisted group pin");
        }
        public JSONObject confirmedRecord()throws Exception{return new JSONObject().put("address",address).put("identityId",identityId).put("rootPublicKey",rootPublicKey).put("deviceId",deviceId).put("deviceSigningKey",deviceSigningKey).put("deviceAgreementKey",deviceAgreementKey).put("deviceFingerprint",deviceFingerprint);}
        private VerifiedDevice require(ChatApi.Peer fresh){fresh.requirePin(identityId,rootPublicKey);if(!address.equals(fresh.address))throw new SecurityException("Peer address changed");VerifiedDevice d=fresh.requireDevice(deviceId);
            if(!deviceSigningKey.equals(d.signingPublicKey)||!deviceAgreementKey.equals(d.agreementPublicKey)||!deviceFingerprint.equals(d.fingerprint))throw new SecurityException("Group device changed; explicit verification required");return d;}
    }
    /** Only return a pin from trusted, currently confirmed local custody. Never construct it from
     * the untrusted incoming member profile; caller's trust UI owns explicit confirmation. */
    public interface Pins{PeerPin confirmed(String deviceId)throws Exception;}
    public static final class Message {
        public final long sequence;public final String operationId,senderDeviceId,text;public final boolean outgoing,unsupported;
        private Message(long n,JSONObject j)throws Exception{sequence=n;operationId=j.getString("operationId");senderDeviceId=j.getString("senderDeviceId");text=j.getString("text");outgoing=j.getBoolean("outgoing");unsupported=j.getBoolean("unsupported");}
    }
    private final AccountApi.Session session;private final AccountEnrollment.GroupDeviceContext enrollmentLease;
    private final GroupApi api;private final ChatApi chat;private final MlsCustody store;private final Pins pins;private final VerifiedDevice local;
    private GroupApi.Member own;private boolean closed;private final Thread workerThread=Thread.currentThread();
    public static MlsCustody.Scope scope(AccountApi.Session s){return new MlsCustody.Scope(s.nodeId,s.accountId,s.identityId,s.deviceId);}
    /** Only AccountEnrollment can mint credentials and the neutral process/OS lease.
     * Call on a bounded worker and close promptly. No caller-supplied signing seed/session. */
    public static LoomGroupWorker open(Context context,DiscoveryVerifier.Verified n,String pin,AccountEnrollment enrollment,Pins pins)throws Exception{
        AccountEnrollment.GroupDeviceContext lease=enrollment.openGroupDeviceContext();GroupApi api=null;ChatApi chat=null;MlsCustody store=null;
        try{AccountEnrollment.DeviceContext credentials=lease.device;AccountApi.Session s=credentials.session;MlsCustody.Scope scope=scope(s);
            if(!n.endpoint.equals(lease.binding.origin)||!n.nodeId.equals(lease.binding.nodeId))throw new SecurityException("Group node differs from local enrollment");
            api=new GroupApi(n,pin,s,credentials.local,credentials.signingSeed);chat=new ChatApi(n,pin,s,credentials.signingSeed);
            store=MlsCustody.open(context,scope,requested->lease.current()&&scope.equals(requested));credentials.close();
            return new LoomGroupWorker(s,lease,api,chat,store,credentials.local,pins);
        }catch(Exception e){try{if(store!=null)store.close();}finally{try{if(api!=null)api.close();if(chat!=null)chat.close();}finally{lease.close();}}throw e;}
    }
    private LoomGroupWorker(AccountApi.Session session,AccountEnrollment.GroupDeviceContext lease,GroupApi api,ChatApi chat,MlsCustody store,VerifiedDevice local,Pins pins){this.session=session;this.enrollmentLease=lease;this.api=api;this.chat=chat;this.store=store;this.local=local;this.pins=Objects.requireNonNull(pins);}
    private void guard(){if(closed)throw new IllegalStateException("Group worker closed");enrollmentLease.requireCurrent();}
    private static byte[] utf8(String s){return s.getBytes(StandardCharsets.UTF_8);}
    private static JSONArray arr(byte[] b){JSONArray a=new JSONArray();for(byte v:b)a.put(v&255);return a;}
    private static byte[] bytes(JSONArray a,int max)throws Exception{if(a.length()<1||a.length()>max)throw new SecurityException("Invalid native bytes");byte[] b=new byte[a.length()];for(int i=0;i<b.length;i++){Object v=a.get(i);if(!(v instanceof Integer)||((Integer)v)<0||((Integer)v)>255)throw new SecurityException("Invalid native byte");b[i]=(byte)(int)(Integer)v;}return b;}
    private static JSONObject boundedContent(byte[] value)throws Exception{
        if(value.length>MAX_TEXT_BYTES*6+128)throw new IllegalArgumentException("Unsupported group payload");String s=text(value);int depth=0;boolean quoted=false,escaped=false;
        for(int i=0;i<s.length();i++){char c=s.charAt(i);if(quoted){if(escaped)escaped=false;else if(c=='\\')escaped=true;else if(c=='"')quoted=false;}else if(c=='"')quoted=true;else if(c=='{'||c=='['){if(++depth>4)throw new IllegalArgumentException("Unsupported nested group content");}else if(c=='}'||c==']'){if(--depth<0)throw new IllegalArgumentException("Malformed group content");}}
        if(quoted||depth!=0)throw new IllegalArgumentException("Malformed group content");JSONTokener tok=new JSONTokener(s);Object parsed=tok.nextValue();if(!(parsed instanceof JSONObject)||tok.nextClean()!=0)throw new IllegalArgumentException("Invalid group content");return (JSONObject)parsed;
    }
    private static String text(byte[] value)throws CharacterCodingException{return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(value)).toString();}
    private static JSONObject fields(String op,String group)throws Exception{JSONObject f=new JSONObject().put("operation",op);if(group!=null)f.put("group",arr(utf8(group)));return f;}
    private static String expiry(){SimpleDateFormat f=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",Locale.ROOT);f.setTimeZone(TimeZone.getTimeZone("UTC"));return f.format(new Date(System.currentTimeMillis()+7L*86400000L));}
    private static byte[] catalogue(GroupApi.State s)throws Exception{return utf8(s.toJson().toString());}
    private GroupApi.State catalogue(String group)throws Exception{byte[] b=store.catalogue(group);return b==null?null:GroupApi.State.fromJson(new JSONObject(text(b)));}
    private void requireOwn(GroupApi.Member m){if(!session.accountId.equals(m.accountId)||!session.identityId.equals(m.identityId)||!session.deviceId.equals(m.deviceId))throw new SecurityException("Own MLS account/device mismatch");m.verify(local);if(own!=null&&!own.sameCertificate(m))throw new SecurityException("Own MLS credential changed");}
    private VerifiedDevice verifyMember(GroupApi.Member m)throws Exception{
        guard();if(m.deviceId.equals(session.deviceId)){requireOwn(m);return local;}
        PeerPin pin=pins.confirmed(m.deviceId);if(pin==null||!m.deviceId.equals(pin.deviceId)||!m.identityId.equals(pin.identityId))throw new SecurityException("Unconfirmed group device");
        GroupApi.MemberProfile profile=api.memberProfile(m.deviceId);guard();profile.requireMember(m);
        if(!pin.address.equals(profile.address))throw new SecurityException("Group directory address mismatch");
        ChatApi.Peer resolved=chat.resolvePeer(pin.address);guard();VerifiedDevice d=pin.require(resolved);m.verify(d);return d;
    }
    private void verifyRoster(GroupApi.State state)throws Exception{for(GroupApi.Member m:state.members)verifyMember(m);}
    private void rosterUnchanged(GroupApi.State before,GroupApi.State latest)throws Exception{
        if(!before.id.equals(latest.id)||before.epoch!=latest.epoch||before.revision!=latest.revision||!before.title.equals(latest.title)||before.members.size()!=latest.members.size())throw new SecurityException("Group membership changed; sync first");
        for(GroupApi.Member m:before.members)if(!m.same(latest.requireDevice(m.deviceId)))throw new SecurityException("Group credential changed; sync first");
    }
    /** Persist original MLS identity before credential ever leaves device. Missing local native state
     * plus existing Node credential is fatal; never regenerate or replace old device signer. */
    private GroupApi.Member initialize()throws Exception{
        guard();if(own!=null)return own;MlsCustody.Snapshot base=store.snapshot();GroupApi.Member pendingOwn;
        if(base.generation==0){
            try{api.credential(session.deviceId);throw new SecurityException("MLS local state missing; use a new authorized device");}
            catch(GroupApi.HttpError e){if(e.status!=404||!"group_credential_unavailable".equals(e.code))throw e;}
            guard();MlsCustody.Candidate fresh=store.nativeCall(base,fields("new",null));store.save(base,fresh);base=store.snapshot();
            pendingOwn=api.ownCredential(bytes(fresh.result().getJSONObject("pin").getJSONArray("signature_key"),32),"member");
        }else{
            // Pending commit prevents even pin native mutation: it must be reconciled first. The
            // local Direct credential still verifies receipt and pin before acceptPending.
            if(hasPendingMembership()){drainInternal();base=store.snapshot();}
            MlsCustody.Candidate p=store.nativeCall(base,fields("pin",null));store.save(base,p);pendingOwn=api.ownCredential(bytes(p.result().getJSONObject("pin").getJSONArray("signature_key"),32),"member");
        }
        guard();GroupApi.Member published=api.publishCredential(pendingOwn);guard();requireOwn(published);if(!pendingOwn.sameCertificate(published))throw new SecurityException("MLS own publication mismatch");own=published;return own;
    }
    private boolean hasPendingMembership()throws Exception{List<MlsCustody.Outbox> items=store.listOutbox();try{for(MlsCustody.Outbox i:items)if(i.kind==MlsCustody.Kind.CREATE||i.kind==MlsCustody.Kind.COMMIT)return true;return false;}finally{for(MlsCustody.Outbox i:items)i.close();}}
    public void prepareDevice()throws Exception{initialize();drainInternal();for(int i=0;i<5;i++){guard();if(api.availableKeyPackages()>=5)break;guard();MlsCustody.Snapshot base=store.snapshot();MlsCustody.Candidate next=store.nativeCall(base,fields("keyPackage",null));
        GroupApi.PreparedOperation op=api.preparePackage(GroupApi.newOperationId(),bytes(next.result().getJSONArray("bytes"),65536),expiry());stage(base,next,op,MlsCustody.Kind.PACKAGE,null);drainInternal();}}
    private void stage(MlsCustody.Snapshot base,MlsCustody.Candidate next,GroupApi.PreparedOperation op,MlsCustody.Kind kind,byte[] payload)throws Exception{
        guard();try(MlsCustody.Outbox out=new MlsCustody.Outbox(op.operationId,kind==MlsCustody.Kind.PACKAGE?"":op.groupId,kind,op.body(),payload)){store.stage(base,next,out);}}
    /** At most one explicit pinned other device in this initial slice; no implicit account-wide add. */
    public String create(String title,String selectedDeviceId)throws Exception{String group=queueCreate(title,selectedDeviceId);drainInternal();return group;}
    /** Stage only; no membership success until drain returns verified receipt. */
    public String queueCreate(String title,String selectedDeviceId)throws Exception{
        prepareDevice();List<GroupApi.Member> roster=new ArrayList<>();roster.add(own.withRole("owner"));JSONArray packages=new JSONArray();Map<String,String> claims=new HashMap<>();Map<String,byte[]> welcomes=new HashMap<>();
        if(selectedDeviceId!=null){if(session.deviceId.equals(selectedDeviceId))throw new IllegalArgumentException("Choose a different verified device");guard();GroupApi.Member peer=api.credential(selectedDeviceId);guard();VerifiedDevice verified=verifyMember(peer);
            if(session.accountId.equals(peer.accountId))throw new IllegalArgumentException("Linked-device membership is not supported in this slice");
            GroupApi.KeyPackage claim=api.claim(selectedDeviceId);guard();claim.verify(peer,verified,System.currentTimeMillis());packages.put(new JSONArray().put(arr(claim.tlsBytes())).put(peer.nativePin()));claims.put(peer.deviceId,claim.claimId);roster.add(peer.withRole("member"));}
        String group=GroupApi.newOperationId();MlsCustody.Snapshot base=store.snapshot();MlsCustody.Candidate empty=store.nativeCall(base,fields("create",group));
        MlsCustody.Candidate next=store.nativeCall(base,empty,selectedDeviceId==null?fields("rotate",group):fields("add",group).put("packages",packages));JSONObject r=next.result();
        if(selectedDeviceId!=null)welcomes.put(selectedDeviceId,bytes(r.getJSONArray("welcome"),MlsCustody.MAX_RECORD));
        Collections.sort(roster,Comparator.comparing(m->m.deviceId));GroupApi.PreparedOperation op=api.prepareCreate(group,GroupApi.newOperationId(),title,roster,r.getLong("epoch"),bytes(r.getJSONArray("commit"),MlsCustody.MAX_RECORD),welcomes,claims);stage(base,next,op,MlsCustody.Kind.CREATE,null);return group;
    }
    /** Delivery is explicit receipt, not queued draft. Failure retains immutable outbox unless an
     * exact definitive rejection was received. Caller can reopen and call drain(); no speculative retry. */
    public void drain()throws Exception{initialize();drainInternal();}
    private void drainInternal()throws Exception{
        guard();List<MlsCustody.Outbox> items=store.listOutbox();try{for(MlsCustody.Outbox item:items){guard();MlsCustody.Snapshot base=store.snapshot();GroupApi.PreparedOperation op=api.restoreOperation(item.path,item.body());
            // Revalidate all intended recipients before sending an immutable retry. Explicit trust
            // changes stop delivery rather than silently replacing recipients or generating new bytes.
            if(item.kind==MlsCustody.Kind.CREATE||item.kind==MlsCustody.Kind.COMMIT){JSONArray intended=new JSONObject(text(item.body())).getJSONArray("members");for(int i=0;i<intended.length();i++)verifyMember(GroupApi.Member.fromJson(intended.getJSONObject(i)));}
            else if(item.kind==MlsCustody.Kind.MESSAGE){GroupApi.State prior=catalogue(item.groupId);if(prior==null)throw new SecurityException("Missing staged MLS roster");verifyRoster(prior);}
            // Classify ONLY an authoritative rejection of the actual submit call. Any failure
            // after acceptance (verification, native or storage) MUST leave the staged operation.
            GroupApi.State accepted=null;GroupApi.MessageReceipt receipt=null;
            try{switch(item.kind){case PACKAGE:api.submitPackage(op);break;case MESSAGE:receipt=api.submitApplication(op);break;case CREATE:case COMMIT:accepted=api.submitChange(op);break;default:throw new IllegalStateException("Unknown MLS operation");}}
            catch(GroupApi.HttpError error){guard();if((item.kind==MlsCustody.Kind.CREATE||item.kind==MlsCustody.Kind.COMMIT)&&error.definitiveCommitRejection())store.rejectCommit(base,item,error.status,error.code);
                else if(item.kind==MlsCustody.Kind.MESSAGE&&error.definitiveMessageRejection())store.rejectMessage(base,item,error.status,error.code);
                else if(item.kind==MlsCustody.Kind.PACKAGE&&error.expiredPackageRejection())store.rejectExpiredPackage(base,item,error.status,error.code,System.currentTimeMillis());throw error;}
            guard();if(item.kind==MlsCustody.Kind.PACKAGE)store.acknowledge(base,item,null,null,0);
            else if(item.kind==MlsCustody.Kind.MESSAGE)store.acknowledge(base,item,null,null,receipt.sequence);
            else{verifyRoster(accepted);MlsCustody.Candidate next=store.nativeCall(base,fields("acceptPending",item.groupId).put("pins",accepted.nativePins()));store.acknowledge(base,item,next,catalogue(accepted),accepted.sequence);}
        }}finally{for(MlsCustody.Outbox i:items)i.close();}
    }
    public List<String> groups()throws Exception{initialize();guard();List<String> ids=api.list();guard();return ids;}
    public void sync(String group)throws Exception{initialize();drainInternal();syncInternal(group);}
    private void syncInternal(String group)throws Exception{for(int page=0;page<20;page++){guard();long cursor=store.cursor(group);GroupApi.InboxPage result=api.inbox(group,cursor);guard();for(GroupApi.Event e:result.events)apply(e);if(!result.hasMore)return;}throw new IllegalStateException("More group history requires another sync");}
    private void apply(GroupApi.Event e)throws Exception{
        guard();long cursor=store.cursor(e.groupId);GroupApi.State previous=catalogue(e.groupId);if(previous!=null&&e.sequence!=cursor+1||previous==null&&e.kind!=GroupApi.EventKind.WELCOME)throw new SecurityException("Group event sequence or Welcome mismatch");
        GroupApi.State state=e.state==null?previous:e.state;MlsCustody.Snapshot base=store.snapshot();
        if(store.owns(e.groupId,e.sequence)){
            if(!session.deviceId.equals(e.senderDeviceId)||e.kind==GroupApi.EventKind.WELCOME||e.kind==GroupApi.EventKind.MESSAGE&&(!session.accountId.equals(e.senderAccountId)||e.epoch!=previous.epoch))throw new SecurityException("Own MLS echo mismatch");
            store.echo(base,e.groupId,e.sequence,e.operationId,catalogue(state),e.tlsBytes());return;
        }
        if(e.kind==GroupApi.EventKind.WELCOME){if(previous!=null||!state.hasDevice(session.deviceId))throw new SecurityException("Unexpected MLS Welcome");verifyRoster(state);MlsCustody.Candidate joined=store.nativeCall(base,fields("join",e.groupId).put("bytes",arr(e.tlsBytes())).put("pins",state.nativePins()));store.apply(base,joined,e.groupId,e.sequence,true,catalogue(state),null);return;}
        if(e.kind==GroupApi.EventKind.COMMIT){
            if(state.epoch!=previous.epoch+1||state.revision!=previous.revision+1)throw new SecurityException("Group commit epoch gap");GroupApi.Member actor=previous.requireDevice(e.senderDeviceId);
            if("member".equals(actor.role))throw new SecurityException("Unsupported member commit");for(GroupApi.Member m:state.members)if(previous.hasDevice(m.deviceId)&&!previous.requireDevice(m.deviceId).sameCertificate(m))throw new SecurityException("Group credential replacement");verifyRoster(state);
            MlsCustody.Candidate received=store.nativeCall(base,fields("receive",e.groupId).put("bytes",arr(e.tlsBytes())).put("pins",state.nativePins()));JSONObject commit=received.result().getJSONObject("Commit");
            if(!e.senderDeviceId.equals(text(bytes(commit.getJSONArray("sender"),128)))||commit.getBoolean("active")!=state.hasDevice(session.deviceId))throw new SecurityException("Native commit sender/activity mismatch");store.apply(base,received,e.groupId,e.sequence,false,catalogue(state),null);return;
        }
        if(e.epoch!=previous.epoch||!previous.hasDevice(session.deviceId))throw new SecurityException("Group application epoch mismatch");GroupApi.Member sender=previous.requireDevice(e.senderDeviceId);
        if(!sender.accountId.equals(e.senderAccountId)||sender.deviceId.equals(session.deviceId))throw new SecurityException("Group sender account mismatch");verifyRoster(previous);
        MlsCustody.Candidate received=store.nativeCall(base,fields("receive",e.groupId).put("bytes",arr(e.tlsBytes())).put("pins",previous.nativePins()));JSONObject app=received.result().getJSONObject("Application");
        if(!e.senderDeviceId.equals(text(bytes(app.getJSONArray("sender"),128))))throw new SecurityException("Native application sender mismatch");byte[] plaintext=bytes(app.getJSONArray("plaintext"),512*1024);byte[] payload;
        try{String value;boolean unsupported=false;try{JSONObject content=boundedContent(plaintext);Object t=content.opt("text");if(content.length()!=1||!(t instanceof String)||utf8((String)t).length>MAX_TEXT_BYTES)throw new IllegalArgumentException("Unsupported content");value=(String)t;}catch(Exception invalid){unsupported=true;value="Unsupported encrypted group content";}
            payload=historyPayload(e.operationId,e.senderDeviceId,value,false,unsupported);
        }finally{Arrays.fill(plaintext,(byte)0);}
        try{store.apply(base,received,e.groupId,e.sequence,false,catalogue(previous),payload);}finally{Arrays.fill(payload,(byte)0);}
    }
    private static byte[] historyPayload(String operation,String sender,String value,boolean outgoing,boolean unsupported)throws Exception{return utf8(new JSONObject().put("operationId",operation).put("senderDeviceId",sender).put("text",value).put("outgoing",outgoing).put("unsupported",unsupported).toString());}
    public String sendText(String group,String message)throws Exception{String op=queueText(group,message);drainInternal();return op;}
    /** Queued only, not delivered. The explicit drain handles exact immutable retries. */
    public String queueText(String group,String message)throws Exception{
        if(message==null||message.trim().isEmpty()||utf8(message).length>MAX_TEXT_BYTES)throw new IllegalArgumentException("Invalid MLS text");initialize();drainInternal();syncInternal(group);GroupApi.State current=catalogue(group);if(current==null||!current.hasDevice(session.deviceId))throw new SecurityException("Group cryptographic membership unavailable");
        guard();GroupApi.State latest=api.state(group);guard();rosterUnchanged(current,latest);verifyRoster(current);byte[] clear=utf8(new JSONObject().put("text",message).toString());
        try{MlsCustody.Snapshot base=store.snapshot();MlsCustody.Candidate encrypted=store.nativeCall(base,fields("encrypt",group).put("bytes",arr(clear)));JSONObject r=encrypted.result();if(r.getLong("epoch")!=current.epoch)throw new SecurityException("Native send epoch mismatch");String opId=GroupApi.newOperationId();GroupApi.PreparedOperation op=api.prepareApplication(group,opId,current.epoch,bytes(r.getJSONArray("bytes"),MlsCustody.MAX_RECORD));byte[] payload=historyPayload(opId,session.deviceId,message,true,false);try{stage(base,encrypted,op,MlsCustody.Kind.MESSAGE,payload);}finally{Arrays.fill(payload,(byte)0);}return opId;}finally{Arrays.fill(clear,(byte)0);}
    }
    public List<Message> history(String group,long after,int limit)throws Exception{guard();List<Message> result=new ArrayList<>();for(MlsCustody.HistoryRow row:store.history(group,after,limit))try{result.add(new Message(row.sequence,new JSONObject(text(row.payload))));}finally{Arrays.fill(row.payload,(byte)0);}return Collections.unmodifiableList(result);}
    public long cursor(String group){guard();return store.cursor(group);}
    public void markRead(String group)throws Exception{guard();long n=store.cursor(group);GroupApi.State local=catalogue(group);if(n==0||local==null||!local.hasDevice(session.deviceId))throw new SecurityException("Group unavailable");api.markRead(group,n);guard();store.markRead(group,n);}
    @Override public void close()throws Exception{if(Thread.currentThread()!=workerThread)throw new IllegalStateException("Wrong group worker thread");if(closed)return;closed=true;try{store.close();}finally{try{api.close();chat.close();}finally{enrollmentLease.close();}}}
}
