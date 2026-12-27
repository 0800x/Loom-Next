package io.loom.next.rtc;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import io.loom.next.session.CallVerification;
import io.loom.next.session.DirectCallSignalApi;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import livekit.org.webrtc.*;
import livekit.org.webrtc.audio.JavaAudioDeviceModule;

/**
 * Actual native relocated WebRTC 1:1 DTLS-SRTP peer, internal call-worker seam.
 * No Telegram native library, MTProto, SFU, default STUN, media fallback, or UI.
 * Caller must hold an explicitly authorized current call/enrollment generation,
 * and use the exact signed DirectCallSignalApi binding before remote SDP/ICE.
 */
public final class DirectRtcPeer implements AutoCloseable {
    private static final int MAX_SDP=512*1024,MAX_CANDIDATES=256;
    private static final long SDP_TIMEOUT_MS=12000;
    private static boolean initialized;
    public interface Authority {
        /** Current call/account/device generation, explicitly user accepted/started. */
        boolean active();
        /** Operator-configured endpoint explicitly accepted by media policy, no fallback. */
        boolean allowIceEndpoint(String exactUrl);
        /** Explicit live user toggles, separate from OS permissions. */
        boolean microphoneAllowed();
        boolean cameraAllowed();
    }
    public interface Listener {
        /** Internal signalling worker callback; no raw SDP/candidate logging/UI. */
        void onLocalIce(Candidate candidate);
        void onState(State state);
        void onFailure(Failure failure);
    }
    public enum State { NEW, CONNECTING, CONNECTED, DISCONNECTED, FAILED, CLOSED }
    public enum Failure { NATIVE_UNAVAILABLE,NEGOTIATION,ICE,MEDIA,AUTHORIZATION,OVERSIZE }
    public static final class Candidate{
        public final String sdpMid,sdp;public final int mline;
        public Candidate(String mid,int line,String sdp){
            if(mid==null||mid.isEmpty()||mid.length()>256||line<0||line>65535||sdp==null||sdp.isEmpty()||sdp.length()>16384||hasControls(mid)||hasControls(sdp))
                throw new IllegalArgumentException("Invalid bounded ICE candidate");
            sdpMid=mid;this.sdp=sdp;mline=line;
        }
        IceCandidate nativeValue(){return new IceCandidate(sdpMid,mline,sdp);}
        String dedupe(){return sdpMid+"\n"+mline+"\n"+sdp;}
    }
    public static final class Description{
        public final String sdp;public final boolean offer;
        private Description(SessionDescription d){if(d==null||!validSdp(d.description)||CallVerification.fromDtlsFingerprints(d.description,d.description)==null||d.type!=SessionDescription.Type.OFFER&&d.type!=SessionDescription.Type.ANSWER)
            throw new IllegalArgumentException("Invalid native SDP");sdp=d.description;offer=d.type==SessionDescription.Type.OFFER;}
    }
    /** Safe diagnostics only: never SDP, ICE addresses, tokens, stats IDs or raw map. */
    public static final class Stats{
        public final boolean dtlsConnected,selectedPairSucceeded;
        public final long bytesSent,bytesReceived,messagesSent,messagesReceived,audioPacketsSent,audioPacketsReceived;
        private Stats(boolean dtls,boolean pair,long sent,long received,long ms,long mr,long aps,long apr){dtlsConnected=dtls;selectedPairSucceeded=pair;bytesSent=sent;bytesReceived=received;messagesSent=ms;messagesReceived=mr;audioPacketsSent=aps;audioPacketsReceived=apr;}
    }

    /** Initialization failure reports whether native cleanup completed. Caller
     * must retain enrollment mutation barrier when cleanup is unconfirmed. */
    public static final class StartFailure extends IOException {
        public final boolean cleanupComplete;
        private StartFailure(String detail,Throwable cause,boolean complete){super(detail,cause);cleanupComplete=complete;}
    }
    private final Context app;
    private final DirectCallSignalApi signals;
    private final DirectCallSignalApi.Binding binding;
    private final String callId;
    private final boolean video,testOnly;
    private final Authority authority;
    private final Listener listener;
    private final ScheduledThreadPoolExecutor worker=new ScheduledThreadPoolExecutor(1,r->{Thread t=new Thread(r,"Loom local RTC worker");t.setDaemon(true);return t;});
    private final AtomicBoolean revoked=new AtomicBoolean();
    private final CompletableFuture<Void> stopped=new CompletableFuture<>();
    private final List<Candidate> pendingIce=new ArrayList<>();
    private final Set<String> seenIce=new HashSet<>();
    private volatile State state=State.NEW;
    private PeerConnectionFactory factory;
    private JavaAudioDeviceModule audio;
    private EglBase egl;
    private PeerConnection peer;
    private RtpSender micSender,cameraSender;
    private AudioSource micSource;private AudioTrack micTrack;
    private VideoSource cameraSource;private VideoTrack cameraTrack,remoteVideo;
    private CameraVideoCapturer capturer;private SurfaceTextureHelper texture;private VideoSink remoteSink;
    private volatile boolean microphone,camera;
    private boolean remoteSet,cleanupFailed;
    private CompletableFuture<?> negotiation;
    private String localSdp,remoteSdp;
    private DataChannel fixtureChannel;
    private FixtureReceiver fixtureReceiver;

    public static CompletableFuture<DirectRtcPeer> open(Context context,DirectCallSignalApi signals,
            DirectCallSignalApi.Binding binding,String callId,boolean video,
            DirectCallSignalApi.RtcConfiguration configuration,Authority authority,Listener listener){
        if(context==null||signals==null||binding==null||callId==null||!callId.matches("[A-Za-z0-9_-]{1,200}")||configuration==null||authority==null||listener==null)
            throw new IllegalArgumentException("Missing authorized direct call");
        return new DirectRtcPeer(context,signals,binding,callId,video,false,authority,listener).start(configuration);
    }
    /** Test harness only, package-private. No configured media endpoint, no
     * microphone/camera/receiver playout and no externally reachable call. */
    static CompletableFuture<DirectRtcPeer> openLocalFixture(Context context,Authority authority,Listener listener){
        return new DirectRtcPeer(context,null,null,"fixture",false,true,authority,listener).start(null);
    }
    private DirectRtcPeer(Context c,DirectCallSignalApi s,DirectCallSignalApi.Binding b,String id,boolean video,boolean fixture,Authority auth,Listener listener){
        app=c.getApplicationContext();signals=s;binding=b;callId=id;this.video=video;testOnly=fixture;authority=auth;this.listener=listener;
        worker.setRemoveOnCancelPolicy(true);
    }
    private CompletableFuture<DirectRtcPeer> start(DirectCallSignalApi.RtcConfiguration config){
        CompletableFuture<DirectRtcPeer> result=new CompletableFuture<>();
        post(()->{
            String phase="authorization";
            try{
                requireActive();phase="native-initialize";initialize(app);
                phase="ice-policy";List<PeerConnection.IceServer> servers=new ArrayList<>();
                if(!testOnly){
                    if(config.expiresAtMillis<=System.currentTimeMillis())throw new SecurityException("RTC configuration expired");
                    for(DirectCallSignalApi.IceServer item:config.iceServers){
                        for(String url:item.urls)if(!authority.allowIceEndpoint(url))throw new SecurityException("ICE endpoint not authorized");
                        PeerConnection.IceServer.Builder b=PeerConnection.IceServer.builder(item.urls).setTlsCertPolicy(PeerConnection.TlsCertPolicy.TLS_CERT_POLICY_SECURE);
                        if(item.username!=null)b.setUsername(item.username).setPassword(item.credential);
                        servers.add(b.createIceServer());
                    }
                }
                phase="audio-module";audio=JavaAudioDeviceModule.builder(app).setEnableVolumeLogger(false)
                        .setAudioRecordErrorCallback(new JavaAudioDeviceModule.AudioRecordErrorCallback(){
                            public void onWebRtcAudioRecordInitError(String e){if(microphone)failAsync(Failure.MEDIA);}
                            public void onWebRtcAudioRecordStartError(JavaAudioDeviceModule.AudioRecordStartErrorCode code,String e){if(microphone)failAsync(Failure.MEDIA);}
                            public void onWebRtcAudioRecordError(String e){if(microphone)failAsync(Failure.MEDIA);}
                        }).createAudioDeviceModule();
                audio.setAudioRecordEnabled(false);audio.setMicrophoneMute(true);audio.setSpeakerMute(true);
                phase="peer-factory";PeerConnectionFactory.Options options=new PeerConnectionFactory.Options();options.disableEncryption=false;
                PeerConnectionFactory.Builder builder=PeerConnectionFactory.builder().setOptions(options).setAudioDeviceModule(audio);
                if(video){egl=EglBase.create();builder.setVideoEncoderFactory(new DefaultVideoEncoderFactory(egl.getEglBaseContext(),true,true)).setVideoDecoderFactory(new DefaultVideoDecoderFactory(egl.getEglBaseContext()));}
                factory=builder.createPeerConnectionFactory();if(factory==null)throw new IOException("Native RTC unavailable");
                phase="peer-connection";PeerConnection.RTCConfiguration rtc=new PeerConnection.RTCConfiguration(servers);
                rtc.sdpSemantics=PeerConnection.SdpSemantics.UNIFIED_PLAN;rtc.bundlePolicy=PeerConnection.BundlePolicy.MAXBUNDLE;
                rtc.rtcpMuxPolicy=PeerConnection.RtcpMuxPolicy.REQUIRE;rtc.continualGatheringPolicy=PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY;
                peer=factory.createPeerConnection(rtc,new Observer());if(peer==null)throw new IOException("Peer connection unavailable");
                phase="capture-disabled";peer.setAudioRecording(false);peer.setAudioPlayout(false);requireActive();
                // Negotiate slots with no attached local track. Never create
                // AudioSource, AudioTrack or camera before explicit OS+user grant.
                phase="media-slots";
                if(!testOnly){
                    RtpTransceiver mic=peer.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO,new RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_RECV));
                    if(mic==null)throw new IOException("Audio transceiver unavailable");micSender=mic.getSender();
                    if(video){RtpTransceiver cam=peer.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,new RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_RECV));
                        if(cam==null)throw new IOException("Video transceiver unavailable");cameraSender=cam.getSender();}
                }
                worker.scheduleAtFixedRate(this::checkAuthority,200,200,TimeUnit.MILLISECONDS);
                result.complete(this);
            }catch(Throwable failure){
                // Only fixed stage and JVM exception class leave production RTC.
                // Never include the raw exception message/cause (may contain SDP,
                // ICE endpoints or user/network information). Local test fixture
                // has no production call, ICE servers or credentials, so preserve
                // the original cause in its JUnit failure for engineering diagnosis.
                String detail="Direct native RTC unavailable ["+phase+", "+failure.getClass().getSimpleName()+"]";
                fail(Failure.NATIVE_UNAVAILABLE);
                // Do not complete failed open until cleanup is actually known;
                // no caller can otherwise reach the partially-created peer.
                stopped.whenComplete((none,cleanupError)->result.completeExceptionally(new StartFailure(detail,testOnly?failure:null,cleanupError==null)));
            }
        },result);
        return result;
    }
    private static synchronized void initialize(Context app){
        if(initialized)return;
        // Exact relocated native SDK only. Do not initialize Telegram NativeLoader.
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(app)
                .setNativeLibraryName("lkjingle_peerconnection_so")
                .setNativeLibraryLoader(name->{if(!"lkjingle_peerconnection_so".equals(name))return false;
                    System.loadLibrary(name);return true;})
                .setEnableInternalTracer(false).setInjectableLogger((message,severity,tag)->{},Logging.Severity.LS_NONE).createInitializationOptions());
        // The exact relocated SDK rejects enableLogToDebugOutput whenever
        // an injected Loggable is registered. Keep only the silent injected
        // logger above: neither duplicate native output nor raw media logs.
        initialized=true;
    }
    public State state(){return state;}
    public boolean captureActive(){return microphone||camera;}
    public boolean microphoneActive(){return microphone;}
    public boolean cameraActive(){return camera;}
    public CompletableFuture<Description> createOffer(){return createLocal(true);}
    private CompletableFuture<Description> createLocal(boolean offer){
        CompletableFuture<Description> result=new CompletableFuture<>();
        post(()->{try{if(peer.signalingState()!=PeerConnection.SignalingState.STABLE)throw new SecurityException("Unexpected local offer");begin(result);createDescription(offer,result);}catch(Exception e){abort(result,Failure.NEGOTIATION);}},result);return result;
    }
    public CompletableFuture<Description> acceptOffer(DirectCallSignalApi.Incoming incoming){
        signals.verify(binding,incoming,callId);
        if(incoming.kind!=DirectCallSignalApi.Kind.OFFER||incoming.media!=(video?DirectCallSignalApi.Media.VIDEO:DirectCallSignalApi.Media.AUDIO))
            throw new SecurityException("Unexpected remote offer");
        return answerRaw(incoming.sdp);
    }
    public CompletableFuture<Description> acceptPending(DirectCallSignalApi.PendingCall pending){
        signals.verify(binding,pending);
        if(!callId.equals(pending.callId)||pending.media!=(video?DirectCallSignalApi.Media.VIDEO:DirectCallSignalApi.Media.AUDIO))
            throw new SecurityException("Unexpected pending offer");
        return answerRaw(pending.offerSdp);
    }
    /** Package-private only for actual local instrumentation. */
    CompletableFuture<Description> answerRaw(String offerSdp){
        if(!validSdp(offerSdp)||CallVerification.fromDtlsFingerprints(offerSdp,offerSdp)==null)throw new IllegalArgumentException("Invalid remote offer");
        CompletableFuture<Description> result=new CompletableFuture<>();
        post(()->{try{if(peer.signalingState()!=PeerConnection.SignalingState.STABLE)throw new SecurityException("Unexpected remote offer");begin(result);setRemote(new SessionDescription(SessionDescription.Type.OFFER,offerSdp),()->createDescription(false,result),result);}
            catch(Exception e){abort(result,Failure.NEGOTIATION);}},result);return result;
    }
    public CompletableFuture<Void> acceptAnswer(DirectCallSignalApi.Incoming incoming){
        signals.verify(binding,incoming,callId);if(incoming.kind!=DirectCallSignalApi.Kind.ANSWER)throw new SecurityException("Unexpected remote answer");
        return applyAnswerRaw(incoming.sdp);
    }
    CompletableFuture<Void> applyAnswerRaw(String answer){
        if(!validSdp(answer)||CallVerification.fromDtlsFingerprints(answer,answer)==null)throw new IllegalArgumentException("Invalid remote answer");
        CompletableFuture<Void> result=new CompletableFuture<>();
        post(()->{try{if(peer.signalingState()!=PeerConnection.SignalingState.HAVE_LOCAL_OFFER)throw new SecurityException("Unexpected remote answer");begin(result);setRemote(new SessionDescription(SessionDescription.Type.ANSWER,answer),()->finish(result,null),result);}
            catch(Exception e){abort(result,Failure.NEGOTIATION);}},result);return result;
    }
    private void begin(CompletableFuture<?> result){
        requireActive();if(peer==null||negotiation!=null)throw new IllegalStateException("RTC negotiation already pending");
        negotiation=result;
        worker.schedule(()->{if(negotiation==result&&!result.isDone())abort(result,Failure.NEGOTIATION);},SDP_TIMEOUT_MS,TimeUnit.MILLISECONDS);
    }
    private void createDescription(boolean offer,CompletableFuture<Description> result){
        requireActive();
        SdpObserver observer=new SdpAdapter(){
            @Override public void onCreateSuccess(SessionDescription d){safeCallback(()->{
                if(negotiation!=result)return;
                try{
                    requireActive();Description value=new Description(d);
                    if(value.offer!=offer)throw new SecurityException("Wrong local SDP type");
                    peer.setLocalDescription(new SdpAdapter(){
                        @Override public void onSetSuccess(){safeCallback(()->{
                            if(negotiation!=result)return;
                            try{requireActive();SessionDescription actual=peer.getLocalDescription();Description finalSdp=new Description(actual);localSdp=finalSdp.sdp;finish(result,finalSdp);}
                            catch(Exception e){abort(result,Failure.NEGOTIATION);}
                        });}
                        @Override public void onSetFailure(String reason){safeCallback(()->abort(result,Failure.NEGOTIATION));}
                    },d);
                }catch(Exception e){abort(result,Failure.NEGOTIATION);}
            });}
            @Override public void onCreateFailure(String reason){safeCallback(()->abort(result,Failure.NEGOTIATION));}
        };
        MediaConstraints constraints=new MediaConstraints();
        if(offer)peer.createOffer(observer,constraints);else peer.createAnswer(observer,constraints);
    }
    private void setRemote(SessionDescription remote,Runnable next,CompletableFuture<?> operation){
        requireActive();
        peer.setRemoteDescription(new SdpAdapter(){
            @Override public void onSetSuccess(){safeCallback(()->{
                if(negotiation!=operation)return;
                try{
                    requireActive();SessionDescription actual=peer.getRemoteDescription();new Description(actual);remoteSdp=actual.description;remoteSet=true;
                    for(Candidate c:pendingIce)if(!peer.addIceCandidate(c.nativeValue()))throw new IOException("Remote ICE rejected");
                    pendingIce.clear();next.run();
                }catch(Exception e){abort(operation,Failure.NEGOTIATION);}
            });}
            @Override public void onSetFailure(String reason){safeCallback(()->abort(operation,Failure.NEGOTIATION));}
        },remote);
    }
    private <T>void finish(CompletableFuture<T> f,T value){if(negotiation==f){negotiation=null;f.complete(value);}}
    private void abort(CompletableFuture<?> f,Failure failure){
        if(f.isDone())return;if(negotiation==f)negotiation=null;f.completeExceptionally(new IOException("Direct RTC negotiation failed"));fail(failure);
    }
    public CompletableFuture<Void> acceptIce(DirectCallSignalApi.Incoming incoming){
        signals.verify(binding,incoming,callId);
        if(incoming.kind!=DirectCallSignalApi.Kind.ICE||incoming.sdpMid==null||incoming.sdpMLineIndex==null)throw new SecurityException("Invalid remote ICE");
        return addIceRaw(new Candidate(incoming.sdpMid,incoming.sdpMLineIndex,incoming.candidate));
    }
    CompletableFuture<Void> addIceRaw(Candidate candidate){
        CompletableFuture<Void> result=new CompletableFuture<>();
        post(()->{try{
            requireActive();String key=candidate.dedupe();if(seenIce.contains(key)){result.complete(null);return;}
            if(seenIce.size()>=MAX_CANDIDATES)throw new IOException("ICE candidate bound");seenIce.add(key);
            if(!remoteSet)pendingIce.add(candidate);else if(!peer.addIceCandidate(candidate.nativeValue()))throw new IOException("Remote ICE rejected");
            result.complete(null);
        }catch(Exception e){result.completeExceptionally(new IOException("Remote ICE rejected"));fail(Failure.ICE);}},result);return result;
    }

    /** Explicit capture authorization + real OS runtime permission. Granting
     * an Android permission alone never creates or starts a microphone track. */
    public CompletableFuture<Void> microphone(boolean enabled){
        CompletableFuture<Void> result=new CompletableFuture<>();
        post(()->{try{
            if(!enabled){stopMic();if(cleanupFailed){fail(Failure.MEDIA);throw new IOException("Microphone stop failed");}result.complete(null);return;}requireActive();
            if(testOnly||micSender==null||!authority.microphoneAllowed()||app.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)
                throw new SecurityException("Microphone not authorized");
            if(!microphone){
                micSource=factory.createAudioSource(new MediaConstraints());micTrack=factory.createAudioTrack("loom-audio-"+UUID.randomUUID(),micSource);micTrack.setEnabled(true);
                requireActive();if(!authority.microphoneAllowed()||app.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)throw new SecurityException("Microphone authorization changed");
                if(!micSender.setTrack(micTrack,false))throw new IOException("Microphone track unavailable");
                microphone=true;audio.setMicrophoneMute(false);audio.setAudioRecordEnabled(true);peer.setAudioRecording(true);
            }
            result.complete(null);
        }catch(Exception e){stopMic();if(cleanupFailed)fail(Failure.MEDIA);result.completeExceptionally(new IOException("Microphone unavailable or unauthorized"));}},result);return result;
    }
    private void release(Runnable action){try{action.run();}catch(RuntimeException|LinkageError failure){cleanupFailed=true;}}
    private void stopMic(){
        microphone=false;
        if(peer!=null)release(()->peer.setAudioRecording(false));
        if(audio!=null){release(()->audio.setAudioRecordEnabled(false));release(()->audio.setMicrophoneMute(true));}
        if(micTrack!=null){release(()->micTrack.setEnabled(false));if(micSender!=null)release(()->{if(!micSender.setTrack(null,false))throw new IllegalStateException();});release(()->micTrack.dispose());micTrack=null;}
        if(micSource!=null){release(()->micSource.dispose());micSource=null;}
    }
    public CompletableFuture<Void> playout(boolean enabled){
        CompletableFuture<Void> result=new CompletableFuture<>();
        post(()->{try{requireActive();if(testOnly&&enabled)throw new SecurityException("Fixture has no audio");
            peer.setAudioPlayout(enabled);audio.setSpeakerMute(!enabled);result.complete(null);
        }catch(Exception e){result.completeExceptionally(new IOException("Audio playout unavailable"));}},result);return result;
    }
    public CompletableFuture<Void> camera(boolean enabled){
        CompletableFuture<Void> result=new CompletableFuture<>();
        post(()->{try{
            if(!enabled){stopCamera();if(cleanupFailed){fail(Failure.MEDIA);throw new IOException("Camera stop failed");}result.complete(null);return;}requireActive();
            if(testOnly||!video||cameraSender==null||!authority.cameraAllowed()||app.checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)
                throw new SecurityException("Camera not authorized");
            if(!camera){
                CameraEnumerator enumerator=Camera2Enumerator.isSupported(app)?new Camera2Enumerator(app):new Camera1Enumerator(true);
                String selected=null;for(String name:enumerator.getDeviceNames()){if(selected==null)selected=name;if(enumerator.isFrontFacing(name)){selected=name;break;}}
                if(selected==null)throw new IOException("Camera unavailable");
                capturer=enumerator.createCapturer(selected,new CameraVideoCapturer.CameraEventsHandler(){
                    public void onCameraError(String s){failAsync(Failure.MEDIA);}
                    public void onCameraDisconnected(){failAsync(Failure.MEDIA);}
                    public void onCameraFreezed(String s){failAsync(Failure.MEDIA);}
                    public void onCameraOpening(String name){}
                    public void onFirstFrameAvailable(){}
                    public void onCameraClosed(){}
                });
                if(capturer==null)throw new IOException("Camera unavailable");
                cameraSource=factory.createVideoSource(false);texture=SurfaceTextureHelper.create("Loom local camera",egl.getEglBaseContext());if(texture==null)throw new IOException("Camera texture unavailable");
                capturer.initialize(texture,app,cameraSource.getCapturerObserver());cameraTrack=factory.createVideoTrack("loom-video-"+UUID.randomUUID(),cameraSource);
                requireActive();if(!authority.cameraAllowed()||app.checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)throw new SecurityException("Camera authorization changed");
                if(!cameraSender.setTrack(cameraTrack,false))throw new IOException("Camera track unavailable");
                camera=true;capturer.startCapture(640,360,24);
            }
            result.complete(null);
        }catch(Exception e){stopCamera();if(cleanupFailed)fail(Failure.MEDIA);result.completeExceptionally(new IOException("Camera unavailable or unauthorized"));}},result);return result;
    }
    private void stopCamera(){
        camera=false;
        if(cameraTrack!=null){release(()->cameraTrack.setEnabled(false));if(cameraSender!=null)release(()->{if(!cameraSender.setTrack(null,false))throw new IllegalStateException();});}
        if(capturer!=null){try{capturer.stopCapture();}catch(InterruptedException e){Thread.currentThread().interrupt();cleanupFailed=true;}catch(RuntimeException|LinkageError failure){cleanupFailed=true;}release(()->capturer.dispose());capturer=null;}
        if(cameraTrack!=null){release(()->cameraTrack.dispose());cameraTrack=null;}
        if(cameraSource!=null){release(()->cameraSource.dispose());cameraSource=null;}
        if(texture!=null){release(()->texture.dispose());texture=null;}
    }
    public CompletableFuture<Void> remoteVideoSink(VideoSink sink){
        CompletableFuture<Void> result=new CompletableFuture<>();
        post(()->{try{requireActive();if(!video||testOnly)throw new SecurityException("No authorized video");
            if(remoteVideo!=null&&remoteSink!=null)remoteVideo.removeSink(remoteSink);remoteSink=sink;
            if(remoteVideo!=null&&sink!=null)remoteVideo.addSink(sink);result.complete(null);
        }catch(Exception e){result.completeExceptionally(new IOException("Remote video unavailable"));}},result);return result;
    }
    public CompletableFuture<CallVerification> verification(){
        CompletableFuture<CallVerification> result=new CompletableFuture<>();
        post(()->{try{requireActive();result.complete(state==State.CONNECTED?CallVerification.fromDtlsFingerprints(localSdp,remoteSdp):null);}
            catch(Exception e){result.completeExceptionally(new IOException("Call verification unavailable"));}},result);return result;
    }
    public CompletableFuture<Stats> stats(){
        CompletableFuture<Stats> result=new CompletableFuture<>();
        post(()->{try{requireActive();worker.schedule(()->result.completeExceptionally(new IOException("RTC stats timed out")),5,TimeUnit.SECONDS);peer.getStats(report->{try{if(revoked.get()||!authority.active())throw new SecurityException();result.complete(summarize(report));}catch(Exception e){result.completeExceptionally(new IOException("RTC stats unavailable"));}});}
            catch(Exception e){result.completeExceptionally(new IOException("RTC stats unavailable"));}},result);
        return result;
    }
    private static Stats summarize(RTCStatsReport report){
        boolean dtls=false,pair=false;long send=0,recv=0,ms=0,mr=0,aps=0,apr=0;
        for(RTCStats stat:report.getStatsMap().values()){
            Map<String,Object> v=stat.getMembers();
            if("transport".equals(stat.getType())){dtls|="connected".equals(v.get("dtlsState"));send+=counter(v.get("bytesSent"));recv+=counter(v.get("bytesReceived"));
                Object selected=v.get("selectedCandidatePairId");if(selected instanceof String){RTCStats chosen=report.getStatsMap().get(selected);pair|=chosen!=null&&"succeeded".equals(chosen.getMembers().get("state"));}}
            else if("data-channel".equals(stat.getType())){ms+=counter(v.get("messagesSent"));mr+=counter(v.get("messagesReceived"));}
            else if("audio".equals(v.get("kind"))||"audio".equals(v.get("mediaType"))){
                // Aggregate numeric RTP evidence only. No raw stats identity,
                // addresses, track IDs, SSRC, codec secret or user metadata.
                if("outbound-rtp".equals(stat.getType()))aps+=counter(v.get("packetsSent"));
                else if("inbound-rtp".equals(stat.getType()))apr+=counter(v.get("packetsReceived"));
            }
        }
        return new Stats(dtls,pair,send,recv,ms,mr,aps,apr);
    }
    private static long counter(Object n){return n instanceof Number?Math.max(0,((Number)n).longValue()):0;}
    private final class Observer implements PeerConnection.Observer{
        public void onSignalingChange(PeerConnection.SignalingState s){}
        public void onIceConnectionChange(PeerConnection.IceConnectionState s){if(s==PeerConnection.IceConnectionState.FAILED)failAsync(Failure.ICE);}
        public void onConnectionChange(PeerConnection.PeerConnectionState s){safeCallback(()->{
            if(s==PeerConnection.PeerConnectionState.CONNECTED)update(State.CONNECTED);
            else if(s==PeerConnection.PeerConnectionState.CONNECTING)update(State.CONNECTING);
            else if(s==PeerConnection.PeerConnectionState.DISCONNECTED)update(State.DISCONNECTED);
            else if(s==PeerConnection.PeerConnectionState.FAILED)fail(Failure.ICE);
            else if(s==PeerConnection.PeerConnectionState.CLOSED)close();
        });}
        public void onIceConnectionReceivingChange(boolean b){}
        public void onIceGatheringChange(PeerConnection.IceGatheringState s){}
        public void onIceCandidate(IceCandidate candidate){safeCallback(()->{
            try{requireActive();listener.onLocalIce(new Candidate(candidate.sdpMid,candidate.sdpMLineIndex,candidate.sdp));}catch(Exception e){fail(Failure.ICE);}
        });}
        public void onIceCandidatesRemoved(IceCandidate[] c){}
        public void onAddStream(MediaStream stream){}
        public void onRemoveStream(MediaStream stream){}
        public void onDataChannel(DataChannel channel){safeCallback(()->{
            if(testOnly)attachFixture(channel);else{channel.close();channel.dispose();} // no production data channel fallback
        });}
        public void onRenegotiationNeeded(){}
        public void onTrack(RtpTransceiver transceiver){safeCallback(()->{
            if(!video||testOnly)return;
            if(remoteVideo!=null&&remoteSink!=null)remoteVideo.removeSink(remoteSink);remoteVideo=null;
            for(RtpReceiver receiver:peer.getReceivers()){MediaStreamTrack track=receiver.track();if(track instanceof VideoTrack){remoteVideo=(VideoTrack)track;break;}}
            if(remoteVideo!=null&&remoteSink!=null)remoteVideo.addSink(remoteSink);
        });}
    }
    private static class SdpAdapter implements SdpObserver{
        public void onCreateSuccess(SessionDescription s){}public void onSetSuccess(){}
        public void onCreateFailure(String reason){}public void onSetFailure(String reason){}
    }
    /** Test-only actual DTLS SCTP channel; production API never exposes it. */
    interface FixtureReceiver{void onOpen();void onMessage(byte[] bytes);}
    CompletableFuture<Void> fixtureReceiver(FixtureReceiver receiver,boolean createChannel){
        CompletableFuture<Void> result=new CompletableFuture<>();
        post(()->{try{if(!testOnly)throw new SecurityException("No fixture in production");requireActive();fixtureReceiver=receiver;
            if(createChannel){DataChannel.Init init=new DataChannel.Init();init.ordered=true;attachFixture(peer.createDataChannel("loom-local-rtc-fixture",init));}
            result.complete(null);
        }catch(Exception e){result.completeExceptionally(new IOException("RTC fixture unavailable"));}},result);return result;
    }
    private void attachFixture(DataChannel channel){
        if(channel==null||fixtureChannel!=null){if(channel!=null){channel.close();channel.dispose();}return;}
        fixtureChannel=channel;channel.registerObserver(new DataChannel.Observer(){
            public void onBufferedAmountChange(long before){}
            public void onStateChange(){safeCallback(()->{if(channel.state()==DataChannel.State.OPEN&&fixtureReceiver!=null)fixtureReceiver.onOpen();});}
            public void onMessage(DataChannel.Buffer value){
                if(!value.binary||value.data.remaining()>4096)return;byte[] copy=new byte[value.data.remaining()];value.data.slice().get(copy);
                safeCallback(()->{if(fixtureReceiver!=null)fixtureReceiver.onMessage(copy);});
            }
        });
        if(channel.state()==DataChannel.State.OPEN&&fixtureReceiver!=null)fixtureReceiver.onOpen();
    }
    CompletableFuture<Void> fixtureSend(byte[] bytes){
        CompletableFuture<Void> result=new CompletableFuture<>();
        if(bytes==null||bytes.length<1||bytes.length>4096)throw new IllegalArgumentException("Invalid fixture");
        byte[] copy=bytes.clone();
        post(()->{try{requireActive();if(!testOnly||fixtureChannel==null||fixtureChannel.state()!=DataChannel.State.OPEN||fixtureChannel.bufferedAmount()>4096||
                !fixtureChannel.send(new DataChannel.Buffer(ByteBuffer.wrap(copy),true)))throw new IOException("Fixture not connected");result.complete(null);
        }catch(Exception e){result.completeExceptionally(new IOException("Fixture channel unavailable"));}},result);return result;
    }
    private void update(State next){state=next;try{listener.onState(next);}catch(RuntimeException ignored){}}
    private void checkAuthority(){
        if(revoked.get())return;try{if(!authority.active()){fail(Failure.AUTHORIZATION);return;}
            if(microphone&&(!authority.microphoneAllowed()||app.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED))stopMic();
            if(camera&&(!authority.cameraAllowed()||app.checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED))stopCamera();
            if(cleanupFailed)fail(Failure.MEDIA);
        }catch(RuntimeException e){fail(Failure.AUTHORIZATION);}
    }
    private void requireActive(){if(revoked.get()||!authority.active())throw new SecurityException("Call authorization expired");}
    private void post(Runnable action,CompletableFuture<?> future){
        if(revoked.get()){future.completeExceptionally(new IOException("Call closed"));return;}
        try{worker.execute(()->{if(revoked.get()){future.completeExceptionally(new IOException("Call closed"));return;}action.run();});}
        catch(RejectedExecutionException e){future.completeExceptionally(new IOException("Call closed"));}
    }
    private void safeCallback(Runnable callback){
        if(revoked.get())return;try{worker.execute(()->{if(!revoked.get())callback.run();});}catch(RejectedExecutionException ignored){}
    }
    private void failAsync(Failure failure){safeCallback(()->fail(failure));}
    private void fail(Failure failure){if(revoked.get())return;update(State.FAILED);try{listener.onFailure(failure);}catch(RuntimeException ignored){}close();}
    @Override public void close(){
        if(!revoked.compareAndSet(false,true))return;
        try{worker.execute(this::cleanup);}catch(RejectedExecutionException e){stopped.completeExceptionally(new IOException("RTC cleanup unavailable"));}
    }
    /** Owner must await before clearing/replacing enrollment or starting another
     * call. No claim that a void close call instantly completed native cleanup. */
    public CompletableFuture<Void> closed(){return stopped;}
    private void cleanup(){
        try{
            if(negotiation!=null)negotiation.completeExceptionally(new IOException("Call closed"));negotiation=null;
            stopMic();stopCamera();if(remoteVideo!=null&&remoteSink!=null)release(()->remoteVideo.removeSink(remoteSink));
            remoteVideo=null;remoteSink=null;pendingIce.clear();seenIce.clear();localSdp=null;remoteSdp=null;fixtureReceiver=null;
            if(fixtureChannel!=null){release(()->fixtureChannel.unregisterObserver());release(()->fixtureChannel.close());release(()->fixtureChannel.dispose());fixtureChannel=null;}
            if(peer!=null){release(()->peer.setAudioPlayout(false));release(()->peer.setAudioRecording(false));release(()->peer.close());release(()->peer.dispose());peer=null;}
            if(factory!=null){release(()->factory.dispose());factory=null;}
            if(audio!=null){release(()->audio.release());audio=null;}
            if(egl!=null){release(()->egl.release());egl=null;}
            if(cleanupFailed){update(State.FAILED);stopped.completeExceptionally(new IOException("RTC cleanup incomplete"));}
            else{update(State.CLOSED);stopped.complete(null);}
        }finally{worker.shutdownNow();}
    }
    private static boolean hasControls(String s){for(int i=0;i<s.length();i++){char c=s.charAt(i);if(c<32||c==127)return true;}return false;}
    private static boolean validSdp(String s){if(s==null||s.isEmpty()||s.length()>MAX_SDP||s.getBytes(StandardCharsets.UTF_8).length>MAX_SDP)return false;
        for(int i=0;i<s.length();i++){char c=s.charAt(i);if(c<32&&c!='\r'&&c!='\n'&&c!='\t'||c==127)return false;}return true;}
}
