package io.loom.next.bootstrap;
import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;

public class NodeTransportTest {
    @Test public void stableOrigin() {
        assertEquals("https://node.example:8443/api/v1/server/info", NodeTransport.infoUri("https://node.example:8443/").toString());
    }
    @Test public void rejectsUntrustedOrigins() {
        for (String value : new String[]{"http://node.example", "https://u:p@node.example", "https://node.example/path", "https://node.example?q=x", "https://node.example#x", "https://node.example:99999"}) {
            try { NodeTransport.infoUri(value); fail(value); } catch (IllegalArgumentException expected) {}
        }
    }
    @Test public void boundedResponse() throws IOException {
        assertEquals("abc", NodeTransport.readBounded(new ByteArrayInputStream("abc".getBytes(StandardCharsets.UTF_8))));
        assertEquals(NodeTransport.MAX_BYTES, NodeTransport.readBounded(new ByteArrayInputStream(new byte[NodeTransport.MAX_BYTES])).length());
        try { NodeTransport.readBounded(new ByteArrayInputStream(new byte[NodeTransport.MAX_BYTES+1])); fail("accepted oversize response"); }
        catch (IOException expected) {}
    }
}
