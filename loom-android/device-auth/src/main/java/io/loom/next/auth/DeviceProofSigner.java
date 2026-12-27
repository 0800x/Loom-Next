package io.loom.next.auth;

import java.net.URI;
import java.security.SecureRandom;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.bouncycastle.util.encoders.Base64;

public final class DeviceProofSigner {
    private DeviceProofSigner() {}
    public static Map<String,String> headers(byte[] deviceSigningSeed, String method, URI uri,
            byte[] body, String deviceId, String credential) {
        byte[] nonce = new byte[24];
        new SecureRandom().nextBytes(nonce);
        return headersAt(deviceSigningSeed, method, uri, body, deviceId, credential, System.currentTimeMillis(), nonce);
    }
    static Map<String,String> headersAt(byte[] seed, String method, URI uri, byte[] body,
            String deviceId, String credential, long now, byte[] nonce) {
        if (uri == null || !"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost()==null ||
                uri.getRawUserInfo()!=null || uri.getRawFragment()!=null || nonce==null || nonce.length!=24)
            throw new IllegalArgumentException("Invalid proof endpoint or nonce");
        String target = uri.getRawPath();
        if (target == null || target.isEmpty()) target = "/";
        if (uri.getRawQuery()!=null) target += "?" + uri.getRawQuery();
        String nonceText = Base64.toBase64String(nonce).replace('+','-').replace('/','_');
        byte[] canonical = DeviceProofPayload.canonical(method,target,body,now,nonceText,deviceId,credential);
        byte[] digest;
        try { digest = MessageDigest.getInstance("SHA-256").digest(body); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        StringBuilder hash = new StringBuilder();
        for(byte b:digest) hash.append(String.format(Locale.ROOT,"%02x",b&255));
        Map<String,String> headers = new LinkedHashMap<>();
        headers.put("X-Loom-Device-Id",deviceId);
        headers.put("X-Loom-Request-Timestamp",Long.toString(now));
        headers.put("X-Loom-Request-Nonce",nonceText);
        headers.put("X-Loom-Content-SHA256",hash.toString());
        headers.put("X-Loom-Request-Signature",Base64.toBase64String(AccountIdentity.sign(seed,canonical)));
        return Collections.unmodifiableMap(headers);
    }
}
