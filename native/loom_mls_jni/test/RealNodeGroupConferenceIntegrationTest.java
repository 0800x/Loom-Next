package io.loom.next.session;

import io.loom.next.auth.AccountIdentity;
import io.loom.next.auth.DeviceBundle;
import io.loom.next.auth.GroupWire;
import io.loom.next.auth.VerifiedDevice;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.transport.NodeTransport;
import io.loom.next.mls.NativeMlsBridge;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;
import static org.junit.Assert.*;

/** Actual original Rust OpenMLS through host JNI + genuine isolated original
 * Loom Node. In-memory test fixture only, NOT Android durable state/Keystore. */
public class RealNodeGroupConferenceIntegrationTest {
    private static final String ORIGIN="https://127.0.0.1:18483";
    private static final String PASSWORD="disposable-mls-integration-"+UUID.randomUUID();
    private static final Map<String,byte[]> NO_WELCOMES=Collections.emptyMap();
    private static final Map<String,String> NO_CLAIMS=Collections.emptyMap();

    private static JSONArray ints(byte[] v){JSONArray a=new JSONArray();for(byte b:v)a.put(b&255);return a;}
    private static byte[] bytes(JSONArray a)throws Exception{byte[] out=new byte[a.length()];for(int i=0;i<out.length;i++){int b=a.getInt(i);assertTrue(b>=0&&b<=255);out[i]=(byte)b;}return out;}
    private static String timestamp(long value){SimpleDateFormat f=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",Locale.ROOT);f.setTimeZone(TimeZone.getTimeZone("UTC"));return f.format(new Date(value));}
    private static byte[] utf8(String s){return s.getBytes(StandardCharsets.UTF_8);}
    private static JSONObject args(String k,Object v)throws Exception{return new JSONObject().put(k,v);}
    private static class Native implements AutoCloseable{
        final String device;
        final byte[] key=new byte[32];
        long generation;
        byte[] sealed=new byte[0];
        Native(String device){this.device=device;new SecureRandom().nextBytes(key);}
        JSONObject call(String operation,String group,JSONObject extra,boolean accepted)throws Exception{
            JSONObject request=new JSONObject().put("operation",operation).put("device",ints(utf8(device))).put("key",ints(key))
                    .put("generation",generation).put("state",ints(sealed)).put("group",ints(group==null?new byte[0]:utf8(group)));
            if(extra!=null)for(String name:extra.keySet())request.put(name,extra.get(name));
            byte[] raw=utf8(request.toString()),response=null;
            try{
                response=NativeMlsBridge.request(raw);JSONObject json=new JSONObject(new String(response,StandardCharsets.UTF_8));
                if(!accepted){assertTrue("native must reject "+operation,json.has("error"));assertFalse(json.has("state"));return json;}
                assertFalse("native rejected "+operation,json.has("error"));
                assertEquals(generation+1,json.getLong("generation"));byte[] next=bytes(json.getJSONArray("state"));assertTrue(next.length>=28);
                Arrays.fill(sealed,(byte)0);sealed=next;generation++;
                return json.getJSONObject("result");
            }finally{Arrays.fill(raw,(byte)0);if(response!=null)Arrays.fill(response,(byte)0);}
        }
        byte[] init()throws Exception{return bytes(call("new",null,null,true).getJSONObject("pin").getJSONArray("signature_key"));}
        byte[] packageBytes()throws Exception{return bytes(call("keyPackage",null,null,true).getJSONArray("bytes"));}
        @Override public void close(){Arrays.fill(key,(byte)0);Arrays.fill(sealed,(byte)0);}
    }
    private static class Person {
        final byte[] entropy=DeviceBundle.generateSecret(),signing=DeviceBundle.generateSecret(),agreement=DeviceBundle.generateSecret();
        final AccountIdentity key=AccountIdentity.fromEntropy(entropy);
        final AccountApi.Session session;
        Person(AccountApi api,String label)throws Exception{
            String username=label+UUID.randomUUID().toString().replace("-","").substring(0,12);
            AccountApi.Registration r=api.register(username,label,PASSWORD,"MLS CI",key);assertNotNull(r.session);
            DeviceBundle bundle=DeviceBundle.create(entropy,signing,agreement,r.session.deviceId,"MLS CI",System.currentTimeMillis());
            AccountApi.PublishedDevice enrolled=api.publishInitialBundle(r.session,bundle,signing);
            session=api.refresh(r.session,enrolled,signing);assertEquals(key.identityId,session.identityId);
        }
    }
    /** Actual original Node gateway calls actual SFU validate endpoint. No
     * media socket, capture or fabricated JoinResponse. */
    private static int validate(char[] token,boolean alternate)throws Exception{
        URL target=new URL(ORIGIN+(alternate?"/realtime/v1/conference/rtc/validate":"/conference/rtc/validate")+"?sdk=android&auto_subscribe=0");
        HttpsURLConnection c=(HttpsURLConnection)target.openConnection();
        c.setInstanceFollowRedirects(false);c.setConnectTimeout(5000);c.setReadTimeout(8000);
        c.setRequestProperty("Authorization","Bearer "+new String(token));
        try{return c.getResponseCode();}finally{c.disconnect();}
    }
    private static VerifiedDevice trusted(ChatApi from,Person p)throws Exception{
        ChatApi.Peer peer=from.resolvePeer(p.session.address);peer.requirePin(p.key.identityId,p.key.publicKey);return peer.requireDevice(p.session.deviceId);
    }
    private static GroupApi.Event only(GroupApi.InboxPage page,GroupApi.EventKind kind)throws Exception{
        assertEquals(1,page.events.size());assertEquals(kind,page.events.get(0).kind);return page.events.get(0);
    }
    private static void verifyRoster(GroupApi.State s,GroupApi.Member alice,VerifiedDevice a,GroupApi.Member bob,VerifiedDevice b){
        assertTrue(s.requireDevice(alice.deviceId).same(alice));s.requireDevice(alice.deviceId).verify(a);
        if(bob!=null){assertTrue(s.requireDevice(bob.deviceId).same(bob));s.requireDevice(bob.deviceId).verify(b);assertEquals(2,s.members.size());}
        else assertEquals(1,s.members.size());
    }
    private static void readNativeMessage(Native receiver,GroupApi.Event event,GroupApi.State state,String sender,String clear)throws Exception{
        JSONObject decoded=receiver.call("receive",state.id,new JSONObject().put("bytes",ints(event.tlsBytes())).put("pins",state.nativePins()),true).getJSONObject("Application");
        assertArrayEquals(utf8(sender),bytes(decoded.getJSONArray("sender")));assertArrayEquals(utf8(clear),bytes(decoded.getJSONArray("plaintext")));
        assertEquals(sender,event.senderDeviceId);
    }

    @Test public void actualSignedNodeAndOriginalNativeGroupRoundTrip()throws Exception{
        String endpoint=System.getenv("LOOM_TEST_NODE_URL");assertEquals("Only disposable loopback Node is allowed",ORIGIN,endpoint);
        KeyStore trust=KeyStore.getInstance("PKCS12");
        try(InputStream in=Files.newInputStream(Path.of(System.getenv("LOOM_TEST_NODE_TRUSTSTORE")))){trust.load(in,"changeit".toCharArray());}
        TrustManagerFactory managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());managers.init(trust);
        SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(null,managers.getTrustManagers(),null);
        SSLSocketFactory before=HttpsURLConnection.getDefaultSSLSocketFactory();HttpsURLConnection.setDefaultSSLSocketFactory(ssl.getSocketFactory());
        try{
            JSONObject raw=new JSONObject(NodeTransport.fetchDiscovery(ORIGIN));
            DiscoveryVerifier.Verified node=DiscoveryVerifier.verify(ORIGIN,raw.getString("endpoint"),raw.getString("protocol"),
                    raw.getString("nodeId"),raw.getString("publicKey"),raw.getString("signature"));
            AccountApi account=new AccountApi(node,node.nodeId);
            Person alice=new Person(account,"mlsalice"),bob=new Person(account,"mlsbob");
            try(ChatApi aChat=new ChatApi(node,node.nodeId,alice.session,alice.signing);ChatApi bChat=new ChatApi(node,node.nodeId,bob.session,bob.signing)){
                VerifiedDevice aDevice=trusted(aChat,alice),bDevice=trusted(bChat,bob);
                trusted(aChat,bob);trusted(bChat,alice);
                assertThrows(SecurityException.class,()->new GroupApi(node,node.nodeId,alice.session,bDevice,alice.signing));
                assertThrows(SecurityException.class,()->new GroupApi(node,node.nodeId,alice.session,aDevice,bob.signing));
                try(GroupApi a=new GroupApi(node,node.nodeId,alice.session,aDevice,alice.signing);
                    GroupApi b=new GroupApi(node,node.nodeId,bob.session,bDevice,bob.signing);
                    Native aNative=new Native(alice.session.deviceId);Native bNative=new Native(bob.session.deviceId)){
                    GroupApi.Member own=a.ownCredential(aNative.init(),"owner"),peer=b.ownCredential(bNative.init(),"member");
                    GroupApi.Member ownPublished=a.publishCredential(own),peerPublished=b.publishCredential(peer);
                    assertTrue(own.sameCertificate(ownPublished));assertTrue(peer.same(peerPublished));
                    GroupApi.Member fromDirectory=a.credential(peer.deviceId);fromDirectory.verify(bDevice);assertTrue(peer.same(fromDirectory));
                    GroupApi.MemberProfile profile=a.memberProfile(peer.deviceId);profile.requireMember(peer);assertEquals(bob.session.address,profile.address);
                    assertThrows(SecurityException.class,()->fromDirectory.verify(aDevice));
                    assertEquals(0,b.availableKeyPackages());
                    String expires=timestamp(System.currentTimeMillis()+7L*86400000L);
                    GroupApi.PreparedOperation packageOperation=b.preparePackage(GroupApi.newOperationId(),bNative.packageBytes(),expires);
                    assertArrayEquals(packageOperation.body(),b.restoreOperation(packageOperation.path,packageOperation.body()).body());
                    assertEquals(packageOperation.operationId,b.submitPackage(packageOperation));
                    assertEquals(packageOperation.operationId,b.submitPackage(b.restoreOperation(packageOperation.path,packageOperation.body())));
                    assertEquals(1,b.availableKeyPackages());
                    // Expired resurrection is allowed only as the original immutable signed request, not
                    // a newly prepared package. Actual server rejection must be classified precisely.
                    String oldId=GroupApi.newOperationId(),oldDate=timestamp(System.currentTimeMillis()-10000),oldSerialized=GroupWire.base64(bNative.packageBytes());
                    JSONObject oldBody=new JSONObject().put("id",oldId).put("serialized",oldSerialized).put("expiresAt",oldDate)
                            .put("signature",GroupWire.sign(bob.signing,GroupWire.packageBinding(bob.session.identityId,bob.session.deviceId,oldId,oldSerialized,oldDate)));
                    GroupApi.PreparedOperation expired=b.restoreOperation("/api/v1/groups/key-packages",utf8(oldBody.toString()));
                    assertTrue(assertThrows(GroupApi.HttpError.class,()->b.submitPackage(expired)).expiredPackageRejection());
                    GroupApi.KeyPackage claimed=a.claim(peer.deviceId);claimed.verify(peer,bDevice,System.currentTimeMillis());assertEquals(0,b.availableKeyPackages());
                    assertEquals("key_package_unavailable",assertThrows(GroupApi.HttpError.class,()->a.claim(peer.deviceId)).code);
                    assertThrows(SecurityException.class,()->claimed.verify(own,aDevice,System.currentTimeMillis()));
                    String group=GroupApi.newOperationId();List<GroupApi.Member> members=Arrays.asList(own,peer);
                    assertEquals(0,aNative.call("create",group,null,true).getLong("epoch"));
                    JSONArray packages=new JSONArray().put(new JSONArray().put(ints(claimed.tlsBytes())).put(peer.nativePin()));
                    JSONObject added=aNative.call("add",group,args("packages",packages),true);
                    GroupApi.PreparedOperation create=a.prepareCreate(group,GroupApi.newOperationId(),"  گروه آزمایشی  ",members,added.getLong("epoch"),
                        bytes(added.getJSONArray("commit")),Collections.singletonMap(peer.deviceId,bytes(added.getJSONArray("welcome"))),Collections.singletonMap(peer.deviceId,claimed.claimId));
                    GroupApi.State state=a.submitChange(create);
                    assertTrue(state.same(a.submitChange(a.restoreOperation(create.path,create.body()))));verifyRoster(state,own,aDevice,peer,bDevice);
                    assertTrue(a.list().contains(group));assertTrue(b.list().contains(group));assertEquals(1,state.sequence);
                    assertEquals(1,aNative.call("acceptPending",group,args("pins",state.nativePins()),true).getLong("epoch"));
                    GroupApi.Event welcome=only(b.inbox(group,0),GroupApi.EventKind.WELCOME);assertTrue(state.same(welcome.state));
                    verifyRoster(welcome.state,own,aDevice,peer,bDevice);
                    assertEquals(1,bNative.call("join",group,new JSONObject().put("bytes",ints(welcome.tlsBytes())).put("pins",welcome.state.nativePins()),true).getLong("epoch"));
                    assertTrue(state.same(b.state(group)));
                    try(GroupConferenceApi ac=new GroupConferenceApi(a,state,()->true);
                        GroupConferenceApi bc=new GroupConferenceApi(b,state,()->true)){
                        if("true".equals(System.getenv("LOOM_CONFERENCE_DISABLED_TEST"))){
                            assertFalse(ac.view().available);assertFalse(bc.view().available);
                            assertThrows(SecurityException.class,()->ac.start(GroupConferenceApi.Kind.AUDIO,GroupConferenceApi.Mode.OPEN));
                            byte[] context=utf8("Loom-GroupCall-v1:"+UUID.randomUUID());
                            byte[] ak=bytes(aNative.call("exportCallKey",group,new JSONObject().put("bytes",ints(context)).put("epoch",state.epoch),true).getJSONArray("bytes"));
                            byte[] bk=bytes(bNative.call("exportCallKey",group,new JSONObject().put("bytes",ints(context)).put("epoch",state.epoch),true).getJSONArray("bytes"));
                            assertEquals(32,ak.length);assertArrayEquals(ak,bk);Arrays.fill(ak,(byte)0);Arrays.fill(bk,(byte)0);
                            bNative.call("exportCallKey",group,new JSONObject().put("bytes",ints(context)).put("epoch",state.epoch+1),false);
                        }else{
                        assertTrue(ac.view().available);assertFalse(bc.view().memberStart);
                        assertThrows(SecurityException.class,()->bc.start(GroupConferenceApi.Kind.AUDIO,GroupConferenceApi.Mode.OPEN));
                        GroupConferenceApi.Call call=ac.start(GroupConferenceApi.Kind.AUDIO,GroupConferenceApi.Mode.APPROVAL);
                        byte[] context=utf8("Loom-GroupCall-v1:"+call.id);
                        byte[] ak=bytes(aNative.call("exportCallKey",group,new JSONObject().put("bytes",ints(context)).put("epoch",state.epoch),true).getJSONArray("bytes"));
                        byte[] bk=bytes(bNative.call("exportCallKey",group,new JSONObject().put("bytes",ints(context)).put("epoch",state.epoch),true).getJSONArray("bytes"));
                        assertEquals(32,ak.length);assertArrayEquals(ak,bk);Arrays.fill(ak,(byte)0);Arrays.fill(bk,(byte)0);
                        try(GroupConferenceApi.Ticket at=ac.join(call.id,Collections.emptySet());GroupConferenceApi.Ticket bt=bc.join(call.id,Collections.emptySet())){
                            assertNotEquals(at.participantId,bt.participantId);
                            assertEquals("wss://127.0.0.1:18483/conference",at.primary.toString());
                            assertFalse(at.call.participant(at.participantId).microphone);assertFalse(bt.call.participant(bt.participantId).subscribe);
                            char[] token=bt.takeToken();assertTrue(token.length>30);assertThrows(IllegalStateException.class,bt::takeToken);
                            // Use one-shot token for the exact gateway (both documented paths)
                            // and prove the same token fails after actual leave.
                            try{
                                assertEquals(200,validate(token,false));assertEquals(200,validate(token,true));
                                assertNotNull(bc.heartbeat(call.id,bt.participantId).participant(bt.participantId));
                                assertThrows(SecurityException.class,()->bc.control(call.id,GroupConferenceApi.Action.END,null,null,null));
                                assertNull(bc.leave(call.id,bt.participantId).participant(bt.participantId));assertEquals(403,validate(token,false));
                            }finally{Arrays.fill(token,'\0');}
                            assertEquals(GroupConferenceApi.Phase.ENDED,ac.control(call.id,GroupConferenceApi.Action.END,null,null,null).phase);
                            assertThrows(Exception.class,()->ac.heartbeat(call.id,at.participantId));
                        }
                        }
                    }


                    String clearA=new JSONObject().put("text","سلام واقعی 🌱").toString();
                    JSONObject encrypted=aNative.call("encrypt",group,args("bytes",ints(utf8(clearA))),true);
                    GroupApi.PreparedOperation send=a.prepareApplication(group,GroupApi.newOperationId(),encrypted.getLong("epoch"),bytes(encrypted.getJSONArray("bytes")));
                    assertThrows(SecurityException.class,()->b.submitApplication(send));assertFalse(new String(send.body(),StandardCharsets.UTF_8).contains("سلام"));
                    GroupApi.MessageReceipt receipt=a.submitApplication(send),retry=a.submitApplication(a.restoreOperation(send.path,send.body()));
                    assertEquals(receipt.sequence,retry.sequence);assertEquals(receipt.operationId,retry.operationId);
                    GroupApi.Event incoming=only(b.inbox(group,1),GroupApi.EventKind.MESSAGE);
                    assertEquals(receipt.sequence,incoming.sequence);assertEquals(alice.session.accountId,incoming.senderAccountId);assertEquals(send.operationId,incoming.operationId);
                    readNativeMessage(bNative,incoming,state,alice.session.deviceId,clearA);
                    bNative.call("receive",group,new JSONObject().put("bytes",ints(incoming.tlsBytes())).put("pins",state.nativePins()),false);
                    // Preserve authoritative read evidence, never guess from delivery.
                    b.markRead(group,incoming.sequence);
                    assertTrue(a.readReceipts(group).stream().anyMatch(x->send.operationId.equals(x.operationId)&&x.readCount==1&&x.totalRecipients==1));

                    String clearB=new JSONObject().put("text","پاسخ رمزگذاری‌شده ✅").toString();
                    JSONObject back=bNative.call("encrypt",group,args("bytes",ints(utf8(clearB))),true);
                    GroupApi.PreparedOperation reply=b.prepareApplication(group,GroupApi.newOperationId(),back.getLong("epoch"),bytes(back.getJSONArray("bytes")));
                    GroupApi.MessageReceipt replyReceipt=b.submitApplication(reply);GroupApi.InboxPage aInbox=a.inbox(group,receipt.sequence);
                    GroupApi.Event response=only(aInbox,GroupApi.EventKind.MESSAGE);assertEquals(replyReceipt.sequence,response.sequence);
                    assertEquals(bob.session.accountId,response.senderAccountId);readNativeMessage(aNative,response,state,bob.session.deviceId,clearB);

                    JSONObject pendingOld=aNative.call("encrypt",group,args("bytes",ints(utf8("{\"text\":\"old epoch draft\"}"))),true);
                    GroupApi.PreparedOperation old=a.prepareApplication(group,GroupApi.newOperationId(),1,bytes(pendingOld.getJSONArray("bytes")));
                    GroupApi.PreparedOperation collision=a.prepareApplication(group,send.operationId,1,bytes(pendingOld.getJSONArray("bytes")));
                    assertEquals("group_operation_conflict",assertThrows(GroupApi.HttpError.class,()->a.submitApplication(collision)).code);
                    JSONObject removed=aNative.call("remove",group,args("remove",new JSONArray().put(ints(utf8(peer.deviceId)))),true);
                    GroupApi.PreparedOperation removal=a.prepareCommit(group,GroupApi.newOperationId(),state.title,Collections.singletonList(own),2,1,
                            bytes(removed.getJSONArray("commit")),NO_WELCOMES,NO_CLAIMS,null);
                    GroupApi.State after=a.submitChange(removal);assertTrue(after.same(a.submitChange(a.restoreOperation(removal.path,removal.body()))));
                    verifyRoster(after,own,aDevice,null,null);assertEquals(2,aNative.call("acceptPending",group,args("pins",after.nativePins()),true).getLong("epoch"));
                    // A distinct stale operation using the old CAS revision is definitively rejected;
                    // a retry of the original immutable operation above is instead accepted.
                    GroupApi.PreparedOperation staleCommit=a.prepareCommit(group,GroupApi.newOperationId(),state.title,Collections.singletonList(own),2,1,
                            bytes(removed.getJSONArray("commit")),NO_WELCOMES,NO_CLAIMS,null);
                    assertTrue(assertThrows(GroupApi.HttpError.class,()->a.submitChange(staleCommit)).definitiveCommitRejection());
                    GroupApi.InboxPage oldInbox=b.inbox(group,replyReceipt.sequence);GroupApi.Event removalEvent=only(oldInbox,GroupApi.EventKind.COMMIT);
                    assertTrue(after.same(removalEvent.state));assertEquals(alice.session.deviceId,removalEvent.senderDeviceId);
                    JSONObject left=bNative.call("receive",group,new JSONObject().put("bytes",ints(removalEvent.tlsBytes())).put("pins",after.nativePins()),true).getJSONObject("Commit");
                    assertEquals(2,left.getLong("epoch"));assertFalse(left.getBoolean("active"));
                    GroupApi.HttpError oldError=assertThrows(GroupApi.HttpError.class,()->a.submitApplication(old));assertTrue(oldError.definitiveMessageRejection());
                    GroupApi.PreparedOperation forbidden=b.prepareApplication(group,GroupApi.newOperationId(),1,bytes(back.getJSONArray("bytes")));
                    assertEquals("group_not_member",assertThrows(GroupApi.HttpError.class,()->b.submitApplication(forbidden)).code);
                    JSONObject fresh=aNative.call("encrypt",group,args("bytes",ints(utf8("{\"text\":\"after removal\"}"))),true);
                    GroupApi.PreparedOperation later=a.prepareApplication(group,GroupApi.newOperationId(),2,bytes(fresh.getJSONArray("bytes")));a.submitApplication(later);
                    assertTrue(b.inbox(group,removalEvent.sequence).events.isEmpty());
                    bNative.call("receive",group,new JSONObject().put("bytes",fresh.getJSONArray("bytes")).put("pins",after.nativePins()),false);
                    bNative.call("encrypt",group,args("bytes",ints(utf8("not authorized"))),false);
                    assertEquals("group_not_member",assertThrows(GroupApi.HttpError.class,()->b.state(group)).code);
                    assertThrows(SecurityException.class,()->a.restoreOperation("https://evil.invalid/api/v1/groups/x/messages",send.body()));
                }
            }finally{Arrays.fill(alice.entropy,(byte)0);Arrays.fill(alice.signing,(byte)0);Arrays.fill(alice.agreement,(byte)0);Arrays.fill(bob.entropy,(byte)0);Arrays.fill(bob.signing,(byte)0);Arrays.fill(bob.agreement,(byte)0);}
        }finally{HttpsURLConnection.setDefaultSSLSocketFactory(before);}
    }
}
