package io.loom.next.session;
import android.media.MediaDataSource;
import android.media.MediaPlayer;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.*;
import java.util.Arrays;
import static org.junit.Assert.*;
@RunWith(AndroidJUnit4.class)
public final class MusicPreparationInstrumentationTest {
 @Test public void actualMp3AndAacAuthenticatedMetadataAndMemoryPlayback()throws Exception{
    verify("loom-music-test.mp3","Loom fixture",true);
    verify("loom-music-test.m4a","Loom AAC fixture",false);
 }
 private void verify(String name,String title,boolean cover)throws Exception{
    byte[] bytes;try(InputStream input=InstrumentationRegistry.getInstrumentation().getContext().getAssets().open(name);ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] b=new byte[4096];int n;while((n=input.read(b))!=-1)out.write(b,0,n);bytes=out.toByteArray();}
    try(MusicPreparation.Loaded loaded=MusicPreparation.loadAuthenticated(bytes,1500)){
      MusicPreparation.Info info=loaded.info;assertEquals(title,info.title);assertEquals("Test artist",info.artist);assertTrue(info.durationMillis>=1300);assertTrue(info.durationMillis<=2000);
      if(cover){assertNotNull(info.artwork);assertTrue(info.artwork.width<=256&&info.artwork.height<=256);int[] a=info.artwork.copyArgb();assertEquals(info.artwork.width*info.artwork.height,a.length);int color=a[0];a[0]=0;assertEquals(color,info.artwork.copyArgb()[0]);}else assertNull(info.artwork);
      byte first=bytes[0];try(MediaDataSource source=loaded.takeSource()){Arrays.fill(bytes,(byte)0);byte[] b=new byte[1];assertEquals(1,source.readAt(0,b,0,1));assertEquals(first,b[0]);assertThrows(IllegalStateException.class,loaded::takeSource);MediaPlayer player=new MediaPlayer();try{player.setDataSource(source);player.prepare();assertTrue(player.getDuration()>=1300);}finally{player.release();}}
    }finally{Arrays.fill(bytes,(byte)0);}
 }
 @Test public void malformedBytesAndDangerousTagAreRejectedOrSanitized()throws Exception{
    assertThrows(IOException.class,()->MusicPreparation.validate(new byte[64],1500));
    assertEquals("عنوان Artist",MusicPreparation.cleanTag("\u202eعنوان\u0000 Artist"));
    assertNull(MusicPreparation.cleanTag("\u202e\n"));
    assertEquals(200,MusicPreparation.cleanTag("x".repeat(500)).length());
 }
}
