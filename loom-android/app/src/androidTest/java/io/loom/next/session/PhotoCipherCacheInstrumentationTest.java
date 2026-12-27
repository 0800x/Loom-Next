package io.loom.next.session;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.io.RandomAccessFile;
import java.util.Arrays;
import java.util.UUID;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class PhotoCipherCacheInstrumentationTest {
    @Test public void actualNoBackupAtomicCiphertextLruAndScope() throws Exception {
        File noBackup=InstrumentationRegistry.getInstrumentation().getTargetContext().getNoBackupFilesDir();
        File base=new File(noBackup,"photo-cache-test-"+UUID.randomUUID());assertTrue(base.mkdir());
        PhotoCipherCache first=new PhotoCipherCache(base,"node","account","device","identity");
        byte[] ciphertext=new byte[128];Arrays.fill(ciphertext,(byte)47);
        first.put("opaque",ciphertext,128);first.close();
        PhotoCipherCache second=new PhotoCipherCache(base,"node","account","device","identity");
        assertArrayEquals(ciphertext,second.get("opaque",128));
        for(int i=0;i<8;i++)second.put("row"+i,ciphertext,128);
        assertNull(second.get("opaque",128));
        File root=new File(base,"loom-photo-cache-v1");File[] entries=root.listFiles((dir,n)->n.endsWith(".sealed"));assertNotNull(entries);assertEquals(8,entries.length);
        for(File f:entries)try(RandomAccessFile bytes=new RandomAccessFile(f,"rw")){bytes.seek(bytes.length()-1);bytes.write(0);}
        assertNull(second.get("row7",128));
        PhotoCipherCache changed=new PhotoCipherCache(base,"other-node","account","device","identity");
        assertNull(changed.get("row6",128));try{second.put("old",ciphertext,128);fail();}catch(SecurityException expected){}
        changed.clear();assertEquals(0,root.list().length);assertTrue(root.delete());assertTrue(base.delete());
    }
}
