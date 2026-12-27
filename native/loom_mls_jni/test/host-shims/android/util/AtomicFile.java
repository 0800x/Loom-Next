/* HOST TEST ONLY: file-backed AtomicFile adapter, never included in an Android APK. SPDX-License-Identifier: GPL-3.0-only */
package android.util;
import java.io.*;
import java.nio.file.*;
public final class AtomicFile {
    private final File base,temp;
    public AtomicFile(File base){this.base=base;temp=new File(base.getPath()+".new");}
    public File getBaseFile(){return base;}
    public FileOutputStream startWrite()throws IOException{return new FileOutputStream(temp);}
    public FileInputStream openRead()throws FileNotFoundException{return new FileInputStream(base);}
    public void finishWrite(FileOutputStream stream){try{stream.getFD().sync();stream.close();Files.move(temp.toPath(),base.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}catch(IOException e){throw new IllegalStateException("Host AtomicFile commit failed",e);}}
    public void failWrite(FileOutputStream stream){try{stream.close();}catch(IOException ignored){}temp.delete();}
    public void delete(){base.delete();temp.delete();}
}
