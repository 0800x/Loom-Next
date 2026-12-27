package io.loom.next.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters;
import org.bouncycastle.util.encoders.Base64;

/** Loom v1 dual-signed public device bundle. Callers must store both independent secrets
 * before publishing. No unsupported audio/video/MLS capabilities are advertised.
 */
public final class DeviceBundle {
    public final String identityId,deviceId,deviceName,signingPublicKey,agreementPublicKey,createdAt,fingerprint,deviceSignature,identitySignature;
    private static final String CAPS="[\"agreement-x25519\",\"signing-ed25519\"]";
    private DeviceBundle(String identityId,String deviceId,String deviceName,String signing,String agreement,String created,String fp,String ds,String is) {
        this.identityId=identityId;this.deviceId=deviceId;this.deviceName=deviceName;signingPublicKey=signing;agreementPublicKey=agreement;
        createdAt=created;fingerprint=fp;deviceSignature=ds;identitySignature=is;
    }
    public static byte[] generateSecret() {
        byte[] seed=new byte[32];new SecureRandom().nextBytes(seed);return seed;
    }
    public static DeviceBundle create(byte[] identityEntropy,byte[] signingSeed,byte[] agreementSeed,String deviceId,String deviceName,long timeMillis) {
        AccountIdentity key=AccountIdentity.fromEntropy(identityEntropy);
        if(signingSeed==null || signingSeed.length!=32 || agreementSeed==null || agreementSeed.length!=32 ||
                Arrays.equals(identityEntropy,signingSeed) || Arrays.equals(identityEntropy,agreementSeed) || Arrays.equals(signingSeed,agreementSeed) ||
                deviceId==null || !deviceId.matches("dev_[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}") ||
                deviceName==null || deviceName.trim().isEmpty() || !deviceName.equals(deviceName.trim()) || deviceName.length()>80 || timeMillis<1000000000000L || timeMillis>9999999999999L)
            throw new IllegalArgumentException("Invalid device bundle inputs");
        String signing=AccountIdentity.fromEntropy(signingSeed).publicKey;
        String agreement=Base64.toBase64String(new X25519PrivateKeyParameters(agreementSeed,0).generatePublicKey().getEncoded());
        SimpleDateFormat fmt=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",Locale.ROOT);
        fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
        String created=fmt.format(new Date(timeMillis));
        DeviceBundle unsigned=new DeviceBundle(key.identityId,deviceId,deviceName,signing,agreement,created,"","","");
        byte[] canonical=unsigned.canonicalBytes();
        byte[] digest;
        try {digest=MessageDigest.getInstance("SHA-256").digest(canonical);}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
        StringBuilder fp=new StringBuilder();for(int i=0;i<digest.length;i++){if(i>0&&i%2==0)fp.append(' ');fp.append(String.format(Locale.ROOT,"%02X",digest[i]&255));}
        return new DeviceBundle(key.identityId,deviceId,deviceName,signing,agreement,created,fp.toString(),
                Base64.toBase64String(AccountIdentity.sign(signingSeed,canonical)),Base64.toBase64String(AccountIdentity.sign(identityEntropy,canonical)));
    }
    private static String q(String value) {
        StringBuilder out=new StringBuilder("\"");
        for(int i=0;i<value.length();i++){
            char c=value.charAt(i);
            if(c=='"' || c=='\\')out.append('\\').append(c);
            else if(c<32 || Character.isISOControl(c))throw new IllegalArgumentException("Unsupported device name control character");
            else if(Character.isHighSurrogate(c)){
                if(i+1>=value.length() || !Character.isLowSurrogate(value.charAt(i+1)))throw new IllegalArgumentException("Malformed device name");
                out.append(c).append(value.charAt(++i));
            }else if(Character.isLowSurrogate(c))throw new IllegalArgumentException("Malformed device name");
            else out.append(c);
        }
        return out.append('"').toString();
    }
    private String canonicalJson() {
        return "{\"bundleVersion\":1,\"identityId\":"+q(identityId)+",\"deviceId\":"+q(deviceId)+",\"deviceName\":"+q(deviceName)+
                ",\"signingPublicKey\":"+q(signingPublicKey)+",\"agreementPublicKey\":"+q(agreementPublicKey)+",\"createdAt\":"+q(createdAt)+",\"capabilities\":"+CAPS+"}";
    }
    public byte[] canonicalBytes(){return canonicalJson().getBytes(StandardCharsets.UTF_8);}
    public byte[] wireBytes(){
        String base=canonicalJson();
        return (base.substring(0,base.length()-1)+",\"fingerprint\":"+q(fingerprint)+",\"deviceSignature\":"+q(deviceSignature)+",\"identitySignature\":"+q(identitySignature)+"}").getBytes(StandardCharsets.UTF_8);
    }
}
