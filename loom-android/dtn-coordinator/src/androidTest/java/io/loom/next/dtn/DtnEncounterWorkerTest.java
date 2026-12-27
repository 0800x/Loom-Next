/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.dtn;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import io.loom.next.dtn.radio.*;
import static org.junit.Assert.*;

/** Actual Android SQLite/Keystore + real original link wire. No real radios or server. Host CI
 * uses identical tests with explicit desktop SQLite/JCE adapters; Android instrumentation separate. */
@RunWith(AndroidJUnit4.class)
public final class DtnEncounterWorkerTest {
    private static Context context(){return InstrumentationRegistry.getInstrumentation().getTargetContext();}
    private static final long NOW=1893455000000L, DAY=86400000L;
    private static DtnCustody.Scope scope(){String id=UUID.randomUUID().toString();return new DtnCustody.Scope("node:test","acc_"+id,"chn:"+id,"dev_"+id);}
    private static DtnCustody open(DtnCustody.Scope s)throws Exception{return DtnCustody.open(context(),s,requested->s.equals(requested));}
    private static final class Signer implements DtnNearbySession.Signer {final Ed25519PrivateKeyParameters key;Signer(int start){byte[] seed=new byte[32];for(int i=0;i<32;i++)seed[i]=(byte)(start+i);key=new Ed25519PrivateKeyParameters(seed,0);Arrays.fill(seed,(byte)0);}public byte[] devicePublicKey(){return key.generatePublicKey().getEncoded();}public byte[] sign(byte[] data){Ed25519Signer s=new Ed25519Signer();s.init(true,key);s.update(data,0,data.length);return s.generateSignature();}}
    private static final class Pair implements AutoCloseable{final DtnNearbySession sender,receiver;Pair(int from,int to,boolean carry,long now){try(DtnNearbySession.Initiator init=DtnNearbySession.initiate(new Signer(from),true,now)){DtnNearbySession.Response response=DtnNearbySession.respond(init.hello(),new Signer(to),carry,now);receiver=response.session;sender=init.finish(response.hello(),now);}}public void close(){sender.close();receiver.close();}}
    private static byte[] payload(String text){return text.getBytes(StandardCharsets.UTF_8);}
    private static byte[] outer(String id,int hops,int copies,long expiry,byte[] encrypted){return DtnWire.encodeOuter(new DtnWire.Outer(id,DtnWire.Scope.DOMESTIC_RELAY,payload("private-mailbox-token-sentinel-123"),expiry,DtnWire.Priority.URGENT,6,hops,copies,encrypted));}
    private static String name(DtnCustody.Scope s)throws Exception{byte[] hash=MessageDigest.getInstance("SHA-256").digest(payload(s.nodeId+"\n"+s.accountId+"\n"+s.identityId+"\n"+s.deviceId));StringBuilder out=new StringBuilder();for(byte v:hash)out.append(String.format(Locale.ROOT,"%02x",v&255));return out.toString();}
    private static File dir(){return new File(context().getNoBackupFilesDir(),"loom-dtn-custody-v1");}
    private static void cleanup(DtnCustody.Scope s)throws Exception{KeyStore k=KeyStore.getInstance("AndroidKeyStore");k.load(null);k.deleteEntry("loom.next.dtn.wrap.v1."+name(s));File[] files=dir().listFiles();if(files!=null)for(File f:files)if(f.getName().startsWith(name(s)))f.delete();}

    private static DtnEncounterWorker.Result[] round(DtnCustody.Scope a,DtnCustody.Scope b,boolean carryA,boolean carryB,boolean loseAck,long now)throws Exception{
        ExecutorService workers=Executors.newFixedThreadPool(2);
        try(LoopbackFixture link=new LoopbackFixture()){
            RawLink remote=loseAck?new RawLink(){
                int sends;
                public void send(byte[] frame,long timeout)throws IOException{if(++sends==2){link.b.close();throw new IOException("intentional ACK loss");}link.b.send(frame,timeout);}
                public byte[] receive(long timeout)throws IOException{return link.b.receive(timeout);}
                public boolean isClosed(){return link.b.isClosed();}
                public void close(){link.b.close();}
            }:link.b;
            Future<DtnEncounterWorker.Result> x=workers.submit(()->{try(DtnCustody c=open(a)){return DtnEncounterWorker.run(DtnEncounterWorker.Role.INITIATOR,link.a,c,new Signer(1),carryA,8,()->true,()->now,()->{});}});
            Future<DtnEncounterWorker.Result> y=workers.submit(()->{try(DtnCustody c=open(b)){return DtnEncounterWorker.run(DtnEncounterWorker.Role.RESPONDER,remote,c,new Signer(55),carryB,8,()->true,()->now,()->{});}});
            return new DtnEncounterWorker.Result[]{x.get(60,TimeUnit.SECONDS),y.get(60,TimeUnit.SECONDS)};
        }finally{workers.shutdownNow();}
    }
    private static void seed(DtnCustody.Scope s,String id,int copies)throws Exception{try(DtnCustody c=open(s)){c.putLocalOutbound("op-"+id,"msg-"+id,id,outer(id,0,copies,NOW+DAY,payload("opaque-"+id)),NOW);}}
    @Test public void actualTcpDuplexAndSqliteCustody()throws Exception{
        DtnCustody.Scope a=scope(),b=scope();String x="packet-a-123",y="packet-b-123";
        try{seed(a,x,4);seed(b,y,4);DtnEncounterWorker.Result[] r=round(a,b,true,true,false,NOW);
            for(DtnEncounterWorker.Result z:r){assertEquals(DtnEncounterWorker.Failure.NONE,z.failure);assertTrue(z.authenticated);assertTrue(z.turnCompleted);assertEquals(1,z.outboundHopAccepted);assertEquals(1,z.inboundStored);assertFalse(z.recipientDeliveryConfirmed());}
            try(DtnCustody c=open(a)){assertEquals(2,c.read(x).copiesRemaining);assertEquals(2,c.read(y).copiesRemaining);}
            try(DtnCustody c=open(b)){assertEquals(2,c.read(x).copiesRemaining);assertEquals(2,c.read(y).copiesRemaining);}
        }finally{cleanup(a);cleanup(b);}
    }
    @Test public void actualLostAckResumesExactReservationAndSpendsOnce()throws Exception{
        DtnCustody.Scope a=scope(),b=scope();String x="packet-loss-123";
        try{seed(a,x,4);DtnEncounterWorker.Result[] first=round(a,b,true,true,true,NOW);assertEquals(0,first[0].outboundHopAccepted);assertNotEquals(DtnEncounterWorker.Failure.NONE,first[0].failure);
            DtnCustody.Prepared pending;try(DtnCustody c=open(a)){assertEquals(4,c.read(x).copiesRemaining);pending=c.preparedTransfers(8).get(0);}
            try(DtnCustody c=open(b)){assertEquals(2,c.read(x).copiesRemaining);}
            DtnEncounterWorker.Result[] next=round(a,b,true,true,false,NOW+120000);assertEquals(DtnEncounterWorker.Failure.NONE,next[0].failure);assertEquals(DtnEncounterWorker.Failure.NONE,next[1].failure);assertEquals(1,next[0].outboundHopAccepted);assertEquals(1,next[1].inboundDuplicates);
            try(DtnCustody c=open(a)){assertEquals(2,c.read(x).copiesRemaining);assertTrue(c.preparedTransfers(8).isEmpty());assertArrayEquals(pending.exactFrameBytes(),c.readTransfer(pending.transmissionId).exactFrameBytes());}
            try(DtnCustody c=open(b)){assertEquals(2,c.read(x).copiesRemaining);}
        }finally{cleanup(a);cleanup(b);}
    }
    @Test public void noGenericLastCopyOrUnapprovedCarry()throws Exception{
        DtnCustody.Scope a=scope(),b=scope();String x="packet-last-123",y="packet-unapproved-123";
        try{seed(a,x,1);seed(a,y,4);DtnEncounterWorker.Result[] r=round(a,b,true,false,false,NOW);assertEquals(DtnEncounterWorker.Failure.NONE,r[0].failure);assertEquals(DtnEncounterWorker.Failure.NONE,r[1].failure);assertEquals(0,r[0].outboundHopAccepted);
            try(DtnCustody c=open(a)){assertEquals(1,c.read(x).copiesRemaining);assertEquals(4,c.read(y).copiesRemaining);}
            try(DtnCustody c=open(b)){assertNull(c.read(x));assertNull(c.read(y));}
        }finally{cleanup(a);cleanup(b);}
    }
    @Test public void peerProjectionSkipsEarlierAcceptedAndOversizedRows()throws Exception{
        DtnCustody.Scope a=scope();String target="packet-target-123";
        try(DtnCustody c=open(a);Pair peer=new Pair(1,55,true,NOW)){
            for(int i=0;i<52;i++){
                String id=String.format(Locale.ROOT,"packet-prior-%03d",i);
                c.putLocalOutbound("op-"+id,"msg-"+id,id,outer(id,0,4,NOW+DAY,payload(id)),NOW);
                DtnCustody.Prepared p=c.prepareOrResume(id,peer.sender,NOW);
                DtnWire.Transfer t=peer.receiver.receiveTransfer(c.protectPrepared(p,peer.sender,NOW));
                c.receiveProtectedAck(peer.sender,peer.receiver.sendAck(new DtnWire.HopAck(t.transmissionId,t.packetId,NOW,false)),NOW);
            }
            String big="packet-oversized-123";c.putLocalOutbound("op-"+big,"msg-"+big,big,outer(big,0,4,NOW+DAY,new byte[DtnWire.MAX_PAYLOAD_BYTES]),NOW);
            c.putLocalOutbound("op-"+target,"msg-"+target,target,outer(target,0,4,NOW+DAY,payload(target)),NOW+1);
            List<DtnCustody.Packet> eligible=c.eligibleForPeer(peer.sender,NOW+1,1);
            assertEquals(1,eligible.size());assertEquals(target,eligible.get(0).packetId);
            assertEquals(54,c.summary().queued);
        }finally{cleanup(a);}
    }
    @Test public void authenticatedRecipientProbeOnlyNegativeAndNoCustodyMutation()throws Exception{
        try(Pair peer=new Pair(1,55,true,NOW)){
            peer.sender.enableDuplex(true);peer.receiver.enableDuplex(false);
            byte[] probe=new byte[22];System.arraycopy(new byte[]{'C','N','R','P',1},0,probe,0,5);
            for(int i=5;i<21;i++)probe[i]=(byte)i;probe[21]=99;
            // Test-only original control fixture; production exposes no positive probe encoder.
            java.lang.reflect.Method seal=DtnNearbySession.class.getDeclaredMethod("seal",byte[].class);seal.setAccessible(true);
            byte[] wire=(byte[])seal.invoke(peer.sender,(Object)probe.clone());
            DtnNearbySession.Incoming result=peer.receiver.receiveDuplex(wire);
            assertEquals(DtnNearbySession.IncomingKind.PROBE_REJECTED,result.kind);
            assertNull(result.packetId);
            java.lang.reflect.Method open=DtnNearbySession.class.getDeclaredMethod("openClear",byte[].class);open.setAccessible(true);
            Object decoded=open.invoke(peer.sender,(Object)result.protectedProbeRejection());
            java.lang.reflect.Field clear=decoded.getClass().getDeclaredField("clear");clear.setAccessible(true);
            byte[] negative=(byte[])clear.get(decoded);
            assertEquals(22,negative.length);assertArrayEquals(new byte[]{'C','N','R','A',1},Arrays.copyOf(negative,5));
            assertArrayEquals(Arrays.copyOfRange(probe,5,21),Arrays.copyOfRange(negative,5,21));assertEquals(0,negative[21]);
            assertThrows(RuntimeException.class,()->peer.receiver.receiveDuplex(wire));
        }
    }
}
