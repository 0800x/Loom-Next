/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.conference

import android.Manifest
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.livekit.android.LiveKit
import io.livekit.android.room.Room
import io.livekit.android.util.LoggingLevel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.URI

/** Actual Android SDK/WebRTC JNI and muted Room resources. No SFU connection,
 * microphone/camera input, frame encryption or transport success claim. */
@RunWith(AndroidJUnit4::class)
class NativeConferenceMediaInstrumentedTest {
    @Test fun actualNativeRawKeyAndMutedRoomWithoutCapture(){
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        assertNotEquals(PackageManager.PERMISSION_GRANTED,app.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
        assertNotEquals(PackageManager.PERMISSION_GRANTED,app.checkSelfPermission(Manifest.permission.CAMERA))
        LiveKit.loggingLevel=LoggingLevel.OFF
        LiveKit.enableWebRTCLogging=false
        LiveKit.init(app)
        val raw=ByteArray(32){(0x80+it).toByte()}
        val different=raw.clone().apply{this[7]=(this[7].toInt() xor 1).toByte()}
        val a=NativeConferenceMedia.rawProvider(raw)
        val b=NativeConferenceMedia.rawProvider(raw)
        val c=NativeConferenceMedia.rawProvider(different)
        try{
            val ak=a.rtcKeyProvider.exportSharedKey(0)
            val bk=b.rtcKeyProvider.exportSharedKey(0)
            val ck=c.rtcKeyProvider.exportSharedKey(0)
            try{assertTrue(ak.isNotEmpty());assertArrayEquals(ak,bk);assertFalse(ak.contentEquals(ck))}
            finally{ak.fill(0);bk.fill(0);ck.fill(0)}
            val adm=NativeConferenceMedia.mutedAudio(app)
            val http=NativeConferenceMedia.guardedHttp(URI.create("wss://127.0.0.1:18483/conference")){false}
            var room:Room?=null
            try{
                room=NativeConferenceMedia.createRoom(app,a,adm,http)
                assertEquals(Room.State.DISCONNECTED,room.state)
                assertFalse(room.localParticipant.isMicrophoneEnabled)
                assertFalse(room.localParticipant.isCameraEnabled)
                assertTrue(room.localParticipant.trackPublications.isEmpty())
                assertNotNull(room.e2eeOptions)
                assertSame(a,room.e2eeOptions!!.keyProvider)
            }finally{
                room?.release();adm.release();http.dispatcher.cancelAll();http.connectionPool.evictAll();http.dispatcher.executorService.shutdown()
            }
        }finally{
            a.rtcKeyProvider.dispose();b.rtcKeyProvider.dispose();c.rtcKeyProvider.dispose();raw.fill(0);different.fill(0)
        }
    }
}
