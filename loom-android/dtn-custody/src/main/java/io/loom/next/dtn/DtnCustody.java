/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.dtn;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.*;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Android no-backup durable generic Store-Carry custody, original Loom v2 opaque packet wire.
 * No account/recipient/gateway authority and no end-to-end receipt. Worker holds one scope lease
 * across prepare -> protected authenticated link IO -> durable ACK CAS, or closes link/lease and
 * reopens the exact staged transfer. Only actual DtnNearbySession can authenticate the link.
 * Scope guard must be wired to actual enrollment lifecycle before any app/radio activation. */
public final class DtnCustody implements AutoCloseable {
    public static final long TTL_MS=7L*86400000L, TOMBSTONE_MS=30L*86400000L;
    public static final int MAX_LOCAL_COPIES=8, MAX_PACKETS=512, MAX_TRANSFERS=4096, MAX_PAGE=50;
    public static final long MAX_LOGICAL_BYTES=48L*1024*1024, MAX_DISK_BYTES=96L*1024*1024;
    private static final long MIN_TIME=1577836800000L, MAX_TIME=7258118400000L;
    private static final int SCHEMA=1, MAX_PACKET_DATA=DtnWire.MAX_OUTER_BYTES+4096, MAX_TRANSFER_DATA=DtnWire.MAX_LINK_CLEAR_BYTES+4096;
    public enum Origin { LOCAL_OUTBOUND, CARRIED_REPLICA }
    public enum State { QUEUED, EXPIRED, CANCELLED_LOCAL }
    public enum TransferState { PREPARED, ACCEPTED, CANCELLED }
    public enum Disposition { ACCEPTED, DUPLICATE }
    public enum AckStatus { HOP_ACCEPTED, ALREADY_ACCEPTED, EXPIRED }
    public static final class Conflict extends IllegalStateException {private static final long serialVersionUID=1;Conflict(){super("DTN immutable custody conflict");}}
    public static final class Full extends IOException {private static final long serialVersionUID=1;Full(){super("DTN custody storage limit reached; no packet discarded");}}
    public static final class Scope {
        public final String nodeId,accountId,identityId,deviceId;
        public Scope(String node,String account,String identity,String device){nodeId=scopeId(node);accountId=scopeId(account);identityId=scopeId(identity);deviceId=scopeId(device);}
        private String binding(){return nodeId+"\n"+accountId+"\n"+identityId+"\n"+deviceId;}
        @Override public boolean equals(Object other){return other instanceof Scope&&binding().equals(((Scope)other).binding());}
        @Override public int hashCode(){return binding().hashCode();}
        @Override public String toString(){return "DtnScope[opaque]";}
    }
    public interface ScopeGuard {boolean isCurrent(Scope scope);}
    public static final class Packet {
        public final String packetId,operationId,messageId;public final Origin origin;public final State state;
        public final long version,expiresAtMillis,storedAtMillis,terminalAtMillis,nextAttemptAtMillis;
        public final int hopsUsed,initialHopLimit,initialCopies,copiesRemaining,attemptCount;public final DtnWire.Priority priority;
        private final DtnWire.Outer outer;private final byte[] exact;private final String key,opKey,pending;
        private Packet(String key,String opKey,String pending,long version,Origin origin,String operationId,String messageId,byte[] exact,DtnWire.Outer outer,long stored,State state,int copies,long terminal,long next,int attempts){
            this.key=key;this.opKey=opKey;this.pending=pending;this.version=version;this.origin=origin;this.operationId=operationId;this.messageId=messageId;this.exact=exact;this.outer=outer;packetId=outer.packetId;expiresAtMillis=outer.expiresAtMillis;storedAtMillis=stored;this.state=state;copiesRemaining=copies;terminalAtMillis=terminal;nextAttemptAtMillis=next;attemptCount=attempts;hopsUsed=outer.hopsUsed;initialHopLimit=outer.initialHopLimit;initialCopies=outer.copiesRemaining;priority=outer.priority;
        }
        public byte[] exactSourceBytes(){return exact.clone();}
        public boolean hasPreparedTransfer(){return pending!=null;}
        public boolean eligible(long now){return state==State.QUEUED&&expiresAtMillis>now&&hopsUsed<initialHopLimit&&copiesRemaining>1&&nextAttemptAtMillis<=now&&pending==null;}
        @Override public String toString(){return "DtnPacket[opaque]";}
    }
    public static final class Prepared {
        public final String transmissionId,packetId,opportunityId;public final TransferState state;public final int copiesBefore,copiesGranted,copiesRetained;
        public final long preparedAtMillis,completedAtMillis;private final String key,packetKey,peerKey;private final byte[] frame;
        private Prepared(String key,String pk,String peer,String tx,String packet,String opportunity,byte[] frame,int before,int granted,int retained,long prepared,long completed,TransferState state){this.key=key;packetKey=pk;peerKey=peer;transmissionId=tx;packetId=packet;opportunityId=opportunity;this.frame=frame;copiesBefore=before;copiesGranted=granted;copiesRetained=retained;preparedAtMillis=prepared;completedAtMillis=completed;this.state=state;}
        public byte[] exactFrameBytes(){return frame.clone();}
        public byte[] exactOuterBytes(){return ((DtnWire.Transfer)DtnWire.decodeFrame(frame)).outerBytes();}
        @Override public String toString(){return "DtnPrepared[opaque]";}
    }
    public static final class Intake {
        public final Disposition disposition;public final int effectiveCopiesRemaining;public final long storedAtMillis;private final byte[] ack;
        private Intake(Disposition d,int copies,long stored,byte[] protectedAck){disposition=d;effectiveCopiesRemaining=copies;storedAtMillis=stored;ack=protectedAck;}
        public byte[] protectedAck(){return ack.clone();}public boolean recipientDeliveryConfirmed(){return false;}
        @Override public String toString(){return "DtnIntake[hop custody only]";}
    }
    public static final class AckResult {
        public final AckStatus status;public final Packet packet;public final Prepared transfer;
        private AckResult(AckStatus s,Packet p,Prepared t){status=s;packet=p;transfer=t;}
        public boolean recipientDeliveryConfirmed(){return false;}
        @Override public String toString(){return "DtnHopResult[hop custody only]";}
    }
    private final Scope scope;private final ScopeGuard guard;private final String alias;private final File dbFile;private final Thread owner;
    private static final Set<String> ACTIVE_SCOPES=new HashSet<>();
    private final String scopeLockKey;private final RandomAccessFile lockHandle;private final FileLock lock;private final SQLiteDatabase db;private final SecretKey wrap;private final byte[] indexKey;
    private final IdentityHashMap<DtnNearbySession,Prepared> flights=new IdentityHashMap<>();private boolean closed;
    public static DtnCustody open(Context context,Scope scope,ScopeGuard guard)throws Exception{return new DtnCustody(context.getApplicationContext(),scope,guard);}
    private DtnCustody(Context context,Scope scope,ScopeGuard guard)throws Exception{
        this.scope=Objects.requireNonNull(scope);this.guard=Objects.requireNonNull(guard);owner=Thread.currentThread();if(!guard.isCurrent(scope))throw unavailable();
        String name=hex(MessageDigest.getInstance("SHA-256").digest(utf8(scope.binding())));alias="loom.next.dtn.wrap.v1."+name;File dir=new File(context.getNoBackupFilesDir(),"loom-dtn-custody-v1");if(!dir.isDirectory()&&!dir.mkdirs())throw unavailable();
        dbFile=new File(dir,name+".sqlite");File lockFile=new File(dir,name+".lock");scopeLockKey=lockFile.getCanonicalPath();synchronized(ACTIVE_SCOPES){if(!ACTIVE_SCOPES.add(scopeLockKey))throw unavailable();}RandomAccessFile handle=null;FileLock acquired=null;SQLiteDatabase opened=null;byte[] secret=null;boolean success=false;
        try{handle=new RandomAccessFile(lockFile,"rw");lockHandle=handle;acquired=lockHandle.getChannel().tryLock();if(acquired==null)throw unavailable();lock=acquired;boolean existed=dbFile.exists();KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
            if(!existed&&(ks.containsAlias(alias)||new File(dbFile.getPath()+"-wal").exists()||new File(dbFile.getPath()+"-shm").exists()))throw unavailable();
            opened=SQLiteDatabase.openDatabase(dbFile.getPath(),null,SQLiteDatabase.CREATE_IF_NECESSARY|SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING,corrupt->{throw unavailable();});db=opened;
            configure();int version=db.getVersion();if(version==0){if(existed||ks.containsAlias(alias))throw unavailable();schema();}else if(version!=SCHEMA)throw unavailable();
            byte[] wrapped=blob("SELECT wrapped FROM meta WHERE singleton=1",null);Key existing=ks.getKey(alias,null);
            if(wrapped==null){if(existed||existing!=null||number("SELECT COUNT(*) FROM packets",null)!=0||number("SELECT COUNT(*) FROM transfers",null)!=0)throw unavailable();
                KeyGenerator kg=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");kg.init(new KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).setRandomizedEncryptionRequired(true).build());wrap=kg.generateKey();secret=new byte[32];new SecureRandom().nextBytes(secret);db.execSQL("INSERT INTO meta VALUES(1,?)",new Object[]{protect("index-key",secret)});
            }else{if(!(existing instanceof SecretKey))throw unavailable();wrap=(SecretKey)existing;secret=unprotect("index-key",wrapped,32);if(secret.length!=32)throw unavailable();}
            indexKey=secret;check();success=true;
        }finally{if(!success){if(secret!=null)Arrays.fill(secret,(byte)0);try{if(opened!=null)opened.close();}finally{try{if(acquired!=null)acquired.release();}finally{try{if(handle!=null)handle.close();}finally{synchronized(ACTIVE_SCOPES){ACTIVE_SCOPES.remove(scopeLockKey);}}}}}}
    }
    private static IllegalArgumentException bad(){return new IllegalArgumentException("Invalid DTN custody input");}private static IllegalStateException unavailable(){return new IllegalStateException("DTN custody unavailable; do not reset this scope");}
    private static String scopeId(String s){if(s==null||!s.matches("[A-Za-z0-9_:\\-]{1,256}"))throw bad();return s;}
    private static String opaque(String s,int max){if(s==null||s.length()<8||s.length()>max||!s.equals(s.trim()))throw bad();for(int i=0;i<s.length();i++){char c=s.charAt(i);if(Character.isHighSurrogate(c)){if(i+1>=s.length()||!Character.isLowSurrogate(s.charAt(++i)))throw bad();}else if(Character.isLowSurrogate(c)||Character.isISOControl(c)||c=='\u2028'||c=='\u2029'||c>='\u202a'&&c<='\u202e'||c>='\u2066'&&c<='\u2069')throw bad();}return s;}
    private static long time(long now){if(now<MIN_TIME||now>=MAX_TIME)throw bad();return now;}
    private static byte[] utf8(String s){return s.getBytes(StandardCharsets.UTF_8);}
    private static String hex(byte[] value){StringBuilder s=new StringBuilder();for(byte b:value)s.append(String.format(Locale.ROOT,"%02x",b&255));return s.toString();}
    private void checkLease(){if(closed||owner!=Thread.currentThread()||!lock.isValid())throw unavailable();}private void check(){checkLease();if(!guard.isCurrent(scope))throw unavailable();}
    private String index(String kind,String value)throws GeneralSecurityException{Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(indexKey,"HmacSHA256"));return hex(mac.doFinal(utf8(kind+"\u0000"+value)));}
    private byte[] aad(String field){return utf8("LoomNext-DtnCustody-v1\n"+scope.binding()+"\n"+field);}
    private byte[] protect(String field,byte[] data)throws GeneralSecurityException{Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,wrap);c.updateAAD(aad(field));byte[] iv=c.getIV(),ct=c.doFinal(data);if(iv.length!=12)throw unavailable();byte[] out=new byte[12+ct.length];System.arraycopy(iv,0,out,0,12);System.arraycopy(ct,0,out,12,ct.length);return out;}
    private byte[] unprotect(String field,byte[] data,int max)throws GeneralSecurityException{if(data==null||data.length<28||data.length>max+28)throw unavailable();Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.DECRYPT_MODE,wrap,new GCMParameterSpec(128,data,0,12));c.updateAAD(aad(field));return c.doFinal(data,12,data.length-12);}
    private long number(String sql,String[] args){try(Cursor c=db.rawQuery(sql,args)){if(!c.moveToFirst())throw unavailable();return c.getLong(0);}}
    private byte[] blob(String sql,String[] args){try(Cursor c=db.rawQuery(sql,args)){return c.moveToFirst()&&!c.isNull(0)?c.getBlob(0):null;}}
    private void configure(){db.execSQL("PRAGMA synchronous=FULL");db.execSQL("PRAGMA foreign_keys=ON");try(Cursor c=db.rawQuery("PRAGMA busy_timeout=5000",null)){if(!c.moveToFirst()||c.getInt(0)!=5000)throw unavailable();}try(Cursor c=db.rawQuery("PRAGMA journal_mode",null)){if(!c.moveToFirst()||!"wal".equalsIgnoreCase(c.getString(0)))throw unavailable();}
        if(number("PRAGMA synchronous",null)!=2||number("PRAGMA foreign_keys",null)!=1)throw unavailable();long pages=(64L*1024*1024)/number("PRAGMA page_size",null);try(Cursor c=db.rawQuery("PRAGMA max_page_count="+pages,null)){if(!c.moveToFirst()||c.getLong(0)>pages)throw unavailable();}}
    private void schema(){db.beginTransaction();try{db.execSQL("CREATE TABLE meta(singleton INTEGER PRIMARY KEY CHECK(singleton=1),wrapped BLOB NOT NULL)");
        db.execSQL("CREATE TABLE packets(pk TEXT PRIMARY KEY,op TEXT UNIQUE,pending TEXT,version INTEGER NOT NULL,state INTEGER NOT NULL,copies INTEGER NOT NULL,expires INTEGER NOT NULL,stored INTEGER NOT NULL,terminal INTEGER NOT NULL,next_attempt INTEGER NOT NULL,attempts INTEGER NOT NULL,priority INTEGER NOT NULL,hops INTEGER NOT NULL,hop_limit INTEGER NOT NULL,payload BLOB NOT NULL)");
        db.execSQL("CREATE TABLE transfers(tk TEXT PRIMARY KEY,pk TEXT NOT NULL REFERENCES packets(pk) ON DELETE CASCADE,peer TEXT NOT NULL,state INTEGER NOT NULL,copies_before INTEGER NOT NULL,granted INTEGER NOT NULL,retained INTEGER NOT NULL,prepared INTEGER NOT NULL,completed INTEGER NOT NULL,payload BLOB NOT NULL)");
        db.execSQL("CREATE UNIQUE INDEX one_prepared ON transfers(pk) WHERE state=0");db.execSQL("CREATE UNIQUE INDEX accepted_peer ON transfers(pk,peer) WHERE state=1");db.execSQL("CREATE INDEX eligible ON packets(state,expires,next_attempt,priority,stored)");db.execSQL("CREATE INDEX peer_lookup ON transfers(pk,peer,state)");db.setVersion(SCHEMA);db.setTransactionSuccessful();}finally{db.endTransaction();}}
    private interface Tx<T>{T run()throws Exception;}
    private <T>T tx(Tx<T> action)throws Exception{check();db.beginTransaction();try{if(number("PRAGMA synchronous",null)!=2||number("PRAGMA foreign_keys",null)!=1)throw unavailable();T result=action.run();check();db.setTransactionSuccessful();return result;}finally{db.endTransaction();}}
    private void changed(){if(number("SELECT changes()",null)!=1)throw new Conflict();}
    private static long size(File f){return f.isFile()?f.length():0;}
    private void capacity(int extra,boolean newPacket,boolean newTransfer)throws IOException{long logical=number("SELECT COALESCE(SUM(length(payload)),0) FROM packets",null)+number("SELECT COALESCE(SUM(length(payload)),0) FROM transfers",null);long physical=size(dbFile)+size(new File(dbFile.getPath()+"-wal"))+size(new File(dbFile.getPath()+"-shm"));
        if(logical+extra+28>MAX_LOGICAL_BYTES||physical+extra+4096>MAX_DISK_BYTES||(newPacket&&number("SELECT COUNT(*) FROM packets",null)>=MAX_PACKETS)||(newTransfer&&number("SELECT COUNT(*) FROM transfers",null)>=MAX_TRANSFERS))throw new Full();}
    private static byte[] packPacket(Origin origin,String op,String message,byte[] exact)throws IOException{ByteArrayOutputStream bytes=new ByteArrayOutputStream(exact.length+1024);try(DataOutputStream out=new DataOutputStream(bytes)){out.writeByte(origin.ordinal());if(origin==Origin.LOCAL_OUTBOUND){out.writeUTF(op);out.writeUTF(message);}out.writeInt(exact.length);out.write(exact);}return bytes.toByteArray();}
    private static byte[] packTransfer(String tx,String packet,String opportunity,byte[] frame)throws IOException{ByteArrayOutputStream bytes=new ByteArrayOutputStream(frame.length+1024);try(DataOutputStream out=new DataOutputStream(bytes)){out.writeUTF(tx);out.writeUTF(packet);out.writeUTF(opportunity);out.writeInt(frame.length);out.write(frame);}return bytes.toByteArray();}
    private static byte[] readBytes(DataInputStream in,int max)throws IOException{int len=in.readInt();if(len<1||len>max||len>in.available())throw unavailable();byte[] b=new byte[len];in.readFully(b);if(in.available()!=0)throw unavailable();return b;}
    private String packetAad(String key,String op,String pending,long version,int state,int copies,long expires,long stored,long terminal,long next,int attempts,int priority,int hops,int limit)throws GeneralSecurityException{return "p:"+key+":"+(op==null?"-":op)+":"+(pending==null?"-":pending)+":"+version+":"+state+":"+copies+":"+expires+":"+stored+":"+terminal+":"+next+":"+attempts+":"+priority+":"+hops+":"+limit+":"+acceptedLedger(key);}
    /** Detect a missing/reordered accepted-opportunity ledger rather than spending another copy.
     * All indexed fields are fixed-length HMAC digests, not raw packet/peer identifiers. */
    private String acceptedLedger(String pk)throws GeneralSecurityException{StringBuilder ledger=new StringBuilder();try(Cursor c=db.rawQuery("SELECT tk,peer FROM transfers WHERE pk=? AND state=1 ORDER BY tk",new String[]{pk})){int n=0;while(c.moveToNext()){if(++n>MAX_LOCAL_COPIES||!c.getString(0).matches("[0-9a-f]{64}")||!c.getString(1).matches("[0-9a-f]{64}"))throw unavailable();ledger.append(c.getString(0)).append(c.getString(1));}}return index("accepted-ledger",ledger.toString());}
    private static String transferAad(String key,String pk,String peer,int state,int before,int grant,int retain,long prepared,long completed){return "t:"+key+":"+pk+":"+peer+":"+state+":"+before+":"+grant+":"+retain+":"+prepared+":"+completed;}
    private static String PACKET_COLS="pk,op,pending,version,state,copies,expires,stored,terminal,next_attempt,attempts,priority,hops,hop_limit,payload";
    private static String TRANSFER_COLS="tk,pk,peer,state,copies_before,granted,retained,prepared,completed,payload";
    private Packet packetRow(Cursor c)throws Exception{
        String key=c.getString(0),opKey=c.isNull(1)?null:c.getString(1),pending=c.isNull(2)?null:c.getString(2);long v=c.getLong(3),expiry=c.getLong(6),stored=c.getLong(7),terminal=c.getLong(8),next=c.getLong(9);int state=c.getInt(4),copies=c.getInt(5),attempts=c.getInt(10),priority=c.getInt(11),hops=c.getInt(12),limit=c.getInt(13);
        if(v<1||state<0||state>=State.values().length||copies<1||copies>MAX_LOCAL_COPIES||attempts<0||state==0&&(terminal!=0)||state!=0&&(terminal==0||pending!=null))throw unavailable();byte[] clear=unprotect(packetAad(key,opKey,pending,v,state,copies,expiry,stored,terminal,next,attempts,priority,hops,limit),c.getBlob(14),MAX_PACKET_DATA);
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(clear))){int code=in.readUnsignedByte();if(code>=Origin.values().length)throw unavailable();Origin origin=Origin.values()[code];String op=null,message=null;if(origin==Origin.LOCAL_OUTBOUND){op=opaque(in.readUTF(),256);message=opaque(in.readUTF(),128);}byte[] exact=readBytes(in,DtnWire.MAX_OUTER_BYTES);DtnWire.Outer outer=DtnWire.decodeOuter(exact);
            if(!key.equals(index("packet",outer.packetId))||!Objects.equals(opKey,op==null?null:index("operation",op))||expiry!=outer.expiresAtMillis||priority!=outer.priority.ordinal()||hops!=outer.hopsUsed||limit!=outer.initialHopLimit||copies>Math.min(MAX_LOCAL_COPIES,outer.copiesRemaining)||origin==Origin.LOCAL_OUTBOUND&&(hops!=0||outer.copiesRemaining>MAX_LOCAL_COPIES)||origin==Origin.CARRIED_REPLICA&&hops<1)throw unavailable();
            return new Packet(key,opKey,pending,v,origin,op,message,exact,outer,stored,State.values()[state],copies,terminal,next,attempts);
        }finally{Arrays.fill(clear,(byte)0);}
    }
    private Packet byKey(String key)throws Exception{try(Cursor c=db.rawQuery("SELECT "+PACKET_COLS+" FROM packets WHERE pk=?",new String[]{key})){return c.moveToFirst()?packetRow(c):null;}}
    public Packet read(String packetId)throws Exception{check();Packet p=byKey(index("packet",opaque(packetId,128)));if(p!=null)pendingFor(p);return p;}
    private Packet requirePacket(String key)throws Exception{Packet p=byKey(key);if(p==null)throw new Conflict();return p;}
    private byte[] packetPayload(Packet p,String pending,long version,State state,int copies,long terminal,long next,int attempts)throws Exception{byte[] clear=packPacket(p.origin,p.operationId,p.messageId,p.exact);try{return protect(packetAad(p.key,p.opKey,pending,version,state.ordinal(),copies,p.expiresAtMillis,p.storedAtMillis,terminal,next,attempts,p.priority.ordinal(),p.hopsUsed,p.initialHopLimit),clear);}finally{Arrays.fill(clear,(byte)0);}}
    private void updatePacket(Packet p,String pending,State state,int copies,long terminal,long next,int attempts)throws Exception{if(p.version==Long.MAX_VALUE||copies<1||copies>p.copiesRemaining)throw new Conflict();byte[] sealed=packetPayload(p,pending,p.version+1,state,copies,terminal,next,attempts);db.execSQL("UPDATE packets SET pending=?,version=?,state=?,copies=?,terminal=?,next_attempt=?,attempts=?,payload=? WHERE pk=? AND version=?",new Object[]{pending,p.version+1,state.ordinal(),copies,terminal,next,attempts,sealed,p.key,p.version});changed();}
    private Packet insertPacket(Origin origin,String op,String message,byte[] exact,DtnWire.Outer outer,long now)throws Exception{String key=index("packet",outer.packetId),opKey=op==null?null:index("operation",op);int copies=Math.min(MAX_LOCAL_COPIES,outer.copiesRemaining);Packet p=new Packet(key,opKey,null,1,origin,op,message,exact,outer,now,State.QUEUED,copies,0,now,0);byte[] sealed=packetPayload(p,null,1,State.QUEUED,copies,0,now,0);capacity(sealed.length,true,false);db.execSQL("INSERT INTO packets VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",new Object[]{key,opKey,null,1,0,copies,outer.expiresAtMillis,now,0,now,0,outer.priority.ordinal(),outer.hopsUsed,outer.initialHopLimit,sealed});return requirePacket(key);}
    private static DtnWire.Outer validateSource(byte[] exact,long now,boolean local){if(exact==null||exact.length<1||exact.length>DtnWire.MAX_OUTER_BYTES)throw bad();DtnWire.Outer p=DtnWire.decodeOuter(exact);time(now);if(p.expiredAt(now)||p.expiresAtMillis-now>TTL_MS||local&&(p.hopsUsed!=0||p.copiesRemaining>MAX_LOCAL_COPIES)||!local&&p.hopsUsed<1)throw bad();return p;}
    /** Local application commits exact validated outer bytes before any radio transfer. Correlation is encrypted, never wire. */
    public Packet putLocalOutbound(String operationId,String messageId,String packetId,byte[] exactOuterBytes,long now)throws Exception{
        check();opaque(operationId,256);opaque(messageId,128);opaque(packetId,128);byte[] exact=exactOuterBytes==null?null:exactOuterBytes.clone();DtnWire.Outer outer=validateSource(exact,now,true);if(!packetId.equals(outer.packetId))throw new Conflict();return tx(()->{String key=index("packet",packetId),op=index("operation",operationId);Packet old=byKey(key);if(old!=null){if(old.origin!=Origin.LOCAL_OUTBOUND||!operationId.equals(old.operationId)||!messageId.equals(old.messageId)||!MessageDigest.isEqual(old.exact,exact))throw new Conflict();return old;}if(number("SELECT COUNT(*) FROM packets WHERE op=?",new String[]{op})!=0)throw new Conflict();return insertPacket(Origin.LOCAL_OUTBOUND,operationId,messageId,exact,outer,now);});
    }
    private static String opportunity(DtnNearbySession link,boolean outbound){if(link==null||link.recipientAuthorized()||link.gatewayAuthorized()||outbound&&!link.remoteCanStoreCarry())throw bad();String fp=link.remoteFingerprint();if(fp==null||!fp.matches("[A-Za-z0-9_-]{43}"))throw bad();return "nearby:"+fp;}
    private Prepared transferRow(Cursor c)throws Exception{
        String key=c.getString(0),pk=c.getString(1),peer=c.getString(2);int state=c.getInt(3),before=c.getInt(4),grant=c.getInt(5),retain=c.getInt(6);long prepared=c.getLong(7),completed=c.getLong(8);
        if(state<0||state>=TransferState.values().length||before<2||before>MAX_LOCAL_COPIES||grant!=before/2||retain!=before-grant||state==0&&completed!=0||state!=0&&completed<prepared)throw unavailable();byte[] clear=unprotect(transferAad(key,pk,peer,state,before,grant,retain,prepared,completed),c.getBlob(9),MAX_TRANSFER_DATA);
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(clear))){String tx=opaque(in.readUTF(),256),packet=opaque(in.readUTF(),128),opportunity=in.readUTF();byte[] frame=readBytes(in,DtnWire.MAX_LINK_CLEAR_BYTES);DtnWire.PeerFrame decoded=DtnWire.decodeFrame(frame);if(!(decoded instanceof DtnWire.Transfer))throw unavailable();DtnWire.Transfer t=(DtnWire.Transfer)decoded;
            if(!opportunity.matches("nearby:[A-Za-z0-9_-]{43}")||!key.equals(index("tx",tx))||!pk.equals(index("packet",packet))||!peer.equals(index("peer",opportunity))||!tx.equals(t.transmissionId)||!packet.equals(t.packetId)||t.destinationNodeDomain!=null||!MessageDigest.isEqual(frame,DtnWire.encodeFrame(t)))throw unavailable();return new Prepared(key,pk,peer,tx,packet,opportunity,frame,before,grant,retain,prepared,completed,TransferState.values()[state]);
        }finally{Arrays.fill(clear,(byte)0);}
    }
    private Prepared byTransferKey(String key)throws Exception{try(Cursor c=db.rawQuery("SELECT "+TRANSFER_COLS+" FROM transfers WHERE tk=?",new String[]{key})){return c.moveToFirst()?transferRow(c):null;}}
    public Prepared readTransfer(String transmissionId)throws Exception{check();return byTransferKey(index("tx",opaque(transmissionId,256)));}
    private Prepared requireTransfer(String key)throws Exception{Prepared t=byTransferKey(key);if(t==null)throw new Conflict();return t;}
    private void validatePrepared(Packet p,Prepared t)throws Exception{if(t.state!=TransferState.PREPARED||p.state!=State.QUEUED||!Objects.equals(p.pending,t.key)||!p.key.equals(t.packetKey)||!p.packetId.equals(t.packetId)||p.copiesRemaining!=t.copiesBefore)throw new Conflict();DtnWire.Transfer frame=(DtnWire.Transfer)DtnWire.decodeFrame(t.frame);DtnWire.Outer outer=DtnWire.decodeOuter(frame.outerBytes());if(!MessageDigest.isEqual(p.outer.immutableFingerprint(),outer.immutableFingerprint())||outer.hopsUsed!=p.hopsUsed+1||outer.copiesRemaining!=t.copiesGranted)throw new Conflict();}
    private Prepared pendingFor(Packet p)throws Exception{if(p.pending==null){if(number("SELECT COUNT(*) FROM transfers WHERE pk=? AND state=0",new String[]{p.key})!=0)throw new Conflict();return null;}Prepared t=requireTransfer(p.pending);validatePrepared(p,t);return t;}
    private boolean acceptedPeer(Packet p,String peer)throws Exception{try(Cursor c=db.rawQuery("SELECT "+TRANSFER_COLS+" FROM transfers WHERE pk=? AND peer=? AND state=1",new String[]{p.key,peer})){if(!c.moveToFirst())return false;Prepared t=transferRow(c);return t.state==TransferState.ACCEPTED&&t.packetKey.equals(p.key)&&t.peerKey.equals(peer);}}
    private static boolean fitsLink(byte[] f){return f.length<=DtnWire.MAX_LINK_CLEAR_BYTES&&((long)f.length+30)/3*4+128<=DtnNearbySession.MAX_PROTECTED_BYTES;}
    /** Original nearby opportunity ID is nearby:<authenticated device fingerprint>. Never plan
     * recipient, destination or gateway handoff. A prepared copy blocks another peer until expiry
     * or confirmed ACK; a missing/ambiguous ACK does not release its pending reservation. */
    public Prepared prepareOrResume(String packetId,DtnNearbySession link,long now)throws Exception{check();String op=opportunity(link,true),peer=index("peer",op);time(now);return tx(()->{
        Packet p=requirePacket(index("packet",opaque(packetId,128)));Prepared pending=pendingFor(p);if(p.state!=State.QUEUED)return null;if(p.expiresAtMillis<=now){terminal(p,State.EXPIRED,Math.max(now,p.storedAtMillis));return null;}
        if(pending!=null){if(!pending.peerKey.equals(peer)||!pending.opportunityId.equals(op))throw new Conflict();return p.nextAttemptAtMillis<=now?pending:null;}
        if(!p.eligible(now)||acceptedPeer(p,peer))return null;int grant=p.copiesRemaining/2,retain=p.copiesRemaining-grant;String txId="dtn_tx_"+UUID.randomUUID().toString().replace("-","");String tk=index("tx",txId);long prepared=Math.max(now,p.storedAtMillis);
        byte[] outer=DtnWire.encodeOuter(p.outer.nextHop(grant)),frame=DtnWire.encodeFrame(new DtnWire.Transfer(txId,outer,null));if(!fitsLink(frame))return null;
        byte[] clear=packTransfer(txId,p.packetId,op,frame),sealed;try{sealed=protect(transferAad(tk,p.key,peer,0,p.copiesRemaining,grant,retain,prepared,0),clear);}finally{Arrays.fill(clear,(byte)0);}capacity(sealed.length,false,true);
        db.execSQL("INSERT INTO transfers VALUES(?,?,?,?,?,?,?,?,?,?)",new Object[]{tk,p.key,peer,0,p.copiesRemaining,grant,retain,prepared,0,sealed});updatePacket(p,tk,State.QUEUED,p.copiesRemaining,0,p.nextAttemptAtMillis,p.attemptCount);return requireTransfer(tk);
    });}
    public List<Prepared> preparedTransfers(int limit)throws Exception{check();if(limit<1||limit>MAX_PAGE)throw bad();if(number("SELECT COUNT(*) FROM packets p LEFT JOIN transfers t ON t.tk=p.pending AND t.pk=p.pk AND t.state=0 WHERE p.pending IS NOT NULL AND t.tk IS NULL",null)!=0)throw new Conflict();List<Prepared> result=new ArrayList<>();try(Cursor c=db.rawQuery("SELECT "+TRANSFER_COLS+" FROM transfers WHERE state=0 ORDER BY prepared,tk LIMIT ?",new String[]{Integer.toString(limit)})){while(c.moveToNext()){Prepared t=transferRow(c);validatePrepared(requirePacket(t.packetKey),t);result.add(t);}}return Collections.unmodifiableList(result);}
    /** Return only eligible packet snapshots. No new planning while an exact prepared transfer exists. */
    public List<Packet> eligible(long now,int limit)throws Exception{check();time(now);if(limit<1||limit>MAX_PAGE)throw bad();List<Packet> result=new ArrayList<>();try(Cursor c=db.rawQuery("SELECT "+PACKET_COLS+" FROM packets WHERE state=0 AND pending IS NULL AND expires>? AND next_attempt<=? AND copies>1 AND hops<hop_limit ORDER BY priority DESC,next_attempt,stored,pk LIMIT ?",new String[]{Long.toString(now),Long.toString(now),Integer.toString(limit)})){while(c.moveToNext()){Packet p=packetRow(c);if(p.eligible(now)&&pendingFor(p)==null)result.add(p);}}return Collections.unmodifiableList(result);}
    /** Exact authenticated peer-specific pending reservations, avoiding starvation by unrelated peers. */
    public List<Prepared> preparedForPeer(DtnNearbySession link,long now,int limit)throws Exception{
        check();time(now);if(limit<1||limit>MAX_PAGE)throw bad();String op=opportunity(link,true),peer=index("peer",op);
        if(number("SELECT COUNT(*) FROM packets p LEFT JOIN transfers t ON t.tk=p.pending AND t.pk=p.pk AND t.state=0 WHERE p.pending IS NOT NULL AND t.tk IS NULL",null)!=0)throw new Conflict();
        List<Prepared> result=new ArrayList<>();try(Cursor c=db.rawQuery("SELECT "+TRANSFER_COLS+" FROM transfers WHERE state=0 AND peer=? ORDER BY prepared,tk LIMIT ?",new String[]{peer,Integer.toString(MAX_TRANSFERS)})){
            while(c.moveToNext()&&result.size()<limit){Prepared t=transferRow(c);Packet p=requirePacket(t.packetKey);validatePrepared(p,t);
                if(!t.opportunityId.equals(op))throw new Conflict();if(p.expiresAtMillis>now&&p.nextAttemptAtMillis<=now)result.add(t);
            }
        }return Collections.unmodifiableList(result);
    }
    /** Bounded full eligible scan validates authenticated ledger and skips
     * accepted same-peer rows and actual frames too large for protected link. */
    public List<Packet> eligibleForPeer(DtnNearbySession link,long now,int limit)throws Exception{
        check();time(now);if(limit<1||limit>MAX_PAGE)throw bad();String peer=index("peer",opportunity(link,true));List<Packet> result=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT "+PACKET_COLS+" FROM packets WHERE state=0 AND pending IS NULL AND expires>? AND next_attempt<=? AND copies>1 AND hops<hop_limit ORDER BY priority DESC,next_attempt,stored,pk LIMIT ?",new String[]{Long.toString(now),Long.toString(now),Integer.toString(MAX_PACKETS)})){
            while(c.moveToNext()&&result.size()<limit){Packet p=packetRow(c);if(!p.eligible(now)||pendingFor(p)!=null||acceptedPeer(p,peer))continue;
                int grant=p.copiesRemaining/2;byte[] outer=DtnWire.encodeOuter(p.outer.nextHop(grant)),frame=null;try{
                    // Size projection only, same UUID length as actual prepare; never persisted or sent.
                    frame=DtnWire.encodeFrame(new DtnWire.Transfer("dtn_tx_00000000000000000000000000000000",outer,null));if(fitsLink(frame))result.add(p);
                }finally{Arrays.fill(outer,(byte)0);if(frame!=null)Arrays.fill(frame,(byte)0);}
            }
        }return Collections.unmodifiableList(result);
    }
    /** Non-sensitive authenticated status projection. Copy/packet counts are
     * custody only; no addresses, packet IDs or delivery claim. */
    public static final class Summary {
        public final int queued,prepared,expired,cancelled,localOutbound,carriedReplica,queuedCopies;
        private Summary(int q,int p,int e,int c,int l,int r,int copies){queued=q;prepared=p;expired=e;cancelled=c;localOutbound=l;carriedReplica=r;queuedCopies=copies;}
    }
    public Summary summary()throws Exception{
        check();int queued=0,prepared=0,expired=0,cancelled=0,local=0,carried=0,copies=0,rows=0;
        try(Cursor c=db.rawQuery("SELECT "+PACKET_COLS+" FROM packets ORDER BY pk LIMIT ?",new String[]{Integer.toString(MAX_PACKETS+1)})){
            while(c.moveToNext()){if(++rows>MAX_PACKETS)throw unavailable();Packet p=packetRow(c);Prepared t=pendingFor(p);if(t!=null)prepared++;
                if(p.state==State.QUEUED){queued++;copies+=p.copiesRemaining;if(p.origin==Origin.LOCAL_OUTBOUND)local++;else carried++;}
                else if(p.state==State.EXPIRED)expired++;else if(p.state==State.CANCELLED_LOCAL)cancelled++;
            }
        }return new Summary(queued,prepared,expired,cancelled,local,carried,copies);
    }
    /** Only this method authorizes same-process actual protected send. ACK is rejected unless this
     * exact prepared frame was emitted through the actual authenticated link instance. */
    public byte[] protectPrepared(Prepared supplied,DtnNearbySession link,long now)throws Exception{
        check();time(now);if(supplied==null||flights.containsKey(link))throw new Conflict();String op=opportunity(link,true);Prepared actual=requireTransfer(index("tx",supplied.transmissionId));Packet p=requirePacket(actual.packetKey);validatePrepared(p,actual);if(p.expiresAtMillis<=now||now<p.nextAttemptAtMillis||!actual.opportunityId.equals(op)||!MessageDigest.isEqual(actual.frame,supplied.frame))throw new Conflict();for(Prepared f:flights.values())if(f.key.equals(actual.key))throw new Conflict();check();
        try{byte[] sealed=link.sendTransfer((DtnWire.Transfer)DtnWire.decodeFrame(actual.frame));check();flights.put(link,actual);return sealed;}catch(RuntimeException failure){link.close();throw failure;}
    }
    /** Disconnect is ambiguous, not failure/release. Exact persisted frame remains pending. */
    public void abandonLink(DtnNearbySession link){checkLease();if(link!=null){flights.remove(link);link.close();}}
    /** Optional local retry backoff after transport loss. No terminal failure, no release/refund,
     * no fresh transmission ID. Delay is scheduler-local and capped to the immutable TTL. */
    public void deferAndAbandonLink(DtnNearbySession link,long observedNow,long retryAt)throws Exception{
        check();time(observedNow);time(retryAt);if(retryAt<observedNow)throw bad();Prepared sent=flights.get(link);try{if(sent!=null)tx(()->{Prepared t=requireTransfer(sent.key);Packet p=requirePacket(t.packetKey);validatePrepared(p,t);long observed=Math.max(observedNow,t.preparedAtMillis);if(p.expiresAtMillis<=observed)terminal(p,State.EXPIRED,observed);else{if(p.attemptCount==Integer.MAX_VALUE)throw unavailable();updatePacket(p,t.key,p.state,p.copiesRemaining,0,Math.min(p.expiresAtMillis,Math.max(retryAt,observed)),p.attemptCount+1);}return null;});}finally{abandonLink(link);}
    }
    private void terminalTransfer(Prepared t,TransferState state,long completed)throws Exception{byte[] clear=packTransfer(t.transmissionId,t.packetId,t.opportunityId,t.frame),sealed;try{sealed=protect(transferAad(t.key,t.packetKey,t.peerKey,state.ordinal(),t.copiesBefore,t.copiesGranted,t.copiesRetained,t.preparedAtMillis,completed),clear);}finally{Arrays.fill(clear,(byte)0);}db.execSQL("UPDATE transfers SET state=?,completed=?,payload=? WHERE tk=? AND state=0",new Object[]{state.ordinal(),completed,sealed,t.key});changed();}
    private void terminal(Packet p,State state,long now)throws Exception{Prepared t=pendingFor(p);if(t!=null)terminalTransfer(t,TransferState.CANCELLED,Math.max(now,t.preparedAtMillis));updatePacket(p,null,state,p.copiesRemaining,now,p.nextAttemptAtMillis,p.attemptCount);}
    /** Consume actual AEAD-authenticated HopAck only on the exact prepared link/tx/packet. Peer
     * acceptedAt is informational: durable state uses local observed clock, clamped to prepare. */
    public AckResult receiveProtectedAck(DtnNearbySession link,byte[] protectedAck,long observedNow)throws Exception{
        check();time(observedNow);Prepared emitted=flights.get(link);if(emitted==null||!emitted.opportunityId.equals(opportunity(link,true)))throw new Conflict();
        try{DtnWire.HopAck ack=link.receiveAck(protectedAck);if(!emitted.transmissionId.equals(ack.transmissionId)||!emitted.packetId.equals(ack.packetId))throw new Conflict();check();long observed=Math.max(observedNow,emitted.preparedAtMillis);
            return tx(()->{Prepared t=requireTransfer(emitted.key);if(!t.opportunityId.equals(emitted.opportunityId)||!MessageDigest.isEqual(t.frame,emitted.frame))throw new Conflict();Packet p=requirePacket(t.packetKey);if(t.state==TransferState.ACCEPTED)return new AckResult(AckStatus.ALREADY_ACCEPTED,p,t);validatePrepared(p,t);if(p.expiresAtMillis<=observed){terminal(p,State.EXPIRED,observed);return new AckResult(AckStatus.EXPIRED,requirePacket(p.key),requireTransfer(t.key));}
                terminalTransfer(t,TransferState.ACCEPTED,observed);updatePacket(p,null,State.QUEUED,t.copiesRetained,0,observed,p.attemptCount);return new AckResult(AckStatus.HOP_ACCEPTED,requirePacket(p.key),requireTransfer(t.key));});
        }catch(Exception|Error failure){link.close();throw failure;}finally{flights.remove(link);}
    }
    /** Receive only through authenticated link, exact first replica wins. Optional untrusted
     * destinationNodeDomain is ignored (not persisted or used as a route authorization). ACK
     * emitted only after durable transaction, and only hop-local. */
    public Intake receiveProtectedTransfer(DtnNearbySession link,byte[] protectedTransfer,long now)throws Exception{
        check();time(now);opportunity(link,false);if(flights.containsKey(link))throw new Conflict();try{DtnWire.Transfer t=link.receiveTransfer(protectedTransfer);byte[] exact=t.outerBytes();DtnWire.Outer outer=validateSource(exact,now,false);check();final boolean[] duplicate={false};Packet p=tx(()->{String key=index("packet",outer.packetId);Packet old=byKey(key);if(old!=null){if(!MessageDigest.isEqual(old.outer.immutableFingerprint(),outer.immutableFingerprint()))throw new Conflict();duplicate[0]=true;return old;}return insertPacket(Origin.CARRIED_REPLICA,null,null,exact,outer,now);});
            check();byte[] ack=link.sendAck(new DtnWire.HopAck(t.transmissionId,t.packetId,now,duplicate[0]));check();return new Intake(duplicate[0]?Disposition.DUPLICATE:Disposition.ACCEPTED,p.copiesRemaining,p.storedAtMillis,ack);
        }catch(Exception|Error failure){link.close();throw failure;}
    }
    /** Explicit local owner cancellation only. Cannot retract an already accepted remote copy. */
    public Packet cancelLocal(String packetId,long now)throws Exception{check();time(now);return tx(()->{Packet p=requirePacket(index("packet",opaque(packetId,128)));if(p.origin!=Origin.LOCAL_OUTBOUND)throw new Conflict();if(p.state==State.QUEUED)terminal(p,p.expiresAtMillis<=now?State.EXPIRED:State.CANCELLED_LOCAL,Math.max(now,p.storedAtMillis));return requirePacket(p.key);});}
    public int expireDue(long now)throws Exception{check();time(now);return tx(()->{List<String> keys=new ArrayList<>();try(Cursor c=db.rawQuery("SELECT pk FROM packets WHERE state=0 AND expires<=?",new String[]{Long.toString(now)})){while(c.moveToNext())keys.add(c.getString(0));}for(String key:keys){Packet p=requirePacket(key);if(p.expiresAtMillis>now)throw new Conflict();terminal(p,State.EXPIRED,Math.max(now,p.storedAtMillis));}return keys.size();});}
    public int pruneTerminal(long now)throws Exception{check();time(now);return tx(()->{List<String> keys=new ArrayList<>();try(Cursor c=db.rawQuery("SELECT pk FROM packets WHERE state<>0 AND expires<=? AND terminal>0 AND terminal<=?",new String[]{Long.toString(now),Long.toString(now-TOMBSTONE_MS)})){while(c.moveToNext())keys.add(c.getString(0));}for(String key:keys){Packet p=requirePacket(key);if(p.state==State.QUEUED||p.expiresAtMillis>now||p.terminalAtMillis>now-TOMBSTONE_MS||p.pending!=null)throw new Conflict();db.execSQL("DELETE FROM packets WHERE pk=?",new Object[]{key});changed();}return keys.size();});}
    /** Maintenance never drops live packets. WAL truncation is optional after successful pruning. */
    public void checkpoint()throws Exception{check();try(Cursor c=db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)",null)){if(!c.moveToFirst()||c.getInt(0)!=0)throw unavailable();}}
    @Override public void close()throws IOException{checkLease();closed=true;for(DtnNearbySession link:flights.keySet())link.close();flights.clear();Arrays.fill(indexKey,(byte)0);try{db.close();}finally{try{lock.release();}finally{try{lockHandle.close();}finally{synchronized(ACTIVE_SCOPES){ACTIVE_SCOPES.remove(scopeLockKey);}}}}}
}
