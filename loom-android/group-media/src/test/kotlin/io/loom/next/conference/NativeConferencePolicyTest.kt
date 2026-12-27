package io.loom.next.conference
import livekit.org.webrtc.PeerConnection
import okhttp3.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.URI
import java.util.concurrent.atomic.AtomicInteger

class NativeConferencePolicyTest {
    @Test fun rejectsEmptyIceAndForcesApprovedRelay(){
        assertThrows(IllegalArgumentException::class.java){NativeConferenceMedia.relayConfig(emptyList())}
        val relay=PeerConnection.IceServer.builder("turn:127.0.0.1:3478?transport=udp")
            .setUsername("test-only").setPassword("never-operational").createIceServer()
        val config=NativeConferenceMedia.relayConfig(listOf(relay))
        assertEquals(PeerConnection.IceTransportsType.RELAY,config.iceTransportsType)
        assertEquals(listOf(relay),config.iceServers)
    }
    @Test fun rejectsUnapprovedOriginPathAndRetiredBeforeDns(){
        val dns=AtomicInteger()
        val client=NativeConferenceMedia.guardedHttp(URI.create("wss://127.0.0.1:18483/conference")){true}
            .newBuilder().dns(object:Dns{override fun lookup(hostname:String):List<java.net.InetAddress>{dns.incrementAndGet();throw AssertionError("Unexpected DNS")}}).build()
        try{
            for(url in listOf("https://external.invalid/conference/rtc","http://127.0.0.1:18483/conference/rtc",
                "https://127.0.0.1:18484/conference/rtc","https://127.0.0.1:18483/rtc",
                "https://127.0.0.1:18483/conference/rtc?access_token=secret")){
                val failure=assertThrows(IOException::class.java){client.newCall(Request.Builder().url(url).build()).execute().close()}
                assertEquals("Conference signaling origin rejected",failure.message)
            }
            assertEquals(0,dns.get())
        }finally{client.dispatcher.cancelAll();client.connectionPool.evictAll();client.dispatcher.executorService.shutdown()}
        val retired=NativeConferenceMedia.guardedHttp(URI.create("wss://127.0.0.1:18483/conference")){false}
        try{
            assertThrows(IOException::class.java){retired.newCall(Request.Builder().url("https://127.0.0.1:18483/conference/rtc").build()).execute().close()}
        }finally{retired.dispatcher.executorService.shutdown()}
    }
}
