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
import io.loom.next.auth.DirectControl;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.session.DirectControlPeerFixture;
import io.loom.next.session.NativePublicEnrollmentFixture;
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
public final class LoomTelegramDirectControlsEndToEndTest {
    private static final String ORIGIN="https://127.0.0.1:17483",EMOJI="❤️",PEER_NAME="CI direct controls peer";
    private static void stage(String name){Bundle b=new Bundle();b.putString("LoomStage",name);InstrumentationRegistry.getInstrumentation().sendStatus(1,b);}
    private static org.hamcrest.Matcher<View> cell(String text){
        return allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(containsString(text)));
    }
    private static org.hamcrest.Matcher<View> foldedCell(String text,int count,boolean selected,boolean edited,boolean deleted){
        return new org.hamcrest.TypeSafeMatcher<View>(){
            @Override protected boolean matchesSafely(View v){
                if(!(v instanceof ChatMessageCell)||v.getContentDescription()==null||!v.getContentDescription().toString().contains(text))return false;
                ChatMessageCell c=(ChatMessageCell)v;return c.getLoomReactionCount(EMOJI)==count
                        &&c.isLoomReactionSelected(EMOJI)==selected&&c.hasLoomEditedMarker()==edited&&c.isLoomDeleted()==deleted;
            }
            @Override public void describeTo(org.hamcrest.Description d){d.appendText("Actual original message cell with authenticated folded control projection");}
        };
    }
    private static org.hamcrest.Matcher<View> composer(){
        return allOf(isAssignableFrom(org.telegram.ui.Components.EditTextCaption.class),isDescendantOfA(isAssignableFrom(ChatActivityEnterView.class)));
    }
    private static void sendUi(String text)throws Exception{
        waitFor(composer(),true).perform(replaceText(text),closeSoftKeyboard());waitFor(withContentDescription(org.telegram.messenger.R.string.Send),true).perform(click());
    }
    private static void tapReaction(String text,boolean selected,Context context)throws Exception{
        visible(cell(text)).perform(longClick());
        String label=EMOJI+(selected?" · "+context.getString(org.telegram.messenger.R.string.LoomReactionSelected):"");
        waitFor(withContentDescription(label),true).perform(click());
    }
    private static void beginEdit(String text,String newText)throws Exception{
        visible(cell(text)).perform(longClick());visible(withText(org.telegram.messenger.R.string.Edit)).perform(click());
        waitFor(composer(),true).perform(replaceText(newText),closeSoftKeyboard());
    }
    private static void deletePrompt(String text)throws Exception{
        visible(cell(text)).perform(longClick());visible(withText(org.telegram.messenger.R.string.LoomDeleteForEveryone)).perform(click());
        visible(withText(org.telegram.messenger.R.string.LoomDeleteForEveryoneConfirm));
    }
    private static void tagged(int label,int button)throws Exception{
        waitFor(allOf(withText(label),withTagValue(is((Object)button))),true).perform(click());
    }
    private static org.hamcrest.Matcher<View> peerDialog(){
        return new org.hamcrest.TypeSafeMatcher<View>(){
            @Override protected boolean matchesSafely(View v){
                if(!(v instanceof DialogCell))return false;AccessibilityNodeInfo info=v.createAccessibilityNodeInfo();if(info==null)return false;
                try{return info.getContentDescription()!=null&&info.getContentDescription().toString().contains(PEER_NAME);}finally{info.recycle();}
            }
            @Override public void describeTo(org.hamcrest.Description d){d.appendText("Actual peer DialogCell");}
        };
    }
    @Test public void genuineEncryptedDirectReactionEditDelete()throws Exception{
        Bundle args=InstrumentationRegistry.getArguments();assertEquals(ORIGIN,args.getString("loomTestNode"));assertEquals(0,BuildVars.APP_ID);assertEquals("",BuildVars.APP_HASH);
        Certificate cert=CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(Base64.decode(args.getString("loomTestCa"),Base64.DEFAULT)));
        KeyStore trust=KeyStore.getInstance(KeyStore.getDefaultType());trust.load(null);trust.setCertificateEntry("disposable",cert);
        TrustManagerFactory managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());managers.init(trust);
        SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(null,managers.getTrustManagers(),null);
        SSLSocketFactory before=HttpsURLConnection.getDefaultSSLSocketFactory();HttpsURLConnection.setDefaultSSLSocketFactory(ssl.getSocketFactory());
        try{
            JSONObject raw=new JSONObject(NodeTransport.fetchDiscovery(ORIGIN));
            DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(ORIGIN,raw.getString("endpoint"),raw.getString("protocol"),raw.getString("nodeId"),raw.getString("publicKey"),raw.getString("signature"));
            Context c=InstrumentationRegistry.getInstrumentation().getTargetContext();
            String nativeName=unique("controlnative"),nativeAddress="@"+nativeName+":"+n.authority,original="پیام واقعی برای ویرایش 🌱",edited="متن واقعاً ویرایش شد ✅",deleted="CI message to delete";
            try(DirectControlPeerFixture peer=new DirectControlPeerFixture(n,unique("controlpeer"),PEER_NAME);ActivityScenario<LaunchActivity> app=ActivityScenario.launch(LaunchActivity.class)){
                stage("control-disposable-peer-ready");
                fragment(app,LoginActivity.class);fill(R.string.loom_node_address,ORIGIN);visible(withContentDescription(R.string.loom_continue)).perform(click());
                visible(withText(containsString(n.fingerprint)));dialogPositive(R.string.trust_node).perform(click());
                visible(withText(R.string.loom_create_account)).perform(click());fill(R.string.loom_username,nativeName);fill(R.string.loom_display_name,"CI native controls");fill(R.string.loom_password,"disposable-control-native-password-42");
                visible(withContentDescription(R.string.loom_create_account)).perform(click());waitFor(allOf(withId(android.R.id.button2),withText(R.string.loom_native_backup_later)),true).perform(click());fragment(app,DialogsActivity.class);
                NativePublicEnrollmentFixture known=NativePublicEnrollmentFixture.read(c,n);assertEquals(nativeAddress,known.address);peer.verifyNative(known);
                visible(allOf(withContentDescription(org.telegram.messenger.R.string.NewMessageTitle),isAssignableFrom(org.telegram.ui.Components.FragmentFloatingButton.class))).perform(click());fragment(app,ContactsActivity.class);
                visible(withContentDescription(org.telegram.messenger.R.string.SearchContacts)).perform(click());fill(org.telegram.messenger.R.string.LoomContactSearchHint,peer.address);
                visible(allOf(isAssignableFrom(org.telegram.ui.Cells.TextCell.class),withContentDescription(c.getString(org.telegram.messenger.R.string.LoomContactLookupTitle,peer.address)))).perform(click());
                visible(withText(containsString(peer.identityFingerprint)));dialogPositive(R.string.loom_chat_pin_peer).perform(click());fragment(app,ChatActivity.class);stage("control-verified-peer");
                sendUi(original);String originalId=peer.awaitNativeText(original);visible(cell(original));
                sendUi(deleted);String deleteId=peer.awaitNativeText(deleted);visible(cell(deleted));
                peer.remoteReaction(originalId,EMOJI);peer.assertFold(originalId,null,false,null,EMOJI);
                visible(foldedCell(original,1,false,false,false));
                peer.remoteUnauthorizedEdit(originalId);peer.assertFold(originalId,null,false,null,EMOJI);
                visible(foldedCell(original,1,false,false,false));
                tapReaction(original,false,c);peer.awaitNativeControl(DirectControl.Op.REACT,originalId,EMOJI);peer.assertFold(originalId,null,false,EMOJI,EMOJI);
                visible(foldedCell(original,2,true,false,false));
                tapReaction(original,true,c);peer.awaitNativeControl(DirectControl.Op.REACT,originalId,"");peer.assertFold(originalId,null,false,null,EMOJI);
                visible(foldedCell(original,1,false,false,false));stage("control-reaction-toggle-count");
                beginEdit(original,"not confirmed edit");
                waitFor(withContentDescription(org.telegram.messenger.R.string.Cancel),true).perform(click());
                peer.assertNoNativeControl();visible(foldedCell(original,1,false,false,false));
                beginEdit(original,edited);
                waitFor(withContentDescription(org.telegram.messenger.R.string.EditMessage),true).perform(click());
                peer.awaitNativeControl(DirectControl.Op.EDIT,originalId,edited);peer.assertFold(originalId,edited,false,null,EMOJI);
                visible(foldedCell(edited,1,false,true,false));stage("control-confirmed-edit");
                deletePrompt(deleted);tagged(org.telegram.messenger.R.string.Cancel,DialogInterface.BUTTON_NEGATIVE);
                peer.assertNoNativeControl();visible(foldedCell(deleted,0,false,false,false));
                deletePrompt(deleted);tagged(org.telegram.messenger.R.string.Delete,DialogInterface.BUTTON_POSITIVE);
                peer.awaitNativeControl(DirectControl.Op.DELETE,deleteId,"");peer.assertFold(deleteId,null,true,null,null);
                String tombstone=c.getString(org.telegram.messenger.R.string.LoomMessageDeleted);
                visible(foldedCell(tombstone,0,false,false,true));stage("control-confirmed-own-delete");
                app.recreate();fragment(app,DialogsActivity.class);visible(peerDialog()).perform(click());fragment(app,ChatActivity.class);
                visible(foldedCell(edited,1,false,true,false));visible(foldedCell(tombstone,0,false,false,true));stage("control-fold-recreated");
                Bundle markers=new Bundle();
                for(String marker:new String[]{"LoomControlGateLauncher","LoomControlGateVerifiedPeer","LoomControlGateAuthenticatedSystem","LoomControlGateReactionToggleCount","LoomControlGateCancelNoMutation","LoomControlGateSameAuthorEdit","LoomControlGateRejectNonAuthorEdit","LoomControlGateOwnDelete","LoomControlGateActualFoldAfterRestart"})markers.putString(marker,"pass");
                InstrumentationRegistry.getInstrumentation().sendStatus(0,markers);
            }
        }finally{HttpsURLConnection.setDefaultSSLSocketFactory(before);}
    }
}
