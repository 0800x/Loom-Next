/* SPDX-License-Identifier: GPL-3.0-only */
package org.telegram.ui;

import android.Manifest;
import android.content.DialogInterface;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.util.Base64;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.espresso.UiController;
import androidx.test.espresso.ViewAction;
import androidx.test.espresso.ViewInteraction;
import io.loom.next.auth.AccountIdentity;
import io.loom.next.auth.DeviceBundle;
import io.loom.next.auth.RecoveryPhrase;
import io.loom.next.auth.VerifiedDevice;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.rtc.DirectRtcPeer;
import io.loom.next.session.AccountApi;
import io.loom.next.session.ChatApi;
import io.loom.next.session.CallVerification;
import io.loom.next.session.DirectCallSignalApi;
import io.loom.next.transport.NodeTransport;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.telegram.messenger.BuildConfig;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.web.R;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.voip.VoIPToggleButton;
import java.io.ByteArrayInputStream;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.*;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.ViewMatchers.*;
import static org.hamcrest.Matchers.*;
import static org.junit.Assert.*;

/** Actual user entry point: genuine launcher, login, contact pin, original
 * chat header call action, explicit ICE review, original VoIPFragment,
 * actual Node signed signaling and real native audio RTP on emulator only.
 * No host coordinator invocation or synthetic RTC/SDP/callback in test. */
@RunWith(AndroidJUnit4.class)
public final class LoomTelegramCallEndToEndTest {
    private static final String ORIGIN="https://127.0.0.1:17483",PASSWORD="disposable-call-ui-password-42",PEER_NAME="CI direct call peer";
    private static final Set<String> APPROVED=Set.of("stun:127.0.0.1:3478","turn:127.0.0.1:3478?transport=udp","turns:127.0.0.1:5349?transport=tcp");
    private static <T>T get(CompletableFuture<T> task)throws Exception{return task.get(25,TimeUnit.SECONDS);}
    private static String unique(String prefix){return prefix+UUID.randomUUID().toString().replace("-","").substring(0,12);}
    private static ViewInteraction visible(org.hamcrest.Matcher<View> match)throws Exception{
        long deadline=System.currentTimeMillis()+90000;Throwable last=null;
        do{try{ViewInteraction v=onView(allOf(match,isDisplayed()));v.check(matches(isEnabled()));return v;}catch(AssertionError|RuntimeException e){last=e;Thread.sleep(150);}}while(System.currentTimeMillis()<deadline);
        throw new AssertionError("Expected genuine UI control missing",last);
    }
    private static void fill(int hint,String value)throws Exception{
        long deadline=System.currentTimeMillis()+90000;Throwable last=null;
        do{try{ViewInteraction v=onView(withHint(hint));v.check(matches(isEnabled()));try{v.perform(scrollTo());}catch(RuntimeException ignored){}v.perform(replaceText(value),closeSoftKeyboard());return;}catch(AssertionError|RuntimeException e){last=e;Thread.sleep(150);}}while(System.currentTimeMillis()<deadline);
        throw new AssertionError("Actual login/contact field unavailable",last);
    }
    private static void fragment(ActivityScenario<LaunchActivity> app,Class<?> expected)throws Exception{
        long deadline=System.currentTimeMillis()+90000;
        do{AtomicReference<Class<?>> current=new AtomicReference<>();app.onActivity(a->{if(a.actionBarLayout!=null&&!a.actionBarLayout.getFragmentStack().isEmpty())current.set(a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1).getClass());});if(expected.equals(current.get()))return;Thread.sleep(150);}while(System.currentTimeMillis()<deadline);
        throw new AssertionError("Actual upstream fragment unavailable: "+expected.getSimpleName());
    }
    private static String recoveryWords()throws Exception{
        AtomicReference<String> content=new AtomicReference<>();
        visible(withText(startsWith("1. "))).perform(new ViewAction(){
            public org.hamcrest.Matcher<View> getConstraints(){return isAssignableFrom(TextView.class);}
            public String getDescription(){return "Read ephemeral recovery display (not logged)";}
            public void perform(UiController ui,View view){content.set(((TextView)view).getText().toString());}
        });
        Matcher words=Pattern.compile("[0-9]+\\.\\s+([a-z]+)").matcher(content.get());StringBuilder phrase=new StringBuilder();int count=0;
        while(words.find()){if(count++>0)phrase.append(' ');phrase.append(words.group(1));}assertEquals(24,count);return phrase.toString();
    }
    private static VoIPFragment.LoomCallSnapshot actualSnapshot(ActivityScenario<LaunchActivity> app){
        AtomicReference<VoIPFragment.LoomCallSnapshot> value=new AtomicReference<>();app.onActivity(a->{VoIPFragment screen=VoIPFragment.getLoomInstance();if(screen!=null){assertNotNull(screen.getLoomWindow());assertTrue(screen.getLoomWindow().isAttachedToWindow());value.set(screen.getLoomCallSnapshot());}});return value.get();
    }
    private static VoIPFragment.LoomCallSnapshot awaitCall(ActivityScenario<LaunchActivity> app,VoIPFragment.LoomCallPhase phase)throws Exception{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(35);
        while(System.nanoTime()<deadline){VoIPFragment.LoomCallSnapshot s=actualSnapshot(app);if(s!=null){if(s.phase==phase)return s;if(s.phase==VoIPFragment.LoomCallPhase.FAILED)throw new AssertionError("Actual call UI reports failure");}Thread.sleep(100);}throw new AssertionError("Actual call UI phase not reached: "+phase);
    }
    private static void dismissWait(ActivityScenario<LaunchActivity> app)throws Exception{long deadline=System.currentTimeMillis()+15000;do{if(actualSnapshot(app)==null)return;Thread.sleep(100);}while(System.currentTimeMillis()<deadline);throw new AssertionError("Actual call window did not close");}
    private static void tapToggle(ActivityScenario<LaunchActivity> app,String tag){app.onActivity(a->{VoIPFragment screen=VoIPFragment.getLoomInstance();assertNotNull(screen);View button=screen.getLoomWindow().findViewWithTag(tag);assertTrue(button instanceof VoIPToggleButton);assertTrue(button.isShown());assertTrue(button.isEnabled());assertTrue(button.performClick());});}
    private static void tapIncoming(ActivityScenario<LaunchActivity> app,boolean answer){app.onActivity(a->{VoIPFragment screen=VoIPFragment.getLoomInstance();assertNotNull(screen);assertNotNull(screen.getLoomIncomingControls());assertTrue(screen.getLoomIncomingControls().isShown());assertTrue(screen.getLoomIncomingControls().getAccessibilityNodeProvider().performAction(answer?0:1,AccessibilityNodeInfo.ACTION_CLICK,null));});}
    private static DirectCallSignalApi.Incoming awaitSignal(DirectCallSignalApi.Socket socket,DirectCallSignalApi.Kind kind,String id)throws Exception{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(30);while(System.nanoTime()<deadline){DirectCallSignalApi.Frame frame=socket.poll(300);if(frame==null)continue;if(frame.rejected!=null)throw new AssertionError("Actual Node signal rejected: "+frame.rejected.code);if(frame.signal.kind==kind&&(id==null||id.equals(frame.signal.callId)))return frame.signal;}throw new AssertionError("Missing actual Node signal "+kind);
    }
    private static final class Remote implements DirectRtcPeer.Authority,DirectRtcPeer.Listener,AutoCloseable {
        final DirectCallSignalApi api;final DirectCallSignalApi.Socket socket;final DirectCallSignalApi.Binding binding;final String id;
        final ArrayBlockingQueue<DirectRtcPeer.Candidate> ice=new ArrayBlockingQueue<>(256);volatile boolean live=true;volatile DirectRtcPeer.Failure failed;DirectRtcPeer peer;long seq;
        Remote(DirectCallSignalApi api,DirectCallSignalApi.Socket socket,DirectCallSignalApi.Binding binding,String id){this.api=api;this.socket=socket;this.binding=binding;this.id=id;}
        public boolean active(){return live;}public boolean allowIceEndpoint(String url){return APPROVED.contains(url);}public boolean microphoneAllowed(){return false;}public boolean cameraAllowed(){return false;}
        public void onLocalIce(DirectRtcPeer.Candidate c){if(!ice.offer(c))failed=DirectRtcPeer.Failure.OVERSIZE;}public void onState(DirectRtcPeer.State state){}public void onFailure(DirectRtcPeer.Failure f){failed=f;}
        void open(Context context)throws Exception{peer=get(DirectRtcPeer.open(context,api,binding,id,false,api.rtcConfiguration(),this,this));assertFalse(peer.captureActive());}
        void offer()throws Exception{DirectRtcPeer.Description s=get(peer.createOffer());assertTrue(s.offer);socket.send(binding,DirectCallSignalApi.Outgoing.offer(id,seq++,DirectCallSignalApi.Media.AUDIO,s.sdp));}
        void answer(DirectCallSignalApi.Incoming offer)throws Exception{socket.send(binding,DirectCallSignalApi.Outgoing.control(DirectCallSignalApi.Kind.RINGING,id,seq++,null,null));DirectRtcPeer.Description s=get(peer.acceptOffer(offer));assertFalse(s.offer);socket.send(binding,DirectCallSignalApi.Outgoing.answer(id,seq++,DirectCallSignalApi.Media.AUDIO,s.sdp));}
        void pump()throws Exception{
            DirectRtcPeer.Candidate c;while((c=ice.poll())!=null)socket.send(binding,DirectCallSignalApi.Outgoing.ice(id,seq++,c.sdp,c.sdpMid,c.mline));
            DirectCallSignalApi.Frame f=socket.poll(100);if(f==null)return;if(f.rejected!=null)throw new AssertionError("Actual Node rejected call: "+f.rejected.code);
            DirectCallSignalApi.Incoming s=f.signal;if(!id.equals(s.callId))return;api.verify(binding,s,id);
            if(s.kind==DirectCallSignalApi.Kind.ICE)get(peer.acceptIce(s));else if(s.kind==DirectCallSignalApi.Kind.ANSWER)get(peer.acceptAnswer(s));else if(s.kind==DirectCallSignalApi.Kind.END||s.kind==DirectCallSignalApi.Kind.REJECT||s.kind==DirectCallSignalApi.Kind.BUSY)throw new AssertionError("Call ended unexpectedly: "+s.kind);
        }
        @Override public void close()throws Exception{live=false;if(peer!=null){peer.close();get(peer.closed());peer=null;}}
    }
    private static VoIPFragment.LoomCallSnapshot connected(ActivityScenario<LaunchActivity> app,Remote remote)throws Exception{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(35);
        while(System.nanoTime()<deadline){remote.pump();assertNull(remote.failed);VoIPFragment.LoomCallSnapshot s=actualSnapshot(app);
            if(s!=null&&s.phase==VoIPFragment.LoomCallPhase.FAILED)throw new AssertionError("Actual native call failed in UI");
            if(s!=null&&s.phase==VoIPFragment.LoomCallPhase.CONNECTED&&remote.peer.state()==DirectRtcPeer.State.CONNECTED){CallVerification verified=get(remote.peer.verification());assertNotNull(verified);assertEquals(verified.digits,s.verificationDigits);assertEquals(verified.emoji,s.verificationEmoji);DirectRtcPeer.Stats stats=get(remote.peer.stats());assertTrue(stats.dtlsConnected);assertTrue(stats.selectedPairSucceeded);assertFalse(s.microphone);assertFalse(s.camera);return s;}}
        throw new AssertionError("Actual real Node + native peer DTLS not connected");
    }
    @Test public void genuinePinnedDirectCallAndMediaConsent()throws Exception{
        Bundle args=InstrumentationRegistry.getArguments();assertEquals(ORIGIN,args.getString("loomTestNode"));String certificate=args.getString("loomTestCa");assertNotNull(certificate);assertTrue(BuildConfig.LOOM_NATIVE);
        assertEquals(0,BuildVars.APP_ID);assertEquals("",BuildVars.APP_HASH);assertEquals("",BuildVars.GOOGLE_AUTH_CLIENT_ID);
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();assertEquals("io.loom.next.callscandidate",context.getPackageName());assertNotEquals(PackageManager.PERMISSION_GRANTED,context.checkSelfPermission(Manifest.permission.RECORD_AUDIO));
        KeyStore trust=KeyStore.getInstance(KeyStore.getDefaultType());trust.load(null);trust.setCertificateEntry("disposable",CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(Base64.decode(certificate,Base64.DEFAULT))));
        TrustManagerFactory managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());managers.init(trust);SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(null,managers.getTrustManagers(),null);
        SSLContext oldSsl=SSLContext.getDefault();SSLSocketFactory oldHttps=HttpsURLConnection.getDefaultSSLSocketFactory();SSLContext.setDefault(ssl);HttpsURLConnection.setDefaultSSLSocketFactory(ssl.getSocketFactory());
        byte[] remoteEntropy=DeviceBundle.generateSecret(),remoteSign=DeviceBundle.generateSecret(),remoteAgree=DeviceBundle.generateSecret();
        try{
            JSONObject raw=new JSONObject(NodeTransport.fetchDiscovery(ORIGIN));DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(ORIGIN,raw.getString("endpoint"),raw.getString("protocol"),raw.getString("nodeId"),raw.getString("publicKey"),raw.getString("signature"));
            AccountApi account=new AccountApi(n,n.nodeId);String nativeName=unique("callnative");AccountIdentity remoteKey=AccountIdentity.fromEntropy(remoteEntropy);
            AccountApi.Session initial=account.register(unique("callpeer"),PEER_NAME,PASSWORD,"CI peer",remoteKey).session;assertNotNull(initial);
            AccountApi.PublishedDevice publication=account.publishInitialBundle(initial,DeviceBundle.create(remoteEntropy,remoteSign,remoteAgree,initial.deviceId,"CI peer",System.currentTimeMillis()),remoteSign);
            AccountApi.Session remoteSession=account.refresh(initial,publication,remoteSign);String nativeAddress="@"+nativeName+":"+n.authority;
            try(ChatApi peerChat=new ChatApi(n,n.nodeId,remoteSession,remoteSign);ActivityScenario<LaunchActivity> app=ActivityScenario.launch(LaunchActivity.class)){
                fragment(app,LoginActivity.class);fill(R.string.loom_node_address,ORIGIN);visible(withContentDescription(R.string.loom_continue)).perform(click());
                visible(withText(containsString(n.fingerprint)));visible(allOf(withId(android.R.id.button1),withText(R.string.trust_node))).perform(click());
                visible(withText(R.string.loom_create_account)).perform(click());fill(R.string.loom_username,nativeName);fill(R.string.loom_display_name,"CI Loom caller");fill(R.string.loom_password,PASSWORD);visible(withContentDescription(R.string.loom_create_account)).perform(click());
                visible(allOf(withId(android.R.id.button1),withText(R.string.loom_native_backup_now))).perform(click());
                byte[] entropy=RecoveryPhrase.decode(recoveryWords());AccountIdentity expected;try{expected=AccountIdentity.fromEntropy(entropy);}finally{Arrays.fill(entropy,(byte)0);}
                visible(allOf(withId(android.R.id.button3),withText(R.string.loom_native_backup_later))).perform(click());fragment(app,DialogsActivity.class);
                visible(allOf(withContentDescription(org.telegram.messenger.R.string.NewMessageTitle),isAssignableFrom(org.telegram.ui.Components.FragmentFloatingButton.class))).perform(click());fragment(app,ContactsActivity.class);
                visible(withContentDescription(org.telegram.messenger.R.string.SearchContacts)).perform(click());fill(org.telegram.messenger.R.string.LoomContactSearchHint,remoteSession.address);
                visible(allOf(isAssignableFrom(org.telegram.ui.Cells.TextCell.class),withContentDescription(context.getString(org.telegram.messenger.R.string.LoomContactLookupTitle,remoteSession.address)))).perform(click());
                visible(withText(containsString(remoteKey.fingerprint)));visible(allOf(withId(android.R.id.button1),withText(R.string.loom_chat_pin_peer))).perform(click());fragment(app,ChatActivity.class);
                ChatApi.Peer nativePeer=peerChat.resolvePeer(nativeAddress),own=peerChat.resolvePeer(remoteSession.address);nativePeer.requirePin(expected.identityId,expected.publicKey);VerifiedDevice local=own.requireDevice(remoteSession.deviceId);
                try(DirectCallSignalApi signalApi=new DirectCallSignalApi(n,n.nodeId,remoteSession,local,remoteSign);DirectCallSignalApi.Socket socket=signalApi.connect()){
                    // User initiated actual original chat header action, not backend test invocation.
                    visible(withContentDescription(org.telegram.messenger.R.string.Call)).perform(click());
                    visible(withText(io.loom.next.session.core.R.string.loom_call_network_review));
                    for(String url:APPROVED)visible(withText(containsString(url)));
                    // No outgoing signal may exist until the exact endpoint list is explicitly approved.
                    assertNull(socket.poll(350));
                    visible(allOf(withTagValue(is(Integer.valueOf(DialogInterface.BUTTON_POSITIVE))),withText(io.loom.next.session.core.R.string.loom_call_network_approve))).perform(click());
                    DirectCallSignalApi.Incoming offer=awaitSignal(socket,DirectCallSignalApi.Kind.OFFER,null);DirectCallSignalApi.Binding binding=signalApi.bind(offer.conversationId,nativePeer,expected.identityId,expected.publicKey);
                    try(Remote remote=new Remote(signalApi,socket,binding,offer.callId)){
                        remote.open(context);remote.answer(offer);VoIPFragment.LoomCallSnapshot s=connected(app,remote);assertEquals(remoteSession.address,s.peerAddress);assertFalse(s.incoming);assertFalse(s.microphone);assertFalse(remote.peer.captureActive());
                        app.onActivity(a->{View root=VoIPFragment.getLoomInstance().getLoomWindow();View camera=root.findViewWithTag("loom-call-camera"),speaker=root.findViewWithTag("loom-call-speaker");assertTrue(camera==null||!camera.isShown());assertTrue(speaker==null||!speaker.isShown());});
                        // Test-only OS grant does NOT itself start capture. Only the actual
                        // explicit original call-window microphone button may enable it.
                        InstrumentationRegistry.getInstrumentation().getUiAutomation().grantRuntimePermission(context.getPackageName(),Manifest.permission.RECORD_AUDIO);
                        assertFalse(actualSnapshot(app).microphone);tapToggle(app,"loom-call-microphone");
                        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);boolean heard=false;
                        while(System.nanoTime()<deadline){remote.pump();VoIPFragment.LoomCallSnapshot state=actualSnapshot(app);if(state!=null&&state.microphone&&get(remote.peer.stats()).audioPacketsReceived>0){heard=true;break;}}
                        assertTrue("Actual authorized mic must yield native audio RTP at remote peer",heard);
                        tapToggle(app,"loom-call-microphone");deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
                        while(System.nanoTime()<deadline&&actualSnapshot(app).microphone)Thread.sleep(100);assertFalse(actualSnapshot(app).microphone);
                        tapToggle(app,"loom-call-end");signalApi.verify(binding,awaitSignal(socket,DirectCallSignalApi.Kind.END,offer.callId),offer.callId);dismissWait(app);fragment(app,ChatActivity.class);
                    }
                    String rejectId=DirectCallSignalApi.newCallId();try(Remote caller=new Remote(signalApi,socket,binding,rejectId)){
                        caller.open(context);caller.offer();caller.pump();VoIPFragment.LoomCallSnapshot incoming=awaitCall(app,VoIPFragment.LoomCallPhase.INCOMING);assertTrue(incoming.incoming);assertFalse(incoming.microphone);assertNull(incoming.verificationDigits);
                        tapIncoming(app,false);signalApi.verify(binding,awaitSignal(socket,DirectCallSignalApi.Kind.REJECT,rejectId),rejectId);dismissWait(app);
                    }
                    String incomingId=DirectCallSignalApi.newCallId();try(Remote caller=new Remote(signalApi,socket,binding,incomingId)){
                        caller.open(context);caller.offer();caller.pump();VoIPFragment.LoomCallSnapshot incoming=awaitCall(app,VoIPFragment.LoomCallPhase.INCOMING);assertTrue(incoming.incoming);assertFalse(incoming.microphone);
                        tapIncoming(app,true);connected(app,caller);
                        // Actual foreground exit, not a direct coordinator method call.
                        app.moveToState(Lifecycle.State.CREATED);signalApi.verify(binding,awaitSignal(socket,DirectCallSignalApi.Kind.END,incomingId),incomingId);
                        app.moveToState(Lifecycle.State.RESUMED);dismissWait(app);assertNull(actualSnapshot(app));
                    }
                    Bundle markers=new Bundle();for(String marker:new String[]{"LoomCallGateLauncher","LoomCallGateExplicitPeerPin","LoomCallGateExplicitIceApproval","LoomCallGateActualVoIPWindow","LoomCallGateVerifiedDtls","LoomCallGateExplicitMicRtp","LoomCallGateIncomingAcceptReject","LoomCallGateForegroundDrain"})markers.putString(marker,"pass");
                    InstrumentationRegistry.getInstrumentation().sendStatus(0,markers);
                }
            }
        }finally{Arrays.fill(remoteEntropy,(byte)0);Arrays.fill(remoteSign,(byte)0);Arrays.fill(remoteAgree,(byte)0);SSLContext.setDefault(oldSsl);HttpsURLConnection.setDefaultSSLSocketFactory(oldHttps);}
    }
}
