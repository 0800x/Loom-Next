/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;
import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import io.loom.next.auth.*;
import io.loom.next.identity.DiscoveryVerifier;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;
/** Real AndroidKeyStore/AtomicFile candidate ledger and production Direct-v1 verification.
 * Host gate runs identical methods with explicit desktop adapters, not Android claims. */
@RunWith(AndroidJUnit4.class)
public final class EncryptedChatStoreControlTest {
    private static final String CONV="conv_00000000-0000-4000-8000-000000000101",OTHER="conv_00000000-0000-4000-8000-000000000102",PEER="@bob:node.example:8443",ADDRESS="@alice:node.example:8443";
    private static byte[] seed(int n){byte[] b=new byte[32];Arrays.fill(b,(byte)n);return b;}
    private static String server(boolean incoming,int n){return (incoming?"rmsg_":"msg_")+"00000000-0000-4000-8000-"+String.format(Locale.ROOT,"%012d",n);}
    private static final class Fixture {
        final AccountApi.Session session;final VerifiedDevice own,peer;final Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();final String ns="test-"+UUID.randomUUID().toString().replace("-","");final KeystoreVault vault=new KeystoreVault(context,ns,"control-fold-test",4*1024*1024);
        Fixture()throws Exception{String origin="https://node.example:8443",pin="node:If4x36FUomFia_hUBG_SJxt77UtqvkWqWId-9H-XIbk";DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(origin,origin,DiscoveryVerifier.PROTOCOL,pin,"11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=","aHYow2J8DVnDod9hS16oU6gc+4KXyn6vlyEUlao3bH9Zcf2IammCaUYluxg4vMgIQXoj+Tv0MUYQqjMM+4+9CA==");AccountApi a=new AccountApi(n,pin);session=a.restoreSession(new JSONObject().put("username","alice").put("identityId",AccountIdentity.fromEntropy(seed(0)).identityId).put("accountId","acc-test").put("deviceId","dev_00000000-0000-4000-8000-000000000101").put("address",ADDRESS).put("accessToken","access-test").put("refreshToken","refresh-test"));own=bundle(0,1,2,session.deviceId);peer=bundle(3,4,5,"dev_00000000-0000-4000-8000-000000000102");}
        private static VerifiedDevice bundle(int identity,int sign,int agree,String id)throws Exception{DeviceBundle b=DeviceBundle.create(seed(identity),seed(sign),seed(agree),id,"Fixture",1760000000000L);AccountIdentity k=AccountIdentity.fromEntropy(seed(identity));return VerifiedDevice.verify(new JSONObject(new String(b.wireBytes(),StandardCharsets.UTF_8)),k.identityId,k.publicKey);}
        EncryptedChatStore open()throws Exception{return new EncryptedChatStore(new KeystoreVault(context,ns,"control-fold-test",4*1024*1024),session);}
        EncryptedChatStore configured()throws Exception{EncryptedChatStore s=open();s.pin(PEER,peer.identityId,AccountIdentity.fromEntropy(seed(3)).publicKey,session.nodeId);s.conversation(CONV,PEER,"Bob");s.conversation(OTHER,PEER,"Bob");return s;}
        DirectMessageCodec.VerifiedEnvelope evidence(boolean outgoing,String text,String reply){String envelope=DirectMessageCodec.encrypt(outgoing?ADDRESS:PEER,outgoing?own:peer,seed(outgoing?1:4),outgoing?peer.identityId:own.identityId,Arrays.asList(own,peer),text,reply);return DirectMessageCodec.decryptVerified(envelope,outgoing?ADDRESS:PEER,outgoing?own:peer,own,seed(2),peer.identityId,reply);}
        void queue(EncryptedChatStore s,String client,DirectMessageCodec.VerifiedEnvelope p)throws Exception{s.queue(CONV,client,p.exactCiphertext(),p.header.signature,p.verifiedPlaintext(),"snapshot",p.header.replyToMessageId,100L);}
        boolean receive(EncryptedChatStore store,String conv,String client,String message,DirectMessageCodec.VerifiedEnvelope p,long order,String type)throws Exception{
            String event="event-"+client+"-"+order;JSONObject row=new JSONObject().put("eventId",event).put("kind","message.created").put("order",order).put("payload",new JSONObject().put("conversationId",conv).put("clientId",client).put("serverOrder",order));store.stage("cursor-"+order,Collections.singletonList(row));return store.receiveTyped(event,conv,p.header.senderIdentityId,client,message,p.exactCiphertext(),p.header.signature,p.verifiedPlaintext(),own.identityId.equals(p.header.senderIdentityId),order,1000L+order,p.header.replyToMessageId,type);
        }
        JSONObject raw()throws Exception{byte[] bytes=vault.load();try{return new JSONObject(new String(bytes,StandardCharsets.UTF_8));}finally{Arrays.fill(bytes,(byte)0);}}
        void save(JSONObject j)throws Exception{byte[] b=j.toString().getBytes(StandardCharsets.UTF_8);try{vault.save(b);}finally{Arrays.fill(b,(byte)0);}}
        void cleanup()throws Exception{java.security.KeyStore k=java.security.KeyStore.getInstance("AndroidKeyStore");k.load(null);k.deleteEntry("loom.next."+ns+".vault.v1");File[] fs=context.getNoBackupFilesDir().listFiles();if(fs!=null)for(File file:fs)if(file.getName().startsWith("loom-"+ns+"-v1.enc"))file.delete();}
    }
    @Test public void actualVaultRestartAndCanonicalControlsNeverFoldDtnHints()throws Exception{
        Fixture f=new Fixture();try{EncryptedChatStore store=f.configured();String peerRow=f.peer.identityId+"|base-peer",ownRow=f.own.identityId+"|base-own";
            assertTrue(f.receive(store,CONV,"base-peer",server(true,1),f.evidence(false,"peer original",null),1,"TEXT"));assertTrue(f.receive(store,CONV,"base-own",server(false,2),f.evidence(true,"own original",null),2,"TEXT"));
            DirectMessageCodec.VerifiedEnvelope control=f.evidence(false,DirectControl.edit("base-peer","verified edit").encode(),null);
            assertEquals(EncryptedChatStore.LegacyStage.STAGED,store.stageLegacy(CONV,"untrusted-hint",control));assertTrue(store.controlFolds(CONV).isEmpty());assertEquals(1,store.legacyCandidateCount());store=f.open();assertTrue(store.controlFolds(CONV).isEmpty());
            assertTrue(f.receive(store,CONV,"real-edit",server(true,3),control,3,"SYSTEM"));assertEquals("verified edit",store.controlFolds(CONV).get(peerRow).editedText);assertEquals(0,store.legacyCandidateCount());assertFalse(store.canReply(CONV,peerRow));assertTrue(store.canControl(CONV,peerRow,DirectControl.Op.REACT));assertFalse(store.canControl(CONV,peerRow,DirectControl.Op.DELETE));
            DirectMessageCodec.VerifiedEnvelope edit=f.evidence(true,DirectControl.edit("base-own","own edited").encode(),null);store.queueControl(CONV,"own-edit",edit.exactCiphertext(),edit.header.signature,edit.verifiedPlaintext(),"snapshot",100L);assertNull(store.controlFolds(CONV).get(ownRow));assertEquals("SYSTEM",store.queued().get(0).getString("type"));store=f.open();assertEquals("SYSTEM",store.queued().get(0).getString("type"));assertNull(store.controlFolds(CONV).get(ownRow));
            store.sent("own-edit",server(false,4),4,1004L);assertEquals("own edited",store.controlFolds(CONV).get(ownRow).editedText);assertTrue(store.canControl(CONV,ownRow,DirectControl.Op.DELETE));assertFalse(store.canReply(CONV,ownRow));
            // Valid encrypted non-author delete and TEXT-wrapped control must never mutate Alice.
            assertTrue(f.receive(store,CONV,"attack",server(true,5),f.evidence(false,DirectControl.delete("base-own").encode(),null),5,"SYSTEM"));assertTrue(f.receive(store,CONV,"text-control",server(false,6),f.evidence(true,DirectControl.delete("base-own").encode(),null),6,"TEXT"));assertFalse(store.controlFolds(CONV).get(ownRow).deleted);
            DirectMessageCodec.VerifiedEnvelope del=f.evidence(true,DirectControl.delete("base-own").encode(),null);assertTrue(f.receive(store,CONV,"delete",server(false,7),del,7,"SYSTEM"));assertTrue(store.controlFolds(CONV).get(ownRow).deleted);assertFalse(store.canReply(CONV,ownRow));assertFalse(store.canControl(CONV,ownRow,DirectControl.Op.REACT));
            assertFalse(f.receive(store,CONV,"delete",server(false,7),del,8,"TEXT"));assertTrue(store.hasQuarantine(CONV));EncryptedChatStore reopened=f.open();assertTrue(reopened.controlFolds(CONV).get(ownRow).deleted);assertEquals("verified edit",reopened.controlFolds(CONV).get(peerRow).editedText);assertEquals("SYSTEM",reopened.message(f.own.identityId+"|delete").getString("type"));assertEquals(7,reopened.message(f.own.identityId+"|delete").getLong("order"));assertTrue(reopened.queued().isEmpty());
        }finally{f.cleanup();}
    }
}
