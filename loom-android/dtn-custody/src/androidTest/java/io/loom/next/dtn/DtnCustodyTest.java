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
import static org.junit.Assert.*;

/** Actual Android SQLite/Keystore + real original link wire. No real radios or server. Host CI
 * uses identical tests with explicit desktop SQLite/JCE adapters; Android instrumentation separate. */
@RunWith(AndroidJUnit4.class)
public final class DtnCustodyTest {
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
    private static byte[] sendIncoming(Pair peer,DtnCustody target,String tx,byte[] exact,String untrustedRoute,long now)throws Exception{return target.receiveProtectedTransfer(peer.receiver,peer.sender.sendTransfer(new DtnWire.Transfer(tx,exact,untrustedRoute)),now).protectedAck();}
    @Test public void exactLocalCorrelationLostAckRestartAndCopySpendOnlyOnAuthenticatedAck()throws Exception{
        DtnCustody.Scope a=scope(),b=scope();String id="packet-local-sentinel-123",op="operation-secret-sentinel-123",message="message-secret-sentinel-123";byte[] exact=outer(id,0,8,NOW+DAY,payload("encrypted-payload-sentinel-ABC"));String tx;byte[] frame;
        try{
            try(DtnCustody sender=open(a);DtnCustody receiver=open(b);Pair link=new Pair(1,55,true,NOW)){
                DtnCustody.Packet first=sender.putLocalOutbound(op,message,id,exact,NOW);assertEquals(8,first.copiesRemaining);assertEquals(0,first.hopsUsed);assertArrayEquals(exact,first.exactSourceBytes());assertEquals(first.version,sender.putLocalOutbound(op,message,id,exact,NOW).version);
                assertThrows(DtnCustody.Conflict.class,()->sender.putLocalOutbound(op,"different-message",id,exact,NOW));assertThrows(DtnCustody.Conflict.class,()->sender.putLocalOutbound(op,message,"different-packet-123",outer("different-packet-123",0,8,NOW+DAY,payload("encrypted")),NOW));
                assertThrows(DtnCustody.Conflict.class,()->sender.putLocalOutbound(op,message,id,outer(id,0,7,NOW+DAY,payload("encrypted-payload-sentinel-ABC")),NOW));
                try(Pair noCarry=new Pair(1,77,false,NOW)){assertThrows(IllegalArgumentException.class,()->sender.prepareOrResume(id,noCarry.sender,NOW));}
                DtnCustody.Prepared staged=sender.prepareOrResume(id,link.sender,NOW);assertNotNull(staged);tx=staged.transmissionId;frame=staged.exactFrameBytes();assertEquals(8,staged.copiesBefore);assertEquals(4,staged.copiesGranted);assertEquals(4,staged.copiesRetained);assertEquals("nearby:"+link.sender.remoteFingerprint(),staged.opportunityId);assertEquals(1,DtnWire.decodeOuter(staged.exactOuterBytes()).hopsUsed);assertNull(((DtnWire.Transfer)DtnWire.decodeFrame(frame)).destinationNodeDomain);
                assertEquals(8,sender.read(id).copiesRemaining);assertTrue(sender.read(id).hasPreparedTransfer());assertTrue(sender.eligible(NOW,10).isEmpty());assertArrayEquals(frame,sender.prepareOrResume(id,link.sender,NOW).exactFrameBytes());
                try(Pair other=new Pair(1,99,true,NOW)){assertThrows(DtnCustody.Conflict.class,()->sender.prepareOrResume(id,other.sender,NOW));}
                DtnCustody.Intake intake=receiver.receiveProtectedTransfer(link.receiver,sender.protectPrepared(staged,link.sender,NOW),NOW+111);assertEquals(DtnCustody.Disposition.ACCEPTED,intake.disposition);assertEquals(4,intake.effectiveCopiesRemaining);assertFalse(intake.recipientDeliveryConfirmed());assertEquals(4,receiver.read(id).copiesRemaining);assertNull(receiver.read(id).operationId);assertNull(receiver.read(id).messageId);
                // Lost protected ACK. Retain exactly same frame and full unspent local copy budget.
                sender.deferAndAbandonLink(link.sender,NOW+222,NOW+1000);assertEquals(8,sender.read(id).copiesRemaining);assertEquals(1,sender.read(id).attemptCount);assertEquals(DtnCustody.TransferState.PREPARED,sender.readTransfer(tx).state);assertArrayEquals(frame,sender.readTransfer(tx).exactFrameBytes());
            }
            try(DtnCustody sender=open(a);DtnCustody receiver=open(b);Pair link=new Pair(1,55,true,NOW+1000)){
                assertNull(sender.prepareOrResume(id,link.sender,NOW+999));DtnCustody.Prepared retry=sender.prepareOrResume(id,link.sender,NOW+1000);assertEquals(tx,retry.transmissionId);assertArrayEquals(frame,retry.exactFrameBytes());assertArrayEquals(exact,sender.read(id).exactSourceBytes());
                DtnCustody.Intake duplicate=receiver.receiveProtectedTransfer(link.receiver,sender.protectPrepared(retry,link.sender,NOW+1000),NOW+9000);assertEquals(DtnCustody.Disposition.DUPLICATE,duplicate.disposition);assertEquals(4,duplicate.effectiveCopiesRemaining);assertEquals(NOW+111,duplicate.storedAtMillis);
                DtnCustody.AckResult result=sender.receiveProtectedAck(link.sender,duplicate.protectedAck(),NOW+1001);assertEquals(DtnCustody.AckStatus.HOP_ACCEPTED,result.status);assertFalse(result.recipientDeliveryConfirmed());assertEquals(4,result.packet.copiesRemaining);assertEquals(NOW+1001,result.transfer.completedAtMillis);assertEquals(DtnCustody.State.QUEUED,result.packet.state);assertArrayEquals(exact,result.packet.exactSourceBytes());assertNull(sender.prepareOrResume(id,link.sender,NOW+2000));assertTrue(sender.preparedTransfers(10).isEmpty());
                // Further generic splits, never spend last copy. Actual independent link proof+ACK.
                try(Pair peerC=new Pair(1,99,true,NOW+2000)){DtnCustody.Prepared p=sender.prepareOrResume(id,peerC.sender,NOW+2000);assertEquals(2,p.copiesGranted);DtnWire.Transfer delivered=peerC.receiver.receiveTransfer(sender.protectPrepared(p,peerC.sender,NOW+2000));byte[] ack=peerC.receiver.sendAck(new DtnWire.HopAck(delivered.transmissionId,delivered.packetId,NOW+3000,false));assertEquals(2,sender.receiveProtectedAck(peerC.sender,ack,NOW+2001).packet.copiesRemaining);}
                try(Pair peerD=new Pair(1,120,true,NOW+4000)){DtnCustody.Prepared p=sender.prepareOrResume(id,peerD.sender,NOW+4000);assertEquals(1,p.copiesGranted);DtnWire.Transfer delivered=peerD.receiver.receiveTransfer(sender.protectPrepared(p,peerD.sender,NOW+4000));byte[] ack=peerD.receiver.sendAck(new DtnWire.HopAck(delivered.transmissionId,delivered.packetId,NOW+5000,false));assertEquals(1,sender.receiveProtectedAck(peerD.sender,ack,NOW+4001).packet.copiesRemaining);}
                try(Pair peerE=new Pair(1,140,true,NOW+6000)){assertNull(sender.prepareOrResume(id,peerE.sender,NOW+6000));}assertTrue(sender.eligible(NOW+6000,10).isEmpty());
            }
            // No clear packet, local correlation, mailbox token, opaque source payload or peer IDs in DB/WAL.
            for(File f:Objects.requireNonNull(dir().listFiles()))if(f.getName().startsWith(name(a))&&f.isFile()){try(FileInputStream in=new FileInputStream(f)){ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buf=new byte[4096];int r;while((r=in.read(buf))!=-1)out.write(buf,0,r);String bytes=new String(out.toByteArray(),StandardCharsets.ISO_8859_1);for(String sentinel:new String[]{id,op,message,tx,"private-mailbox-token-sentinel-123","encrypted-payload-sentinel-ABC","nearby:"})assertFalse(bytes.contains(sentinel));}}
        }finally{cleanup(a);cleanup(b);}
    }
    @Test public void replicaFirstWinsImmutableConflictTtlAndAuthentication()throws Exception{
        DtnCustody.Scope scope=scope();String id="replica-opaque-123";byte[] first=outer(id,1,16,NOW+DAY,payload("opaque-one"));try(DtnCustody custody=open(scope)){
            try(Pair link=new Pair(1,55,true,NOW)){DtnCustody.Intake intake=custody.receiveProtectedTransfer(link.receiver,link.sender.sendTransfer(new DtnWire.Transfer("transport-first-123",first,"node.example:8443")),NOW);assertEquals(DtnCustody.Disposition.ACCEPTED,intake.disposition);assertEquals(8,intake.effectiveCopiesRemaining);assertFalse(link.sender.receiveAck(intake.protectedAck()).duplicate);}
            try(Pair link=new Pair(99,55,true,NOW+1)){DtnCustody.Intake intake=custody.receiveProtectedTransfer(link.receiver,link.sender.sendTransfer(new DtnWire.Transfer("transport-second-123",outer(id,2,1,NOW+DAY,payload("opaque-one")),null)),NOW+1);assertEquals(DtnCustody.Disposition.DUPLICATE,intake.disposition);assertTrue(link.sender.receiveAck(intake.protectedAck()).duplicate);assertEquals(8,custody.read(id).copiesRemaining);assertArrayEquals(first,custody.read(id).exactSourceBytes());assertEquals(1,custody.read(id).hopsUsed);}
            try(Pair link=new Pair(77,55,true,NOW+2)){assertThrows(DtnCustody.Conflict.class,()->sendIncoming(link,custody,"transport-conflict-123",outer(id,2,2,NOW+DAY,payload("opaque-two")),null,NOW+2));}
            for(byte[] invalid:new byte[][]{outer("invalid-hop-zero",0,2,NOW+DAY,payload("x")),outer("invalid-expired",1,2,NOW,payload("x")),outer("invalid-long-ttl",1,2,NOW+8*DAY,payload("x"))})try(Pair link=new Pair(21,55,true,NOW)){assertThrows(IllegalArgumentException.class,()->sendIncoming(link,custody,"invalid-transport-123",invalid,null,NOW));}
            assertThrows(IllegalArgumentException.class,()->custody.putLocalOutbound("invalid-local-op","invalid-local-msg","invalid-local-pkt",outer("invalid-local-pkt",1,2,NOW+DAY,payload("x")),NOW));
            assertThrows(IllegalArgumentException.class,()->custody.putLocalOutbound("invalid-local-op","invalid-local-msg","invalid-local-pkt",outer("invalid-local-pkt",0,9,NOW+DAY,payload("x")),NOW));
            // Raw link send from outside the exact prepared custody API cannot authorize spending.
            String local="ack-auth-local-123";custody.putLocalOutbound("ack-auth-op-123","ack-auth-msg-123",local,outer(local,0,4,NOW+DAY,payload("x")),NOW);
            try(Pair link=new Pair(55,88,true,NOW)){DtnCustody.Prepared p=custody.prepareOrResume(local,link.sender,NOW);DtnWire.Transfer t=(DtnWire.Transfer)DtnWire.decodeFrame(p.exactFrameBytes());DtnWire.Transfer received=link.receiver.receiveTransfer(link.sender.sendTransfer(t));byte[] rawAck=link.receiver.sendAck(new DtnWire.HopAck(received.transmissionId,received.packetId,NOW,false));assertThrows(DtnCustody.Conflict.class,()->custody.receiveProtectedAck(link.sender,rawAck,NOW));assertEquals(4,custody.read(local).copiesRemaining);}
            try(Pair link=new Pair(55,88,true,NOW+1)){DtnCustody.Prepared p=custody.prepareOrResume(local,link.sender,NOW+1);byte[] sealed=custody.protectPrepared(p,link.sender,NOW+1);DtnWire.Transfer got=link.receiver.receiveTransfer(sealed);byte[] ack=link.receiver.sendAck(new DtnWire.HopAck(got.transmissionId,got.packetId,NOW+1,false));ack[ack.length/2]^=1;assertThrows(IllegalArgumentException.class,()->custody.receiveProtectedAck(link.sender,ack,NOW+2));assertEquals(4,custody.read(local).copiesRemaining);assertTrue(custody.read(local).hasPreparedTransfer());}
        }finally{cleanup(scope);}
    }
    @Test public void expiryTombstonePruneScopeRevocationAndMissingKey()throws Exception{
        DtnCustody.Scope s=scope(),other=scope();String id="packet-expire-123";java.util.concurrent.atomic.AtomicBoolean current=new java.util.concurrent.atomic.AtomicBoolean(true);try{
            try(DtnCustody custody=DtnCustody.open(context(),s,ignored->current.get());Pair link=new Pair(1,55,true,NOW)){
                assertThrows(IllegalStateException.class,()->{try(DtnCustody duplicate=open(s)){} });try(DtnCustody otherScope=open(other)){assertNull(otherScope.read(id));}
                custody.putLocalOutbound("expire-operation-123","expire-message-123",id,outer(id,0,4,NOW+1000,payload("opaque")),NOW);DtnCustody.Prepared p=custody.prepareOrResume(id,link.sender,NOW);DtnWire.Transfer got=link.receiver.receiveTransfer(custody.protectPrepared(p,link.sender,NOW));byte[] ack=link.receiver.sendAck(new DtnWire.HopAck(got.transmissionId,got.packetId,NOW+500,false));
                DtnCustody.AckResult expired=custody.receiveProtectedAck(link.sender,ack,NOW+1001);assertEquals(DtnCustody.AckStatus.EXPIRED,expired.status);assertEquals(DtnCustody.State.EXPIRED,expired.packet.state);assertEquals(4,expired.packet.copiesRemaining);assertEquals(DtnCustody.TransferState.CANCELLED,expired.transfer.state);assertFalse(expired.packet.hasPreparedTransfer());assertEquals(0,custody.pruneTerminal(NOW+DAY));
                assertEquals(1,custody.pruneTerminal(NOW+1001+DtnCustody.TOMBSTONE_MS));assertNull(custody.read(id));assertNull(custody.readTransfer(p.transmissionId));
                String cancelled="packet-cancel-123";custody.putLocalOutbound("cancel-operation-123","cancel-message-123",cancelled,outer(cancelled,0,4,NOW+DAY,payload("x")),NOW);custody.cancelLocal(cancelled,NOW+5);assertEquals(DtnCustody.State.CANCELLED_LOCAL,custody.read(cancelled).state);assertEquals(0,custody.pruneTerminal(NOW+10));
                current.set(false);assertThrows(IllegalStateException.class,()->custody.read(cancelled));
            }
            KeyStore k=KeyStore.getInstance("AndroidKeyStore");k.load(null);k.deleteEntry("loom.next.dtn.wrap.v1."+name(s));assertThrows(IllegalStateException.class,()->{try(DtnCustody missing=open(s)){} });
        }finally{cleanup(s);cleanup(other);}
    }
    @Test public void storageBoundNoSilentEvictionAndLargePacketNotSentOverLink()throws Exception{
        DtnCustody.Scope s=scope();String first="large-packet-000";byte[] huge=new byte[DtnWire.MAX_PAYLOAD_BYTES];Arrays.fill(huge,(byte)0x5a);try(DtnCustody custody=open(s);Pair link=new Pair(1,55,true,NOW)){
            byte[] original=outer(first,0,4,NOW+DAY,huge);custody.putLocalOutbound("large-operation-000","large-message-000",first,original,NOW);assertNull(custody.prepareOrResume(first,link.sender,NOW));assertFalse(custody.read(first).hasPreparedTransfer());assertEquals(4,custody.read(first).copiesRemaining);
            boolean full=false;for(int i=1;i<80;i++){String suffix=String.format(Locale.ROOT,"%03d",i);try{custody.putLocalOutbound("large-operation-"+suffix,"large-message-"+suffix,"large-packet-"+suffix,outer("large-packet-"+suffix,0,4,NOW+DAY,huge),NOW);}catch(DtnCustody.Full expected){full=true;assertNull(custody.read("large-packet-"+suffix));break;}}assertTrue("Bounded logical/disk budget must reject",full);assertArrayEquals(original,custody.read(first).exactSourceBytes());assertEquals(DtnCustody.State.QUEUED,custody.read(first).state);custody.checkpoint();
        }finally{Arrays.fill(huge,(byte)0);cleanup(s);}
    }
    @Test public void acceptedLedgerAndPreparedReservationTamperFailClosed()throws Exception{
        DtnCustody.Scope s=scope(),pScope=scope();String id="tamper-packet-123";try{
            try(DtnCustody custody=open(s);Pair link=new Pair(1,55,true,NOW)){custody.putLocalOutbound("tamper-op-123","tamper-msg-123",id,outer(id,0,4,NOW+DAY,payload("opaque")),NOW);DtnCustody.Prepared p=custody.prepareOrResume(id,link.sender,NOW);DtnWire.Transfer got=link.receiver.receiveTransfer(custody.protectPrepared(p,link.sender,NOW));custody.receiveProtectedAck(link.sender,link.receiver.sendAck(new DtnWire.HopAck(got.transmissionId,got.packetId,NOW,false)),NOW);}
            File db=new File(dir(),name(s)+".sqlite");try(SQLiteDatabase corrupt=SQLiteDatabase.openDatabase(db.getPath(),null,SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING,ignored->{throw new IllegalStateException("unexpected corrupt DB");})){corrupt.execSQL("DELETE FROM transfers");}
            try(DtnCustody custody=open(s)){assertThrows(java.security.GeneralSecurityException.class,()->custody.read(id));}
            try(DtnCustody custody=open(pScope);Pair link=new Pair(1,55,true,NOW)){custody.putLocalOutbound("tamper-op-123","tamper-msg-123",id,outer(id,0,4,NOW+DAY,payload("opaque")),NOW);custody.prepareOrResume(id,link.sender,NOW);}
            File pDb=new File(dir(),name(pScope)+".sqlite");try(SQLiteDatabase corrupt=SQLiteDatabase.openDatabase(pDb.getPath(),null,SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING,ignored->{throw new IllegalStateException("unexpected corrupt DB");})){corrupt.execSQL("DELETE FROM transfers");}
            try(DtnCustody custody=open(pScope);Pair link=new Pair(1,55,true,NOW)){assertThrows(DtnCustody.Conflict.class,()->custody.read(id));assertThrows(DtnCustody.Conflict.class,()->custody.preparedTransfers(10));assertThrows(DtnCustody.Conflict.class,()->custody.prepareOrResume(id,link.sender,NOW));}
        }finally{cleanup(s);cleanup(pScope);}
    }
}
