package io.loom.next.session;

import android.os.Bundle;
import android.util.Base64;
import android.view.View;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.espresso.UiController;
import androidx.test.espresso.ViewAction;
import androidx.test.espresso.ViewInteraction;
import io.loom.next.auth.AccountIdentity;
import io.loom.next.auth.DeviceBundle;
import io.loom.next.auth.RecoveryPhrase;
import io.loom.next.bootstrap.NodeActivity;
import io.loom.next.bootstrap.R;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.transport.NodeTransport;
import java.io.ByteArrayInputStream;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import org.hamcrest.*;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.hamcrest.Matchers.startsWith;
import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.*;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.ViewMatchers.*;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Actual Android launcher activity, real Android Keystore and real original Node.
 * Only test code trusts the fresh disposable loopback certificate; no production
 * network-security configuration is weakened and no production address is accepted. */
@RunWith(AndroidJUnit4.class)
public class LoomMessengerEndToEndTest {
    private static final String ORIGIN="https://127.0.0.1:17483";
    private static final String PASSWORD="disposable-native-ci-password-42";
    private static final String PEER_NAME="CI Test Peer";
    private static final String OUTGOING="سلام از لوم اندروید 🌱";
    private static final String INCOMING="پیام برگشتی از نود واقعی ✅";
    private static ViewInteraction awaitView(org.hamcrest.Matcher<View> match)throws Exception{
        long deadline=System.currentTimeMillis()+60000L;Throwable last=null;
        do{
            try{ViewInteraction v=onView(org.hamcrest.Matchers.allOf(match,isDisplayed()));v.check(matches(isDisplayed()));return v;}
            catch(AssertionError|RuntimeException e){last=e;Thread.sleep(300);}
        }while(System.currentTimeMillis()<deadline);
        throw new AssertionError("Native view did not appear",last);
    }
    private static ViewInteraction awaitExists(org.hamcrest.Matcher<View> match)throws Exception{
        long deadline=System.currentTimeMillis()+60000L;Throwable last=null;
        do{try{ViewInteraction v=onView(org.hamcrest.Matchers.allOf(match,withEffectiveVisibility(Visibility.VISIBLE)));v.check(matches(isAssignableFrom(View.class)));return v;}
        catch(AssertionError|RuntimeException e){last=e;Thread.sleep(300);}}while(System.currentTimeMillis()<deadline);
        throw new AssertionError("Native view was not created",last);
    }
    private static ViewInteraction awaitEnabled(org.hamcrest.Matcher<View> match)throws Exception{
        long deadline=System.currentTimeMillis()+60000L;Throwable last=null;
        do{
            try{ViewInteraction v=onView(org.hamcrest.Matchers.allOf(match,isDisplayed(),isEnabled()));v.check(matches(org.hamcrest.Matchers.allOf(isDisplayed(),isEnabled())));return v;}
            catch(AssertionError|RuntimeException e){last=e;Thread.sleep(300);}
        }while(System.currentTimeMillis()<deadline);
        throw new AssertionError("Native view did not become enabled",last);
    }
    private static ViewAction reveal(){
        return new ViewAction(){
            @Override public org.hamcrest.Matcher<View> getConstraints(){return withEffectiveVisibility(Visibility.VISIBLE);}
            @Override public String getDescription(){return "Scroll the real native credential step to its visible control";}
            @Override public void perform(UiController ui,View view){
                ui.loopMainThreadUntilIdle();
                if(isCompletelyDisplayed().matches(view))return;
                android.view.ViewParent parent=view.getParent();
                while(parent!=null&&!(parent instanceof android.widget.ScrollView))parent=parent.getParent();
                if(parent instanceof android.widget.ScrollView){
                    android.widget.ScrollView scroll=(android.widget.ScrollView)parent;
                    android.graphics.Rect bounds=new android.graphics.Rect();view.getDrawingRect(bounds);
                    scroll.offsetDescendantRectToMyCoords(view,bounds);
                    scroll.scrollTo(0,Math.max(0,bounds.top-16));ui.loopMainThreadUntilIdle();
                }
            }
        };
    }
    private static void fill(int hint,String value)throws Exception{
        awaitExists(withHint(hint)).perform(reveal(),replaceText(value),closeSoftKeyboard());
    }
    private static String unique(String prefix){return prefix+UUID.randomUUID().toString().replace("-","").substring(0,12);}
    private static String recoveryWords()throws Exception{
        AtomicReference<String> text=new AtomicReference<>();
        awaitView(withText(startsWith("1. "))).perform(new ViewAction(){
            @Override public org.hamcrest.Matcher<View> getConstraints(){return isAssignableFrom(TextView.class);}
            @Override public String getDescription(){return "Read displayed disposable CI recovery phrase";}
            @Override public void perform(UiController ui,View view){text.set(((TextView)view).getText().toString());}
        });
        Matcher matches=Pattern.compile("[0-9]+\\.\\s+([a-z]+)").matcher(text.get());
        StringBuilder phrase=new StringBuilder();int count=0;
        while(matches.find()){if(count++>0)phrase.append(' ');phrase.append(matches.group(1));}
        assertEquals(24,count);return phrase.toString();
    }
    private static ChatApi.Event awaitIncoming(ChatApi api,String sender)throws Exception{
        long deadline=System.currentTimeMillis()+60000L;
        do{
            for(ChatApi.Event e:api.sync(null,200).events)
                if("message.created".equals(e.kind)&&sender.equals(e.payload.optString("senderAddress")))return e;
            Thread.sleep(250);
        }while(System.currentTimeMillis()<deadline);
        throw new AssertionError("Real peer did not receive Android message");
    }
    @Test public void nativeOnboardingAndBidirectionalDirectText()throws Exception{
        Bundle args=InstrumentationRegistry.getArguments();
        String endpoint=args.getString("loomTestNode"),certificate=args.getString("loomTestCa");
        assumeTrue("Disposable loopback stage arguments required",endpoint!=null&&certificate!=null);
        assertEquals("Production URLs forbidden",ORIGIN,endpoint);
        Certificate cert=CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(Base64.decode(certificate,Base64.DEFAULT)));
        KeyStore trust=KeyStore.getInstance(KeyStore.getDefaultType());trust.load(null);trust.setCertificateEntry("disposable-node",cert);
        TrustManagerFactory managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());managers.init(trust);
        SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(null,managers.getTrustManagers(),null);
        SSLSocketFactory previous=HttpsURLConnection.getDefaultSSLSocketFactory();
        HttpsURLConnection.setDefaultSSLSocketFactory(ssl.getSocketFactory());
        byte[] peerIdentity=DeviceBundle.generateSecret(),peerSigning=DeviceBundle.generateSecret(),peerAgreement=DeviceBundle.generateSecret();
        try{
            JSONObject raw=new JSONObject(NodeTransport.fetchDiscovery(ORIGIN));
            DiscoveryVerifier.Verified node=DiscoveryVerifier.verify(ORIGIN,raw.getString("endpoint"),raw.getString("protocol"),
                raw.getString("nodeId"),raw.getString("publicKey"),raw.getString("signature"));
            AccountApi account=new AccountApi(node,node.nodeId);
            String peerName=unique("peer"),nativeName=unique("native");
            AccountIdentity peerKey=AccountIdentity.fromEntropy(peerIdentity);
            AccountApi.Session remote=account.register(peerName,PEER_NAME,PASSWORD,"CI peer",peerKey).session;
            assertNotNull(remote);
            DeviceBundle remoteBundle=DeviceBundle.create(peerIdentity,peerSigning,peerAgreement,remote.deviceId,"CI peer",System.currentTimeMillis());
            account.publishInitialBundle(remote,remoteBundle,peerSigning);
            String nativeAddress="@"+nativeName+":"+node.authority;
            try(ChatApi peerApi=new ChatApi(node,node.nodeId,remote,peerSigning);
                ActivityScenario<NodeActivity> app=ActivityScenario.launch(NodeActivity.class)){
                fill(R.string.loom_node_address,ORIGIN);
                awaitExists(withText(R.string.loom_continue)).perform(reveal(),click());
                awaitView(withText(org.hamcrest.Matchers.containsString(node.fingerprint)));
                awaitView(withText(R.string.trust_node)).perform(click());
                awaitExists(withText(R.string.loom_create_account)).perform(reveal(),click());
                fill(R.string.loom_username,nativeName);fill(R.string.loom_display_name,"Android CI");fill(R.string.loom_password,PASSWORD);
                awaitExists(withText(R.string.loom_create_account)).perform(reveal(),click());
                String phrase=recoveryWords();
                byte[] nativeEntropy=RecoveryPhrase.decode(phrase);AccountIdentity expected;
                try{expected=AccountIdentity.fromEntropy(nativeEntropy);}finally{Arrays.fill(nativeEntropy,(byte)0);}
                fill(R.string.loom_recovery_hint,phrase);
                awaitView(withText(R.string.loom_confirm_recovery)).perform(click());
                awaitView(withText(R.string.loom_msg_chats));
                // Launcher opens the authenticated real messenger, resolve by exact address,
                // explicitly confirm the known disposable peer's identity, send native text.
                awaitView(withContentDescription(R.string.loom_msg_search)).perform(click());
                awaitView(withHint(R.string.loom_msg_search)).perform(replaceText(remote.address),closeSoftKeyboard());
                awaitView(withContentDescription(R.string.loom_msg_find_user)).perform(click());
                awaitView(withText(org.hamcrest.Matchers.containsString(peerKey.fingerprint)));
                awaitView(withText(R.string.loom_chat_pin_peer)).perform(click());
                awaitEnabled(withHint(R.string.loom_msg_hint)).perform(replaceText("  "+OUTGOING+"  "),closeSoftKeyboard());
                awaitEnabled(withContentDescription(R.string.loom_msg_send)).perform(click());
                ChatApi.Event receive=awaitIncoming(peerApi,nativeAddress);
                ChatApi.Peer nativePeer=peerApi.resolvePeer(nativeAddress),own=peerApi.resolvePeer(remote.address);
                nativePeer.requirePin(expected.identityId,expected.publicKey);
                assertEquals(OUTGOING,peerApi.decryptText(receive,own,nativePeer,peerAgreement));
                String clientId=receive.payload.getString("clientId"),conversation=receive.payload.getString("conversationId");
                peerApi.ackReceived(Collections.singletonList(clientId));peerApi.markRead(conversation,receive.payload.getLong("serverOrder"));
                ChatApi.PendingMessage response=peerApi.prepareText(conversation,own,nativePeer,INCOMING,UUID.randomUUID().toString(),null);
                peerApi.send(response);
                awaitView(withContentDescription(R.string.loom_msg_refresh)).perform(click());
                awaitView(withText(INCOMING));awaitView(withText(OUTGOING));
                // Activity recreation must reload encrypted persistent chat state, pin and
                // enrollment, not generate a new identity/device or lose either message.
                app.recreate();
                awaitView(withText(R.string.loom_msg_chats));
                awaitView(withText(PEER_NAME)).perform(click());
                awaitView(withText(INCOMING));awaitView(withText(OUTGOING));
                assertEquals(nativePeer.requireDevice(nativePeer.devices.get(0).deviceId).fingerprint,
                    peerApi.resolvePeer(nativeAddress).requireDevice(nativePeer.devices.get(0).deviceId).fingerprint);
            }
        }finally{
            HttpsURLConnection.setDefaultSSLSocketFactory(previous);
            Arrays.fill(peerIdentity,(byte)0);Arrays.fill(peerSigning,(byte)0);Arrays.fill(peerAgreement,(byte)0);
        }
    }
}
