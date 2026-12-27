package io.loom.next.session;

import org.json.JSONObject;
import org.junit.Test;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.zip.CRC32;
import java.util.zip.DeflaterOutputStream;
import static org.junit.Assert.*;

public class ProfileApiValidationTest {
    private static void chunk(DataOutputStream png,String type,byte[] bytes)throws IOException{
        byte[] tag=type.getBytes(StandardCharsets.US_ASCII);
        png.writeInt(bytes.length);png.write(tag);png.write(bytes);
        CRC32 crc=new CRC32();crc.update(tag);crc.update(bytes);png.writeInt((int)crc.getValue());
    }
    /** Real noninterlaced 8-bit RGB PNG bytes, no external image decoder. */
    static String png(int width,int height,int filter,String extraChunk)throws Exception{
        ByteArrayOutputStream image=new ByteArrayOutputStream();
        try(DataOutputStream png=new DataOutputStream(image)){
            png.write(new byte[]{(byte)137,80,78,71,13,10,26,10});
            ByteArrayOutputStream header=new ByteArrayOutputStream();
            try(DataOutputStream h=new DataOutputStream(header)){
                h.writeInt(width);h.writeInt(height);h.write(new byte[]{8,2,0,0,0});
            }
            chunk(png,"IHDR",header.toByteArray());
            if(extraChunk!=null)chunk(png,extraChunk,new byte[]{8,8,8});
            ByteArrayOutputStream data=new ByteArrayOutputStream();
            try(DeflaterOutputStream z=new DeflaterOutputStream(data)){
                byte[] row=new byte[1+width*3];
                java.util.Random fixture=new java.util.Random(0x10_18);
                // Incompressible deterministic pixels exercise a real response above
                // the old 256KiB bound without exposing user imagery.
                for(int y=0;y<height;y++){fixture.nextBytes(row);row[0]=(byte)filter;z.write(row);}
            }
            chunk(png,"IDAT",data.toByteArray());chunk(png,"IEND",new byte[0]);
        }
        return Base64.getEncoder().encodeToString(image.toByteArray());
    }
    static JSONObject avatar(String png,int color)throws Exception{
        return new JSONObject().put("png",png==null?JSONObject.NULL:png).put("color",color);
    }
    @Test public void displayNameValidation(){
        assertEquals("امیر‌حسین 🌱",ProfileApi.normalizeDisplayName("   امیر‌حسین 🌱  "));
        assertEquals("x".repeat(80),ProfileApi.normalizeDisplayName("x".repeat(80)));
        for(String invalid:new String[]{null,"","  ","x".repeat(81),"abc\u0000","a\n","a\u202e","a\ud800","\udc00"})
            assertThrows(IllegalArgumentException.class,()->ProfileApi.normalizeDisplayName(invalid));
    }
    @Test public void defaultAndCanonicalAvatarRoundTrip()throws Exception{
        for(int color=0;color<=5;color++){
            JSONObject value=avatar(null,color);
            JSONObject restored=ProfileApi.Avatar.parse(value).toJson();
            assertEquals(2,restored.length());assertEquals(color,restored.getInt("color"));assertTrue(restored.isNull("png"));
        }
        String exact=png(256,256,0,"sBIT");
        JSONObject value=avatar(exact,4);
        JSONObject restored=ProfileApi.Avatar.parse(value).toJson();
        assertEquals(2,restored.length());assertEquals(4,restored.getInt("color"));assertEquals(exact,restored.getString("png"));
        assertEquals(exact,ProfileApi.Avatar.parse(value).toJson().getString("png"));
    }
    @Test public void invalidAvatarSchemaRejected()throws Exception{
        for(JSONObject invalid:new JSONObject[]{
            new JSONObject().put("color",0),avatar(null,-1),avatar(null,6),
            new JSONObject().put("png",JSONObject.NULL).put("color","1"),
            new JSONObject().put("png",JSONObject.NULL).put("color",1.5),
            avatar(null,0).put("extra","https://untrusted.invalid"),
            new JSONObject().put("png",1).put("color",0)
        })assertThrows(IOException.class,()->ProfileApi.Avatar.parse(invalid));
    }
    @Test public void maliciousOrNoncanonicalPngRejected()throws Exception{
        String good=png(3,3,0,null);
        byte[] crc=Base64.getDecoder().decode(good);crc[crc.length-1]^=1;
        String badCrc=Base64.getEncoder().encodeToString(crc);
        String truncated=Base64.getEncoder().encodeToString(java.util.Arrays.copyOf(crc,crc.length-13));
        String padded=null;
        for(int i=1;i<=16;i++){String candidate=png(i,1,0,null);if(candidate.endsWith("=")){padded=candidate;break;}}
        assertNotNull(padded);
        int padding=padded.endsWith("==")?2:1,at=padded.length()-padding-1;
        String alphabet="ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        int index=alphabet.indexOf(padded.charAt(at));
        String noncanonical=padded.substring(0,at)+alphabet.charAt(index|1)+padded.substring(at+1);
        assertThrows(IOException.class,()->ProfileApi.Avatar.parse(avatar(noncanonical,0)));
        for(String invalid:new String[]{"https://example.invalid/avatar.png","A".repeat(450004),
            good.substring(0,good.length()-1)+" ",badCrc,truncated,png(257,1,0,null),
            png(1,1,5,null),png(1,1,0,"tEXt")
        })assertThrows(IOException.class,()->ProfileApi.Avatar.parse(avatar(invalid,0)));
    }
}
