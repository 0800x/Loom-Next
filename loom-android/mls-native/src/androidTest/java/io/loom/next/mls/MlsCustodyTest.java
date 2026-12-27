/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.mls;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;
import android.util.Base64;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.*;

/** Real Android SQLite/Keystore + original Rust JNI, never a production Node. Receipts in these
 * transaction tests are simulated trusted caller inputs, not evidence of Node compatibility. */
@RunWith(AndroidJUnit4.class)
public final class MlsCustodyTest {
    private Context getContext(){return InstrumentationRegistry.getInstrumentation().getTargetContext();}
    private static byte[] utf8(String s){return s.getBytes(StandardCharsets.UTF_8);}
    private MlsCustody.Scope scope(){String id=UUID.randomUUID().toString();return new MlsCustody.Scope("node:test", "account_"+id,"identity_"+id,"device_"+id);}
    private static JSONArray arr(byte[] b){JSONArray a=new JSONArray();for(byte v:b)a.put(v&255);return a;}
    private static JSONObject fields(String op,String group)throws Exception{JSONObject f=new JSONObject().put("operation",op);if(group!=null)f.put("group",arr(utf8(group)));return f;}
    private static String base64(JSONArray a)throws Exception{byte[] b=new byte[a.length()];for(int i=0;i<b.length;i++)b[i]=(byte)a.getInt(i);return Base64.encodeToString(b,Base64.NO_WRAP);}
    private static byte[] body(String id,MlsCustody.Candidate c,boolean commit)throws Exception{
        JSONObject r=c.result(),b=new JSONObject().put("operationId",id).put("epoch",r.getLong("epoch"));
        if(commit)b.put("commit",base64(r.getJSONArray("commit"))).put("welcomes",new JSONObject()).put("title","private-title").put("members",new JSONArray());else b.put("ciphertext",base64(r.getJSONArray("bytes")));
        return utf8(b.toString());
    }
    private interface Attempt{void run()throws Exception;}
    private static void refuses(Attempt a)throws Exception{try{a.run();fail("Expected custody rejection");}catch(IllegalStateException|IllegalArgumentException expected){}}
    private static String name(MlsCustody.Scope s)throws Exception{StringBuilder out=new StringBuilder();for(byte x:MessageDigest.getInstance("SHA-256").digest(utf8(s.nodeId+"\n"+s.accountId+"\n"+s.identityId+"\n"+s.deviceId)))out.append(String.format(Locale.ROOT,"%02x",x&255));return out.toString();}
    private void cleanup(MlsCustody.Scope s)throws Exception{KeyStore k=KeyStore.getInstance("AndroidKeyStore");k.load(null);k.deleteEntry("loom.next.mls.wrap.v1."+name(s));File root=new File(getContext().getNoBackupFilesDir(),"loom-mls-v1");File[] files=root.listFiles();if(files!=null)for(File f:files)if(f.getName().startsWith(name(s)))f.delete();}
    @Test public void testRestartExactOutboxAndMonotonicMembershipRollback()throws Exception{
        MlsCustody.Scope s=scope();String group="mls_test",id="op_1";byte[] first,messageTls=null;JSONObject pin;long checkpoint;
        try{
            try(MlsCustody m=MlsCustody.open(getContext(),s)){
                MlsCustody.Snapshot initial=m.snapshot();assertEquals(0,initial.version);assertEquals(0,initial.generation);
                MlsCustody.Candidate fresh=m.nativeCall(initial,fields("new",null));pin=fresh.result().getJSONObject("pin");m.save(initial,fresh);
                refuses(()->m.save(initial,fresh));refuses(()->{try(MlsCustody duplicate=MlsCustody.open(getContext(),s)){} });
                MlsCustody.Snapshot pre=m.snapshot();checkpoint=pre.generation;
                MlsCustody.Candidate create=m.nativeCall(pre,fields("create",group));MlsCustody.Candidate rotate=m.nativeCall(pre,create,fields("rotate",group));first=body(id,rotate,true);
                try(MlsCustody.Outbox item=new MlsCustody.Outbox(id,group,MlsCustody.Kind.CREATE,first,null)){m.stage(pre,rotate,item);}
                assertEquals(checkpoint+2,m.snapshot().generation);assertEquals(pre.version+1,m.snapshot().version);
            }
            // Simulate real previous schema: pending exact native state/outbox preserved during
            // migration. Version 1 had no server time and cannot invent it for old history.
            File versionOne=new File(new File(getContext().getNoBackupFilesDir(),"loom-mls-v1"),name(s)+".sqlite");
            try(SQLiteDatabase db=SQLiteDatabase.openDatabase(versionOne.getPath(),null,SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING,db1->{throw new IllegalStateException("unexpected corrupt DB");})){db.execSQL("DROP TABLE history_time");db.setVersion(1);}
            try(MlsCustody m=MlsCustody.open(getContext(),s)){
                MlsCustody.Snapshot staged=m.snapshot();try(MlsCustody.Outbox item=m.listOutbox().get(0)){
                    assertTrue(Arrays.equals(first,item.body()));refuses(()->m.rejectCommit(staged,item,500,"group_epoch_conflict"));
                    refuses(()->m.rejectCommit(staged,item,409,"group_operation_conflict"));assertEquals(staged.version,m.snapshot().version);
                    refuses(()->m.nativeCall(staged,fields("keyPackage",null)));
                    m.rejectCommit(staged,item,409,"key_package_claim_expired");
                }
                assertEquals(staged.version+1,m.snapshot().version);assertEquals(checkpoint,m.snapshot().generation);assertTrue(m.listOutbox().isEmpty());
                MlsCustody.Snapshot pre=m.snapshot();MlsCustody.Candidate create=m.nativeCall(pre,fields("create",group));MlsCustody.Candidate rotate=m.nativeCall(pre,create,fields("rotate",group));
                try(MlsCustody.Outbox item=new MlsCustody.Outbox("op_2",group,MlsCustody.Kind.CREATE,body("op_2",rotate,true),null)){
                    m.stage(pre,rotate,item);MlsCustody.Snapshot pending=m.snapshot();MlsCustody.Candidate accepted=m.nativeCall(pending,fields("acceptPending",group).put("pins",new JSONArray().put(pin)));
                    m.acknowledge(pending,item,accepted,utf8(new JSONObject().put("id",group).put("title","private-title").put("epoch",1).put("revision",1).put("sequence",1).put("members",new JSONArray()).toString()),1);
                }
                assertEquals(1,m.cursor(group));assertTrue(m.listOutbox().isEmpty());
                MlsCustody.Snapshot preSend=m.snapshot();MlsCustody.Candidate encrypted=m.nativeCall(preSend,fields("encrypt",group).put("bytes",arr(utf8("private-message-secret-abc"))));
                byte[] exact=body("op_3",encrypted,false);messageTls=Base64.decode(encrypted.result().getJSONArray("bytes").length()>0?base64(encrypted.result().getJSONArray("bytes")):"",Base64.NO_WRAP);
                try(MlsCustody.Outbox item=new MlsCustody.Outbox("op_3",group,MlsCustody.Kind.MESSAGE,exact,utf8("private-message-secret-abc"))){m.stage(preSend,encrypted,item);}
            }
            try(MlsCustody m=MlsCustody.open(getContext(),s)){
                MlsCustody.Snapshot pending=m.snapshot();try(MlsCustody.Outbox item=m.listOutbox().get(0)){
                    m.acknowledge(pending,item,null,null,2);assertEquals(pending.generation,m.snapshot().generation);assertEquals(1,m.cursor(group));assertEquals(0,m.history(group,0,10).get(0).serverCreatedAtMillis);
                }
                byte[] cat=m.catalogue(group);refuses(()->m.echo(m.snapshot(),group,2,"op_3",cat,new byte[]{1,2,3}));assertEquals(1,m.cursor(group));m.echo(m.snapshot(),group,2,"op_3",cat,messageTls,1735689600123L);assertEquals(1735689600123L,m.history(group,0,10).get(0).serverCreatedAtMillis);assertEquals(2,m.cursor(group));
                assertEquals("private-message-secret-abc",new String(m.history(group,0,10).get(0).payload,StandardCharsets.UTF_8));
                refuses(()->m.markRead(group,3));m.markRead(group,2);
            }
            File dir=new File(getContext().getNoBackupFilesDir(),"loom-mls-v1");for(File f:Objects.requireNonNull(dir.listFiles()))if(f.getName().startsWith(name(s))){try(FileInputStream in=new FileInputStream(f)){ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[4096];int n;while((n=in.read(b))!=-1)out.write(b,0,n);String contents=new String(out.toByteArray(),StandardCharsets.ISO_8859_1);assertFalse(contents.contains("private-message-secret-abc"));assertFalse(contents.contains("private-title"));}}
        }finally{cleanup(s);}
    }
    @Test public void testMissingKeyRefusesExistingStateAndOtherScopeIndependent()throws Exception{
        MlsCustody.Scope s=scope(),other=scope();try{
            try(MlsCustody m=MlsCustody.open(getContext(),s)){MlsCustody.Snapshot initial=m.snapshot();m.save(initial,m.nativeCall(initial,fields("new",null)));}
            KeyStore k=KeyStore.getInstance("AndroidKeyStore");k.load(null);k.deleteEntry("loom.next.mls.wrap.v1."+name(s));
            refuses(()->{try(MlsCustody ignored=MlsCustody.open(getContext(),s)){} });
            try(MlsCustody m=MlsCustody.open(getContext(),other)){assertEquals(0,m.snapshot().generation);}
        }finally{cleanup(s);cleanup(other);}
    }
    @Test public void testStaleScopeAndMissingOutboxFailClosed()throws Exception{
        MlsCustody.Scope s=scope();String group="mls_test";java.util.concurrent.atomic.AtomicBoolean current=new java.util.concurrent.atomic.AtomicBoolean(true);
        try{
            try(MlsCustody m=MlsCustody.open(getContext(),s,ignored->current.get())){
                MlsCustody.Snapshot initial=m.snapshot();MlsCustody.Candidate fresh=m.nativeCall(initial,fields("new",null));current.set(false);refuses(()->m.save(initial,fresh));current.set(true);assertEquals(0,m.snapshot().version);m.save(initial,fresh);
                MlsCustody.Snapshot before=m.snapshot();MlsCustody.Candidate create=m.nativeCall(before,fields("create",group));MlsCustody.Candidate rotate=m.nativeCall(before,create,fields("rotate",group));
                JSONObject tampered=new JSONObject(new String(body("op_1",rotate,true),StandardCharsets.UTF_8)).put("commit","YQ==");
                try(MlsCustody.Outbox item=new MlsCustody.Outbox("op_1",group,MlsCustody.Kind.CREATE,utf8(tampered.toString()),null)){refuses(()->m.stage(before,rotate,item));}
                assertEquals(before.version,m.snapshot().version);assertTrue(m.listOutbox().isEmpty());
                try(MlsCustody.Outbox item=new MlsCustody.Outbox("op_1",group,MlsCustody.Kind.CREATE,body("op_1",rotate,true),null)){m.stage(before,rotate,item);}
            }
            // Corrupt local durable outbox independently of native state. Never recreate/reinitialize.
            File dbFile=new File(new File(getContext().getNoBackupFilesDir(),"loom-mls-v1"),name(s)+".sqlite");
            try(SQLiteDatabase db=SQLiteDatabase.openDatabase(dbFile.getPath(),null,SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING,db1->{throw new IllegalStateException("unexpected corrupt DB");})){db.execSQL("DELETE FROM outbox");}
            try{try(MlsCustody rejected=MlsCustody.open(getContext(),s)){}fail("Lost outbox was accepted");}catch(java.security.GeneralSecurityException|IllegalStateException expected){}
        }finally{cleanup(s);}
    }

}
