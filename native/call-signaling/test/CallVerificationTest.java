package io.loom.next.session;

import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

public class CallVerificationTest {
    private static String sdp(String octet){return "v=0\r\na=fingerprint:sha-256 "+String.join(":",java.util.Collections.nCopies(32,octet))+"\r\n";}
    @Test public void actualDtlsFingerprintTranscriptCompatible(){
        CallVerification a=CallVerification.fromDtlsFingerprints(sdp("ab"),sdp("cd")),b=CallVerification.fromDtlsFingerprints(sdp("CD"),sdp("AB"));
        assertNotNull(a);assertEquals(a.digits,b.digits);assertEquals(a.emoji,b.emoji);
        assertEquals("9693",a.digits);assertEquals(Arrays.asList("🧭","🍁","🎺"),a.emoji);
        assertNull(CallVerification.fromDtlsFingerprints("a=fingerprint:sha-256 AA:BB",sdp("cd")));
        assertNull(CallVerification.fromDtlsFingerprints(sdp("ab")+sdp("ef"),sdp("cd")));
    }
    @Test public void rawGroupKeyVerificationCompatible(){
        byte[] key=new byte[32];for(int i=0;i<32;i++)key[i]=(byte)(128+i);
        CallVerification v=CallVerification.fromGroupCallKey("00000000-0000-0000-0000-000000000001",key);
        assertEquals("6001",v.digits);assertEquals(Arrays.asList("🍁","🍁","🧭"),v.emoji);
        assertThrows(IllegalArgumentException.class,()->CallVerification.fromGroupCallKey("bad",key));
    }
}
