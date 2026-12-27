package io.loom.next.session;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import io.loom.next.auth.AccountIdentity;
import io.loom.next.auth.MediaCipher;
import io.loom.next.auth.VerifiedFileAttachment;
import io.loom.next.identity.DiscoveryVerifier;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class MediaDraftStoreTest {
    private static AccountApi.Session session(String device,String account)throws Exception{
        String origin="https://node.example:8443",pin="node:If4x36FUomFia_hUBG_SJxt77UtqvkWqWId-9H-XIbk";
        DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(origin,origin,DiscoveryVerifier.PROTOCOL,pin,
            "11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=",
            "aHYow2J8DVnDod9hS16oU6gc+4KXyn6vlyEUlao3bH9Zcf2IammCaUYluxg4vMgIQXoj+Tv0MUYQqjMM+4+9CA==");
        return new AccountApi(n,pin).restoreSession(new JSONObject().put("username","alice")
            .put("identityId",AccountIdentity.fromEntropy(new byte[32]).identityId)
            .put("accountId",account).put("deviceId",device).put("address","@alice:node.example:8443")
            .put("accessToken","access-test").put("refreshToken","refresh-test"));
    }
    private static String hex(byte[] b){StringBuilder s=new StringBuilder();for(byte x:b)s.append(String.format(Locale.ROOT,"%02x",x&255));return s.toString();}
    @Test public void actualKeystoreMediaDraftSurvivesReopenAndRejectsTamper()throws Exception{
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        String device="dev_"+UUID.randomUUID(),id=UUID.randomUUID().toString();
        AccountApi.Session session=session(device,"acc-media");
        byte[] clear=new byte[]{98,105,110,97,114,121,0,1,2,-1};
        byte[] encrypted=null;
        try(MediaCipher.Sealed sealed=MediaCipher.encrypt(clear)){
            encrypted=sealed.ciphertext();
            MediaDraftStore first=new MediaDraftStore(context,session);
            first.stage(id,"conv-test","file.bin","caption",clear.length,encrypted,sealed.exportVaultMetadata());
            MediaDraftStore reopened=new MediaDraftStore(context,session);
            MediaDraftStore.Draft draft=reopened.drafts().get(0);
            assertEquals(id,draft.id);assertEquals("conv-test",draft.conversation);assertEquals("file.bin",draft.name);
            assertNull(draft.content);assertFalse(draft.failed);assertArrayEquals(encrypted,reopened.ciphertext(draft));
            byte[] restoredCipher=reopened.ciphertext(draft);
            try(MediaCipher.Sealed restored=MediaCipher.restoreFromVault(restoredCipher,draft.vaultAuthenticatedSeal())){
                String url="https://node.example:8443/api/v1/attachments/att_"+new String(new char[64]).replace('\0','a');
                String wire=VerifiedFileAttachment.encode(draft.caption,draft.name,url,"node.example:8443",restored);
                reopened.uploaded(id,wire);
                MediaDraftStore second=new MediaDraftStore(context,session);
                assertEquals(wire,second.drafts().get(0).content);
                second.setFailed(id,true);assertTrue(new MediaDraftStore(context,session).drafts().get(0).failed);
                second.setFailed(id,false);assertFalse(new MediaDraftStore(context,session).drafts().get(0).failed);
                try{new MediaDraftStore(context,session(device,"acc-other")).drafts();fail("Cross-account draft accepted");}catch(SecurityException expected){}
                String suffix=hex(MessageDigest.getInstance("SHA-256").digest(device.getBytes(StandardCharsets.UTF_8))).substring(0,32);
                File f=new File(new File(context.getNoBackupFilesDir(),"loom-media-"+suffix),id+".sealed");
                byte[] bad=encrypted.clone();bad[0]^=1;try(FileOutputStream out=new FileOutputStream(f)){out.write(bad);}Arrays.fill(bad,(byte)0);
                try{second.ciphertext(second.drafts().get(0));fail("Tampered encrypted staged file accepted");}catch(SecurityException expected){}
                second.complete(id);assertTrue(second.drafts().isEmpty());assertFalse(f.exists());
            }finally{Arrays.fill(restoredCipher,(byte)0);}
        }finally{Arrays.fill(clear,(byte)0);if(encrypted!=null)Arrays.fill(encrypted,(byte)0);}
    }

    @Test public void failedDraftDiscardAndBindingAreDeviceScoped()throws Exception{
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        String device="dev_"+UUID.randomUUID(),id=UUID.randomUUID().toString();
        AccountApi.Session own=session(device,"acc-media-discard");
        LoomFileTransfers.Binding binding=new LoomFileTransfers.Binding(own);
        binding.require(own);
        try{binding.require(session(device,"acc-different"));fail("Old transfer accepted another account");}catch(SecurityException expected){}
        byte[] clear=new byte[]{4,1,7,9},encrypted=null;
        try(MediaCipher.Sealed sealed=MediaCipher.encrypt(clear)){
            encrypted=sealed.ciphertext();
            MediaDraftStore store=new MediaDraftStore(context,own);
            store.stage(id,"conv-test","file.bin","",clear.length,encrypted,sealed.exportVaultMetadata());
            try{store.discardFailed(id);fail("Active draft silently discarded");}catch(SecurityException expected){}
            String suffix=hex(MessageDigest.getInstance("SHA-256").digest(device.getBytes(StandardCharsets.UTF_8))).substring(0,32);
            File dir=new File(context.getNoBackupFilesDir(),"loom-media-"+suffix);
            File orphan=new File(dir,UUID.randomUUID()+".sealed.new");
            try(FileOutputStream out=new FileOutputStream(orphan)){out.write(encrypted);}
            store.cleanOrphans();assertFalse(orphan.exists());assertEquals(1,store.drafts().size());
            store.setFailed(id,true);store.discardFailed(id);
            assertTrue(new MediaDraftStore(context,own).drafts().isEmpty());
            assertFalse(new File(dir,id+".sealed").exists());
        }finally{Arrays.fill(clear,(byte)0);if(encrypted!=null)Arrays.fill(encrypted,(byte)0);}
    }
}
