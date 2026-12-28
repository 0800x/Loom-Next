package io.loom.next.dtn;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;
/** Pipe-only protocol fixture. Positive callback is deterministic fixture response,
 * not production durable intake; RealNodeRecipientProbeTest verifies that separately. */
public final class DtnRecipientProbeInterop {
    private static final BufferedReader input=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8));
    private static String hex(byte[] b){StringBuilder s=new StringBuilder();for(byte v:b)s.append(String.format(java.util.Locale.ROOT,"%02x",v&255));return s.toString();}
    private static byte[] unhex(String s){if(s==null||s.length()%2!=0)throw new IllegalArgumentException();byte[] b=new byte[s.length()/2];for(int i=0;i<b.length;i++)b[i]=(byte)Integer.parseInt(s.substring(i*2,i*2+2),16);return b;}
    private static byte[] receive()throws Exception{return unhex(input.readLine());}
    private static void send(byte[] b){System.out.println(hex(b));System.out.flush();}
    private static byte[] fixture(){byte[] mailbox=new byte[32],payload=new byte[73];for(int i=0;i<32;i++)mailbox[i]=(byte)i;for(int i=0;i<73;i++)payload[i]=(byte)((i*31+17)&255);return DtnWire.encodeOuter(new DtnWire.Outer("pkt_immutable_1234",DtnWire.Scope.DOMESTIC_RELAY,mailbox,1893456000000L,DtnWire.Priority.URGENT,5,1,4,payload));}
    private static DtnNearbySession.Signer signer(){byte[] seed=new byte[32];for(int i=0;i<32;i++)seed[i]=(byte)(1+i);Ed25519PrivateKeyParameters key=new Ed25519PrivateKeyParameters(seed,0);Arrays.fill(seed,(byte)0);return new DtnNearbySession.Signer(){public byte[] devicePublicKey(){return key.generatePublicKey().getEncoded();}public byte[] sign(byte[] data){Ed25519Signer s=new Ed25519Signer();s.init(true,key);s.update(data,0,data.length);return s.generateSignature();}};}
    public static void main(String[] args)throws Exception{long now=System.currentTimeMillis();byte[] outer=fixture();if("initiator".equals(args[0])){
        try(DtnNearbySession.Initiator init=DtnNearbySession.initiate(signer(),false,now)){send(init.hello());try(DtnNearbySession peer=init.finish(receive(),System.currentTimeMillis())){peer.enableDuplex(true);send(peer.sendRecipientProbe(outer));if(!peer.receiveRecipientProbeReply(receive()))throw new IllegalStateException("positive wrong");send(peer.sendRecipientProbe(outer));if(peer.receiveRecipientProbeReply(receive()))throw new IllegalStateException("negative wrong");if(peer.recipientAuthorized())throw new IllegalStateException("false authorization");}}
    }else{try(DtnNearbySession.Response response=DtnNearbySession.respond(receive(),signer(),false,System.currentTimeMillis())){send(response.hello());DtnNearbySession peer=response.session;peer.enableDuplex(false);DtnNearbySession.Incoming first=peer.receiveDuplex(receive(),bytes->Arrays.equals(bytes,outer));if(first.kind!=DtnNearbySession.IncomingKind.PROBE_CANDIDATE_ACCEPTED)throw new IllegalStateException("positive wrong");send(first.protectedProbeResponse());DtnNearbySession.Incoming second=peer.receiveDuplex(receive());if(second.kind!=DtnNearbySession.IncomingKind.PROBE_REJECTED)throw new IllegalStateException("negative wrong");send(second.protectedProbeResponse());}}
    System.err.println("Java recipient probe framing PASS");}
}
