package io.loom.next.dtn.radio;

import org.junit.Test;
import java.security.SecureRandom;
import static org.junit.Assert.*;

public final class BleDiscoveryTest {
    private static final class Fixed extends SecureRandom {private static final long serialVersionUID=1;int next;public void nextBytes(byte[] b){for(int i=0;i<b.length;i++)b[i]=(byte)next++;}}
    @Test public void originalUuidPackedPsmAndIndependentDigest(){
        BleDiscovery.Info info=BleDiscovery.fresh(0xa1,new Fixed());assertEquals("7e64746e-4348-4154-4e55-763200000001",BleDiscovery.SERVICE_UUID.toString());
        assertArrayEquals(new byte[]{(byte)0xa1,0,4,0,0x13,0x25,(byte)0xd9,(byte)0xa9},info.wire());assertEquals("dtn-dx1-1325d9a9",info.rendezvous());
        BleDiscovery.Info parsed=BleDiscovery.parse(info.wire());assertNotNull(parsed);assertEquals(0xa1,parsed.psm);assertEquals(info.rendezvous(),parsed.rendezvous());
        assertArrayEquals(new byte[]{0,0,4,0,0,0,0,0},BleDiscovery.filterData());assertArrayEquals(new byte[]{0,0,(byte)0xff,(byte)0xff,0,0,0,0},BleDiscovery.filterMask());
    }
    @Test public void rejectsWrongKindPsmAndNonOriginalLength(){
        byte[] valid=BleDiscovery.fresh(129,new Fixed()).wire();for(int kind:new int[]{0,1,2,3,5,255}){byte[] x=valid.clone();x[2]=(byte)kind;assertNull(BleDiscovery.parse(x));}
        byte[] x=valid.clone();x[0]=x[1]=0;assertNull(BleDiscovery.parse(x));assertNull(BleDiscovery.parse(new byte[7]));assertNull(BleDiscovery.parse(new byte[9]));assertNull(BleDiscovery.parse(null));
        assertNotEquals(BleDiscovery.fresh(129,new SecureRandom()).rendezvous(),BleDiscovery.fresh(129,new SecureRandom()).rendezvous());
    }
}
