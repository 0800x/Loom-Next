package io.loom.next.session;

import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.io.*;
import java.util.Arrays;
import static org.junit.Assert.*;

public class PhotoCipherCacheTest {
    @Rule public TemporaryFolder tmp=new TemporaryFolder();
    private PhotoCipherCache open(String device)throws Exception{return new PhotoCipherCache(tmp.getRoot(),"node","account",device,"identity");}
    private File directory(){return new File(tmp.getRoot(),"loom-photo-cache-v1");}
    private static byte[] data(int n,int value){byte[] b=new byte[n];Arrays.fill(b,(byte)value);return b;}
    @Test public void leasesRestartAndScopeMismatch()throws Exception{
        byte[] cipher=data(80,42);PhotoCipherCache a=open("one");a.put("opaque",cipher,80);a.close();
        PhotoCipherCache b=open("one");assertArrayEquals(cipher,b.get("opaque",80));
        PhotoCipherCache c=open("one");try{b.put("stale",cipher,80);fail();}catch(SecurityException expected){}
        assertArrayEquals(cipher,c.get("opaque",80));PhotoCipherCache d=open("two");assertNull(d.get("opaque",80));
        try{c.clear();fail();}catch(SecurityException expected){}d.put("new",cipher,80);d.clear();
        try{d.put("stale",cipher,80);fail();}catch(SecurityException expected){}assertEquals(0,directory().list().length);
    }
    @Test public void countAndByteLru()throws Exception{
        try(PhotoCipherCache c=open("one")){
            byte[] tiny=data(29,7);for(int i=0;i<8;i++)c.put("m"+i,tiny,29);
            assertNotNull(c.get("m0",29));c.put("m8",tiny,29);assertNull(c.get("m1",29));assertNotNull(c.get("m0",29));
            c.clear();
        }
        try(PhotoCipherCache c=open("one")){
            byte[] big=data(8*1024*1024+28,3);for(int i=0;i<5;i++)c.put("b"+i,big,big.length);
            long bytes=0;int entries=0;for(File f:directory().listFiles()){bytes+=f.length();if(f.getName().endsWith(".sealed"))entries++;}
            assertTrue(bytes<=PhotoCipherCache.MAX_BYTES);assertEquals(3,entries);assertNull(c.get("b1",big.length));assertNotNull(c.get("b4",big.length));
        }
    }
    @Test public void corruptionLengthAndInterruptedWrite()throws Exception{
        byte[] cipher=data(80,11);PhotoCipherCache c=open("one");c.put("opaque",cipher,80);
        File only=directory().listFiles((dir,name)->name.endsWith(".sealed"))[0];
        try(RandomAccessFile f=new RandomAccessFile(only,"rw")){f.seek(f.length()-1);f.write(99);}
        assertNull(c.get("opaque",80));assertFalse(only.exists());c.put("opaque",cipher,80);assertNull(c.get("opaque",81));
        c.put("opaque",cipher,80);c.close();File orphan=new File(directory(),"write.tmp");try(FileOutputStream s=new FileOutputStream(orphan)){s.write(cipher);}
        try(PhotoCipherCache d=open("one")){assertFalse(orphan.exists());assertArrayEquals(cipher,d.get("opaque",80));d.remove("opaque");assertNull(d.get("opaque",80));}
    }
    @Test public void markerTamperInvalidatesAndClearStillWorks()throws Exception{
        PhotoCipherCache c=open("one");c.put("opaque",data(80,1),80);try(FileOutputStream s=new FileOutputStream(new File(directory(),"scope"))){s.write(0);}
        try{c.get("opaque",80);fail();}catch(SecurityException expected){}c.clear();assertEquals(0,directory().list().length);
    }
    @Test public void authorizedCleanupRetriesWithoutNewLeaseAndRefusesOtherScope()throws Exception{
        PhotoCipherCache old=open("one");old.put("opaque",data(80,9),80);old.close();
        assertThrows(SecurityException.class,()->PhotoCipherCache.clearAuthorized(tmp.getRoot(),"node","account","two","identity"));
        PhotoCipherCache same=open("one");assertArrayEquals(data(80,9),same.get("opaque",80));same.close();
        PhotoCipherCache.clearAuthorized(tmp.getRoot(),"node","account","one","identity");assertEquals(0,directory().list().length);
        PhotoCipherCache newer=open("two");newer.put("new",data(80,5),80);
        assertThrows(SecurityException.class,()->PhotoCipherCache.clearAuthorized(tmp.getRoot(),"node","account","one","identity"));
        assertNotNull(newer.get("new",80));newer.clear();
    }
}
