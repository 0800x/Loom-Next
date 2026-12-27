/* Adapted from original LoomBleBridge.kt 5c42a25f... / NearbyDiscoveryProtocol.kt, GPL-3.0. */
package io.loom.next.dtn.radio;

import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

/** Exact original 8-byte little-endian BLE service data, exchange kind 4 only. */
final class BleDiscovery {
    static final UUID SERVICE_UUID=UUID.fromString("7e64746e-4348-4154-4e55-763200000001");
    static final int SERVICE_BYTES=8,KIND=4;
    static final class Info {
        final int psm;final byte[] token;
        Info(int psm,byte[] token){this.psm=psm;this.token=token.clone();}
        String rendezvous(){StringBuilder s=new StringBuilder("dtn-dx1-");for(byte b:token){int n=b&255;s.append(Character.forDigit(n>>>4,16)).append(Character.forDigit(n&15,16));}return s.toString();}
        byte[] wire(){return ByteBuffer.allocate(SERVICE_BYTES).order(ByteOrder.LITTLE_ENDIAN).putInt((KIND<<16)|psm).put(token).array();}
    }
    static Info fresh(int psm,SecureRandom rng){
        if(psm<1||psm>0xffff)throw new IllegalArgumentException("Invalid dynamic BLE PSM");byte[] random=new byte[24];rng.nextBytes(random);
        try{String rendezvous="dtn-dx1-"+Base64.getUrlEncoder().withoutPadding().encodeToString(random);
            byte[] digest=MessageDigest.getInstance("SHA-256").digest(rendezvous.getBytes(StandardCharsets.UTF_8));try{return new Info(psm,Arrays.copyOf(digest,4));}finally{Arrays.fill(digest,(byte)0);}
        }catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}finally{Arrays.fill(random,(byte)0);}
    }
    static Info parse(byte[] value){if(value==null||value.length!=SERVICE_BYTES)return null;ByteBuffer b=ByteBuffer.wrap(value).order(ByteOrder.LITTLE_ENDIAN);int packed=b.getInt(),psm=packed&0xffff,kind=packed>>>16;if(kind!=KIND||psm==0)return null;byte[] token=new byte[4];b.get(token);return new Info(psm,token);}
    static byte[] filterData(){return new byte[]{0,0,KIND,0,0,0,0,0};}
    static byte[] filterMask(){return new byte[]{0,0,(byte)0xff,(byte)0xff,0,0,0,0};}
    private BleDiscovery(){}
}
