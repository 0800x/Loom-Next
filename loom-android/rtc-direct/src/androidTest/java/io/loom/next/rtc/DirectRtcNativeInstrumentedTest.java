package io.loom.next.rtc;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;

/** Actual relocated native WebRTC local DTLS/SCTP, with no microphone, camera, STUN or TURN. */
@RunWith(AndroidJUnit4.class)
public final class DirectRtcNativeInstrumentedTest {
    private static final class Auth implements DirectRtcPeer.Authority {
        final AtomicBoolean live=new AtomicBoolean(true);
        public boolean active(){return live.get();}
        public boolean allowIceEndpoint(String url){return false;}
        public boolean microphoneAllowed(){return true;}
        public boolean cameraAllowed(){return true;}
    }
    private static final class Events implements DirectRtcPeer.Listener, DirectRtcPeer.FixtureReceiver {
        final BlockingQueue<DirectRtcPeer.Candidate> ice=new ArrayBlockingQueue<>(256);
        final BlockingQueue<byte[]> messages=new ArrayBlockingQueue<>(8);
        final CountDownLatch open=new CountDownLatch(1);
        volatile DirectRtcPeer.Failure failure;
        public void onLocalIce(DirectRtcPeer.Candidate c){if(!ice.offer(c))throw new AssertionError("ICE bound exceeded");}
        public void onState(DirectRtcPeer.State state){}
        public void onFailure(DirectRtcPeer.Failure f){failure=f;}
        public void onOpen(){open.countDown();}
        public void onMessage(byte[] bytes){messages.add(bytes);}
    }
    @Test public void actualLocalNativeDtlsSctpAndAuthorizationRevocation() throws Exception {
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertNotEquals(PackageManager.PERMISSION_GRANTED,context.checkSelfPermission(Manifest.permission.RECORD_AUDIO));
        assertNotEquals(PackageManager.PERMISSION_GRANTED,context.checkSelfPermission(Manifest.permission.CAMERA));
        Auth aa=new Auth(),ba=new Auth();Events ae=new Events(),be=new Events();
        DirectRtcPeer a=null,b=null;
        try{
            a=get(DirectRtcPeer.openLocalFixture(context,aa,ae));
            b=get(DirectRtcPeer.openLocalFixture(context,ba,be));
            deny(a.microphone(true));deny(a.camera(true));deny(b.playout(true));
            assertFalse(a.captureActive());assertFalse(b.captureActive());
            get(a.fixtureReceiver(ae,true));get(b.fixtureReceiver(be,false));
            DirectRtcPeer.Description offer=get(a.createOffer());
            assertTrue(offer.offer);assertTrue(offer.sdp.contains("a=fingerprint:"));
            DirectRtcPeer.Description answer=get(b.answerRaw(offer.sdp));
            assertFalse(answer.offer);get(a.applyAnswerRaw(answer.sdp));
            long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(35);
            while(System.nanoTime()<end){
                DirectRtcPeer.Candidate c;
                while((c=ae.ice.poll())!=null)get(b.addIceRaw(c));
                while((c=be.ice.poll())!=null)get(a.addIceRaw(c));
                assertNull(ae.failure);assertNull(be.failure);
                if(a.state()==DirectRtcPeer.State.CONNECTED&&b.state()==DirectRtcPeer.State.CONNECTED&&ae.open.getCount()==0&&be.open.getCount()==0)break;
                Thread.sleep(25);
            }
            assertEquals(DirectRtcPeer.State.CONNECTED,a.state());assertEquals(DirectRtcPeer.State.CONNECTED,b.state());
            assertEquals(0,ae.open.getCount());assertEquals(0,be.open.getCount());
            byte[] one="Loom RTC native / سلام".getBytes(StandardCharsets.UTF_8),two="actual reverse ciphertext transport".getBytes(StandardCharsets.UTF_8);
            get(a.fixtureSend(one));assertArrayEquals(one,be.messages.poll(10,TimeUnit.SECONDS));
            get(b.fixtureSend(two));assertArrayEquals(two,ae.messages.poll(10,TimeUnit.SECONDS));
            io.loom.next.session.CallVerification av=get(a.verification()),bv=get(b.verification());
            assertNotNull(av);assertNotNull(bv);assertEquals(av.digits,bv.digits);assertEquals(av.emoji,bv.emoji);
            DirectRtcPeer.Stats as=get(a.stats()),bs=get(b.stats());
            for(DirectRtcPeer.Stats stats:new DirectRtcPeer.Stats[]{as,bs}){
                assertTrue(stats.dtlsConnected);assertTrue(stats.selectedPairSucceeded);
                assertTrue(stats.bytesSent>0);assertTrue(stats.bytesReceived>0);
                assertTrue(stats.messagesSent>0);assertTrue(stats.messagesReceived>0);
            }
            aa.live.set(false);get(a.closed());assertEquals(DirectRtcPeer.State.CLOSED,a.state());
            assertEquals(DirectRtcPeer.Failure.AUTHORIZATION,ae.failure);assertFalse(a.captureActive());deny(a.fixtureSend(one));
            b.close();get(b.closed());assertEquals(DirectRtcPeer.State.CLOSED,b.state());assertFalse(b.captureActive());
            Bundle markers=new Bundle();markers.putString("LoomRtcActualDtlsSctp","pass");markers.putString("LoomRtcActualIcePair","pass");
            markers.putString("LoomRtcSdpFingerprint","pass");markers.putString("LoomRtcNoCapture","pass");markers.putString("LoomRtcRevocationBarrier","pass");
            InstrumentationRegistry.getInstrumentation().sendStatus(0,markers);
        }finally{
            if(a!=null){a.close();get(a.closed());}
            if(b!=null){b.close();get(b.closed());}
        }
    }
    private static <T>T get(CompletableFuture<T> f)throws Exception{return f.get(20,TimeUnit.SECONDS);}
    private static void deny(CompletableFuture<?> f)throws Exception{
        try{get(f);fail("Unauthorized action unexpectedly accepted");}catch(ExecutionException expected){}
    }
}
