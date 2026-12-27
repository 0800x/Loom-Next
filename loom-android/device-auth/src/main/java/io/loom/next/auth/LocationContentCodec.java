/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.auth;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.*;
import org.json.*;
import static io.loom.next.auth.DirectWire.*;

/** Original Loom content-v1 location wire, wholly inside production Direct-v1 ciphertext.
 * No sensor, permission, geocoder, external URL/map request or coordinate telemetry. */
public final class LocationContentCodec {
    public static final String PREFIX="\u2063loom.content.v1:";
    public static final long MAX_LIVE_MS=3600000L,MIN_TIME=1577836800000L,MAX_TIME=7258118400000L;
    public static final int MAX_CONTENT_BYTES=64*1024;
    private static final SecureRandom RANDOM=new SecureRandom();
    private LocationContentCodec(){}
    public enum Kind { STATIC, LIVE, FORWARDED_SNAPSHOT }
    public static final class Point {
        public final Kind kind;public final double latitude,longitude;
        /** Sender-provided observation timestamp, not a verified GPS fix or server time. */
        public final long atMillis,untilMillis;
        public final boolean stopped,forwarded;
        private final String session,caption;
        private Point(Kind kind,double lat,double lon,long at,String session,long until,boolean stopped,boolean forwarded,String caption){this.kind=kind;latitude=lat;longitude=lon;atMillis=at;this.session=session;untilMillis=until;this.stopped=stopped;this.forwarded=forwarded;this.caption=caption;}
        public String sessionId(){return session;}public String caption(){return caption;}
        @Override public String toString(){return "LoomLocation[private]";}
    }
    private static SecurityException invalid(){return fail("Invalid Loom location content");}
    private static long time(long ms){if(ms<MIN_TIME||ms>=MAX_TIME)throw invalid();return ms;}
    private static String text(String value,int max,boolean empty){if(value==null||value.length()>max||(!empty&&value.isEmpty()))throw invalid();q(value);return value;}
    private static String session(String id){if(id==null||!id.matches("[A-Za-z0-9_-]{1,128}"))throw invalid();return id;}
    private static double coordinate(Object raw,int limit){if(!(raw instanceof Number))throw invalid();double d=((Number)raw).doubleValue();if(Double.isNaN(d)||Double.isInfinite(d)||Math.abs(d)>limit)throw invalid();try{if(new BigDecimal(raw.toString()).abs().compareTo(BigDecimal.valueOf(limit))>0)throw invalid();}catch(NumberFormatException e){throw invalid();}return d;}
    private static long integer(Object raw){if(!(raw instanceof Integer)&&!(raw instanceof Long))throw invalid();return ((Number)raw).longValue();}
    private static String number(double value,int limit){coordinate(value,limit);return Double.toString(value);}
    private static void liveBounds(long at,long until,boolean stopped){time(at);time(until);if(until-at>MAX_LIVE_MS||(!stopped&&until<at))throw invalid();}
    /** Original controller generates 24 random bytes, base64url (32 chars, no padding). */
    public static String newSessionId(){byte[] random=new byte[24];RANDOM.nextBytes(random);try{return b64(random).replace('+','-').replace('/','_').replace("=","");}finally{Arrays.fill(random,(byte)0);}}
    public static String encodeStatic(double lat,double lon,long atMillis,String caption){return encode(lat,lon,time(atMillis),null,0,false,false,caption);}
    public static String encodeLive(double lat,double lon,long atMillis,String session,long untilMillis,boolean stopped,String caption){session(session);liveBounds(atMillis,untilMillis,stopped);return encode(lat,lon,atMillis,session,untilMillis,stopped,false,caption);}
    /** Forward only an inert snapshot; never claim forwarding sender is sharing the original live session. */
    public static String encodeForwardedSnapshot(Point point,String caption){Objects.requireNonNull(point);return encode(point.latitude,point.longitude,point.atMillis,null,0,false,true,caption);}
    private static String encode(double lat,double lon,long at,String session,long until,boolean stopped,boolean forwarded,String caption){String result=PREFIX+"{\"v\":1,\"text\":"+q(text(caption,32000,true))+",\"location\":{\"lat\":"+number(lat,90)+",\"lon\":"+number(lon,180)+",\"at\":"+at+(session==null?"":",\"session\":"+q(session)+",\"until\":"+until+",\"stopped\":"+stopped)+"}"+(forwarded?",\"forwarded\":true":"")+"}";if(utf8(result).length>MAX_CONTENT_BYTES)throw invalid();return result;}
    /** Return null for ordinary non-location content, fail closed for malformed location/content.
     * Supports original optional reply/forwarded marker but never exposes quote fallback text.
     * Forwarded live documents from original Flutter decode as inert snapshots. */
    public static Point decode(String raw){if(raw==null||!raw.startsWith(PREFIX))return null;if(raw.length()>MAX_CONTENT_BYTES||utf8(raw).length>MAX_CONTENT_BYTES)throw invalid();try{String json=raw.substring(PREFIX.length());Strict scanner=new Strict(json);scanner.value(0);scanner.ws();if(scanner.i!=json.length())throw invalid();JSONObject content=new JSONObject(json);if(!Integer.valueOf(1).equals(content.opt("v"))||!(content.opt("text") instanceof String))throw invalid();if(!content.has("location"))return null;if(content.isNull("location"))throw invalid();JSONObject p=content.getJSONObject("location");
        // Actual original sends are exclusive location content; never dispatch ambiguous media/control.
        for(Iterator<String> keys=content.keys();keys.hasNext();){String k=keys.next();if(!Arrays.asList("v","text","location","reply","forwarded").contains(k))throw invalid();}
        String caption=text((String)content.opt("text"),32000,true);if(content.has("reply")){JSONObject r=content.getJSONObject("reply");if(r.length()!=3)throw invalid();text(field(r,"clientId",256),256,false);text(field(r,"sender",512),512,false);Object excerpt=r.opt("text");if(!(excerpt instanceof String))throw invalid();text((String)excerpt,1024,true);}
        boolean forwarded=false;if(content.has("forwarded")){if(!(content.opt("forwarded") instanceof Boolean))throw invalid();forwarded=content.getBoolean("forwarded");}
        double lat=coordinate(p.opt("lat"),90),lon=coordinate(p.opt("lon"),180);long at=time(integer(p.opt("at")));boolean live=p.has("session")||p.has("until")||p.has("stopped");
        if(!live){if(p.length()!=3)throw invalid();return new Point(forwarded?Kind.FORWARDED_SNAPSHOT:Kind.STATIC,lat,lon,at,null,0,false,forwarded,caption);}
        if(p.length()!=6||!(p.opt("session") instanceof String)||!(p.opt("stopped") instanceof Boolean))throw invalid();String sid=session((String)p.opt("session"));long until=integer(p.opt("until"));boolean stopped=p.getBoolean("stopped");liveBounds(at,until,stopped);
        return new Point(forwarded?Kind.FORWARDED_SNAPSHOT:Kind.LIVE,lat,lon,at,forwarded?null:sid,forwarded?0:until,forwarded?false:stopped,forwarded,caption);
    }catch(JSONException|IllegalArgumentException malformed){throw invalid();}}
    /** JSON duplicate-key and depth guard independent of Android JSONObject's permissive parser. */
    private static final class Strict {
        final String s;int i,nodes;Strict(String s){this.s=s;}
        void ws(){while(i<s.length()&&" \r\n\t".indexOf(s.charAt(i))>=0)i++;}
        boolean eat(char c){ws();if(i<s.length()&&s.charAt(i)==c){i++;return true;}return false;}
        String string()throws JSONException{ws();int start=i;if(!eat('"'))throw invalid();while(i<s.length()){char c=s.charAt(i++);if(c=='"'){String st=new JSONArray("["+s.substring(start,i)+"]").getString(0);q(st);return st;}if(c<32)throw invalid();if(c=='\\'){if(i>=s.length())throw invalid();char e=s.charAt(i++);if(e=='u'){for(int x=0;x<4;x++)if(i>=s.length()||"0123456789abcdefABCDEF".indexOf(s.charAt(i++))<0)throw invalid();}else if("\"\\/bfnrt".indexOf(e)<0)throw invalid();}}throw invalid();}
        void value(int depth)throws JSONException{ws();if(depth>8||++nodes>2048||i>=s.length())throw invalid();char c=s.charAt(i);if(c=='{'){i++;Set<String> seen=new HashSet<>();if(eat('}'))return;do{if(!seen.add(string())||!eat(':'))throw invalid();value(depth+1);}while(eat(','));if(!eat('}'))throw invalid();}else if(c=='['){i++;if(eat(']'))return;do{value(depth+1);}while(eat(','));if(!eat(']'))throw invalid();}else if(c=='"')string();else{int start=i;while(i<s.length()&&" \r\n\t,]}".indexOf(s.charAt(i))<0)i++;String raw=s.substring(start,i);if(!raw.equals("true")&&!raw.equals("false")&&!raw.equals("null")&&(raw.length()>128||!raw.matches("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")))throw invalid();}}
    }
}
