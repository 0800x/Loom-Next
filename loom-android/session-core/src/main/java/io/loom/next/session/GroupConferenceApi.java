/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;
import org.json.*;
import java.io.IOException;
import java.net.URI;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Original same-node MLS conference admission only. No media or capture.
 * Package factory is reserved for actual verified persisted MLS custody. */
public final class GroupConferenceApi implements AutoCloseable {
    private static final String UUID="[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    public enum Kind { AUDIO, VIDEO }
    public enum Mode { OPEN, APPROVAL }
    public enum Phase { ACTIVE, ENDED }
    public enum Presence { JOINING, CONNECTED }
    public enum Action { END, SET_MODE, SET_JOIN_LOCKED, RAISE_HAND, LOWER_HAND, ALLOW_SPEAK, DENY_REQUEST, MUTE, REVOKE_SPEAK, DISABLE_CAMERA, ALLOW_CAMERA, REMOVE }
    public static final class Participant {
        public final String id,accountId,deviceId,name,role;
        public final Presence presence;
        public final boolean subscribe,microphone,camera;
        public final long handRaisedAt;
        private Participant(JSONObject j,GroupApi.State roster,Kind kind)throws Exception{
            keys(j,set("id","accountId","deviceId","name","state","role","subscribe","microphone","camera"),set("handRaisedAt"));
            id=uuid(str(j,"id",40),"p_");accountId=uuid(str(j,"accountId",40),"acc_");deviceId=uuid(str(j,"deviceId",40),"dev_");
            name=string(j,"name",100,true);role=str(j,"role",12);
            GroupApi.Member m=roster.requireDevice(deviceId);
            if(!m.accountId.equals(accountId)||!m.role.equals(role))throw new SecurityException("Conference roster mismatch");
            presence=value(Presence.class,str(j,"state",12));subscribe=bool(j,"subscribe");microphone=bool(j,"microphone");camera=bool(j,"camera");
            handRaisedAt=j.has("handRaisedAt")?integer(j,"handRaisedAt"):0;
            if(presence!=Presence.CONNECTED&&(subscribe||microphone||camera)||(!subscribe&&(microphone||camera))||kind!=Kind.VIDEO&&camera)
                throw new SecurityException("Invalid conference permission state");
        }
    }
    public static final class Call {
        public final String id,groupId;public final long epoch,revision,startedAt;
        public final Kind kind;public final Mode mode;public final Phase phase;public final boolean joinLocked;
        public final List<Participant> participants;
        private Call(JSONObject j,GroupApi.State roster)throws Exception{
            keys(j,set("id","groupId","epoch","revision","phase","startedAt","kind","mode","joinLocked","participants"),set());
            id=uuid(str(j,"id",36),"");groupId=str(j,"groupId",128);epoch=positive(j,"epoch");revision=positive(j,"revision");startedAt=positive(j,"startedAt");
            if(!roster.id.equals(groupId)||epoch!=roster.epoch)throw new SecurityException("Conference epoch changed");
            kind=value(Kind.class,str(j,"kind",8));mode=value(Mode.class,str(j,"mode",12));phase=value(Phase.class,str(j,"phase",8));joinLocked=bool(j,"joinLocked");
            JSONArray rows=j.getJSONArray("participants");if(rows.length()>32||phase==Phase.ENDED&&rows.length()!=0)throw new IOException("Invalid conference participant count");
            ArrayList<Participant> all=new ArrayList<>();Set<String> ids=new HashSet<>(),accounts=new HashSet<>(),devices=new HashSet<>();
            for(int i=0;i<rows.length();i++){Participant p=new Participant(rows.getJSONObject(i),roster,kind);
                if(!ids.add(p.id)||!accounts.add(p.accountId)||!devices.add(p.deviceId))throw new SecurityException("Duplicate conference participant");all.add(p);}
            participants=Collections.unmodifiableList(all);
        }
        public Participant participant(String id){for(Participant p:participants)if(p.id.equals(id))return p;return null;}
        private Participant own(AccountApi.Session s){for(Participant p:participants)if(p.accountId.equals(s.accountId)&&p.deviceId.equals(s.deviceId))return p;return null;}
    }
    public static final class View {
        public final boolean available,memberStart,video;public final int maximum;public final Call call;
        private View(boolean a,boolean m,boolean v,int max,Call c){available=a;memberStart=m;video=v;maximum=max;call=c;}
    }
    /** Secret credentials are internal media seam only; never UI/log/persist. */
    public static final class Relay implements AutoCloseable {
        public final List<String> urls;private char[] user,credential;private final BooleanSupplier active;
        private Relay(List<String> u,String name,String key,BooleanSupplier active){this.active=active;urls=Collections.unmodifiableList(new ArrayList<>(u));user=name.toCharArray();credential=key.toCharArray();}
        public synchronized char[] username(){if(user==null||!active.getAsBoolean())throw new IllegalStateException("Relay closed");return user.clone();}
        public synchronized char[] credential(){if(credential==null||!active.getAsBoolean())throw new IllegalStateException("Relay closed");return credential.clone();}
        @Override public synchronized void close(){if(user!=null){Arrays.fill(user,'\0');Arrays.fill(credential,'\0');user=null;credential=null;}}
    }
    public static final class Ticket implements AutoCloseable {
        public final Call call;public final String participantId;public final URI primary,alternate;
        public final List<Relay> relays;public final long expiresAtMillis;private char[] token;private final BooleanSupplier active;
        private Ticket(Call c,String id,URI uri,String jwt,long expiry,List<Relay> r,BooleanSupplier active)throws Exception{
            this.active=active;
            call=c;participantId=id;primary=uri;alternate=new URI(uri.getScheme(),uri.getRawAuthority(),"/realtime/v1/conference",null,null);
            token=jwt.toCharArray();expiresAtMillis=expiry;relays=Collections.unmodifiableList(new ArrayList<>(r));
        }
        public synchronized char[] takeToken(){if(token==null||!active.getAsBoolean()||System.currentTimeMillis()>=expiresAtMillis){close();throw new IllegalStateException("Conference ticket unavailable");}char[] value=token;token=null;return value;}
        @Override public synchronized void close(){if(token!=null){Arrays.fill(token,'\0');token=null;}for(Relay r:relays)r.close();}
    }
    private final GroupApi api;private final GroupApi.State accepted;private final AccountApi.Session scope;private final BooleanSupplier authorized;
    private Call observed;private boolean closed;
    GroupConferenceApi(GroupApi transport,GroupApi.State accepted,BooleanSupplier live){
        if(transport==null||accepted==null||live==null)throw new IllegalArgumentException("Verified conference scope required");
        api=transport;this.accepted=accepted;scope=api.conferenceSession();authorized=live;
        if(!accepted.requireDevice(scope.deviceId).accountId.equals(scope.accountId)||!accepted.requireDevice(scope.deviceId).identityId.equals(scope.identityId))throw new SecurityException("Conference local scope mismatch");
        guard();
    }
    private boolean live(){try{return !closed&&authorized.getAsBoolean();}catch(RuntimeException retired){return false;}}
    private void guard(){if(!live())throw new SecurityException("Conference scope retired");}
    private void fresh()throws Exception{
        guard();GroupApi.State current=api.state(accepted.id);guard();
        if(current.epoch!=accepted.epoch||current.revision!=accepted.revision||current.sequence<accepted.sequence||!current.title.equals(accepted.title)||current.members.size()!=accepted.members.size())throw new SecurityException("Conference MLS roster changed");
        for(GroupApi.Member m:accepted.members)if(!m.same(current.requireDevice(m.deviceId)))throw new SecurityException("Conference member changed");
    }
    private JSONObject request(String action,JSONObject data)throws Exception{fresh();JSONObject j=api.conferenceRequest(accepted.id,action,data);guard();return j;}
    private Call call(JSONObject j)throws Exception{
        if(j.isNull("call"))return null;JSONObject row=j.getJSONObject("call");
        // Node preserves ended previous-epoch record. It is not actionable and
        // must not permanently block starting a new current-epoch conference.
        if("ended".equals(str(row,"phase",8))&&accepted.id.equals(str(row,"groupId",128))&&positive(row,"epoch")<accepted.epoch&&row.getJSONArray("participants").length()==0)return null;
        return new Call(row,accepted);
    }
    private Call same(Call c,String id)throws Exception{
        if(c==null||!c.id.equals(id))throw new SecurityException("Conference identity changed");
        if(observed!=null&&observed.id.equals(c.id)&&c.revision<observed.revision)throw new SecurityException("Conference revision regressed");
        observed=c;return c;
    }
    public View view()throws Exception{
        JSONObject j=request("",null);boolean available=bool(j,"available");
        if(!available){keys(j,set("available","call"),set());if(!j.isNull("call"))throw new SecurityException("Unavailable conference carried call");return new View(false,false,false,0,null);}
        keys(j,set("available","memberStart","video","maximum","call"),set());long max=positive(j,"maximum");if(max>32||max<2)throw new IOException("Invalid conference capacity");
        Call c=call(j);if(c!=null){same(c,c.id);if(c.participants.size()>max)throw new IOException("Conference exceeds capacity");}return new View(true,bool(j,"memberStart"),bool(j,"video"),(int)max,c);
    }
    private boolean admin(){return !"member".equals(accepted.requireDevice(scope.deviceId).role);}
    private static String wire(Enum<?> x){if(x==null)throw new IllegalArgumentException("Missing conference option");return x.name().toLowerCase(Locale.ROOT);}
    public Call start(Kind kind,Mode mode)throws Exception{
        View v=view();if(!v.available||v.call!=null&&v.call.phase==Phase.ACTIVE||kind==Kind.VIDEO&&!v.video||!admin()&&(!v.memberStart||mode!=Mode.OPEN))throw new SecurityException("Conference start unavailable");
        JSONObject j=request("start",new JSONObject().put("kind",wire(kind)).put("mode",wire(mode)));keys(j,set("available","call"),set());
        Call c=call(j);if(!bool(j,"available")||c==null||c.phase!=Phase.ACTIVE||c.kind!=kind||c.mode!=mode)throw new SecurityException("Invalid started conference");return same(c,c.id);
    }
    public boolean preferences(boolean memberStart)throws Exception{
        if(!admin())throw new SecurityException("Conference admin required");JSONObject j=request("preferences",new JSONObject().put("memberStart",memberStart));keys(j,set("memberStart"),set());
        if(bool(j,"memberStart")!=memberStart)throw new SecurityException("Conference preference mismatch");return memberStart;
    }
    private Call current(String id)throws Exception{uuid(id,"");Call c=view().call;if(c==null||!id.equals(c.id)||c.phase!=Phase.ACTIVE)throw new SecurityException("Conference no longer active");return c;}
    /** Explicit admission only. Approved relay URL set is exact; no relay
     * request is made here, and no secret is returned for rejected admission. */
    public Ticket join(String id,Set<String> approvedIce)throws Exception{
        if(approvedIce==null||approvedIce.size()>16)throw new IllegalArgumentException("Explicit ICE approval required");
        for(String url:approvedIce)validateRelayUri(url);Set<String> approved=Collections.unmodifiableSet(new HashSet<>(approvedIce));
        Call before=current(id);if(before.joinLocked&&!admin()&&before.own(scope)==null)throw new SecurityException("Conference join locked");
        JSONObject j=request("join",new JSONObject().put("callId",id));String participant=null;ArrayList<Relay> relays=new ArrayList<>();
        try{
            keys(j,set("realtimeConference","participantId","token","url","call"),set("relay"));
            if(!bool(j,"realtimeConference"))throw new SecurityException("Invalid conference transport");
            Call c=same(call(j),id);participant=uuid(str(j,"participantId",40),"p_");
            Participant own=c.participant(participant);if(c.phase!=Phase.ACTIVE||own==null||own!=c.own(scope))throw new SecurityException("Conference admission mismatch");
            URI uri=URI.create(str(j,"url",512));validateGateway(uri,api.conferenceAuthority());
            String token=str(j,"token",8192);long expiry=validateToken(token,id,participant,System.currentTimeMillis());
            if(j.has("relay"))relays.addAll(relays(j.getJSONArray("relay"),approved,scope,this::live));
            fresh();return new Ticket(c,participant,uri,token,expiry,relays,this::live);
        }catch(Exception invalid){for(Relay r:relays)r.close();try{request("leave",new JSONObject().put("callId",id));}catch(Exception ignored){}throw invalid;}
    }
    /** One actual fresh signed heartbeat receipt. Media owners consume only
     * monotonically newer receipts, never cached Call snapshots. */
    public static final class HeartbeatReceipt {
        public final Call call;public final String participantId;public final long receivedAtNanos;
        private HeartbeatReceipt(Call call,String id){this.call=call;participantId=id;receivedAtNanos=System.nanoTime();}
    }
    public HeartbeatReceipt heartbeatReceipt(String id,String participant)throws Exception{
        return new HeartbeatReceipt(heartbeat(id,participant),participant);
    }
    public Call heartbeat(String id,String participant)throws Exception{
        uuid(id,"");uuid(participant,"p_");JSONObject j=request("heartbeat",new JSONObject().put("callId",id));keys(j,set("call"),set());
        Call c=same(call(j),id);Participant p=c.participant(participant);if(c.phase!=Phase.ACTIVE||p==null||p!=c.own(scope))throw new SecurityException("Conference authorization lost");return c;
    }
    public Call leave(String id,String participant)throws Exception{
        uuid(id,"");uuid(participant,"p_");JSONObject j=request("leave",new JSONObject().put("callId",id).put("participantId",participant));keys(j,set("call"),set());
        Call c=same(call(j),id);if(c.participant(participant)!=null)throw new SecurityException("Conference leave not confirmed");return c;
    }
    public Call control(String id,Action action,String target,Mode mode,Boolean locked)throws Exception{
        Call before=current(id);if(action==null)throw new IllegalArgumentException("Missing conference action");
        boolean self=action==Action.RAISE_HAND||action==Action.LOWER_HAND;
        if(self){Participant me=before.own(scope);if(me==null||me.presence!=Presence.CONNECTED)throw new SecurityException("Conference participant not connected");}
        else if(!admin())throw new SecurityException("Conference admin required");
        JSONObject body=new JSONObject().put("callId",id).put("action",wire(action));
        if(action==Action.SET_MODE)body.put("mode",wire(mode)).put("expectedRevision",before.revision);
        else if(action==Action.SET_JOIN_LOCKED){if(locked==null)throw new IllegalArgumentException("Missing lock state");body.put("locked",locked).put("expectedRevision",before.revision);}
        else if(action!=Action.END&&!self){
            Participant p=before.participant(uuid(target,"p_"));if(p==null||scope.accountId.equals(p.accountId)||!"member".equals(p.role)&&!"owner".equals(accepted.requireDevice(scope.deviceId).role))throw new SecurityException("Conference moderation unavailable");body.put("participantId",p.id);
        }
        JSONObject j=request("control",body);keys(j,set("call"),set());Call result=same(call(j),id);
        if(action==Action.END&&result.phase!=Phase.ENDED||action==Action.SET_MODE&&result.mode!=mode||action==Action.SET_JOIN_LOCKED&&result.joinLocked!=locked)throw new SecurityException("Conference control not confirmed");
        return result;
    }
    @Override public void close(){closed=true;}
    static void validateGateway(URI u,String authority){
        if(u==null||!"wss".equals(u.getScheme())||u.getRawAuthority()==null||!authority.equals(u.getRawAuthority().toLowerCase(Locale.ROOT))||u.getRawUserInfo()!=null||u.getRawQuery()!=null||u.getRawFragment()!=null||!"/conference".equals(u.getRawPath()))throw new SecurityException("Conference gateway origin mismatch");
    }
    static long validateToken(String jwt,String call,String participant,long now)throws Exception{
        // Original gateway/SFU verifies JWT signature. Locally check the
        // authenticated HTTPS reply's exact zero-grant room and device scope.
        String[] parts=jwt.split("\\.",-1);if(parts.length!=3)throw new IOException("Invalid conference ticket");
        JSONObject header=GroupApi.parse(b64(parts[0],1024)),claims=GroupApi.parse(b64(parts[1],4096));if(b64(parts[2],128).length!=32||!"HS256".equals(str(header,"alg",12)))throw new IOException("Invalid conference ticket");
        long expiry=Math.multiplyExact(positive(claims,"exp"),1000L),nbf=claims.has("nbf")?Math.multiplyExact(integer(claims,"nbf"),1000L):now;
        if(expiry<=now||expiry>now+90_000||nbf>now+10_000||!participant.equals(str(claims,"sub",40)))throw new SecurityException("Conference ticket scope/expiry mismatch");
        keys(header,set("alg"),set("typ"));if(header.has("typ")&&!"JWT".equals(str(header,"typ",8)))throw new IOException("Invalid JWT type");
        keys(claims,set("iss","sub","exp","nbf","video","name"),set("iat","jti"));
        JSONObject grant=claims.getJSONObject("video");
        keys(grant,set("room","roomJoin","roomAdmin","canSubscribe","canPublish","canPublishData","canUpdateOwnMetadata","hidden","recorder"),
                set("roomCreate","roomList","roomRecord","canPublishSources"));
        if(!("gc_"+call).equals(str(grant,"room",40))||!bool(grant,"roomJoin")||bool(grant,"canSubscribe")||bool(grant,"canPublish")||bool(grant,"canPublishData")||
                truth(grant,"roomAdmin")||truth(grant,"roomCreate")||truth(grant,"roomList")||truth(grant,"roomRecord")||truth(grant,"canUpdateOwnMetadata")||truth(grant,"hidden")||truth(grant,"recorder")||
                grant.has("canPublishSources")&&grant.getJSONArray("canPublishSources").length()!=0||claims.has("sip")||claims.has("ingress")||claims.has("agent"))throw new SecurityException("Conference ticket grants unsafe");
        return expiry;
    }
    private static boolean truth(JSONObject j,String k)throws JSONException,IOException{return j.has(k)&&bool(j,k);}
    private static byte[] b64(String text,int max)throws IOException{try{if(text.isEmpty()||text.length()>2*max||!text.matches("[A-Za-z0-9_-]+"))throw new IllegalArgumentException();byte[] b=Base64.getUrlDecoder().decode(text);if(b.length>max||!Base64.getUrlEncoder().withoutPadding().encodeToString(b).equals(text))throw new IllegalArgumentException();return b;}catch(IllegalArgumentException e){throw new IOException("Invalid ticket encoding");}}
    private static List<Relay> relays(JSONArray a,Set<String> approved,AccountApi.Session scope,BooleanSupplier active)throws Exception{
        if(a.length()>8)throw new IOException("Invalid conference relay count");ArrayList<Relay> out=new ArrayList<>();Set<String> seen=new HashSet<>();
        try{for(int i=0;i<a.length();i++){JSONObject j=a.getJSONObject(i);keys(j,set("urls","username","credential"),set());JSONArray urls=j.getJSONArray("urls");if(urls.length()<1||urls.length()>8)throw new IOException("Invalid conference relay URLs");
            ArrayList<String> list=new ArrayList<>();for(int k=0;k<urls.length();k++){String url=urls.getString(k);validateRelayUri(url);if(!approved.contains(url)||!seen.add(url))throw new SecurityException("Conference ICE approval required");list.add(url);}
            String name=str(j,"username",256),secret=str(j,"credential",128);String suffix=":"+scope.identityId+":"+scope.deviceId;if(!name.endsWith(suffix))throw new SecurityException("TURN scope mismatch");
            long expiry=Long.parseLong(name.substring(0,name.length()-suffix.length()));long now=System.currentTimeMillis()/1000;if(expiry<=now||expiry>now+24*3600)throw new SecurityException("TURN expiry mismatch");
            io.loom.next.auth.GroupWire.canonicalBase64(secret,20,20);out.add(new Relay(list,name,secret,active));
        }return out;}catch(Exception e){for(Relay r:out)r.close();throw e;}
    }
    private static void validateRelayUri(String url)throws IOException{
        if(url==null||url.length()>512)throw new IOException("Invalid relay URL");int colon=url.indexOf(':');if(colon<1)throw new IOException("Invalid relay URL");
        String scheme=url.substring(0,colon);if(!scheme.equals("turn")&&!scheme.equals("turns"))throw new IOException("Invalid relay scheme");
        try{URI u=URI.create("https://"+url.substring(colon+1));String q=u.getRawQuery();if(u.getHost()==null||u.getRawUserInfo()!=null||u.getRawFragment()!=null||!u.getRawPath().isEmpty()||u.getPort()==0||u.getPort()>65535||q!=null&&!q.equals("transport=udp")&&!q.equals("transport=tcp")||scheme.equals("turns")&&q!=null&&!q.equals("transport=tcp"))throw new IllegalArgumentException();}catch(IllegalArgumentException e){throw new IOException("Invalid relay authority");}
    }
    private static Set<String> set(String... values){return new HashSet<>(Arrays.asList(values));}
    private static void keys(JSONObject j,Set<String> required,Set<String> optional)throws IOException{for(String k:required)if(!j.has(k))throw new IOException("Missing conference field");Iterator<String> it=j.keys();while(it.hasNext()){String k=it.next();if(!required.contains(k)&&!optional.contains(k))throw new IOException("Unexpected conference field");}}
    private static String string(JSONObject j,String k,int max,boolean empty)throws JSONException,IOException{Object v=j.get(k);if(!(v instanceof String)||((String)v).length()>max||!empty&&((String)v).isEmpty())throw new IOException("Invalid conference string");String s=(String)v;for(int i=0;i<s.length();i++){char c=s.charAt(i);if(c<32||c==127)throw new IOException("Invalid conference string");if(Character.isHighSurrogate(c)){if(i+1>=s.length()||!Character.isLowSurrogate(s.charAt(++i)))throw new IOException("Invalid conference Unicode");}else if(Character.isLowSurrogate(c))throw new IOException("Invalid conference Unicode");}return s;}
    private static String str(JSONObject j,String k,int max)throws Exception{return string(j,k,max,false);}
    private static String uuid(String id,String prefix){if(id==null||!id.matches(prefix+UUID))throw new IllegalArgumentException("Invalid conference ID");return id;}
    private static boolean bool(JSONObject j,String k)throws JSONException,IOException{Object v=j.get(k);if(!(v instanceof Boolean))throw new IOException("Invalid conference boolean");return (Boolean)v;}
    private static long integer(JSONObject j,String k)throws JSONException,IOException{Object v=j.get(k);if(!(v instanceof Integer||v instanceof Long))throw new IOException("Invalid conference integer");long n=((Number)v).longValue();if(n<0||n>9007199254740991L)throw new IOException("Invalid conference integer");return n;}
    private static long positive(JSONObject j,String k)throws JSONException,IOException{long n=integer(j,k);if(n==0)throw new IOException("Invalid conference integer");return n;}
    private static <T extends Enum<T>> T value(Class<T> type,String s)throws IOException{try{return Enum.valueOf(type,s.toUpperCase(Locale.ROOT));}catch(Exception e){throw new IOException("Invalid conference value");}}
}
