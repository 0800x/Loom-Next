package io.loom.next.session;

import android.graphics.Bitmap;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import io.loom.next.auth.MediaCipher;
import io.loom.next.auth.VerifiedFileAttachment;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class PhotoPreparationTest {
    private static String url(){return "https://node.example/api/v1/attachments/att_"+"a".repeat(64);}
    @Test public void actualAndroidNormalizeAndAuthenticatedBoundedPreview()throws Exception{
        Bitmap source=Bitmap.createBitmap(64,48,Bitmap.Config.ARGB_8888);
        source.eraseColor(0x8072a4d6);
        ByteArrayOutputStream png=new ByteArrayOutputStream();assertTrue(source.compress(Bitmap.CompressFormat.PNG,100,png));source.recycle();
        byte[] original=png.toByteArray();
        try(PhotoPreparation.Prepared prepared=PhotoPreparation.normalize(original)){
            assertEquals("image/png",prepared.mime);assertEquals(64,prepared.width);assertEquals(48,prepared.height);
            Bitmap selected=PhotoPreparation.preparedPreview(prepared);
            assertFalse(selected.isMutable());assertEquals(Bitmap.Config.ARGB_8888,selected.getConfig());
            assertEquals(64,selected.getWidth());assertEquals(48,selected.getHeight());int expected=selected.getPixel(10,10);selected.recycle();
            byte[] normalized=prepared.copyBytes();
            try(MediaCipher.Sealed sealed=MediaCipher.encrypt(normalized)){
                String wire=VerifiedFileAttachment.encodePhoto("عکس",url(),"node.example",sealed,prepared.mime,prepared.width,prepared.height);
                try(VerifiedFileAttachment descriptor=VerifiedFileAttachment.parseMedia(wire,"node.example")){
                    byte[] clear=MediaCipher.decrypt(descriptor,sealed.ciphertext());
                    try{
                        Bitmap incoming=PhotoPreparation.authenticatedPreview(descriptor,clear);
                        assertFalse(incoming.isMutable());assertEquals(expected,incoming.getPixel(10,10));incoming.recycle();
                        String lied=wire.replace("\"width\":64","\"width\":65");
                        try(VerifiedFileAttachment wrong=VerifiedFileAttachment.parseMedia(lied,"node.example")){
                            assertThrows(IOException.class,()->PhotoPreparation.authenticatedPreview(wrong,clear));
                        }
                    }finally{Arrays.fill(clear,(byte)0);}
                }
            }finally{Arrays.fill(normalized,(byte)0);}
        }finally{Arrays.fill(original,(byte)0);}
    }
    @Test public void rejectsHostileNonImageAndUnsupportedAnimatedFormats(){
        assertThrows(IOException.class,()->PhotoPreparation.normalize(new byte[64]));
        byte[] gif=java.util.Base64.getDecoder().decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7");
        assertThrows(IOException.class,()->PhotoPreparation.normalize(gif));
    }
}
