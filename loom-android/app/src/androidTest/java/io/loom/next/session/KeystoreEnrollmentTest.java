package io.loom.next.session;

import android.content.Context;
import android.util.Base64;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import io.loom.next.auth.AccountIdentity;
import io.loom.next.identity.DiscoveryVerifier;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class KeystoreEnrollmentTest {
    private static Context context(){return InstrumentationRegistry.getInstrumentation().getTargetContext();}
    private static String namespace(){return "test-"+UUID.randomUUID().toString().replace("-","");}
    @Test public void actualAndroidKeystoreRoundTripAndTamper()throws Exception{
        String ns=namespace();KeystoreVault a=new KeystoreVault(context(),ns,"test-binding",1024);
        byte[] first="test-private-sentinel".getBytes(StandardCharsets.UTF_8);
        assertNull(a.load());a.save(first);
        assertArrayEquals(first,new KeystoreVault(context(),ns,"test-binding",1024).load());
        byte[] replacement="replacement".getBytes(StandardCharsets.UTF_8);a.save(replacement);
        assertArrayEquals(replacement,a.load());
        File f=new File(context().getNoBackupFilesDir(),"loom-"+ns+"-v1.enc");
        try(RandomAccessFile r=new RandomAccessFile(f,"rw")){
            assertTrue(r.length()>replacement.length);
            long last=r.length()-1;r.seek(last);int b=r.read();r.seek(last);r.write(b^1);
        }
        try{a.load();fail("Tampered vault accepted");}catch(java.security.GeneralSecurityException expected){}
    }

    private static final String ORIGIN="https://node.example:8443";
    private static final String KEY="11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=";
    private static final String PIN="node:If4x36FUomFia_hUBG_SJxt77UtqvkWqWId-9H-XIbk";
    private static final String SIG="aHYow2J8DVnDod9hS16oU6gc+4KXyn6vlyEUlao3bH9Zcf2IammCaUYluxg4vMgIQXoj+Tv0MUYQqjMM+4+9CA==";
    private static AccountApi.Response challenge(byte[] body)throws Exception{
        String nonce=new JSONObject(new String(body,StandardCharsets.UTF_8)).getString("challenge");
        String hex="9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60";
        byte[] seed=new byte[32];for(int i=0;i<32;i++)seed[i]=(byte)Integer.parseInt(hex.substring(i*2,i*2+2),16);
        byte[] sig=AccountIdentity.sign(seed,("loom-node-challenge-v1\n"+nonce).getBytes(StandardCharsets.UTF_8));
        return new AccountApi.Response(200,new JSONObject().put("nodeId",PIN).put("challenge",nonce).put("signature",Base64.encodeToString(sig,Base64.NO_WRAP)));
    }
    private static JSONObject response(String access,String refresh)throws org.json.JSONException{
        return new JSONObject().put("accountId","account-example").put("deviceId","dev_00000000-0000-0000-0000-000000000001").put("address","@alice:node.example:8443")
            .put("accessToken",access).put("refreshToken",refresh).put("accessTokenExpiresInSeconds",300);
    }
    @Test public void sameDeviceResumesAfterLostPublicationThenPersistsRefresh()throws Exception{
        String ns=namespace();
        KeystoreVault vault=new KeystoreVault(context(),ns,"enrollment-test",64*1024);
        DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(ORIGIN,ORIGIN,DiscoveryVerifier.PROTOCOL,PIN,KEY,SIG);
        int[] registrations={0}, publications={0}, refreshes={0};byte[][] bundleBody={null};
        String[] nonce={null};
        AccountApi api=new AccountApi(n,PIN,(method,uri,body,h,created)->{
            String path=uri.getPath();
            if(path.endsWith("/challenge")){try{return challenge(body);}catch(Exception e){throw new IOException(e);}}
            if(path.endsWith("/register")){registrations[0]++;return new AccountApi.Response(201,response("access-first","refresh-first"));}
            if(path.endsWith("/key-bundle")){
                publications[0]++;assertNotNull(h.get("X-Loom-Request-Signature"));
                if(publications[0]==1){bundleBody[0]=body.clone();nonce[0]=h.get("X-Loom-Request-Nonce");throw new IOException("lost acknowledgement after publication");}
                assertArrayEquals("Same signed bundle must be republished",bundleBody[0],body);assertNotEquals(nonce[0],h.get("X-Loom-Request-Nonce"));
                return new AccountApi.Response(200,new JSONObject());
            }
            if(path.endsWith("/refresh")){
                refreshes[0]++;assertEquals("refresh-first",new JSONObject(new String(body,StandardCharsets.UTF_8)).getString("refreshToken"));
                return new AccountApi.Response(200,response("access-second","refresh-second"));
            }
            throw new IOException("Unexpected operation");
        });
        AccountEnrollment initial=new AccountEnrollment(vault,api);
        List<String> words=initial.prepareRegistration("alice");
        StringBuilder phrase=new StringBuilder();for(String word:words){if(phrase.length()>0)phrase.append(' ');phrase.append(word);}
        char[] wrong="correct-password".toCharArray();
        try{initial.register("alice","Alice",wrong,"Android","bad phrase");fail("Recovery was not checked");}catch(IllegalArgumentException expected){}
        assertEquals(0,registrations[0]);assertEquals(AccountEnrollment.State.PREPARED,initial.state());for(char c:wrong)assertEquals('\0',c);
        char[] password="correct-password".toCharArray();
        try{initial.register("alice","Alice",password,"Android",phrase.toString());fail("Expected lost response");}catch(IOException expected){}
        assertEquals(AccountEnrollment.State.DEVICE_KEYS_SAVED,initial.state());assertEquals(1,registrations[0]);
        for(char c:password)assertEquals('\0',c);
        AccountEnrollment reopened=new AccountEnrollment(new KeystoreVault(context(),ns,"enrollment-test",64*1024),api);
        assertEquals(AccountEnrollment.State.ENROLLED,reopened.resumePublication().state);
        assertEquals(2,publications[0]);assertEquals(1,registrations[0]);
        // Simulate expiry of only the locally recorded access token, keeping the real
        // Keystore encrypted envelope and all identity/device material unchanged.
        byte[] bytes=vault.load();JSONObject persisted=new JSONObject(new String(bytes,StandardCharsets.UTF_8));Arrays.fill(bytes,(byte)0);
        persisted.put("accessExpiresAt",0L);vault.save(persisted.toString().getBytes(StandardCharsets.UTF_8));
        assertEquals("access-second",reopened.session().accessToken);
        AccountEnrollment afterRestart=new AccountEnrollment(new KeystoreVault(context(),ns,"enrollment-test",64*1024),api);
        assertEquals("refresh-second",afterRestart.session().refreshToken);assertEquals(1,refreshes[0]);
        try(AccountEnrollment.DeviceContext device=afterRestart.openDeviceContext()){assertEquals(afterRestart.session().deviceId,device.local.deviceId);}
    }

    private static String phrase(byte[] entropy){
        StringBuilder p=new StringBuilder();for(String w:io.loom.next.auth.RecoveryPhrase.encode(entropy)){if(p.length()>0)p.append(' ');p.append(w);}return p.toString();
    }
    @Test public void incorrectUnconfirmedRestoreCanBeCorrectedWithoutReplacingConfirmedIdentity()throws Exception{
        KeystoreVault vault=new KeystoreVault(context(),namespace(),"restore-test",64*1024);
        DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(ORIGIN,ORIGIN,DiscoveryVerifier.PROTOCOL,PIN,KEY,SIG);
        byte[] correct=new byte[32],wrong=new byte[32];wrong[0]=1;
        String id=AccountIdentity.fromEntropy(correct).identityId;
        AccountApi api=new AccountApi(n,PIN,(method,uri,body,h,created)->{
            if(uri.getPath().endsWith("/challenge")){try{return challenge(body);}catch(Exception e){throw new IOException(e);}}
            if(uri.getPath().endsWith("/login"))return new AccountApi.Response(200,response("access","refresh").put("identityId",id));
            if(uri.getPath().endsWith("/key-bundle"))return new AccountApi.Response(200,new JSONObject());
            throw new IOException("Unexpected operation");
        });
        AccountEnrollment enrollment=new AccountEnrollment(vault,api);
        try{enrollment.login("alice","correct-password".toCharArray(),"Android",phrase(wrong));fail("Incorrect recovery accepted");}
        catch(SecurityException expected){}
        assertEquals(AccountEnrollment.State.RESTORE_PREPARED,enrollment.state());
        assertEquals(AccountEnrollment.State.ENROLLED,enrollment.login("alice","correct-password".toCharArray(),"Android",phrase(correct)).state);
        assertEquals(id,enrollment.session().identityId);
        try{enrollment.login("alice","correct-password".toCharArray(),"Android",phrase(wrong));fail("Confirmed identity overwritten");}
        catch(IllegalStateException expected){}
    }

    @Test public void definitiveRegistrationRejectionPreservesIdentityAndExplicitDeviceRecovery()throws Exception{
        KeystoreVault vault=new KeystoreVault(context(),namespace(),"definite-rejection-test",64*1024);
        DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(ORIGIN,ORIGIN,DiscoveryVerifier.PROTOCOL,PIN,KEY,SIG);
        int[] registrations={0};String[] identity={null};
        AccountApi api=new AccountApi(n,PIN,(method,uri,body,h,created)->{
            if(uri.getPath().endsWith("/challenge")){try{return challenge(body);}catch(Exception e){throw new IOException(e);}}
            if(uri.getPath().endsWith("/register")){
                registrations[0]++;
                String incoming=new JSONObject(new String(body,StandardCharsets.UTF_8)).getJSONObject("identity").getString("identityId");
                if(registrations[0]==1){identity[0]=incoming;return new AccountApi.Response(409,new JSONObject().put("error","username_taken"));}
                assertEquals(identity[0],incoming);return new AccountApi.Response(201,response("access","refresh"));
            }
            if(uri.getPath().endsWith("/login"))return new AccountApi.Response(200,response("access2","refresh2").put("identityId",identity[0]));
            if(uri.getPath().endsWith("/key-bundle"))return new AccountApi.Response(200,new JSONObject());
            throw new IOException("Unexpected operation");
        });
        AccountEnrollment enrollment=new AccountEnrollment(vault,api);
        List<String> first=enrollment.prepareRegistration("taken-user");
        StringBuilder p=new StringBuilder();for(String w:first){if(p.length()>0)p.append(' ');p.append(w);}
        try{enrollment.register("taken-user","Alice","correct-password".toCharArray(),"Android",p.toString());fail("Expected rejection");}
        catch(AccountApi.HttpError expected){assertTrue(expected.definitePreRegistrationRejection());}
        assertEquals(AccountEnrollment.State.PREPARED_RESELECT,enrollment.state());
        assertEquals(first,enrollment.prepareRegistration("alice"));
        assertEquals(AccountEnrollment.State.ENROLLED,enrollment.register("alice","Alice","correct-password".toCharArray(),"Android",p.toString()).state);
        enrollment.prepareDeviceRecovery();assertEquals(AccountEnrollment.State.RECOVERY_REQUIRED,enrollment.state());
        try{enrollment.session();fail("Old session retained");}catch(IllegalStateException expected){}
        assertEquals(AccountEnrollment.State.ENROLLED,enrollment.login("alice","correct-password".toCharArray(),"Android",p.toString()).state);
        assertEquals(identity[0],enrollment.session().identityId);
    }

    @Test public void deferredBackupRetainsExactIdentityAcrossRestartAndCanBeConfirmedLater()throws Exception{
        String ns=namespace();KeystoreVault vault=new KeystoreVault(context(),ns,"deferred-enrollment-test",64*1024);
        DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(ORIGIN,ORIGIN,DiscoveryVerifier.PROTOCOL,PIN,KEY,SIG);
        String[] identity={null};int[] requests={0};byte[][] bundleBody={null};
        AccountApi api=new AccountApi(n,PIN,(method,uri,body,h,created)->{
            if(uri.getPath().endsWith("/challenge")){try{return challenge(body);}catch(Exception e){throw new IOException(e);}}
            JSONObject wire=new JSONObject(new String(body,StandardCharsets.UTF_8));
            assertFalse(wire.has("recoveryPhrase"));assertFalse(wire.has("identityEntropy"));
            if(uri.getPath().endsWith("/register")){
                requests[0]++;
                identity[0]=wire.getJSONObject("identity").getString("identityId");
                return new AccountApi.Response(201,response("a","r"));
            }
            if(uri.getPath().endsWith("/key-bundle")){
                assertNotNull(h.get("X-Loom-Request-Signature"));
                assertEquals(identity[0],wire.getString("identityId"));
                if(bundleBody[0]==null){bundleBody[0]=body.clone();throw new IOException("lost publication receipt");}
                assertArrayEquals(bundleBody[0],body);return new AccountApi.Response(200,new JSONObject());
            }
            throw new IOException("Unexpected operation");
        });
        AccountEnrollment first=new AccountEnrollment(vault,api);
        first.prepareRegistrationIdentity("alice");
        assertEquals(AccountEnrollment.RecoveryBackup.NOT_CONFIRMED,first.backupState());
        char[] password="correct-password".toCharArray();
        try{first.registerDeferred("alice","Alice",password,"Android");fail("Expected lost response");}catch(IOException expected){}
        assertEquals(1,requests[0]);assertEquals(AccountEnrollment.State.DEVICE_KEYS_SAVED,first.state());
        assertEquals(AccountEnrollment.RecoveryBackup.DEFERRED,first.backupState());
        for(char c:password)assertEquals('\0',c);
        AccountEnrollment reopened=new AccountEnrollment(new KeystoreVault(context(),ns,"deferred-enrollment-test",64*1024),api);
        assertEquals(AccountEnrollment.State.ENROLLED,reopened.resumePublication().state);
        assertEquals(AccountEnrollment.RecoveryBackup.DEFERRED,reopened.backupState());
        String actualPhrase=android.text.TextUtils.join(" ",reopened.recoveryWords());
        byte[] actual=io.loom.next.auth.RecoveryPhrase.decode(actualPhrase);
        try{assertEquals(identity[0],AccountIdentity.fromEntropy(actual).identityId);}
        finally{Arrays.fill(actual,(byte)0);}
        byte[] wrong=new byte[32];wrong[0]=1;
        try{reopened.confirmRecoveryBackup(phrase(wrong));fail("Accepted unrelated identity");}catch(SecurityException expected){}
        assertEquals(AccountEnrollment.RecoveryBackup.DEFERRED,reopened.backupState());
        reopened.confirmRecoveryBackup(actualPhrase);
        AccountEnrollment finalRestart=new AccountEnrollment(new KeystoreVault(context(),ns,"deferred-enrollment-test",64*1024),api);
        assertEquals(AccountEnrollment.RecoveryBackup.CONFIRMED,finalRestart.backupState());
        assertEquals(actualPhrase,android.text.TextUtils.join(" ",finalRestart.recoveryWords()));
        assertEquals(identity[0],finalRestart.session().identityId);
        byte[] record=vault.load();
        try{assertFalse(new String(record,StandardCharsets.UTF_8).contains(actualPhrase));assertFalse(new String(record,StandardCharsets.UTF_8).contains("correct-password"));}
        finally{Arrays.fill(record,(byte)0);}
        byte[] disk;try(RandomAccessFile f=new RandomAccessFile(new File(context().getNoBackupFilesDir(),"loom-"+ns+"-v1.enc"),"r")){disk=new byte[(int)f.length()];f.readFully(disk);}
        assertFalse(new String(disk,StandardCharsets.UTF_8).contains("identityEntropy"));
    }
    @Test public void deferredPendingApprovalAndLocalLoginNeverRequirePhraseOrReplaceIdentity()throws Exception{
        String ns=namespace();KeystoreVault vault=new KeystoreVault(context(),ns,"deferred-pending-test",64*1024);
        DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(ORIGIN,ORIGIN,DiscoveryVerifier.PROTOCOL,PIN,KEY,SIG);
        int[] registrations={0},logins={0};boolean[] approved={false},wrongIdentity={false};String[] identity={null};
        String requestId="reg_00000000-0000-0000-0000-000000000001";
        AccountApi api=new AccountApi(n,PIN,(method,uri,body,h,created)->{
            String path=uri.getPath();
            if(path.endsWith("/challenge")){try{return challenge(body);}catch(Exception e){throw new IOException(e);}}
            if(path.endsWith("/register")){
                registrations[0]++;
                identity[0]=new JSONObject(new String(body,StandardCharsets.UTF_8)).getJSONObject("identity").getString("identityId");
                return new AccountApi.Response(202,new JSONObject().put("requestId",requestId).put("status","pending").put("username","alice"));
            }
            if(path.endsWith("/"+requestId)){
                JSONObject reply=new JSONObject().put("requestId",requestId).put("status",approved[0]?"approved":"pending").put("username","alice");
                if(approved[0])reply.put("address","@alice:node.example:8443");
                return new AccountApi.Response(200,reply);
            }
            if(path.endsWith("/login")){
                logins[0]++;
                return new AccountApi.Response(200,response("a","r").put("identityId",wrongIdentity[0]?"chn:wrong":identity[0]));
            }
            if(path.endsWith("/key-bundle")){
                assertEquals(identity[0],new JSONObject(new String(body,StandardCharsets.UTF_8)).getString("identityId"));
                return new AccountApi.Response(200,new JSONObject());
            }
            throw new IOException("Unexpected operation");
        });
        AccountEnrollment first=new AccountEnrollment(vault,api);
        assertFalse(first.canUseSavedIdentity("alice"));
        try{first.loginWithSavedIdentity("alice","correct-password".toCharArray(),"Android");fail("No local identity available");}catch(SecurityException expected){}
        first.prepareRegistrationIdentity("alice");
        assertEquals(AccountEnrollment.State.PENDING_APPROVAL,first.registerDeferred("alice","Alice","correct-password".toCharArray(),"Android").state);
        AccountEnrollment restarted=new AccountEnrollment(new KeystoreVault(context(),ns,"deferred-pending-test",64*1024),api);
        assertTrue(restarted.canUseSavedIdentity("alice"));assertFalse(restarted.canUseSavedIdentity("other"));
        try{restarted.loginWithSavedIdentity("alice","correct-password".toCharArray(),"Android");fail("Approval bypass");}catch(IllegalStateException expected){}
        assertEquals(0,logins[0]);approved[0]=true;wrongIdentity[0]=true;
        try{restarted.loginWithSavedIdentity("alice","correct-password".toCharArray(),"Android");fail("Server identity mismatch accepted");}catch(SecurityException expected){}
        assertEquals(AccountEnrollment.State.APPROVED,restarted.state());wrongIdentity[0]=false;
        assertEquals(AccountEnrollment.State.ENROLLED,restarted.loginWithSavedIdentity("alice","correct-password".toCharArray(),"Android").state);
        assertEquals(AccountEnrollment.RecoveryBackup.DEFERRED,restarted.backupState());
        assertEquals(identity[0],restarted.session().identityId);
        assertEquals(1,registrations[0]);assertEquals(2,logins[0]);
        restarted.prepareDeviceRecovery();
        assertTrue(restarted.canUseSavedIdentity("alice"));
        assertEquals(AccountEnrollment.State.ENROLLED,restarted.loginWithSavedIdentity("alice","correct-password".toCharArray(),"Android").state);
        assertEquals(identity[0],restarted.session().identityId);
        assertEquals(AccountEnrollment.RecoveryBackup.DEFERRED,restarted.backupState());
    }
    /** Real AccountEnrollment credential state and actual OS lock; transport below is an explicit
     * deterministic signed Node fixture. Group worker real server test separately exercises revoke. */
    @Test public void groupLeaseBlocksOtherControllerRecoveryAndNodeSelection()throws Exception{
        String ns=namespace();KeystoreVault vault=new KeystoreVault(context(),ns,"enrollment-gate-test",64*1024);
        DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(ORIGIN,ORIGIN,DiscoveryVerifier.PROTOCOL,PIN,KEY,SIG);
        AccountApi api=new AccountApi(n,PIN,(method,uri,body,h,created)->{
            String path=uri.getPath();if(path.endsWith("/challenge")){try{return challenge(body);}catch(Exception e){throw new IOException(e);}}
            if(path.endsWith("/register"))return new AccountApi.Response(201,response("access-first","refresh-first"));
            if(path.endsWith("/key-bundle"))return new AccountApi.Response(200,new JSONObject());throw new IOException("Unexpected fixture operation");
        });
        AccountEnrollment a=new AccountEnrollment(vault,api),b=new AccountEnrollment(new KeystoreVault(context(),ns,"enrollment-gate-test",64*1024),api);
        a.prepareRegistrationIdentity("alice");assertEquals(AccountEnrollment.State.ENROLLED,a.registerDeferred("alice","Alice","correct-password".toCharArray(),"test-device").state);
        java.util.concurrent.ExecutorService executor=java.util.concurrent.Executors.newSingleThreadExecutor();try{
            java.util.concurrent.Future<?> selected;java.util.concurrent.CountDownLatch started=new java.util.concurrent.CountDownLatch(1);java.util.concurrent.atomic.AtomicBoolean persisted=new java.util.concurrent.atomic.AtomicBoolean(false);
            AccountEnrollment.GroupDeviceContext lease=a.openGroupDeviceContext();try{
                assertTrue(lease.current());assertEquals(lease.device.session.deviceId,b.session().deviceId); // fresh read, no upgrade
                assertThrows(IllegalStateException.class,()->a.prepareDeviceRecovery());char[] password="correct-password".toCharArray();assertThrows(IllegalStateException.class,()->a.loginWithSavedIdentity("alice",password,"test-device"));assertEquals('\0',password[0]);
                selected=executor.submit(()->{started.countDown();b.selectNode(()->persisted.set(true));return null;});assertTrue(started.await(1,java.util.concurrent.TimeUnit.SECONDS));assertThrows(java.util.concurrent.TimeoutException.class,()->selected.get(200,java.util.concurrent.TimeUnit.MILLISECONDS));assertFalse(persisted.get());assertTrue(lease.current());
            }finally{lease.close();}selected.get(5,java.util.concurrent.TimeUnit.SECONDS);assertTrue(persisted.get());assertFalse(lease.current());
            java.util.concurrent.CountDownLatch recoveryStarted=new java.util.concurrent.CountDownLatch(1);java.util.concurrent.Future<?> recovered;AccountEnrollment.GroupDeviceContext second=a.openGroupDeviceContext();try{
                recovered=executor.submit(()->{recoveryStarted.countDown();b.prepareDeviceRecovery();return null;});assertTrue(recoveryStarted.await(1,java.util.concurrent.TimeUnit.SECONDS));assertThrows(java.util.concurrent.TimeoutException.class,()->recovered.get(200,java.util.concurrent.TimeUnit.MILLISECONDS));assertEquals(AccountEnrollment.State.ENROLLED,a.state());assertTrue(second.current());
            }finally{second.close();}recovered.get(5,java.util.concurrent.TimeUnit.SECONDS);assertEquals(AccountEnrollment.State.RECOVERY_REQUIRED,a.state());assertThrows(IllegalStateException.class,()->a.openGroupDeviceContext());
        }finally{executor.shutdownNow();}
    }
    @Test public void expiringTokenRefreshCannotUpgradeLiveGroupLeaseAndPendingRevokeBlocksReopen()throws Exception{
        String ns=namespace();KeystoreVault vault=new KeystoreVault(context(),ns,"enrollment-expiry-test",64*1024);DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(ORIGIN,ORIGIN,DiscoveryVerifier.PROTOCOL,PIN,KEY,SIG);
        java.util.concurrent.atomic.AtomicInteger rotations=new java.util.concurrent.atomic.AtomicInteger();AccountApi api=new AccountApi(n,PIN,(method,uri,body,h,created)->{
            String path=uri.getPath();if(path.endsWith("/challenge")){try{return challenge(body);}catch(Exception e){throw new IOException(e);}}
            if(path.endsWith("/register"))return new AccountApi.Response(201,response("access-first","refresh-first"));if(path.endsWith("/key-bundle"))return new AccountApi.Response(200,new JSONObject());
            if(path.endsWith("/refresh")){int count=rotations.incrementAndGet();return new AccountApi.Response(200,response("access-"+count,"refresh-"+count).put("accessTokenExpiresInSeconds",count==1?1:300));}throw new IOException("Unexpected fixture operation");
        });
        AccountEnrollment a=new AccountEnrollment(vault,api),b=new AccountEnrollment(new KeystoreVault(context(),ns,"enrollment-expiry-test",64*1024),api);a.prepareRegistrationIdentity("alice");a.registerDeferred("alice","Alice","correct-password".toCharArray(),"test-device");
        JSONObject record=new JSONObject(new String(vault.load(),StandardCharsets.UTF_8));record.put("accessExpiresAt",0);vault.save(record.toString().getBytes(StandardCharsets.UTF_8));
        java.util.concurrent.ExecutorService executor=java.util.concurrent.Executors.newSingleThreadExecutor();try{
            java.util.concurrent.Future<AccountApi.Session> refresh;AccountEnrollment.GroupDeviceContext lease=a.openGroupDeviceContext();try{assertEquals(1,rotations.get());assertTrue(lease.current());assertThrows(IllegalStateException.class,()->a.session());
                java.util.concurrent.CountDownLatch started=new java.util.concurrent.CountDownLatch(1);refresh=executor.submit(()->{started.countDown();return b.session();});assertTrue(started.await(1,java.util.concurrent.TimeUnit.SECONDS));assertThrows(java.util.concurrent.TimeoutException.class,()->refresh.get(200,java.util.concurrent.TimeUnit.MILLISECONDS));assertEquals(1,rotations.get());assertTrue(lease.current());
            }finally{lease.close();}assertEquals("access-2",refresh.get(5,java.util.concurrent.TimeUnit.SECONDS).accessToken);assertEquals(2,rotations.get());
            // Reconstruct the persisted durable state left by an interrupted authenticated revoke.
            // Actual successful revoke and same-gate server action are tested against real Node.
            JSONObject pending=new JSONObject(new String(vault.load(),StandardCharsets.UTF_8));pending.put("revocationPending",true);vault.save(pending.toString().getBytes(StandardCharsets.UTF_8));assertThrows(SecurityException.class,()->a.session());assertThrows(SecurityException.class,()->a.openDeviceContext());assertThrows(SecurityException.class,()->b.openGroupDeviceContext());
            assertTrue(a.presentationSelection().revocationPending);
            a.cleanupRevocationScope((node,account,device,identity)->{assertEquals(pending.optString("nodeId"),node);assertEquals(pending.optString("accountId"),account);assertEquals(pending.optString("deviceId"),device);assertEquals(pending.optString("identityId"),identity);});
            b.prepareDeviceRecovery();assertEquals(AccountEnrollment.State.RECOVERY_REQUIRED,a.state());assertFalse(new JSONObject(new String(vault.load(),StandardCharsets.UTF_8)).has("revocationPending"));
        }finally{executor.shutdownNow();}
    }

}
