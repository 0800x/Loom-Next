package org.telegram.ui;

import android.content.Context;
import android.content.DialogInterface;
import android.os.Bundle;
import android.util.Base64;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.telegram.messenger.web.R;
import org.telegram.messenger.BuildVars;
import org.telegram.ui.Cells.ChatMessageCell;
import org.telegram.ui.Cells.DialogCell;
import org.telegram.ui.Components.ChatActivityEnterView;
import io.loom.next.auth.AccountIdentity;
import io.loom.next.auth.DeviceBundle;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.session.AccountApi;
import io.loom.next.session.ChatApi;
import io.loom.next.session.LoomContentProjection;
import io.loom.next.session.NativePublicEnrollmentFixture;
import io.loom.next.transport.NodeTransport;
import java.io.ByteArrayInputStream;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.Arrays;
import java.util.UUID;
import javax.net.ssl.*;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;
import static org.hamcrest.Matchers.*;
import static androidx.test.espresso.action.ViewActions.*;
import static androidx.test.espresso.matcher.ViewMatchers.*;
import static org.telegram.ui.LoomTelegramEndToEndTest.*;

@RunWith(AndroidJUnit4.class)
public final class LoomTelegramForwardEndToEndTest {
    private static final String ORIGIN="https://127.0.0.1:17483",PASSWORD="disposable-forward-ci-password-42";
    private static void stage(String name){Bundle b=new Bundle();b.putString("LoomStage",name);InstrumentationRegistry.getInstrumentation().sendStatus(1,b);}
    private static final class Remote implements AutoCloseable{
        final String label;final AccountIdentity root;final AccountApi.Session session;final ChatApi api;
        final byte[] entropy=DeviceBundle.generateSecret(),sign=DeviceBundle.generateSecret(),agree=DeviceBundle.generateSecret();
        Remote(AccountApi account,DiscoveryVerifier.Verified n,String label)throws Exception{
            this.label=label;root=AccountIdentity.fromEntropy(entropy);
            AccountApi.Session initial=account.register(unique("fwdpeer"),label,PASSWORD,"CI forward peer",root).session;
            AccountApi.PublishedDevice publication=account.publishInitialBundle(initial,DeviceBundle.create(entropy,sign,agree,initial.deviceId,"CI forward peer",System.currentTimeMillis()),sign);
            session=account.refresh(initial,publication,sign);api=new ChatApi(n,n.nodeId,session,sign);
        }
        ChatApi.Peer own()throws Exception{ChatApi.Peer own=api.resolvePeer(session.address);own.requirePin(root.identityId,root.publicKey);return own;}
        ChatApi.Peer verifiedNative(NativePublicEnrollmentFixture known)throws Exception{
            ChatApi.Peer p=api.resolvePeer(known.address);p.requirePin(known.identityId,known.rootPublicKey);assertEquals(known.deviceFingerprint,p.requireDevice(known.deviceId).fingerprint);return p;
        }
        ChatApi.Event awaitIncoming(String nativeAddress,long previous)throws Exception{
            long end=System.currentTimeMillis()+90000;
            do{for(ChatApi.Event e:api.sync(null,200).events)if("message.created".equals(e.kind)&&nativeAddress.equals(e.payload.optString("senderAddress"))&&e.payload.optLong("serverOrder")>previous)return e;Thread.sleep(300);}
            while(System.currentTimeMillis()<end);throw new AssertionError("Expected new actual encrypted recipient event missing");
        }
        void assertNoIncoming(String nativeAddress,long previous)throws Exception{
            long end=System.currentTimeMillis()+4000;
            do{for(ChatApi.Event e:api.sync(null,200).events)assertFalse("Message delivered before explicit forward confirmation","message.created".equals(e.kind)&&nativeAddress.equals(e.payload.optString("senderAddress"))&&e.payload.optLong("serverOrder")>previous);Thread.sleep(400);}
            while(System.currentTimeMillis()<end);
        }
        @Override public void close(){api.close();Arrays.fill(entropy,(byte)0);Arrays.fill(sign,(byte)0);Arrays.fill(agree,(byte)0);}
    }
    private static void pinPeer(ActivityScenario<LaunchActivity> app,Context c,Remote peer)throws Exception{
        fragment(app,DialogsActivity.class);
        visible(allOf(withContentDescription(org.telegram.messenger.R.string.NewMessageTitle),isAssignableFrom(org.telegram.ui.Components.FragmentFloatingButton.class))).perform(click());
        fragment(app,ContactsActivity.class);
        visible(withContentDescription(org.telegram.messenger.R.string.SearchContacts)).perform(click());
        fill(org.telegram.messenger.R.string.LoomContactSearchHint,peer.session.address);
        visible(allOf(isAssignableFrom(org.telegram.ui.Cells.TextCell.class),withContentDescription(c.getString(org.telegram.messenger.R.string.LoomContactLookupTitle,peer.session.address)))).perform(click());
        visible(withText(containsString(peer.root.fingerprint)));dialogPositive(R.string.loom_chat_pin_peer).perform(click());fragment(app,ChatActivity.class);
    }
    private static void sendUi(String text)throws Exception{
        waitFor(allOf(isAssignableFrom(org.telegram.ui.Components.EditTextCaption.class),isDescendantOfA(isAssignableFrom(ChatActivityEnterView.class))),true).perform(replaceText(text),closeSoftKeyboard());
        waitFor(withContentDescription(org.telegram.messenger.R.string.Send),true).perform(click());
    }
    private static org.hamcrest.Matcher<View> dialogRow(String label){
        return new org.hamcrest.TypeSafeMatcher<View>(){
            @Override protected boolean matchesSafely(View view){
                if(!(view instanceof DialogCell))return false;
                AccessibilityNodeInfo info=view.createAccessibilityNodeInfo();if(info==null)return false;
                try{return info.getContentDescription()!=null&&info.getContentDescription().toString().contains(label);}finally{info.recycle();}
            }
            @Override public void describeTo(org.hamcrest.Description d){d.appendText("Actual original DialogCell matching verified target presentation");}
        };
    }
    private static org.hamcrest.Matcher<View> forwardedCell(String body){
        return new org.hamcrest.TypeSafeMatcher<View>(){
            @Override protected boolean matchesSafely(View view){
                return view instanceof ChatMessageCell&&((ChatMessageCell)view).hasLoomForwardedMarker()
                        &&view.getContentDescription()!=null&&view.getContentDescription().toString().contains(body);
            }
            @Override public void describeTo(org.hamcrest.Description d){d.appendText("Authenticated text and genuine forwarded marker");}
        };
    }
    private static void tagged(int label,int button)throws Exception{
        waitFor(allOf(withText(label),withTagValue(is((Object)button))),true).perform(click());
    }
    private static void forwardTargetPrompt(Remote target)throws Exception{
        visible(dialogRow(target.session.address)).perform(click());
        visible(withText(allOf(containsString(target.label),containsString(target.session.address))));
    }
    @Test public void genuineForwardToPinnedDirectTarget()throws Exception{
        Bundle args=InstrumentationRegistry.getArguments();assertEquals(ORIGIN,args.getString("loomTestNode"));assertEquals(0,BuildVars.APP_ID);assertEquals("",BuildVars.APP_HASH);
        Certificate cert=CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(Base64.decode(args.getString("loomTestCa"),Base64.DEFAULT)));
        KeyStore trust=KeyStore.getInstance(KeyStore.getDefaultType());trust.load(null);trust.setCertificateEntry("disposable",cert);
        TrustManagerFactory managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());managers.init(trust);
        SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(null,managers.getTrustManagers(),null);
        SSLSocketFactory before=HttpsURLConnection.getDefaultSSLSocketFactory();HttpsURLConnection.setDefaultSSLSocketFactory(ssl.getSocketFactory());
        try{
            JSONObject raw=new JSONObject(NodeTransport.fetchDiscovery(ORIGIN));
            DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(ORIGIN,raw.getString("endpoint"),raw.getString("protocol"),raw.getString("nodeId"),raw.getString("publicKey"),raw.getString("signature"));
            AccountApi account=new AccountApi(n,n.nodeId);Context c=InstrumentationRegistry.getInstrumentation().getTargetContext();
            String nativeName=unique("fwdnative"),nativeAddress="@"+nativeName+":"+n.authority,sourceBody="متن واقعی برای انتقال 🌿",quoteBody="CI only source quote",baseline="CI target known";
            try(Remote source=new Remote(account,n,"CI source peer");Remote target=new Remote(account,n,"CI target peer");ActivityScenario<LaunchActivity> app=ActivityScenario.launch(LaunchActivity.class)){
                stage("forward-disposable-peers-ready");
                fragment(app,LoginActivity.class);fill(R.string.loom_node_address,ORIGIN);visible(withContentDescription(R.string.loom_continue)).perform(click());
                visible(withText(containsString(n.fingerprint)));dialogPositive(R.string.trust_node).perform(click());
                visible(withText(R.string.loom_create_account)).perform(click());fill(R.string.loom_username,nativeName);fill(R.string.loom_display_name,"CI forwarding native");fill(R.string.loom_password,PASSWORD);
                visible(withContentDescription(R.string.loom_create_account)).perform(click());
                waitFor(allOf(withId(android.R.id.button2),withText(R.string.loom_native_backup_later)),true).perform(click());fragment(app,DialogsActivity.class);
                NativePublicEnrollmentFixture known=NativePublicEnrollmentFixture.read(c,n);assertEquals(nativeAddress,known.address);
                ChatApi.Peer sourceNative=source.verifiedNative(known),targetNative=target.verifiedNative(known);
                ChatApi.Peer sourceOwn=source.own(),targetOwn=target.own();
                pinPeer(app,c,target);sendUi(baseline);
                ChatApi.Event targetBaseline=target.awaitIncoming(nativeAddress,0);
                assertEquals(baseline,target.api.decryptText(targetBaseline,targetOwn,targetNative,target.agree));
                long priorTargetOrder=targetBaseline.payload.getLong("serverOrder");
                String targetConversation=targetBaseline.payload.getString("conversationId");
                androidx.test.espresso.Espresso.pressBack();fragment(app,DialogsActivity.class);
                pinPeer(app,c,source);sendUi(quoteBody);
                ChatApi.Event sourceQuote=source.awaitIncoming(nativeAddress,0);
                assertEquals(quoteBody,source.api.decryptText(sourceQuote,sourceOwn,sourceNative,source.agree));
                String sourceConversation=sourceQuote.payload.getString("conversationId"),sourceClient=UUID.randomUUID().toString();
                String rich=LoomContentProjection.encodeReply(sourceBody,sourceQuote.payload.getString("clientId"),quoteBody,nativeAddress);
                source.api.send(source.api.prepareText(sourceConversation,sourceOwn,sourceNative,rich,sourceClient,sourceQuote.payload.getString("id")));
                visible(allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(containsString(sourceBody)),withContentDescription(containsString(quoteBody)))).perform(longClick());
                visible(withText(org.telegram.messenger.R.string.Forward)).perform(click());fragment(app,DialogsActivity.class);
                visible(dialogRow(target.session.address));
                visible(new org.hamcrest.TypeSafeMatcher<View>(){
                    @Override protected boolean matchesSafely(View v){return v instanceof org.telegram.ui.ActionBar.SimpleTextView&&c.getString(org.telegram.messenger.R.string.ForwardTo).contentEquals(((org.telegram.ui.ActionBar.SimpleTextView)v).getText());}
                    @Override public void describeTo(org.hamcrest.Description d){d.appendText("Original ForwardTo action bar title");}
                });
                app.onActivity(a->{DialogsActivity selector=(DialogsActivity)a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);
                    assertTrue(selector.isLoomForwardMode());assertNotNull(selector.getLoomForwardList());assertTrue(selector.getLoomForwardList().getAdapter() instanceof org.telegram.ui.Adapters.DialogsAdapter);assertEquals(1,selector.getLoomForwardTargetCount());});
                stage("forward-original-selector-ready");
                forwardTargetPrompt(target);
                tagged(org.telegram.messenger.R.string.Cancel,DialogInterface.BUTTON_NEGATIVE);
                target.assertNoIncoming(nativeAddress,priorTargetOrder);
                fragment(app,DialogsActivity.class);
                forwardTargetPrompt(target);
                // Remain in the real confirmation across periodic unchanged target refresh.
                // No send may occur until the actual positive user choice.
                target.assertNoIncoming(nativeAddress,priorTargetOrder);
                tagged(org.telegram.messenger.R.string.Forward,DialogInterface.BUTTON_POSITIVE);
                fragment(app,ChatActivity.class);stage("forward-explicit-confirmation");
                ChatApi.Event forwarded=target.awaitIncoming(nativeAddress,priorTargetOrder);
                assertEquals(targetConversation,forwarded.payload.getString("conversationId"));
                assertTrue(forwarded.payload.isNull("replyToMessageId"));
                assertNotEquals(sourceClient,forwarded.payload.getString("clientId"));
                String clear=target.api.decryptText(forwarded,targetOwn,targetNative,target.agree);
                assertTrue(clear.startsWith(LoomContentProjection.PREFIX));
                JSONObject content=new JSONObject(clear.substring(LoomContentProjection.PREFIX.length()));
                assertEquals(3,content.length());assertEquals(1,content.getInt("v"));assertEquals(sourceBody,content.getString("text"));assertTrue(content.getBoolean("forwarded"));
                assertFalse(content.has("reply"));assertFalse(content.has("attachment"));assertFalse(content.has("sender"));
                assertFalse(clear.contains(source.session.address));assertFalse(clear.contains(quoteBody));stage("forward-actual-recipient-decryption");
                // Actual original target ChatActivity renders authenticated forward marker.
                androidx.test.espresso.Espresso.pressBack();fragment(app,DialogsActivity.class);
                visible(dialogRow(target.label)).perform(click());fragment(app,ChatActivity.class);
                visible(forwardedCell(sourceBody));
                app.recreate();fragment(app,DialogsActivity.class);
                visible(dialogRow(target.label)).perform(click());fragment(app,ChatActivity.class);visible(forwardedCell(sourceBody));
                Bundle marks=new Bundle();for(String marker:new String[]{"LoomForwardGateLauncher","LoomForwardGateVerifiedBothPeers","LoomForwardGateOriginalSelector","LoomForwardGateCancelNoSend","LoomForwardGateExplicitPositive","LoomForwardGateAuthenticatedRecipient","LoomForwardGateNoSourceAttributionReplyMedia","LoomForwardGateMarkerRestart"})marks.putString(marker,"pass");
                InstrumentationRegistry.getInstrumentation().sendStatus(0,marks);
            }
        }finally{HttpsURLConnection.setDefaultSSLSocketFactory(before);}
    }
}
