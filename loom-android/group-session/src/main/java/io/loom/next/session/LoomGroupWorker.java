/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;

import android.content.Context;
import io.loom.next.auth.VerifiedDevice;
import io.loom.next.auth.GroupWire;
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
        public final long sequence,serverCreatedAtMillis;public final String operationId,senderDeviceId,text;public final boolean outgoing,unsupported;
        private Message(long n,JSONObject j)throws Exception{this(n,j,0);}
        private Message(long n,JSONObject j,long time)throws Exception{sequence=n;serverCreatedAtMillis=time;operationId=j.getString("operationId");senderDeviceId=j.getString("senderDeviceId");text=j.getString("text");outgoing=j.getBoolean("outgoing");unsupported=j.getBoolean("unsupported");}
    }
    private final AccountApi.Session session;private final AccountEnrollment.GroupDeviceContext enrollmentLease;
    private final GroupApi api;private final ChatApi chat;private final MlsCustody store;private final Pins pins;private final VerifiedDevice local;
    private GroupApi.Member own;private boolean closed;private byte[] syncRosterFingerprint;private final Thread workerThread=Thread.currentThread();
    public static MlsCustody.Scope scope(AccountApi.Session s){return new MlsCustody.Scope(s.nodeId,s.accountId,s.identityId,s.deviceId);}
    /** Only AccountEnrollment can mint credentials and the neutral process/OS lease.
     * Call on a bounded worker and close promptly. No caller-supplied signing seed/session. */
    static LoomGroupWorker open(Context context,DiscoveryVerifier.Verified n,String pin,AccountEnrollment enrollment,Pins pins)throws Exception{return openInternal(context,n,pin,enrollment,Objects.requireNonNull(pins));} // host fixture only
    static LoomGroupWorker openStored(Context context,DiscoveryVerifier.Verified n,String pin,AccountEnrollment enrollment)throws Exception{return openInternal(context,n,pin,enrollment,null);}
    private static LoomGroupWorker openInternal(Context context,DiscoveryVerifier.Verified n,String pin,AccountEnrollment enrollment,Pins pins)throws Exception{
        AccountEnrollment.GroupDeviceContext lease=enrollment.openGroupDeviceContext();GroupApi api=null;ChatApi chat=null;MlsCustody store=null;
        try{AccountEnrollment.DeviceContext credentials=lease.device;AccountApi.Session s=credentials.session;MlsCustody.Scope scope=scope(s);
            if(!n.endpoint.equals(lease.binding.origin)||!n.nodeId.equals(lease.binding.nodeId))throw new SecurityException("Group node differs from local enrollment");
            api=new GroupApi(n,pin,s,credentials.local,credentials.signingSeed);chat=new ChatApi(n,pin,s,credentials.signingSeed);
            store=MlsCustody.open(context,scope,requested->lease.current()&&scope.equals(requested));credentials.close();
            return new LoomGroupWorker(s,lease,api,chat,store,credentials.local,pins==null?new GroupTrustStore(context,s):pins);
        }catch(Exception e){try{if(store!=null)store.close();}finally{try{if(api!=null)api.close();if(chat!=null)chat.close();}finally{lease.close();}}throw e;}
    }
    private LoomGroupWorker(AccountApi.Session session,AccountEnrollment.GroupDeviceContext lease,GroupApi api,ChatApi chat,MlsCustody store,VerifiedDevice local,Pins pins){this.session=session;this.enrollmentLease=lease;this.api=api;this.chat=chat;this.store=store;this.local=local;this.pins=Objects.requireNonNull(pins);}
    List<GroupTrustStore.Candidate> inspectContactDevices(String address)throws Exception{guard();if(!(pins instanceof GroupTrustStore))throw new SecurityException("Persistent group trust required");List<GroupTrustStore.Candidate> c=((GroupTrustStore)pins).inspect(chat,address);guard();return c;}
    String confirmContactDevice(GroupTrustStore.Candidate selected)throws Exception{guard();if(!(pins instanceof GroupTrustStore))throw new SecurityException("Persistent group trust required");String id=((GroupTrustStore)pins).confirm(chat,selected);guard();return id;}
    String custodyBinding(){guard();return session.nodeId+"\n"+session.accountId+"\n"+session.identityId+"\n"+session.deviceId;}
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
    private void verifySyncRoster(GroupApi.State state)throws Exception{byte[] serialized=catalogue(state);if(syncRosterFingerprint!=null&&java.security.MessageDigest.isEqual(syncRosterFingerprint,serialized))return;verifyRoster(state);syncRosterFingerprint=serialized;}
    /** Isolated conference admission only. Caller must retain this actual
     * verified worker/lease until all conference operations finish. No UI or
     * media activation in this slice. No unverified external roster accepted. */
    GroupConferenceApi openConference(String group)throws Exception{
        guard();initialize();drainInternal();if(!syncSliceInternal(group,8))throw new CatchUpRequired();
        GroupApi.State accepted=catalogue(group);if(accepted==null||!accepted.hasDevice(session.deviceId))throw new SecurityException("No verified MLS conference membership");
        verifyRoster(accepted);guard();rosterUnchanged(accepted,api.state(group));guard();
        return new GroupConferenceApi(api,accepted,()->{try{guard();return true;}catch(RuntimeException retired){return false;}});
    }
    /** Exact original room-specific OpenMLS raw exporter. Never persist or
     * expose key to a UI DTO. Returned bytes belong to caller, which MUST wipe. */
    byte[] exportConferenceKey(String group,String callId)throws Exception{
        guard();try(GroupConferenceApi conference=openConference(group)){
            GroupConferenceApi.Call call=conference.view().call;
            if(call==null||call.phase!=GroupConferenceApi.Phase.ACTIVE||!call.id.equals(callId))throw new SecurityException("Conference changed");
            MlsCustody.Snapshot base=store.snapshot();MlsCustody.Candidate candidate=store.nativeCall(base,fields("exportCallKey",group)
                .put("epoch",call.epoch).put("bytes",arr(utf8("Loom-GroupCall-v1:"+call.id))));
            byte[] key=bytes(candidate.result().getJSONArray("bytes"),32);boolean transferred=false;
            try{if(key.length!=32)throw new SecurityException("Invalid conference exporter");
                guard();GroupConferenceApi.Call fresh=conference.view().call;
                if(fresh==null||fresh.phase!=GroupConferenceApi.Phase.ACTIVE||!fresh.id.equals(call.id)||fresh.epoch!=call.epoch)throw new SecurityException("Conference epoch changed");
                store.save(base,candidate);guard();transferred=true;return key;
            }finally{if(!transferred)Arrays.fill(key,(byte)0);}
        }
    }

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
    public void prepareDevice()throws Exception{prepareDeviceSlice(5);}
    void prepareDeviceSlice(int maximum)throws Exception{if(maximum<1||maximum>5)throw new IllegalArgumentException("Invalid package slice");initialize();drainInternal();for(int i=0;i<maximum;i++){guard();if(api.availableKeyPackages()>=5)break;guard();MlsCustody.Snapshot base=store.snapshot();MlsCustody.Candidate next=store.nativeCall(base,fields("keyPackage",null));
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
    /** Future membership UI seam. Only actual owner/admin, exact current epoch/revision,
     * explicitly pinned device, no silent linked-device or account-wide membership. */
    private GroupApi.State editable(String group)throws Exception{initialize();drainInternal();if(!syncSliceInternal(group,8))throw new CatchUpRequired();GroupApi.State prior=catalogue(group);if(prior==null||!prior.hasDevice(session.deviceId)||"member".equals(prior.requireDevice(session.deviceId).role))throw new SecurityException("Group administration unavailable");guard();GroupApi.State remote=api.state(group);guard();rosterUnchanged(prior,remote);return prior;}
    String addVerifiedDevice(String group,String selectedDeviceId)throws Exception{String operation=queueAddVerifiedDevice(group,selectedDeviceId);drainInternal();return operation;}
    String queueAddVerifiedDevice(String group,String selectedDeviceId)throws Exception{
        GroupApi.State prior=editable(group);if(prior.hasDevice(selectedDeviceId))throw new IllegalArgumentException("Device already in group");verifyRoster(prior);guard();GroupApi.Member peer=api.credential(selectedDeviceId);VerifiedDevice trusted=verifyMember(peer);if(session.accountId.equals(peer.accountId))throw new SecurityException("Linked-device membership unavailable");
        GroupApi.KeyPackage claim=api.claim(selectedDeviceId);guard();claim.verify(peer,trusted,System.currentTimeMillis());List<GroupApi.Member> roster=new ArrayList<>(prior.members);roster.add(peer.withRole("member"));Collections.sort(roster,Comparator.comparing(m->m.deviceId));
        MlsCustody.Snapshot base=store.snapshot();MlsCustody.Candidate next=store.nativeCall(base,fields("add",group).put("packages",new JSONArray().put(new JSONArray().put(arr(claim.tlsBytes())).put(peer.nativePin()))));JSONObject r=next.result();String opId=GroupApi.newOperationId();
        GroupApi.PreparedOperation op=api.prepareCommit(group,opId,prior.title,roster,r.getLong("epoch"),prior.revision,bytes(r.getJSONArray("commit"),MlsCustody.MAX_RECORD),Collections.singletonMap(peer.deviceId,bytes(r.getJSONArray("welcome"),MlsCustody.MAX_RECORD)),Collections.singletonMap(peer.deviceId,claim.claimId),null);stage(base,next,op,MlsCustody.Kind.COMMIT,null);return opId;
    }
    String removeVerifiedDevice(String group,String deviceId)throws Exception{String operation=queueRemoveVerifiedDevice(group,deviceId);drainInternal();return operation;}
    String queueRemoveVerifiedDevice(String group,String deviceId)throws Exception{return queueRemoveVerifiedDevice(group,deviceId,null,0,0);}
    String queueRemoveConfirmedDevice(String group,GroupApi.Member expected,long epoch,long revision)throws Exception{
        if(expected==null||epoch<1||revision<1)throw new SecurityException("Explicit membership confirmation required");return queueRemoveVerifiedDevice(group,expected.deviceId,expected,epoch,revision);
    }
    private String queueRemoveVerifiedDevice(String group,String deviceId,GroupApi.Member expected,long epoch,long revision)throws Exception{
        GroupApi.State prior=editable(group);GroupApi.Member actor=prior.requireDevice(session.deviceId),target=prior.requireDevice(deviceId);
        if(expected!=null&&(prior.epoch!=epoch||prior.revision!=revision||!target.same(expected)))throw new SecurityException("Group roster changed after removal confirmation");
        if(deviceId.equals(session.deviceId)||"owner".equals(target.role)||!"owner".equals(actor.role)&&!"member".equals(target.role))throw new SecurityException("Group role cannot remove this device");
        List<GroupApi.Member> roster=new ArrayList<>();for(GroupApi.Member m:prior.members)if(!m.deviceId.equals(deviceId)){verifyMember(m);roster.add(m);} // never require removed/revoked device to be active
        MlsCustody.Snapshot base=store.snapshot();MlsCustody.Candidate next=store.nativeCall(base,fields("remove",group).put("remove",new JSONArray().put(arr(utf8(deviceId)))));JSONObject r=next.result();String opId=GroupApi.newOperationId();
        GroupApi.PreparedOperation op=api.prepareCommit(group,opId,prior.title,roster,r.getLong("epoch"),prior.revision,bytes(r.getJSONArray("commit"),MlsCustody.MAX_RECORD),Collections.emptyMap(),Collections.emptyMap(),null);stage(base,next,op,MlsCustody.Kind.COMMIT,null);return opId;
    }
    private static void requireMembershipAuthorization(GroupApi.State previous,GroupApi.State state,GroupApi.Member actor)throws Exception{
        List<GroupApi.Member> removed=new ArrayList<>(),added=new ArrayList<>();for(GroupApi.Member old:previous.members){if(!state.hasDevice(old.deviceId))removed.add(old);else if(!old.sameCertificate(state.requireDevice(old.deviceId)))throw new SecurityException("Group credential replacement");}for(GroupApi.Member m:state.members)if(!previous.hasDevice(m.deviceId))added.add(m);
        boolean ownLeave=added.isEmpty()&&!removed.isEmpty()&&state.title.equals(previous.title);for(GroupApi.Member m:removed)ownLeave&=m.accountId.equals(actor.accountId);for(GroupApi.Member m:state.members)ownLeave&=previous.hasDevice(m.deviceId)&&previous.requireDevice(m.deviceId).same(m);
        if("member".equals(actor.role)&&!ownLeave)throw new SecurityException("Unauthorized group commit");
        if(!"owner".equals(actor.role)&&!ownLeave){for(GroupApi.Member m:removed)if(!"member".equals(m.role))throw new SecurityException("Group owner required");for(GroupApi.Member m:state.members)if(previous.hasDevice(m.deviceId)?!previous.requireDevice(m.deviceId).role.equals(m.role):!"member".equals(m.role))throw new SecurityException("Group owner required");}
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
    static final class CatchUpRequired extends Exception{private static final long serialVersionUID=1L;CatchUpRequired(){super("Group history needs another sync slice");}}
    /** Bound foreground sync work; every consumed event is committed independently and the next
     * worker can resume from durable cursor. No stale empty page claims full sync. */
    boolean syncSlice(String group)throws Exception{initialize();drainInternal();return syncSliceInternal(group,8);}
    private boolean syncSliceInternal(String group,int maximum)throws Exception{guard();syncRosterFingerprint=null;long cursor=store.cursor(group);GroupApi.InboxPage result=api.inbox(group,cursor);guard();int count=0;for(GroupApi.Event e:result.events){if(count++>=maximum)return false;apply(e);}return !result.hasMore;}
    private void syncInternal(String group)throws Exception{for(int page=0;page<20;page++)if(syncSliceInternal(group,100))return;throw new CatchUpRequired();}
    private void apply(GroupApi.Event e)throws Exception{
        guard();long cursor=store.cursor(e.groupId);GroupApi.State previous=catalogue(e.groupId);if(previous!=null&&e.sequence!=cursor+1||previous==null&&e.kind!=GroupApi.EventKind.WELCOME)throw new SecurityException("Group event sequence or Welcome mismatch");
        GroupApi.State state=e.state==null?previous:e.state;MlsCustody.Snapshot base=store.snapshot();
        if(store.owns(e.groupId,e.sequence)){
            if(!session.deviceId.equals(e.senderDeviceId)||e.kind==GroupApi.EventKind.WELCOME||e.kind==GroupApi.EventKind.MESSAGE&&(!session.accountId.equals(e.senderAccountId)||e.epoch!=previous.epoch))throw new SecurityException("Own MLS echo mismatch");
            store.echo(base,e.groupId,e.sequence,e.operationId,catalogue(state),e.tlsBytes(),e.serverCreatedAtMillis);return;
        }
        if(e.kind==GroupApi.EventKind.WELCOME){if(previous!=null||!state.hasDevice(session.deviceId))throw new SecurityException("Unexpected MLS Welcome");verifySyncRoster(state);MlsCustody.Candidate joined=store.nativeCall(base,fields("join",e.groupId).put("bytes",arr(e.tlsBytes())).put("pins",state.nativePins()));store.apply(base,joined,e.groupId,e.sequence,true,catalogue(state),null);return;}
        if(e.kind==GroupApi.EventKind.COMMIT){
            if(state.epoch!=previous.epoch+1||state.revision!=previous.revision+1)throw new SecurityException("Group commit epoch gap");GroupApi.Member actor=previous.requireDevice(e.senderDeviceId);
            requireMembershipAuthorization(previous,state,actor);verifySyncRoster(state);
            MlsCustody.Candidate received=store.nativeCall(base,fields("receive",e.groupId).put("bytes",arr(e.tlsBytes())).put("pins",state.nativePins()));JSONObject commit=received.result().getJSONObject("Commit");
            if(!e.senderDeviceId.equals(text(bytes(commit.getJSONArray("sender"),128)))||commit.getBoolean("active")!=state.hasDevice(session.deviceId))throw new SecurityException("Native commit sender/activity mismatch");store.apply(base,received,e.groupId,e.sequence,false,catalogue(state),null);return;
        }
        if(e.epoch!=previous.epoch||!previous.hasDevice(session.deviceId))throw new SecurityException("Group application epoch mismatch");GroupApi.Member sender=previous.requireDevice(e.senderDeviceId);
        if(!sender.accountId.equals(e.senderAccountId)||sender.deviceId.equals(session.deviceId))throw new SecurityException("Group sender account mismatch");verifySyncRoster(previous);
        MlsCustody.Candidate received=store.nativeCall(base,fields("receive",e.groupId).put("bytes",arr(e.tlsBytes())).put("pins",previous.nativePins()));JSONObject app=received.result().getJSONObject("Application");
        if(!e.senderDeviceId.equals(text(bytes(app.getJSONArray("sender"),128))))throw new SecurityException("Native application sender mismatch");byte[] plaintext=bytes(app.getJSONArray("plaintext"),512*1024);byte[] payload;
        try{String value;boolean unsupported=false;try{JSONObject content=boundedContent(plaintext);Object t=content.opt("text");if(content.length()!=1||!(t instanceof String)||utf8((String)t).length>MAX_TEXT_BYTES)throw new IllegalArgumentException("Unsupported content");value=(String)t;}catch(Exception invalid){unsupported=true;value="Unsupported encrypted group content";}
            payload=historyPayload(e.operationId,e.senderDeviceId,value,false,unsupported);
        }finally{Arrays.fill(plaintext,(byte)0);}
        try{store.apply(base,received,e.groupId,e.sequence,false,catalogue(previous),payload,e.serverCreatedAtMillis);}finally{Arrays.fill(payload,(byte)0);}
    }
    private static byte[] historyPayload(String operation,String sender,String value,boolean outgoing,boolean unsupported)throws Exception{return utf8(new JSONObject().put("operationId",operation).put("senderDeviceId",sender).put("text",value).put("outgoing",outgoing).put("unsupported",unsupported).toString());}
    public String sendText(String group,String message)throws Exception{String op=queueText(group,message);drainInternal();return op;}
    /** Queued only, not delivered. The explicit drain handles exact immutable retries. */
    public String queueText(String group,String message)throws Exception{
        if(message==null||message.trim().isEmpty()||utf8(message).length>MAX_TEXT_BYTES)throw new IllegalArgumentException("Invalid MLS text");
        guard();GroupApi.State accepted=catalogue(group);
        // A durably authenticated removal is already authoritative for denial.
        // Do not republish a credential, touch the outbox or query the network
        // before rejecting it. Only a later authenticated sync can change this.
        if(accepted!=null&&!accepted.hasDevice(session.deviceId))throw new SecurityException("Group cryptographic membership unavailable");
        initialize();drainInternal();if(!syncSliceInternal(group,8))throw new CatchUpRequired();GroupApi.State current=catalogue(group);if(current==null||!current.hasDevice(session.deviceId))throw new SecurityException("Group cryptographic membership unavailable");
        guard();GroupApi.State latest=api.state(group);guard();rosterUnchanged(current,latest);verifyRoster(current);byte[] clear=utf8(new JSONObject().put("text",message).toString());
        try{MlsCustody.Snapshot base=store.snapshot();MlsCustody.Candidate encrypted=store.nativeCall(base,fields("encrypt",group).put("bytes",arr(clear)));JSONObject r=encrypted.result();if(r.getLong("epoch")!=current.epoch)throw new SecurityException("Native send epoch mismatch");String opId=GroupApi.newOperationId();GroupApi.PreparedOperation op=api.prepareApplication(group,opId,current.epoch,bytes(r.getJSONArray("bytes"),MlsCustody.MAX_RECORD));byte[] payload=historyPayload(opId,session.deviceId,message,true,false);try{stage(base,encrypted,op,MlsCustody.Kind.MESSAGE,payload);}finally{Arrays.fill(payload,(byte)0);}return opId;}finally{Arrays.fill(clear,(byte)0);}
    }
    public List<Message> history(String group,long after,int limit)throws Exception{guard();List<Message> result=new ArrayList<>();for(MlsCustody.HistoryRow row:store.history(group,after,limit))try{result.add(new Message(row.sequence,new JSONObject(text(row.payload)),row.serverCreatedAtMillis));}finally{Arrays.fill(row.payload,(byte)0);}return Collections.unmodifiableList(result);}
    static final class LocalGroup {final String id,title,role;final boolean active,pending,awaitingEcho;final long cursor,read;LocalGroup(String id,String title,String role,boolean active,boolean pending,boolean awaitingEcho,long cursor,long read){this.id=id;this.title=title;this.role=role;this.active=active;this.pending=pending;this.awaitingEcho=awaitingEcho;this.cursor=cursor;this.read=read;}}
    List<LocalGroup> localGroups()throws Exception{guard();Map<String,LocalGroup> rows=new LinkedHashMap<>();for(String id:store.catalogueIds()){GroupApi.State s=catalogue(id);rows.put(id,new LocalGroup(id,s.title,s.hasDevice(session.deviceId)?s.requireDevice(session.deviceId).role:null,s.hasDevice(session.deviceId),false,store.awaitingMembershipEcho(id),store.cursor(id),store.readSequence(id)));}
        List<MlsCustody.Outbox> pending=store.listOutbox();try{for(MlsCustody.Outbox item:pending)if(item.kind==MlsCustody.Kind.CREATE||item.kind==MlsCustody.Kind.COMMIT){LocalGroup prior=rows.get(item.groupId);String title=prior==null?new JSONObject(text(item.body())).getString("title"):prior.title;rows.put(item.groupId,new LocalGroup(item.groupId,title,prior==null?null:prior.role,false,true,prior!=null&&prior.awaitingEcho,prior==null?0:prior.cursor,prior==null?0:prior.read));}}finally{for(MlsCustody.Outbox item:pending)item.close();}return new ArrayList<>(rows.values());}
    /** Member labels derive only from previously explicitly pinned root/device and verified MLS
     * credential, or the actual own enrollment. Unknown label is null, never server display name.
     * MLS signing-key fingerprint is separately labeled public key fingerprint, not a device fingerprint. */
    static final class RosterMember {
        final GroupApi.Member certificate;final String id,address,identityFingerprint,deviceFingerprint,mlsFingerprint;final boolean currentDevice,identityKnown,removable;
        RosterMember(GroupApi.Member cert,String id,String address,String identityFp,String deviceFp,String mlsFp,boolean self,boolean known,boolean remove){certificate=cert;this.id=id;this.address=address;identityFingerprint=identityFp;deviceFingerprint=deviceFp;mlsFingerprint=mlsFp;currentDevice=self;identityKnown=known;removable=remove;}
    }
    static final class PendingMembership {final String operation,kind,stage;final RosterMember target;PendingMembership(String op,String kind,String stage,RosterMember target){operation=op;this.kind=kind;this.stage=stage;this.target=target;}}
    static final class RosterSnapshot {final GroupApi.State state;final String selfRole;final boolean active,canManage;final List<RosterMember> members;final PendingMembership pending;
        RosterSnapshot(GroupApi.State state,String role,boolean active,boolean manage,List<RosterMember> members,PendingMembership pending){this.state=state;selfRole=role;this.active=active;canManage=manage;this.members=Collections.unmodifiableList(members);this.pending=pending;}}
    private static String fingerprint(byte[] raw)throws Exception{byte[] digest=java.security.MessageDigest.getInstance("SHA-256").digest(raw);StringBuilder out=new StringBuilder();for(int i=0;i<digest.length;i++){if(i>0&&i%2==0)out.append(' ');out.append(String.format(Locale.ROOT,"%02X",digest[i]&255));}return out.toString();}
    private String memberId(String group,String device)throws Exception{byte[] digest=java.security.MessageDigest.getInstance("SHA-256").digest(utf8(custodyBinding()+"\n"+group+"\n"+device));StringBuilder id=new StringBuilder("mls-member:");for(byte b:digest)id.append(String.format(Locale.ROOT,"%02x",b&255));return id.toString();}
    private RosterMember rosterMember(String group,GroupApi.Member m,String selfRole,boolean canManage)throws Exception{
        boolean self=session.deviceId.equals(m.deviceId);String address=null,identity=null,device=null;boolean known=false;
        if(self){requireOwn(m);address=session.address;identity=enrollmentLease.device.identityFingerprint;device=local.fingerprint;known=true;}
        else try{PeerPin pin=pins.confirmed(m.deviceId);if(pin!=null&&pin.deviceId.equals(m.deviceId)&&pin.identityId.equals(m.identityId)){
            GroupWire.verify(GroupWire.credentialBinding(m.identityId,m.deviceId,m.mlsSignatureKey),m.mlsSignature,pin.deviceSigningKey);address=pin.address;identity=fingerprint(GroupWire.canonicalBase64(pin.rootPublicKey,32,32));device=pin.deviceFingerprint;known=true;
        }}catch(SecurityException unavailable){/* actual checkpoint membership retained, identity label unknown */}
        boolean remove=canManage&&!self&&!"owner".equals(m.role)&&("owner".equals(selfRole)||"member".equals(m.role));
        return new RosterMember(m,memberId(group,m.deviceId),address,identity,device,fingerprint(GroupWire.canonicalBase64(m.mlsSignatureKey,32,32)),self,known,remove);
    }
    private PendingMembership describeMembershipChange(String group,GroupApi.State prior,List<GroupApi.Member> next,String operation,String stage)throws Exception{
        List<GroupApi.Member> added=new ArrayList<>(),removed=new ArrayList<>();for(GroupApi.Member m:next)if(prior==null||!prior.hasDevice(m.deviceId))added.add(m);if(prior!=null)for(GroupApi.Member m:prior.members){boolean retained=false;for(GroupApi.Member n:next)if(n.deviceId.equals(m.deviceId)){retained=true;break;}if(!retained)removed.add(m);}
        String kind=added.size()==1&&removed.isEmpty()?"ADD":removed.size()==1&&added.isEmpty()?"REMOVE":"CHANGE";GroupApi.Member target="ADD".equals(kind)?added.get(0):"REMOVE".equals(kind)?removed.get(0):null;
        return new PendingMembership(operation,kind,stage,target==null?null:rosterMember(group,target,null,false));
    }
    private PendingMembership membershipPending(String group,GroupApi.State prior)throws Exception{
        List<MlsCustody.Outbox> items=store.listOutbox();try{for(MlsCustody.Outbox item:items)if(item.groupId.equals(group)&&(item.kind==MlsCustody.Kind.CREATE||item.kind==MlsCustody.Kind.COMMIT)){
            JSONArray rows=new JSONObject(text(item.body())).getJSONArray("members");List<GroupApi.Member> members=new ArrayList<>();for(int i=0;i<rows.length();i++)members.add(GroupApi.Member.fromJson(rows.getJSONObject(i)));return describeMembershipChange(group,prior,members,item.id,"STAGED");}}
        finally{for(MlsCustody.Outbox item:items)item.close();}
        MlsCustody.MembershipEcho echo=store.nextMembershipEcho(group);if(echo!=null)return describeMembershipChange(group,prior,GroupApi.State.fromJson(new JSONObject(text(echo.state()))).members,echo.operationId,"AWAITING_ECHO");return null;
    }
    /** Projection uses locally authenticated checkpoint, never latest server roster alone. A live
     * management permission needs complete ordered sync and exact same server epoch/revision/roster. */
    RosterSnapshot roster(String group,boolean caughtUp)throws Exception{
        guard();GroupApi.State state=catalogue(group);PendingMembership pending=membershipPending(group,state);if(state==null)return new RosterSnapshot(null,null,false,false,new ArrayList<>(),pending);
        boolean active=state.hasDevice(session.deviceId);String role=active?state.requireDevice(session.deviceId).role:null;boolean manage=caughtUp&&active&&pending==null&&!"member".equals(role);if(active)requireOwn(state.requireDevice(session.deviceId));
        if(manage){guard();GroupApi.State remote=api.state(group);guard();rosterUnchanged(state,remote);}
        List<RosterMember> members=new ArrayList<>();for(GroupApi.Member m:state.members)members.add(rosterMember(group,m,role,manage));return new RosterSnapshot(state,role,active,manage,members,pending);
    }
    PendingMembership pendingMembership(String group)throws Exception{return membershipPending(group,catalogue(group));}
    List<Message> latestHistory(String group,int limit)throws Exception{guard();List<Message> result=new ArrayList<>();for(MlsCustody.HistoryRow row:store.historyTail(group,limit))try{result.add(new Message(row.sequence,new JSONObject(text(row.payload)),row.serverCreatedAtMillis));}finally{Arrays.fill(row.payload,(byte)0);}return result;}
    static final class UnreadProjection {final int incoming;final boolean uncertain;UnreadProjection(int n,boolean u){incoming=n;uncertain=u;}}
    /** Count only authenticated incoming message history after confirmed read cursor. Bound local
     * decrypt work; if more records exist, return known lower bound and mark uncertain. */
    UnreadProjection unreadIncoming(String group,long read)throws Exception{guard();long count=store.historyCountAfter(group,read),after=read;int incoming=0,seen=0;while(seen<256&&seen<count){List<MlsCustody.HistoryRow> rows=store.history(group,after,Math.min(100,256-seen));if(rows.isEmpty())return new UnreadProjection(incoming,true);for(MlsCustody.HistoryRow row:rows){try{Message m=new Message(row.sequence,new JSONObject(text(row.payload)),row.serverCreatedAtMillis);if(!m.outgoing)incoming++;seen++;after=row.sequence;}finally{Arrays.fill(row.payload,(byte)0);}}}return new UnreadProjection(incoming,seen<count);}
    long historyCountAfter(String group,long cursor){guard();return store.historyCountAfter(group,cursor);}
    static final class PendingProjection {final Message message;final boolean failed;PendingProjection(Message m,boolean f){message=m;failed=f;}}
    List<PendingProjection> pendingMessages(String group)throws Exception{guard();List<PendingProjection> result=new ArrayList<>();List<MlsCustody.Outbox> items=store.listOutbox();try{for(MlsCustody.Outbox item:items)if(item.kind==MlsCustody.Kind.MESSAGE&&item.groupId.equals(group)){byte[] p=item.localPayload();if(p==null)continue;try{result.add(new PendingProjection(new Message(0,new JSONObject(text(p))),false));}finally{Arrays.fill(p,(byte)0);}}}finally{for(MlsCustody.Outbox i:items)i.close();}
        for(MlsCustody.FailedRow failed:store.failedRows(group,50))try{result.add(new PendingProjection(new Message(0,new JSONObject(text(failed.payload))),true));}finally{Arrays.fill(failed.payload,(byte)0);}return result;}
    String senderAddress(String deviceId)throws Exception{guard();if(session.deviceId.equals(deviceId))return session.address;try{PeerPin p=pins.confirmed(deviceId);return p==null?null:p.address;}catch(SecurityException unavailable){return null;}}
    List<GroupApi.ReadReceipt> readReceipts(String group)throws Exception{guard();GroupApi.State state=catalogue(group);if(state==null||!state.hasDevice(session.deviceId))return Collections.emptyList();List<GroupApi.ReadReceipt> receipts=api.readReceipts(group);guard();return receipts;}
    public long cursor(String group){guard();return store.cursor(group);}
    public void markRead(String group)throws Exception{guard();long n=store.cursor(group);GroupApi.State local=catalogue(group);if(n==0||local==null||!local.hasDevice(session.deviceId))throw new SecurityException("Group unavailable");api.markRead(group,n);guard();store.markRead(group,n);}
    @Override public void close()throws Exception{if(Thread.currentThread()!=workerThread)throw new IllegalStateException("Wrong group worker thread");if(closed)return;closed=true;try{store.close();}finally{try{api.close();chat.close();}finally{enrollmentLease.close();}}}
}
