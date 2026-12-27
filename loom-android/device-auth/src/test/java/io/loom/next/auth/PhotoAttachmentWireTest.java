package io.loom.next.auth;

import org.junit.Test;
import static org.junit.Assert.*;

public class PhotoAttachmentWireTest {
    private static final String AUTHORITY="node.example:8443";
    private static final String URL="https://"+AUTHORITY+"/api/v1/attachments/att_"+"a".repeat(64);
    private static final byte[] PNG=java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");
    @Test public void actualWireUsesOriginalStaticImageContentAndMediaAead()throws Exception{
        try(MediaCipher.Sealed sealed=MediaCipher.encrypt(PNG)){
            String wire=VerifiedFileAttachment.encodePhoto("سلام 🌱",URL,AUTHORITY,sealed,"image/png",1,1);
            assertTrue(wire.contains("\"kind\":\"image\""));
            assertThrows(SecurityException.class,()->VerifiedFileAttachment.parse(wire,AUTHORITY));
            try(VerifiedFileAttachment photo=VerifiedFileAttachment.parseMedia(wire,AUTHORITY)){
                assertEquals(VerifiedFileAttachment.Kind.PHOTO,photo.kind());
                assertEquals("image/png",photo.mime());assertEquals(1,photo.width());assertEquals(1,photo.height());
                assertEquals("سلام 🌱",photo.caption());
                assertArrayEquals(PNG,MediaCipher.decrypt(photo,sealed.ciphertext()));
            }
            String original=wire.replace(",\"mime\":\"image/png\",\"width\":1,\"height\":1",",\"cover32\":\"AQID\",\"animated\":false");
            try(VerifiedFileAttachment photo=VerifiedFileAttachment.parseMedia(original,AUTHORITY)){
                assertNull(photo.mime());assertEquals(0,photo.width());assertEquals(0,photo.height());
                assertArrayEquals(PNG,MediaCipher.decrypt(photo,sealed.ciphertext()));
            }
        }
    }
    @Test public void rejectsUnsupportedOrUnboundedPhotoMetadata(){
        try(MediaCipher.Sealed sealed=MediaCipher.encrypt(PNG)){
            String wire=VerifiedFileAttachment.encodePhoto("",URL,AUTHORITY,sealed,"image/png",1,1);
            for(String invalid:new String[]{
                wire.replace("image/png","image/gif"),
                wire.replace("\"width\":1","\"width\":60000"),
                wire.replace("\"height\":1","\"height\":0"),
                wire.replace("\"height\":1","\"animated\":true,\"height\":1"),
                wire.replace("\"height\":1","\"sticker\":true,\"height\":1"),
                wire.replace("\"height\":1","\"width\":1,\"height\":1"),
                wire.replace("node.example:8443","node.example:8444")
            }) assertThrows(SecurityException.class,()->VerifiedFileAttachment.parseMedia(invalid,AUTHORITY));
        }
    }
    @Test public void genericFileStillUsesExactExistingWire(){
        try(MediaCipher.Sealed sealed=MediaCipher.encrypt(PNG)){
            String wire=VerifiedFileAttachment.encode("caption","photo.png",URL,AUTHORITY,sealed);
            try(VerifiedFileAttachment file=VerifiedFileAttachment.parse(wire,AUTHORITY)){
                assertEquals(VerifiedFileAttachment.Kind.FILE,file.kind());assertArrayEquals(PNG,MediaCipher.decrypt(file,sealed.ciphertext()));
            }
            try(VerifiedFileAttachment file=VerifiedFileAttachment.parseMedia(wire,AUTHORITY)){
                assertEquals(VerifiedFileAttachment.Kind.FILE,file.kind());
            }
        }
    }
}
