package io.loom.next.identity;

import io.loom.next.transport.NodeTransport;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;
import org.bouncycastle.util.encoders.Base64;

/** Verifies the published Loom federation discovery contract; no system provider replacement. */
public final class DiscoveryVerifier {
    public static final String PROTOCOL = "loom-federation-v1";
    private DiscoveryVerifier() {}
    public static final class Verified {
        public final String authority, endpoint, nodeId, fingerprint;
        private final byte[] publicKey;
        private Verified(String authority, String endpoint, String nodeId, String fingerprint, byte[] publicKey) {
            this.authority=authority; this.endpoint=endpoint; this.nodeId=nodeId; this.fingerprint=fingerprint; this.publicKey=publicKey.clone();
        }
    }
    public static Verified verify(String origin, String endpoint, String protocol, String nodeId, String publicKey, String signature) {
        URI requested = NodeTransport.infoUri(origin);
        URI actual = NodeTransport.infoUri(endpoint);
        String domain = requested.getRawAuthority().toLowerCase(Locale.ROOT);
        if (!domain.equals(actual.getRawAuthority().toLowerCase(Locale.ROOT)) || !PROTOCOL.equals(protocol))
            throw new IllegalArgumentException("Invalid discovery authority or protocol");
        // Reject whitespace/control characters and noncanonical Base64 inputs.
        if (!endpoint.equals(endpoint.trim()) || !publicKey.matches("[A-Za-z0-9+/]{43}=") ||
                !signature.matches("[A-Za-z0-9+/]{86}=="))
            throw new IllegalArgumentException("Malformed discovery material");
        byte[] key = Base64.decode(publicKey);
        byte[] sig = Base64.decode(signature);
        if (key.length != 32 || sig.length != 64 || !publicKey.equals(Base64.toBase64String(key)) ||
                !signature.equals(Base64.toBase64String(sig)))
            throw new IllegalArgumentException("Malformed discovery material");
        byte[] digest;
        try { digest = MessageDigest.getInstance("SHA-256").digest(key); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        String derived = "node:" + Base64.toBase64String(digest).replace('+','-').replace('/','_').replace("=","");
        if (!derived.equals(nodeId)) throw new IllegalArgumentException("Invalid discovery node ID");
        byte[] canonical = (domain + "\n" + protocol + "\n" + endpoint + "\n" + nodeId + "\n" + publicKey).getBytes(StandardCharsets.UTF_8);
        Ed25519Signer verifier = new Ed25519Signer();
        verifier.init(false, new Ed25519PublicKeyParameters(key, 0));
        verifier.update(canonical, 0, canonical.length);
        if (!verifier.verifySignature(sig)) throw new IllegalArgumentException("Invalid discovery signature");
        StringBuilder fingerprint = new StringBuilder();
        for (int i=0; i<digest.length; i++) {
            if (i>0 && i%2==0) fingerprint.append(' ');
            fingerprint.append(String.format(Locale.ROOT,"%02X",digest[i]&255));
        }
        return new Verified(domain, endpoint, nodeId, fingerprint.toString(), key);
    }
    /** Require a fresh challenge from the same HTTPS node before account operations. */
    public static void verifyChallenge(Verified node, String expectedChallenge, String actualNodeId, String actualChallenge, String signature) {
        if(node==null || expectedChallenge==null || !expectedChallenge.matches("[A-Za-z0-9_-]{43}") ||
                !node.nodeId.equals(actualNodeId) || !expectedChallenge.equals(actualChallenge) ||
                signature==null || !signature.matches("[A-Za-z0-9+/]{86}=="))
            throw new SecurityException("Invalid node challenge response");
        byte[] sig=Base64.decode(signature);
        if(sig.length!=64 || !signature.equals(Base64.toBase64String(sig))) throw new SecurityException("Malformed node challenge signature");
        byte[] payload=("loom-node-challenge-v1\n"+expectedChallenge).getBytes(StandardCharsets.UTF_8);
        Ed25519Signer verifier=new Ed25519Signer();
        verifier.init(false,new Ed25519PublicKeyParameters(node.publicKey,0));
        verifier.update(payload,0,payload.length);
        if(!verifier.verifySignature(sig)) throw new SecurityException("Node challenge signature mismatch");
    }
    /** Existing pinned public identity must never be silently changed. */
    public static boolean matchesPin(Verified verified, String pin) {
        if (pin == null) return false;
        if (!verified.nodeId.equals(pin)) throw new SecurityException("Pinned node identity changed");
        return true;
    }
}
