package io.loom.next.auth;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class MediaCipherTest {
    private final JSONObject fixture;
    private final String authority,content;
    private final byte[] clear,encrypted;
    public MediaCipherTest()throws Exception{
        try(InputStream in=getClass().getResourceAsStream("/io/loom/next/auth/media-v1-vector.json")){
            fixture=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        authority=fixture.getString("authority");content=fixture.getString("content");
        clear=java.util.Base64.getDecoder().decode(fixture.getString("clear"));
        encrypted=java.util.Base64.getDecoder().decode(fixture.getString("encrypted"));
    }
    private static String url(String authority){return "https://"+authority+"/api/v1/attachments/att_"+"5a".repeat(32);}
    @Test public void opensIndependentKnownAnswerAndChecksDescriptor(){
        try(VerifiedFileAttachment d=VerifiedFileAttachment.parse(content,authority)){
            assertEquals("سند 📎.txt",d.name());assertEquals("caption فارسی",d.caption());assertEquals(clear.length,d.clearBytes());
            assertEquals(url(authority),d.downloadUri().toString());
            assertArrayEquals(clear,MediaCipher.decrypt(d,encrypted));
            assertFalse(d.toString().contains("https"));assertFalse(d.toString().contains("node.example"));
        }
    }
    @Test public void opensActualOriginalDartMediaEnvelope()throws Exception{
        try(InputStream in=getClass().getResourceAsStream("/io/loom/next/auth/media-v1-dart-envelope.json")){
            JSONObject dart=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
            try(VerifiedFileAttachment descriptor=VerifiedFileAttachment.parse(dart.getString("content"),authority)){
                assertArrayEquals(clear,MediaCipher.decrypt(descriptor,java.util.Base64.getDecoder().decode(dart.getString("encrypted"))));
                assertEquals("سند 📎.txt",descriptor.name());
            }
        }
    }
    @Test public void roundTripFreshKeyNonceAndDescriptor(){
        try(MediaCipher.Sealed a=MediaCipher.encrypt(clear);MediaCipher.Sealed b=MediaCipher.encrypt(clear)){
            String x=VerifiedFileAttachment.encode("caption فارسی","سند 📎.txt",url(authority),authority,a);
            String y=VerifiedFileAttachment.encode("caption فارسی","سند 📎.txt",url(authority),authority,b);
            assertNotEquals(x,y);assertFalse(Arrays.equals(a.ciphertext(),b.ciphertext()));
            assertFalse(a.toString().contains("key"));
            try(VerifiedFileAttachment d=VerifiedFileAttachment.parse(x,authority)){
                assertArrayEquals(clear,MediaCipher.decrypt(d,a.ciphertext()));
                assertThrows(SecurityException.class,()->MediaCipher.decrypt(d,b.ciphertext()));
            }
        }
    }
    @Test public void vaultResumeValidatesHashAndTagAndPreservesWire()throws Exception{
        JSONObject meta=fixture.getJSONObject("vault");
        try(MediaCipher.Sealed sealed=MediaCipher.restoreFromVault(encrypted,meta)){
            assertArrayEquals(encrypted,sealed.ciphertext());
            assertEquals(content,VerifiedFileAttachment.encode("caption فارسی","سند 📎.txt",url(authority),authority,sealed));
            byte[] copy=sealed.ciphertext();copy[0]^=1;assertArrayEquals(encrypted,sealed.ciphertext());
            assertEquals(meta.getString("sha256"),sealed.exportVaultMetadata().getString("sha256"));
            assertThrows(SecurityException.class,()->MediaCipher.restoreFromVault(copy,meta));
            JSONObject wrong=new JSONObject(meta.toString()).put("key",java.util.Base64.getUrlEncoder().encodeToString(new byte[32]));
            assertThrows(SecurityException.class,()->MediaCipher.restoreFromVault(encrypted,wrong));
            JSONObject extra=new JSONObject(meta.toString()).put("extra",1);
            assertThrows(SecurityException.class,()->MediaCipher.restoreFromVault(encrypted,extra));
        }
    }
    @Test public void rejectsWrongNonceCipherTagAndLength(){
        try(VerifiedFileAttachment d=VerifiedFileAttachment.parse(content,authority)){
            for(int offset:new int[]{0,12,encrypted.length-1}){
                byte[] tamper=encrypted.clone();tamper[offset]^=1;
                assertThrows(SecurityException.class,()->MediaCipher.decrypt(d,tamper));
            }
            assertThrows(SecurityException.class,()->MediaCipher.decrypt(d,Arrays.copyOf(encrypted,encrypted.length-1)));
            assertThrows(SecurityException.class,()->MediaCipher.decrypt(d,Arrays.copyOf(encrypted,encrypted.length+1)));
        }
        assertThrows(SecurityException.class,()->MediaCipher.encrypt(new byte[0]));
        assertThrows(SecurityException.class,()->MediaCipher.encrypt(new byte[MediaCipher.MAX_CLEAR_BYTES+1]));
    }
    @Test public void rejectsUnpinnedAndNoncanonicalCapabilities(){
        String path="/api/v1/attachments/att_"+"5a".repeat(32);
        for(String bad:new String[]{
            "http://"+authority+path,"https://other.example:8443"+path,"https://node.example"+path,
            "https://node.example:443"+path,"https://user@"+authority+path,"https://"+authority+path+"?x=1",
            "https://"+authority+path+"#x","https://"+authority+path+"/","https://"+authority+"/a/.."+path,
            "https://"+authority+"/api/v1/attachments/att_%35"+"a"+"5a".repeat(31),
            "https://"+authority+path.toUpperCase(java.util.Locale.ROOT),"https://"+authority+path+"%00"
        }){
            assertThrows(SecurityException.class,()->VerifiedFileAttachment.trustedUri(bad,authority));
        }
        assertThrows(SecurityException.class,()->VerifiedFileAttachment.parse(content,"node.example"));
        assertEquals("https://[::1]:8443"+path,VerifiedFileAttachment.trustedUri("https://[::1]:8443"+path,"[::1]:8443").toString());
    }
    @Test public void rejectsMalformedKeySizeAndHostileJson()throws Exception{
        String key=fixture.getJSONObject("vault").getString("key");
        String wrongPad=key.substring(0,key.length()-2)+"B="; // invalid trailing base64 bits
        for(String bad:new String[]{
             content.replace(key,key.substring(0,43)),
             content.replace(key,wrongPad),
             content.replace(key,"+"+key.substring(1)),
             content.replace("\"bytes\":"+clear.length,"\"bytes\":0"),
             content.replace("\"bytes\":"+clear.length,"\"bytes\":8388609"),
             content.replace("\"bytes\":"+clear.length,"\"bytes\":"+clear.length+".0"),
             content.replace("\"kind\":\"file\"","\"kind\":\"image\""),
             content.replace("\"kind\":\"file\"","\"kind\":\"file\",\"mime\":\"text/plain\""),
             content.replace("\"key\":","\"key\":\"test\",\"key\":"),
             content.replace("\"key\":","\"\\u006bey\":\"test\",\"key\":"),
             content+"{}",content.substring(0,content.length()-1)+",}",
             content.replace("\"v\":1","'v':1"),
             content.substring(0,content.length()-1)+",\"control\":{\"op\":\"typing\"}}",
             VerifiedFileAttachment.PREFIX+"{\"bad\":"+"{\"x\":".repeat(5000)+"0"+"}".repeat(5001)
        }){
             assertThrows(SecurityException.class,()->VerifiedFileAttachment.parse(bad,authority));
        }
    }
    @Test public void safeBasenamesAndOptionalReply(){
        String bad="../evil\\path\u202Etxt\u0000";
        String safe=VerifiedFileAttachment.sanitizeName(bad);
        assertFalse(safe.contains("/"));assertFalse(safe.contains("\\"));assertFalse(safe.contains("\u202E"));assertFalse(safe.contains("\u0000"));
        assertEquals("file",VerifiedFileAttachment.sanitizeName(".."));
        assertEquals("_CON.txt",VerifiedFileAttachment.sanitizeName("CON.txt"));
        assertTrue(VerifiedFileAttachment.sanitizeName("😀".repeat(101)).length()<=200);
        String reply=content.replace("\"attachment\":","\"reply\":{\"clientId\":\"id\",\"text\":\"quoted\",\"sender\":\"@bob:node.example:8443\"},\"attachment\":");
        try(VerifiedFileAttachment d=VerifiedFileAttachment.parse(reply,authority)){
            assertArrayEquals(clear,MediaCipher.decrypt(d,encrypted));
        }
    }
    @Test public void closePreventsAccessToSecretsAndCapability(){
        MediaCipher.Sealed sealed=MediaCipher.encrypt(clear);sealed.close();
        assertThrows(IllegalStateException.class,sealed::ciphertext);
        assertThrows(IllegalStateException.class,sealed::exportVaultMetadata);
        VerifiedFileAttachment d=VerifiedFileAttachment.parse(content,authority);d.close();
        assertThrows(IllegalStateException.class,d::downloadUri);
        assertThrows(IllegalStateException.class,()->MediaCipher.decrypt(d,encrypted));
    }
}
