package io.loom.next.session;
import android.content.Context;
import androidx.test.platform.app.InstrumentationRegistry;
import io.loom.next.auth.*;
import io.loom.next.identity.DiscoveryVerifier;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.io.File;
import java.util.*;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;
/** Diagnostic regression reproducer for current snapshot store. DO NOT use as
 * permanent test expecting data loss after owner fix. No real accounts/network. */
public final class TwoWriterStaleSnapshotDiagnostic {
    private static byte[] seed(int v){byte[] s=new byte[32];Arrays.fill(s,(byte)v);return s;}
    private static AccountApi.Session scope()throws Exception{
        String origin="https://node.example:8443",pin="node:If4x36FUomFia_hUBG_SJxt77UtqvkWqWId-9H-XIbk";
        DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(origin,origin,DiscoveryVerifier.PROTOCOL,pin,
            "11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=",
            "aHYow2J8DVnDod9hS16oU6gc+4KXyn6vlyEUlao3bH9Zcf2IammCaUYluxg4vMgIQXoj+Tv0MUYQqjMM+4+9CA==");
        return new AccountApi(n,pin).restoreSession(new JSONObject().put("username","alice").put("identityId",AccountIdentity.fromEntropy(seed(0)).identityId).put("accountId","acc-test").put("deviceId","dev_00000000-0000-0000-0000-000000000001").put("address","@alice:node.example:8443").put("accessToken","access-test").put("refreshToken","refresh-test"));
    }
    private static VerifiedDevice bundle(int root,int sign,int agree,String id)throws Exception{
        AccountIdentity key=AccountIdentity.fromEntropy(seed(root));DeviceBundle b=DeviceBundle.create(seed(root),seed(sign),seed(agree),id,"Test",1760000000000L);
        return VerifiedDevice.verify(new JSONObject(new String(b.wireBytes(),StandardCharsets.UTF_8)),key.identityId,key.publicKey);
    }
    @Test public void actualTwoStoresLoseQueueEvenWithSerialExecution()throws Exception{
        Context ctx=InstrumentationRegistry.getInstrumentation().getTargetContext();AccountApi.Session scope=scope();String ns="test-"+UUID.randomUUID().toString().replace("-","");
        KeystoreVault vault=new KeystoreVault(ctx,ns,"two-writer-diagnostic",4*1024*1024);
        try{
            EncryptedChatStore a=new EncryptedChatStore(vault,scope);String peer="@bob:node.example:8443",conversation="conv_00000000-0000-4000-8000-000000000001";AccountIdentity other=AccountIdentity.fromEntropy(seed(3));
            a.pin(peer,other.identityId,other.publicKey,scope.nodeId);a.conversation(conversation,peer,"Bob");
            EncryptedChatStore b=new EncryptedChatStore(vault,scope); // same persisted version
            VerifiedDevice own=bundle(0,1,2,scope.deviceId),recipient=bundle(3,4,5,"dev_00000000-0000-4000-8000-000000000002");
            String ct=DirectMessageCodec.encrypt(scope.address,own,seed(1),recipient.identityId,Arrays.asList(own,recipient),"durable queue must survive",null);
            a.queue(conversation,"client-owned",ct,DirectMessageCodec.inspect(ct).signature,"durable queue must survive","set",null,100L);
            assertEquals(1,new EncryptedChatStore(vault,scope).queued().size());
            // B still holds old snapshot X. Even though calls strictly serial,
            // its next durable cursor commit replaces A's newer snapshot X+1.
            b.stage("cursor-b",Collections.emptyList());
            EncryptedChatStore after=new EncryptedChatStore(vault,scope);assertEquals("cursor-b",after.cursor());assertEquals("Existing two-writer defect reproduced",0,after.queued().size());
            System.out.println("ACTUAL_STALE_SNAPSHOT_QUEUE_LOSS_REPRODUCED");
        }finally{KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);ks.deleteEntry("loom.next."+ns+".vault.v1");File[] fs=ctx.getNoBackupFilesDir().listFiles();if(fs!=null)for(File f:fs)if(f.getName().startsWith("loom-"+ns+"-v1.enc"))f.delete();}
    }
}
