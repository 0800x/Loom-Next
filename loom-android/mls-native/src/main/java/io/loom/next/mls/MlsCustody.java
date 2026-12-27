/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.mls;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import org.json.*;
import java.io.*;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

/** Worker-owned durable MLS state. No recovery export; no fallback or reset. The caller must
 * verify current enrolled node/account/device, pinned credentials and authoritative Node receipts
 * before invoking mutations. Hold this exclusive lease across native + transport + transaction. */
public final class MlsCustody implements AutoCloseable {
    public static final int MAX_STATE=1024*1024, MAX_RECORD=512*1024, MAX_OUTBOX=16;
    private static final String[] REQUIRED_FIELDS={"operation","device","key","generation","state"};
    public static final class Scope {
        public final String nodeId,accountId,identityId,deviceId;
        public Scope(String node,String account,String identity,String device){
            nodeId=identity(node);accountId=identity(account);identityId=identity(identity);deviceId=identity(device);
        }
        private String binding(){return nodeId+"\n"+accountId+"\n"+identityId+"\n"+deviceId;}
        public boolean equals(Object other){return other instanceof Scope && binding().equals(((Scope)other).binding());}
        public int hashCode(){return binding().hashCode();}
    }
    public static final class Snapshot {
        public final long version,generation; private final byte[] state; private final MlsCustody owner;
        private Snapshot(MlsCustody o,long v,long g,byte[] s){owner=o;version=v;generation=g;state=s.clone();}
        public byte[] sealed(){return state.clone();}
    }
    public static final class Candidate {
        public final long generation; private final JSONObject result; private final byte[] state; private final Snapshot base; private final String operation,group;
        private Candidate(Snapshot b,long g,byte[] s,JSONObject r,String op,String grp){base=b;generation=g;state=s;result=r;operation=op;group=grp;}
        public JSONObject result()throws JSONException{return new JSONObject(result.toString());}
        public byte[] sealed(){return state.clone();}
    }
    public enum Kind { PACKAGE, CREATE, COMMIT, MESSAGE }
    public static final class Outbox implements AutoCloseable {
        public final String id,groupId,path; public final Kind kind;
        private final byte[] body, payload;
        public Outbox(String id,String group,Kind kind,byte[] body,byte[] localPayload){
            this.id=id(id);this.kind=Objects.requireNonNull(kind);this.groupId=kind==Kind.PACKAGE?"":id(group);
            if(kind==Kind.PACKAGE && group!=null&&!group.isEmpty())throw bad();
            this.path=kind==Kind.PACKAGE?"/api/v1/groups/key-packages":"/api/v1/groups/"+groupId+(kind==Kind.COMMIT?"/commits":kind==Kind.MESSAGE?"/messages":"");
            this.body=bounded(body,MAX_RECORD,false);this.payload=localPayload==null?null:bounded(localPayload,MAX_RECORD,false);
            if(kind!=Kind.MESSAGE && payload!=null)throw bad();
            JSONObject obj=json(this.body);String key=kind==Kind.PACKAGE?"id":"operationId";
            if(!this.id.equals(obj.optString(key)))throw bad();
        }
        public byte[] body(){return body.clone();}
        public byte[] localPayload(){return payload==null?null:payload.clone();}
        public void close(){Arrays.fill(body,(byte)0);if(payload!=null)Arrays.fill(payload,(byte)0);}
    }
    public static final class HistoryRow {
        public final long sequence,serverCreatedAtMillis; public final byte[] payload;
        private HistoryRow(long n,byte[] p,long serverTime){sequence=n;payload=p;serverCreatedAtMillis=serverTime;}
    }
    private final Scope scope; private final ScopeGuard guard; private final String alias;
    private final RandomAccessFile lockFile; private final FileLock lock; private final SQLiteDatabase db;
    private final Thread worker; private final SecretKey wrap; private final byte[] nativeKey; private boolean closed;
    private static IllegalArgumentException bad(){return new IllegalArgumentException("Invalid MLS custody data");}
    private static IllegalStateException fail(){return new IllegalStateException("MLS custody unavailable; do not reset this device");}
    private static String identity(String s){if(s==null||!s.matches("[A-Za-z0-9_:\\-]{1,256}"))throw bad();return s;}
    private static String id(String s){if(s==null||!s.matches("[A-Za-z0-9_-]{1,128}"))throw bad();return s;}
    private static String hex(byte[] b){StringBuilder s=new StringBuilder();for(byte n:b)s.append(String.format(Locale.ROOT,"%02x",n&255));return s.toString();}
    private static String hash(String s){try{return hex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw fail();}}
    private static byte[] bounded(byte[] b,int max,boolean empty){if(b==null||b.length>max||(!empty&&b.length==0))throw bad();return b.clone();}
    private static JSONObject json(byte[] b){try{return new JSONObject(new String(b,StandardCharsets.UTF_8));}catch(JSONException e){throw bad();}}
    private static JSONArray arr(byte[] b){JSONArray a=new JSONArray();for(byte v:b)a.put(v&255);return a;}
    private static byte[] bytes(JSONArray a,int max)throws JSONException{if(a.length()<1||a.length()>max)throw bad();byte[] b=new byte[a.length()];for(int i=0;i<b.length;i++){Object v=a.get(i);if(!(v instanceof Integer)||((Integer)v)<0||((Integer)v)>255)throw bad();b[i]=(byte)(int)(Integer)v;}return b;}
    /** Coordinator must supply a live, thread-safe enrollment scope check, paired with its
     * process-wide session mutation/revocation barrier. The guard cannot itself replace that barrier. */
    public interface ScopeGuard { boolean isCurrent(Scope scope); }
    public static MlsCustody open(Context context,Scope scope,ScopeGuard guard)throws Exception{return new MlsCustody(context.getApplicationContext(),scope,guard);}
    static MlsCustody open(Context context,Scope scope)throws Exception{return open(context,scope,ignored->true);} // package tests only
    private MlsCustody(Context context,Scope scope,ScopeGuard guard)throws Exception{
        this.scope=Objects.requireNonNull(scope);this.guard=Objects.requireNonNull(guard);if(!guard.isCurrent(scope))throw fail();worker=Thread.currentThread();
        String name=hash(scope.binding());alias="loom.next.mls.wrap.v1."+name;
        File dir=new File(context.getNoBackupFilesDir(),"loom-mls-v1");if(!dir.isDirectory()&&!dir.mkdirs())throw fail();
        lockFile=new RandomAccessFile(new File(dir,name+".lock"),"rw");FileLock acquired=null;SQLiteDatabase opened=null;byte[] secret=null;
        try{
            acquired=lockFile.getChannel().tryLock();if(acquired==null)throw fail();
            File file=new File(dir,name+".sqlite");boolean existed=file.exists();
            KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
            if(!existed && ks.containsAlias(alias))throw fail(); // DB lost: never reuse/recreate device state
            opened=SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.CREATE_IF_NECESSARY|SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING, corrupt->{throw fail();});
            db=opened;lock=acquired;
            db.execSQL("PRAGMA synchronous=FULL");try(Cursor c=db.rawQuery("PRAGMA busy_timeout=5000",null)){if(!c.moveToFirst()||c.getInt(0)!=5000)throw fail();}
            try(Cursor c=db.rawQuery("PRAGMA journal_mode",null)){if(!c.moveToFirst()||!"wal".equalsIgnoreCase(c.getString(0)))throw fail();}
            try(Cursor c=db.rawQuery("PRAGMA synchronous",null)){if(!c.moveToFirst()||c.getInt(0)!=2)throw fail();}
            int schema=db.getVersion();if(schema!=0&&schema!=1&&schema!=2)throw fail();
            if(schema==0){if(existed||ks.containsAlias(alias))throw fail();schema();}
            Key existing=ks.getKey(alias,null);
            byte[] wrapped=blob("SELECT wrapped FROM device WHERE singleton=1",null);
            if(wrapped==null){
                // An existing DB/key without authenticated custody is ambiguous (including interrupted first enrollment).
                if(existed||existing!=null||count("SELECT COUNT(*) FROM device",null)!=0)throw fail();
                KeyGenerator kg=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
                kg.init(new KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).setRandomizedEncryptionRequired(true).build());
                wrap=kg.generateKey();secret=new byte[32];new SecureRandom().nextBytes(secret);
                db.execSQL("INSERT INTO device(singleton,version,generation,state,wrapped) VALUES(1,0,0,?,?)",new Object[]{protect(stateField(0,0),new byte[0]),protect("native-key",secret)});
            }else{
                if(!(existing instanceof SecretKey))throw fail();wrap=(SecretKey)existing;secret=unprotect("native-key",wrapped,32);if(secret.length!=32)throw fail();
            }
            nativeKey=secret;readSnapshot();check();if(schema==1)migrateTimes();
        }catch(Exception e){if(secret!=null)Arrays.fill(secret,(byte)0);if(opened!=null)opened.close();if(acquired!=null)acquired.release();lockFile.close();throw e;}
    }
    private void schema(){db.beginTransaction();try{
        db.execSQL("CREATE TABLE device(singleton INTEGER PRIMARY KEY CHECK(singleton=1),version INTEGER NOT NULL,generation INTEGER NOT NULL,state BLOB,wrapped BLOB NOT NULL)");
        db.execSQL("CREATE TABLE outbox(id TEXT PRIMARY KEY,group_id TEXT NOT NULL,kind INTEGER NOT NULL,body BLOB NOT NULL,payload BLOB,checkpoint BLOB,checkpoint_generation INTEGER)");
        db.execSQL("CREATE TABLE catalogue(id TEXT PRIMARY KEY,state BLOB NOT NULL,cursor INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE own(group_id TEXT NOT NULL,sequence INTEGER NOT NULL,operation TEXT NOT NULL,state BLOB NOT NULL,wire_hash BLOB NOT NULL,PRIMARY KEY(group_id,sequence))");
        db.execSQL("CREATE TABLE history(group_id TEXT NOT NULL,sequence INTEGER NOT NULL,payload BLOB NOT NULL,PRIMARY KEY(group_id,sequence))");
        db.execSQL("CREATE TABLE failed(id TEXT PRIMARY KEY,group_id TEXT NOT NULL,payload BLOB)");
        db.execSQL("CREATE TABLE reads(group_id TEXT PRIMARY KEY,sequence INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE history_time(group_id TEXT NOT NULL,sequence INTEGER NOT NULL,value BLOB NOT NULL,PRIMARY KEY(group_id,sequence))");
        db.execSQL("CREATE TABLE quarantine(group_id TEXT NOT NULL,sequence INTEGER NOT NULL,PRIMARY KEY(group_id,sequence))");
        db.setVersion(2);db.setTransactionSuccessful();
    }finally{db.endTransaction();}}
    /** Version 1 had no server time: preserve existing history, leave unknown timestamps absent. */
    private void migrateTimes()throws Exception{db.beginTransaction();try{
        db.execSQL("CREATE TABLE history_time(group_id TEXT NOT NULL,sequence INTEGER NOT NULL,value BLOB NOT NULL,PRIMARY KEY(group_id,sequence))");
        // Pre-feature v1 encrypted failed drafts used operation-only AAD. Authenticate and
        // rewrap preserving the existing local group association, no plaintext ever enters SQL.
        List<String> failedIds=new ArrayList<>();try(Cursor c=db.rawQuery("SELECT id FROM failed WHERE payload IS NOT NULL LIMIT 4097",null)){while(c.moveToNext()){if(failedIds.size()>=4096)throw fail();failedIds.add(id(c.getString(0)));}}
        for(String operation:failedIds){String group;byte[] protectedPayload;try(Cursor c=db.rawQuery("SELECT group_id,payload FROM failed WHERE id=?",new String[]{operation})){if(!c.moveToFirst()||c.isNull(1))throw fail();group=id(c.getString(0));protectedPayload=c.getBlob(1);}byte[] clear=unprotect("failed:"+operation,protectedPayload,MAX_RECORD);try{ContentValues values=new ContentValues();values.put("payload",protect("failed:"+group+":"+operation,clear));if(db.update("failed",values,"id=? AND group_id=?",new String[]{operation,group})!=1)throw fail();}finally{Arrays.fill(clear,(byte)0);}}
        db.setVersion(2);db.setTransactionSuccessful();
    }finally{db.endTransaction();}}
    private void checkLease(){if(closed||Thread.currentThread()!=worker||!lock.isValid())throw fail();}
    private void check(){checkLease();if(!guard.isCurrent(scope))throw fail();}
    private byte[] aad(String field){return ("LoomNext-MLS-Custody-v1\n"+scope.binding()+"\n"+field).getBytes(StandardCharsets.UTF_8);}
    private byte[] protect(String field,byte[] clear)throws GeneralSecurityException{
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,wrap);c.updateAAD(aad(field));byte[] iv=c.getIV(),ct=c.doFinal(clear);if(iv.length!=12)throw fail();byte[] out=new byte[12+ct.length];System.arraycopy(iv,0,out,0,12);System.arraycopy(ct,0,out,12,ct.length);return out;
    }
    private byte[] unprotect(String field,byte[] ct,int max)throws GeneralSecurityException{
        if(ct==null||ct.length<28||ct.length>max+28)throw fail();Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.DECRYPT_MODE,wrap,new GCMParameterSpec(128,ct,0,12));c.updateAAD(aad(field));return c.doFinal(ct,12,ct.length-12);
    }
    private byte[] blob(String sql,String[] args){try(Cursor c=db.rawQuery(sql,args)){return c.moveToFirst()&&!c.isNull(0)?c.getBlob(0):null;}}
    private long count(String sql,String[] args){try(Cursor c=db.rawQuery(sql,args)){if(!c.moveToFirst())throw fail();return c.getLong(0);}}
    private String stateField(long version,long generation){
        // Binds the ordered outbox manifest to the native snapshot; missing/inserted/reordered
        // outbox entries fail closed instead of silently abandoning an ambiguous native commit.
        StringBuilder manifest=new StringBuilder();try(Cursor c=db.rawQuery("SELECT id,group_id,kind,checkpoint_generation FROM outbox ORDER BY rowid",null)){
            int n=0;while(c.moveToNext()){if(++n>MAX_OUTBOX)throw fail();manifest.append(id(c.getString(0))).append(':').append(c.getString(1).isEmpty()?"":id(c.getString(1))).append(':').append(c.getInt(2)).append(':').append(c.isNull(3)?"-":Long.toString(c.getLong(3))).append(';');}}
        return "state:"+version+":"+generation+":"+hash(manifest.toString());
    }
    private Snapshot readSnapshot()throws GeneralSecurityException{try(Cursor c=db.rawQuery("SELECT version,generation,state FROM device WHERE singleton=1",null)){
        if(!c.moveToFirst())throw fail();long v=c.getLong(0),g=c.getLong(1);if(v<0||g<0||c.isNull(2))throw fail();
        byte[] s=unprotect(stateField(v,g),c.getBlob(2),MAX_STATE);if(g==0?(s.length!=0):s.length<28)throw fail();return new Snapshot(this,v,g,s);
    }}
    public Snapshot snapshot()throws GeneralSecurityException{check();return readSnapshot();}
    private void expect(Snapshot s)throws GeneralSecurityException{if(s==null||s.owner!=this||s.version!=readSnapshot().version)throw fail();}
    private void write(Snapshot base,long generation,byte[] state)throws GeneralSecurityException{
        if(base==null||base.owner!=this||base.version==Long.MAX_VALUE||generation<0)throw fail();ContentValues v=new ContentValues();v.put("version",base.version+1);v.put("generation",generation);
        v.put("state",protect(stateField(base.version+1,generation),bounded(state,MAX_STATE,generation==0)));
        if(db.update("device",v,"singleton=1 AND version=?",new String[]{Long.toString(base.version)})!=1)throw fail();
    }
    private void candidate(Snapshot base,Candidate c)throws GeneralSecurityException{expect(base);if(c==null||c.base!=base||c.generation<=base.generation||c.generation-base.generation>2)throw fail();}
    /** Exact original Rust ABI. The operation must be constructed by trusted coordinator; reserved fields cannot be overridden. */
    public Candidate nativeCall(Snapshot base,JSONObject fields)throws Exception{
        return nativeCall(base,null,fields);
    }
    /** Chain native create->rotate/add without persisting an orphan new group; stage final candidate and original checkpoint atomically. */
    public Candidate nativeCall(Snapshot base,Candidate previous,JSONObject fields)throws Exception{
        check();expect(base);String op=fields.getString("operation");if(!Arrays.asList("new","pin","keyPackage","create","rotate","add","remove","acceptPending","join","encrypt","receive","exportCallKey").contains(op))throw bad();
        if(previous!=null && (previous.base!=base||!previous.operation.equals("create")||!(op.equals("rotate")||op.equals("add"))))throw fail();
        String group=fields.has("group")?id(new String(bytes(fields.getJSONArray("group"),128),StandardCharsets.US_ASCII)):"";
        if(previous!=null&&!group.equals(previous.group))throw fail();
        long generation=previous==null?base.generation:previous.generation;byte[] state=previous==null?base.state:previous.state;
        if((generation==0)!=op.equals("new")||generation==Long.MAX_VALUE)throw fail();for(String name:REQUIRED_FIELDS)if(!name.equals("operation")&&fields.has(name))throw bad();
        if(pendingCommit()&&!op.equals("acceptPending"))throw fail();JSONObject request=new JSONObject(fields.toString());
        request.put("device",arr(scope.deviceId.getBytes(StandardCharsets.UTF_8)));request.put("key",arr(nativeKey));request.put("generation",generation);request.put("state",arr(state));
        byte[] wire=request.toString().getBytes(StandardCharsets.UTF_8),response=null;
        try{response=NativeMlsBridge.request(wire);check();JSONObject r=json(response);if(r.has("error")||r.length()!=3||r.getLong("generation")!=generation+1)throw fail();return new Candidate(base,generation+1,bytes(r.getJSONArray("state"),MAX_STATE),r.getJSONObject("result"),op,group);}
        finally{Arrays.fill(wire,(byte)0);if(response!=null)Arrays.fill(response,(byte)0);}
    }
    private boolean pendingCommit(){return count("SELECT COUNT(*) FROM outbox WHERE checkpoint IS NOT NULL",null)>0;}
    private interface Tx{void run()throws Exception;}
    private void transaction(Tx f)throws Exception{check();db.beginTransaction();try{try(Cursor c=db.rawQuery("PRAGMA synchronous",null)){if(!c.moveToFirst()||c.getInt(0)!=2)throw fail();}f.run();check();db.setTransactionSuccessful();}finally{db.endTransaction();}}
    public void save(Snapshot base,Candidate next)throws Exception{transaction(()->{if(pendingCommit())throw fail();candidate(base,next);if(!Arrays.asList("new","pin","exportCallKey").contains(next.operation))throw fail();write(base,next.generation,next.state);});}
    public void stage(Snapshot base,Candidate next,Outbox item)throws Exception{transaction(()->{
        if(pendingCommit()||count("SELECT COUNT(*) FROM outbox",null)>=MAX_OUTBOX)throw fail();candidate(base,next);boolean commit=item.kind==Kind.CREATE||item.kind==Kind.COMMIT;
        if(commit&&base.generation==0)throw fail();
        if(item.kind==Kind.CREATE && (!(next.operation.equals("rotate")||next.operation.equals("add"))||next.generation-base.generation!=2))throw fail();
        if(item.kind==Kind.COMMIT && (!Arrays.asList("rotate","add","remove").contains(next.operation)||next.generation-base.generation!=1))throw fail();
        if(item.kind==Kind.PACKAGE&&!next.operation.equals("keyPackage")||item.kind==Kind.MESSAGE&&!next.operation.equals("encrypt")||!item.groupId.equals(next.group))throw fail();
        bindBody(item,next);String k=item.id;db.execSQL("INSERT INTO outbox VALUES(?,?,?,?,?,?,?)",new Object[]{k,item.groupId,item.kind.ordinal(),protect("body:"+k+":"+item.groupId+":"+item.kind.name(),item.body),item.payload==null?null:protect("draft:"+k+":"+item.groupId,item.payload),commit?protect("checkpoint:"+k+":"+base.generation,base.state):null,commit?base.generation:null});write(base,next.generation,next.state);
    });}
    public java.util.List<Outbox> listOutbox()throws Exception{check();readSnapshot();List<Outbox> result=new ArrayList<>();try(Cursor c=db.rawQuery("SELECT id,group_id,kind,body,payload FROM outbox ORDER BY rowid",null)){while(c.moveToNext()){
        String k=c.getString(0);byte[] body=unprotect("body:"+k+":"+c.getString(1)+":"+Kind.values()[c.getInt(2)].name(),c.getBlob(3),MAX_RECORD),payload=c.isNull(4)?null:unprotect("draft:"+k+":"+c.getString(1),c.getBlob(4),MAX_RECORD);try{result.add(new Outbox(k,c.getString(1),Kind.values()[c.getInt(2)],body,payload));}finally{Arrays.fill(body,(byte)0);if(payload!=null)Arrays.fill(payload,(byte)0);}
    }}return result;}
    private void exact(Outbox item)throws Exception{try(Cursor c=db.rawQuery("SELECT id,group_id,kind,body,payload FROM outbox ORDER BY rowid LIMIT 1",null)){
        if(!c.moveToFirst()||!item.id.equals(c.getString(0))||!item.groupId.equals(c.getString(1))||item.kind.ordinal()!=c.getInt(2))throw fail();byte[] body=unprotect("body:"+item.id+":"+item.groupId+":"+item.kind.name(),c.getBlob(3),MAX_RECORD),p=c.isNull(4)?null:unprotect("draft:"+item.id+":"+item.groupId,c.getBlob(4),MAX_RECORD);try{if(!MessageDigest.isEqual(body,item.body)||!Arrays.equals(p,item.payload))throw fail();}finally{Arrays.fill(body,(byte)0);if(p!=null)Arrays.fill(p,(byte)0);}
    }}
    private static void bindBody(Outbox item,Candidate next)throws Exception{
        JSONObject body=json(item.body);String key=item.kind==Kind.PACKAGE?"serialized":item.kind==Kind.MESSAGE?"ciphertext":"commit";
        String field=item.kind==Kind.PACKAGE||item.kind==Kind.MESSAGE?"bytes":"commit";
        byte[] expected=bytes(next.result.getJSONArray(field),MAX_RECORD);
        if(!android.util.Base64.encodeToString(expected,android.util.Base64.NO_WRAP).equals(body.getString(key)))throw fail();
        if(item.kind!=Kind.PACKAGE&&body.getLong("epoch")!=next.result.getLong("epoch"))throw fail();
        if(item.kind==Kind.CREATE||item.kind==Kind.COMMIT){JSONObject welcomes=body.getJSONObject("welcomes");
            if(next.result.isNull("welcome")){if(welcomes.length()!=0)throw fail();}
            else {String encoded=android.util.Base64.encodeToString(bytes(next.result.getJSONArray("welcome"),MAX_RECORD),android.util.Base64.NO_WRAP);if(welcomes.length()==0)throw fail();for(Iterator<String> i=welcomes.keys();i.hasNext();)if(!encoded.equals(welcomes.getString(i.next())))throw fail();}
        }
    }
    private void remove(Outbox item){if(db.delete("outbox","id=?",new String[]{item.id})!=1)throw fail();}
    public long cursor(String group){check();return count("SELECT COALESCE(MAX(cursor),0) FROM catalogue WHERE id=?",new String[]{id(group)});}
    public byte[] catalogue(String group)throws Exception{check();byte[] b=blob("SELECT state FROM catalogue WHERE id=?",new String[]{id(group)});return b==null?null:unprotect("catalogue:"+group+":"+cursor(group),b,MAX_RECORD);}
    private void catalogue(String group,long sequence,byte[] state)throws Exception{if(sequence<0||state==null)throw bad();db.execSQL("INSERT OR REPLACE INTO catalogue VALUES(?,?,?)",new Object[]{id(group),protect("catalogue:"+group+":"+sequence,bounded(state,MAX_RECORD,false)),sequence});}
    /** Receipt must be independently verified against current signed transport and exact expected roster/epoch. */
    public void acknowledge(Snapshot base,Outbox item,Candidate accepted,byte[] verifiedCatalogue,long sequence)throws Exception{transaction(()->{
        expect(base);exact(item);boolean membership=item.kind==Kind.CREATE||item.kind==Kind.COMMIT;
        if(membership){candidate(base,accepted);JSONObject body=json(item.body);if(!accepted.operation.equals("acceptPending")||!item.groupId.equals(accepted.group)||accepted.result.getLong("epoch")!=body.getLong("epoch")||verifiedCatalogue==null||sequence<1)throw fail();
            JSONObject receipt=json(verifiedCatalogue);if(!item.groupId.equals(receipt.getString("id"))||receipt.getLong("sequence")!=sequence||receipt.getLong("epoch")!=body.getLong("epoch")||receipt.getLong("revision")!=(item.kind==Kind.CREATE?1:body.getLong("expectedRevision")+1)||!receipt.getString("title").equals(body.getString("title"))||!receipt.getJSONArray("members").toString().equals(body.getJSONArray("members").toString()))throw fail();
        }
        else if(accepted!=null||verifiedCatalogue!=null||(item.kind==Kind.PACKAGE?sequence!=0:sequence<=cursor(item.groupId)))throw fail();
        if(item.kind==Kind.CREATE){if(cursor(item.groupId)!=0||sequence!=1)throw fail();catalogue(item.groupId,sequence,verifiedCatalogue);}
        if(item.kind==Kind.COMMIT&&sequence<=cursor(item.groupId))throw fail();
        if(item.kind!=Kind.PACKAGE){db.execSQL("INSERT INTO own VALUES(?,?,?,?,?)",new Object[]{item.groupId,sequence,item.id,protect("own:"+item.groupId+":"+sequence+":"+item.id,verifiedCatalogue==null?new byte[0]:verifiedCatalogue),protect("own-wire:"+item.groupId+":"+sequence+":"+item.id,wireDigest(item))});if(item.payload!=null)history(item.groupId,sequence,item.payload);}
        remove(item);write(base,membership?accepted.generation:base.generation,membership?accepted.state:base.state);
    });}
    /** No generic rollback. Only the exact original authoritative membership rejection codes. */
    public void rejectCommit(Snapshot base,Outbox item,int httpStatus,String code)throws Exception{transaction(()->{
        expect(base);exact(item);if(httpStatus!=409||!("group_epoch_conflict".equals(code)||"key_package_claim_expired".equals(code))||(item.kind!=Kind.CREATE&&item.kind!=Kind.COMMIT))throw fail();
        try(Cursor c=db.rawQuery("SELECT checkpoint_generation,checkpoint FROM outbox WHERE id=?",new String[]{item.id})){if(!c.moveToFirst()||c.isNull(0)||c.isNull(1))throw fail();long g=c.getLong(0);if(g<=0||g>=base.generation)throw fail();byte[] checkpoint=unprotect("checkpoint:"+item.id+":"+g,c.getBlob(1),MAX_STATE);remove(item);write(base,g,checkpoint);}
    });}
    public void rejectMessage(Snapshot base,Outbox item,int httpStatus,String code)throws Exception{transaction(()->{
        expect(base);exact(item);if(item.kind!=Kind.MESSAGE||httpStatus!=409||!"group_epoch_conflict".equals(code))throw fail();db.execSQL("INSERT INTO failed VALUES(?,?,?)",new Object[]{item.id,item.groupId,item.payload==null?null:protect("failed:"+item.groupId+":"+item.id,item.payload)});remove(item);write(base,base.generation,base.state);
    });}
    /** Only a confirmed expired publication may be removed; key-package private state never rewinds. */
    public void rejectExpiredPackage(Snapshot base,Outbox item,int status,String safeCode,long nowMillis)throws Exception{transaction(()->{
        expect(base);exact(item);if(item.kind!=Kind.PACKAGE||status!=400||!"invalid_key_package_expiry".equals(safeCode))throw fail();
        String expiry=json(item.body).getString("expiresAt");java.text.SimpleDateFormat format=new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",Locale.ROOT);format.setTimeZone(TimeZone.getTimeZone("UTC"));format.setLenient(false);Date time=format.parse(expiry);
        if(time==null||!format.format(time).equals(expiry)||time.getTime()>nowMillis)throw fail();remove(item);write(base,base.generation,base.state);
    });}
    public byte[] failedPayload(String operationId)throws Exception{check();try(Cursor c=db.rawQuery("SELECT group_id,payload FROM failed WHERE id=?",new String[]{id(operationId)})){return !c.moveToFirst()||c.isNull(1)?null:unprotect("failed:"+id(c.getString(0))+":"+operationId,c.getBlob(1),MAX_RECORD);}}
    public long readSequence(String group){check();return count("SELECT COALESCE(MAX(sequence),0) FROM reads WHERE group_id=?",new String[]{id(group)});}
    private void history(String group,long sequence,byte[] data)throws Exception{db.execSQL("INSERT INTO history VALUES(?,?,?)",new Object[]{id(group),sequence,protect("history:"+group+":"+sequence,bounded(data,MAX_RECORD,false))});}
    /** No cursor advance upon unauthenticated failure or quarantine. Initial authenticated Welcome can be >1. */
    public void apply(Snapshot base,Candidate next,String group,long sequence,boolean welcome,byte[] verifiedCatalogue,byte[] localPayload)throws Exception{apply(base,next,group,sequence,welcome,verifiedCatalogue,localPayload,0);}
    public void apply(Snapshot base,Candidate next,String group,long sequence,boolean welcome,byte[] verifiedCatalogue,byte[] localPayload,long serverCreatedAtMillis)throws Exception{transaction(()->{
        candidate(base,next);if(!group.equals(next.group)||!(welcome?next.operation.equals("join"):next.operation.equals("receive")))throw fail();long current=cursor(group);if(pendingCommit()||sequence<1||(welcome?(current!=0||catalogue(group)!=null):sequence!=current+1||current==0))throw fail();
        JSONObject state=json(verifiedCatalogue);if(!group.equals(state.getString("id")))throw fail();
        if(welcome){if(state.getLong("epoch")!=next.result.getLong("epoch")||state.getLong("sequence")!=sequence)throw fail();}
        else if(next.result.has("Commit")){if(state.getLong("epoch")!=next.result.getJSONObject("Commit").getLong("epoch")||state.getLong("sequence")!=sequence||localPayload!=null)throw fail();}
        else if(next.result.has("Application")){if(!MessageDigest.isEqual(catalogue(group),verifiedCatalogue))throw fail();}
        else throw fail();catalogue(group,sequence,verifiedCatalogue);if(localPayload!=null){history(group,sequence,localPayload);storeTime(group,sequence,serverCreatedAtMillis);}else if(serverCreatedAtMillis!=0)throw fail();write(base,next.generation,next.state);
    });}
    /** Caller compares full own-commit state and message operation ID against authenticated expected own receipt. */
    public byte[] ownCommitState(String group,long sequence)throws Exception{check();try(Cursor c=db.rawQuery("SELECT operation,state FROM own WHERE group_id=? AND sequence=?",new String[]{id(group),Long.toString(sequence)})){if(!c.moveToFirst()||c.isNull(1))return null;byte[] own=unprotect("own:"+group+":"+sequence+":"+c.getString(0),c.getBlob(1),MAX_RECORD);return own.length==0?null:own;}}
    private byte[] wireDigest(Outbox item)throws Exception{return MessageDigest.getInstance("SHA-256").digest(android.util.Base64.decode(json(item.body).getString(item.kind==Kind.MESSAGE?"ciphertext":"commit"),android.util.Base64.NO_WRAP));}
    public boolean owns(String group,long sequence)throws Exception{check();try(Cursor c=db.rawQuery("SELECT operation,wire_hash FROM own WHERE group_id=? AND sequence=?",new String[]{id(group),Long.toString(sequence)})){if(!c.moveToFirst())return false;return unprotect("own-wire:"+group+":"+sequence+":"+c.getString(0),c.getBlob(1),32).length==32;}}
    public void echo(Snapshot base,String group,long sequence,String operation,byte[] verifiedCatalogue,byte[] observedTls)throws Exception{echo(base,group,sequence,operation,verifiedCatalogue,observedTls,0);}
    public void echo(Snapshot base,String group,long sequence,String operation,byte[] verifiedCatalogue,byte[] observedTls,long serverCreatedAtMillis)throws Exception{transaction(()->{
        expect(base);if(pendingCommit()||sequence!=cursor(group)+1)throw fail();try(Cursor c=db.rawQuery("SELECT operation,state,wire_hash FROM own WHERE group_id=? AND sequence=?",new String[]{id(group),Long.toString(sequence)})){if(!c.moveToFirst())throw fail();if(c.isNull(1)||observedTls==null||!MessageDigest.isEqual(unprotect("own-wire:"+group+":"+sequence+":"+c.getString(0),c.getBlob(2),32),MessageDigest.getInstance("SHA-256").digest(observedTls)))throw fail();byte[] expected=unprotect("own:"+group+":"+sequence+":"+c.getString(0),c.getBlob(1),MAX_RECORD);if(expected.length==0){if(!c.getString(0).equals(operation)||!MessageDigest.isEqual(catalogue(group),verifiedCatalogue))throw fail();storeTime(group,sequence,serverCreatedAtMillis);}else{if(serverCreatedAtMillis!=0)throw fail();if(operation!=null&&!c.getString(0).equals(operation))throw fail();if(!MessageDigest.isEqual(expected,verifiedCatalogue))throw fail();}}
        catalogue(group,sequence,verifiedCatalogue);write(base,base.generation,base.state);
    });}
    public void quarantine(String group,long sequence)throws Exception{transaction(()->{if(sequence!=cursor(group)+1)throw fail();db.execSQL("INSERT OR IGNORE INTO quarantine VALUES(?,?)",new Object[]{id(group),sequence});});}
    public void markRead(String group,long through)throws Exception{transaction(()->{if(through<1||through>cursor(group))throw fail();long old=count("SELECT COALESCE(MAX(sequence),0) FROM reads WHERE group_id=?",new String[]{id(group)});if(through>=old)db.execSQL("INSERT OR REPLACE INTO reads VALUES(?,?)",new Object[]{group,through});});}
    private void storeTime(String group,long seq,long time)throws Exception{if(time==0)return;if(time<0||count("SELECT COUNT(*) FROM history WHERE group_id=? AND sequence=?",new String[]{id(group),Long.toString(seq)})!=1)throw fail();db.execSQL("INSERT INTO history_time VALUES(?,?,?)",new Object[]{group,seq,protect("history-time:"+group+":"+seq,java.nio.ByteBuffer.allocate(8).putLong(time).array())});}
    private HistoryRow readHistoryRow(String group,Cursor c)throws Exception{long seq=c.getLong(0);long time=0;if(!c.isNull(2)){byte[] t=unprotect("history-time:"+group+":"+seq,c.getBlob(2),8);if(t.length!=8||(time=java.nio.ByteBuffer.wrap(t).getLong())<=0)throw fail();}return new HistoryRow(seq,unprotect("history:"+group+":"+seq,c.getBlob(1),MAX_RECORD),time);}
    public List<HistoryRow> history(String group,long after,int limit)throws Exception{check();if(limit<1||limit>100)throw bad();List<HistoryRow> rows=new ArrayList<>();try(Cursor c=db.rawQuery("SELECT h.sequence,h.payload,t.value FROM history h LEFT JOIN history_time t ON h.group_id=t.group_id AND h.sequence=t.sequence WHERE h.group_id=? AND h.sequence>? ORDER BY h.sequence LIMIT ?",new String[]{id(group),Long.toString(after),Integer.toString(limit)})){while(c.moveToNext())rows.add(readHistoryRow(group,c));}return rows;}
    /** Native membership already accepted, but the verified own Commit echo has not yet advanced the local catalogue. */
    public static final class MembershipEcho {public final long sequence;public final String operationId;private final byte[] state;private MembershipEcho(long s,String operation,byte[] state){sequence=s;operationId=operation;this.state=state;}public byte[] state(){return state.clone();}}
    /** Authenticated accepted own membership state ahead of the applied cursor. Internal worker projection only. */
    public MembershipEcho nextMembershipEcho(String group)throws Exception{check();long after=cursor(group);try(Cursor c=db.rawQuery("SELECT sequence,operation,state FROM own WHERE group_id=? AND sequence>? ORDER BY sequence LIMIT 257",new String[]{id(group),Long.toString(after)})){int seen=0;while(c.moveToNext()){if(++seen>256)throw fail();long seq=c.getLong(0);String operation=id(c.getString(1));byte[] state=unprotect("own:"+group+":"+seq+":"+operation,c.getBlob(2),MAX_RECORD);if(state.length!=0)return new MembershipEcho(seq,operation,state);}return null;}}
    public boolean awaitingMembershipEcho(String group)throws Exception{return nextMembershipEcho(group)!=null;}
    /** Read-only authenticated catalogue/history projections, separate from direct-chat storage. */
    public List<String> catalogueIds()throws Exception{check();readSnapshot();List<String> ids=new ArrayList<>();try(Cursor c=db.rawQuery("SELECT id FROM catalogue ORDER BY id LIMIT 4097",null)){while(c.moveToNext()){if(ids.size()>=4096)throw fail();String group=id(c.getString(0));catalogue(group);ids.add(group);}}return Collections.unmodifiableList(ids);}
    public List<HistoryRow> historyTail(String group,int limit)throws Exception{check();if(limit<1||limit>100)throw bad();List<HistoryRow> rows=new ArrayList<>();try(Cursor c=db.rawQuery("SELECT h.sequence,h.payload,t.value FROM history h LEFT JOIN history_time t ON h.group_id=t.group_id AND h.sequence=t.sequence WHERE h.group_id=? ORDER BY h.sequence DESC LIMIT ?",new String[]{id(group),Integer.toString(limit)})){while(c.moveToNext())rows.add(readHistoryRow(group,c));}Collections.reverse(rows);return rows;}
    public long historyCountAfter(String group,long sequence){check();return count("SELECT COUNT(*) FROM history WHERE group_id=? AND sequence>?",new String[]{id(group),Long.toString(sequence)});}
    public static final class FailedRow {public final String operationId;public final byte[] payload;private FailedRow(String id,byte[] p){operationId=id;payload=p;}}
    public List<FailedRow> failedRows(String group,int limit)throws Exception{check();if(limit<1||limit>100)throw bad();List<FailedRow> rows=new ArrayList<>();try(Cursor c=db.rawQuery("SELECT id,payload FROM failed WHERE group_id=? ORDER BY rowid DESC LIMIT ?",new String[]{id(group),Integer.toString(limit)})){while(c.moveToNext()){String k=id(c.getString(0));if(!c.isNull(1))rows.add(new FailedRow(k,unprotect("failed:"+group+":"+k,c.getBlob(1),MAX_RECORD)));}}Collections.reverse(rows);return rows;}
    public void close()throws IOException{checkLease();closed=true;Arrays.fill(nativeKey,(byte)0);try{db.close();}finally{try{lock.release();}finally{lockFile.close();}}}
}
