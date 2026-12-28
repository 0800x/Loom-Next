/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;

import android.content.Context;
import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.KeyStore;
import java.util.*;

import static io.loom.next.session.ConversationOrganization.*;

/** One live instance on the EXISTING session worker; caller must hold the real
 * enrollment scope mutation barrier. No executor, no separate writer, and no
 * account/session secrets stored here. Every mutation is a persisted CAS. */
public final class ConversationOrganizationStore implements AutoCloseable {
    private static final int MAGIC=0x4c434f32, VERSION=2, MAX_BYTES=512*1024;
    // Refuse a second in-process open before opening another descriptor: POSIX
    // file locks can have process-wide close semantics on a shared inode.
    private static final Set<String> PROCESS_OWNERS=new HashSet<>();
    public static final class Scope {
        public final String nodeId,accountId,identityId;
        private final byte[] binding;
        final String namespace;
        public Scope(String node,String account,String identity){
            nodeId=scopePart(node);accountId=scopePart(account);identityId=scopePart(identity);
            try {
                ByteArrayOutputStream b=new ByteArrayOutputStream();DataOutputStream d=new DataOutputStream(b);
                d.writeUTF("LoomNextConversationOrganizationScope-v2");
                d.writeUTF(nodeId);d.writeUTF(accountId);d.writeUTF(identityId);d.flush();
                binding=MessageDigest.getInstance("SHA-256").digest(b.toByteArray());
            }catch(IOException|GeneralSecurityException impossible){throw new IllegalStateException(impossible);}
            StringBuilder h=new StringBuilder();for(byte x:binding)h.append(String.format(Locale.ROOT,"%02x",x&255));
            namespace="org-"+h.substring(0,32); // AAD binds the full digest.
        }
        private static String scopePart(String s){
            if(s==null||!s.matches("[A-Za-z0-9._:-]{1,256}"))throw new IllegalArgumentException("Invalid scope identifier");
            return s;
        }
    }
    /** Must be bound to the existing coordinator's current scope + generation;
     * not a UI-supplied boolean. Called before/after each read/write. */
    @FunctionalInterface public interface Guard { boolean current(Scope scope,long generation); }
    interface Vault {
        byte[] load() throws IOException,GeneralSecurityException;
        void save(byte[] b) throws IOException,GeneralSecurityException;
        boolean existingKey() throws IOException,GeneralSecurityException;
    }
    public static final class Snapshot {
        public final long revision;
        public final List<Folder> folders;
        public final Map<Key,Preference> preferences;
        private final UUID lease;
        private Snapshot(UUID lease,long revision,List<Folder> folders,Map<Key,Preference> prefs){
            this.lease=lease;this.revision=revision;
            this.folders=Collections.unmodifiableList(new ArrayList<>(folders));
            this.preferences=Collections.unmodifiableMap(new LinkedHashMap<>(prefs));
        }
        public List<Folder> recommendations(){return ConversationOrganization.recommendations(folders);}
        public Preference preference(Key key){return preferences.getOrDefault(key,Preference.DEFAULT);}
        public Folder folder(String id){for(Folder f:folders)if(f.id.equals(id))return f;throw new IllegalArgumentException("Folder not present");}
    }
    private final Scope scope;
    private final long generation;
    private final Guard guard;
    private final Thread worker;
    private final UUID lease=UUID.randomUUID();
    private final Vault vault;
    private final AutoCloseable ownership;
    private boolean closed,poisoned;
    private Snapshot state;
    private ConversationOrganizationStore(Scope scope,long gen,Guard guard,Vault vault,AutoCloseable own){
        this.scope=Objects.requireNonNull(scope);this.generation=gen;this.guard=Objects.requireNonNull(guard);
        this.vault=Objects.requireNonNull(vault);ownership=Objects.requireNonNull(own);worker=Thread.currentThread();
        if(gen<=0)throw new IllegalArgumentException("Invalid ownership generation");
    }
    public static ConversationOrganizationStore open(Context context,Scope scope,long generation,Guard guard) throws IOException,GeneralSecurityException{
        Objects.requireNonNull(scope);Objects.requireNonNull(guard);
        if(generation<=0||!guard.current(scope,generation))throw new SecurityException("Inactive conversation organization scope");
        StringBuilder full=new StringBuilder();for(byte x:scope.binding)full.append(String.format(Locale.ROOT,"%02x",x&255));
        KeystoreVault real=new KeystoreVault(context,scope.namespace,"LoomNextConversationOrganization-v2:"+full,MAX_BYTES);
        // Same per-scope lock across instances/processes. Held for lifetime on
        // existing session worker, alongside caller's account mutation lease.
        File lockFile=real.enrollmentLockFile();
        String path=lockFile.getCanonicalPath();
        synchronized(PROCESS_OWNERS){if(!PROCESS_OWNERS.add(path))throw new IOException("Conversation organization already owned");}
        RandomAccessFile handle=null;FileLock acquired;
        try{
            handle=new RandomAccessFile(lockFile,"rw");
            FileChannel channel=handle.getChannel();
            acquired=channel.tryLock();if(acquired==null)throw new IOException("Conversation organization already owned");
        }catch(IOException|RuntimeException e){
            // A close failure leaves the in-process reservation held. Do not
            // allow a second owner over uncertain lock custody.
            if(handle!=null)handle.close();
            synchronized(PROCESS_OWNERS){PROCESS_OWNERS.remove(path);}
            throw new IOException("Conversation organization already owned or unavailable",e);
        }
        final RandomAccessFile ownedHandle=handle;final FileLock lock=acquired;
        AutoCloseable owner=()->{
            try{lock.release();}finally{ownedHandle.close();}
            synchronized(PROCESS_OWNERS){PROCESS_OWNERS.remove(path);}
        };
        return openOwned(scope,generation,guard,new Vault(){
            public byte[] load() throws IOException,GeneralSecurityException{return real.load();}
            public void save(byte[] data)throws IOException,GeneralSecurityException{real.save(data);}
            public boolean existingKey()throws IOException,GeneralSecurityException{
                KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
                return ks.containsAlias("loom.next."+scope.namespace+".vault.v1");
            }
        },owner);
    }
    /** Test-only injection is package-private; production always uses KeystoreVault
     * and actual exclusive scope lock above. No second production storage path. */
    static ConversationOrganizationStore openOwned(Scope scope,long gen,Guard guard,Vault vault,AutoCloseable owner)throws IOException,GeneralSecurityException{
        ConversationOrganizationStore s=null;
        try{
            s=new ConversationOrganizationStore(scope,gen,guard,vault,owner);
            s.checkScope();
            byte[] data=vault.load();
            try{
                if(data==null){
                    // An existing AndroidKeyStore alias without its record is
                    // ambiguous (deletion/interrupted initial write); never
                    // silently replace it with defaults.
                    if(vault.existingKey())throw new IOException("Previously initialized organization record missing");
                    Snapshot initial=new Snapshot(s.lease,0,defaults(),Collections.emptyMap());
                    s.writeVerified(initial);
                    s.state=initial;
                }else{s.state=s.decode(data);}
            }finally{wipe(data);}
            s.checkScope();return s;
        }catch(IOException|GeneralSecurityException|RuntimeException e){
            try{if(s!=null)s.close();else owner.close();}catch(Exception ignored){}
            throw e;
        }
    }
    private void checkThread(){
        if(Thread.currentThread()!=worker)throw new IllegalStateException("Conversation organization belongs to session worker");
    }
    private void checkScope(){
        checkThread();
        if(closed||poisoned)throw new IllegalStateException("Conversation organization unavailable");
        try{
            if(!guard.current(scope,generation))throw new SecurityException("Stale conversation organization generation");
        }catch(RuntimeException e){poisoned=true;throw e;}
    }
    public Snapshot snapshot(){checkScope();return state;}
    private void requireBase(Snapshot base){
        checkScope();
        if(base==null||!lease.equals(base.lease)||base.revision!=state.revision||base!=state)
            throw new ConcurrentModificationException("Stale conversation organization snapshot");
    }
    private void verifySaved(Snapshot expected)throws IOException,GeneralSecurityException{
        byte[] wanted=encode(expected),saved=null;
        try{
            saved=vault.load();
            if(saved==null||!MessageDigest.isEqual(saved,wanted))throw new IOException("Conversation organization stale or corrupt record");
        }finally{wipe(wanted);wipe(saved);}
    }
    private void writeVerified(Snapshot next)throws IOException,GeneralSecurityException{
        checkScope();byte[] encoded=encode(next);
        try{
            vault.save(encoded);
            verifySaved(next);
            checkScope();
        }catch(IOException|GeneralSecurityException|RuntimeException e){poisoned=true;throw e;}
        finally{wipe(encoded);}
    }
    private Snapshot commit(Snapshot base,List<Folder> folders,Map<Key,Preference> prefs)throws IOException,GeneralSecurityException{
        requireBase(base);
        validate(folders,prefs);
        // Detect lost/changed authenticated record before CAS; no silent reset.
        try{verifySaved(base);checkScope();}
        catch(IOException|GeneralSecurityException|RuntimeException e){poisoned=true;throw e;}
        if(folders.equals(base.folders)&&prefs.equals(base.preferences))return base;
        if(base.revision==Long.MAX_VALUE)throw new IOException("Conversation organization revision exhausted");
        Snapshot next=new Snapshot(lease,base.revision+1,folders,prefs);
        writeVerified(next);state=next;return next;
    }
    private static void validate(List<Folder> folders,Map<Key,Preference> prefs){
        if(folders.isEmpty()||folders.size()>MAX_FOLDERS||!folders.get(0).equals(preset("all"))||prefs.size()>MAX_PREFERENCES)
            throw new IllegalArgumentException("Invalid conversation organization limits");
        Set<String> seen=new HashSet<>();
        for(Folder f:folders){
            if(!seen.add(f.id))throw new IllegalArgumentException("Duplicate folder");
            if(f.preset()){if(!f.equals(preset(f.id)))throw new IllegalArgumentException("Altered preset");}
            else if(!f.id.matches("custom-[0-9a-f]{32}"))throw new IllegalArgumentException("Invalid custom folder id");
        }
        for(Map.Entry<Key,Preference> e:prefs.entrySet())if(e.getKey()==null||e.getValue()==null||e.getValue().equals(Preference.DEFAULT))throw new IllegalArgumentException("Invalid local preference");
    }
    public Snapshot addPreset(Snapshot base,String id)throws IOException,GeneralSecurityException{
        requireBase(base);Folder f=preset(id);
        if(f.locked()||base.folders.stream().anyMatch(x->x.id.equals(id)))throw new IllegalArgumentException("Preset already present");
        List<Folder> next=new ArrayList<>(base.folders);next.add(f);
        return commit(base,next,base.preferences);
    }
    public Snapshot createCustom(Snapshot base,String name,Rules rules)throws IOException,GeneralSecurityException{
        requireBase(base);List<Folder> next=new ArrayList<>(base.folders);
        next.add(new Folder("custom-"+UUID.randomUUID().toString().replace("-",""),name,rules));
        return commit(base,next,base.preferences);
    }
    public Snapshot updateCustom(Snapshot base,String id,String name,Rules rules)throws IOException,GeneralSecurityException{
        requireBase(base);Folder old=base.folder(id);
        if(old.preset())throw new IllegalArgumentException("Preset cannot be edited");
        List<Folder> next=new ArrayList<>(base.folders);next.set(next.indexOf(old),new Folder(id,name,rules));
        return commit(base,next,base.preferences);
    }
    public Snapshot remove(Snapshot base,String id)throws IOException,GeneralSecurityException{
        requireBase(base);Folder f=base.folder(id);if(f.locked())throw new IllegalArgumentException("All Chats cannot be removed");
        List<Folder> next=new ArrayList<>(base.folders);next.remove(f);
        return commit(base,next,base.preferences);
    }
    /** Final-position index (0-based), not Flutter's intermediate drag index.
     * The UI adapter must convert its own drag offset. */
    public Snapshot move(Snapshot base,String id,int finalIndex)throws IOException,GeneralSecurityException{
        requireBase(base);Folder f=base.folder(id);
        if(f.locked()||finalIndex<=0||finalIndex>=base.folders.size())throw new IllegalArgumentException("All Chats remains first");
        List<Folder> next=new ArrayList<>(base.folders);next.remove(f);next.add(finalIndex,f);
        return commit(base,next,base.preferences);
    }
    /** Restoring folder defaults does not change archive/pin/mute/read-mark. */
    public Snapshot restoreDefaults(Snapshot base)throws IOException,GeneralSecurityException{return commit(base,defaults(),base.preferences);}
    /** Key must correspond to an actual currently authorized catalogue row;
     * caller passes typed row, not arbitrary synthetic UI identifier. */
    public Snapshot setPreference(Snapshot base,Conversation actual,Preference value)throws IOException,GeneralSecurityException{
        requireBase(base);Objects.requireNonNull(actual);Objects.requireNonNull(value);
        Map<Key,Preference> next=new LinkedHashMap<>(base.preferences);
        if(value.equals(Preference.DEFAULT))next.remove(actual.key);else next.put(actual.key,value);
        return commit(base,base.folders,next);
    }
    private static void wipe(byte[] b){if(b!=null)Arrays.fill(b,(byte)0);}
    private static final Comparator<Key> KEY_ORDER=Comparator.comparing((Key k)->k.kind).thenComparing(k->k.id);
    private byte[] encode(Snapshot s)throws IOException{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();DataOutputStream d=new DataOutputStream(bytes);
        d.writeInt(MAGIC);d.writeInt(VERSION);d.write(scope.binding);d.writeLong(s.revision);d.writeInt(s.folders.size());
        for(Folder f:s.folders){
            d.writeUTF(f.id);d.writeUTF(f.name);d.writeByte(f.rules.mask());d.writeByte((f.rules.unreadOnly?1:0)|(f.rules.pinnedOnly?2:0)|(f.rules.mutedOnly?4:0));
        }
        List<Key> keys=new ArrayList<>(s.preferences.keySet());keys.sort(KEY_ORDER);d.writeInt(keys.size());
        for(Key k:keys){Preference p=s.preferences.get(k);d.writeByte(k.kind.ordinal());d.writeUTF(k.id);d.writeByte(p.pin.ordinal());d.writeByte(p.mute.ordinal());
            d.writeByte((p.archived?1:0)|(p.markedUnread?2:0));d.writeLong(p.muteSetAt);d.writeLong(p.muteUntil);
        }
        d.flush();byte[] out=bytes.toByteArray();
        if(out.length>MAX_BYTES){wipe(out);throw new IOException("Conversation organization exceeds vault limit");}
        return out;
    }
    private Snapshot decode(byte[] data)throws IOException{
        if(data.length>MAX_BYTES)throw new IOException("Conversation organization record too large");
        try(DataInputStream d=new DataInputStream(new ByteArrayInputStream(data))){
            if(d.readInt()!=MAGIC||d.readInt()!=VERSION)throw new IOException("Unsupported conversation organization record");
            byte[] actual=new byte[32];d.readFully(actual);
            if(!MessageDigest.isEqual(actual,scope.binding))throw new IOException("Conversation organization scope mismatch");
            long revision=d.readLong();if(revision<0)throw new IOException("Invalid organization revision");
            int count=d.readInt();if(count<1||count>MAX_FOLDERS)throw new IOException("Invalid folder count");
            List<Folder> folders=new ArrayList<>();
            for(int i=0;i<count;i++){
                String id=d.readUTF(),name=d.readUTF();int mask=d.readUnsignedByte(),flags=d.readUnsignedByte();
                if((flags&~7)!=0)throw new IOException("Invalid folder flags");
                folders.add(new Folder(id,name,new Rules(mask,(flags&1)!=0,(flags&2)!=0,(flags&4)!=0)));
            }
            int size=d.readInt();if(size<0||size>MAX_PREFERENCES)throw new IOException("Invalid preference count");
            Map<Key,Preference> prefs=new LinkedHashMap<>();
            for(int i=0;i<size;i++){
                Key k=new Key(Kind.values()[d.readUnsignedByte()],d.readUTF());
                Pin pin=Pin.values()[d.readUnsignedByte()];Mute mute=Mute.values()[d.readUnsignedByte()];int flags=d.readUnsignedByte();
                if((flags&~3)!=0)throw new IOException("Invalid preference flags");
                Preference p=new Preference(pin,mute,(flags&1)!=0,(flags&2)!=0,d.readLong(),d.readLong());
                if(prefs.put(k,p)!=null)throw new IOException("Duplicate conversation preference");
            }
            if(d.read()!=-1)throw new IOException("Trailing conversation organization data");
            validate(folders,prefs);Snapshot s=new Snapshot(lease,revision,folders,prefs);
            byte[] canonical=encode(s);
            try{if(!MessageDigest.isEqual(data,canonical))throw new IOException("Noncanonical conversation organization record");}
            finally{wipe(canonical);}
            return s;
        }catch(IllegalArgumentException|IndexOutOfBoundsException e){throw new IOException("Invalid conversation organization record",e);}
    }
    @Override public void close()throws IOException{
        checkThread();
        if(closed)return;closed=true;state=null;
        try{ownership.close();}catch(Exception e){throw new IOException("Conversation organization scope release unconfirmed",e);}
    }
}
