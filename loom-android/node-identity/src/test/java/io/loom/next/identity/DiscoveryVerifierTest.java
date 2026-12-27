package io.loom.next.identity;
import org.junit.Test;
import static org.junit.Assert.*;
public class DiscoveryVerifierTest {
    private static final String ORIGIN="https://node.example:8443";
    private static final String KEY="11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=";
    private static final String ID="node:If4x36FUomFia_hUBG_SJxt77UtqvkWqWId-9H-XIbk";
    private static final String SIG="aHYow2J8DVnDod9hS16oU6gc+4KXyn6vlyEUlao3bH9Zcf2IammCaUYluxg4vMgIQXoj+Tv0MUYQqjMM+4+9CA==";
    // Independently generated Python cryptography Ed25519 fixture; RFC8032 seed #1,
    // canonical Loom discovery bytes per server.ts wellKnownServer.
    private DiscoveryVerifier.Verified valid() { return DiscoveryVerifier.verify(ORIGIN,ORIGIN,DiscoveryVerifier.PROTOCOL,ID,KEY,SIG); }
    @Test public void verifiesKnownAnswer() { assertEquals(ID,valid().nodeId); assertEquals("node.example:8443",valid().authority); }
    @Test public void rejectsWrongAuthority() { assertThrows(IllegalArgumentException.class,()->DiscoveryVerifier.verify(ORIGIN,"https://other.example:8443",DiscoveryVerifier.PROTOCOL,ID,KEY,SIG)); }
    @Test public void rejectsWrongId() { assertThrows(IllegalArgumentException.class,()->DiscoveryVerifier.verify(ORIGIN,ORIGIN,DiscoveryVerifier.PROTOCOL,"node:forged",KEY,SIG)); }
    @Test public void rejectsTamperedSignature() { assertThrows(IllegalArgumentException.class,()->DiscoveryVerifier.verify(ORIGIN,ORIGIN,DiscoveryVerifier.PROTOCOL,ID,KEY,"b"+SIG.substring(1))); }
    @Test public void rejectsPinChange() { assertFalse(DiscoveryVerifier.matchesPin(valid(),null)); assertTrue(DiscoveryVerifier.matchesPin(valid(),ID)); assertThrows(SecurityException.class,()->DiscoveryVerifier.matchesPin(valid(),"node:other")); }
}
