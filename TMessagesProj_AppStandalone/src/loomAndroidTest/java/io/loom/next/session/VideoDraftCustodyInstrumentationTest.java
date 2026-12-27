package io.loom.next.session;
import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import io.loom.next.auth.AccountIdentity;
import io.loom.next.auth.MediaCipher;
import io.loom.next.auth.VerifiedFileAttachment;
import io.loom.next.identity.DiscoveryVerifier;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.*;
import java.util.Arrays;
import java.util.UUID;
import static org.junit.Assert.*;
@RunWith(AndroidJUnit4.class)
public class VideoDraftCustodyInstrumentationTest {
 @Test public void actualKeystoreVideoDraftPersistsExactAuthenticatedMetadataAndBytes()throws Exception{
    String origin="https://node.example:8443",pin="node:If4x36FUomFia_hUBG_SJxt77UtqvkWqWId-9H-XIbk";
    DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(origin,origin,DiscoveryVerifier.PROTOCOL,pin,"11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=","aHYow2J8DVnDod9hS16oU6gc+4KXyn6vlyEUlao3bH9Zcf2IammCaUYluxg4vMgIQXoj+Tv0MUYQqjMM+4+9CA==");
    AccountApi.Session session=new AccountApi(n,pin).restoreSession(new JSONObject().put("username","alice").put("identityId",AccountIdentity.fromEntropy(new byte[32]).identityId).put("accountId","acc-video-test").put("deviceId","dev_"+UUID.randomUUID()).put("address","@alice:node.example:8443").put("accessToken","access-test").put("refreshToken","refresh-test"));
    Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();byte[] fixture;try(InputStream in=InstrumentationRegistry.getInstrumentation().getContext().getAssets().open("loom-video-e2e.mp4");ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] b=new byte[4096];int r;while((r=in.read(b))!=-1)out.write(b,0,r);fixture=out.toByteArray();}
    String id=UUID.randomUUID().toString();MediaDraftStore store=new MediaDraftStore(context,session);byte[] ciphertext=null;
    try(MediaCipher.Sealed sealed=MediaCipher.encrypt(fixture)){VideoPreparation.Info info=VideoPreparation.validate(fixture,128,96,5500);ciphertext=sealed.ciphertext();store.stageVideo(id,"conv-test","video.mp4","caption",fixture.length,ciphertext,sealed.exportVaultMetadata(),info.width,info.height,info.durationMillis);
        MediaDraftStore reopened=new MediaDraftStore(context,session);MediaDraftStore.Draft draft=reopened.drafts().get(0);assertTrue(draft.video);assertFalse(draft.photo||draft.voice||draft.music);assertEquals(info.width,draft.width);assertEquals(info.height,draft.height);assertEquals(info.durationMillis,draft.durationMillis);assertEquals(0,draft.waveform.length);byte[] restoredCipher=reopened.ciphertext(draft);
        try(MediaCipher.Sealed restored=MediaCipher.restoreFromVault(restoredCipher,draft.vaultAuthenticatedSeal())){String wire=VerifiedFileAttachment.encodeVideo(draft.caption,draft.name,origin+"/api/v1/attachments/att_"+"a".repeat(64),n.authority,restored,draft.width,draft.height,draft.durationMillis);reopened.uploaded(id,wire);try(VerifiedFileAttachment descriptor=VerifiedFileAttachment.parseMedia(new MediaDraftStore(context,session).drafts().get(0).content,n.authority)){byte[] opened=MediaCipher.decrypt(descriptor,restoredCipher);try{assertArrayEquals(fixture,opened);}finally{Arrays.fill(opened,(byte)0);}}}finally{Arrays.fill(restoredCipher,(byte)0);}
    }finally{Arrays.fill(fixture,(byte)0);if(ciphertext!=null)Arrays.fill(ciphertext,(byte)0);store.complete(id);}
 }
}
