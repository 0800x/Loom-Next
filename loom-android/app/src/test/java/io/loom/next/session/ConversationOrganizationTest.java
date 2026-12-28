/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;

import org.junit.Test;
import java.io.*;
import java.nio.file.*;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import static org.junit.Assert.*;
import static io.loom.next.session.ConversationOrganization.*;

public class ConversationOrganizationTest {
    private static final ConversationOrganizationStore.Scope SCOPE=new ConversationOrganizationStore.Scope("node:one","acct_one","id:one");
    private static final Rules DIRECT_UNREAD=new Rules(EnumSet.of(Kind.DIRECT),true,false,false);
    private static Conversation c(Kind k,String id,int unread,boolean p,boolean m,long t,long o){return new Conversation(new Key(k,id),unread,p,m,t,o);}
    private static final Conversation ALICE=c(Kind.DIRECT,"conv_a",0,false,false,200,1);
    private static final Conversation BOB=c(Kind.DIRECT,"conv_b",4,false,false,100,2);
    private static final Conversation GROUP=c(Kind.GROUP,"grp_c",3,true,false,0,9);
    private static final Conversation SELF=c(Kind.SELF,"self",0,false,false,0,0);
    /** Test-only actual encrypted disk adapter using JCE. Production uses
     * Android Keystore and AtomicFile. No plaintext on disk in this fixture. */
    private static final class JceVault implements ConversationOrganizationStore.Vault {
        final Path file;final SecretKey key; final SecureRandom rng=new SecureRandom();boolean failAfterSave;int writes;
        JceVault(Path dir)throws GeneralSecurityException{file=dir.resolve("organization.enc");KeyGenerator g=KeyGenerator.getInstance("AES");g.init(256);key=g.generateKey();}
        public void save(byte[] b)throws IOException,GeneralSecurityException{
            byte[] nonce=new byte[12];rng.nextBytes(nonce);Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key,new GCMParameterSpec(128,nonce));cipher.updateAAD("test-org".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            byte[] crypt=cipher.doFinal(b);Path tmp=file.resolveSibling("tmp");
            try(OutputStream out=Files.newOutputStream(tmp)){out.write(nonce);out.write(crypt);}
            Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);writes++;
            if(failAfterSave)throw new IOException("fixture post-save failure");
        }
        public boolean existingKey(){return writes>0;}
        public byte[] load()throws IOException,GeneralSecurityException{
            if(!Files.exists(file))return null;byte[] blob=Files.readAllBytes(file);
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,blob,0,12));
            cipher.updateAAD("test-org".getBytes(java.nio.charset.StandardCharsets.UTF_8));return cipher.doFinal(blob,12,blob.length-12);
        }
    }
    private static ConversationOrganizationStore open(JceVault vault,AtomicBoolean live,long generation)throws Exception{
        return ConversationOrganizationStore.openOwned(SCOPE,generation,(s,g)->live.get(),vault,()->{});
    }
    @Test public void exactFolderRulesAndSearchAfterPredicate(){
        Map<Key,Preference> local=new HashMap<>();
        local.put(ALICE.key,Preference.DEFAULT.markedUnread(true).pin(Pin.ON));
        local.put(GROUP.key,Preference.DEFAULT.archive(true));
        Folder custom=new Folder("custom-0123456789abcdef0123456789abcdef","Local",DIRECT_UNREAD);
        List<Key> searched=new ArrayList<>();
        List<Row> selected=select(Arrays.asList(BOB,SELF,GROUP,ALICE),local,custom,ArchiveView.ACTIVE,Clock.unknown(),c->{searched.add(c.key);return true;});
        assertEquals(Arrays.asList(BOB.key,ALICE.key),searched);assertEquals(2,selected.size());
        assertEquals(ALICE.key,selected.get(0).conversation.key);assertTrue(selected.get(0).markedUnread);
        assertEquals(0,selected.get(0).conversation.authoritativeUnreadCount);assertEquals(4,selected.get(1).conversation.authoritativeUnreadCount);
        assertEquals(3,select(Arrays.asList(BOB,SELF,GROUP,ALICE),local,preset("personal"),ArchiveView.ACTIVE,Clock.unknown(),x->true).size());
        assertEquals(1,select(Arrays.asList(BOB,SELF,GROUP,ALICE),local,preset("all"),ArchiveView.ARCHIVED,Clock.unknown(),x->true).size());
        assertEquals(0,select(Collections.singletonList(c(Kind.DIRECT,"unknown", -1,false,false,0,0)),local,preset("unread"),ArchiveView.ALL,Clock.unknown(),x->true).size());
    }
    @Test public void timedMuteConservativeAndPinOverrides(){
        Preference p=Preference.DEFAULT.muteFor(Clock.known(1000),500);
        assertTrue(p.muted(ALICE,Clock.unknown()));assertTrue(p.muted(ALICE,Clock.known(900)));
        assertTrue(p.muted(ALICE,Clock.known(1499)));assertFalse(p.muted(ALICE,Clock.known(1500)));
        assertFalse(p.pin(Pin.OFF).pinned(GROUP));assertTrue(Preference.DEFAULT.pinned(GROUP));
        assertTrue(p.mute(Mute.PERMANENT).muted(ALICE,Clock.known(900000)));
        assertFalse(p.mute(Mute.OFF).muted(c(Kind.DIRECT,"x",0,false,true,0,0),Clock.unknown()));
        assertThrows(IllegalArgumentException.class,()->p.muteFor(Clock.unknown(),1000));
    }
    @Test public void canonicalEncryptedRestartAndStaleCas()throws Exception{
        Path dir=Files.createTempDirectory("loom-org-test");JceVault v=new JceVault(dir);AtomicBoolean live=new AtomicBoolean(true);
        ConversationOrganizationStore.Snapshot old;
        try(ConversationOrganizationStore s=open(v,live,1)){
            old=s.snapshot();assertEquals(1,old.folders.size());assertEquals(5,old.recommendations().size());
            ConversationOrganizationStore.Snapshot a=s.addPreset(old,"personal");
            assertThrows(ConcurrentModificationException.class,()->s.addPreset(old,"groups"));
            a=s.createCustom(a,"فارسی خصوصی",DIRECT_UNREAD);
            String id=a.folders.get(2).id; a=s.move(a,id,1);a=s.updateCustom(a,id,"private folder",DIRECT_UNREAD);
            a=s.setPreference(a,ALICE,Preference.DEFAULT.pin(Pin.ON).archive(true).markedUnread(true).muteFor(Clock.known(1000),500));
            assertEquals(5,a.revision); assertEquals(3,a.folders.size());assertEquals("private folder",a.folders.get(1).name);
            assertFalse(new String(Files.readAllBytes(v.file),java.nio.charset.StandardCharsets.ISO_8859_1).contains("private folder"));
            assertFalse(new String(Files.readAllBytes(v.file),java.nio.charset.StandardCharsets.ISO_8859_1).contains("conv_a"));
        }
        try(ConversationOrganizationStore s=open(v,live,2)){
            assertThrows(ConcurrentModificationException.class,()->s.addPreset(old,"groups"));
            ConversationOrganizationStore.Snapshot a=s.snapshot();assertEquals(5,a.revision);assertTrue(a.preference(ALICE.key).archived);
            assertTrue(a.preference(ALICE.key).markedUnread);assertEquals(1500,a.preference(ALICE.key).muteUntil);
            a=s.restoreDefaults(a);assertEquals(1,a.folders.size());assertTrue(a.preference(ALICE.key).archived);
            a=s.setPreference(a,ALICE,Preference.DEFAULT);assertTrue(a.preferences.isEmpty());
        }
    }
    @Test public void lockAllAndLimitAndImmutableSnapshots()throws Exception{
        JceVault v=new JceVault(Files.createTempDirectory("loom-org-limit"));AtomicBoolean live=new AtomicBoolean(true);
        try(ConversationOrganizationStore s=open(v,live,1)){
            for(int i=1;i<MAX_FOLDERS;i++)s.createCustom(s.snapshot(),"F"+i,DIRECT_UNREAD);
            assertEquals(MAX_FOLDERS,s.snapshot().folders.size());int writes=v.writes;
            assertThrows(IllegalArgumentException.class,()->s.createCustom(s.snapshot(),"overflow",DIRECT_UNREAD));
            assertThrows(IllegalArgumentException.class,()->s.remove(s.snapshot(),"all"));
            assertThrows(IllegalArgumentException.class,()->s.move(s.snapshot(),"all",1));
            assertThrows(IllegalArgumentException.class,()->s.updateCustom(s.snapshot(),"all","bad",DIRECT_UNREAD));
            assertThrows(UnsupportedOperationException.class,()->s.snapshot().folders.clear());
            assertEquals(writes,v.writes);
        }
    }
    @Test public void uncertainSaveAndCorruptionDoNotReset()throws Exception{
        JceVault v=new JceVault(Files.createTempDirectory("loom-org-fault"));AtomicBoolean live=new AtomicBoolean(true);
        try(ConversationOrganizationStore s=open(v,live,1)){
            v.failAfterSave=true;
            assertThrows(IOException.class,()->s.addPreset(s.snapshot(),"muted"));
            assertThrows(IllegalStateException.class,s::snapshot);
        }
        v.failAfterSave=false;
        try(ConversationOrganizationStore s=open(v,live,2)){assertEquals("muted",s.snapshot().folders.get(1).id);assertEquals(1,s.snapshot().revision);}
        byte[] cipher=Files.readAllBytes(v.file);cipher[cipher.length-1]^=1;Files.write(v.file,cipher);int writes=v.writes;
        assertThrows(GeneralSecurityException.class,()->open(v,live,3));assertEquals(writes,v.writes);assertArrayEquals(cipher,Files.readAllBytes(v.file));
    }
    @Test public void wrongScopeGenerationThreadAndMissingRecordFailClosed()throws Exception{
        JceVault v=new JceVault(Files.createTempDirectory("loom-org-race"));AtomicBoolean live=new AtomicBoolean(true);
        try(ConversationOrganizationStore s=open(v,live,1)){
            assertThrows(IOException.class,()->ConversationOrganizationStore.openOwned(new ConversationOrganizationStore.Scope("node:two","acct_one","id:one"),1,(x,g)->true,v,()->{}));
            ConversationOrganizationStore.Snapshot a=s.snapshot();
            AtomicReference<Throwable> fail=new AtomicReference<>();Thread t=new Thread(()->{try{s.addPreset(a,"muted");}catch(Throwable e){fail.set(e);}});t.start();t.join(2000);
            assertTrue(fail.get() instanceof IllegalStateException);
            live.set(false);assertThrows(SecurityException.class,()->s.addPreset(a,"muted"));
        }
        live.set(true);
        try(ConversationOrganizationStore s=open(v,live,2)){
            Files.delete(v.file);int writes=v.writes;
            assertThrows(IOException.class,()->s.addPreset(s.snapshot(),"unread"));assertEquals(writes,v.writes);
            assertThrows(IllegalStateException.class,s::snapshot);
        }
        assertThrows(IOException.class,()->open(v,live,3));
    }
    @Test public void authenticatedMalformedRecordIsNotNormalizedOrReset()throws Exception{
        JceVault v=new JceVault(Files.createTempDirectory("loom-org-malformed"));AtomicBoolean live=new AtomicBoolean(true);
        try(ConversationOrganizationStore s=open(v,live,1)){s.addPreset(s.snapshot(),"groups");}
        byte[] b=v.load();v.save(Arrays.copyOf(b,b.length+1));int writes=v.writes;
        assertThrows(IOException.class,()->open(v,live,2));assertEquals(writes,v.writes);
    }
}
