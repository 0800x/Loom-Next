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
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import java.io.InputStream;
import java.io.ByteArrayInputStream;
import java.security.cert.CertificateFactory;
import javax.net.ssl.X509TrustManager;
import java.util.Base64;
import java.util.Set;
import java.nio.charset.StandardCharsets;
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
public final class ConferenceNodeFixture implements AutoCloseable {
    public static final String ORIGIN="https://127.0.0.1:18483";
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
            if(extra!=null){
                java.util.Iterator<String> names=extra.keys();
                while(names.hasNext()){String name=names.next();request.put(name,extra.get(name));}
            }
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
    private static class Person implements AutoCloseable {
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
        public void close(){Arrays.fill(entropy,(byte)0);Arrays.fill(signing,(byte)0);Arrays.fill(agreement,(byte)0);}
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

    public static final String RELAY="turn:10.0.2.2:17882?transport=udp";
    public final X509TrustManager trustManager;
    public final SSLContext tls;
    private final SSLSocketFactory before;
    private Person alice,bob;private ChatApi aChat,bChat;private GroupApi a,b;private Native aNative,bNative;
    public GroupConferenceApi owner,member;
    public GroupConferenceApi.Call call;
    public GroupConferenceApi.Ticket ownerTicket,memberTicket;
    public byte[] ownerKey,memberKey;
    public ConferenceNodeFixture(String endpoint,String der)throws Exception{
        if(!ORIGIN.equals(endpoint)||der==null||der.length()>8192)throw new SecurityException("Disposable conference fixture only");
        KeyStore trust=KeyStore.getInstance(KeyStore.getDefaultType());trust.load(null);
        trust.setCertificateEntry("disposable",CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(Base64.getDecoder().decode(der))));
        TrustManagerFactory managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());managers.init(trust);
        trustManager=(X509TrustManager)managers.getTrustManagers()[0];tls=SSLContext.getInstance("TLS");tls.init(null,managers.getTrustManagers(),null);
        before=HttpsURLConnection.getDefaultSSLSocketFactory();HttpsURLConnection.setDefaultSSLSocketFactory(tls.getSocketFactory());
        try{
            JSONObject raw=new JSONObject(NodeTransport.fetchDiscovery(ORIGIN));
            DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(ORIGIN,raw.getString("endpoint"),raw.getString("protocol"),raw.getString("nodeId"),raw.getString("publicKey"),raw.getString("signature"));
            AccountApi account=new AccountApi(n,n.nodeId);alice=new Person(account,"sfuowner");bob=new Person(account,"sfumember");
            aChat=new ChatApi(n,n.nodeId,alice.session,alice.signing);bChat=new ChatApi(n,n.nodeId,bob.session,bob.signing);
            VerifiedDevice aDevice=trusted(aChat,alice),bDevice=trusted(bChat,bob);trusted(aChat,bob);trusted(bChat,alice);
            a=new GroupApi(n,n.nodeId,alice.session,aDevice,alice.signing);b=new GroupApi(n,n.nodeId,bob.session,bDevice,bob.signing);
            aNative=new Native(alice.session.deviceId);bNative=new Native(bob.session.deviceId);
            GroupApi.Member own=a.ownCredential(aNative.init(),"owner"),peer=b.ownCredential(bNative.init(),"member");
            a.publishCredential(own);b.publishCredential(peer);a.credential(peer.deviceId).verify(bDevice);
            GroupApi.PreparedOperation pack=b.preparePackage(GroupApi.newOperationId(),bNative.packageBytes(),timestamp(System.currentTimeMillis()+7L*86400000L));
            b.submitPackage(pack);GroupApi.KeyPackage claimed=a.claim(peer.deviceId);claimed.verify(peer,bDevice,System.currentTimeMillis());
            String group=GroupApi.newOperationId();List<GroupApi.Member> members=Arrays.asList(own,peer);
            aNative.call("create",group,null,true);
            JSONArray packages=new JSONArray().put(new JSONArray().put(ints(claimed.tlsBytes())).put(peer.nativePin()));
            JSONObject added=aNative.call("add",group,args("packages",packages),true);
            GroupApi.PreparedOperation create=a.prepareCreate(group,GroupApi.newOperationId(),"Disposable real conference",members,added.getLong("epoch"),
                    bytes(added.getJSONArray("commit")),Collections.singletonMap(peer.deviceId,bytes(added.getJSONArray("welcome"))),Collections.singletonMap(peer.deviceId,claimed.claimId));
            GroupApi.State state=a.submitChange(create);verifyRoster(state,own,aDevice,peer,bDevice);
            aNative.call("acceptPending",group,args("pins",state.nativePins()),true);
            GroupApi.Event welcome=only(b.inbox(group,0),GroupApi.EventKind.WELCOME);assertTrue(state.same(welcome.state));
            verifyRoster(welcome.state,own,aDevice,peer,bDevice);
            bNative.call("join",group,new JSONObject().put("bytes",ints(welcome.tlsBytes())).put("pins",welcome.state.nativePins()),true);
            owner=new GroupConferenceApi(a,state,()->true);member=new GroupConferenceApi(b,state,()->true);
            assertTrue(owner.view().available);call=owner.start(GroupConferenceApi.Kind.AUDIO,GroupConferenceApi.Mode.APPROVAL);
            byte[] context=utf8("Loom-GroupCall-v1:"+call.id);
            ownerKey=bytes(aNative.call("exportCallKey",group,new JSONObject().put("bytes",ints(context)).put("epoch",state.epoch),true).getJSONArray("bytes"));
            memberKey=bytes(bNative.call("exportCallKey",group,new JSONObject().put("bytes",ints(context)).put("epoch",state.epoch),true).getJSONArray("bytes"));
            assertEquals(32,ownerKey.length);assertArrayEquals(ownerKey,memberKey);
            ownerTicket=owner.join(call.id,Collections.singleton(RELAY));memberTicket=member.join(call.id,Collections.singleton(RELAY));
            assertFalse(ownerTicket.relays.isEmpty());assertFalse(memberTicket.relays.isEmpty());
            assertFalse(memberTicket.call.participant(memberTicket.participantId).microphone);
        }catch(Exception|Error failure){close();throw failure;}
    }
    public void close(){
        if(ownerTicket!=null)ownerTicket.close();if(memberTicket!=null)memberTicket.close();
        if(ownerKey!=null)Arrays.fill(ownerKey,(byte)0);if(memberKey!=null)Arrays.fill(memberKey,(byte)0);
        if(owner!=null&&call!=null)try{owner.control(call.id,GroupConferenceApi.Action.END,null,null,null);}catch(Exception ignored){}
        if(owner!=null)owner.close();if(member!=null)member.close();if(a!=null)a.close();if(b!=null)b.close();
        if(aChat!=null)aChat.close();if(bChat!=null)bChat.close();if(aNative!=null)aNative.close();if(bNative!=null)bNative.close();
        if(alice!=null)alice.close();if(bob!=null)bob.close();HttpsURLConnection.setDefaultSSLSocketFactory(before);
    }
}
