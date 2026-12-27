package io.loom.next.session;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Single atomic encrypted local account record. No plaintext on disk, no backup.
 * Does not replace recovery or user-authentication policy. Call off the main thread.
 * Caller must wipe its byte[] after use; managed-runtime memory erasure is best effort.
 */
public final class KeystoreVault {
    private static final String ALIAS="loom.next.account.vault.v1";
    private static final int IV_BYTES=12, MAX_PLAINTEXT=64*1024, TAG_BYTES=16;
    private static final byte VERSION=1;
    private static final byte[] AAD="LoomNextAccountVault-v1".getBytes(StandardCharsets.UTF_8);
    private static final Object LOCK=new Object();
    private final AtomicFile file;

    public KeystoreVault(Context context) {
        file=new AtomicFile(new File(context.getApplicationContext().getNoBackupFilesDir(),"loom-account-v1.enc"));
    }
    private KeyStore keyStore() throws GeneralSecurityException, IOException {
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore"); ks.load(null); return ks;
    }
    private SecretKey key(KeyStore ks,boolean create) throws GeneralSecurityException {
        Key existing=ks.getKey(ALIAS,null);
        if(existing instanceof SecretKey) return (SecretKey)existing;
        if(!create || existing!=null) throw new GeneralSecurityException("Local account key unavailable");
        KeyGenerator generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).setRandomizedEncryptionRequired(true).build());
        return generator.generateKey();
    }
    public void save(byte[] plaintext) throws IOException,GeneralSecurityException {
        if(plaintext==null || plaintext.length==0 || plaintext.length>MAX_PLAINTEXT) throw new IllegalArgumentException("Invalid vault record");
        synchronized(LOCK) {
            KeyStore ks=keyStore();
            // Never replace a missing key while an existing record might still need recovery.
            boolean recordExists;
            try(FileInputStream ignored=file.openRead()) { recordExists=true; }
            catch(java.io.FileNotFoundException missing) { recordExists=false; }
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,key(ks,!recordExists)); cipher.updateAAD(AAD);
            byte[] iv=cipher.getIV();
            if(iv==null || iv.length!=IV_BYTES) throw new GeneralSecurityException("Invalid vault IV");
            byte[] ciphertext=cipher.doFinal(plaintext);
            FileOutputStream out=null;
            try {
                out=file.startWrite();
                out.write(VERSION); out.write(iv); out.write(ciphertext);
                file.finishWrite(out); out=null;
            } finally { if(out!=null) file.failWrite(out); Arrays.fill(ciphertext,(byte)0); }
        }
    }
    public byte[] load() throws IOException,GeneralSecurityException {
        synchronized(LOCK) {
            byte[] envelope;
            try(FileInputStream in=file.openRead()) {
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                byte[] buffer=new byte[4096]; int n;
                while((n=in.read(buffer))!=-1) {
                    if(n>1+IV_BYTES+MAX_PLAINTEXT+TAG_BYTES-out.size()) throw new IOException("Invalid vault record size");
                    out.write(buffer,0,n);
                }
                envelope=out.toByteArray();
            } catch(java.io.FileNotFoundException missing) { return null; }
            try {
                if(envelope.length<=1+IV_BYTES+TAG_BYTES || envelope[0]!=VERSION) throw new IOException("Invalid vault record");
                Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE,key(keyStore(),false),new GCMParameterSpec(128,envelope,1,IV_BYTES));
                cipher.updateAAD(AAD);
                return cipher.doFinal(envelope,1+IV_BYTES,envelope.length-1-IV_BYTES);
            } finally { Arrays.fill(envelope,(byte)0); }
        }
    }
}
