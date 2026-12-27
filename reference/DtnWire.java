/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.dtn;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;

/** Original Loom Architecture-v2 opaque packet and hop-local peer frame.
 * Strict protobuf application profile: no unknown/duplicate fields, minimal
 * positive varints, bounded lengths and exact UTF-8. These bytes are NOT a
 * signature format and decoding does not authenticate a peer or recipient.
 */
public final class DtnWire {
    public static final int VERSION=2, MAX_PAYLOAD_BYTES=1024*1024,
        MAX_OUTER_BYTES=MAX_PAYLOAD_BYTES+4096, MAX_FRAME_BYTES=MAX_OUTER_BYTES+4096;
    public static final int MAX_LINK_CLEAR_BYTES=256*1024;
    private static final long MIN_TIME=1577836800000L, MAX_TIME_EXCLUSIVE=7258118400000L;
    private DtnWire(){}
    public enum Scope { LOCAL_DEVICE(1), DOMESTIC_RELAY(2), GLOBAL_RELAY(3);
        final int value;Scope(int v){value=v;}static Scope from(long v){for(Scope s:values())if(s.value==v)return s;throw bad("routing scope");}}
    public enum Priority { NORMAL(1),URGENT(2);final int value;Priority(int v){value=v;}
        static Priority from(long v){for(Priority p:values())if(p.value==v)return p;throw bad("priority");}}
    public static final class Outer {
        public final String packetId;public final Scope scope;public final long expiresAtMillis;
        public final Priority priority;public final int initialHopLimit,hopsUsed,copiesRemaining;
        private final byte[] mailboxToken,encryptedPayload;
        public Outer(String packetId,Scope scope,byte[] mailboxToken,long expiresAtMillis,Priority priority,
                     int initialHopLimit,int hopsUsed,int copiesRemaining,byte[] encryptedPayload){
            this.packetId=id(packetId,128);this.scope=java.util.Objects.requireNonNull(scope);this.priority=java.util.Objects.requireNonNull(priority);
            this.mailboxToken=copy(mailboxToken,16,128);this.encryptedPayload=copy(encryptedPayload,1,MAX_PAYLOAD_BYTES);
            this.expiresAtMillis=time(expiresAtMillis);
            if(initialHopLimit<1||initialHopLimit>8||hopsUsed<0||hopsUsed>initialHopLimit||copiesRemaining<1||copiesRemaining>16)throw bad("forwarding bounds");
            this.initialHopLimit=initialHopLimit;this.hopsUsed=hopsUsed;this.copiesRemaining=copiesRemaining;
        }
        public byte[] mailboxToken(){return mailboxToken.clone();}
        public byte[] encryptedPayload(){return encryptedPayload.clone();}
        public boolean expiredAt(long now){return expiresAtMillis<=now;}
        public Outer nextHop(int grantedCopies){
            if(hopsUsed>=initialHopLimit||grantedCopies<1||grantedCopies>copiesRemaining)throw bad("forwarding budget");
            return new Outer(packetId,scope,mailboxToken,expiresAtMillis,priority,initialHopLimit,hopsUsed+1,grantedCopies,encryptedPayload);
        }
        /** Local immutable-content comparison ONLY, not a wire signature. */
        public byte[] immutableFingerprint(){
            try{return MessageDigest.getInstance("SHA-256").digest(encodeOuter(new Outer(packetId,scope,mailboxToken,expiresAtMillis,priority,initialHopLimit,0,1,encryptedPayload)));}
            catch(java.security.NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
        }
        @Override public String toString(){return "DtnOuter[opaque]";}
    }
    public interface PeerFrame {}
    public static final class Transfer implements PeerFrame {
        public final String transmissionId,packetId,destinationNodeDomain;private final byte[] exactOuter;
        public Transfer(String transmissionId,byte[] exactOuter,String route){
            this.transmissionId=peerId(transmissionId,256);this.exactOuter=copy(exactOuter,1,MAX_OUTER_BYTES);
            this.packetId=peerId(decodeOuter(this.exactOuter).packetId,128);destinationNodeDomain=route==null?null:normalizeAuthority(route);
        }
        public byte[] outerBytes(){return exactOuter.clone();}
        @Override public String toString(){return "DtnTransfer[opaque]";}
    }
    public static final class HopAck implements PeerFrame {
        public final String transmissionId,packetId;public final long acceptedAtMillis;public final boolean duplicate;
        public HopAck(String transmissionId,String packetId,long acceptedAtMillis,boolean duplicate){
            this.transmissionId=peerId(transmissionId,256);this.packetId=peerId(packetId,128);this.acceptedAtMillis=time(acceptedAtMillis);this.duplicate=duplicate;
        }
        /** A custody ACK can never become an end-to-end delivery receipt. */
        public boolean recipientDeliveryConfirmed(){return false;}
        @Override public String toString(){return "DtnHopAck[opaque]";}
    }
    public static byte[] encodeOuter(Outer p){
        Writer routing=new Writer().v(1,p.scope.value).b(2,p.mailboxToken);
        Writer forward=new Writer().v(1,p.hopsUsed).v(2,p.copiesRemaining);
        return new Writer().v(1,VERSION).s(2,p.packetId).b(3,routing.out()).v(4,p.expiresAtMillis)
            .v(5,p.priority.value).v(6,p.initialHopLimit).b(7,forward.out()).b(8,p.encryptedPayload).bounded(MAX_OUTER_BYTES);
    }
    public static Outer decodeOuter(byte[] bytes){
        Reader r=new Reader(bytes,MAX_OUTER_BYTES);long version=-1,expiry=-1,limit=-1;String packet=null;Scope scope=null;
        Priority priority=null;byte[] token=null,payload=null;long hops=-1,copies=-1;int seen=0;
        while(r.more()){
            Tag t=r.tag(9);seen=seen(seen,t.field,8);
            switch(t.field){
                case 1:version=r.v(t,9);break;
                case 2:packet=r.s(t,1024,9);break;
                case 3:{
                    Reader sub=new Reader(r.b(t,MAX_PAYLOAD_BYTES+2048,9),256);int ns=0;
                    while(sub.more()){Tag st=sub.tag(9);ns=seen(ns,st.field,2);if(st.field==1)scope=Scope.from(sub.v(st,9));else token=sub.b(st,128,9);}
                    require(ns,0b110);break;
                }
                case 4:expiry=r.v(t,9);break;
                case 5:priority=Priority.from(r.v(t,9));break;
                case 6:limit=r.v(t,9);break;
                case 7:{
                    Reader sub=new Reader(r.b(t,MAX_PAYLOAD_BYTES+2048,9),32);int ns=0;
                    while(sub.more()){Tag st=sub.tag(9);ns=seen(ns,st.field,2);if(st.field==1)hops=sub.v(st,9);else copies=sub.v(st,9);}
                    require(ns,0b110);break;
                }
                case 8:payload=r.b(t,MAX_PAYLOAD_BYTES,9);break;
                default:throw bad("outer field");
            }
        }
        require(seen,0x1fe);if(version!=VERSION)throw bad("outer version");
        return new Outer(packet,scope,token,expiry,priority,small(limit),small(hops),small(copies),payload);
    }
    public static byte[] encodeFrame(PeerFrame frame){
        Writer body=new Writer(),outer=new Writer().v(1,VERSION);
        if(frame instanceof Transfer){Transfer t=(Transfer)frame;body.s(1,t.transmissionId).b(2,t.exactOuter);
            if(t.destinationNodeDomain!=null)body.s(3,t.destinationNodeDomain);outer.b(2,body.out());}
        else if(frame instanceof HopAck){HopAck a=(HopAck)frame;body.s(1,a.transmissionId).s(2,a.packetId).v(3,a.acceptedAtMillis).v(4,a.duplicate?1:0);outer.b(3,body.out());}
        else throw bad("peer frame");
        return outer.bounded(MAX_FRAME_BYTES);
    }
    public static PeerFrame decodeFrame(byte[] bytes){
        Reader r=new Reader(bytes,MAX_FRAME_BYTES);long version=-1;PeerFrame result=null;int seen=0;
        while(r.more()){
            Tag t=r.tag(5);seen=seen(seen,t.field,3);
            if(t.field==1)version=r.v(t,5);
            else {if(result!=null)throw bad("duplicate peer body");
                result=t.field==2?decodeTransfer(r.b(t,MAX_FRAME_BYTES,5)):decodeAck(r.b(t,4096,5));}
        }
        if(version!=VERSION||result==null)throw bad("incomplete peer frame");return result;
    }
    private static Transfer decodeTransfer(byte[] bytes){
        Reader r=new Reader(bytes,MAX_FRAME_BYTES);String id=null,route=null;byte[] outer=null;int seen=0;
        while(r.more()){Tag t=r.tag(5);seen=seen(seen,t.field,3);switch(t.field){
            case 1:id=r.s(t,256,5);break;case 2:outer=r.b(t,MAX_OUTER_BYTES,5);break;case 3:route=r.s(t,320,5);break;default:throw bad("transfer field");}}
        if((seen&0b110)!=0b110)throw bad("missing transfer field");return new Transfer(id,outer,route);
    }
    private static HopAck decodeAck(byte[] bytes){
        Reader r=new Reader(bytes,4096);String id=null,packet=null;long dt=-1,duplicate=-1;int seen=0;
        while(r.more()){Tag t=r.tag(5);seen=seen(seen,t.field,4);switch(t.field){
            case 1:id=r.s(t,256,5);break;case 2:packet=r.s(t,128,5);break;case 3:dt=r.v(t,8);break;case 4:duplicate=r.v(t,1);break;default:throw bad("ack field");}}
        require(seen,0b11110);if(duplicate!=0&&duplicate!=1)throw bad("ack flag");return new HopAck(id,packet,dt,duplicate==1);
    }
    private static int seen(int bits,int field,int max){if(field<1||field>max||(bits&(1<<field))!=0)throw bad("unknown or duplicate field");return bits|(1<<field);}
    private static void require(int seen,int expected){if(seen!=expected)throw bad("missing field");}
    private static int small(long v){if(v<0||v>Integer.MAX_VALUE)throw bad("integer bound");return(int)v;}
    private static byte[] copy(byte[] src,int min,int max){if(src==null||src.length<min||src.length>max)throw bad("byte bound");return src.clone();}
    private static long time(long ms){if(ms<MIN_TIME||ms>=MAX_TIME_EXCLUSIVE)throw bad("UTC time bound");return ms;}
    private static String peerId(String value,int max){String valid=id(value,max);if(valid.getBytes(StandardCharsets.UTF_8).length>max)throw bad("opaque peer id byte bound");return valid;}
    private static String id(String value,int max){if(value==null||value.length()<8||value.length()>max||!value.equals(value.trim())||Character.isWhitespace(value.charAt(0))||Character.isSpaceChar(value.charAt(0))||Character.isWhitespace(value.charAt(value.length()-1))||Character.isSpaceChar(value.charAt(value.length()-1)))throw bad("opaque id");
        for(int i=0;i<value.length();i++){char c=value.charAt(i);if(Character.isHighSurrogate(c)){if(i+1>=value.length()||!Character.isLowSurrogate(value.charAt(++i)))throw bad("opaque id UTF-16");continue;}if(Character.isLowSurrogate(c)||Character.isISOControl(c)||c=='\u2028'||c=='\u2029'||c>='\u202a'&&c<='\u202e'||c>='\u2066'&&c<='\u2069')throw bad("opaque id control");}
        return value;
    }
    /** Route is untrusted hop-local metadata. Never use as an authenticated Node pin. */
    public static String normalizeAuthority(String input){
        if(input==null)throw bad("route");String v=input.trim().toLowerCase(Locale.ROOT);
        try{
            if(v.startsWith("https://")||v.startsWith("http://")){URI u=new URI(v);if(u.getHost()==null||u.getUserInfo()!=null||u.getRawQuery()!=null||u.getRawFragment()!=null||u.getRawPath()!=null&&!u.getRawPath().isEmpty()&&!u.getRawPath().equals("/"))throw bad("route URL");v=u.getRawAuthority();}
            if(v.endsWith("."))v=v.substring(0,v.length()-1);
            if(v.isEmpty()||v.length()>320||v.matches(".*[\\s/\\\\@?#].*"))throw bad("route authority");
            URI u=new URI("https://"+v);if(u.getHost()==null||u.getUserInfo()!=null||u.getRawQuery()!=null||u.getRawFragment()!=null||u.getPort()>65535)throw bad("route authority");
            return v;
        }catch(java.net.URISyntaxException e){throw bad("route syntax");}
    }
    private static IllegalArgumentException bad(String reason){return new IllegalArgumentException("Invalid Loom DTN "+reason);}
    private static final class Tag {final int field,wire;Tag(int f,int w){field=f;wire=w;}}
    private static final class Reader {
        final byte[] bytes;int off;Reader(byte[] bytes,int max){if(bytes==null||bytes.length<1||bytes.length>max)throw bad("wire bound");this.bytes=bytes;}
        boolean more(){return off<bytes.length;}
        long var(int max){long v=0;for(int i=0;i<max;i++){if(!more())throw bad("truncated varint");int b=bytes[off++]&0xff;v|=(long)(b&127)<<(7*i);
                if((b&128)==0){if(i>0&&(b&127)==0)throw bad("non-minimal varint");return v;}}throw bad("varint bound");}
        Tag tag(int max){long v=var(max);long field=v>>>3;int w=(int)(v&7);if(field<1||field>536870911L||(w!=0&&w!=2))throw bad("tag");return new Tag((int)field,w);}
        long v(Tag t,int max){if(t.wire!=0)throw bad("wire type");return var(max);}
        byte[] b(Tag t,int max,int varMax){if(t.wire!=2)throw bad("wire type");long n=var(varMax);if(n<0||n>max||n>bytes.length-off)throw bad("length");byte[] out=Arrays.copyOfRange(bytes,off,off+(int)n);off+=(int)n;return out;}
        String s(Tag t,int max,int varMax){try{return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b(t,max,varMax))).toString();}catch(CharacterCodingException e){throw bad("UTF-8");}}
    }
    private static final class Writer {
        final ByteArrayOutputStream out=new ByteArrayOutputStream();
        void var(long v){if(v<0)throw bad("negative varint");while(v>=128){out.write((int)(v&127)|128);v>>>=7;}out.write((int)v);}
        Writer v(int field,long v){var((long)field<<3);var(v);return this;}
        Writer b(int field,byte[] b){var(((long)field<<3)|2);var(b.length);out.write(b,0,b.length);return this;}
        Writer s(int field,String s){return b(field,s.getBytes(StandardCharsets.UTF_8));}
        byte[] out(){return out.toByteArray();}
        byte[] bounded(int max){byte[] b=out();if(b.length<1||b.length>max)throw bad("encoded bound");return b;}
    }
}
