package io.loom.next.auth;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;
import org.bouncycastle.util.encoders.Base64;

/** Stateless Loom Identity v1 primitives; the caller owns seed custody and recovery. */
public final class AccountIdentity {
    public final String identityId, publicKey, fingerprint;
    private AccountIdentity(String id, String key, String fingerprint) {
        this.identityId = id; this.publicKey = key; this.fingerprint = fingerprint;
    }
    private static Ed25519PrivateKeyParameters key(byte[] seed) {
        if (seed == null || seed.length != 32) throw new IllegalArgumentException("Expected 32-byte Ed25519 seed");
        return new Ed25519PrivateKeyParameters(seed, 0);
    }
    public static AccountIdentity fromEntropy(byte[] seed) {
        byte[] publicBytes = key(seed).generatePublicKey().getEncoded();
        byte[] digest;
        try { digest = MessageDigest.getInstance("SHA-256").digest(publicBytes); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        String id = "chn:" + Base64.toBase64String(digest).replace('+','-').replace('/','_').replace("=","");
        StringBuilder fingerprint = new StringBuilder();
        for (int i=0;i<digest.length;i++) {
            if (i>0 && i%2==0) fingerprint.append(' ');
            fingerprint.append(String.format(Locale.ROOT,"%02X",digest[i]&255));
        }
        return new AccountIdentity(id, Base64.toBase64String(publicBytes), fingerprint.toString());
    }
    /** Does not persist the seed, expose it in toString or change the system provider. */
    public static byte[] sign(byte[] seed, byte[] payload) {
        if (payload == null) throw new IllegalArgumentException("Missing signing payload");
        Ed25519Signer signer = new Ed25519Signer();
        signer.init(true, key(seed));
        signer.update(payload,0,payload.length);
        return signer.generateSignature();
    }
}
