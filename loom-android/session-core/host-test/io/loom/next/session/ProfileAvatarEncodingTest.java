package io.loom.next.session;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import java.io.*;
import java.util.*;
import java.util.zip.CRC32;
import java.util.zip.DeflaterOutputStream;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/** Desktop independent PNG decoder fixture. Not Android presentation code. */
public final class ProfileAvatarEncodingTest {
    private static void chunk(DataOutputStream png,String type,byte[] bytes)throws IOException{
        byte[] tag=type.getBytes(java.nio.charset.StandardCharsets.US_ASCII);png.writeInt(bytes.length);png.write(tag);png.write(bytes);CRC32 crc=new CRC32();crc.update(tag);crc.update(bytes);png.writeInt((int)crc.getValue());
    }
    private static String indexed(int index,boolean palette,byte[] ancillary,String kind)throws Exception{
        ByteArrayOutputStream out=new ByteArrayOutputStream();DataOutputStream p=new DataOutputStream(out);p.write(new byte[]{(byte)137,80,78,71,13,10,26,10});ByteArrayOutputStream hdr=new ByteArrayOutputStream();DataOutputStream h=new DataOutputStream(hdr);h.writeInt(1);h.writeInt(1);h.write(new byte[]{8,3,0,0,0});chunk(p,"IHDR",hdr.toByteArray());
        if(ancillary!=null)chunk(p,kind,ancillary);if(palette)chunk(p,"PLTE",new byte[]{(byte)255,0,0});
        ByteArrayOutputStream dat=new ByteArrayOutputStream();try(DeflaterOutputStream z=new DeflaterOutputStream(dat)){z.write(new byte[]{0,(byte)index});}chunk(p,"IDAT",dat.toByteArray());chunk(p,"IEND",new byte[0]);return Base64.getEncoder().encodeToString(out.toByteArray());
    }
    @Test public void metadataFreePixelsDecodeExactlyAndAreBounded()throws Exception{
        int[] pixels=new int[256*256];Random rnd=new Random(31);for(int i=0;i<pixels.length;i++)pixels[i]=rnd.nextInt();
        String exact=ProfileApi.Avatar.fromPixels(5,256,pixels).toJson().getString("png");byte[] bytes=Base64.getDecoder().decode(exact);
        assertTrue(exact.length()<450001);assertTrue(exact.length()>256*1024);
        BufferedImage decoded=ImageIO.read(new ByteArrayInputStream(bytes));assertEquals(256,decoded.getWidth());assertEquals(256,decoded.getHeight());
        assertArrayEquals(pixels,decoded.getRGB(0,0,256,256,null,0,256));
        DataInputStream in=new DataInputStream(new ByteArrayInputStream(bytes));assertEquals(8,in.skipBytes(8));List<String> tags=new ArrayList<>();while(in.available()>0){int n=in.readInt();byte[] t=new byte[4];in.readFully(t);tags.add(new String(t,java.nio.charset.StandardCharsets.US_ASCII));assertEquals(n+4,in.skipBytes(n+4));}
        assertEquals(Arrays.asList("IHDR","IDAT","IEND"),tags);
        assertEquals(exact,ProfileApi.Avatar.parse(new JSONObject().put("png",exact).put("color",5)).toJson().getString("png"));
    }
    @Test public void rejectInvalidInputAndMalformedIndexedPresentation()throws Exception{
        assertThrows(IllegalArgumentException.class,()->ProfileApi.Avatar.fromPixels(-1,1,new int[]{0}));
        assertThrows(IllegalArgumentException.class,()->ProfileApi.Avatar.fromPixels(6,1,new int[]{0}));
        assertThrows(IllegalArgumentException.class,()->ProfileApi.Avatar.fromPixels(1,257,new int[1]));
        assertThrows(IllegalArgumentException.class,()->ProfileApi.Avatar.fromPixels(1,2,new int[3]));
        assertThrows(IllegalArgumentException.class,()->ProfileApi.Avatar.fromPixels(1,1,null));
        String valid=indexed(0,true,null,null);assertEquals(valid,ProfileApi.Avatar.parse(new JSONObject().put("png",valid).put("color",0)).toJson().getString("png"));
        for(String invalid:Arrays.asList(indexed(1,true,null,null),indexed(0,false,null,null),indexed(0,true,new byte[]{1,2,3},"sRGB"),indexed(0,true,new byte[]{1},"tRNS"),indexed(0,true,new byte[]{1,2},"eXIf")))
            assertThrows(IOException.class,()->ProfileApi.Avatar.parse(new JSONObject().put("png",invalid).put("color",0)));
    }
}
