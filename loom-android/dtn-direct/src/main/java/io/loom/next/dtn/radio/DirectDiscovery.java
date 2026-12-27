/* Adapted from original LoomWifiDirectBridge.kt 31942fca... and NearbyDiscoveryProtocol.kt, GPL-3.0. */
package io.loom.next.dtn.radio;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

/** Exact original Loom DNS-SD exchange service. No caller-supplied identity. */
final class DirectDiscovery {
    static final String INSTANCE="Loom-v2", TYPE="_loom._tcp", PROTOCOL="loom-nearby-v2";
    static final class Info {
        final String digest;final int port;
        Info(String digest,int port){this.digest=digest;this.port=port;}
        String rendezvous(){return "dtn-dx1-"+digest;}
        Map<String,String> txt(){Map<String,String> map=new LinkedHashMap<>();map.put("p",PROTOCOL);map.put("kind","4");map.put("r",digest);map.put("port",Integer.toString(port));return Collections.unmodifiableMap(map);}
    }
    static boolean expectedDomain(String domain){return domain!=null&&(domain.equalsIgnoreCase(INSTANCE+"."+TYPE+".local.")||domain.equalsIgnoreCase(INSTANCE+"."+TYPE+".local"));}
    static Info fresh(int port,SecureRandom rng){
        if(port<1024||port>65535)throw new IllegalArgumentException("Invalid dynamic P2P port");byte[] random=new byte[24];rng.nextBytes(random);
        try{String rendezvous="dtn-dx1-"+Base64.getUrlEncoder().withoutPadding().encodeToString(random);
            byte[] digest=MessageDigest.getInstance("SHA-256").digest(rendezvous.getBytes(StandardCharsets.UTF_8));try{StringBuilder d=new StringBuilder(16);for(int i=0;i<8;i++){int b=digest[i]&255;d.append(Character.forDigit(b>>>4,16)).append(Character.forDigit(b&15,16));}return new Info(d.toString(),port);}finally{Arrays.fill(digest,(byte)0);}
        }catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}finally{Arrays.fill(random,(byte)0);}
    }
    static Info parse(String fullDomain,Map<String,String> txt){
        if(!expectedDomain(fullDomain)||txt==null||txt.size()!=4||!PROTOCOL.equals(txt.get("p"))||!"4".equals(txt.get("kind")))return null;
        String digest=txt.get("r"),port=txt.get("port");if(digest==null||!digest.matches("[0-9a-f]{16}")||port==null||!port.matches("[1-9][0-9]{3,4}"))return null;
        try{int p=Integer.parseInt(port);return p>=1024&&p<=65535?new Info(digest,p):null;}catch(NumberFormatException e){return null;}
    }
    static boolean expectedPeerAddress(String address){return address!=null&&address.matches("(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}")&&(Integer.parseInt(address.substring(0,2),16)&1)==0&&!address.equals("00:00:00:00:00:00")&&!address.equals("02:00:00:00:00:00")&&!address.equalsIgnoreCase("ff:ff:ff:ff:ff:ff");}
    private DirectDiscovery(){}
}
