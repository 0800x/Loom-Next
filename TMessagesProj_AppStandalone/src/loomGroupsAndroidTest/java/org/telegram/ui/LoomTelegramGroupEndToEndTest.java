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
    private static org.hamcrest.Matcher<android.view.View> memberRow(String label){
        return allOf(isAssignableFrom(org.telegram.ui.Cells.UserCell.class),withContentDescription(label));
    }
    private static void scrollToRosterEnd(ActivityScenario<LaunchActivity> app){
        app.onActivity(a->{
            BaseFragment top=a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);
            assertEquals(ProfileActivity.class,top.getClass());
            org.telegram.ui.Components.RecyclerListView list=((ProfileActivity)top).getLoomGroupList();
            assertNotNull(list);assertNotNull(list.getAdapter());int count=list.getAdapter().getItemCount();
            if(count>0)list.scrollToPosition(count-1);
        });
    }
    private static androidx.test.espresso.ViewInteraction awaitRosterRow(ActivityScenario<LaunchActivity> app,String label)throws Exception{
        long deadline=System.currentTimeMillis()+120000;Throwable last=null;
        do{
            scrollToRosterEnd(app);
            try{
                androidx.test.espresso.ViewInteraction v=androidx.test.espresso.Espresso.onView(allOf(memberRow(label),isDisplayed()));
                v.check(androidx.test.espresso.assertion.ViewAssertions.matches(isDisplayed()));return v;
            }catch(AssertionError|RuntimeException failure){last=failure;Thread.sleep(300);}
        }while(System.currentTimeMillis()<deadline);
        throw new AssertionError("Expected genuine verified roster cell missing",last);
    }
    private static int rosterItemCount(ActivityScenario<LaunchActivity> app){
        java.util.concurrent.atomic.AtomicInteger n=new java.util.concurrent.atomic.AtomicInteger();
        app.onActivity(a->{ProfileActivity p=(ProfileActivity)a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);
            n.set(p.getLoomGroupList().getAdapter().getItemCount());});
        return n.get();
    }
    private static void taggedDialogAction(int label,int button)throws Exception{
        waitFor(allOf(withText(label),withTagValue(is((Object)button))),true).perform(click());
    }
    private static void awaitManagementReady(ActivityScenario<LaunchActivity> app)throws Exception{
        long deadline=System.currentTimeMillis()+120000;Throwable last=null;
        do{
            app.onActivity(a->{ProfileActivity p=(ProfileActivity)a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);
                org.telegram.ui.Components.RecyclerListView list=p.getLoomGroupList();if(list.getAdapter().getItemCount()>6)list.scrollToPosition(6);});
            try{
                androidx.test.espresso.Espresso.onView(allOf(isAssignableFrom(org.telegram.ui.Cells.TextCell.class),
                        withContentDescription(org.telegram.messenger.R.string.AddMember),isDisplayed()))
                        .check(androidx.test.espresso.assertion.ViewAssertions.matches(isEnabled()));return;
            }catch(AssertionError|RuntimeException failure){last=failure;Thread.sleep(300);}
        }while(System.currentTimeMillis()<deadline);
        throw new AssertionError("Actual owner management capability never became ready",last);
    }
    private static void inspectRemoval(ActivityScenario<LaunchActivity> app,String peerLabel,GroupPeerFixture peer,String mlsFingerprint)throws Exception{
        awaitManagementReady(app);awaitRosterRow(app,peerLabel).perform(click());
        visible(withText(org.telegram.messenger.R.string.LoomGroupDeviceDetails));
        visible(withText(allOf(containsString(peer.identityFingerprint),containsString(peer.deviceFingerprint),containsString(mlsFingerprint))));
        taggedDialogAction(org.telegram.messenger.R.string.Remove,android.content.DialogInterface.BUTTON_POSITIVE);
        visible(withText(org.telegram.messenger.R.string.LoomGroupConfirmRemove));
        visible(withText(allOf(containsString(peer.identityFingerprint),containsString(peer.deviceFingerprint),containsString(mlsFingerprint))));
    }
    private static void rosterRemoval(ActivityScenario<LaunchActivity> app,Context context,String title,String nativeAddress,
            GroupPeerFixture peer,LoomGroupCoordinator.GroupRef group)throws Exception{
        LoomGroupCoordinator.Roster initial=peer.currentMembership(group);
        assertEquals(LoomGroupCoordinator.Role.MEMBER,initial.selfRole);assertFalse(initial.canAdd);
        LoomGroupCoordinator.Member remote=null,owner=null;
        for(LoomGroupCoordinator.Member m:initial.members){if(m.currentDevice)remote=m;if(nativeAddress.equals(m.address))owner=m;}
        assertNotNull(remote);assertNotNull(owner);assertEquals(LoomGroupCoordinator.Role.OWNER,owner.role);
        assertEquals(LoomGroupCoordinator.Role.MEMBER,remote.role);assertEquals(peer.deviceFingerprint,remote.deviceFingerprint);
        String mlsFingerprint=remote.mlsFingerprint;assertNotNull(mlsFingerprint);assertNotEquals(peer.deviceFingerprint,mlsFingerprint);
        visible(allOf(isAssignableFrom(org.telegram.ui.Components.ChatAvatarContainer.class),withContentDescription(title))).perform(click());
        fragment(app,ProfileActivity.class);
        String ownerLabel=nativeAddress+", "+context.getString(io.loom.next.session.core.R.string.loom_group_role_owner)+" · "+context.getString(org.telegram.messenger.R.string.LoomGroupThisDevice);
        String peerLabel=peer.address+", "+context.getString(io.loom.next.session.core.R.string.loom_group_role_member);
        awaitManagementReady(app);awaitRosterRow(app,ownerLabel).perform(click());
        visible(withText(org.telegram.messenger.R.string.LoomGroupDeviceDetails));
        visible(withText(allOf(containsString(owner.identityFingerprint),containsString(owner.deviceFingerprint),containsString(owner.mlsFingerprint))));
        androidx.test.espresso.Espresso.onView(allOf(withText(org.telegram.messenger.R.string.Remove),
                withTagValue(is((Object)android.content.DialogInterface.BUTTON_POSITIVE))))
                .check(androidx.test.espresso.assertion.ViewAssertions.doesNotExist());
        taggedDialogAction(org.telegram.messenger.R.string.Close,android.content.DialogInterface.BUTTON_NEGATIVE);
        awaitRosterRow(app,peerLabel);
        int before=rosterItemCount(app);
        inspectRemoval(app,peerLabel,peer,mlsFingerprint);
        taggedDialogAction(org.telegram.messenger.R.string.Cancel,android.content.DialogInterface.BUTTON_NEGATIVE);
        // Cancellation must change no actual native/server membership checkpoint.
        LoomGroupCoordinator.Roster unchanged=peer.currentMembership(group);
        assertEquals(initial.epoch,unchanged.epoch);assertEquals(initial.revision,unchanged.revision);
        awaitRosterRow(app,ownerLabel);awaitRosterRow(app,peerLabel);
        assertEquals(before,rosterItemCount(app));
        inspectRemoval(app,peerLabel,peer,mlsFingerprint);
        taggedDialogAction(org.telegram.messenger.R.string.Remove,android.content.DialogInterface.BUTTON_POSITIVE);
        // Await actual remote native application then exact owner-only genuine UI roster.
        peer.assertRemoved(group,initial.epoch,nativeAddress);
        long deadline=System.currentTimeMillis()+120000;
        do{
            scrollToRosterEnd(app);
            if(rosterItemCount(app)==before-1){
                awaitRosterRow(app,ownerLabel);
                androidx.test.espresso.Espresso.onView(memberRow(peerLabel)).check(androidx.test.espresso.assertion.ViewAssertions.doesNotExist());
                return;
            }
            Thread.sleep(300);
        }while(System.currentTimeMillis()<deadline);
        throw new AssertionError("Authenticated local roster did not remove the exact member");
    }
    private static void stage(String name){Bundle b=new Bundle();b.putString("LoomStage",name);InstrumentationRegistry.getInstrumentation().sendStatus(1,b);}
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
                app.onActivity(a->assertEquals(LaunchActivity.class,a.getClass()));stage("group-launcher");
                fragment(app,LoginActivity.class);
                fill(R.string.loom_node_address,endpoint);visible(withContentDescription(R.string.loom_continue)).perform(click());
                visible(withText(containsString(n.fingerprint)));dialogPositive(R.string.trust_node).perform(click());
                visible(withText(R.string.loom_create_account)).perform(click());
                fill(R.string.loom_username,nativeName);fill(R.string.loom_display_name,"CI native group");fill(R.string.loom_password,"disposable-group-ci-password-42");
                visible(withContentDescription(R.string.loom_create_account)).perform(click());
                waitFor(allOf(withId(android.R.id.button2),withText(R.string.loom_native_backup_later)),true).perform(click());
                fragment(app,DialogsActivity.class);
                peer.confirmNative(nativeAddress);stage("group-native-enrolled");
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
                fragment(app,GroupCreateActivity.class);stage("group-real-selector");
                app.onActivity(a->{GroupCreateActivity g=(GroupCreateActivity)a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);assertNotNull(g.getLoomMemberList());assertNull(g.getLoomSelection());});
                visible(allOf(isAssignableFrom(GroupCreateUserCell.class),withContentDescription(peerName+", "+peer.address))).perform(click());
                visible(allOf(isAssignableFrom(GroupCreateUserCell.class),withContentDescription(peerName+", "+peer.deviceFingerprint))).perform(click());
                visible(withText(allOf(containsString(peer.identityFingerprint),containsString(peer.deviceFingerprint))));
                waitFor(allOf(withText(org.telegram.messenger.R.string.LoomGroupCompared),withTagValue(is((Object)android.content.DialogInterface.BUTTON_POSITIVE))),true).perform(click());
                waitFor(withText(org.telegram.messenger.R.string.LoomGroupContinue),true).perform(click());
                fragment(app,GroupCreateFinalActivity.class);stage("group-real-final");
                visible(withText(containsString(peer.deviceFingerprint)));
                fill(org.telegram.messenger.R.string.LoomGroupTitle,title);
                waitFor(withText(org.telegram.messenger.R.string.LoomGroupCreate),true).perform(click());
                fragment(app,ChatActivity.class);
                app.onActivity(a->{BaseFragment top=a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);ChatActivity c=(ChatActivity)top;assertTrue(c.loomConversationId().startsWith("mls:"));assertNotNull(c.getLoomMessageList());assertEquals(ChatActivityEnterView.class,c.getLoomComposer().getClass());});
                LoomGroupCoordinator.GroupRef group=peer.awaitWelcome();stage("group-actual-welcome");
                waitFor(allOf(isAssignableFrom(org.telegram.ui.Components.EditTextCaption.class),isDescendantOfA(isAssignableFrom(ChatActivityEnterView.class))),true).perform(replaceText(first),closeSoftKeyboard());
                waitFor(withContentDescription(org.telegram.messenger.R.string.Send),true).perform(click());
                peer.awaitIncoming(group,first,nativeAddress);stage("group-remote-text");
                peer.send(group,second);
                visible(allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(containsString(second))));
                stage("group-native-text");app.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
                app.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
                fragment(app,ChatActivity.class);
                visible(allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(containsString(second))));
                stage("group-background-resumed");app.recreate();fragment(app,DialogsActivity.class);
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
                stage("group-recreated");rosterRemoval(app,context,title,nativeAddress,peer,group);stage("group-roster-removal");
                Bundle markers=new Bundle();
                for(String marker:new String[]{"LoomGroupGateLauncher","LoomGroupGateExplicitDevicePin","LoomGroupGateSelector","LoomGroupGateFinal","LoomGroupGateActualMlsWelcome","LoomGroupGateBidirectionalText","LoomGroupGateRestart","LoomGroupGateTypedChat","LoomGroupGateActualRoster","LoomGroupGateCancelRemovalUnchanged","LoomGroupGateExplicitRemoval","LoomGroupGateRemovedDeviceCannotSend"})markers.putString(marker,"pass");
                InstrumentationRegistry.getInstrumentation().sendStatus(0,markers);
            }
        }finally{HttpsURLConnection.setDefaultSSLSocketFactory(before);}
    }
}
