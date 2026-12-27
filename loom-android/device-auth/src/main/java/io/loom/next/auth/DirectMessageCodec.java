package io.loom.next.auth;

import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.bouncycastle.crypto.digests.SHA256Digest;
import org.bouncycastle.crypto.generators.HKDFBytesGenerator;
import org.bouncycastle.crypto.params.HKDFParameters;
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.X25519PublicKeyParameters;
import org.json.JSONArray;
import org.json.JSONObject;
import static io.loom.next.auth.DirectWire.*;

/** Loom-Direct-v1: independently sealed boxes to each verified recipient device.
 * Compatible with Flutter direct_message_codec.dart and relay_sealing.dart.
 * Not a ratchet. Compromise of a long-term recipient key exposes retained boxes.
 * This is a stateless codec: caller must persistently deduplicate messages by
 * authenticated sender + envelope signature (not solely the server row ID).
 */
public final class DirectMessageCodec {
    public static final String PROTOCOL_VERSION="Loom-Direct-v1";
    public static final int MAX_DEVICES=128, MAX_PLAINTEXT_BYTES=64*1024, MAX_ENVELOPE_BYTES=1024*1024;
    private static final SecureRandom RANDOM = new SecureRandom();
    private DirectMessageCodec() {}

    public static final class Header {
        public final String senderAddress,senderIdentityId,senderDeviceId,conversationId,replyToMessageId,signature;
        private Header(String addr,String identity,String device,String conv,String reply,String signature) {
            senderAddress=addr;senderIdentityId=identity;senderDeviceId=device;conversationId=conv;replyToMessageId=reply;this.signature=signature;
        }
    }
    private static final class Box {
        final String identity,device,ephemeral,nonce,ciphertext,mac;
        Box(String identity,String device,String ephemeral,String nonce,String ciphertext,String mac){
            this.identity=identity;this.device=device;this.ephemeral=ephemeral;this.nonce=nonce;this.ciphertext=ciphertext;this.mac=mac;
        }
        String json(){
            return "{\"identityId\":"+q(identity)+",\"deviceId\":"+q(device)+",\"sealed\":{\"version\":1,\"ephemeralPublicKey\":"+q(ephemeral)+
                ",\"nonce\":"+q(nonce)+",\"ciphertext\":"+q(ciphertext)+",\"mac\":"+q(mac)+"}}";
        }
    }
    private static final class Parsed {
        final Header header; final List<Box> boxes;
        Parsed(Header h,List<Box> b){header=h;boxes=b;}
    }

    /** Encrypts to both participants' active verified devices, including the sending device.
     * Active device enumeration and address-key identity pinning are mandatory caller duties. */
    public static String encrypt(String senderAddress,VerifiedDevice sender,byte[] signingSeed,String peerIdentityId,
                                 List<VerifiedDevice> activeDevices,String plaintext,String replyId) {
        if(sender==null || !AccountIdentity.fromEntropy(signingSeed).publicKey.equals(sender.signingPublicKey))throw fail("Sender signing key mismatch");
        token(senderAddress,512);if(replyId!=null)token(replyId,256);
        String binding=binding(sender.identityId,peerIdentityId);
        if(plaintext==null || plaintext.length()>MAX_PLAINTEXT_BYTES)throw fail("Invalid plaintext");
        String text=trimDart(plaintext);
        if(text.isEmpty())throw fail("Empty plaintext");
        byte[] clear=utf8("{\"v\":1,\"kind\":\"text\",\"text\":"+q(text)+(replyId==null?"":",\"replyToMessageId\":"+q(replyId))+"}");
        if(clear.length>MAX_PLAINTEXT_BYTES)throw fail("Plaintext too large");
        try {
            if(activeDevices==null||activeDevices.isEmpty()||activeDevices.size()>MAX_DEVICES)throw fail("Invalid device count");
            List<VerifiedDevice> devices=new ArrayList<>(activeDevices);
            boolean peer=false,own=false; Set<String> seen=new HashSet<>();
            for(VerifiedDevice d:devices){
                if(d==null || (!d.identityId.equals(sender.identityId)&&!d.identityId.equals(peerIdentityId)))throw fail("Unexpected recipient identity");
                if(!seen.add(d.identityId+"\0"+d.deviceId))throw fail("Duplicate recipient device");
                if(d.identityId.equals(peerIdentityId))peer=true;
                if(d.identityId.equals(sender.identityId)&&d.deviceId.equals(sender.deviceId)){
                    if(!d.fingerprint.equals(sender.fingerprint))throw fail("Sender device changed");
                    own=true;
                }
            }
            if(!own||!peer)throw fail("Missing peer or sender device");
            // Refuse oversized fanout before performing cryptographic work.
            if((long)devices.size()*(4L*((clear.length+2)/3))>MAX_ENVELOPE_BYTES)throw fail("Envelope too large");
            Collections.sort(devices,(a,b)->{int cmp=a.identityId.compareTo(b.identityId);return cmp!=0?cmp:a.deviceId.compareTo(b.deviceId);});
            Header h=new Header(senderAddress,sender.identityId,sender.deviceId,binding,replyId,null);
            List<Box> boxes=new ArrayList<>();
            for(VerifiedDevice d:devices) boxes.add(seal(h,d,clear));
            String unsigned=unsigned(h,boxes);
            String envelope=signed(unsigned,b64(AccountIdentity.sign(signingSeed,utf8(unsigned))));
            if(utf8(envelope).length>MAX_ENVELOPE_BYTES)throw fail("Envelope too large");
            return envelope;
        } finally {Arrays.fill(clear,(byte)0);}
    }

    /** Inspect untrusted metadata only; never use inspect() as proof of authenticity. */
    public static Header inspect(String envelope){return parse(envelope).header;}

    /** Immutable proof minted only after production sender signature, participant binding and
     * local device AEAD validation. The caller still must independently verify directory pins and
     * the live enrollment lease; this object has no server/client ID, timestamp or receipt. */
    public static final class VerifiedEnvelope {
        public final Header header;
        public final String localIdentityId,localDeviceId,peerIdentityId,digest;
        private final String ciphertext,plaintext;
        private VerifiedEnvelope(String ciphertext,String plaintext,Header header,VerifiedDevice local,String peer){
            this.ciphertext=ciphertext;this.plaintext=plaintext;this.header=header;
            localIdentityId=local.identityId;localDeviceId=local.deviceId;peerIdentityId=peer;
            digest=org.bouncycastle.util.encoders.Hex.toHexString(sha256(utf8(ciphertext)));
        }
        public String exactCiphertext(){return ciphertext;}public String verifiedPlaintext(){return plaintext;}
        @Override public String toString(){return "VerifiedDirectEnvelope[opaque]";}
    }
    public static VerifiedEnvelope decryptVerified(String envelope,String expectedSenderAddress,VerifiedDevice sender,VerifiedDevice local,byte[] agreementSeed,String peerIdentityId,String expectedReplyId){
        String plaintext=decrypt(envelope,expectedSenderAddress,sender,local,agreementSeed,peerIdentityId,expectedReplyId);
        return new VerifiedEnvelope(envelope,plaintext,inspect(envelope),local,peerIdentityId);
    }
    /** Call with the expected sender address and trusted device/identity of the local chat.
     * peerIdentityId is the other participant relative to local identity, also for own sent messages.
     * The node-local conversation ID is intentionally not an input: Flutter binds stable identity IDs. */
    public static String decrypt(String envelope,String expectedSenderAddress,VerifiedDevice sender,VerifiedDevice local,
                                 byte[] agreementSeed,String peerIdentityId,String expectedReplyId) {
        if(sender==null||local==null||agreementSeed==null||agreementSeed.length!=32)throw fail("Missing trusted message context");
        token(expectedSenderAddress,512);if(expectedReplyId!=null)token(expectedReplyId,256);
        X25519PrivateKeyParameters privateKey=new X25519PrivateKeyParameters(agreementSeed,0);
        if(!b64(privateKey.generatePublicKey().getEncoded()).equals(local.agreementPublicKey))throw fail("Local agreement key mismatch");
        Parsed p=parse(envelope); Header h=p.header;
        if(!h.senderAddress.equalsIgnoreCase(expectedSenderAddress)||!h.senderIdentityId.equals(sender.identityId)||
                !h.senderDeviceId.equals(sender.deviceId)||!Objects.equals(h.replyToMessageId,expectedReplyId)||
                !h.conversationId.equals(binding(local.identityId,peerIdentityId))||
                (!sender.identityId.equals(local.identityId)&&!sender.identityId.equals(peerIdentityId))) throw fail("Message routing binding mismatch");
        for(Box b:p.boxes)if(!b.identity.equals(local.identityId)&&!b.identity.equals(peerIdentityId))throw fail("Unexpected participant");
        if(!DirectWire.verify(utf8(unsigned(h,p.boxes)),h.signature,sender.signingPublicKey))throw fail("Invalid sender signature");
        Box target=null;boolean peerPresent=h.senderIdentityId.equals(peerIdentityId),localPresent=h.senderIdentityId.equals(local.identityId);
        for(Box b:p.boxes){
            if(b.identity.equals(peerIdentityId))peerPresent=true;
            if(b.identity.equals(local.identityId))localPresent=true;
            if(b.identity.equals(local.identityId)&&b.device.equals(local.deviceId))target=b;
        }
        if(target==null||!peerPresent||!localPresent)throw fail("No recipient box for local device");
        byte[] clear=open(h,target,privateKey);
        try {
            if(clear.length==0 || clear.length>MAX_PLAINTEXT_BYTES)throw fail("Invalid plaintext length");
            String wire=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(clear)).toString();
            guardFraming(wire,2);
            JSONObject obj=new JSONObject(wire);
            if(!Integer.valueOf(1).equals(obj.opt("v"))||!"text".equals(obj.opt("kind"))||!(obj.opt("text") instanceof String))throw fail("Invalid plaintext");
            String text=(String)obj.opt("text");String reply=optionalReply(obj);
            if(text.isEmpty()||!Objects.equals(reply,h.replyToMessageId))throw fail("Plaintext binding mismatch");
            String canonical="{\"v\":1,\"kind\":\"text\",\"text\":"+q(text)+(reply==null?"":",\"replyToMessageId\":"+q(reply))+"}";
            if(!wire.equals(canonical))throw fail("Noncanonical plaintext");
            return text;
        } catch(SecurityException e){throw e;}catch(Exception e){throw fail("Invalid plaintext");}
        finally{Arrays.fill(clear,(byte)0);}
    }

    private static Box seal(Header h,VerifiedDevice d,byte[] clear){
        X25519PrivateKeyParameters secret=new X25519PrivateKeyParameters(RANDOM);
        byte[] nonce=new byte[12]; RANDOM.nextBytes(nonce);
        byte[] aad=aad(h,d.identityId,d.deviceId);
        byte[] encrypted=crypt(true,secret,b64(d.agreementPublicKey,32,32),nonce,aad,clear);
        int n=encrypted.length-16;
        try{return new Box(d.identityId,d.deviceId,b64(secret.generatePublicKey().getEncoded()),b64(nonce),b64(Arrays.copyOfRange(encrypted,0,n)),b64(Arrays.copyOfRange(encrypted,n,encrypted.length)));}
        finally{Arrays.fill(encrypted,(byte)0);}
    }
    private static byte[] open(Header h,Box b,X25519PrivateKeyParameters secret){
        byte[] cipher=b64(b.ciphertext,1,MAX_PLAINTEXT_BYTES),mac=b64(b.mac,16,16);
        byte[] encrypted=Arrays.copyOf(cipher,cipher.length+16);
        System.arraycopy(mac,0,encrypted,cipher.length,16);
        try{return crypt(false,secret,b64(b.ephemeral,32,32),b64(b.nonce,12,12),aad(h,b.identity,b.device),encrypted);}
        finally{Arrays.fill(encrypted,(byte)0);Arrays.fill(cipher,(byte)0);Arrays.fill(mac,(byte)0);}
    }
    private static byte[] crypt(boolean encrypt,X25519PrivateKeyParameters secret,byte[] remote,byte[] nonce,byte[] aad,byte[] input){
        byte[] shared=new byte[32],key=new byte[32];
        try{
            secret.generateSecret(new X25519PublicKeyParameters(remote,0),shared,0); // BC rejects all-zero shared keys.
            HKDFBytesGenerator hkdf=new HKDFBytesGenerator(new SHA256Digest());
            hkdf.init(new HKDFParameters(shared,utf8("Loom-Relay-Seal-v1"),aad));
            hkdf.generateBytes(key,0,key.length);
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(encrypt?Cipher.ENCRYPT_MODE:Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,nonce));
            cipher.updateAAD(aad);
            return cipher.doFinal(input);
        }catch(Exception e){throw fail("Sealed box authentication failed");}
        finally{Arrays.fill(shared,(byte)0);Arrays.fill(key,(byte)0);}
    }
    private static byte[] aad(Header h,String id,String device){
        return utf8("Loom-Direct-Box-v1\n"+h.conversationId+"\n"+h.senderAddress+"\n"+h.senderIdentityId+"\n"+h.senderDeviceId+"\n"+id+"\n"+device);
    }
    private static String binding(String a,String b){
        token(a,512);token(b,512);
        if(a.equals(b)||a.indexOf('|')>=0||b.indexOf('|')>=0)throw fail("Invalid participant identities");
        return "Loom-Direct-Participants-v1|"+(a.compareTo(b)<0?a+"|"+b:b+"|"+a);
    }
    private static String unsigned(Header h,List<Box> boxes){
        StringBuilder b=new StringBuilder("{\"v\":1,\"protocol\":"+q(PROTOCOL_VERSION)+",\"senderAddress\":"+q(h.senderAddress)+
            ",\"senderIdentityId\":"+q(h.senderIdentityId)+",\"senderDeviceId\":"+q(h.senderDeviceId)+",\"conversationId\":"+q(h.conversationId));
        if(h.replyToMessageId!=null)b.append(",\"replyToMessageId\":").append(q(h.replyToMessageId));
        b.append(",\"boxes\":[");
        for(int i=0;i<boxes.size();i++){if(i>0)b.append(',');b.append(boxes.get(i).json());}
        return b.append("]}").toString();
    }
    private static String signed(String unsigned,String signature){
        return unsigned.substring(0,unsigned.length()-1)+",\"signature\":"+q(signature)+"}";
    }
    private static String optionalReply(JSONObject obj){
        Object r=obj.opt("replyToMessageId");
        if(r==null||r==JSONObject.NULL)return null;
        if(!(r instanceof String))throw fail("Invalid reply");
        return token((String)r,256);
    }
    private static Parsed parse(String envelope){
        if(envelope==null||envelope.isEmpty()||envelope.length()>MAX_ENVELOPE_BYTES||utf8(envelope).length>MAX_ENVELOPE_BYTES)throw fail("Invalid envelope size");
        guardFraming(envelope,6);
        try{
            JSONObject obj=new JSONObject(envelope);
            if(!Integer.valueOf(1).equals(obj.opt("v"))||!PROTOCOL_VERSION.equals(obj.opt("protocol")))throw fail("Unsupported message protocol");
            Header h=new Header(field(obj,"senderAddress",512),field(obj,"senderIdentityId",512),field(obj,"senderDeviceId",256),
                field(obj,"conversationId",512),optionalReply(obj),field(obj,"signature",128));
            b64(h.signature,64,64);
            JSONArray raw=obj.optJSONArray("boxes");
            if(raw==null||raw.length()<1||raw.length()>MAX_DEVICES)throw fail("Invalid recipient boxes");
            List<Box> boxes=new ArrayList<>();Set<String> seen=new HashSet<>();Set<String> identities=new HashSet<>();identities.add(h.senderIdentityId);
            for(int i=0;i<raw.length();i++){
                JSONObject box=raw.getJSONObject(i),sealed=box.getJSONObject("sealed");
                String id=field(box,"identityId",512),dev=field(box,"deviceId",256);
                if(!seen.add(id+"\0"+dev))throw fail("Duplicate box");
                identities.add(id);
                if(!Integer.valueOf(1).equals(sealed.opt("version")))throw fail("Unsupported sealed box");
                String ephemeral=field(sealed,"ephemeralPublicKey",128),nonce=field(sealed,"nonce",128),
                    cipher=field(sealed,"ciphertext",((MAX_PLAINTEXT_BYTES+2)/3)*4),mac=field(sealed,"mac",128);
                b64(ephemeral,32,32);b64(nonce,12,12);b64(cipher,1,MAX_PLAINTEXT_BYTES);b64(mac,16,16);
                boxes.add(new Box(id,dev,ephemeral,nonce,cipher,mac));
            }
            if(identities.size()!=2)throw fail("Invalid participant count");
            List<String> ids=new ArrayList<>(identities);
            if(!binding(ids.get(0),ids.get(1)).equals(h.conversationId))throw fail("Invalid conversation binding");
            Collections.sort(boxes,(a,b)->{int cmp=a.identity.compareTo(b.identity);return cmp!=0?cmp:a.device.compareTo(b.device);});
            // Flutter emits canonical wire JSON. Reject duplicates, unknown fields and alternate encodings.
            if(!envelope.equals(signed(unsigned(h,boxes),h.signature)))throw fail("Noncanonical envelope");
            return new Parsed(h,boxes);
        }catch(SecurityException e){throw e;}catch(Exception e){throw fail("Malformed envelope");}
    }
    /** Bound stack depth before parsing attacker-controlled envelope or authenticated plaintext. */
    private static void guardFraming(String json,int maxDepth){
        int depth=0;boolean quoted=false,escaped=false;
        for(int i=0;i<json.length();i++){
            char c=json.charAt(i);
            if(quoted){if(escaped)escaped=false;else if(c=='\\')escaped=true;else if(c=='"')quoted=false;}
            else if(c=='"')quoted=true;
            else if(c=='{'||c=='['){if(++depth>maxDepth)throw fail("Excessive nesting");}
            else if(c=='}'||c==']'){if(--depth<0)throw fail("Invalid framing");}
        }
        if(depth!=0||quoted)throw fail("Invalid framing");
    }
    /** Exact original Dart whitespace normalization, reused by content escaping. */
    public static String trimDart(String s){
        int start=0,end=s.length();
        while(start<end&&isWhitespace(s.charAt(start)))start++;
        while(end>start&&isWhitespace(s.charAt(end-1)))end--;
        return s.substring(start,end);
    }
    private static boolean isWhitespace(char c){return c==0xFEFF||c==0x85||c==0xA0||c==0x1680||(c>=0x2000&&c<=0x200A)||c==0x2028||c==0x2029||c==0x202F||c==0x205F||c==0x3000||c==0x20||(c>=9&&c<=13);}
}
