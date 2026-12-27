package io.loom.next.session;
import android.graphics.Bitmap;
import android.media.MediaDataSource;
import android.media.MediaPlayer;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import static org.junit.Assert.*;
@RunWith(AndroidJUnit4.class)
public class VideoPreparationInstrumentationTest {
 @Test public void authenticatedMp4ValidationAndActualPlatformPreparation()throws Exception{
  byte[] bytes;
  try(InputStream in=InstrumentationRegistry.getInstrumentation().getContext().getAssets().open("loom-video-test.mp4");ByteArrayOutputStream out=new ByteArrayOutputStream()){
   byte[] buf=new byte[4096];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);bytes=out.toByteArray();
  }
  try{
   VideoPreparation.Info info=VideoPreparation.validate(bytes,128,96,1500);assertEquals(128,info.width);assertEquals(96,info.height);assertTrue(info.durationMillis>1000&&info.durationMillis<2000);
   Bitmap preview=VideoPreparation.preview(bytes,info);assertNotNull(preview);assertFalse(preview.isMutable());assertTrue(preview.getWidth()<=1024&&preview.getHeight()<=1024);preview.recycle();
   assertThrows(java.io.IOException.class,()->VideoPreparation.validate(bytes,129,96,1500));
   assertThrows(java.io.IOException.class,()->VideoPreparation.validate(bytes,128,96,12000));
   assertThrows(java.io.IOException.class,()->VideoPreparation.validate(new byte[64],0,0,0));
   try(VideoPreparation.Loaded loaded=VideoPreparation.loadAuthenticated(bytes,128,96,1500);MediaDataSource source=loaded.takeSource()){
    assertEquals(bytes.length,source.getSize());assertThrows(IllegalStateException.class,loaded::takeSource);
    MediaPlayer player=new MediaPlayer();try{player.setDataSource(source);player.prepare();assertEquals(128,player.getVideoWidth());assertEquals(96,player.getVideoHeight());assertTrue(player.getDuration()>1000);}finally{player.release();}
   }
  }finally{Arrays.fill(bytes,(byte)0);}
 }
}
