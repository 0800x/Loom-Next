/* Derived from original Loom NearbyDiscoveryProtocol.kt and LoomWifiAwareBridge.kt, GPL-3.0. */
package io.loom.next.dtn.radio;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/** Exact original Loom service/version/request framing, only DTN exchange kind
 * 4 is enabled. No public caller-supplied account/identity advertisement. */
final class AwareDiscovery {
    static final String SERVICE="loom-v2";
    static final int REQUEST_ID=41,ACK_ID=42,EXCHANGE_KIND=4;
    static final byte[] REQUEST="loom-connect-v2".getBytes(StandardCharsets.US_ASCII),ACK="loom-accept-v2".getBytes(StandardCharsets.US_ASCII);
    static final class Info {
        final String digest,passphrase;final int kind;
        Info(String digest,String passphrase,int kind){this.digest=digest;this.passphrase=passphrase;this.kind=kind;}
        String rendezvous(){return "dtn-dx1-"+digest;}
        byte[] wire(){return ("v2|"+digest+"|"+passphrase+"|"+kind).getBytes(StandardCharsets.US_ASCII);}
    }
    static Info fresh(SecureRandom rng){
        byte[] random=new byte[24],secret=new byte[24];rng.nextBytes(random);rng.nextBytes(secret);
        try{
            String rendezvous="dtn-dx1-"+Base64.getUrlEncoder().withoutPadding().encodeToString(random);
            byte[] digest=MessageDigest.getInstance("SHA-256").digest(rendezvous.getBytes(StandardCharsets.UTF_8));
            try{StringBuilder d=new StringBuilder(16);for(int i=0;i<8;i++){int b=digest[i]&255;d.append(Character.forDigit(b>>>4,16)).append(Character.forDigit(b&15,16));}
                return new Info(d.toString(),Base64.getUrlEncoder().withoutPadding().encodeToString(secret),EXCHANGE_KIND);
            }finally{Arrays.fill(digest,(byte)0);}
        }catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
        finally{Arrays.fill(random,(byte)0);Arrays.fill(secret,(byte)0);}
    }
    static Info parse(byte[] value){
        if(value==null||value.length==0||value.length>256)return null;for(byte b:value)if((b&255)<32||(b&255)>126)return null;
        String[] parts=new String(value,StandardCharsets.US_ASCII).split("\\|",-1);
        if(parts.length!=4||!"v2".equals(parts[0])||!"4".equals(parts[3])||!parts[1].matches("[0-9a-f]{16}")||!parts[2].matches("[A-Za-z0-9_-]{8,63}"))return null;
        return new Info(parts[1],parts[2],EXCHANGE_KIND);
    }
    private AwareDiscovery(){}
}
