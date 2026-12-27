package io.loom.next.dtn;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.Test;
import org.json.JSONObject;
import static org.junit.Assert.*;

public class DtnWireTest {
    static byte[] unhex(String s){byte[] b=new byte[s.length()/2];for(int i=0;i<b.length;i++)b[i]=(byte)Integer.parseInt(s.substring(i*2,i*2+2),16);return b;}
    static String hex(byte[] b){StringBuilder s=new StringBuilder();for(byte v:b)s.append(String.format(java.util.Locale.ROOT,"%02x",v&255));return s.toString();}
    static DtnWire.Outer fixture(){byte[] token=new byte[32],payload=new byte[73];for(int i=0;i<32;i++)token[i]=(byte)i;for(int i=0;i<73;i++)payload[i]=(byte)(i*31+17);
        return new DtnWire.Outer("pkt_immutable_1234",DtnWire.Scope.DOMESTIC_RELAY,token,1893456000000L,DtnWire.Priority.URGENT,5,1,4,payload);}
    static DtnWire.Transfer transfer(){return new DtnWire.Transfer("tx_opaque_2345",DtnWire.encodeOuter(fixture()),"Node.Example:8443");}
    static DtnWire.HopAck ack(){return new DtnWire.HopAck("tx_opaque_2345",fixture().packetId,1893455000000L,false);}
    static JSONObject reference()throws Exception{try(InputStream in=DtnWireTest.class.getResourceAsStream("original-dtn-v2.json")){assertNotNull(in);java.io.ByteArrayOutputStream o=new java.io.ByteArrayOutputStream();byte[] b=new byte[512];int n;while((n=in.read(b))!=-1)o.write(b,0,n);return new JSONObject(new String(o.toByteArray(),StandardCharsets.UTF_8));}}
    private static void invalid(Runnable job){try{job.run();fail("invalid DTN accepted");}catch(IllegalArgumentException expected){}}
    @Test public void actualOriginalDartVectorBothDirections()throws Exception{
        JSONObject v=reference();
        byte[] outer=unhex(v.getString("outer")),transfer=unhex(v.getString("transfer")),ack=unhex(v.getString("ack"));
        assertArrayEquals(outer,DtnWire.encodeOuter(fixture()));
        assertArrayEquals(transfer,DtnWire.encodeFrame(transfer()));
        assertArrayEquals(ack,DtnWire.encodeFrame(ack()));
        DtnWire.Outer p=DtnWire.decodeOuter(outer);assertEquals(1,p.hopsUsed);assertEquals(4,p.copiesRemaining);assertEquals(DtnWire.Scope.DOMESTIC_RELAY,p.scope);
        DtnWire.Transfer t=(DtnWire.Transfer)DtnWire.decodeFrame(transfer);assertArrayEquals(outer,t.outerBytes());assertEquals("node.example:8443",t.destinationNodeDomain);
        DtnWire.HopAck a=(DtnWire.HopAck)DtnWire.decodeFrame(ack);assertEquals(p.packetId,a.packetId);assertFalse(a.recipientDeliveryConfirmed());assertFalse(a.duplicate);
    }
    @Test public void immutableFingerprintExcludesOnlyMutableBudgets(){
        DtnWire.Outer a=fixture(),b=a.nextHop(2);assertEquals(2,b.hopsUsed);assertArrayEquals(a.immutableFingerprint(),b.immutableFingerprint());
        byte[] source=a.encryptedPayload();source[0]^=1;DtnWire.Outer c=new DtnWire.Outer(a.packetId,a.scope,a.mailboxToken(),a.expiresAtMillis,a.priority,a.initialHopLimit,a.hopsUsed,a.copiesRemaining,source);
        assertFalse(Arrays.equals(a.immutableFingerprint(),c.immutableFingerprint()));source[0]^=1;assertFalse(Arrays.equals(c.encryptedPayload(),source));
        DtnWire.Transfer transfer=transfer();byte[] tmp=transfer.outerBytes();tmp[0]=0;assertFalse(Arrays.equals(tmp,transfer.outerBytes()));
        invalid(()->a.nextHop(5));invalid(()->b.nextHop(0));
    }
    @Test public void rejectUnknownDuplicateTruncationNonminimalWire(){
        byte[] o=DtnWire.encodeOuter(fixture()),f=DtnWire.encodeFrame(transfer());
        invalid(()->DtnWire.decodeOuter(Arrays.copyOf(o,o.length-1)));
        byte[] dup=Arrays.copyOf(o,o.length+2);dup[o.length]=8;dup[o.length+1]=2;invalid(()->DtnWire.decodeOuter(dup));
        byte[] unknown=Arrays.copyOf(o,o.length+2);unknown[o.length]=72;unknown[o.length+1]=1;invalid(()->DtnWire.decodeOuter(unknown));
        byte[] nonminimal=new byte[o.length+1];nonminimal[0]=8;nonminimal[1]=(byte)0x82;nonminimal[2]=0;System.arraycopy(o,2,nonminimal,3,o.length-2);invalid(()->DtnWire.decodeOuter(nonminimal));
        invalid(()->DtnWire.decodeFrame(Arrays.copyOf(f,f.length-1)));
        byte[] ackFrame=DtnWire.encodeFrame(ack()),doubleBody=Arrays.copyOf(f,f.length+ackFrame.length-2);System.arraycopy(ackFrame,2,doubleBody,f.length,ackFrame.length-2);invalid(()->DtnWire.decodeFrame(doubleBody));
    }
    @Test public void rejectBoundsWrongRouteAndFakeDelivery(){
        DtnWire.Outer p=fixture();
        invalid(()->new DtnWire.Outer(p.packetId,p.scope,new byte[15],p.expiresAtMillis,p.priority,5,1,4,p.encryptedPayload()));
        invalid(()->new DtnWire.Outer(p.packetId,p.scope,p.mailboxToken(),1,p.priority,5,1,4,p.encryptedPayload()));
        invalid(()->new DtnWire.Outer(p.packetId,p.scope,p.mailboxToken(),p.expiresAtMillis,p.priority,5,6,4,p.encryptedPayload()));
        invalid(()->new DtnWire.Transfer("tx_opaque_2345",DtnWire.encodeOuter(p),"https://user@evil.example/path"));
        invalid(()->new DtnWire.Transfer("tx_opaque_2345",DtnWire.encodeOuter(p),"node.example?query=1"));
        invalid(()->new DtnWire.HopAck("tx\nopaque",p.packetId,1893455000000L,false));
        assertEquals("node.example:8443",DtnWire.normalizeAuthority("HTTPS://NODE.EXAMPLE:8443/"));
        assertFalse(new DtnWire.HopAck("tx_opaque_2345",p.packetId,1893455000000L,true).recipientDeliveryConfirmed());
    }
    public static void main(String[] args)throws Exception{System.out.println(new JSONObject().put("outer",hex(DtnWire.encodeOuter(fixture()))).put("transfer",hex(DtnWire.encodeFrame(transfer()))).put("ack",hex(DtnWire.encodeFrame(ack()))));}
}
