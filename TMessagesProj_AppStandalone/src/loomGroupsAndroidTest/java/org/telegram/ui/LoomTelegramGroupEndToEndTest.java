package org.telegram.ui;

import android.os.Bundle;
import android.content.Context;
import android.util.Base64;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.telegram.messenger.web.R;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Cells.ChatMessageCell;
import org.telegram.ui.Cells.DialogCell;
import org.telegram.ui.Cells.GroupCreateUserCell;
import org.telegram.ui.Components.ChatActivityEnterView;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.session.GroupPeerFixture;
import io.loom.next.session.LoomGroupCoordinator;
import io.loom.next.transport.NodeTransport;
import java.io.ByteArrayInputStream;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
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
public final class LoomTelegramGroupEndToEndTest {
    @Test public void genuineGroupCreateAndBidirectionalMlsText()throws Exception{
        Bundle args=InstrumentationRegistry.getArguments();String endpoint=args.getString("loomTestNode");
        assertEquals("https://127.0.0.1:17483",endpoint);
        Certificate cert=CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(Base64.decode(args.getString("loomTestCa"),Base64.DEFAULT)));
        KeyStore trust=KeyStore.getInstance(KeyStore.getDefaultType());trust.load(null);trust.setCertificateEntry("disposable-node",cert);
        TrustManagerFactory managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());managers.init(trust);
        SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(null,managers.getTrustManagers(),null);
        SSLSocketFactory before=HttpsURLConnection.getDefaultSSLSocketFactory();HttpsURLConnection.setDefaultSSLSocketFactory(ssl.getSocketFactory());
        try{
            JSONObject raw=new JSONObject(NodeTransport.fetchDiscovery(endpoint));
            DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(endpoint,raw.getString("endpoint"),raw.getString("protocol"),raw.getString("nodeId"),raw.getString("publicKey"),raw.getString("signature"));
            Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
            String nativeName=unique("groupnative"),peerName="CI MLS Peer",nativeAddress="@"+nativeName+":"+n.authority,title="CI actual MLS group",first="گروه واقعی 🌱",second="پاسخ گروه واقعی ✅";
            try(GroupPeerFixture peer=new GroupPeerFixture(context,n,unique("grouppeer"),peerName);
                ActivityScenario<LaunchActivity> app=ActivityScenario.launch(LaunchActivity.class)){
                app.onActivity(a->assertEquals(LaunchActivity.class,a.getClass()));
                fragment(app,LoginActivity.class);
                fill(R.string.loom_node_address,endpoint);visible(withContentDescription(R.string.loom_continue)).perform(click());
                visible(withText(containsString(n.fingerprint)));dialogPositive(R.string.trust_node).perform(click());
                visible(withText(R.string.loom_create_account)).perform(click());
                fill(R.string.loom_username,nativeName);fill(R.string.loom_display_name,"CI native group");fill(R.string.loom_password,"disposable-group-ci-password-42");
                visible(withContentDescription(R.string.loom_create_account)).perform(click());
                waitFor(allOf(withId(android.R.id.button2),withText(R.string.loom_native_backup_later)),true).perform(click());
                fragment(app,DialogsActivity.class);
                peer.confirmNative(nativeAddress);
                visible(allOf(withContentDescription(org.telegram.messenger.R.string.NewMessageTitle),isAssignableFrom(org.telegram.ui.Components.FragmentFloatingButton.class))).perform(click());
                fragment(app,ContactsActivity.class);
                visible(withContentDescription(org.telegram.messenger.R.string.SearchContacts)).perform(click());
                fill(org.telegram.messenger.R.string.LoomContactSearchHint,peer.address);
                visible(allOf(isAssignableFrom(org.telegram.ui.Cells.TextCell.class),withContentDescription(context.getString(org.telegram.messenger.R.string.LoomContactLookupTitle,peer.address)))).perform(click());
                visible(withText(containsString(peer.identityFingerprint)));dialogPositive(R.string.loom_chat_pin_peer).perform(click());
                fragment(app,ChatActivity.class);
                androidx.test.espresso.Espresso.pressBack();fragment(app,DialogsActivity.class);
                visible(withContentDescription(org.telegram.messenger.R.string.AccDescrOpenMenu)).perform(click());
                visible(allOf(withText(org.telegram.messenger.R.string.NewGroup),isDescendantOfA(isAssignableFrom(org.telegram.ui.Cells.DrawerActionCell.class)))).perform(click());
                fragment(app,GroupCreateActivity.class);
                app.onActivity(a->{GroupCreateActivity g=(GroupCreateActivity)a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);assertNotNull(g.getLoomMemberList());assertNull(g.getLoomSelection());});
                visible(allOf(isAssignableFrom(GroupCreateUserCell.class),withContentDescription(peerName+", "+peer.address))).perform(click());
                visible(allOf(isAssignableFrom(GroupCreateUserCell.class),withContentDescription(peerName+", "+peer.deviceFingerprint))).perform(click());
                visible(withText(allOf(containsString(peer.identityFingerprint),containsString(peer.deviceFingerprint))));
                waitFor(allOf(withText(org.telegram.messenger.R.string.LoomGroupCompared),withTagValue(is((Object)android.content.DialogInterface.BUTTON_POSITIVE))),true).perform(click());
                waitFor(withText(org.telegram.messenger.R.string.LoomGroupContinue),true).perform(click());
                fragment(app,GroupCreateFinalActivity.class);
                visible(withText(containsString(peer.deviceFingerprint)));
                fill(org.telegram.messenger.R.string.LoomGroupTitle,title);
                waitFor(withText(org.telegram.messenger.R.string.LoomGroupCreate),true).perform(click());
                fragment(app,ChatActivity.class);
                app.onActivity(a->{BaseFragment top=a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);ChatActivity c=(ChatActivity)top;assertTrue(c.loomConversationId().startsWith("mls:"));assertNotNull(c.getLoomMessageList());assertEquals(ChatActivityEnterView.class,c.getLoomComposer().getClass());});
                LoomGroupCoordinator.GroupRef group=peer.awaitWelcome();
                waitFor(allOf(isAssignableFrom(org.telegram.ui.Components.EditTextCaption.class),isDescendantOfA(isAssignableFrom(ChatActivityEnterView.class))),true).perform(replaceText(first),closeSoftKeyboard());
                waitFor(withContentDescription(org.telegram.messenger.R.string.Send),true).perform(click());
                peer.awaitIncoming(group,first,nativeAddress);
                peer.send(group,second);
                visible(allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(containsString(second))));
                app.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
                app.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
                fragment(app,ChatActivity.class);
                visible(allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(containsString(second))));
                app.recreate();fragment(app,DialogsActivity.class);
                visible(new org.hamcrest.TypeSafeMatcher<android.view.View>(){
                    @Override protected boolean matchesSafely(android.view.View view){
                        if(!(view instanceof DialogCell))return false;
                        android.view.accessibility.AccessibilityNodeInfo info=view.createAccessibilityNodeInfo();
                        if(info==null)return false;
                        try{return info.getContentDescription()!=null&&info.getContentDescription().toString().contains(title);}finally{info.recycle();}
                    }
                    @Override public void describeTo(org.hamcrest.Description d){d.appendText("Actual group DialogCell accessibility title");}
                }).perform(click());fragment(app,ChatActivity.class);
                visible(allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(containsString(first))));
                visible(allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(containsString(second))));
                Bundle markers=new Bundle();
                for(String marker:new String[]{"LoomGroupGateLauncher","LoomGroupGateExplicitDevicePin","LoomGroupGateSelector","LoomGroupGateFinal","LoomGroupGateActualMlsWelcome","LoomGroupGateBidirectionalText","LoomGroupGateRestart","LoomGroupGateTypedChat"})markers.putString(marker,"pass");
                InstrumentationRegistry.getInstrumentation().sendStatus(0,markers);
            }
        }finally{HttpsURLConnection.setDefaultSSLSocketFactory(before);}
    }
}
