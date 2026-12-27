/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.conference

import android.content.Context
import android.content.pm.ApplicationInfo
import io.livekit.android.AudioOptions
import io.livekit.android.ConnectOptions
import io.livekit.android.LiveKit
import io.livekit.android.LiveKitOverrides
import io.livekit.android.RoomOptions
import io.livekit.android.audio.NoAudioHandler
import io.livekit.android.e2ee.BaseKeyProvider
import io.livekit.android.e2ee.E2EEOptions
import io.livekit.android.e2ee.E2EEState
import io.livekit.android.e2ee.KeyProviderKeySize
import io.livekit.android.events.RoomEvent
import io.livekit.android.events.collect
import io.livekit.android.room.Room
import io.livekit.android.room.network.ReconnectContext
import io.livekit.android.room.network.ReconnectPolicy
import io.livekit.android.room.track.RemoteTrackPublication
import io.livekit.android.room.track.RemoteAudioTrack
import io.livekit.android.room.track.Track
import io.livekit.android.util.LoggingLevel
import io.loom.next.session.GroupConferenceApi
import kotlinx.coroutines.*
import livekit.LivekitModels
import livekit.org.webrtc.FrameCryptorKeyDerivationAlgorithm
import livekit.org.webrtc.AudioTrackSink
import livekit.org.webrtc.PeerConnection
import livekit.org.webrtc.audio.JavaAudioDeviceModule
import okhttp3.OkHttpClient
import java.net.Proxy
import java.net.URI
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration

/**
 * Isolated genuine LiveKit native transport candidate. No app UI, no mic,
 * camera, audible playout, video renderer or data publication in this slice.
 * Caller must supply the actual custody-derived exact room MLS exporter, an
 * admitted ticket and live authorization; no default/public STUN fallback.
 *
 * A valid SDK connection is transport only, never proof of encrypted media.
 * Explicit receive-observation may subscribe to current verified GCM Opus
 * tracks, with speaker permanently muted. Actual cryptor state is reported
 * separately. No fake connected/received states and no automatic reconnect.
 */
class NativeConferenceMedia private constructor(
    private val app: Context,
    private val admission: Admission,
    private val authority: Authority,
    private val listener: Listener,
    private val fixture:FixtureObservation?=null
) : AutoCloseable {
    enum class Phase { CONNECTING, CONNECTED_MUTED, CLOSED, FAILED, CLEANUP_UNCONFIRMED }
    enum class Failure { NONE, AUTHORIZATION, ICE_APPROVAL, TRANSPORT, ENCRYPTION, UNEXPECTED_TRACK, CLEANUP }
    data class Snapshot(val phase: Phase, val failure: Failure, val verifiedCryptors: Int,
                        val microphone: Boolean = false, val camera: Boolean = false,
                        val audiblePlayout: Boolean = false)
    interface Authority {
        /** Generation and exact enrollment scope, safe to query cross-thread. */
        fun current(): Boolean
        /** Already explicitly approved exact TURN URL, not a new network grant. */
        fun allowsRelay(url: String): Boolean
    }
    fun interface Listener { fun changed(snapshot: Snapshot) }
    /** Internal debug-only loopback test seam, not an app media API. */
    internal class FixtureObservation(val tls:SSLSocketFactory,val trust:X509TrustManager,val sink:AudioTrackSink)
    private data class Lease(val call: GroupConferenceApi.Call, val received:Long, val until: Long)
    private data class RelayMaterial(val urls: List<String>, val user: CharArray, val key: CharArray) {
        fun wipe(){user.fill('\u0000');key.fill('\u0000')}
    }
    /**
     * Transfer secret ownership on the actual enrollment/custody worker.
     * Ticket is one-shot. Input MLS exporter is destroyed on success/failure.
     * No token or key getters, UI projection, persistence or logs.
     */
    class Admission private constructor(
        internal val call: GroupConferenceApi.Call,
        internal val participant: GroupConferenceApi.Participant,
        internal val url: URI,
        internal val expires: Long,
        private var token: CharArray?,
        private var key: ByteArray?,
        private var relays: List<RelayMaterial>?
    ) : AutoCloseable {
        private val consumed = AtomicBoolean()
        internal val approvedUrls: Set<String> = relays?.flatMap { it.urls }?.toSet() ?: emptySet()
        internal data class Secrets(val token: CharArray, val key: ByteArray, val servers: List<PeerConnection.IceServer>)
        internal fun consume(authority: Authority): Secrets = synchronized(this) {
            check(consumed.compareAndSet(false,true) && authority.current() && System.currentTimeMillis() < expires)
            val t=checkNotNull(token); val k=checkNotNull(key); val material=checkNotNull(relays)
            try {
                check(material.isNotEmpty() && material.all { r -> r.urls.isNotEmpty() && r.urls.all(authority::allowsRelay) })
                val servers=material.map { r ->
                    PeerConnection.IceServer.builder(r.urls).setUsername(String(r.user)).setPassword(String(r.key)).createIceServer()
                }
                token=null;key=null;Secrets(t,k,servers)
            } finally { material.forEach(RelayMaterial::wipe);relays=null }
        }
        override fun close()=synchronized(this){token?.fill('\u0000');key?.fill(0);relays?.forEach(RelayMaterial::wipe);token=null;key=null;relays=null}
        companion object {
            @JvmStatic fun prepare(ticket: GroupConferenceApi.Ticket, exporter: ByteArray, authority: Authority): Admission {
                var token: CharArray?=null
                val relays=mutableListOf<RelayMaterial>()
                try {
                    check(exporter.size==32 && authority.current())
                    check(ticket.call.phase==GroupConferenceApi.Phase.ACTIVE && System.currentTimeMillis()<ticket.expiresAtMillis)
                    val own=checkNotNull(ticket.call.participant(ticket.participantId))
                    check(ticket.relays.isNotEmpty())
                    for(r in ticket.relays){
                        check(r.urls.isNotEmpty()&&r.urls.all(authority::allowsRelay))
                        val user=r.username();var secret:CharArray?=null
                        try{secret=r.credential();relays+=RelayMaterial(r.urls.toList(),user,secret)}
                        catch(t:Throwable){user.fill('\u0000');secret?.fill('\u0000');throw t}
                    }
                    token=ticket.takeToken()
                    check(authority.current())
                    return Admission(ticket.call,own,ticket.primary,ticket.expiresAtMillis,token,exporter.clone(),relays.toList())
                } catch(t:Throwable){token?.fill('\u0000');relays.forEach(RelayMaterial::wipe);throw IllegalStateException("Conference admission unavailable")}
                finally{exporter.fill(0);ticket.close()}
            }
        }
    }

    private val dispatcher=Executors.newSingleThreadExecutor{r->Thread(r,"Loom isolated conference").apply{isDaemon=true}}.asCoroutineDispatcher()
    private val root=SupervisorJob()
    private val scope=CoroutineScope(dispatcher+root)
    private val retired=AtomicBoolean()
    private val receiveObservation=AtomicBoolean()
    private val lease=AtomicReference(System.nanoTime().let{Lease(admission.call,it,it+AUTH_NS)})
    private val terminal=AtomicReference(Failure.NONE)
    private val drain=CompletableFuture<Void>()
    private val current=AtomicReference(Snapshot(Phase.CONNECTING,Failure.NONE,0))
    val snapshot:Snapshot get()=current.get()
    private val requested=HashSet<String>()
    private val pendingUnsubscribe=HashMap<String,Long>()
    private val cryptors=HashSet<String>()
    private val fixtureSinks=HashMap<String,Pair<RemoteAudioTrack,AudioTrackSink>>()
    private var nativeRoom:Room?=null
    private var eventJob:Job?=null
    private var watchdog:Job?=null
    
    private fun emit(phase:Phase,failure:Failure=Failure.NONE){
        val s=Snapshot(phase,failure,cryptors.size)
        current.set(s);try{listener.changed(s)}catch(_:RuntimeException){}
    }
    private fun isAuthorized():Boolean=try{!retired.get()&&authority.current()&&admission.approvedUrls.isNotEmpty()&&admission.approvedUrls.all(authority::allowsRelay)&&System.nanoTime()<lease.get().until}catch(_:RuntimeException){false}
    private fun requireCurrent(){if(!isAuthorized())throw SecurityException("Conference authorization retired")}
    private fun retire(failure:Failure){if(failure!=Failure.NONE)terminal.compareAndSet(Failure.NONE,failure);retired.set(true);receiveObservation.set(false);root.cancel()}
    /** Only an actual fresh signed heartbeat receipt may renew the
     * watchdog. Replaying a cached Call or old receipt is not authorization. */
    fun applyPolicy(receipt:GroupConferenceApi.HeartbeatReceipt):Boolean{
        while(true){
            val before=lease.get();val call=receipt.call;val now=System.nanoTime()
            val own=call.participant(admission.participant.id)
            if(!isAuthorized()||receipt.participantId!=admission.participant.id||receipt.receivedAtNanos<=before.received||
                receipt.receivedAtNanos>now||now-receipt.receivedAtNanos>TimeUnit.SECONDS.toNanos(2)||
                call.id!=admission.call.id||call.groupId!=admission.call.groupId||call.epoch!=admission.call.epoch||
                call.phase!=GroupConferenceApi.Phase.ACTIVE||call.revision<before.call.revision||own==null||
                own.accountId!=admission.participant.accountId||own.deviceId!=admission.participant.deviceId||own.role!=admission.participant.role){
                retire(Failure.AUTHORIZATION);return false
            }
            if(lease.compareAndSet(before,Lease(call,receipt.receivedAtNanos,receipt.receivedAtNanos+AUTH_NS)))return true
        }
    }
    /** Explicit observation only: admitted encrypted Opus receive path,
     * no audible output, no camera renderer. No call UI in this module. */
    fun observeEncryptedAudio(enabled:Boolean):Boolean{
        if(!isAuthorized()||snapshot.phase!=Phase.CONNECTED_MUTED)return false
        receiveObservation.set(enabled)
        return true
    }
    private fun allowed(p:RemoteTrackPublication,participantId:String?):Boolean{
        val state=lease.get().call
        val me=state.participant(admission.participant.id)
        val sender=participantId?.let(state::participant)
        return isAuthorized()&&receiveObservation.get()&&me?.presence==GroupConferenceApi.Presence.CONNECTED&&me.subscribe&&
            sender?.presence==GroupConferenceApi.Presence.CONNECTED&&sender.microphone&&
            p.source==Track.Source.MICROPHONE&&p.kind==Track.Kind.AUDIO&&p.mimeType?.lowercase(java.util.Locale.ROOT)=="audio/opus"&&
            p.encryptionType==LivekitModels.Encryption.Type.GCM
    }
    private fun reconcile(r:Room){
        requireCurrent()
        if(r.localParticipant.trackPublications.isNotEmpty()||r.localParticipant.isMicrophoneEnabled||r.localParticipant.isCameraEnabled){
            retire(Failure.UNEXPECTED_TRACK);return
        }
        val present=HashSet<String>()
        for((_,peer) in r.remoteParticipants){
            for(p in peer.trackPublications.values){
                if(p !is RemoteTrackPublication)continue
                val want=allowed(p,peer.identity?.value)
                present.add(p.sid)
                if(want&&requested.add(p.sid)){pendingUnsubscribe.remove(p.sid);p.setSubscribed(true)}
                else if(!want&&requested.remove(p.sid)){p.track?.enabled=false;p.setSubscribed(false);cryptors.remove(p.sid);pendingUnsubscribe[p.sid]=System.nanoTime()}
                // Intentional unsubscribe may need a short server round trip.
                // All output remains muted and tracks disabled; unsolicited
                // delivery or unconfirmed removal fails closed.
                if(!want&&p.track!=null){
                    p.track?.enabled=false
                    val since=pendingUnsubscribe[p.sid]
                    if(since==null||System.nanoTime()-since>TimeUnit.SECONDS.toNanos(2)){p.setSubscribed(false);retire(Failure.UNEXPECTED_TRACK);return}
                }else if(p.track==null&&!want)pendingUnsubscribe.remove(p.sid)
            }
        }
        requested.retainAll(present);cryptors.retainAll(present);pendingUnsubscribe.keys.retainAll(present)
    }
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun start(){
        scope.launch(start=CoroutineStart.ATOMIC){
            var provider:BaseKeyProvider?=null
            var adm:JavaAudioDeviceModule?=null
            var http:OkHttpClient?=null
            var secrets:Admission.Secrets?=null
            var cleanupError=false
            try{
                requireCurrent()
                secrets=admission.consume(authority)
                requireCurrent()
                LiveKit.loggingLevel=LoggingLevel.OFF
                LiveKit.enableWebRTCLogging=false
                LiveKit.init(app)
                provider=rawProvider(secrets.key)
                secrets.key.fill(0)
                adm=mutedAudio(app)
                http=guardedHttp(admission.url){isAuthorized()}
                fixture?.let { f -> http=checkNotNull(http).newBuilder().sslSocketFactory(f.tls,f.trust).build() }
                val r=createRoom(app,provider,adm,checkNotNull(http))
                nativeRoom=r
                eventJob=scope.launch(start=CoroutineStart.UNDISPATCHED){
                    r.events.collect { event ->
                        when(event){
                            is RoomEvent.Reconnecting,is RoomEvent.FailedToConnect -> retire(Failure.TRANSPORT)
                            is RoomEvent.Disconnected -> if(!retired.get())retire(Failure.TRANSPORT)
                            is RoomEvent.TrackSubscribed -> {
                                val p=event.publication as? RemoteTrackPublication
                                if(p==null||!requested.contains(p.sid)||!allowed(p,event.participant.identity?.value)){
                                    event.track.enabled=false;p?.setSubscribed(false);retire(Failure.UNEXPECTED_TRACK)
                                }
                            }
                            is RoomEvent.TrackUnsubscribed -> {
                                requested.remove(event.publications.sid);cryptors.remove(event.publications.sid);pendingUnsubscribe.remove(event.publications.sid)
                                fixtureSinks.remove(event.publications.sid)?.let{(track,sink)->track.removeSink(sink)}
                            }
                            is RoomEvent.TrackE2EEStateEvent -> {
                                val p=event.publication as? RemoteTrackPublication
                                if(p==null||!requested.contains(p.sid)||!allowed(p,event.participant.identity?.value)){
                                    event.track.enabled=false;retire(Failure.UNEXPECTED_TRACK)
                                }else when(event.state){
                                    E2EEState.OK -> {
                                        cryptors.add(p.sid)
                                        val f=fixture;val track=event.track as? RemoteAudioTrack
                                        if(f!=null&&track!=null&&!fixtureSinks.containsKey(p.sid)){
                                            val observer=AudioTrackSink{buffer,bits,rate,channels,frames,time->
                                                if(isAuthorized()&&receiveObservation.get())f.sink.onData(buffer,bits,rate,channels,frames,time)
                                            }
                                            track.addSink(observer);fixtureSinks[p.sid]=track to observer
                                        }
                                    }
                                    E2EEState.NEW -> cryptors.remove(p.sid)
                                    else -> {event.track.enabled=false;cryptors.remove(p.sid);retire(Failure.ENCRYPTION)}
                                }
                            }
                            else -> Unit
                        }
                    }
                }
                watchdog=scope.launch {
                    while(isActive){delay(250);if(!isAuthorized()){retire(Failure.AUTHORIZATION);break}}
                }
                // Non-empty override is mandatory. Exact SDK otherwise adds
                // server-provided or default public STUN. Relay-only prevents
                // direct host or arbitrary SFU ICE candidate network egress.
                val rtc=relayConfig(secrets.servers)
                val token=String(secrets.token);secrets.token.fill('\u0000')
                withTimeout(20_000){r.connect(admission.url.toString(),token,
                    ConnectOptions(autoSubscribe=false,iceServers=emptyList(),rtcConfig=rtc,
                        audio=false,video=false,singlePeerConnection=false))}
                requireCurrent()
                if(r.state!=Room.State.CONNECTED||r.name!="gc_"+admission.call.id||
                    r.localParticipant.identity?.value!=admission.participant.id||r.e2eeManager?.enabled!=true)
                    throw SecurityException("Conference identity/encryption mismatch")
                emit(Phase.CONNECTED_MUTED)
                while(isActive){
                    requireCurrent()
                    if(r.state!=Room.State.CONNECTED||r.e2eeManager?.enabled!=true)throw SecurityException("Conference transport lost")
                    reconcile(r)
                    if(retired.get())break
                    if(snapshot.verifiedCryptors!=cryptors.size)emit(Phase.CONNECTED_MUTED)
                    delay(200)
                }
            }catch(_:CancellationException){
                if(!retired.get())terminal.compareAndSet(Failure.NONE,Failure.TRANSPORT)
            }catch(_:SecurityException){terminal.compareAndSet(Failure.NONE,Failure.AUTHORIZATION)}
            catch(_:Throwable){terminal.compareAndSet(Failure.NONE,Failure.TRANSPORT)}
            finally{
                retired.set(true);receiveObservation.set(false)
                withContext(NonCancellable){
                    try{eventJob?.cancelAndJoin();watchdog?.cancelAndJoin()}catch(_:Throwable){cleanupError=true}
                    secrets?.token?.fill('\u0000');secrets?.key?.fill(0);admission.close()
                    // Must prove SDK close before disposing externally-owned
                    // native key/ADM resources. Failure retains drain blocker.
                    val r=nativeRoom
                    try{for((track,sink) in fixtureSinks.values)track.removeSink(sink);fixtureSinks.clear()}catch(_:Throwable){cleanupError=true}
                    try{r?.disconnect();if(r!=null&&r.state!=Room.State.DISCONNECTED)throw IllegalStateException();r?.release();nativeRoom=null}
                    catch(_:Throwable){cleanupError=true}
                    if(nativeRoom==null){
                        try{provider?.rtcKeyProvider?.dispose()}catch(_:Throwable){cleanupError=true}
                        try{adm?.release()}catch(_:Throwable){cleanupError=true}
                    }
                    try{http?.dispatcher?.cancelAll();http?.connectionPool?.evictAll();http?.dispatcher?.executorService?.shutdown()}catch(_:Throwable){cleanupError=true}
                    requested.clear();cryptors.clear();pendingUnsubscribe.clear()
                    if(cleanupError){emit(Phase.CLEANUP_UNCONFIRMED,Failure.CLEANUP);drain.completeExceptionally(IllegalStateException("Conference native cleanup unconfirmed"))}
                    else{val failure=terminal.get();emit(if(failure==Failure.NONE)Phase.CLOSED else Phase.FAILED,failure);drain.complete(null)}
                }
                root.cancel();dispatcher.close()
            }
        }
    }
    fun stopAndDrain():CompletableFuture<Void>{retire(Failure.NONE);return drain}
    override fun close(){stopAndDrain()}

    companion object{
        private val AUTH_NS=TimeUnit.SECONDS.toNanos(8)
        @JvmStatic fun open(context:Context,admission:Admission,authority:Authority,listener:Listener):NativeConferenceMedia{
            val media=NativeConferenceMedia(context.applicationContext,admission,authority,listener)
            media.start();return media
        }
        /** Debug test app only, exact dedicated loopback gateway + test CA.
         * Production open() never accepts TLS overrides or a PCM sink. */
        internal fun openFixture(context:Context,admission:Admission,authority:Authority,listener:Listener,fixture:FixtureObservation):NativeConferenceMedia{
            val app=context.applicationContext
            require(app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE!=0)
            require(admission.url.toString()=="wss://127.0.0.1:18483/conference")
            require(admission.approvedUrls==setOf("turn:10.0.2.2:17882?transport=udp"))
            return NativeConferenceMedia(app,admission,authority,listener,fixture).also{it.start()}
        }
        /** Original Flutter raw bytes, not the SDK String/UTF-8 setter. */
        internal fun rawProvider(key:ByteArray):BaseKeyProvider{
            require(key.size==32)
            val provider=BaseKeyProvider(ratchetSalt="LKFrameEncryptionKey",uncryptedMagicBytes="",ratchetWindowSize=0,
                enableSharedKey=true,failureTolerance=0,keyRingSize=1,discardFrameWhenCryptorNotReady=true,
                keyDerivationAlgorithm=FrameCryptorKeyDerivationAlgorithm.PBKDF2,keySize=KeyProviderKeySize.BITS_128)
            try{check(provider.rtcKeyProvider.setSharedKey(0,key));return provider}
            catch(t:Throwable){provider.rtcKeyProvider.dispose();throw IllegalStateException("Conference key provider unavailable")}
        }
        internal fun mutedAudio(app:Context):JavaAudioDeviceModule{
            val adm=JavaAudioDeviceModule.builder(app).createAudioDeviceModule()
            try{adm.setAudioRecordEnabled(false);adm.setMicrophoneMute(true);adm.setSpeakerMute(true);return adm}
            catch(t:Throwable){adm.release();throw IllegalStateException("Muted conference audio unavailable")}
        }
        internal fun createRoom(app:Context,provider:BaseKeyProvider,adm:JavaAudioDeviceModule,http:OkHttpClient):Room{
            val options=RoomOptions(adaptiveStream=false,dynacast=false,
                e2eeOptions=E2EEOptions(provider,LivekitModels.Encryption.Type.GCM),
                reconnectPolicy=object:ReconnectPolicy{
                    override fun getNextRetryDelay(context:ReconnectContext):Duration?=null
                })
            return LiveKit.create(app,options,LiveKitOverrides(okHttpClient=http,
                audioOptions=AudioOptions(audioHandler=NoAudioHandler(),audioDeviceModule=adm,
                    disableCommunicationModeWorkaround=true,disableAudioPrewarming=true)))
        }
        private suspend fun connectRoom(room:Room,url:URI,rawToken:CharArray,rtc:PeerConnection.RTCConfiguration){
            val token=String(rawToken);rawToken.fill(' ')
            withTimeout(20_000){room.connect(url.toString(),token,
                ConnectOptions(autoSubscribe=false,iceServers=emptyList(),rtcConfig=rtc,
                    audio=false,video=false,singlePeerConnection=false))}
        }
        internal fun relayConfig(servers:List<PeerConnection.IceServer>):PeerConnection.RTCConfiguration{
            require(servers.isNotEmpty()&&servers.size<=8)
            return PeerConnection.RTCConfiguration(servers).apply{
                iceTransportsType=PeerConnection.IceTransportsType.RELAY
                sdpSemantics=PeerConnection.SdpSemantics.UNIFIED_PLAN
                continualGatheringPolicy=PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            }
        }
        internal fun guardedHttp(uri:URI,live:()->Boolean):OkHttpClient{
            require(uri.scheme=="wss"&&uri.rawUserInfo==null&&uri.rawFragment==null&&uri.rawQuery==null&&
                uri.host!=null&&uri.rawPath=="/conference")
            val host=uri.host.lowercase(java.util.Locale.ROOT)
            val port=if(uri.port==-1)443 else uri.port
            // No regional LiveKit Cloud discovery or arbitrary HTTPS requests.
            require(!host.endsWith(".livekit.cloud")&&host!="livekit.cloud")
            return OkHttpClient.Builder().proxy(Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
                .connectTimeout(10,TimeUnit.SECONDS).readTimeout(20,TimeUnit.SECONDS)
                .addInterceptor{chain->
                    val req=chain.request();val u=req.url
                    if(!live()||!u.isHttps||u.host.lowercase(java.util.Locale.ROOT)!=host||u.port!=port||
                        u.username.isNotEmpty()||u.password.isNotEmpty()||u.fragment!=null||
                        u.encodedPath !in setOf("/conference/rtc","/conference/rtc/validate")||
                        "access_token" in u.queryParameterNames)throw java.io.IOException("Conference signaling origin rejected")
                    chain.proceed(req)
                }.build()
        }
    }
}
