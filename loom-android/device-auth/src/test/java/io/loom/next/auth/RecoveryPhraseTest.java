package io.loom.next.auth;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class RecoveryPhraseTest {
    @Test public void knownBip39EntropyVector(){
        byte[] zero=new byte[32];List<String> words=RecoveryPhrase.encode(zero);
        assertEquals(24,words.size());for(int i=0;i<23;i++)assertEquals("abandon",words.get(i));assertEquals("art",words.get(23));
        assertArrayEquals(zero,RecoveryPhrase.decode(String.join(" ",words)));
    }
    @Test public void rejectsWrongChecksum(){
        assertThrows(IllegalArgumentException.class,()->RecoveryPhrase.decode("abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon"));
    }
    @Test public void randomizedRoundTrip(){
        byte[] entropy=DeviceBundle.generateSecret();assertArrayEquals(entropy,RecoveryPhrase.decode(String.join(" ",RecoveryPhrase.encode(entropy))));
    }
}
