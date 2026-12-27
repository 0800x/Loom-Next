package io.loom.next.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** Exact Loom-Device-Request-v1 canonical byte representation.
 * Caller must provide the exact encoded path and query actually sent on the wire,
 * a fresh secure 24-byte nonce encoded base64url without padding and current UTC epoch milliseconds.
 * It does not generate keys, sign requests, store credentials or perform auth.
 */
public final class DeviceProofPayload {
    private DeviceProofPayload() {}
    public static byte[] canonical(String method, String target, byte[] body, long timestampMillis,
                                   String nonce, String deviceId, String credential) {
        if (method == null || !method.matches("[A-Za-z]+") || target == null || !target.startsWith("/") || target.length()>4096 ||
                target.indexOf('#') >= 0 || target.matches("(?s).*[\\r\\n].*") || timestampMillis < 1000000000000L || timestampMillis > 9999999999999L ||
                nonce == null || !nonce.matches("[A-Za-z0-9_-]{32}") ||
                deviceId == null || !deviceId.matches("(?i)dev_[0-9a-f-]{36}") ||
                credential == null || credential.isEmpty() || credential.length() > 8192 ||
                credential.matches("(?s).*[\\r\\n].*") || body == null)
            throw new IllegalArgumentException("Invalid device proof input");
        String payload = "Loom-Device-Request-v1\n" + method.toUpperCase(Locale.ROOT) + "\n" + target +
                "\n" + sha256Hex(body) + "\n" + timestampMillis + "\n" + nonce + "\n" + deviceId +
                "\n" + sha256Hex(credential.getBytes(StandardCharsets.UTF_8));
        return payload.getBytes(StandardCharsets.UTF_8);
    }
    private static String sha256Hex(byte[] material) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(material);
            StringBuilder out = new StringBuilder(64);
            for (byte b : digest) out.append(String.format(Locale.ROOT,"%02x",b&255));
            return out.toString();
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
