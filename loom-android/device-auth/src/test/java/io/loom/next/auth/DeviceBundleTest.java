package io.loom.next.auth;

import java.nio.charset.StandardCharsets;
import org.bouncycastle.util.encoders.Hex;
import org.junit.Test;
import static org.junit.Assert.*;

public class DeviceBundleTest {
    @Test public void independentPythonEd25519AndX25519Fixture() {
        byte[] identity=Hex.decode("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60");
        byte[] signing=new byte[32],agreement=new byte[32];for(int i=0;i<32;i++){signing[i]=(byte)i;agreement[i]=(byte)(i+32);}
        DeviceBundle b=DeviceBundle.create(identity,signing,agreement,"dev_00000000-0000-0000-0000-000000000001","Loom Android",1760000000123L);
        assertEquals("A6EHv/POEL4dcN0Y50vAmWfk1jCbpQ1fHdyGZBJVMbg=",b.signingPublicKey);
        assertEquals("NYBy1jZYgNGu6jKa35EhODhR7SGijjt16WXQ0s0WYlQ=",b.agreementPublicKey);
        assertEquals("2025-10-09T08:53:20.123Z",b.createdAt);
        assertEquals("B1A2 DC5A 83EB B020 E9F9 0E09 6F37 B8C5 C651 B910 FC15 3ABC 6C57 4192 4676 8404",b.fingerprint);
        assertEquals("H5yoKvi9cLUsh0yWxyHnYKmMFtIGD4gf9cvP5Czuej0y2ljUgxlzHLVTaTEH9GMQtMSTD483jvBDgu7ZDFlMBw==",b.deviceSignature);
        assertEquals("cGdbfN1yVG/HRYEsTE6RKmw9shea2vwOlzQvsgC9gmbdQZP465sRBd25OTj6vq//x3xudqh9ePqppMfVeC+mCw==",b.identitySignature);
        String wire=new String(b.wireBytes(),StandardCharsets.UTF_8);
        assertTrue(wire.contains("\"deviceSignature\""));assertFalse(wire.contains("loom-call"));
    }
    @Test public void rejectsReuseOfIdentitySecret() {
        assertThrows(IllegalArgumentException.class,()->DeviceBundle.create(new byte[32],new byte[32],new byte[32],"dev_00000000-0000-0000-0000-000000000001","Android",1760000000123L));
    }
}
