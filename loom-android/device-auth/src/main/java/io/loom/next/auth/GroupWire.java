package io.loom.next.auth;

import java.util.Locale;

/** Original Loom MLS device/package certificate bindings; no MLS primitives. */
public final class GroupWire {
    private GroupWire(){}
    public static String base64(byte[] bytes){return DirectWire.b64(bytes);}
    public static byte[] canonicalBase64(String value,int min,int max){return DirectWire.b64(value,min,max);}
    public static byte[] credentialBinding(String identityId,String deviceId,String mlsSignatureKey){
        canonicalBase64(mlsSignatureKey,32,32);
        return DirectWire.utf8("{\"protocol\":\"Loom-MLSDevice-v1\",\"identityId\":"+DirectWire.q(identityId)+
                ",\"deviceId\":"+DirectWire.q(deviceId)+",\"mlsSignatureKey\":"+DirectWire.q(mlsSignatureKey)+"}");
    }
    public static byte[] packageBinding(String identityId,String deviceId,String id,String serialized,String expiresAt){
        byte[] tls=canonicalBase64(serialized,1,65536),digest=DirectWire.sha256(tls);
        StringBuilder hash=new StringBuilder();for(byte b:digest)hash.append(String.format(Locale.ROOT,"%02x",b&255));
        return DirectWire.utf8("{\"protocol\":\"Loom-MLS-v1\",\"identityId\":"+DirectWire.q(identityId)+
                ",\"deviceId\":"+DirectWire.q(deviceId)+",\"id\":"+DirectWire.q(id)+
                ",\"sha256\":"+DirectWire.q(hash.toString())+",\"expiresAt\":"+DirectWire.q(expiresAt)+"}");
    }
    public static String sign(byte[] seed,byte[] binding){return base64(AccountIdentity.sign(seed,binding));}
    public static void verify(byte[] binding,String signature,String deviceSigningKey){
        if(!DirectWire.verify(binding,signature,deviceSigningKey))throw new SecurityException("Invalid MLS device proof");
    }
}
