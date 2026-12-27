package io.loom.next.session;

import io.loom.next.auth.AccountIdentity;
import io.loom.next.auth.VerifiedDevice;
import io.loom.next.identity.DiscoveryVerifier;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Objects;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Own public profile for the pinned Loom home node. Only a display-name change is
 * exposed: the user's currently validated avatar is carried through byte-for-byte.
 * Call on the enrollment-scoped worker, never share this API with presentation code.
 */
public final class ProfileApi implements AutoCloseable {
    private static final String UUID_RE="[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private final ChatApi chat;
    private final String address, accountId, identityId, nodeId, deviceId, identityKey, deviceFingerprint;
    private boolean closed;

    public ProfileApi(DiscoveryVerifier.Verified node,String confirmedPin,AccountApi.Session session,
                      String identityPublicKey,VerifiedDevice local,byte[] signingSeed) {
        if(node==null||session==null||local==null||identityPublicKey==null||
                !session.accountId.matches("acc_"+UUID_RE)||!session.identityId.equals(local.identityId)||
                !session.deviceId.equals(local.deviceId)||signingSeed==null||signingSeed.length!=32||
                !AccountIdentity.fromEntropy(signingSeed).publicKey.equals(local.signingPublicKey))
            throw new SecurityException("Profile requires the enrolled local device");
        chat=new ChatApi(node,confirmedPin,session,signingSeed);
        accountId=session.accountId;address=session.address;identityId=session.identityId;
        nodeId=session.nodeId;deviceId=session.deviceId;identityKey=identityPublicKey;deviceFingerprint=local.fingerprint;
    }

    /** Snapshot contains no credential and no remotely executable avatar URL. Raw
     * avatar is private to the API, preserving exact validated content on rename. */
    public static final class Snapshot {
        public final String address,displayName,revision;
        public final int avatarColor;
        public final boolean hasAvatar;
        private final String accountId,identityId,nodeId,deviceId;
        private final Avatar avatar;
        private Snapshot(ProfileApi owner,String name,Avatar avatar,String revision) {
            address=owner.address; accountId=owner.accountId;identityId=owner.identityId;
            nodeId=owner.nodeId;deviceId=owner.deviceId;displayName=name;this.avatar=avatar;
            avatarColor=avatar.color;hasAvatar=avatar.png!=null;this.revision=revision;
        }
    }

    public static final class StaleProfileException extends IOException {
        private static final long serialVersionUID=1L;
        StaleProfileException(){super("Profile changed; refresh before saving");}
    }
    public static final class UncertainUpdateException extends IOException {
        private static final long serialVersionUID=1L;
        UncertainUpdateException(){super("Profile update outcome uncertain; refresh before retrying");}
    }

    private void confirmOwn()throws IOException,JSONException {
        if(closed)throw new IllegalStateException("Profile session closed");
        // The profile response itself has no accountId/identity fields. Signed
        // own-address resolution and the exact enrolled device establish those bindings.
        ChatApi.Peer own=chat.resolvePeer(address);
        own.requirePin(identityId,identityKey);
        if(!deviceFingerprint.equals(own.requireDevice(deviceId).fingerprint))
            throw new SecurityException("Profile device enrollment changed");
    }
    public synchronized Snapshot read()throws IOException,JSONException {
        confirmOwn();
        return parse(chat.requestOwnProfile(null));
    }
    /**
     * Refuse a stale user-visible edit. Original Node lacks conditional PUT/CAS,
     * so a concurrent write between this fresh read and PUT is not prevented by
     * the wire protocol. No automatic retry: re-read after uncertain outcome.
     */
    public synchronized Snapshot updateDisplayName(Snapshot expected,String displayName)throws IOException,JSONException {
        if(closed)throw new IllegalStateException("Profile session closed");
        if(expected==null||!address.equals(expected.address)||!accountId.equals(expected.accountId)||
                !identityId.equals(expected.identityId)||!deviceId.equals(expected.deviceId)||!nodeId.equals(expected.nodeId))
            throw new SecurityException("Profile belongs to another enrolled device");
        String name=normalizeDisplayName(displayName);
        Snapshot current=read();
        if(!Objects.equals(expected.revision,current.revision)||!expected.displayName.equals(current.displayName)||
                !expected.avatar.same(current.avatar)) throw new StaleProfileException();
        if(name.equals(current.displayName))return current;
        JSONObject body=new JSONObject().put("displayName",name).put("avatar",current.avatar.toJson());
        try {
            Snapshot updated=parse(chat.requestOwnProfile(body));
            if(!name.equals(updated.displayName)||!current.avatar.same(updated.avatar)||updated.revision==null||
                    Objects.equals(current.revision,updated.revision))
                throw new IOException("Unexpected profile update response");
            return updated;
        }catch(IOException|JSONException|SecurityException failure){
            // A rejected or malformed response does not establish that PUT failed.
            // Avoid exposing remote response data and never repeat the mutation here.
            throw new UncertainUpdateException();
        }
    }

    private Snapshot parse(JSONObject value)throws IOException,JSONException {
        if(value.length()!=4||!value.has("address")||!value.has("displayName")||!value.has("avatar")||!value.has("revision"))
            throw new IOException("Invalid profile response");
        Object responseAddress=value.get("address"),rawName=value.get("displayName");
        if(!address.equals(responseAddress))throw new SecurityException("Profile address mismatch");
        if(!(rawName instanceof String))throw new IOException("Invalid profile name");
        String name=(String)rawName;
        try{if(!name.equals(normalizeDisplayName(name)))throw new IllegalArgumentException();}
        catch(IllegalArgumentException e){throw new IOException("Unsupported profile name");}
        Object revision=value.get("revision");
        if(revision!=JSONObject.NULL&&(!(revision instanceof String)||!((String)revision).matches(UUID_RE)))
            throw new IOException("Invalid profile revision");
        Object avatar=value.get("avatar");
        if(!(avatar instanceof JSONObject))throw new IOException("Invalid profile avatar");
        return new Snapshot(this,name,Avatar.parse((JSONObject)avatar),revision==JSONObject.NULL?null:(String)revision);
    }

    // Only trim the server's ECMAScript whitespace (including NBSP, but not
    // ASCII controls such as NUL). Retain Persian letters and ZWNJ.
    static String normalizeDisplayName(String input) {
        if(input==null)throw new IllegalArgumentException("Invalid display name");
        // Bound before allocation and code-point traversal.
        if(input.length()>512)throw new IllegalArgumentException("Invalid display name");
        for(int i=0;i<input.length();i++){
            char c=input.charAt(i);
            if(c<32||c==127||c>=0x202a&&c<=0x202e||c>=0x2066&&c<=0x2069)
                throw new IllegalArgumentException("Invalid display name");
            if(Character.isHighSurrogate(c)){
                if(i+1>=input.length()||!Character.isLowSurrogate(input.charAt(++i)))
                    throw new IllegalArgumentException("Invalid display name");
            }else if(Character.isLowSurrogate(c))throw new IllegalArgumentException("Invalid display name");
        }
        int start=0,end=input.length();
        while(start<end&&trimSpace(input.charAt(start)))start++;
        while(end>start&&trimSpace(input.charAt(end-1)))end--;
        String name=input.substring(start,end);
        if(name.isEmpty()||name.length()>80)throw new IllegalArgumentException("Invalid display name");
        return name;
    }
    private static boolean trimSpace(char c){
        return c==' '||c==0xa0||c==0x1680||c>=0x2000&&c<=0x200a||
                c==0x2028||c==0x2029||c==0x202f||c==0x205f||c==0x3000||c==0xfeff;
    }

    @Override public synchronized void close(){if(!closed){closed=true;chat.close();}}

    /** Package-private solely for wire validation tests. Never decode/render avatar
     * pixels in the UI for this display-name-only slice. Validate bounded canonical
     * PNG before preserving the exact JSON value in the authenticated PUT. */
    static final class Avatar {
        private static final int MAX_BASE64=450000;
        private static final String B64="ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        final int color;
        private final String png;
        private Avatar(String png,int color){this.png=png;this.color=color;}
        static Avatar parse(JSONObject value)throws IOException,JSONException{
            if(value.length()!=2||!value.has("png")||!value.has("color"))throw new IOException("Invalid avatar schema");
            Object color=value.get("color"),png=value.get("png");
            if(!(color instanceof Integer||color instanceof Long)||((Number)color).longValue()<0||((Number)color).longValue()>5)
                throw new IOException("Invalid avatar color");
            if(png!=JSONObject.NULL){
                if(!(png instanceof String))throw new IOException("Invalid avatar PNG");
                checkPng(decodeCanonical((String)png));
            }
            return new Avatar(png==JSONObject.NULL?null:(String)png,((Number)color).intValue());
        }
        JSONObject toJson()throws JSONException{return new JSONObject().put("png",png==null?JSONObject.NULL:png).put("color",color);}
        boolean same(Avatar another){return color==another.color&&Objects.equals(png,another.png);}
        private static byte[] decodeCanonical(String s)throws IOException{
            if(s.length()<60||s.length()>MAX_BASE64||s.length()%4!=0)throw new IOException("Invalid avatar PNG encoding");
            int pad=s.endsWith("==")?2:s.endsWith("=")?1:0;
            byte[] out=new byte[s.length()/4*3-pad];
            int pos=0;
            for(int i=0;i<s.length();i+=4){
                int a=B64.indexOf(s.charAt(i)),b=B64.indexOf(s.charAt(i+1)),c=B64.indexOf(s.charAt(i+2)),d=B64.indexOf(s.charAt(i+3));
                boolean last=i+4==s.length();
                if(a<0||b<0)throw new IOException("Invalid avatar PNG encoding");
                if(last&&pad==2){if((b&15)!=0||s.charAt(i+2)!='='||s.charAt(i+3)!='=')throw new IOException("Invalid avatar PNG encoding");}
                else if(c<0)throw new IOException("Invalid avatar PNG encoding");
                if(last&&pad==1){if((c&3)!=0||s.charAt(i+3)!='=')throw new IOException("Invalid avatar PNG encoding");}
                else if(!(last&&pad==2)&&d<0)throw new IOException("Invalid avatar PNG encoding");
                out[pos++]=(byte)((a<<2)|(b>>>4));
                if(!last||pad<2)out[pos++]=(byte)((b<<4)|(c>>>2));
                if(!last||pad==0)out[pos++]=(byte)((c<<6)|d);
            }
            return out;
        }
        private static long u32(byte[] b,int at){
            return ((long)(b[at]&255)<<24)|((long)(b[at+1]&255)<<16)|((long)(b[at+2]&255)<<8)|(b[at+3]&255);
        }
        private static boolean type(byte[] b,int at,String s){
            for(int i=0;i<4;i++)if(b[at+i]!=(byte)s.charAt(i))return false;
            return true;
        }
        private static void checkPng(byte[] b)throws IOException{
            byte[] sig={(byte)137,80,78,71,13,10,26,10};
            if(b.length<45||!Arrays.equals(sig,Arrays.copyOf(b,8))||u32(b,8)!=13||!type(b,12,"IHDR"))
                throw new IOException("Invalid avatar PNG header");
            long width=u32(b,16),height=u32(b,20);
            int color=b[25]&255,channels=color==0||color==3?1:color==2?3:color==4?2:color==6?4:0;
            if(width<1||width>256||height<1||height>256||channels==0||b[24]!=8||b[26]!=0||b[27]!=0||b[28]!=0)
                throw new IOException("Unsupported avatar PNG format");
            boolean data=false,ended=false,significant=false;
            ByteArrayOutputStream compressed=new ByteArrayOutputStream();
            int offset=8;
            while(offset+12<=b.length){
                long n=u32(b,offset);
                if(n>b.length-offset-12)throw new IOException("Invalid avatar PNG chunk");
                int length=(int)n,t=offset+4,body=t+4,next=body+length;
                boolean header=type(b,t,"IHDR"),datum=type(b,t,"IDAT"),end=type(b,t,"IEND"),bits=type(b,t,"sBIT");
                if(!(header||datum||end||bits||type(b,t,"PLTE")||type(b,t,"tRNS")||type(b,t,"sRGB")||
                        type(b,t,"gAMA")||type(b,t,"cHRM"))||header&&offset!=8)throw new IOException("Unsupported avatar PNG chunk");
                CRC32 crc=new CRC32();crc.update(b,t,length+4);
                if(crc.getValue()!=u32(b,next))throw new IOException("Invalid avatar PNG checksum");
                if(bits){
                    int expected=color==3?3:channels;
                    if(significant||data||length!=expected)throw new IOException("Invalid avatar PNG significant bits");
                    for(int i=body;i<next;i++)if((b[i]&255)<1||(b[i]&255)>8)throw new IOException("Invalid avatar PNG significant bits");
                    significant=true;
                }
                if(datum){data=true;compressed.write(b,body,length);}
                offset=next+4;
                if(end){ended=length==0&&offset==b.length;break;}
            }
            if(!data||!ended)throw new IOException("Incomplete avatar PNG");
            int row=(int)width*channels+1,expected=row*(int)height;
            Inflater z=new Inflater();
            try{
                z.setInput(compressed.toByteArray());
                byte[] pixels=new byte[expected+1];
                int n=0;
                while(!z.finished()&&n<pixels.length){int read=z.inflate(pixels,n,pixels.length-n);if(read==0)break;n+=read;}
                if(!z.finished()||n!=expected||z.getRemaining()!=0)throw new IOException("Invalid avatar PNG scanlines");
                for(int at=0;at<expected;at+=row)if((pixels[at]&255)>4)throw new IOException("Invalid avatar PNG scanline filter");
            }catch(DataFormatException malformed){throw new IOException("Invalid avatar PNG compression");}
            finally{z.end();}
        }
    }
}
