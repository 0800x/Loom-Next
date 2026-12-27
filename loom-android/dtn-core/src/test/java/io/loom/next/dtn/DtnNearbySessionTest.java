package io.loom.next.dtn;

import java.nio.charset.StandardCharsets;
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;
import org.junit.Test;
import static org.junit.Assert.*;

public class DtnNearbySessionTest {
    static final class TestSigner implements DtnNearbySession.Signer {
        final Ed25519PrivateKeyParameters key;
        TestSigner(int start){byte[] seed=new byte[32];for(int i=0;i<32;i++)seed[i]=(byte)(start+i);key=new Ed25519PrivateKeyParameters(seed,0);java.util.Arrays.fill(seed,(byte)0);}
        public byte[] devicePublicKey(){return key.generatePublicKey().getEncoded();}
        public byte[] sign(byte[] data){Ed25519Signer s=new Ed25519Signer();s.init(true,key);s.update(data,0,data.length);return s.generateSignature();}
    }
    static void invalid(Runnable job){try{job.run();fail("invalid nearby exchange accepted");}catch(IllegalArgumentException expected){}}
    @Test public void actualMutualProofAndTypedAuthenticatedTransfer(){
        long now=System.currentTimeMillis();try(DtnNearbySession.Initiator init=DtnNearbySession.initiate(new TestSigner(1),true,now);
            DtnNearbySession.Response response=DtnNearbySession.respond(init.hello(),new TestSigner(55),false,now);
            DtnNearbySession sender=init.finish(response.hello(),now)){
            DtnNearbySession receiver=response.session;
            assertTrue(receiver.remoteCanStoreCarry());assertFalse(sender.remoteCanStoreCarry());assertNotEquals(sender.remoteFingerprint(),receiver.remoteFingerprint());
            assertFalse(sender.recipientAuthorized());assertFalse(sender.gatewayAuthorized());
            DtnWire.Transfer t=DtnWireTest.transfer();byte[] sealed=sender.sendTransfer(t);
            invalid(()->sender.receiveAck(sealed));
            DtnWire.Transfer received=receiver.receiveTransfer(sealed);assertArrayEquals(t.outerBytes(),received.outerBytes());
            invalid(()->receiver.sendAck(new DtnWire.HopAck("wrong_tx_123",t.packetId,now,false)));
            invalid(()->receiver.receiveTransfer(sealed));
            byte[] ack=receiver.sendAck(new DtnWire.HopAck(t.transmissionId,t.packetId,now,false));
            byte[] corrupted=ack.clone();String a=new String(corrupted,StandardCharsets.UTF_8);int pos=a.indexOf("\"box\":\"")+7;corrupted[pos+15]=(byte)(corrupted[pos+15]=='A'?'B':'A');
            invalid(()->sender.receiveAck(corrupted));
            assertFalse(sender.receiveAck(ack).recipientDeliveryConfirmed());
            invalid(()->receiver.receiveTransfer(sealed));invalid(()->sender.receiveTransfer(sealed));
            // Either peer can initiate a subsequent explicit transfer, but
            // reflected ciphertext cannot become another inbound transaction.
            byte[] back=receiver.sendTransfer(t);assertArrayEquals(t.outerBytes(),sender.receiveTransfer(back).outerBytes());
            assertTrue(receiver.receiveAck(sender.sendAck(new DtnWire.HopAck(t.transmissionId,t.packetId,now,true))).duplicate);
            sender.close();invalid(()->sender.sendTransfer(t));
        }
    }
    @Test public void staleMalformedAndMismatchedHelloRejected(){
        long now=System.currentTimeMillis();
        try(DtnNearbySession.Initiator init=DtnNearbySession.initiate(new TestSigner(1),true,now)){
            byte[] h=init.hello();invalid(()->DtnNearbySession.respond(h,new TestSigner(55),true,now+120001));
            String raw=new String(h,StandardCharsets.UTF_8);String dup=raw.substring(0,raw.length()-1)+",\"kind\":\"loom-nearby-dtn-peer-bootstrap-v1\"}";
            invalid(()->DtnNearbySession.respond(dup.getBytes(StandardCharsets.UTF_8),new TestSigner(55),true,now));
            String wrong=raw.replace("\"canStoreCarry\":true","\"canStoreCarry\":false");
            invalid(()->DtnNearbySession.respond(wrong.getBytes(StandardCharsets.UTF_8),new TestSigner(55),true,now));
            invalid(()->DtnNearbySession.respond(h,new TestSigner(1),true,now));
            invalid(()->init.finish(h,now));invalid(()->init.hello());
        }
    }
    @Test public void transcriptFreshnessAndWrongSession(){
        long now=System.currentTimeMillis();
        try(DtnNearbySession.Initiator a=DtnNearbySession.initiate(new TestSigner(1),true,now);
            DtnNearbySession.Initiator b=DtnNearbySession.initiate(new TestSigner(2),true,now);
            DtnNearbySession.Response response=DtnNearbySession.respond(b.hello(),new TestSigner(55),true,now)){
            invalid(()->a.finish(response.hello(),now));
        }
    }
}
