package io.loom.next.dtn.radio;

import org.junit.Test;
import java.security.SecureRandom;
import java.util.*;
import java.net.InetAddress;
import static org.junit.Assert.*;

public final class DirectDiscoveryTest {
    private static final class Fixed extends SecureRandom {private static final long serialVersionUID=1;int next;public void nextBytes(byte[] b){for(int i=0;i<b.length;i++)b[i]=(byte)next++;}}
    @Test public void exactOriginalDnsSdExchange(){
        DirectDiscovery.Info info=DirectDiscovery.fresh(49123,new Fixed());
        assertEquals("Loom-v2",DirectDiscovery.INSTANCE);assertEquals("_loom._tcp",DirectDiscovery.TYPE);
        assertEquals("1325d9a9b35bd384",info.digest);assertEquals("dtn-dx1-1325d9a9b35bd384",info.rendezvous());
        assertEquals(Map.of("p","loom-nearby-v2","kind","4","r","1325d9a9b35bd384","port","49123"),info.txt());
        DirectDiscovery.Info parsed=DirectDiscovery.parse("Loom-v2._loom._tcp.local.",info.txt());assertNotNull(parsed);assertEquals(49123,parsed.port);assertEquals(info.rendezvous(),parsed.rendezvous());
        assertNotNull(DirectDiscovery.parse("LOOM-V2._LOOM._TCP.LOCAL",info.txt()));
        assertNotEquals(DirectDiscovery.fresh(49123,new SecureRandom()).digest,DirectDiscovery.fresh(49123,new SecureRandom()).digest);
    }
    @Test public void rejectsWrongServiceKindStableFieldsAndPort(){
        Map<String,String> valid=DirectDiscovery.fresh(12345,new Fixed()).txt();String d="Loom-v2._loom._tcp.local.";
        assertNull(DirectDiscovery.parse("Other._loom._tcp.local.",valid));
        for(String kind:new String[]{"0","1","2","3","5","04"}){Map<String,String> x=new HashMap<>(valid);x.put("kind",kind);assertNull(DirectDiscovery.parse(d,x));}
        for(String port:new String[]{"0","1023","65536","-12345","001234","12f3"}){Map<String,String> x=new HashMap<>(valid);x.put("port",port);assertNull(DirectDiscovery.parse(d,x));}
        for(String digest:new String[]{"@alice:node","ABCDEF0123456789","abc","0123456789012345\n"}){Map<String,String> x=new HashMap<>(valid);x.put("r",digest);assertNull(DirectDiscovery.parse(d,x));}
        Map<String,String> injected=new HashMap<>(valid);injected.put("identity","alice");assertNull(DirectDiscovery.parse(d,injected));
        assertFalse(DirectDiscovery.expectedPeerAddress("02:00:00:00:00:00"));assertFalse(DirectDiscovery.expectedPeerAddress("ff:ff:ff:ff:ff:ff"));assertFalse(DirectDiscovery.expectedPeerAddress("01:23:45:67:89:ab"));assertTrue(DirectDiscovery.expectedPeerAddress("02:11:22:33:44:55"));
    }
    @Test public void subnetScopeRejectsOtherInterfaceFamilyAndBroadcast()throws Exception{
        InetAddress local=InetAddress.getByAddress(new byte[]{(byte)192,(byte)168,49,1}),peer=InetAddress.getByAddress(new byte[]{(byte)192,(byte)168,49,2}),other=InetAddress.getByAddress(new byte[]{(byte)192,(byte)168,50,2});
        assertTrue(P2pScope.sameSubnet(local,peer,24));assertFalse(P2pScope.sameSubnet(local,other,24));assertFalse(P2pScope.sameSubnet(local,peer,0));assertTrue(P2pScope.usablePeer(peer,local,24));assertFalse(P2pScope.usablePeer(other,local,24));assertFalse(P2pScope.usablePeer(local,local,24));
        assertFalse(P2pScope.usablePeer(InetAddress.getByAddress(new byte[]{(byte)192,(byte)168,49,(byte)255}),local,24));assertFalse(P2pScope.usablePeer(InetAddress.getByAddress(new byte[]{(byte)192,(byte)168,49,0}),local,24));
        byte[] v6=new byte[16];v6[0]=(byte)0xfe;v6[1]=(byte)0x80;v6[15]=1;assertFalse(P2pScope.sameSubnet(local,InetAddress.getByAddress(v6),24));
    }
}
