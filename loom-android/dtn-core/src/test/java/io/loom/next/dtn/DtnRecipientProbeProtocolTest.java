package io.loom.next.dtn;
import java.util.Arrays;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import static org.junit.Assert.*;
public final class DtnRecipientProbeProtocolTest {
    private static byte[] outer(long now){return DtnWire.encodeOuter(new DtnWire.Outer("pkt_probe_fixture",DtnWire.Scope.GLOBAL_RELAY,new byte[18],now+60000,DtnWire.Priority.NORMAL,6,0,1,new byte[]{1,2,3}));}
    @Test public void exactCallbackWipedAndDefaultOrExceptionNegative(){
        long now=System.currentTimeMillis();byte[] exact=outer(now);
        try(DtnNearbySession.Initiator init=DtnNearbySession.initiate(new DtnNearbySessionTest.TestSigner(1),false,now);
            DtnNearbySession.Response response=DtnNearbySession.respond(init.hello(),new DtnNearbySessionTest.TestSigner(55),false,now);
            DtnNearbySession send=init.finish(response.hello(),now)){
            DtnNearbySession receive=response.session;send.enableDuplex(true);receive.enableDuplex(false);
            byte[] request=send.sendRecipientProbe(exact);assertThrows(IllegalArgumentException.class,()->send.sendDuplexTurn(0));
            byte[][] seen=new byte[1][];DtnNearbySession.Incoming result=receive.receiveDuplex(request,p->{assertArrayEquals(exact,p);seen[0]=p;return true;});
            assertEquals(DtnNearbySession.IncomingKind.PROBE_CANDIDATE_ACCEPTED,result.kind);
            assertArrayEquals(new byte[exact.length],seen[0]);byte[] ack=result.protectedProbeResponse();assertTrue(send.receiveRecipientProbeReply(ack));
            assertThrows(IllegalArgumentException.class,()->send.receiveRecipientProbeReply(ack));
            assertFalse(send.receiveRecipientProbeReply(receive.receiveDuplex(send.sendRecipientProbe(exact),p->{throw new java.io.IOException("no commit");}).protectedProbeResponse()));
            assertFalse(send.receiveRecipientProbeReply(receive.receiveDuplex(send.sendRecipientProbe(exact)).protectedProbeRejection()));
            assertEquals(1,DtnWire.decodeOuter(exact).copiesRemaining);assertFalse(send.recipientAuthorized());assertFalse(receive.recipientAuthorized());assertFalse(send.gatewayAuthorized());
            assertEquals(0,receive.receiveDuplex(send.sendDuplexTurn(0)).turnBudget);
        }
    }
    @Test public void tamperedOrReflectedResponseNeverAccepted(){
        long now=System.currentTimeMillis();try(DtnNearbySession.Initiator init=DtnNearbySession.initiate(new DtnNearbySessionTest.TestSigner(1),false,now);
            DtnNearbySession.Response response=DtnNearbySession.respond(init.hello(),new DtnNearbySessionTest.TestSigner(55),false,now);
            DtnNearbySession send=init.finish(response.hello(),now)){
            DtnNearbySession receive=response.session;send.enableDuplex(true);receive.enableDuplex(false);
            byte[] wire=send.sendRecipientProbe(outer(now));byte[] ack=receive.receiveDuplex(wire,p->true).protectedProbeResponse();int pos=new String(ack,StandardCharsets.UTF_8).indexOf("\"box\":\"")+7;ack[pos]=(byte)(ack[pos]=='A'?'B':'A');
            assertThrows(IllegalArgumentException.class,()->send.receiveRecipientProbeReply(ack));assertThrows(IllegalArgumentException.class,()->send.sendRecipientProbe(outer(now)));assertFalse(send.recipientAuthorized());
        }
    }
}
