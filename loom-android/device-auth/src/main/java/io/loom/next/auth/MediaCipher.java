package io.loom.next.auth;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONObject;

/**
 * Loom media-v1, compatible with the original Flutter encrypted_media.dart.
 * A random independent 256-bit file key is delivered only inside the signed
 * E2EE message. Wire bytes are nonce || ciphertext || tag with fixed AAD.
 * No plaintext is returned until the complete AES-GCM tag is authenticated.
 */
public final class MediaCipher {
    public static final int MAX_CLEAR_BYTES=8*1024*1024, NONCE_BYTES=12, TAG_BYTES=16;
    public static final int OVERHEAD_BYTES=NONCE_BYTES+TAG_BYTES;
    private static final byte[] AAD=DirectWire.utf8("loom.media.v1");
    private static final SecureRandom RANDOM=new SecureRandom();
    private MediaCipher(){}

    /** An in-memory sealed upload draft. Close promptly; never retain it in a UI row. */
    public static final class Sealed implements AutoCloseable {
        private byte[] key, ciphertext;
        private final int clearBytes;
        private Sealed(byte[] key,byte[] encrypted,int bytes){
            this.key=key;this.ciphertext=encrypted;this.clearBytes=bytes;
        }
        public int clearBytes(){return clearBytes;}
        public synchronized byte[] ciphertext(){requireOpen();return ciphertext.clone();}
        synchronized String encodedKeyForEnvelope(){requireOpen();return encodeKey(key);}
        /**
         * VAULT-ONLY metadata. The caller must put this object inside the
         * authenticated encrypted account/device vault, never logs, UI, preferences,
         * filenames, recovery backups or network. The key is secret.
         * The associated ciphertext can be stored in a private ciphertext-only file.
         */
        public synchronized JSONObject exportVaultMetadata() throws org.json.JSONException{
            requireOpen();
            return new JSONObject().put("v",1).put("key",encodeKey(key))
                .put("clearBytes",clearBytes).put("sha256",sha256Hex(ciphertext));
        }
        private void requireOpen(){if(key==null||ciphertext==null)throw new IllegalStateException("Media draft closed");}
        @Override public synchronized void close(){
            if(key!=null){Arrays.fill(key,(byte)0);key=null;}
            if(ciphertext!=null){Arrays.fill(ciphertext,(byte)0);ciphertext=null;}
        }
        @Override public String toString(){return "SealedMedia[redacted]";}
    }

    /** Caller owns/wipes input clear bytes. Fresh independent key and nonce every time. */
    public static Sealed encrypt(byte[] clear){
        if(clear==null)throw DirectWire.fail("Missing media");
        requireClearLength(clear.length);
        byte[] key=new byte[32],nonce=new byte[NONCE_BYTES],body=null;
        RANDOM.nextBytes(key);RANDOM.nextBytes(nonce);
        boolean success=false;
        try{
            Cipher aes=cipher(Cipher.ENCRYPT_MODE,key,nonce);
            body=aes.doFinal(clear);
            if(body.length!=clear.length+TAG_BYTES)throw DirectWire.fail("Invalid encrypted media length");
            byte[] encrypted=new byte[clear.length+OVERHEAD_BYTES];
            System.arraycopy(nonce,0,encrypted,0,NONCE_BYTES);
            System.arraycopy(body,0,encrypted,NONCE_BYTES,body.length);
            Sealed result=new Sealed(key,encrypted,clear.length);success=true;return result;
        }catch(Exception e){throw DirectWire.fail("Media encryption failed");}
        finally{
            Arrays.fill(nonce,(byte)0);
            if(body!=null)Arrays.fill(body,(byte)0);
            if(!success)Arrays.fill(key,(byte)0);
        }
    }

    /** Only for a locally authenticated encrypted vault record, not network metadata.
     * Validates both the stored ciphertext SHA-256 and GCM tag. Does not expose clear bytes. */
    public static Sealed restoreFromVault(byte[] ciphertext,JSONObject vaultAuthenticatedMetadata){
        if(vaultAuthenticatedMetadata==null||vaultAuthenticatedMetadata.length()!=4||
                !Integer.valueOf(1).equals(vaultAuthenticatedMetadata.opt("v")))
            throw DirectWire.fail("Invalid media vault metadata");
        Object len=vaultAuthenticatedMetadata.opt("clearBytes"),
               hash=vaultAuthenticatedMetadata.opt("sha256"),encoded=vaultAuthenticatedMetadata.opt("key");
        if(!(len instanceof Integer)||!(hash instanceof String)||!(encoded instanceof String)||
                !((String)hash).matches("[a-f0-9]{64}"))
            throw DirectWire.fail("Invalid media vault metadata");
        int expected=(Integer)len;
        requireCipherLength(ciphertext,expected);
        // Snapshot caller-owned bytes before verification; retain exactly the
        // ciphertext that was checked, not a mutable caller buffer.
        byte[] saved=ciphertext.clone();
        byte[] clear=null,key=null;
        boolean restored=false;
        try{
            if(!MessageDigest.isEqual(DirectWire.utf8((String)hash),DirectWire.utf8(sha256Hex(saved))))
                throw DirectWire.fail("Media vault ciphertext mismatch");
            key=decodeKey((String)encoded);
            clear=decryptWithKey(key,saved,expected);
            Sealed result=new Sealed(key,saved,expected);restored=true;return result;
        }finally{
            if(clear!=null)Arrays.fill(clear,(byte)0);
            if(!restored){if(key!=null)Arrays.fill(key,(byte)0);Arrays.fill(saved,(byte)0);}
        }
    }

    /** The descriptor must come from an already authenticated Loom-Direct-v1 plaintext. */
    public static byte[] decrypt(VerifiedFileAttachment descriptor,byte[] encrypted){
        if(descriptor==null)throw DirectWire.fail("Missing authenticated media descriptor");
        int expected=descriptor.clearBytes();
        requireCipherLength(encrypted,expected);
        byte[] key=descriptor.copyKeyForDecryption();
        try{return decryptWithKey(key,encrypted,expected);}
        finally{Arrays.fill(key,(byte)0);}
    }

    private static byte[] decryptWithKey(byte[] key,byte[] encrypted,int expected){
        requireCipherLength(encrypted,expected);
        byte[] nonce=Arrays.copyOfRange(encrypted,0,NONCE_BYTES),clear=null;
        boolean success=false;
        try{
            Cipher aes=cipher(Cipher.DECRYPT_MODE,key,nonce);
            // Do not call update() or expose partially decrypted bytes.
            clear=aes.doFinal(encrypted,NONCE_BYTES,encrypted.length-NONCE_BYTES);
            if(clear.length!=expected)throw DirectWire.fail("Invalid decrypted media length");
            success=true;return clear;
        }catch(Exception e){throw DirectWire.fail("Media authentication failed");}
        finally{
            Arrays.fill(nonce,(byte)0);
            if(!success&&clear!=null)Arrays.fill(clear,(byte)0);
        }
    }
    private static Cipher cipher(int mode,byte[] key,byte[] nonce)throws Exception{
        Cipher aes=Cipher.getInstance("AES/GCM/NoPadding");
        aes.init(mode,new SecretKeySpec(key,"AES"),new GCMParameterSpec(TAG_BYTES*8,nonce));
        aes.updateAAD(AAD);
        return aes;
    }
    static void requireClearLength(int length){
        if(length<1||length>MAX_CLEAR_BYTES)throw DirectWire.fail("Media size limit");
    }
    private static void requireCipherLength(byte[] encrypted,int clearBytes){
        requireClearLength(clearBytes);
        if(encrypted==null||encrypted.length!=clearBytes+OVERHEAD_BYTES)
            throw DirectWire.fail("Invalid encrypted media length");
    }
    static String encodeKey(byte[] key){
        return DirectWire.b64(key).replace('+','-').replace('/','_');
    }
    static byte[] decodeKey(String encoded){
        if(encoded==null||!encoded.matches("[A-Za-z0-9_-]{43}="))throw DirectWire.fail("Invalid media key");
        byte[] key=DirectWire.b64(encoded.replace('-','+').replace('_','/'),32,32);
        if(!encoded.equals(encodeKey(key))){Arrays.fill(key,(byte)0);throw DirectWire.fail("Noncanonical media key");}
        return key;
    }
    private static String sha256Hex(byte[] bytes){
        char[] chars="0123456789abcdef".toCharArray();
        byte[] digest=DirectWire.sha256(bytes);
        StringBuilder text=new StringBuilder(64);
        for(byte b:digest)text.append(chars[(b&255)>>>4]).append(chars[b&15]);
        Arrays.fill(digest,(byte)0);return text.toString();
    }
}
