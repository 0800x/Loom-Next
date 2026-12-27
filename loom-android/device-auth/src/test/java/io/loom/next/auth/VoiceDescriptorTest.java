package io.loom.next.auth;
import org.junit.Test;
import java.util.Arrays;
import static org.junit.Assert.*;

public class VoiceDescriptorTest {
    private static final String AUTHORITY="example.test:443",URL="https://"+AUTHORITY+"/api/v1/attachments/att_"+"a".repeat(64);
    @Test public void actualVoiceWireAndCipherRoundTrip()throws Exception{
        byte[] source=new byte[123];Arrays.fill(source,(byte)42);double[] peaks={0,0.12,1,1e-8};
        try(MediaCipher.Sealed sealed=MediaCipher.encrypt(source)){
            String wire=VerifiedFileAttachment.encodeVoice("صدای من","voice.m4a",URL,AUTHORITY,sealed,1200,peaks);
            assertTrue(wire.contains("\"kind\":\"audio\""));assertTrue(wire.contains("\"music\":false"));
            try(VerifiedFileAttachment voice=VerifiedFileAttachment.parseMedia(wire,AUTHORITY)){
                assertEquals(VerifiedFileAttachment.Kind.VOICE,voice.kind());assertEquals(1200,voice.durationMillis());assertArrayEquals(peaks,voice.waveform(),0);assertArrayEquals(source,MediaCipher.decrypt(voice,sealed.ciphertext()));
                double[] copy=voice.waveform();copy[0]=1;assertEquals(0,voice.waveform()[0],0);
            }
            assertThrows(SecurityException.class,()->VerifiedFileAttachment.parse(wire,AUTHORITY));
            String integer=wire.replace("[0.0,0.12,1.0,1.0E-8]","[0,0.12,1,1e-8]");
            try(VerifiedFileAttachment voice=VerifiedFileAttachment.parseMedia(integer,AUTHORITY)){assertArrayEquals(peaks,voice.waveform(),0);}
        }
    }
    @Test public void rejectsMusicOversizeMalformedWaveformsAndDuplicateFields()throws Exception{
        try(MediaCipher.Sealed sealed=MediaCipher.encrypt(new byte[64])){
            String base=VerifiedFileAttachment.encodeVoice("","voice.m4a",URL,AUTHORITY,sealed,1200,new double[]{0.5});
            for(String altered:new String[]{base.replace("false","true"),base.replace("1200","699"),base.replace("1200","300001"),base.replace("1200","1200.0"),base.replace("[0.5]","[1.00000000000000000000001]"),base.replace("[0.5]","[-1e-99]"),base.replace("[0.5]","[NaN]"),base.replace("[0.5]","[0.5,]"),base.replace("[0.5]","[{}]"),base.replace("[0.5]","[[0.5]]"),base.replace("[0.5]","[00.5]"),base.replace("[0.5]","[1e9999]"),base.replace("[0.5]","["+"0,".repeat(64)+"0]"),base.replace("\"music\":false","\"music\":false,\"music\":false"),base.replace("\"bytes\":64","\"bytes\":4194305"),base+"{}"})
                assertThrows(SecurityException.class,()->VerifiedFileAttachment.parseMedia(altered,AUTHORITY));
            assertThrows(SecurityException.class,()->VerifiedFileAttachment.encodeVoice("","voice.m4a",URL,AUTHORITY,sealed,1200,new double[]{Double.NaN}));
        }
    }
}
