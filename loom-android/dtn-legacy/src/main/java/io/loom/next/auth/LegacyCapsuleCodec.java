/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.auth;

import io.loom.next.dtn.DtnWire;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.security.*;
import java.text.SimpleDateFormat;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.X25519PublicKeyParameters;
import org.json.*;
import static io.loom.next.auth.DirectWire.*;

/** Exact original Loom legacy DTN compatibility framing. The outer seal authenticates the
 * recipient-only ciphertext, NOT sender identity or capsule clientId. Never deliver a capsule
 * until ordinary Direct-v1 verification and durable envelope fingerprint deduplication. */
public final class LegacyCapsuleCodec {
    public static final long SLOT_MS=6L*3600000, GENERATION_MS=5L*86400000, TTL_MS=7L*86400000;
    private static final int MAX_CLEAR=240*1024,MAX_SEALED=1024*1024;
    private static final long MIN_TIME=1577836800000L,MAX_TIME=7258118400000L;
    private static final String KIND="loom.legacy-dtn.sealed.v1";
    private static final SecureRandom RANDOM=new SecureRandom();
    private LegacyCapsuleCodec(){}
    public static final class Capsule {
        public final String conversationId,clientId,senderAddress,ciphertext,replyToMessageId,createdAt;
        private final String metadataJson;
        public Capsule(String conversation,String client,String address,String ciphertext,String reply,String createdAt){this(conversation,client,address,ciphertext,reply,createdAt,"{\"e2ee\":true}");}
        private Capsule(String conversation,String client,String address,String ciphertext,String reply,String createdAt,String metadata){
            conversationId=bounded(conversation,256);clientId=bounded(client,256);senderAddress=bounded(address,512);this.ciphertext=bounded(ciphertext,MAX_CLEAR);replyToMessageId=reply==null?null:bounded(reply,256);this.createdAt=bounded(createdAt,64);parseTime(createdAt);metadataJson=metadata;
            if(utf8(metadata).length>32*1024)throw fail("Legacy metadata too large");
        }
        private byte[] encode(){return utf8("{\"version\":1,\"conversationId\":"+q(conversationId)+",\"clientId\":"+q(clientId)+",\"senderAddress\":"+q(senderAddress)+",\"type\":\"text\",\"ciphertext\":"+q(ciphertext)+",\"protocolVersion\":\"Loom-Direct-v1\",\"createdAt\":"+q(createdAt)+(replyToMessageId==null?"":",\"replyToMessageId\":"+q(replyToMessageId))+",\"metadata\":"+metadataJson+"}");}
        @Override public String toString(){return "LegacyCapsule[opaque, sender unverified]";}
    }
    public static final class Draft {
        public final String packetId;private final byte[] mailbox,payload;
        private Draft(String id,byte[] mailbox,byte[] payload){packetId=id;this.mailbox=mailbox.clone();this.payload=payload.clone();}
        public byte[] mailboxToken(){return mailbox.clone();}public byte[] encryptedPayload(){return payload.clone();}
        public byte[] exactOuter(long now){long expiry=expiryBucket(now);return DtnWire.encodeOuter(new DtnWire.Outer(packetId,DtnWire.Scope.GLOBAL_RELAY,mailbox,expiry,DtnWire.Priority.NORMAL,6,0,4,payload));}
        @Override public String toString(){return "LegacySealedDraft[opaque]";}
    }
    private static long time(long ms){if(ms<MIN_TIME||ms>=MAX_TIME)throw fail("Invalid legacy time");return ms;}
    private static String bounded(String s,int max){token(s,max);if(!s.equals(s.trim()))throw fail("Invalid legacy field");return s;}
    private static String b64u(byte[] b){return b64(b).replace('+','-').replace('/','_').replace("=","");}
    public static long parseTime(String value){try{if(!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]{3}(?:[0-9]{3})?)?Z"))throw fail("Invalid legacy date");String ms=value.length()==20?value.substring(0,19)+".000Z":value.substring(0,23)+"Z";SimpleDateFormat f=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",Locale.ROOT);f.setLenient(false);f.setTimeZone(TimeZone.getTimeZone("UTC"));Date d=f.parse(ms);if(!f.format(d).equals(ms))throw fail("Invalid legacy date");return time(d.getTime());}catch(java.text.ParseException e){throw fail("Invalid legacy date");}}
    public static String isoMillis(long ms){SimpleDateFormat f=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",Locale.ROOT);f.setTimeZone(TimeZone.getTimeZone("UTC"));return f.format(new Date(time(ms)));}
    public static int generation(long now){return Math.toIntExact(time(now)/GENERATION_MS);}
    public static long expiryBucket(long now){long target=time(now)+6L*86400000;return ((target+3599999L)/3600000L)*3600000L;}
    public static String deterministicPacketId(String client,String device,int generation){bounded(client,256);bounded(device,256);if(generation<0)throw fail("Invalid packet generation");String json=generation==0?"[\"Loom-Legacy-DTN-PacketId-v1\","+q(client)+","+q(device)+"]":"[\"Loom-Legacy-DTN-PacketId-v2\","+generation+","+q(client)+","+q(device)+"]";return "pkt_"+b64u(sha256(utf8(json)));}
    public static byte[] mailboxToken(String agreementPublicKey,long now){time(now);byte[] pub=b64(agreementPublicKey,32,32),domain=utf8("Loom-Relay-RecipientTag-v1"),epoch=utf8(Long.toString(now/SLOT_MS));ByteBuffer input=ByteBuffer.allocate(domain.length+pub.length+epoch.length);input.put(domain).put(pub).put(epoch);return Arrays.copyOf(sha256(input.array()),18);}
    public static byte[] associatedData(String packetId,byte[] mailbox,String device){bounded(packetId,128);bounded(device,256);if(mailbox==null||mailbox.length!=18)throw fail("Invalid legacy mailbox");return utf8("[\"Loom-Legacy-DTN-AAD-v1\","+q(packetId)+","+q(b64u(mailbox))+","+q(device)+"]");}
    private static byte[] key(X25519PrivateKeyParameters own,byte[] remote,byte[] aad)throws GeneralSecurityException{byte[] shared=new byte[32],prk=null;try{own.generateSecret(new X25519PublicKeyParameters(remote,0),shared,0);Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(utf8("Loom-Relay-Seal-v1"),"HmacSHA256"));prk=mac.doFinal(shared);mac.init(new SecretKeySpec(prk,"HmacSHA256"));mac.update(aad);mac.update((byte)1);return mac.doFinal();}finally{Arrays.fill(shared,(byte)0);if(prk!=null)Arrays.fill(prk,(byte)0);}}
    /** Low-level compatible cryptographic primitive; production mirror must pass authoritative online evidence. */
    public static Draft seal(Capsule capsule,VerifiedDevice recipient,long now,int generation)throws GeneralSecurityException {if(recipient==null)throw fail("Missing verified recipient");return sealWire(capsule,recipient.deviceId,recipient.agreementPublicKey,now,generation);}
    static Draft sealWire(Capsule capsule,String recipientDeviceId,String agreementPublicKey,long now,int gen)throws GeneralSecurityException{
        Objects.requireNonNull(capsule);byte[] clear=capsule.encode();if(clear.length<1||clear.length>MAX_CLEAR)throw fail("Legacy capsule too large");byte[] mailbox=mailboxToken(agreementPublicKey,now),nonce=new byte[12],derived=null;String packet=deterministicPacketId(capsule.clientId,recipientDeviceId,gen);byte[] aad=associatedData(packet,mailbox,recipientDeviceId);X25519PrivateKeyParameters ephemeral=new X25519PrivateKeyParameters(RANDOM);RANDOM.nextBytes(nonce);
        try{derived=key(ephemeral,b64(agreementPublicKey,32,32),aad);Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(derived,"AES"),new GCMParameterSpec(128,nonce));c.updateAAD(aad);byte[] combined=c.doFinal(clear);int n=combined.length-16;String json="{\"kind\":"+q(KIND)+",\"sealed\":{\"version\":1,\"ephemeralPublicKey\":"+q(b64(ephemeral.generatePublicKey().getEncoded()))+",\"nonce\":"+q(b64(nonce))+",\"ciphertext\":"+q(b64(Arrays.copyOf(combined,n)))+",\"mac\":"+q(b64(Arrays.copyOfRange(combined,n,combined.length)))+"}}";return new Draft(packet,mailbox,utf8(json));}finally{Arrays.fill(clear,(byte)0);Arrays.fill(nonce,(byte)0);if(derived!=null)Arrays.fill(derived,(byte)0);}
    }
    /** Strict local-device outer scope, expected packet and mailbox, private key match, 7-day tag window. */
    public static Capsule open(byte[] exactOuter,String expectedPacket,byte[] expectedMailbox,VerifiedDevice local,byte[] agreementSeed,long now)throws GeneralSecurityException,JSONException {if(local==null)throw fail("Missing verified local device");return openWire(exactOuter,expectedPacket,expectedMailbox,local.deviceId,local.agreementPublicKey,agreementSeed,now);}
    static Capsule openWire(byte[] exactOuter,String expectedPacket,byte[] expectedMailbox,String localDevice,String localPublic,byte[] agreementSeed,long now)throws GeneralSecurityException,JSONException {
        time(now);if(agreementSeed==null||agreementSeed.length!=32||expectedMailbox==null||expectedMailbox.length!=18)throw fail("Invalid local legacy binding");DtnWire.Outer outer=DtnWire.decodeOuter(exactOuter);if(outer.scope!=DtnWire.Scope.GLOBAL_RELAY||outer.expiredAt(now)||outer.expiresAtMillis-now>TTL_MS||!outer.packetId.equals(expectedPacket)||!MessageDigest.isEqual(outer.mailboxToken(),expectedMailbox))throw fail("Legacy outer binding mismatch");
        X25519PrivateKeyParameters own=new X25519PrivateKeyParameters(agreementSeed,0);if(!b64(own.generatePublicKey().getEncoded()).equals(localPublic))throw fail("Local agreement key mismatch");boolean tag=false;long slot=now/SLOT_MS;for(long offset=-28;offset<=1;offset++){long candidate=(slot+offset)*SLOT_MS;if(candidate>=MIN_TIME&&MessageDigest.isEqual(mailboxToken(localPublic,candidate),expectedMailbox))tag=true;}if(!tag)throw fail("Unknown local mailbox");
        JSONObject wrapper=strict(outer.encryptedPayload(),MAX_SEALED,4);if(!KIND.equals(wrapper.opt("kind"))||wrapper.length()!=2)throw fail("Unsupported legacy payload");JSONObject sealed=wrapper.getJSONObject("sealed");if(sealed.length()!=5||!Integer.valueOf(1).equals(sealed.opt("version")))throw fail("Unsupported legacy seal");byte[] ephemeral=b64(field(sealed,"ephemeralPublicKey",128),32,32),nonce=b64(field(sealed,"nonce",128),12,12),cipher=b64(field(sealed,"ciphertext",512*1024),1,MAX_CLEAR),mac=b64(field(sealed,"mac",128),16,16);byte[] aad=associatedData(expectedPacket,expectedMailbox,localDevice),derived=null,clear=null;
        try{derived=key(own,ephemeral,aad);Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.DECRYPT_MODE,new SecretKeySpec(derived,"AES"),new GCMParameterSpec(128,nonce));c.updateAAD(aad);clear=c.doFinal(ByteBuffer.allocate(cipher.length+16).put(cipher).put(mac).array());JSONObject capsule=strict(clear,MAX_CLEAR,8);if(!Integer.valueOf(1).equals(capsule.opt("version"))||!"text".equals(capsule.opt("type"))||!"Loom-Direct-v1".equals(capsule.opt("protocolVersion")))throw fail("Unsupported legacy capsule");Set<String> allowed=new HashSet<>(Arrays.asList("version","conversationId","clientId","senderAddress","type","ciphertext","protocolVersion","createdAt","replyToMessageId","metadata"));Iterator<String> keys=capsule.keys();while(keys.hasNext())if(!allowed.contains(keys.next()))throw fail("Unexpected legacy capsule field");Object meta=capsule.opt("metadata");if(meta!=null&&!(meta instanceof JSONObject))throw fail("Invalid legacy metadata");String resultMeta=meta==null?"{}":meta.toString();Capsule result=new Capsule(field(capsule,"conversationId",256),field(capsule,"clientId",256),field(capsule,"senderAddress",512),field(capsule,"ciphertext",MAX_CLEAR),capsule.isNull("replyToMessageId")?null:field(capsule,"replyToMessageId",256),field(capsule,"createdAt",64),resultMeta);
            boolean matches=expectedPacket.equals(deterministicPacketId(result.clientId,localDevice,0));for(int g=Math.max(1,generation(now)-2);g<=generation(now)+1;g++)matches|=expectedPacket.equals(deterministicPacketId(result.clientId,localDevice,g));if(!matches)throw fail("Legacy packet/client binding mismatch");return result;
        }finally{if(derived!=null)Arrays.fill(derived,(byte)0);if(clear!=null)Arrays.fill(clear,(byte)0);}
    }
    /** Strict JSON grammar/duplicate check before platform parser: no malformed UTF8/deep JSON. */
    private static JSONObject strict(byte[] bytes,int max,int depth)throws JSONException {if(bytes==null||bytes.length<1||bytes.length>max)throw fail("Invalid legacy JSON size");String text;try{text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();}catch(CharacterCodingException e){throw fail("Invalid legacy UTF8");}Scanner s=new Scanner(text,depth);s.value(0);s.ws();if(s.i!=text.length())throw fail("Trailing JSON");return new JSONObject(text);}
    private static final class Scanner {final String s;final int depth;int i,nodes;Scanner(String s,int depth){this.s=s;this.depth=depth;}void ws(){while(i<s.length()&&" \r\n\t".indexOf(s.charAt(i))>=0)i++;}boolean eat(char c){ws();if(i<s.length()&&s.charAt(i)==c){i++;return true;}return false;}String string()throws JSONException{ws();int start=i;if(!eat('"'))throw fail("Invalid JSON string");while(i<s.length()){char c=s.charAt(i++);if(c=='"'){String st=new JSONArray("["+s.substring(start,i)+"]").getString(0);q(st);return st;}if(c<32)throw fail("Invalid JSON control");if(c=='\\'){if(i>=s.length())throw fail("Invalid JSON escape");char e=s.charAt(i++);if(e=='u'){for(int x=0;x<4;x++)if(i>=s.length()||Character.digit(s.charAt(i++),16)<0)throw fail("Invalid JSON escape");}else if("\"\\/bfnrt".indexOf(e)<0)throw fail("Invalid JSON escape");}}throw fail("Unterminated JSON string");}void value(int d)throws JSONException{ws();if(d>depth||++nodes>16384||i>=s.length())throw fail("Legacy JSON bounds");char c=s.charAt(i);if(c=='{'){i++;Set<String> seen=new HashSet<>();if(eat('}'))return;do{if(!seen.add(string())||!eat(':'))throw fail("Duplicate or invalid JSON key");value(d+1);}while(eat(','));if(!eat('}'))throw fail("Invalid JSON object");}else if(c=='['){i++;if(eat(']'))return;do{value(d+1);}while(eat(','));if(!eat(']'))throw fail("Invalid JSON array");}else if(c=='"')string();else{int start=i;while(i<s.length()&&" \r\n\t,]}".indexOf(s.charAt(i))<0)i++;String raw=s.substring(start,i);if(!raw.equals("true")&&!raw.equals("false")&&!raw.equals("null")&&!raw.matches("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?"))throw fail("Invalid JSON primitive");}}}
}
