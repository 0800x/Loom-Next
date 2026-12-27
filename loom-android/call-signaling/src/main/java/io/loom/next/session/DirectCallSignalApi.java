package io.loom.next.session;

import io.loom.next.auth.AccountIdentity;
import io.loom.next.auth.DeviceProofSigner;
import io.loom.next.auth.GroupWire;
import io.loom.next.auth.VerifiedDevice;
import io.loom.next.identity.DiscoveryVerifier;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import javax.net.ssl.HttpsURLConnection;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.drafts.Draft;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.exceptions.InvalidHandshakeException;
import org.java_websocket.handshake.Handshakedata;
import org.java_websocket.handshake.ServerHandshake;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Original Loom 1:1 authenticated Home Node signalling, no media engine.
 * Internal worker-only seam. No Telegram, MTProto, LiveKit, TURN connection,
 * microphone/camera access, auto-answer, auto-redial or production activation.
 * Actual WebRTC/DTLS-SRTP media remains a separate verified dependency.
 */
public final class DirectCallSignalApi implements AutoCloseable {
    private static final String UUID_RE="[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private static final String SOCKET_PATH="/realtime/v1";
    private static final int MAX_FRAME=768*1024,MAX_HTTP=1024*1024,MAX_SDP=512*1024,MAX_QUEUED_BYTES=2*1024*1024;
    private static final long SAFE_INTEGER=9007199254740991L;
    private static final ScheduledExecutorService DEADLINE=Executors.newSingleThreadScheduledExecutor(r->{Thread t=new Thread(r,"Loom call HTTP deadline");t.setDaemon(true);return t;});
    private final DiscoveryVerifier.Verified node;
    private final AccountApi.Session session;
    private final AccountApi accountApi;
    private final String confirmedPin;
    private byte[] seed;
    private Socket active;

    public DirectCallSignalApi(DiscoveryVerifier.Verified node,String confirmedPin,AccountApi.Session session,VerifiedDevice local,byte[] signingSeed){
        if(node==null||session==null||local==null||!DiscoveryVerifier.matchesPin(node,confirmedPin)||!node.nodeId.equals(session.nodeId)||
                !localAddress(session.address,node.authority)||!session.accountId.matches("acc_"+UUID_RE)||!session.deviceId.matches("dev_"+UUID_RE)||
                !identity(session.identityId)||!session.identityId.equals(local.identityId)||!session.deviceId.equals(local.deviceId)||
                signingSeed==null||signingSeed.length!=32||!AccountIdentity.fromEntropy(signingSeed).publicKey.equals(local.signingPublicKey))
            throw new SecurityException("Calling requires an enrolled pinned Home Node device");
        this.node=node;this.session=session;this.confirmedPin=confirmedPin;seed=signingSeed.clone();accountApi=new AccountApi(node,confirmedPin);
    }
    public enum Media { AUDIO("audio"),VIDEO("video");final String wire;Media(String w){wire=w;}static Media from(String s){for(Media m:values())if(m.wire.equals(s))return m;throw new IllegalArgumentException("Invalid call media");}}
    public enum Kind{
        OFFER("call.offer"),RINGING("call.ringing"),ANSWER("call.answer"),ICE("call.ice"),MEDIA("call.media"),
        REJECT("call.reject"),BUSY("call.busy"),END("call.end");
        final String wire;Kind(String s){wire=s;}static Kind from(String s){for(Kind k:values())if(k.wire.equals(s))return k;throw new IllegalArgumentException("Invalid call signal");}
    }
    /** Explicitly bound to a previously trusted peer root and current direct
     * conversation. Account/device scope and peer pin belong to the controller. */
    public static final class Binding{
        public final String conversationId,peerIdentityId,peerAddress;
        private final String nodeId,accountId,deviceId,identityId;
        private Binding(DirectCallSignalApi api,String conv,ChatApi.Peer peer){
            conversationId=conv;peerIdentityId=peer.identityId;peerAddress=peer.address;
            nodeId=api.session.nodeId;accountId=api.session.accountId;deviceId=api.session.deviceId;identityId=api.session.identityId;
        }
    }
    public Binding bind(String conversationId,ChatApi.Peer pinnedPeer,String expectedIdentityId,String expectedPublicKey)throws IOException,JSONException{
        checkOpen();requireConversation(conversationId);
        if(pinnedPeer==null||!node.nodeId.equals(pinnedPeer.nodeId)||!localAddress(pinnedPeer.address,node.authority)||
                session.identityId.equals(pinnedPeer.identityId))throw new SecurityException("Call peer is outside this Home Node");
        pinnedPeer.requirePin(expectedIdentityId,expectedPublicKey);
        // Resolve conversation with this exact scoped session, never a ChatApi
        // belonging to a different account passed by a stale controller.
        byte[] scoped=copySeed();
        try(ChatApi chat=new ChatApi(node,confirmedPin,session,scoped)){
            boolean found=false;for(ChatApi.Conversation conv:chat.listConversations())
                if(conv.id.equals(conversationId)&&"direct".equals(conv.kind)&&pinnedPeer.address.equals(conv.peerAddress))found=true;
            if(!found)throw new SecurityException("Call conversation is not this pinned peer");
            ChatApi.Peer fresh=chat.resolvePeer(pinnedPeer.address);fresh.requirePin(expectedIdentityId,expectedPublicKey);
            if(fresh.devices.isEmpty()||!node.nodeId.equals(fresh.nodeId))throw new SecurityException("Call peer has no verified active device");
            return new Binding(this,conversationId,fresh);
        }finally{Arrays.fill(scoped,(byte)0);}
    }
    /** Outgoing frame contains only caller-supplied SDP/ICE/control fields.
     * Sender identity cannot be chosen or spoofed by this DTO. */
    public static final class Outgoing{
        public final Kind kind;public final String callId;public final long sequence;
        private final Media media;private final String sdp,sdpType,candidate,sdpMid,reason;private final Integer mline;
        private Outgoing(Kind kind,String callId,long seq,Media media,String sdp,String sdpType,String candidate,String mid,Integer line,String reason){
            requireCall(callId);requireSequence(seq);this.kind=kind;this.callId=callId;sequence=seq;this.media=media;this.sdp=sdp;this.sdpType=sdpType;this.candidate=candidate;sdpMid=mid;mline=line;this.reason=reason;
        }
        public static Outgoing offer(String id,long seq,Media media,String sdp){
            if(media==null||!validSdp(sdp))throw new IllegalArgumentException("Invalid call offer");
            return new Outgoing(Kind.OFFER,id,seq,media,sdp,"offer",null,null,null,null);
        }
        public static Outgoing answer(String id,long seq,Media media,String sdp){
            if(!validSdp(sdp))throw new IllegalArgumentException("Invalid call answer");
            return new Outgoing(Kind.ANSWER,id,seq,media,sdp,"answer",null,null,null,null);
        }
        public static Outgoing ice(String id,long seq,String candidate,String mid,Integer line){
            safe(candidate,16384);if(mid!=null)safe(mid,256);if(line!=null&&(line<0||line>65535))throw new IllegalArgumentException("Invalid ICE index");
            return new Outgoing(Kind.ICE,id,seq,null,null,null,candidate,mid,line,null);
        }
        public static Outgoing control(Kind kind,String id,long seq,Media media,String reason){
            if(kind==null||kind==Kind.OFFER||kind==Kind.ANSWER||kind==Kind.ICE)throw new IllegalArgumentException("Invalid call control");
            if(reason!=null)safe(reason,128);return new Outgoing(kind,id,seq,media,null,null,null,null,null,reason);
        }
        private JSONObject json(Binding binding)throws JSONException{
            JSONObject j=new JSONObject().put("kind",kind.wire).put("callId",callId).put("conversationId",binding.conversationId)
                    .put("targetIdentityId",binding.peerIdentityId).put("sequence",sequence).put("createdAt",formatDate(System.currentTimeMillis()));
            if(sdp!=null)j.put("sdp",sdp).put("sdpType",sdpType);
            if(candidate!=null)j.put("candidate",candidate);if(sdpMid!=null)j.put("sdpMid",sdpMid);if(mline!=null)j.put("sdpMLineIndex",mline);
            if(reason!=null)j.put("reason",reason);if(media!=null)j.put("mediaKind",media.wire);return j;
        }
    }
    /** Received transport metadata, not trusted UI or media admission until
     * explicitly compared to the independently pinned binding. */
    public static final class Incoming{
        public final Kind kind;public final String callId,conversationId,senderIdentityId,senderAddress,targetIdentityId;
        public final long sequence,createdAtMillis;
        public final String sdp,sdpType,candidate,sdpMid,reason;public final Integer sdpMLineIndex;public final Media media;
        private Incoming(JSONObject j,String localIdentity,long now)throws Exception{
            keys(j,new String[]{"kind","callId","conversationId","senderIdentityId","senderAddress","senderDisplayName","targetIdentityId","sequence","createdAt"},
                    "sdp","sdpType","candidate","sdpMid","sdpMLineIndex","reason","mediaKind");
            kind=Kind.from(str(j,"kind",64));callId=str(j,"callId",200);requireCall(callId);
            conversationId=str(j,"conversationId",256);requireConversation(conversationId);
            senderIdentityId=str(j,"senderIdentityId",128);targetIdentityId=str(j,"targetIdentityId",128);
            if(!identity(senderIdentityId)||!localIdentity.equals(targetIdentityId)||localIdentity.equals(senderIdentityId))throw new SecurityException("Wrong call target");
            senderAddress=str(j,"senderAddress",512);str(j,"senderDisplayName",256);sequence=num(j,"sequence");createdAtMillis=date(str(j,"createdAt",24));
            if(createdAtMillis<now-180000||createdAtMillis>now+60000)throw new IOException("Stale call signal");
            Object rawSdp=j.opt("sdp");sdp=rawSdp==null?null:rawSdp instanceof String?(String)rawSdp:null;
            if(j.has("sdp")&&!validSdp(sdp))throw new IOException("Invalid call SDP");
            sdpType=optional(j,"sdpType",16);candidate=optional(j,"candidate",16384);sdpMid=optional(j,"sdpMid",256);reason=optional(j,"reason",128);
            String mediaValue=optional(j,"mediaKind",8);media=mediaValue==null?null:Media.from(mediaValue);
            long line=j.has("sdpMLineIndex")?num(j,"sdpMLineIndex"):-1;
            if(line>65535)throw new IOException("Invalid ICE index");sdpMLineIndex=line<0?null:(int)line;
            if(kind==Kind.OFFER&&(sdp==null||!"offer".equals(sdpType)||media==null)||kind==Kind.ANSWER&&(sdp==null||!"answer".equals(sdpType))||
                    kind==Kind.ICE&&candidate==null||kind!=Kind.OFFER&&kind!=Kind.ANSWER&&(sdp!=null||sdpType!=null)||
                    kind!=Kind.ICE&&(candidate!=null||sdpMid!=null||sdpMLineIndex!=null))throw new IOException("Invalid call signal fields");
        }
    }
    public static final class PendingCall{
        public final String callId,conversationId,callerIdentityId,callerAddress,offerSdp;
        public final Media media;public final long createdAtMillis,expiresAtMillis;
        private PendingCall(JSONObject j,long now)throws Exception{
            keys(j,new String[]{"callId","conversationId","callerIdentityId","callerAddress","callerDisplayName","kind","createdAt","expiresAt","offerSdp"});
            callId=str(j,"callId",200);requireCall(callId);conversationId=str(j,"conversationId",256);requireConversation(conversationId);
            callerIdentityId=str(j,"callerIdentityId",128);if(!identity(callerIdentityId))throw new IOException("Invalid call identity");
            callerAddress=str(j,"callerAddress",512);str(j,"callerDisplayName",256);media=Media.from(str(j,"kind",8));
            createdAtMillis=date(str(j,"createdAt",24));expiresAtMillis=date(str(j,"expiresAt",24));
            if(expiresAtMillis<=now||createdAtMillis>now+60000||expiresAtMillis-createdAtMillis<=0||expiresAtMillis-createdAtMillis>120000)throw new IOException("Expired call");
            Object s=j.get("offerSdp");if(!(s instanceof String)||!validSdp((String)s))throw new IOException("Invalid call offer");offerSdp=(String)s;
        }
    }
    public static final class IceServer{
        public final List<String> urls;
        public final String username,credential; // ephemeral; do not persist or log
        private IceServer(List<String> urls,String user,String credential){this.urls=Collections.unmodifiableList(urls);username=user;this.credential=credential;}
    }
    public static final class RtcConfiguration{
        public final List<IceServer> iceServers;
        public final long expiresAtMillis;
        private RtcConfiguration(List<IceServer> list,long expiry){iceServers=Collections.unmodifiableList(list);expiresAtMillis=expiry;}
    }
    public static final class Rejected{
        public final String callId,code;public final long sequence;
        private Rejected(String id,long seq,String code){callId=id;sequence=seq;this.code=code;}
    }
    public static final class Frame{
        public final Incoming signal;
        public final Rejected rejected;
        private final int bytes;
        private Frame(Incoming i,Rejected r,int bytes){signal=i;rejected=r;this.bytes=bytes;}
    }

    /** Fetch only operator-provided media endpoint metadata, not connect to it.
     * Caller must approve/validate media endpoint policy before a WebRTC engine
     * uses ICE URLs. No Loom bearer/device proof ever sent to TURN/STUN. */
    public RtcConfiguration rtcConfiguration()throws IOException,JSONException{
        JSONObject j=http("/api/v1/calls/rtc-config");keys(j,new String[]{"iceServers","expiresAt"});
        long expiry=date(str(j,"expiresAt",24)),now=System.currentTimeMillis();if(expiry<=now||expiry>now+3660000L)throw new IOException("Invalid RTC expiry");
        JSONArray rows=j.getJSONArray("iceServers");if(rows.length()>16)throw new IOException("Too many ICE servers");
        List<IceServer> servers=new ArrayList<>();
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);keys(row,new String[]{"urls"},"username","credential");
            JSONArray urls=row.getJSONArray("urls");if(urls.length()<1||urls.length()>16)throw new IOException("Invalid ICE URLs");
            List<String> values=new ArrayList<>();boolean turn=false,stun=false;
            for(int z=0;z<urls.length();z++){Object item=urls.get(z);if(!(item instanceof String))throw new IOException("Invalid ICE URL");String value=(String)item;boolean relay=turnUrl(value);turn|=relay;stun|=!relay;if(values.contains(value))throw new IOException("Duplicate ICE URL");values.add(value);}
            String username=optional(row,"username",512),credential=optional(row,"credential",2048);
            if(turn){
                if(stun||username==null||credential==null)throw new IOException("TURN must have scoped credentials");
                String expected=((expiry+999)/1000)+":"+session.identityId+":"+session.deviceId;
                if(!expected.equals(username))throw new SecurityException("TURN credential device/expiry mismatch");
                GroupWire.canonicalBase64(credential,20,20);
            }else if(username!=null||credential!=null)throw new IOException("Unexpected STUN credentials");
            servers.add(new IceServer(values,username,credential));
        }
        return new RtcConfiguration(servers,expiry);
    }
    public List<PendingCall> pendingCalls()throws IOException,JSONException{
        JSONObject j=http("/api/v1/calls/pending");keys(j,new String[]{"calls"});JSONArray rows=j.getJSONArray("calls");if(rows.length()>32)throw new IOException("Too many pending calls");
        List<PendingCall> calls=new ArrayList<>();Set<String> seen=new HashSet<>();long now=System.currentTimeMillis();
        for(int i=0;i<rows.length();i++)try{
            PendingCall call=new PendingCall(rows.getJSONObject(i),now);
            if(localAddress(call.callerAddress,node.authority)&&!session.identityId.equals(call.callerIdentityId)&&seen.add(call.callId))calls.add(call);
        }catch(Exception ignored){/* an invalid/expired row must not hide valid calls */}
        return Collections.unmodifiableList(calls);
    }
    public void verify(Binding binding,Incoming signal,String expectedCallId){
        requireBinding(binding);if(signal==null||!expectedCallId.equals(signal.callId)||!binding.conversationId.equals(signal.conversationId)||
                !binding.peerIdentityId.equals(signal.senderIdentityId)||!binding.peerAddress.equals(signal.senderAddress)||!session.identityId.equals(signal.targetIdentityId))
            throw new SecurityException("Call signal does not match pinned peer/conversation");
    }
    public void verify(Binding binding,PendingCall pending){
        requireBinding(binding);if(pending==null||pending.expiresAtMillis<=System.currentTimeMillis()||!binding.conversationId.equals(pending.conversationId)||
                !binding.peerIdentityId.equals(pending.callerIdentityId)||!binding.peerAddress.equals(pending.callerAddress))throw new SecurityException("Pending call does not match pinned peer/conversation");
    }
    public static String newCallId(){return "call_"+UUID.randomUUID();}

    /** One authenticated signed WSS connection; call on worker. No reconnect
     * or resend automatically. Caller refreshes session, re-verifies pins and
     * reconciles actual pending call on reconnect. */
    public Socket connect()throws IOException,JSONException,InterruptedException{
        synchronized(this){checkOpen();if(active!=null)throw new IllegalStateException("Call signaling already open");}
        accountApi.verifyLiveNode();
        URI proofUri=URI.create(node.endpoint).resolve(SOCKET_PATH);validateHttps(proofUri);
        URI ws=URI.create("wss://"+node.authority+SOCKET_PATH);
        byte[] signer=copySeed();Map<String,String> headers=new LinkedHashMap<>();
        try{headers.put("Authorization","Bearer "+session.accessToken);headers.putAll(DeviceProofSigner.headers(signer,"GET",proofUri,new byte[0],session.deviceId,session.accessToken));}
        finally{Arrays.fill(signer,(byte)0);}
        Socket socket=new Socket(ws,headers);
        synchronized(this){checkOpen();if(active!=null)throw new IllegalStateException("Call signaling already open");active=socket;}
        boolean success=false;
        try{
            if(!socket.client.connectBlocking(12,TimeUnit.SECONDS)||!socket.connected())throw new IOException("Call signaling unavailable "+socket.failureSummary());
            success=true;return socket;
        }finally{if(!success)socket.close();}
    }
    public final class Socket implements AutoCloseable{
        private final WebSocketClient client;
        private final ArrayDeque<Frame> queue=new ArrayDeque<>();
        private final LinkedHashMap<String,Sent> sent=new LinkedHashMap<>();
        private final LinkedHashMap<String,Long> sequences=new LinkedHashMap<>();
        private final LinkedHashMap<String,Boolean> received=new LinkedHashMap<>();
        private int queuedBytes;
        private boolean closed;
        // Diagnostic enum/class names and numeric protocol close code only.
        // Never retain raw exception, status text, SDP, auth header or URL.
        private volatile String errorClasses="none";
        private volatile int closeCode=Integer.MIN_VALUE;
        private Socket(URI uri,Map<String,String> headers){
            client=new WebSocketClient(uri,new BoundedDraft(),headers,8000){
                @Override public void onOpen(ServerHandshake handshake){}
                @Override public void onMessage(String message){receive(message);}
                @Override public void onMessage(ByteBuffer binary){fail();}
                @Override public void onClose(int code,String reason,boolean remote){closeCode=code;closedByTransport();}
                @Override public void onError(Exception error){recordFailure(error);fail();} // never log raw exception/credentials/SDP
            };
            // Same platform TLS trust factory used by the signed HTTPS Node
            // preflight. Android's generic SSLSocketFactory default can be a
            // different cached provider instance. Java-WebSocket still sets
            // HTTPS endpoint identification and validates the exact WSS host;
            // no permissive trust manager or hostname override is installed.
            client.setSocketFactory(HttpsURLConnection.getDefaultSSLSocketFactory());
            client.setDaemon(true);client.setConnectionLostTimeout(30);client.setReceiveBufferSize(8192);
        }
        private void recordFailure(Exception error){
            StringBuilder names=new StringBuilder();Throwable next=error;
            for(int i=0;i<4&&next!=null;i++){if(i>0)names.append('/');names.append(next.getClass().getSimpleName());Throwable cause=next.getCause();if(cause==next)break;next=cause;}
            if(names.length()>0)errorClasses=names.toString();
        }
        private String failureSummary(){return "[error="+errorClasses+", code="+(closeCode==Integer.MIN_VALUE?"none":Integer.toString(closeCode))+"]";}
        public synchronized boolean connected(){return !closed&&client.isOpen();}
        /** Returns only after frame queued to the WS library, never claims
         * remote receipt/ringing/answer. Explicit bounded backpressure. */
        public void send(Binding binding,Outgoing signal)throws IOException,JSONException,InterruptedException{
            requireBinding(binding);if(signal==null)throw new IllegalArgumentException("Missing call signal");
            String data=signal.json(binding).toString();if(utf8(data).length>MAX_FRAME)throw new IOException("Call signal exceeds frame bound");
            synchronized(this){
                if(!connected())throw new IOException("Call signaling unavailable");
                // Limit internal library outgoing queue; serialize caller send operations.
                long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
                while(client.hasBufferedData()&&connected()&&System.nanoTime()<end){wait(10);}
                if(!connected()||client.hasBufferedData())throw new IOException("Call signaling backpressure");
                String key=signal.callId+"\n"+signal.sequence;
                Long previous=sequences.get(signal.callId);if(previous!=null&&signal.sequence<=previous)throw new IOException("Call signal sequence already sent; do not redial automatically");
                if(previous==null&&sequences.size()>=16)throw new IOException("Call socket attempt limit; reconnect explicitly");
                sequences.put(signal.callId,signal.sequence);
                if(sent.size()>=256)sent.remove(sent.keySet().iterator().next());
                sent.put(key,new Sent(binding.conversationId,binding.peerIdentityId));
                try{client.send(data);}catch(RuntimeException failure){throw new IOException("Call signaling outcome unavailable");}
            }
        }
        /** Bounded local outbound-queue drain before explicit hangup close.
         * Empty queue is not proof of remote receipt or server acceptance. */
        public synchronized void flushOutbound(long timeoutMillis)throws IOException,InterruptedException{
            if(timeoutMillis<1||timeoutMillis>2000)throw new IllegalArgumentException("Invalid outbound drain timeout");
            long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
            while(client.hasBufferedData()&&connected()&&System.nanoTime()<deadline)wait(10);
            if(!connected()||client.hasBufferedData())throw new IOException("Call signaling outcome unavailable");
        }
        /** Best-effort graceful WebSocket close after a terminal frame has
         * been queued. Never wait indefinitely or claim remote acknowledgment. */
        public void closeGracefully(long timeoutMillis)throws InterruptedException{
            if(timeoutMillis<1||timeoutMillis>2000)throw new IllegalArgumentException("Invalid close timeout");
            try{
                if(!connected())return;client.close(1000,"closed");
                synchronized(this){long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
                    while(!closed){long left=deadline-System.nanoTime();if(left<=0)break;wait(Math.max(1,TimeUnit.NANOSECONDS.toMillis(left)));}
                }
            }finally{close();}
        }
        public synchronized Frame poll(long timeoutMillis)throws InterruptedException,IOException{
            if(timeoutMillis<0||timeoutMillis>60000)throw new IllegalArgumentException("Invalid call poll timeout");
            long end=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
            while(queue.isEmpty()&&!closed){long left=end-System.nanoTime();if(left<=0)break;wait(Math.max(1,TimeUnit.NANOSECONDS.toMillis(left)));}
            if(queue.isEmpty()){if(closed)throw new IOException("Call signaling closed");return null;}
            Frame frame=queue.removeFirst();queuedBytes-=frame.bytes;return frame;
        }
        private void receive(String data){
            try{
                byte[] raw=utf8(data);if(raw.length>MAX_FRAME){fail();return;}JSONObject j=GroupApi.parse(raw);
                Frame frame;
                if("call.error".equals(j.optString("kind"))){
                    keys(j,new String[]{"kind","callId","conversationId","senderIdentityId","targetIdentityId","sequence","createdAt","reason"});
                    String callId=str(j,"callId",200);requireCall(callId);long seq=num(j,"sequence");
                    long when=date(str(j,"createdAt",24));if(Math.abs(System.currentTimeMillis()-when)>180000L)return;
                    String conv=str(j,"conversationId",256),target=str(j,"senderIdentityId",128);
                    if(!"".equals(j.opt("targetIdentityId")))return;
                    synchronized(this){Sent prior=sent.get(callId+"\n"+seq);if(prior==null||!prior.conversation.equals(conv)||!prior.peer.equals(target))return;}
                    String reason=str(j,"reason",128);
                    if(!Arrays.asList("call_signaling_failed","call_conversation_not_found","call_target_identity_mismatch","call_sender_identity_mismatch","call_id_conflict").contains(reason))reason="call_signaling_failed";
                    frame=new Frame(null,new Rejected(callId,seq,reason),raw.length);
                }else{
                    Incoming signal=new Incoming(j,session.identityId,System.currentTimeMillis());
                    if(!localAddress(signal.senderAddress,node.authority))return;
                    frame=new Frame(signal,null,raw.length);
                }
                boolean overflow=false;
                synchronized(this){if(closed)return;
                    String key=frame.signal!=null?frame.signal.senderIdentityId+"\n"+frame.signal.callId+"\n"+frame.signal.sequence:"error\n"+frame.rejected.callId+"\n"+frame.rejected.sequence;
                    if(received.containsKey(key))return;
                    if(received.size()>=512)received.remove(received.keySet().iterator().next());
                    received.put(key,Boolean.TRUE);
                    if(queue.size()>=128||frame.bytes>MAX_QUEUED_BYTES-queuedBytes)overflow=true;
                    else{queue.addLast(frame);queuedBytes+=frame.bytes;notifyAll();}}
                if(overflow)fail();
            }catch(Exception malformed){/* reject malformed/untrusted data without reflecting it or opening media */}
        }
        private void closedByTransport(){synchronized(this){closed=true;queue.clear();queuedBytes=0;sent.clear();sequences.clear();received.clear();notifyAll();}release(this);}
        private void fail(){close();}
        @Override public void close(){
            synchronized(this){closed=true;queue.clear();queuedBytes=0;sent.clear();sequences.clear();received.clear();notifyAll();}
            try{client.closeConnection(1000,"closed");}catch(RuntimeException ignored){}
            release(this);
        }
    }
    private static final class Sent{final String conversation,peer;Sent(String c,String p){conversation=c;peer=p;}}
    /** Hard bound before library allocates frame payload and across fragmented
     * message, plus cap cumulative incomplete HTTP handshake. No compression. */
    private static final class BoundedDraft extends Draft_6455{
        BoundedDraft(){super(Collections.emptyList(),MAX_FRAME);}
        @Override public Draft copyInstance(){return new BoundedDraft();}
        @Override public Handshakedata translateHandshake(ByteBuffer input)throws InvalidHandshakeException{
            if(input.remaining()>65536)throw new InvalidHandshakeException("Call handshake exceeds bound");
            return super.translateHandshake(input);
        }
    }
    private synchronized void release(Socket socket){if(active==socket)active=null;}
    private synchronized void checkOpen(){if(seed==null)throw new IllegalStateException("Call API closed");}
    private synchronized byte[] copySeed(){checkOpen();return seed.clone();}
    private void requireBinding(Binding b){checkOpen();if(b==null||!session.nodeId.equals(b.nodeId)||!session.accountId.equals(b.accountId)||!session.identityId.equals(b.identityId)||!session.deviceId.equals(b.deviceId))throw new SecurityException("Call belongs to another device");}
    @Override public void close(){
        Socket socket;synchronized(this){socket=active;active=null;if(seed!=null){Arrays.fill(seed,(byte)0);seed=null;}}
        if(socket!=null)socket.close();
    }

    private JSONObject http(String path)throws IOException,JSONException{
        checkOpen();accountApi.verifyLiveNode();
        if(!"/api/v1/calls/rtc-config".equals(path)&&!"/api/v1/calls/pending".equals(path))throw new SecurityException("Invalid call API path");
        URI uri=URI.create(node.endpoint).resolve(path);validateHttps(uri);byte[] signer=copySeed();Map<String,String> proof;
        try{proof=DeviceProofSigner.headers(signer,"GET",uri,new byte[0],session.deviceId,session.accessToken);}finally{Arrays.fill(signer,(byte)0);}
        HttpsURLConnection c=(HttpsURLConnection)uri.toURL().openConnection();ScheduledFuture<?> deadline=null;
        try{
            c.setRequestMethod("GET");c.setInstanceFollowRedirects(false);c.setUseCaches(false);c.setConnectTimeout(8000);c.setReadTimeout(12000);
            c.setRequestProperty("Accept","application/json");c.setRequestProperty("Accept-Encoding","identity");c.setRequestProperty("Authorization","Bearer "+session.accessToken);
            for(Map.Entry<String,String> h:proof.entrySet())c.setRequestProperty(h.getKey(),h.getValue());
            deadline=DEADLINE.schedule(c::disconnect,35,TimeUnit.SECONDS);
            int status=c.getResponseCode();if(status!=200)throw new IOException("Call HTTP request failed ("+status+")");
            String mime=c.getContentType(),encoding=c.getContentEncoding();if(mime==null||!"application/json".equalsIgnoreCase(mime.split(";",2)[0].trim())||encoding!=null&&!"identity".equalsIgnoreCase(encoding)||c.getContentLength()>MAX_HTTP)throw new IOException("Invalid call HTTP response");
            try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                byte[] buffer=new byte[4096];int n;long started=System.nanoTime();
                while((n=in.read(buffer))!=-1){if(n>MAX_HTTP-out.size()||System.nanoTime()-started>TimeUnit.SECONDS.toNanos(30))throw new IOException("Call HTTP response bound");out.write(buffer,0,n);}
                return GroupApi.parse(out.toByteArray());
            }
        }finally{if(deadline!=null)deadline.cancel(false);c.disconnect();}
    }
    private void validateHttps(URI uri){if(!"https".equals(uri.getScheme())||uri.getRawAuthority()==null||!node.authority.equals(uri.getRawAuthority().toLowerCase(Locale.ROOT))||uri.getRawUserInfo()!=null||uri.getRawFragment()!=null||uri.getRawQuery()!=null)throw new SecurityException("Untrusted call origin");}
    /** Returns true for TURN/TURNS, false for STUN; exact URI grammar, no
     * credentials in URI, fragments, paths, arbitrary query, or redirect. */
    static boolean turnUrl(String value)throws IOException{
        safe(value,2048);int split=value.indexOf(':');if(split<1)throw new IOException("Invalid ICE URL");
        String scheme=value.substring(0,split).toLowerCase(Locale.ROOT);boolean relay="turn".equals(scheme)||"turns".equals(scheme);
        if(!relay&&!"stun".equals(scheme))throw new IOException("Invalid ICE scheme");
        String rest=value.substring(split+1);if(rest.contains("%")||rest.contains("/")||rest.contains("@")||rest.contains("#"))throw new IOException("Invalid ICE authority");
        URI uri;try{uri=URI.create("https://"+rest);}catch(IllegalArgumentException e){throw new IOException("Invalid ICE URL");}
        if(uri.getHost()==null||uri.getRawUserInfo()!=null||uri.getRawFragment()!=null||!uri.getRawPath().isEmpty()||uri.getPort()==0||uri.getPort()>65535||rest.endsWith(":"))throw new IOException("Invalid ICE authority");
        String query=uri.getRawQuery();
        if(query!=null&&(!relay||!("transport=udp".equals(query)||"transport=tcp".equals(query))||"turns".equals(scheme)&&!"transport=tcp".equals(query)))throw new IOException("Invalid ICE transport");
        return relay;
    }
    static boolean validSdp(String s){if(s==null||s.isEmpty()||s.length()>MAX_SDP||utf8(s).length>MAX_SDP)return false;
        for(int i=0;i<s.length();i++){char c=s.charAt(i);if(c<32&&c!='\r'&&c!='\n'&&c!='\t'||c==127)return false;
            if(Character.isHighSurrogate(c)){if(i+1>=s.length()||!Character.isLowSurrogate(s.charAt(++i)))return false;}else if(Character.isLowSurrogate(c))return false;}return true;}
    private static void keys(JSONObject j,String[] required,String... optional)throws IOException{
        Set<String> allowed=new HashSet<>(Arrays.asList(required));Collections.addAll(allowed,optional);
        for(String key:required)if(!j.has(key))throw new IOException("Missing call field");
        java.util.Iterator<String> it=j.keys();while(it.hasNext())if(!allowed.contains(it.next()))throw new IOException("Unexpected call field");
    }
    private static String safe(String value,int max){if(value==null||value.isEmpty()||value.length()>max)throw new IllegalArgumentException("Invalid call field");
        for(int i=0;i<value.length();i++){char c=value.charAt(i);if(c<32||c==127)throw new IllegalArgumentException("Invalid call field");
            if(Character.isHighSurrogate(c)){if(i+1>=value.length()||!Character.isLowSurrogate(value.charAt(++i)))throw new IllegalArgumentException("Invalid call Unicode");}
            else if(Character.isLowSurrogate(c))throw new IllegalArgumentException("Invalid call Unicode");}return value;}
    private static String str(JSONObject j,String key,int max)throws IOException,JSONException{Object v=j.get(key);if(!(v instanceof String))throw new IOException("Invalid call string");try{return safe((String)v,max);}catch(IllegalArgumentException e){throw new IOException("Invalid call string");}}
    private static String optional(JSONObject j,String key,int max)throws IOException,JSONException{return j.has(key)?str(j,key,max):null;}
    private static long num(JSONObject j,String key)throws IOException,JSONException{Object v=j.get(key);if(!(v instanceof Integer||v instanceof Long))throw new IOException("Invalid call sequence");long n=((Number)v).longValue();requireSequence(n);return n;}
    private static void requireSequence(long n){if(n<0||n>SAFE_INTEGER)throw new IllegalArgumentException("Invalid call sequence");}
    private static void requireCall(String id){safe(id,200);if(!id.matches("[A-Za-z0-9_-]{1,200}"))throw new IllegalArgumentException("Invalid call ID");}
    private static void requireConversation(String id){if(id==null||!id.matches("conv_"+UUID_RE))throw new IllegalArgumentException("Invalid direct call conversation");}
    private static boolean identity(String id){return id!=null&&id.matches("chn:[A-Za-z0-9_-]{43}");}
    private static boolean localAddress(String value,String authority){if(value==null||!value.startsWith("@"))return false;int split=value.indexOf(':',1);return split>1&&value.substring(1,split).matches("[a-z0-9_][a-z0-9_.-]{2,31}")&&value.substring(split+1).equals(authority);}
    private static SimpleDateFormat formatter(){SimpleDateFormat f=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",Locale.ROOT);f.setTimeZone(TimeZone.getTimeZone("UTC"));f.setLenient(false);return f;}
    private static String formatDate(long time){return formatter().format(new Date(time));}
    private static long date(String time)throws IOException{SimpleDateFormat f=formatter();ParsePosition p=new ParsePosition(0);Date d=f.parse(time,p);if(d==null||p.getIndex()!=time.length()||!time.equals(f.format(d)))throw new IOException("Invalid call UTC time");return d.getTime();}
    private static byte[] utf8(String value){return value.getBytes(StandardCharsets.UTF_8);}
}
