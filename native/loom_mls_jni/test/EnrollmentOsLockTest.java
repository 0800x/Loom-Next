/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;
import android.content.Context;
import androidx.test.platform.app.InstrumentationRegistry;
import io.loom.next.identity.DiscoveryVerifier;
import org.json.JSONObject;
import org.junit.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import static org.junit.Assert.*;

/** Host only: child OS process attempts POSIX record lock independently. Closing an overlapping
 * FileChannel in the same process can release process locks on some systems, so do not do that. */
public class EnrollmentOsLockTest {
    private static int attempt(File path)throws Exception{
        Process p=new ProcessBuilder("python3","-c","import fcntl,sys; f=open(sys.argv[1],'r+b');\ntry: fcntl.lockf(f,fcntl.LOCK_EX|fcntl.LOCK_NB)\nexcept BlockingIOError: sys.exit(42)\nsys.exit(0)",path.getPath()).redirectErrorStream(true).start();assertTrue(p.waitFor(5,java.util.concurrent.TimeUnit.SECONDS));return p.exitValue();
    }
    @Test public void actualCrossProcessLockSurvivesDowngradeAndReleasesOnClose()throws Exception{
        Context c=InstrumentationRegistry.getInstrumentation().getTargetContext();KeystoreVault vault=new KeystoreVault(c,"test-"+UUID.randomUUID().toString().replace("-",""),"os-gate-test",64*1024);EnrollmentMutationBarrier gate=EnrollmentMutationBarrier.forVault(vault);
        String origin="https://node.example:8443",pin="node:If4x36FUomFia_hUBG_SJxt77UtqvkWqWId-9H-XIbk";DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(origin,origin,DiscoveryVerifier.PROTOCOL,pin,"11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=","aHYow2J8DVnDod9hS16oU6gc+4KXyn6vlyEUlao3bH9Zcf2IammCaUYluxg4vMgIQXoj+Tv0MUYQqjMM+4+9CA==");
        AccountApi a=new AccountApi(n,pin);AccountApi.Session s=a.restoreSession(new JSONObject().put("username","alice").put("identityId","chn:example").put("accountId","account-example").put("deviceId","dev_00000000-0000-0000-0000-000000000001").put("address","@alice:node.example:8443").put("accessToken","token").put("refreshToken","refresh").put("accessTokenExpiresInSeconds",300));
        EnrollmentMutationBarrier.Binding binding=new EnrollmentMutationBarrier.Binding(origin,s);
        try(EnrollmentMutationBarrier.Mutation m=gate.mutate()){assertEquals(42,attempt(vault.enrollmentLockFile()));try(EnrollmentMutationBarrier.Lease lease=m.downgrade(binding)){assertTrue(lease.isCurrent(binding));assertEquals(42,attempt(vault.enrollmentLockFile()));}}
        assertEquals(0,attempt(vault.enrollmentLockFile()));
    }
}
