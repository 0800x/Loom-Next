package io.loom.next.auth;
import org.junit.Test;
import static org.junit.Assert.*;
public class MusicDescriptorTest {
 private static final String AUTH="example.test:443",URL="https://"+AUTH+"/api/v1/attachments/att_"+"a".repeat(64);
 @Test public void actualMusicWireRoundTrip()throws Exception{
   byte[] source={1,2,3};try(MediaCipher.Sealed sealed=MediaCipher.encrypt(source)){
    String wire=VerifiedFileAttachment.encodeMusic("آهنگ","test.mp3",URL,AUTH,sealed,301000,new double[]{0,0.3,1});
    assertTrue(wire.contains("\"kind\":\"audio\""));assertTrue(wire.contains("\"music\":true"));
    try(VerifiedFileAttachment media=VerifiedFileAttachment.parseMedia(wire,AUTH)){assertEquals(VerifiedFileAttachment.Kind.MUSIC,media.kind());assertEquals(301000,media.durationMillis());assertArrayEquals(source,MediaCipher.decrypt(media,sealed.ciphertext()));}
    for(String invalid:new String[]{wire.replace("true","false"),wire.replace("301000","86400001"),wire.replace("301000","0"),wire.replace("\"bytes\":3","\"bytes\":8388609"),wire.replace("\"music\":true","\"music\":true,\"music\":false")})assertThrows(SecurityException.class,()->VerifiedFileAttachment.parseMedia(invalid,AUTH));
   }
 }
}
