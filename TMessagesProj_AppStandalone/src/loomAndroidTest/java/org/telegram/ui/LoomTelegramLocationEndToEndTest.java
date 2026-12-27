package org.telegram.ui;

import android.Manifest;
import android.app.Instrumentation;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.net.Uri;
import android.util.Base64;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.UiAutomation;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.espresso.intent.Intents;
import org.telegram.messenger.web.R;
import org.telegram.messenger.BuildVars;
import org.telegram.ui.Cells.ChatMessageCell;
import org.telegram.ui.Cells.DialogCell;
import org.telegram.ui.Cells.SendLocationCell;
import org.telegram.ui.Cells.SharingLiveLocationCell;
import org.telegram.ui.Components.ChatActivityEnterView;
import io.loom.next.auth.AccountIdentity;
import io.loom.next.auth.DeviceBundle;
import io.loom.next.auth.DirectControl;
import io.loom.next.auth.LocationContentCodec;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.session.AccountApi;
import io.loom.next.session.ChatApi;
import io.loom.next.session.NativePublicEnrollmentFixture;
import io.loom.next.transport.NodeTransport;
import java.io.ByteArrayInputStream;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import javax.net.ssl.*;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;
import static org.hamcrest.Matchers.*;
import static androidx.test.espresso.action.ViewActions.*;
import static androidx.test.espresso.matcher.ViewMatchers.*;
import static androidx.test.espresso.intent.matcher.IntentMatchers.hasAction;
import static org.telegram.ui.LoomTelegramEndToEndTest.*;

@RunWith(AndroidJUnit4.class)
public final class LoomTelegramLocationEndToEndTest {
    private static final String ORIGIN="https://127.0.0.1:17483",PEER="CI static location peer";
    // Arbitrary synthetic open-ocean coordinate: injected only by hosted AVD console.
    private static final double GPS_LAT=12.345678,GPS_LON=-123.456789,IN_LAT=-22.25,IN_LON=66.75;
    private static void stage(String name){Bundle b=new Bundle();b.putString("LoomStage",name);InstrumentationRegistry.getInstrumentation().sendStatus(1,b);}
    private static final class Remote implements AutoCloseable{
        final byte[] entropy=DeviceBundle.generateSecret(),sign=DeviceBundle.generateSecret(),agree=DeviceBundle.generateSecret();
        final AccountIdentity root=AccountIdentity.fromEntropy(entropy);final AccountApi.Session session;final ChatApi api;
        ChatApi.Peer own,nativePeer;
        Remote(DiscoveryVerifier.Verified n)throws Exception{
            AccountApi account=new AccountApi(n,n.nodeId);
            AccountApi.Session initial=account.register(unique("geopeer"),PEER,"disposable-location-ci-password-42","CI location peer",root).session;
            AccountApi.PublishedDevice p=account.publishInitialBundle(initial,DeviceBundle.create(entropy,sign,agree,initial.deviceId,"CI location peer",System.currentTimeMillis()),sign);
            session=account.refresh(initial,p,sign);api=new ChatApi(n,n.nodeId,session,sign);
        }
        void verifyNative(NativePublicEnrollmentFixture known)throws Exception{
            own=api.resolvePeer(session.address);own.requirePin(root.identityId,root.publicKey);
            nativePeer=api.resolvePeer(known.address);nativePeer.requirePin(known.identityId,known.rootPublicKey);assertEquals(known.deviceFingerprint,nativePeer.requireDevice(known.deviceId).fingerprint);
        }
        ChatApi.Event await(String nativeAddress,long previous)throws Exception{
            long deadline=System.currentTimeMillis()+90000;
            do{for(ChatApi.Event e:api.sync(null,200).events)if("message.created".equals(e.kind)&&nativeAddress.equals(e.payload.optString("senderAddress"))&&e.payload.optLong("serverOrder")>previous)return e;Thread.sleep(500);}
            while(System.currentTimeMillis()<deadline);throw new AssertionError("Expected new actual authenticated recipient event");
        }
        void assertNoSend(String nativeAddress,long previous)throws Exception{
            long end=System.currentTimeMillis()+4000;
            do{for(ChatApi.Event e:api.sync(null,200).events)assertFalse("Message sent before explicit location send","message.created".equals(e.kind)&&nativeAddress.equals(e.payload.optString("senderAddress"))&&e.payload.optLong("serverOrder")>previous);Thread.sleep(500);}
            while(System.currentTimeMillis()<end);
        }
        void deleteAndAwaitRecipient(String conversation,String client)throws Exception{
            String id=UUID.randomUUID().toString();
            api.send(api.prepareControl(conversation,own,nativePeer,DirectControl.delete(client),id));
            long end=System.currentTimeMillis()+90000;
            do{for(ChatApi.Event e:api.sync(null,200).events)
                if("message.delivered".equals(e.kind)&&id.equals(e.payload.optString("clientId"))&&"recipient-device".equals(e.payload.optString("deliveryEvidence")))return;
                Thread.sleep(500);
            }while(System.currentTimeMillis()<end);
            throw new AssertionError("Native device did not acknowledge authenticated location deletion");
        }
        @Override public void close(){api.close();Arrays.fill(entropy,(byte)0);Arrays.fill(sign,(byte)0);Arrays.fill(agree,(byte)0);}
    }
    private static org.hamcrest.Matcher<View> sendLocation(int label){
        return allOf(isAssignableFrom(SendLocationCell.class),withContentDescription(startsWith(
                InstrumentationRegistry.getInstrumentation().getTargetContext().getString(label)+", ")));
    }
    private static org.hamcrest.Matcher<View> locationCell(double lat,double lon){return locationCell(lat,lon,ChatActivity.LoomLocationState.STATIC);}
    private static org.hamcrest.Matcher<View> locationCell(double lat,double lon,ChatActivity.LoomLocationState state){
        String coords=ChatActivity.LoomLocationRow.formatCoordinates(lat,lon);
        return new org.hamcrest.TypeSafeMatcher<View>(){
            @Override protected boolean matchesSafely(View v){
                return v instanceof ChatMessageCell&&((ChatMessageCell)v).hasLoomLocation()
                        &&((ChatMessageCell)v).getLoomLocationState()==state
                        &&v.getContentDescription()!=null&&v.getContentDescription().toString().contains(coords);
            }
            @Override public void describeTo(org.hamcrest.Description d){d.appendText("Actual original authenticated location cell");}
        };
    }
    private static void openPicker(ActivityScenario<LaunchActivity> app)throws Exception{
        visible(withContentDescription(org.telegram.messenger.R.string.AccDescrAttachButton)).perform(click());
        visible(withContentDescription(org.telegram.messenger.R.string.LoomLocationTitle)).perform(click());fragment(app,LocationActivity.class);
        app.onActivity(a->{LocationActivity location=(LocationActivity)a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);
            assertNotNull(location.getLoomLocationList());assertTrue(location.getLoomLocationList().getAdapter() instanceof org.telegram.ui.Adapters.LocationActivityAdapter);
            assertFalse(location.hasLoomFix());});
        visible(sendLocation(org.telegram.messenger.R.string.SendLocation)).check(androidx.test.espresso.assertion.ViewAssertions.matches(not(isEnabled())));
    }
    private static boolean clickNode(AccessibilityNodeInfo node){
        for(int i=0;i<5&&node!=null;i++){
            if(node.isClickable()&&node.isEnabled()&&node.performAction(AccessibilityNodeInfo.ACTION_CLICK))return true;
            node=node.getParent();
        }
        return false;
    }
    private static boolean clickId(AccessibilityNodeInfo root,String id){
        List<AccessibilityNodeInfo> nodes=root.findAccessibilityNodeInfosByViewId(id);
        for(AccessibilityNodeInfo node:nodes)if(clickNode(node))return true;return false;
    }
    /** Only actual Android permissioncontroller UI, never shell pm grant / synthetic application fix. */
    private static void allowPreciseForeground(Context c)throws Exception{
        UiAutomation automation=InstrumentationRegistry.getInstrumentation().getUiAutomation();
        AccessibilityServiceInfo original=automation.getServiceInfo();
        int flags=original.flags;
        original.flags|=AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;automation.setServiceInfo(original);
        try{
            long end=System.currentTimeMillis()+30000;boolean clicked=false,seen=false;
            do{
                AccessibilityNodeInfo root=automation.getRootInActiveWindow();
                if(root!=null){
                    String pkg=String.valueOf(root.getPackageName());
                    if(pkg.equals("com.android.permissioncontroller")||pkg.equals("com.google.android.permissioncontroller")){
                        seen=true;
                        // Actual API35 precise-option view if present. Precise is otherwise the platform default.
                        clickId(root,pkg+":id/permission_location_accuracy_radio_fine");
                        if(!clickId(root,pkg+":id/permission_allow_foreground_only_button")){
                            for(AccessibilityNodeInfo option:root.findAccessibilityNodeInfosByText("While using the app"))
                                if(clickNode(option)){clicked=true;break;}
                        }else clicked=true;
                    }
                    root.recycle();
                }
                if(clicked&&c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED)break;
                Thread.sleep(200);
            }while(System.currentTimeMillis()<end);
            assertTrue("Actual foreground permission controller choice absent",seen&&clicked);
            assertEquals(PackageManager.PERMISSION_GRANTED,c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION));
            assertEquals(PackageManager.PERMISSION_GRANTED,c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION));
            assertNotEquals(PackageManager.PERMISSION_GRANTED,c.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION));
        }finally{original.flags=flags;automation.setServiceInfo(original);}
    }
    private static void fixReady(ActivityScenario<LaunchActivity> app)throws Exception{
        // Host deliberately requires a fresh explicit request after OS consent.
        waitFor(sendLocation(org.telegram.messenger.R.string.LoomLocationGetFix),true).perform(click());
        waitFor(sendLocation(org.telegram.messenger.R.string.SendLocation),true);
        app.onActivity(a->{LocationActivity location=(LocationActivity)a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);
            assertTrue(location.hasLoomFix());assertEquals(4,location.getLoomLocationList().getAdapter().getItemCount());});
        // No live controls until a durable stop protocol is available.
        androidx.test.espresso.Espresso.onView(sendLocation(org.telegram.messenger.R.string.SendLiveLocation)).check(androidx.test.espresso.assertion.ViewAssertions.doesNotExist());
    }
    private static org.hamcrest.Matcher<View> peerDialog(){
        return new org.hamcrest.TypeSafeMatcher<View>(){
            @Override protected boolean matchesSafely(View v){
                if(!(v instanceof DialogCell))return false;AccessibilityNodeInfo info=v.createAccessibilityNodeInfo();if(info==null)return false;
                try{return info.getContentDescription()!=null&&info.getContentDescription().toString().contains(PEER);}finally{info.recycle();}
            }
            @Override public void describeTo(org.hamcrest.Description d){d.appendText("Original peer dialog row");}
        };
    }
    @Test public void genuineStaticLocationPermissionAndPrivateViewer()throws Exception{
        Bundle args=InstrumentationRegistry.getArguments();assertEquals(ORIGIN,args.getString("loomTestNode"));assertEquals(0,BuildVars.APP_ID);assertEquals("",BuildVars.APP_HASH);
        Certificate cert=CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(Base64.decode(args.getString("loomTestCa"),Base64.DEFAULT)));
        KeyStore trust=KeyStore.getInstance(KeyStore.getDefaultType());trust.load(null);trust.setCertificateEntry("disposable",cert);
        TrustManagerFactory managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());managers.init(trust);
        SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(null,managers.getTrustManagers(),null);
        SSLSocketFactory before=HttpsURLConnection.getDefaultSSLSocketFactory();HttpsURLConnection.setDefaultSSLSocketFactory(ssl.getSocketFactory());
        try{
            JSONObject raw=new JSONObject(NodeTransport.fetchDiscovery(ORIGIN));
            DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(ORIGIN,raw.getString("endpoint"),raw.getString("protocol"),raw.getString("nodeId"),raw.getString("publicKey"),raw.getString("signature"));
            Context c=InstrumentationRegistry.getInstrumentation().getTargetContext();assertEquals("io.loom.next.telegrampreview",c.getPackageName());
            assertNotEquals(PackageManager.PERMISSION_GRANTED,c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION));
            assertNotEquals(PackageManager.PERMISSION_GRANTED,c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION));
            assertFalse(Arrays.asList(c.getPackageManager().getPackageInfo(c.getPackageName(),PackageManager.GET_PERMISSIONS).requestedPermissions).contains(Manifest.permission.ACCESS_BACKGROUND_LOCATION));
            String nativeName=unique("geonative"),nativeAddress="@"+nativeName+":"+n.authority;
            try(Remote peer=new Remote(n);ActivityScenario<LaunchActivity> app=ActivityScenario.launch(LaunchActivity.class)){
                stage("location-disposable-peer");
                fragment(app,LoginActivity.class);fill(R.string.loom_node_address,ORIGIN);visible(withContentDescription(R.string.loom_continue)).perform(click());visible(withText(containsString(n.fingerprint)));dialogPositive(R.string.trust_node).perform(click());
                visible(withText(R.string.loom_create_account)).perform(click());fill(R.string.loom_username,nativeName);fill(R.string.loom_display_name,"CI location native");fill(R.string.loom_password,"disposable-location-native-password-42");
                visible(withContentDescription(R.string.loom_create_account)).perform(click());waitFor(allOf(withId(android.R.id.button2),withText(R.string.loom_native_backup_later)),true).perform(click());fragment(app,DialogsActivity.class);
                NativePublicEnrollmentFixture known=NativePublicEnrollmentFixture.read(c,n);assertEquals(nativeAddress,known.address);peer.verifyNative(known);
                visible(allOf(withContentDescription(org.telegram.messenger.R.string.NewMessageTitle),isAssignableFrom(org.telegram.ui.Components.FragmentFloatingButton.class))).perform(click());fragment(app,ContactsActivity.class);
                visible(withContentDescription(org.telegram.messenger.R.string.SearchContacts)).perform(click());fill(org.telegram.messenger.R.string.LoomContactSearchHint,peer.session.address);
                visible(allOf(isAssignableFrom(org.telegram.ui.Cells.TextCell.class),withContentDescription(c.getString(org.telegram.messenger.R.string.LoomContactLookupTitle,peer.session.address)))).perform(click());visible(withText(containsString(peer.root.fingerprint)));dialogPositive(R.string.loom_chat_pin_peer).perform(click());fragment(app,ChatActivity.class);
                waitFor(allOf(isAssignableFrom(org.telegram.ui.Components.EditTextCaption.class),isDescendantOfA(isAssignableFrom(ChatActivityEnterView.class))),true).perform(replaceText("CI known location conversation"),closeSoftKeyboard());waitFor(withContentDescription(org.telegram.messenger.R.string.Send),true).perform(click());
                ChatApi.Event baseline=peer.await(nativeAddress,0);assertEquals("CI known location conversation",peer.api.decryptText(baseline,peer.own,peer.nativePeer,peer.agree));
                long prior=baseline.payload.getLong("serverOrder");String conversation=baseline.payload.getString("conversationId");stage("location-verified-route");
                openPicker(app);assertNotEquals(PackageManager.PERMISSION_GRANTED,c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION));
                waitFor(sendLocation(org.telegram.messenger.R.string.LoomLocationGetFix),true).perform(click());
                allowPreciseForeground(c);fragment(app,LocationActivity.class);stage("location-real-foreground-permission");
                fixReady(app);
                androidx.test.espresso.Espresso.pressBack();fragment(app,ChatActivity.class);peer.assertNoSend(nativeAddress,prior);stage("location-cancel-no-send");
                openPicker(app);long requestedAt=System.currentTimeMillis();fixReady(app);
                waitFor(sendLocation(org.telegram.messenger.R.string.SendLocation),true).perform(click());fragment(app,ChatActivity.class);
                ChatApi.Event sent=peer.await(nativeAddress,prior);assertEquals(conversation,sent.payload.getString("conversationId"));assertEquals("TEXT",sent.payload.getString("type"));
                assertFalse(sent.payload.has("location"));String clear=peer.api.decryptText(sent,peer.own,peer.nativePeer,peer.agree);
                LocationContentCodec.Point point=LocationContentCodec.decode(clear);assertNotNull(point);assertEquals(LocationContentCodec.Kind.STATIC,point.kind);
                assertEquals(GPS_LAT,point.latitude,0.00005);assertEquals(GPS_LON,point.longitude,0.00005);assertTrue(point.atMillis>=requestedAt-120000&&point.atMillis<=System.currentTimeMillis()+120000);
                assertNull(point.sessionId());assertEquals(0,point.untilMillis);assertFalse(point.stopped);assertEquals("",point.caption());
                JSONObject content=new JSONObject(clear.substring(LocationContentCodec.PREFIX.length()));assertEquals(3,content.length());assertEquals(3,content.getJSONObject("location").length());
                visible(locationCell(point.latitude,point.longitude));stage("location-authenticated-gps-send");
                String incoming=LocationContentCodec.encodeStatic(IN_LAT,IN_LON,System.currentTimeMillis(),"");
                String incomingId=UUID.randomUUID().toString();
                peer.api.send(peer.api.prepareText(conversation,peer.own,peer.nativePeer,incoming,incomingId,null));
                Intents.init();
                try{
                    // If a regression tries to leak a geo intent before consent, intercept it
                    // locally and fail the test, never launch an external map app.
                    Intents.intending(hasAction(Intent.ACTION_VIEW)).respondWith(new Instrumentation.ActivityResult(android.app.Activity.RESULT_CANCELED,null));
                    visible(locationCell(IN_LAT,IN_LON)).perform(click());fragment(app,LocationActivity.class);
                    app.onActivity(a->{LocationActivity v=(LocationActivity)a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);
                        assertTrue(v.getLoomLocationList().getAdapter() instanceof org.telegram.ui.Adapters.LocationActivityAdapter);assertFalse(v.hasLoomFix());});
                    visible(allOf(isAssignableFrom(SharingLiveLocationCell.class),withContentDescription(containsString(ChatActivity.LoomLocationRow.formatCoordinates(IN_LAT,IN_LON)))));
                    visible(withText(containsString(c.getString(org.telegram.messenger.R.string.LoomLocationPrivateMap))));
                    waitFor(sendLocation(org.telegram.messenger.R.string.LoomOpenInMaps),true).perform(click());
                    visible(withText(org.telegram.messenger.R.string.LoomLocationExternalWarning));
                    waitFor(allOf(withText(org.telegram.messenger.R.string.Cancel),withTagValue(is((Object)DialogInterface.BUTTON_NEGATIVE))),true).perform(click());
                    Intents.intended(hasAction(Intent.ACTION_VIEW),androidx.test.espresso.intent.VerificationModes.times(0));stage("location-incoming-private-viewer");
                    // Positive handoff is a separate explicit choice. Keep the intercept installed;
                    // assert the exact URI, never open any actual external application.
                    waitFor(sendLocation(org.telegram.messenger.R.string.LoomOpenInMaps),true).perform(click());
                    visible(withText(org.telegram.messenger.R.string.LoomLocationExternalWarning));
                    waitFor(allOf(withText(org.telegram.messenger.R.string.LoomOpenInMaps),withTagValue(is((Object)DialogInterface.BUTTON_POSITIVE))),true).perform(click());
                    org.hamcrest.Matcher<Intent> exact=allOf(hasAction(Intent.ACTION_VIEW),
                            androidx.test.espresso.intent.matcher.IntentMatchers.hasData(Uri.parse("geo:-22.250000,66.750000?q=-22.250000,66.750000")));
                    long handoffDeadline=System.currentTimeMillis()+30000;boolean intercepted=false;
                    do{try{Intents.intended(exact,androidx.test.espresso.intent.VerificationModes.times(1));intercepted=true;}catch(AssertionError waiting){Thread.sleep(200);}}while(!intercepted&&System.currentTimeMillis()<handoffDeadline);
                    assertTrue("Exact explicitly approved synthetic Maps intent not intercepted",intercepted);
                    Intents.intended(hasAction(Intent.ACTION_VIEW),androidx.test.espresso.intent.VerificationModes.times(1));stage("location-explicit-intercepted-maps");
                }finally{Intents.release();}
                androidx.test.espresso.Espresso.pressBack();fragment(app,ChatActivity.class);
                app.recreate();fragment(app,DialogsActivity.class);visible(peerDialog()).perform(click());fragment(app,ChatActivity.class);visible(locationCell(IN_LAT,IN_LON));stage("location-persisted");
                // Delete exact peer-authored point while its real viewer is open. The
                // authenticated removal must revoke the open coordinate screen.
                visible(locationCell(IN_LAT,IN_LON)).perform(click());fragment(app,LocationActivity.class);
                peer.deleteAndAwaitRecipient(conversation,incomingId);fragment(app,ChatActivity.class);
                visible(new org.hamcrest.TypeSafeMatcher<View>(){
                    @Override protected boolean matchesSafely(View v){return v instanceof ChatMessageCell&&((ChatMessageCell)v).isLoomDeleted()&&!((ChatMessageCell)v).hasLoomLocation();}
                    @Override public void describeTo(org.hamcrest.Description d){d.appendText("Deleted exact location tombstone without coordinate/view action");}
                });
                androidx.test.espresso.Espresso.onView(locationCell(IN_LAT,IN_LON)).check(androidx.test.espresso.assertion.ViewAssertions.doesNotExist());stage("location-deleted-viewer");

                // Native outgoing live remains disabled, but authentic existing peer
                // live history must fold into one anchor, never fake an active clock.
                long now=System.currentTimeMillis(),until=now+900000;String liveSession=LocationContentCodec.newSessionId(),anchor=UUID.randomUUID().toString(),caption="CI received live history";
                peer.api.send(peer.api.prepareText(conversation,peer.own,peer.nativePeer,LocationContentCodec.encodeLive(47,10,now,liveSession,until,false,caption),anchor,null));
                visible(allOf(locationCell(47,10,ChatActivity.LoomLocationState.UNKNOWN),withContentDescription(containsString(caption))));
                peer.api.send(peer.api.prepareText(conversation,peer.own,peer.nativePeer,LocationContentCodec.encodeLive(47.1,10.1,now+1000,liveSession,until,false,caption),UUID.randomUUID().toString(),null));
                peer.api.send(peer.api.prepareText(conversation,peer.own,peer.nativePeer,LocationContentCodec.encodeLive(47.2,10.2,now+2000,liveSession,until,true,caption),UUID.randomUUID().toString(),null));
                visible(allOf(locationCell(47.2,10.2,ChatActivity.LoomLocationState.STOPPED),withContentDescription(containsString(caption))));
                androidx.test.espresso.Espresso.onView(locationCell(47,10,ChatActivity.LoomLocationState.UNKNOWN)).check(androidx.test.espresso.assertion.ViewAssertions.doesNotExist());
                stage("location-authenticated-live-history");
                peer.deleteAndAwaitRecipient(conversation,anchor);
                long deleteDeadline=System.currentTimeMillis()+90000;boolean gone=false;
                do{try{androidx.test.espresso.Espresso.onView(locationCell(47.2,10.2,ChatActivity.LoomLocationState.STOPPED)).check(androidx.test.espresso.assertion.ViewAssertions.doesNotExist());gone=true;}catch(AssertionError waiting){Thread.sleep(250);}}while(!gone&&System.currentTimeMillis()<deleteDeadline);
                assertTrue("Deleted authenticated live anchor still visible",gone);
                app.recreate();fragment(app,DialogsActivity.class);visible(peerDialog()).perform(click());fragment(app,ChatActivity.class);
                visible(locationCell(point.latitude,point.longitude));
                androidx.test.espresso.Espresso.onView(locationCell(47.2,10.2,ChatActivity.LoomLocationState.STOPPED)).check(androidx.test.espresso.assertion.ViewAssertions.doesNotExist());
                androidx.test.espresso.Espresso.onView(locationCell(47.1,10.1,ChatActivity.LoomLocationState.UNKNOWN)).check(androidx.test.espresso.assertion.ViewAssertions.doesNotExist());
                stage("location-deleted-live-anchor-persisted");
                Bundle markers=new Bundle();for(String marker:new String[]{"LoomLocationGateLauncher","LoomLocationGateVerifiedPeer","LoomLocationGateExplicitForegroundPermission","LoomLocationGateCancelNoSend","LoomLocationGateActualGpsFix","LoomLocationGateAuthenticatedStaticContent","LoomLocationGateNoLiveControl","LoomLocationGatePrivateIncomingViewer","LoomLocationGateCancelExternalMaps","LoomLocationGateExplicitInterceptedMaps","LoomLocationGateDeletedViewer","LoomLocationGateIncomingLiveFold","LoomLocationGateLiveAnchorDeleted","LoomLocationGateRestart"})markers.putString(marker,"pass");
                InstrumentationRegistry.getInstrumentation().sendStatus(0,markers);
            }
        }finally{HttpsURLConnection.setDefaultSSLSocketFactory(before);}
    }
}
