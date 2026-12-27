package io.loom.next.auth;
import org.junit.Test;
import static org.junit.Assert.*;
public class VideoDescriptorTest {
 private static final String AUTH="example.test:443",URL="https://"+AUTH+"/api/v1/attachments/att_"+"a".repeat(64);
 @Test public void actualRegularVideoWireAndAuthentication()throws Exception{
   byte[] source={1,2,3};try(MediaCipher.Sealed sealed=MediaCipher.encrypt(source)){
    String wire=VerifiedFileAttachment.encodeVideo("ویدیو","test.mp4",URL,AUTH,sealed,128,96,1500);
    assertTrue(wire.contains("\"kind\":\"video\""));assertFalse(wire.contains("\"mime\""));
    try(VerifiedFileAttachment media=VerifiedFileAttachment.parseMedia(wire,AUTH)){assertEquals(VerifiedFileAttachment.Kind.VIDEO,media.kind());assertEquals(128,media.width());assertEquals(96,media.height());assertEquals(1500,media.durationMillis());assertArrayEquals(source,MediaCipher.decrypt(media,sealed.ciphertext()));byte[] bad=sealed.ciphertext();bad[bad.length-1]^=1;assertThrows(SecurityException.class,()->MediaCipher.decrypt(media,bad));}
    for(String invalid:new String[]{wire.replace("video\"","video_note\""),wire.replace("1500","300001"),wire.replace("\"width\":128","\"width\":2049"),wire.replace("\"bytes\":3","\"bytes\":8388609"),wire.replace("\"width\":128","\"width\":128,\"loopVideo\":true"),wire.replace("\"width\":128","\"width\":128,\"mime\":\"video/mp4\""),wire.replace("example.test","evil.test")})assertThrows(SecurityException.class,()->VerifiedFileAttachment.parseMedia(invalid,AUTH));
    String optional=wire.replace("\"width\":128","\"width\":128,\"loopVideo\":false,\"cover32\":\"AAAA\"");
    try(VerifiedFileAttachment media=VerifiedFileAttachment.parseMedia(optional,AUTH)){assertEquals(VerifiedFileAttachment.Kind.VIDEO,media.kind());}
    assertThrows(SecurityException.class,()->VerifiedFileAttachment.parse(wire,AUTH));
   }
 }
}
