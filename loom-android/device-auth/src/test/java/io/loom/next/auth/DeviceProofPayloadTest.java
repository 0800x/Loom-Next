package io.loom.next.auth;
import org.junit.Test;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;
public class DeviceProofPayloadTest {
    @Test public void canonicalFixture() {
        String actual = new String(DeviceProofPayload.canonical("post","/api/v1/messages?limit=1",
                "{\"type\":\"TEXT\"}".getBytes(StandardCharsets.UTF_8),1234567890123L,
                "AAECAwQFBgcICQoLDA0ODxAREhMUFRYX","dev_01234567-89ab-cdef-0123-456789abcdef","fixture-not-secret"),StandardCharsets.UTF_8);
        assertEquals("Loom-Device-Request-v1\nPOST\n/api/v1/messages?limit=1\nfaf658838966ef0c6e4f00cb739021ed909b5fab26fa48ffed5e4210663a93c7\n1234567890123\nAAECAwQFBgcICQoLDA0ODxAREhMUFRYX\ndev_01234567-89ab-cdef-0123-456789abcdef\nd2ee37f961bc828ffd68f73c9eb9d9768da0022adf5f974055d520f933ce525d",actual);
    }
    @Test public void rejectNewlineInjection() {
        assertThrows(IllegalArgumentException.class,()->DeviceProofPayload.canonical("GET","/evil\nother",new byte[0],1L,"AAECAwQFBgcICQoLDA0ODxAREhMUFRYX","dev_01234567-89ab-cdef-0123-456789abcdef","credential"));
    }
}
