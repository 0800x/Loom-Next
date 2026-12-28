/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.conference

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.livekit.android.ConnectOptions
import io.livekit.android.LiveKit
import io.livekit.android.e2ee.E2EEState
import io.livekit.android.events.RoomEvent
import io.livekit.android.events.collect
import io.livekit.android.room.Room
import io.livekit.android.room.participant.AudioTrackPublishOptions
import io.livekit.android.room.track.LocalAudioTrack
import io.livekit.android.room.track.LocalAudioTrackOptions
import io.livekit.android.room.track.Track
import io.livekit.android.util.LoggingLevel
import io.loom.next.session.ConferenceNodeFixture
import io.loom.next.session.GroupConferenceApi
import kotlinx.coroutines.*
import livekit.LivekitModels
import livekit.org.webrtc.AudioTrackSink
import livekit.org.webrtc.RTCStatsReport
import kotlin.coroutines.resume
import livekit.org.webrtc.audio.JavaAudioDeviceModule
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.*

/** Actual isolated Node + real private SFU + real TURN + original native
 * OpenMLS + actual Android native LiveKit. Test-only deterministic PCM, no
 * mic/camera permission, no audible output, no media UI or production peer. */
@RunWith(AndroidJUnit4::class)
class RealConferenceMediaInstrumentedTest {
    private class Scope:NativeConferenceMedia.Authority {
        val live=AtomicBoolean(true)
        override fun current()=live.get()
        override fun allowsRelay(url:String)=url==ConferenceNodeFixture.RELAY&&live.get()
    }
    private class Tone(private val scope:Scope) {
        val enabled=AtomicBoolean(false)
        val nativeCryptor=AtomicBoolean(false)
        val until=AtomicLong(0)
        val frames=AtomicInteger()
        val recordlessCallbacks=AtomicInteger()
        val unexpectedCapture=AtomicBoolean(false)
        private var position=0L
        fun buffer()=JavaAudioDeviceModule.AudioBufferCallback{data,format,channels,rate,bytesRead,timestamp->
            // Always replace every byte, never forward microphone input.
            val b=data.duplicate().order(ByteOrder.LITTLE_ENDIAN);b.clear()
            while(b.hasRemaining())b.put(0)
            // Exact pinned native recordless path reports original bytesRead=0.
            // Positive bytes imply the capture-path assumption is false; never
            // forward those bytes, permanently suppress synthetic publication.
            if(bytesRead!=0)unexpectedCapture.set(true) else recordlessCallbacks.incrementAndGet()
            if(!unexpectedCapture.get()&&scope.current()&&enabled.get()&&nativeCryptor.get()&&System.nanoTime()<until.get()&&
                (format==AudioFormat.ENCODING_PCM_16BIT||format==AudioFormat.ENCODING_DEFAULT)&&channels in 1..2&&rate in 8000..48000){
                b.clear()
                while(b.remaining()>=2*channels){
                    val v=(5000.0*sin(2.0*PI*1000.0*position/rate)).toInt().toShort()
                    repeat(channels){b.putShort(v)}
                    position++
                }
                frames.incrementAndGet()
            }
            if(timestamp>0)timestamp else System.nanoTime()
        }
    }
    /** Decode callback receives actual PCM after remote native GCM cryptor.
     * Recognize deterministic 1kHz non-private fixture, never persist samples. */
    private class Detector {
        val packets=AtomicInteger()
        val tone=AtomicInteger()
        val sink=AudioTrackSink{data,bits,rate,channels,frames,_->
            if(bits!=16||rate !in 8000..96000||channels !in 1..2||frames !in 40..9600)return@AudioTrackSink
            val b=data.duplicate().order(ByteOrder.LITTLE_ENDIAN);b.clear()
            val n=min(frames,b.remaining()/(channels*2));if(n<40)return@AudioTrackSink
            var energy=0.0;var real=0.0;var imag=0.0
            for(i in 0 until n){
                val v=b.short.toDouble();if(channels==2)b.short
                energy+=v*v;val angle=2*PI*1000*i/rate;real+=v*cos(angle);imag+=v*sin(angle)
            }
            packets.incrementAndGet()
            val rms=sqrt(energy/n)
            if(rms>100&&energy>0&&2*(real*real+imag*imag)/(energy*n)>0.35)tone.incrementAndGet()
        }
    }

    private class Sender(private val app:Context,private val fixture:ConferenceNodeFixture,
                         admission:NativeConferenceMedia.Admission,private val scope:Scope):AutoCloseable {
        val tone=Tone(scope)
        private val secrets=admission.consume(scope)
        private val provider=NativeConferenceMedia.rawProvider(secrets.key).also{secrets.key.fill(0)}
        private val adm=JavaAudioDeviceModule.builder(app).setAudioBufferCallback(tone.buffer()).createAudioDeviceModule().apply{
            setAudioRecordEnabled(false);setMicrophoneMute(true);setSpeakerMute(true)
        }
        private val http=NativeConferenceMedia.guardedHttp(admission.url){scope.current()}
            .newBuilder().sslSocketFactory(fixture.tls.socketFactory,fixture.trustManager).build()
        val room=NativeConferenceMedia.createRoom(app,provider,adm,http)
        private val rtc=NativeConferenceMedia.relayConfig(secrets.servers)
        private val uri=admission.url
        private var track:LocalAudioTrack?=null
        private val eventFailure=AtomicBoolean()
        private var events:Job?=null
        private var closed=false
        suspend fun connect(parent:CoroutineScope){
            events=parent.launch(start=CoroutineStart.UNDISPATCHED){
                room.events.collect { event ->
                    when(event){
                        is RoomEvent.TrackE2EEStateEvent ->
                            if(event.track is LocalAudioTrack&&event.participant.identity?.value==room.localParticipant.identity?.value){
                                if(event.state==E2EEState.OK)tone.nativeCryptor.set(true)
                                else {
                                    val hadOk=tone.nativeCryptor.getAndSet(false)
                                    if(hadOk||event.state!=E2EEState.NEW){tone.enabled.set(false);eventFailure.set(true)}
                                }
                            }
                        is RoomEvent.TrackSubscribed -> {event.track.enabled=false;eventFailure.set(true)}
                        is RoomEvent.Reconnecting,is RoomEvent.FailedToConnect -> eventFailure.set(true)
                        else -> Unit
                    }
                }
            }
            val token=String(secrets.token);secrets.token.fill('\u0000')
            withTimeout(20_000){room.connect(uri.toString(),token,
                ConnectOptions(autoSubscribe=false,iceServers=emptyList(),rtcConfig=rtc,audio=false,video=false,singlePeerConnection=false))}
            assertEquals(Room.State.CONNECTED,room.state);assertTrue(room.e2eeManager?.enabled==true)
            assertFalse(room.localParticipant.isMicrophoneEnabled);assertFalse(room.localParticipant.isCameraEnabled)
            assertTrue(room.localParticipant.trackPublications.isEmpty())
        }
        suspend fun actualRelayPair():Boolean{
            val stats=withTimeout(5000){suspendCancellableCoroutine<RTCStatsReport>{ c ->
                room.getPublisherRTCStats { if(c.isActive)c.resume(it) }
            }}
            val values=stats.statsMap
            return values.values.any { st ->
                if(st.type!="transport"||st.members["dtlsState"]!="connected") false
                else {
                    val pair=values[st.members["selectedCandidatePairId"] as? String]
                    val local=values[pair?.members?.get("localCandidateId") as? String]
                    pair?.members?.get("state")=="succeeded"&&local?.members?.get("candidateType")=="relay"
                }
            }
        }
        fun checkNoUnexpected(){assertFalse("unexpected synthetic sender media/error",eventFailure.get());assertFalse("hardware capture callback observed",tone.unexpectedCapture.get());assertFalse(room.localParticipant.isCameraEnabled)}
        fun renew(receipt:GroupConferenceApi.HeartbeatReceipt,participant:String){
            val p=receipt.call.participant(participant)
            if(p==null||p.presence!=GroupConferenceApi.Presence.CONNECTED||!p.microphone||receipt.call.phase!=GroupConferenceApi.Phase.ACTIVE){
                tone.enabled.set(false);tone.until.set(0);return
            }
            tone.until.set(receipt.receivedAtNanos+TimeUnit.SECONDS.toNanos(8))
        }
        /** Fixture-only AUDIO publication after actual moderator grant and actual
         * SFU permission. Buffer remains all zeros until native cryptor OK. */
        suspend fun publishAfterGrant(){
            val permissions=checkNotNull(room.localParticipant.permissions)
            check(permissions.canPublish&&permissions.canPublishSources==listOf(Track.Source.MICROPHONE))
            check(!permissions.canPublishData&&room.e2eeManager?.enabled==true&&System.nanoTime()<tone.until.get())
            val t=room.localParticipant.createAudioTrack("synthetic-test-tone",
                LocalAudioTrackOptions(noiseSuppression=false,echoCancellation=false,autoGainControl=false,highPassFilter=false,typingNoiseDetection=false))
            track=t;t.start()
            assertTrue(room.localParticipant.publishAudioTrack(t,AudioTrackPublishOptions(dtx=false,red=false,source=Track.Source.MICROPHONE)))
            val p=checkNotNull(room.localParticipant.getTrackPublication(Track.Source.MICROPHONE))
            assertEquals(LivekitModels.Encryption.Type.GCM,p.encryptionType)
        }
        fun enableTone(){check(tone.nativeCryptor.get()&&System.nanoTime()<tone.until.get());tone.enabled.set(true)}
        fun stopTone(){tone.enabled.set(false);tone.until.set(0)}
        override fun close(){
            if(closed)return;closed=true;stopTone();scope.live.set(false)
            events?.cancel();track?.let{it.enabled=false;room.localParticipant.unpublishTrack(it)};track=null
            room.disconnect();check(room.state==Room.State.DISCONNECTED);room.release()
            provider.rtcKeyProvider.dispose();adm.release();http.dispatcher.cancelAll();http.connectionPool.evictAll();http.dispatcher.executorService.shutdown()
            secrets.token.fill('\u0000');secrets.key.fill(0)
        }
    }

    @Test fun actualOriginalMlsSfuTurnEncryptedSyntheticPcmAndDrain()=runBlocking{
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val args=InstrumentationRegistry.getArguments()
        val app=instrumentation.targetContext
        assertNotEquals(PackageManager.PERMISSION_GRANTED,app.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
        assertNotEquals(PackageManager.PERMISSION_GRANTED,app.checkSelfPermission(Manifest.permission.CAMERA))
        assertEquals(ConferenceNodeFixture.ORIGIN,args.getString("loomTestNode"))
        val ca=checkNotNull(args.getString("loomTestCa"))
        LiveKit.loggingLevel=LoggingLevel.OFF;LiveKit.enableWebRTCLogging=false;LiveKit.init(app)
        ConferenceNodeFixture(ConferenceNodeFixture.ORIGIN,ca).use { fixture ->
            val ownerId=fixture.ownerTicket.participantId;val memberId=fixture.memberTicket.participantId
            val ownerScope=Scope();val memberScope=Scope();val detector=Detector()
            val receiverAdmission=NativeConferenceMedia.Admission.prepare(fixture.ownerTicket,fixture.ownerKey,ownerScope)
            val senderAdmission=NativeConferenceMedia.Admission.prepare(fixture.memberTicket,fixture.memberKey,memberScope)
            val receiver=NativeConferenceMedia.openFixture(app,receiverAdmission,ownerScope,NativeConferenceMedia.Listener{},
                NativeConferenceMedia.FixtureObservation(fixture.tls.socketFactory,fixture.trustManager,detector.sink))
            var senderOwned:Sender?=null
            var pendingConnect:Job?=null;var pendingPublish:Job?=null
            try{
                val sender=Sender(app,fixture,senderAdmission,memberScope).also{senderOwned=it}
                val connecting=async(Dispatchers.IO){sender.connect(this@runBlocking)};pendingConnect=connecting
                var memberReceipt:GroupConferenceApi.HeartbeatReceipt?=null
                fun heartbeat(){
                    val a=fixture.owner.heartbeatReceipt(fixture.call.id,ownerId)
                    assertTrue(receiver.applyPolicy(a))
                    val b=fixture.member.heartbeatReceipt(fixture.call.id,memberId)
                    sender.renew(b,memberId);memberReceipt=b
                }
                withTimeout(35_000){
                    while(!connecting.isCompleted||receiver.snapshot.phase!=NativeConferenceMedia.Phase.CONNECTED_MUTED){
                        heartbeat();if(receiver.snapshot.phase==NativeConferenceMedia.Phase.FAILED)fail("Actual receiver connect failed: "+receiver.snapshot.failure)
                        delay(400)
                    }
                    connecting.await()
                }
                // Wait for actual SFU join confirmation/Node's real role projection.
                withTimeout(20_000){
                    while(true){heartbeat()
                        val p=checkNotNull(memberReceipt).call.participant(memberId)
                        if(p!=null&&p.presence==GroupConferenceApi.Presence.CONNECTED&&p.subscribe)break
                        delay(500)
                    }
                }
                assertFalse(checkNotNull(memberReceipt).call.participant(memberId).microphone)
                assertFalse(sender.room.localParticipant.permissions?.canPublish==true)
                assertEquals(0,detector.tone.get());assertEquals(0,sender.tone.frames.get())
                assertTrue(receiver.observeEncryptedAudio(true))
                // Explicit owner grants speaking; no grant inferred from connection.
                fixture.owner.control(fixture.call.id,GroupConferenceApi.Action.ALLOW_SPEAK,memberId,null,null)
                withTimeout(20_000){
                    while(true){heartbeat()
                        val p=checkNotNull(memberReceipt).call.participant(memberId)
                        val sdk=sender.room.localParticipant.permissions
                        if(p!=null&&p.microphone&&sdk?.canPublish==true&&sdk.canPublishSources==listOf(Track.Source.MICROPHONE))break
                        delay(500)
                    }
                }
                val publishing=async(Dispatchers.IO){sender.publishAfterGrant()};pendingPublish=publishing
                withTimeout(20_000){
                    while(!publishing.isCompleted){heartbeat();delay(300)}
                    publishing.await()
                }
                withTimeout(20_000){
                    while(!sender.tone.nativeCryptor.get()){heartbeat();sender.checkNoUnexpected();delay(300)}
                }
                sender.enableTone()
                withTimeout(25_000){
                    while(detector.tone.get()<3||receiver.snapshot.verifiedCryptors<1){
                        heartbeat();sender.checkNoUnexpected()
                        if(receiver.snapshot.phase==NativeConferenceMedia.Phase.FAILED)fail("Actual encrypted receiver failed: "+receiver.snapshot.failure)
                        delay(300)
                    }
                }
                assertTrue(sender.tone.frames.get()>0);assertTrue("Actual recordless native callbacks",sender.tone.recordlessCallbacks.get()>0);assertFalse(sender.tone.unexpectedCapture.get());assertTrue(detector.packets.get()>=3);assertTrue("Actual publisher selected TURN relay and DTLS",sender.actualRelayPair())
                assertFalse(receiver.snapshot.microphone);assertFalse(receiver.snapshot.camera);assertFalse(receiver.snapshot.audiblePlayout)
                // No generated input after actual grant revocation. Original
                // Node must remove member admission and reject its heartbeat.
                sender.stopTone()
                fixture.owner.control(fixture.call.id,GroupConferenceApi.Action.MUTE,memberId,null,null)
                assertFalse(fixture.member.heartbeatReceipt(fixture.call.id,memberId).call.participant(memberId).microphone)
                fixture.owner.control(fixture.call.id,GroupConferenceApi.Action.REMOVE,memberId,null,null)
                assertThrows(Exception::class.java){fixture.member.heartbeatReceipt(fixture.call.id,memberId)}
                ownerScope.live.set(false);receiver.stopAndDrain().get(25,TimeUnit.SECONDS)
                assertTrue(receiver.snapshot.phase in setOf(NativeConferenceMedia.Phase.CLOSED,NativeConferenceMedia.Phase.FAILED))
                sender.close();val after=detector.packets.get();val captureAfter=sender.tone.recordlessCallbacks.get();val generatedAfter=sender.tone.frames.get()
                delay(600);assertEquals(after,detector.packets.get())
                assertEquals("Recordless ADM callbacks after drain",captureAfter,sender.tone.recordlessCallbacks.get())
                assertEquals("Generated PCM after drain",generatedAfter,sender.tone.frames.get())
                assertFalse("Actual hardware capture callback observed",sender.tone.unexpectedCapture.get())
                val marks=Bundle()
                for(k in listOf("LoomConferenceActualSfu","LoomConferenceActualTurn","LoomConferenceMlsExporter","LoomConferenceGcmSyntheticPcm","LoomConferenceGrantRevoked","LoomConferenceDrain","LoomConferenceNoHardwareCapture"))marks.putString(k,"pass")
                instrumentation.sendStatus(0,marks)
            }finally{
                senderOwned?.stopTone();ownerScope.live.set(false);memberScope.live.set(false)
                withContext(NonCancellable){
                    pendingConnect?.cancelAndJoin();pendingPublish?.cancelAndJoin()
                    try{receiver.stopAndDrain().get(25,TimeUnit.SECONDS)}finally{senderOwned?.close();receiverAdmission.close();senderAdmission.close()}
                }
            }
        }
    }
}
