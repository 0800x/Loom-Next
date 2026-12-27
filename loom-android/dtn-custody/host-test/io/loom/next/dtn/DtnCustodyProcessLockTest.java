/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.dtn;
import android.content.Context;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;
/** Host-only independent process verifies POSIX lock survives refused same-JVM duplicate open. */
public final class DtnCustodyProcessLockTest {
    private static int external(File path)throws Exception {
        Process p=new ProcessBuilder("python3","-c","import sys,fcntl; f=open(sys.argv[1],'r+b');\ntry: fcntl.lockf(f,fcntl.LOCK_EX|fcntl.LOCK_NB)\nexcept BlockingIOError: sys.exit(42)\nsys.exit(0)",path.getPath()).start();
        if(!p.waitFor(5,TimeUnit.SECONDS)){p.destroyForcibly();throw new AssertionError("Lock test peer did not exit");}
        return p.exitValue();
    }
    @Test public void actualIndependentProcessCannotAcquireWhileCustodyLeaseHeld()throws Exception {
        Context c=InstrumentationRegistry.getInstrumentation().getTargetContext();String id=UUID.randomUUID().toString();
        DtnCustody.Scope s=new DtnCustody.Scope("node:test","acc_"+id,"chn:"+id,"dev_"+id);
        String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((s.nodeId+"\n"+s.accountId+"\n"+s.identityId+"\n"+s.deviceId).getBytes(StandardCharsets.UTF_8)));
        File dir=new File(c.getNoBackupFilesDir(),"loom-dtn-custody-v1"),file=new File(dir,hash+".lock");
        try {
            try(DtnCustody held=DtnCustody.open(c,s,s::equals)) {
                assertEquals(42,external(file));
                assertThrows(IllegalStateException.class,()->{try(DtnCustody duplicate=DtnCustody.open(c,s,s::equals)) {}});
                assertEquals(42,external(file));
            }
            assertEquals(0,external(file));
        } finally {KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);ks.deleteEntry("loom.next.dtn.wrap.v1."+hash);File[] files=dir.listFiles();if(files!=null)for(File f:files)if(f.getName().startsWith(hash))f.delete();}
    }
}
