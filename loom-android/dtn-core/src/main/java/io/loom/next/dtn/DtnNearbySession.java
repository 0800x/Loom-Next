/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.dtn;

import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.text.ParsePosition;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.bouncycastle.crypto.digests.SHA256Digest;
import org.bouncycastle.crypto.generators.HKDFBytesGenerator;
import org.bouncycastle.crypto.params.HKDFParameters;
import org.bouncycastle.math.ec.rfc7748.X25519;
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;
import org.bouncycastle.util.encoders.Base64;

/** Original nearby proof-of-possession bootstrap and AES-GCM wire. This
 * authenticates a LINK DEVICE only, not a Loom account, recipient, gateway
 * or relay authorization. No message cleartext ever enters the typed session.
 *
 * The original wire uses equal keys/AAD in both directions. Preserve that
 * interoperability but reject reflection by tracking all locally emitted
 * nonces for the bounded connection and enforcing transfer/ACK state+IDs.
 */
public final class DtnNearbySession implements AutoCloseable {
    private static final String BOOT="loom-nearby-dtn-peer-bootstrap-v1", LINK="Loom-Nearby-DTN-Peer-Link-v1";
    public static final int MAX_HELLO_BYTES=16*1024,MAX_PROTECTED_BYTES=320*1024,MAX_EXCHANGES=128;
    private static final long MAX_SKEW=120000L;
    public interface Signer { byte[] devicePublicKey(); byte[] sign(byte[] canonical); }
    private final String sessionId,remoteFingerprint;private final boolean remoteCanCarry;
    private byte[] key; private final SecureRandom random;
    private long sendSequence,highestReceived=-1;private final HashSet<String> sentNonces=new HashSet<>();
    private String outgoingTransmission,outgoingPacket,incomingTransmission,incomingPacket;
    private enum Duplex { FIRST_SEND, FIRST_RECEIVE, SECOND_SEND, SECOND_RECEIVE, DONE }
    private Duplex duplex;
    private byte[] outstandingProbeNonce;
    private DtnWire.Transfer prefetched;private byte[] prefetchedWireDigest;private long prefetchedSequence;
    private static final byte[] TURN={0x43,0x4e,0x44,0x58,1},PROBE={0x43,0x4e,0x52,0x50,1},PROBE_ACK={0x43,0x4e,0x52,0x41,1};
    public enum IncomingKind { TRANSFER, TURN, PROBE_REJECTED, PROBE_CANDIDATE_ACCEPTED }
    /** Optional application worker callback; must return true only for the exact
     * sealed packet after verified local recipient candidate commit. This is
     * advisory, never an authenticated delivery receipt or custody grant. */
    public interface RecipientCandidateAcceptor { boolean accept(byte[] exactOuter)throws Exception; }
    public static final class Incoming {
        public final IncomingKind kind;public final int turnBudget;public final String packetId;private final byte[] reply;
        private Incoming(IncomingKind kind,int budget,String packet,byte[] reply){this.kind=kind;turnBudget=budget;packetId=packet;this.reply=reply;}
        public byte[] protectedProbeRejection(){if(kind!=IncomingKind.PROBE_REJECTED)throw bad("not probe rejection");return reply.clone();}
        public byte[] protectedProbeResponse(){if(kind!=IncomingKind.PROBE_REJECTED&&kind!=IncomingKind.PROBE_CANDIDATE_ACCEPTED)throw bad("not probe response");return reply.clone();}
    }
    private DtnNearbySession(byte[] key,String sessionId,Hello remote,SecureRandom random){
        this.key=key;this.sessionId=sessionId;this.remoteCanCarry=remote.canCarry;this.random=random;
        remoteFingerprint=url(sha256(remote.device));
    }
    public String remoteFingerprint(){return remoteFingerprint;}
    public boolean remoteCanStoreCarry(){return remoteCanCarry;}
    public boolean recipientAuthorized(){return false;}
    public boolean gatewayAuthorized(){return false;}
    public static final class Initiator implements AutoCloseable {
        private byte[] ephemeral;private final Hello hello;private final SecureRandom random;
        private Initiator(Signer signer,boolean carry,long now,SecureRandom random){
            this.random=random;ephemeral=randomBytes(random,32);
            try{hello=create("initiator",url(randomBytes(random,24)),signer,ephemeral,carry,now,random);}catch(RuntimeException fail){Arrays.fill(ephemeral,(byte)0);ephemeral=null;throw fail;}
        }
        public byte[] hello(){if(ephemeral==null)throw bad("initiator closed");return hello.wire();}
        public synchronized DtnNearbySession finish(byte[] response,long now){
            if(ephemeral==null)throw bad("initiator closed");byte[] e=ephemeral;ephemeral=null;
            try{Hello remote=parseHello(response,"responder",hello.session,now);return derive(e,hello,remote,remote,random);}finally{Arrays.fill(e,(byte)0);}
        }
        @Override public synchronized void close(){if(ephemeral!=null){Arrays.fill(ephemeral,(byte)0);ephemeral=null;}}
    }
    public static final class Response implements AutoCloseable {
        private final Hello hello;public final DtnNearbySession session;
        private Response(Hello hello,DtnNearbySession session){this.hello=hello;this.session=session;}
        public byte[] hello(){return hello.wire();}
        @Override public void close(){session.close();}
    }
    public static Initiator initiate(Signer signer,boolean canCarry,long now){return new Initiator(signer,canCarry,now,new SecureRandom());}
    static Initiator initiate(Signer signer,boolean canCarry,long now,SecureRandom random){return new Initiator(signer,canCarry,now,random);}
    public static Response respond(byte[] initiatorHello,Signer signer,boolean canCarry,long now){return respond(initiatorHello,signer,canCarry,now,new SecureRandom());}
    static Response respond(byte[] initiatorHello,Signer signer,boolean canCarry,long now,SecureRandom random){
        Hello remote=parseHello(initiatorHello,"initiator",null,now);
        byte[] ephemeral=randomBytes(random,32);
        try{Hello local=create("responder",remote.session,signer,ephemeral,canCarry,now,random);return new Response(local,derive(ephemeral,remote,local,remote,random));}finally{Arrays.fill(ephemeral,(byte)0);}
    }
    private static final class Hello {
        final String role,session,issued;final byte[] device,ephemeral,nonce,signature;final boolean canCarry;
        Hello(String role,String session,byte[] device,byte[] ephemeral,byte[] nonce,String issued,boolean carry,byte[] signature){
            this.role=role;this.session=session;this.device=device.clone();this.ephemeral=ephemeral.clone();this.nonce=nonce.clone();this.issued=issued;this.canCarry=carry;this.signature=signature.clone();
        }
        byte[] canonical(){return utf8("[\""+BOOT+"\",\""+role+"\",\""+session+"\",\""+url(device)+"\",\""+url(ephemeral)+"\",\""+url(nonce)+"\",\""+issued+"\","+canCarry+"]");}
        byte[] wire(){return utf8("{\"kind\":\""+BOOT+"\",\"version\":1,\"role\":\""+role+"\",\"sessionId\":\""+session+"\",\"devicePublicKey\":\""+url(device)+"\",\"ephemeralPublicKey\":\""+url(ephemeral)+"\",\"nonce\":\""+url(nonce)+"\",\"issuedAt\":\""+issued+"\",\"canStoreCarry\":"+canCarry+",\"signature\":\""+url(signature)+"\"}");}
    }
    private static Hello create(String role,String id,Signer signer,byte[] ephemeral,boolean carry,long now,SecureRandom random){
        if(signer==null)throw bad("signer required");byte[] pub=signer.devicePublicKey();if(pub==null||pub.length!=32)throw bad("device key");
        byte[] ephemeralPublic=new byte[32];X25519.scalarMultBase(ephemeral,0,ephemeralPublic,0);
        Hello unsigned=new Hello(role,id,pub,ephemeralPublic,randomBytes(random,24),iso(now),carry,new byte[0]);
        byte[] sig=signer.sign(unsigned.canonical());if(sig==null||sig.length!=64)throw bad("signature");
        Hello result=new Hello(role,id,pub,unsigned.ephemeral,unsigned.nonce,unsigned.issued,carry,sig);
        verify(result);return result;
    }
    private static Hello parseHello(byte[] wire,String role,String expectedSession,long now){
        Map<String,Object> j=flatJson(wire,MAX_HELLO_BYTES);
        if(j.size()!=10||!BOOT.equals(j.get("kind"))||!Long.valueOf(1).equals(j.get("version"))||!role.equals(j.get("role"))||!(j.get("canStoreCarry") instanceof Boolean))throw bad("hello fields");
        String session=str(j,"sessionId",32),issued=str(j,"issuedAt",24);
        decodeUrl(session,24);
        if(expectedSession!=null&&!expectedSession.equals(session))throw bad("transcript session");
        long dt=parseIso(issued);
        if(now<dt-MAX_SKEW||now>dt+MAX_SKEW)throw bad("stale hello");
        Hello h=new Hello(role,session,decodeUrl(str(j,"devicePublicKey",43),32),decodeUrl(str(j,"ephemeralPublicKey",43),32),
            decodeUrl(str(j,"nonce",32),24),issued,(Boolean)j.get("canStoreCarry"),decodeUrl(str(j,"signature",86),64));
        verify(h);return h;
    }
    private static void verify(Hello h){
        Ed25519Signer verify=new Ed25519Signer();verify.init(false,new Ed25519PublicKeyParameters(h.device,0));byte[] content=h.canonical();
        verify.update(content,0,content.length);if(!verify.verifySignature(h.signature))throw bad("proof of possession");
    }
    private static DtnNearbySession derive(byte[] local,Hello initiator,Hello responder,Hello remote,SecureRandom random){
        if(Arrays.equals(initiator.device,responder.device)||Arrays.equals(initiator.ephemeral,responder.ephemeral))throw bad("self/reflected hello");
        byte[] shared=new byte[32],k=new byte[32],transcript=null;
        try{
            if(!X25519.calculateAgreement(local,0,remote.ephemeral,0,shared,0))throw bad("all-zero agreement");
            transcript=sha256(join(initiator.canonical(),utf8(url(initiator.signature)),responder.canonical(),utf8(url(responder.signature))));
            HKDFBytesGenerator hkdf=new HKDFBytesGenerator(new SHA256Digest());hkdf.init(new HKDFParameters(shared,transcript,utf8(LINK)));hkdf.generateBytes(k,0,k.length);
            DtnNearbySession s=new DtnNearbySession(k,initiator.session,remote,random);k=null;return s;
        }catch(RuntimeException invalid){throw bad("ephemeral agreement");}
        finally{Arrays.fill(shared,(byte)0);if(k!=null)Arrays.fill(k,(byte)0);if(transcript!=null)Arrays.fill(transcript,(byte)0);}
    }
    /** Kind-4 original encounter control: initiator sends first, responder may
     * send only after an authenticated turn. No recipient/gateway authority. */
    public synchronized void enableDuplex(boolean initiator){
        idle();if(duplex!=null||sendSequence!=0||highestReceived!=-1)throw bad("duplex already started");
        duplex=initiator?Duplex.FIRST_SEND:Duplex.FIRST_RECEIVE;
    }
    private void sending(){if(duplex!=null&&duplex!=Duplex.FIRST_SEND&&duplex!=Duplex.SECOND_SEND)throw bad("not local turn");}
    private void receiving(){if(duplex!=null&&duplex!=Duplex.FIRST_RECEIVE&&duplex!=Duplex.SECOND_RECEIVE)throw bad("not peer turn");}
    public synchronized byte[] sendDuplexTurn(int budget){
        idle();if(duplex==Duplex.FIRST_SEND){if(budget<0||budget>50)throw bad("turn budget");}
        else if(duplex!=Duplex.SECOND_SEND||budget!=0)throw bad("unexpected turn");
        byte[] raw=Arrays.copyOf(TURN,6);raw[5]=(byte)budget;byte[] result=seal(raw);
        duplex=duplex==Duplex.FIRST_SEND&&budget>0?Duplex.SECOND_RECEIVE:Duplex.DONE;return result;
    }
    /** Authenticate a single received frame ONCE. A transfer is staged only
     * in this session until custody calls receiveTransfer on the exact bytes.
     * Without explicit verified recipient candidate intake, probe payload is
     * NEVER parsed, returned or persisted and the original negative reply is emitted. */
    public synchronized Incoming receiveDuplex(byte[] sealed){return receiveDuplex(sealed,null);}
    public synchronized Incoming receiveDuplex(byte[] sealed,RecipientCandidateAcceptor acceptor){
        idle();if(duplex==null)throw bad("duplex not enabled");receiving();DecodedClear d=openClear(sealed);
        try{
            if(prefix(d.clear,TURN)){
                if(d.clear.length!=6)throw bad("turn length");int budget=d.clear[5]&255;
                if(budget>50||duplex==Duplex.SECOND_RECEIVE&&budget!=0)throw bad("turn budget");
                highestReceived=d.sequence;duplex=duplex==Duplex.FIRST_RECEIVE&&budget>0?Duplex.SECOND_SEND:Duplex.DONE;
                return new Incoming(IncomingKind.TURN,budget,null,null);
            }
            if(prefix(d.clear,PROBE)){
                if(d.clear.length<=21)throw bad("recipient probe length");
                byte[] reply=Arrays.copyOf(PROBE_ACK,22);System.arraycopy(d.clear,5,reply,5,16);
                // Consume sequence before invoking application code. Even an exception
                // cannot replay this authenticated request in the same session.
                highestReceived=d.sequence;boolean accepted=false;
                if(acceptor!=null){byte[] outer=Arrays.copyOfRange(d.clear,21,d.clear.length);
                    try{accepted=acceptor.accept(outer);}catch(Exception unavailable){accepted=false;}finally{Arrays.fill(outer,(byte)0);}}
                requireOpen();reply[21]=(byte)(accepted?1:0);return new Incoming(accepted?IncomingKind.PROBE_CANDIDATE_ACCEPTED:IncomingKind.PROBE_REJECTED,0,null,seal(reply));
            }
            DtnWire.PeerFrame frame=DtnWire.decodeFrame(d.clear);if(!(frame instanceof DtnWire.Transfer))throw bad("expected opaque transfer or turn");
            prefetched=(DtnWire.Transfer)frame;prefetchedWireDigest=sha256(sealed);prefetchedSequence=d.sequence;
            return new Incoming(IncomingKind.TRANSFER,0,prefetched.packetId,null);
        }catch(RuntimeException failure){close();throw failure;}finally{Arrays.fill(d.clear,(byte)0);}
    }
    private static boolean prefix(byte[] value,byte[] prefix){if(value.length<prefix.length)return false;for(int i=0;i<prefix.length;i++)if(value[i]!=prefix[i])return false;return true;}
    /** Exact original CNRP recipient-only probe. No Prepared custody reservation
     * or copy grant; a caller must retain every copy regardless of response. */
    public synchronized byte[] sendRecipientProbe(byte[] exactOuter){
        idle();if(duplex==null)throw bad("duplex not enabled");sending();
        if(exactOuter==null||exactOuter.length<1||exactOuter.length>DtnWire.MAX_LINK_CLEAR_BYTES-21)throw bad("recipient probe size");
        DtnWire.decodeOuter(exactOuter);byte[] nonce=randomBytes(random,16),clear=join(PROBE,nonce,exactOuter);
        try{byte[] wire=seal(clear);outstandingProbeNonce=nonce;nonce=null;return wire;}
        finally{Arrays.fill(clear,(byte)0);if(nonce!=null)Arrays.fill(nonce,(byte)0);}
    }
    /** Boolean is remote advisory acceptance only. Never reduce local copies,
     * synthesize an outgoing receipt, or promote peer authorization from it. */
    public synchronized boolean receiveRecipientProbeReply(byte[] sealed){
        requireOpen();sending();if(outstandingProbeNonce==null||outgoingTransmission!=null||incomingTransmission!=null)throw bad("unexpected recipient probe response");
        DecodedClear d=null;try{
            d=openClear(sealed);if(d.clear.length!=22||!prefix(d.clear,PROBE_ACK)||(d.clear[21]&255)>1||!MessageDigest.isEqual(outstandingProbeNonce,Arrays.copyOfRange(d.clear,5,21)))throw bad("recipient probe correlation");
            highestReceived=d.sequence;boolean accepted=d.clear[21]==1;Arrays.fill(outstandingProbeNonce,(byte)0);outstandingProbeNonce=null;return accepted;
        }catch(RuntimeException invalid){close();throw invalid;}finally{if(d!=null)Arrays.fill(d.clear,(byte)0);}
    }
    /** Sender may only emit a real opaque prepared transfer. Caller custody
     * must compare exact prepared bytes before allowing this. */
    public synchronized byte[] sendTransfer(DtnWire.Transfer t){
        idle();sending();byte[] sealed=seal(DtnWire.encodeFrame(t));outgoingTransmission=t.transmissionId;outgoingPacket=t.packetId;return sealed;
    }
    public synchronized DtnWire.HopAck receiveAck(byte[] sealed){
        requireOpen();sending();if(outgoingTransmission==null||incomingTransmission!=null)throw bad("unexpected ACK");
        Decoded d=open(sealed);if(!(d.frame instanceof DtnWire.HopAck))throw bad("expected hop ACK");
        DtnWire.HopAck a=(DtnWire.HopAck)d.frame;if(!outgoingTransmission.equals(a.transmissionId)||!outgoingPacket.equals(a.packetId))throw bad("ACK binding");
        highestReceived=d.sequence;outgoingTransmission=null;outgoingPacket=null;return a;
    }
    public synchronized DtnWire.Transfer receiveTransfer(byte[] sealed){
        requireOpen();receiving();DtnWire.Transfer t;long sequence;
        if(duplex!=null){
            if(prefetched==null||outgoingTransmission!=null||incomingTransmission!=null||sealed==null||sealed.length>MAX_PROTECTED_BYTES)throw bad("no staged duplex transfer");
            byte[] digest=sha256(sealed);boolean exact=MessageDigest.isEqual(digest,prefetchedWireDigest);Arrays.fill(digest,(byte)0);
            if(!exact){close();throw bad("staged transfer mismatch");}
            t=prefetched;sequence=prefetchedSequence;prefetched=null;Arrays.fill(prefetchedWireDigest,(byte)0);prefetchedWireDigest=null;
        }else{idle();Decoded d=open(sealed);if(!(d.frame instanceof DtnWire.Transfer))throw bad("expected opaque transfer");t=(DtnWire.Transfer)d.frame;sequence=d.sequence;}
        highestReceived=sequence;incomingTransmission=t.transmissionId;incomingPacket=t.packetId;return t;
    }
    /** Only call after a durable custody commit/duplicate verification. A hop
     * acknowledgment never claims end-to-end delivery. */
    public synchronized byte[] sendAck(DtnWire.HopAck a){
        requireOpen();receiving();if(incomingTransmission==null||outgoingTransmission!=null||!incomingTransmission.equals(a.transmissionId)||!incomingPacket.equals(a.packetId))throw bad("custody ACK binding");
        byte[] result=seal(DtnWire.encodeFrame(a));incomingTransmission=null;incomingPacket=null;return result;
    }
    private void idle(){requireOpen();if(outgoingTransmission!=null||incomingTransmission!=null||prefetched!=null||outstandingProbeNonce!=null)throw bad("exchange in flight");}
    private void requireOpen(){if(key==null)throw bad("link closed");}
    private byte[] seal(byte[] clear){
        requireOpen();if(clear.length<1||clear.length>DtnWire.MAX_LINK_CLEAR_BYTES||((long)clear.length+30)/3*4+128>MAX_PROTECTED_BYTES||sendSequence>=MAX_EXCHANGES||sentNonces.size()>=MAX_EXCHANGES)throw bad("link send bound");
        long sequence=sendSequence;byte[] nonce=randomBytes(random,12);
        String nonceTag=url(nonce);if(!sentNonces.add(nonceTag))throw bad("repeated local nonce");
        try{
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,nonce));cipher.updateAAD(aad(sequence));
            byte[] box=join(nonce,cipher.doFinal(clear));byte[] wire=utf8("{\"v\":1,\"sessionId\":\""+sessionId+"\",\"sequence\":"+sequence+",\"box\":\""+Base64.toBase64String(box)+"\"}");
            if(wire.length>MAX_PROTECTED_BYTES)throw bad("protected bound");sendSequence++;return wire;
        }catch(java.security.GeneralSecurityException e){throw bad("link seal");}
        finally{Arrays.fill(nonce,(byte)0);Arrays.fill(clear,(byte)0);}
    }
    private static final class Decoded {final long sequence;final DtnWire.PeerFrame frame;Decoded(long s,DtnWire.PeerFrame f){sequence=s;frame=f;}}
    private Decoded open(byte[] wire){DecodedClear d=openClear(wire);try{return new Decoded(d.sequence,DtnWire.decodeFrame(d.clear));}finally{Arrays.fill(d.clear,(byte)0);}}
    private static final class DecodedClear {final long sequence;final byte[] clear;DecodedClear(long s,byte[] c){sequence=s;clear=c;}}
    private DecodedClear openClear(byte[] wire){
        requireOpen();Map<String,Object> j=flatJson(wire,MAX_PROTECTED_BYTES);
        if(j.size()!=4||!Long.valueOf(1).equals(j.get("v"))||!sessionId.equals(j.get("sessionId"))||!(j.get("sequence") instanceof Long))throw bad("protected fields");
        long seq=(Long)j.get("sequence");if(seq<0||seq>=MAX_EXCHANGES||seq<=highestReceived)throw bad("replay or sequence bound");
        String raw=str(j,"box",MAX_PROTECTED_BYTES);if(raw.length()%4!=0||!raw.matches("[A-Za-z0-9+/]+={0,2}"))throw bad("protected base64");
        byte[] box;try{box=Base64.decode(raw);}catch(RuntimeException e){throw bad("protected base64");}
        if(!Base64.toBase64String(box).equals(raw)||box.length<29||box.length>DtnWire.MAX_LINK_CLEAR_BYTES+28)throw bad("protected box bound");
        byte[] nonce=Arrays.copyOf(box,12),clear=null;
        try{
            if(sentNonces.contains(url(nonce)))throw bad("reflected outbound nonce");
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,nonce));cipher.updateAAD(aad(seq));clear=cipher.doFinal(box,12,box.length-12);
            DecodedClear result=new DecodedClear(seq,clear);clear=null;return result;
        }catch(java.security.GeneralSecurityException e){throw bad("protected authentication");}
        finally{Arrays.fill(nonce,(byte)0);Arrays.fill(box,(byte)0);if(clear!=null)Arrays.fill(clear,(byte)0);}
    }
    private byte[] aad(long seq){return utf8(LINK+"\n"+sessionId+"\n"+seq);}
    @Override public synchronized void close(){if(key!=null){Arrays.fill(key,(byte)0);key=null;}sentNonces.clear();if(outstandingProbeNonce!=null){Arrays.fill(outstandingProbeNonce,(byte)0);outstandingProbeNonce=null;}outgoingTransmission=null;outgoingPacket=null;incomingTransmission=null;incomingPacket=null;prefetched=null;if(prefetchedWireDigest!=null){Arrays.fill(prefetchedWireDigest,(byte)0);prefetchedWireDigest=null;}duplex=null;}
    private static byte[] utf8(String s){return s.getBytes(StandardCharsets.UTF_8);}
    private static byte[] sha256(byte[] b){try{return MessageDigest.getInstance("SHA-256").digest(b);}catch(Exception e){throw new AssertionError(e);}}
    private static byte[] randomBytes(SecureRandom r,int size){byte[] b=new byte[size];r.nextBytes(b);return b;}
    private static byte[] join(byte[]... parts){int n=0;for(byte[] p:parts)n+=p.length;byte[] b=new byte[n];int pos=0;for(byte[] p:parts){System.arraycopy(p,0,b,pos,p.length);pos+=p.length;}return b;}
    private static String url(byte[] b){return Base64.toBase64String(b).replace('+','-').replace('/','_').replace("=","");}
    private static byte[] decodeUrl(String s,int size){
        if(!s.matches("[A-Za-z0-9_-]+"))throw bad("base64url");
        String p=s.replace('-','+').replace('_','/');while(p.length()%4!=0)p+="=";
        try{byte[] b=Base64.decode(p);if(b.length!=size||!url(b).equals(s))throw bad("base64url bound");return b;}catch(RuntimeException e){throw bad("base64url");}
    }
    private static SimpleDateFormat formatter(){SimpleDateFormat f=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",Locale.ROOT);f.setTimeZone(TimeZone.getTimeZone("UTC"));f.setLenient(false);return f;}
    private static String iso(long ms){if(ms<1577836800000L||ms>=7258118400000L)throw bad("hello timestamp");return formatter().format(new Date(ms));}
    private static long parseIso(String value){if(!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\\.[0-9]{3}Z"))throw bad("UTC timestamp");ParsePosition pos=new ParsePosition(0);Date d=formatter().parse(value,pos);if(d==null||pos.getIndex()!=24||!iso(d.getTime()).equals(value))throw bad("UTC timestamp");return d.getTime();}
    private static String str(Map<String,Object> j,String key,int max){Object v=j.get(key);if(!(v instanceof String)||((String)v).isEmpty()||((String)v).length()>max)throw bad("bounded string");return(String)v;}
    private static IllegalArgumentException bad(String why){return new IllegalArgumentException("Invalid Loom nearby DTN "+why);}
    /** Flat strict JSON only: current hello/protected wire schemas contain no
     * containers. Duplicate fields, unknown types, malformed UTF-8 rejected. */
    private static Map<String,Object> flatJson(byte[] bytes,int max){
        if(bytes==null||bytes.length<1||bytes.length>max)throw bad("JSON bound");
        String s;try{s=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();}catch(Exception e){throw bad("JSON UTF-8");}
        Flat p=new Flat(s);return p.object();
    }
    private static final class Flat {
        final String s;int i;Flat(String s){this.s=s;}
        void ws(){while(i<s.length()&&(s.charAt(i)==' '||s.charAt(i)=='\n'||s.charAt(i)=='\r'||s.charAt(i)=='\t'))i++;}
        boolean take(char c){ws();if(i<s.length()&&s.charAt(i)==c){i++;return true;}return false;}
        void need(char c){if(!take(c))throw bad("JSON syntax");}
        String string(){need('"');StringBuilder b=new StringBuilder();while(i<s.length()){char c=s.charAt(i++);if(c=='"')return b.toString();if(c=='\\'||c<32||c>126)throw bad("noncanonical JSON string");b.append(c);}throw bad("JSON string");}
        Object value(){ws();if(i>=s.length())throw bad("JSON value");char c=s.charAt(i);if(c=='"')return string();
            if(s.startsWith("true",i)){i+=4;return Boolean.TRUE;}if(s.startsWith("false",i)){i+=5;return Boolean.FALSE;}
            if(c<'0'||c>'9')throw bad("JSON value");int first=i;while(i<s.length()&&s.charAt(i)>='0'&&s.charAt(i)<='9')i++;
            if(i-first>18||i-first>1&&c=='0')throw bad("JSON integer");try{return Long.parseLong(s.substring(first,i));}catch(NumberFormatException e){throw bad("JSON integer");}}
        Map<String,Object> object(){HashMap<String,Object> j=new HashMap<>();need('{');if(!take('}')){do{if(j.size()>=10)throw bad("JSON field count");String k=string();need(':');Object v=value();if(j.put(k,v)!=null)throw bad("duplicate JSON field");}while(take(','));need('}');}ws();if(i!=s.length())throw bad("trailing JSON");return j;}
    }
}
