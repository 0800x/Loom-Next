package io.loom.next.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;
import org.bouncycastle.util.encoders.Base64;
import org.json.JSONObject;

/** Canonical Dart/JavaScript JSON serialization helpers (not JSONObject.toString). */
final class DirectWire {
    private DirectWire() {}
    static String q(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (int i=0; i<s.length(); i++) {
            char c=s.charAt(i);
            switch(c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\b': b.append("\\b"); break;
                case '\f': b.append("\\f"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if(c<32) b.append(String.format(Locale.ROOT,"\\u%04x",(int)c));
                    else if(Character.isHighSurrogate(c)) {
                        if(i+1==s.length() || !Character.isLowSurrogate(s.charAt(i+1))) throw fail("Malformed Unicode");
                        b.append(c).append(s.charAt(++i));
                    } else if(Character.isLowSurrogate(c)) throw fail("Malformed Unicode");
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }
    static String field(JSONObject obj,String key,int max) {
        Object raw=obj.opt(key);
        if(!(raw instanceof String)) throw fail("Invalid field: "+key);
        return token((String)raw,max);
    }
    static String token(String v,int max) {
        if(v==null || v.trim().isEmpty() || v.length()>max || v.indexOf('\r')>=0 || v.indexOf('\n')>=0 || v.indexOf('\0')>=0) throw fail("Invalid wire field");
        q(v);
        return v;
    }
    static byte[] utf8(String value) {return value.getBytes(StandardCharsets.UTF_8);}
    static SecurityException fail(String reason) { return new SecurityException(reason); }
    static String b64(byte[] value) {return Base64.toBase64String(value);}
    static byte[] b64(String text,int min,int max) {
        if(text==null || text.length() > ((max+2L)/3)*4 || text.length()<((min+2L)/3)*4) throw fail("Invalid base64 length");
        try {
            byte[] raw=Base64.decode(text);
            if(raw.length<min || raw.length>max || !text.equals(b64(raw))) throw fail("Noncanonical base64");
            return raw;
        } catch(RuntimeException e) {throw fail("Invalid base64");}
    }
    static byte[] sha256(byte[] input) {
        try{return MessageDigest.getInstance("SHA-256").digest(input);}
        catch(Exception e){throw new IllegalStateException(e);}
    }
    static String fingerprint(byte[] data) {
        StringBuilder s=new StringBuilder();byte[] digest=sha256(data);
        for(int i=0;i<digest.length;i++){if(i>0&&i%2==0)s.append(' ');s.append(String.format(Locale.ROOT,"%02X",digest[i]&255));}
        return s.toString();
    }
    static boolean verify(byte[] data,String signature,String key) {
        Ed25519Signer verifier=new Ed25519Signer();
        verifier.init(false,new Ed25519PublicKeyParameters(b64(key,32,32),0));
        verifier.update(data,0,data.length);
        return verifier.verifySignature(b64(signature,64,64));
    }
}
