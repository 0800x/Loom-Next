package io.loom.next.auth;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import static io.loom.next.auth.DirectWire.*;

/** Verified dual-signed public device bundle. This is cryptographic verification only:
 * callers must separately pin the identity ID/public key to the resolved address and
 * exclude revoked/superseded devices. Never pass an untrusted reply's own identity as proof. */
public final class VerifiedDevice {
    public final String identityId,deviceId,signingPublicKey,agreementPublicKey,fingerprint;
    private final String verifiedBundleJson;
    private VerifiedDevice(String id,String dev,String sign,String agreement,String fingerprint,String verifiedBundleJson) {
        identityId=id;deviceId=dev;signingPublicKey=sign;agreementPublicKey=agreement;this.fingerprint=fingerprint;this.verifiedBundleJson=verifiedBundleJson;
    }
    /** Already verified signed public fields, for encrypted recipient candidate
     * device custody only; restore must call verify against the exact pinned root. */
    public String signedBundleForCustody(){return verifiedBundleJson;}
    public static VerifiedDevice verify(JSONObject rawBundle,String expectedIdentityId,String identityPublicKey) {
        if(rawBundle==null || !Integer.valueOf(1).equals(rawBundle.opt("bundleVersion"))) throw fail("Unsupported device bundle");
        String identity=field(rawBundle,"identityId",512);
        String actual="chn:"+b64(sha256(b64(identityPublicKey,32,32))).replace('+','-').replace('/','_').replace("=","");
        if(!identity.equals(expectedIdentityId) || !identity.equals(actual)) throw fail("Identity key mismatch");
        String device=field(rawBundle,"deviceId",256), name=field(rawBundle,"deviceName",100),
            sign=field(rawBundle,"signingPublicKey",128), agreement=field(rawBundle,"agreementPublicKey",128),
            created=field(rawBundle,"createdAt",64);
        b64(sign,32,32);b64(agreement,32,32);
        if(!created.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]{3}|\\.[0-9]{6})?Z")) throw fail("Invalid bundle date");
        JSONArray caps=rawBundle.optJSONArray("capabilities");
        if(caps==null || caps.length()<1 || caps.length()>16) throw fail("Invalid capabilities");
        List<String> sorted=new ArrayList<>();
        for(int i=0;i<caps.length();i++){
            Object v=caps.opt(i);
            if(!(v instanceof String) || !((String)v).matches("[a-zA-Z0-9][a-zA-Z0-9_.-]{0,63}")) throw fail("Invalid capability");
            sorted.add((String)v);
        }
        if(new HashSet<>(sorted).size()!=sorted.size() || !sorted.contains("signing-ed25519") || !sorted.contains("agreement-x25519")) throw fail("Missing or duplicate capabilities");
        Collections.sort(sorted);
        StringBuilder capabilities=new StringBuilder("[");
        for(String c:sorted){if(capabilities.length()>1)capabilities.append(',');capabilities.append(q(c));} capabilities.append(']');
        byte[] canonical=utf8("{\"bundleVersion\":1,\"identityId\":"+q(identity)+",\"deviceId\":"+q(device)+",\"deviceName\":"+q(name)+
            ",\"signingPublicKey\":"+q(sign)+",\"agreementPublicKey\":"+q(agreement)+",\"createdAt\":"+q(created)+",\"capabilities\":"+capabilities+"}");
        String fp=field(rawBundle,"fingerprint",128);
        if(!fp.equals(fingerprint(canonical)) || !DirectWire.verify(canonical,field(rawBundle,"deviceSignature",128),sign) ||
                !DirectWire.verify(canonical,field(rawBundle,"identitySignature",128),identityPublicKey)) throw fail("Invalid device bundle signatures or fingerprint");
        // Persist only the exact dual-signed public bundle fields; never an arbitrary
        // directory response or server metadata. Re-verify both signatures on restore.
        String signed="{\"bundleVersion\":1,\"identityId\":"+q(identity)+",\"deviceId\":"+q(device)+",\"deviceName\":"+q(name)+
            ",\"signingPublicKey\":"+q(sign)+",\"agreementPublicKey\":"+q(agreement)+",\"createdAt\":"+q(created)+",\"capabilities\":"+capabilities+
            ",\"fingerprint\":"+q(fp)+",\"deviceSignature\":"+q(field(rawBundle,"deviceSignature",128))+",\"identitySignature\":"+q(field(rawBundle,"identitySignature",128))+"}";
        return new VerifiedDevice(identity,device,sign,agreement,fp,signed);
    }
}
