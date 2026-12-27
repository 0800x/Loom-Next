package io.loom.next.dtn;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
public final class DtnNearbyInterop {
    private static final BufferedReader input=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8));
    private static void send(byte[] b){System.out.println(DtnWireTest.hex(b));System.out.flush();}
    private static byte[] receive()throws Exception{String s=input.readLine();if(s==null)throw new IllegalStateException("wire closed");return DtnWireTest.unhex(s);}
    public static void main(String[] args)throws Exception{
        long now=System.currentTimeMillis();DtnWire.Transfer t=DtnWireTest.transfer();
        if("initiator".equals(args[0])){
            try(DtnNearbySession.Initiator init=DtnNearbySession.initiate(new DtnNearbySessionTest.TestSigner(1),true,now)){
                send(init.hello());try(DtnNearbySession link=init.finish(receive(),System.currentTimeMillis())){
                    if(link.recipientAuthorized()||link.gatewayAuthorized())throw new IllegalStateException("false authorization");
                    send(link.sendTransfer(t));DtnWire.HopAck ack=link.receiveAck(receive());
                    if(!ack.packetId.equals(t.packetId)||ack.recipientDeliveryConfirmed())throw new IllegalStateException("wrong ACK");
                }
            }
        }else{
            try(DtnNearbySession.Response response=DtnNearbySession.respond(receive(),new DtnNearbySessionTest.TestSigner(1),true,System.currentTimeMillis())){
                send(response.hello());DtnWire.Transfer received=response.session.receiveTransfer(receive());
                if(!received.packetId.equals(t.packetId)||!java.util.Arrays.equals(t.outerBytes(),received.outerBytes()))throw new IllegalStateException("wrong transfer");
                send(response.session.sendAck(new DtnWire.HopAck(received.transmissionId,received.packetId,System.currentTimeMillis(),false)));
            }
        }
        System.err.println("Java actual protected exchange PASS");
    }
}
