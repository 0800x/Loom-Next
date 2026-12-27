package io.loom.next.dtn.radio;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import static org.junit.Assert.*;

public final class AwareDiscoveryTest {
    private static final class Fixed extends SecureRandom {
        private static final long serialVersionUID=1L;
        private int next;
        @Override public void nextBytes(byte[] bytes){for(int i=0;i<bytes.length;i++)bytes[i]=(byte)next++;}
    }
    @Test public void actualOriginalWireAndScope(){
        AwareDiscovery.Info info=AwareDiscovery.fresh(new Fixed());
        assertEquals("loom-v2",AwareDiscovery.SERVICE);assertEquals("loom-connect-v2",new String(AwareDiscovery.REQUEST,StandardCharsets.US_ASCII));assertEquals("loom-accept-v2",new String(AwareDiscovery.ACK,StandardCharsets.US_ASCII));
        assertEquals(4,info.kind);assertEquals("GBkaGxwdHh8gISIjJCUmJygpKissLS4v",info.passphrase);
        assertEquals("v2|"+info.digest+"|"+info.passphrase+"|4",new String(info.wire(),StandardCharsets.US_ASCII));
        assertEquals("dtn-dx1-"+info.digest,AwareDiscovery.parse(info.wire()).rendezvous());
        assertEquals("1325d9a9b35bd384",info.digest); // independent SHA256 vector checked against original algorithm
    }
    @Test public void onlyEphemeralExchangeNotGatewayOrAccount(){
        AwareDiscovery.Info a=AwareDiscovery.fresh(new SecureRandom()),b=AwareDiscovery.fresh(new SecureRandom());
        assertNotEquals(a.digest,b.digest);assertNotEquals(a.passphrase,b.passphrase);
        for(String invalid:new String[]{"v2|deadbeefdeadbeef|12345678|0","v2|deadbeefdeadbeef|12345678|1","v2|deadbeefdeadbeef|12345678|2","v2|deadbeefdeadbeef|12345678|3","v2|deadbeefdeadbeef|12345678","v2|DEADBEEFDEADBEEF|12345678|4","v2|@a:node|12345678|4","v2|deadbeefdeadbeef|7|4","v2|deadbeefdeadbeef|12345678|4|a","v2|deadbeefdeadbeef|1234\n678|4"})assertNull(AwareDiscovery.parse(invalid.getBytes(StandardCharsets.US_ASCII)));
        assertNull(AwareDiscovery.parse(new byte[257]));assertNull(AwareDiscovery.parse(new byte[]{(byte)0xff}));
    }
}
