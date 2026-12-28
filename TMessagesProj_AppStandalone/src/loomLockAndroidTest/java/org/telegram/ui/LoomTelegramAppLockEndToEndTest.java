package org.telegram.ui;

import android.app.KeyguardManager;
import android.app.UiAutomation;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.util.Base64;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.transport.NodeTransport;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.telegram.ui.Components.PasscodeView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.matcher.ViewMatchers.*;
import static org.hamcrest.Matchers.allOf;
import static org.junit.Assert.*;

/** Disposable actual OS PIN fixture only, no application policy mutation,
 * no synthetic authentication result or app-side credential entry. */
@RunWith(AndroidJUnit4.class)
public final class LoomTelegramAppLockEndToEndTest {
    private static final String ORIGIN="https://127.0.0.1:17483",PKG="io.loom.next.lockcandidate";
    private final UiAutomation automation=InstrumentationRegistry.getInstrumentation().getUiAutomation();
    private final Handler main=new Handler(Looper.getMainLooper());
    private static void stage(String name){Bundle b=new Bundle();b.putString("LoomLockStage",name);InstrumentationRegistry.getInstrumentation().sendStatus(1,b);}
    private <T>T ui(Supplier<T> action)throws Exception{CountDownLatch latch=new CountDownLatch(1);AtomicReference<T> value=new AtomicReference<>();AtomicReference<Throwable> error=new AtomicReference<>();assertTrue(main.post(()->{try{value.set(action.get());}catch(Throwable e){error.set(e);}finally{latch.countDown();}}));assertTrue("Main thread blocked",latch.await(5,TimeUnit.SECONDS));if(error.get()!=null)throw new AssertionError("Real lock UI assertion failed",error.get());return value.get();}
    private interface Probe{boolean run()throws Exception;}
    private static void await(String reason,Probe probe)throws Exception{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(60);do{if(probe.run())return;Thread.sleep(150);}while(System.nanoTime()<end);throw new AssertionError(reason);}
    private void shell(String command)throws Exception{try(ParcelFileDescriptor result=automation.executeShellCommand(command);InputStream in=new ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(result.getFileDescriptor()))){byte[] b=new byte[1024];while(in.read(b)!=-1){/* discard; never log system credential UI */}}}
    private static boolean systemPackage(CharSequence p){return p!=null&&(p.toString().equals("com.android.settings")||p.toString().equals("com.android.systemui")||p.toString().equals("com.google.android.settings")||p.toString().equals("com.google.android.systemui"));}
    private static boolean pinInput(AccessibilityNodeInfo node){if(node.isVisibleToUser()){String id=String.valueOf(node.getViewIdResourceName());if(node.isPassword()||id.endsWith(":id/password_entry")||id.endsWith(":id/pinEntry")||id.endsWith(":id/pin_entry")||id.endsWith(":id/key0"))return true;}for(int i=0;i<node.getChildCount();i++){AccessibilityNodeInfo child=node.getChild(i);if(child!=null){try{if(pinInput(child))return true;}finally{child.recycle();}}}return false;}
    private boolean credentialScreen(){AccessibilityNodeInfo root=automation.getRootInActiveWindow();if(root==null)return false;try{if(!systemPackage(root.getPackageName()))return false;if(pinInput(root))return true;for(String title:new String[]{"Use PIN","Use screen lock","Use password","Use device credential"}){for(AccessibilityNodeInfo candidate:root.findAccessibilityNodeInfosByText(title)){try{if(candidate.isVisibleToUser()&&candidate.isClickable()&&title.contentEquals(candidate.getText()))candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK);}finally{candidate.recycle();}}}return false;}finally{root.recycle();}}
    private boolean wrongPinObserved(){AccessibilityNodeInfo root=automation.getRootInActiveWindow();if(root==null)return false;try{if(!systemPackage(root.getPackageName())||!pinInput(root))return false;for(String text:new String[]{"Wrong PIN","Incorrect PIN","Try again"}){for(AccessibilityNodeInfo n:root.findAccessibilityNodeInfosByText(text)){try{if(n.isVisibleToUser()&&n.getText()!=null&&n.getText().toString().contains(text))return true;}finally{n.recycle();}}}return false;}finally{root.recycle();}}
    private void pin(boolean correct)throws Exception{await("Actual system-owned credential window missing",this::credentialScreen);shell(correct?"input keyevent KEYCODE_2 KEYCODE_5 KEYCODE_8 KEYCODE_0":"input keyevent KEYCODE_1 KEYCODE_1 KEYCODE_1 KEYCODE_1");shell("input keyevent 66");}
    private void cancelCredential()throws Exception{await("Actual system-owned credential window missing",this::credentialScreen);shell("input keyevent 4");}
    private static PasscodeView lock(View v){if(v instanceof PasscodeView&&((PasscodeView)v).isLoomLockView()&&v.isShown())return (PasscodeView)v;if(v instanceof ViewGroup){ViewGroup g=(ViewGroup)v;for(int i=0;i<g.getChildCount();i++){PasscodeView p=lock(g.getChildAt(i));if(p!=null)return p;}}return null;}
    private static boolean dialogs(LaunchActivity a){return a.actionBarLayout!=null&&!a.actionBarLayout.getFragmentStack().isEmpty()&&a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1).getClass()==DialogsActivity.class;}
    private static boolean settingsShown(LaunchActivity a){return a.actionBarLayout!=null&&!a.actionBarLayout.getFragmentStack().isEmpty()&&a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1).getClass()==SettingsActivity.class;}
    private void awaitDialogs(LaunchActivity a)throws Exception{await("Actual enrolled DialogsActivity missing",()->ui(()->dialogs(a)&&lock(a.getWindow().getDecorView())==null&&a.hasWindowFocus()));}
    private void opaque(LaunchActivity a)throws Exception{await("Actual opaque PasscodeView missing",()->ui(()->{PasscodeView p=lock(a.getWindow().getDecorView());return p!=null&&a.frameLayout.getVisibility()==View.INVISIBLE&&a.frameLayout.getImportantForAccessibility()==View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS&&a.actionBarLayout.getFragmentStack().isEmpty()&&(a.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0;}));}
    private void tapUnlock(LaunchActivity a)throws Exception{await("Real unlock control not available",()->ui(()->{PasscodeView p=lock(a.getWindow().getDecorView());return p!=null&&!p.isLoomAuthenticating()&&p.getLoomUnlockButton().isEnabled()&&a.hasWindowFocus();}));assertTrue(ui(()->lock(a.getWindow().getDecorView()).getLoomUnlockButton().performClick()));}
    private static void settings()throws Exception{LoomTelegramEndToEndTest.visible(withContentDescription(org.telegram.messenger.R.string.AccDescrOpenMenu)).perform(click());LoomTelegramEndToEndTest.visible(allOf(withText(org.telegram.messenger.R.string.Settings),isDescendantOfA(isAssignableFrom(org.telegram.ui.Cells.DrawerActionCell.class)))).perform(click());}
    private static androidx.recyclerview.widget.RecyclerView settingsList(View v){if(v instanceof androidx.recyclerview.widget.RecyclerView)return (androidx.recyclerview.widget.RecyclerView)v;if(v instanceof ViewGroup){ViewGroup g=(ViewGroup)v;for(int i=0;i<g.getChildCount();i++){androidx.recyclerview.widget.RecyclerView child=settingsList(g.getChildAt(i));if(child!=null)return child;}}return null;}
    private void revealLockSetting(LaunchActivity a)throws Exception{await("Actual SettingsActivity and list missing",()->ui(()->{if(!settingsShown(a))return false;androidx.recyclerview.widget.RecyclerView list=settingsList(a.getWindow().getDecorView());if(list==null||list.getAdapter()==null||list.getAdapter().getItemCount()<9)return false;list.scrollToPosition(6);return true;}));}
    private void settingClick(LaunchActivity a)throws Exception{revealLockSetting(a);LoomTelegramEndToEndTest.visible(withText(org.telegram.messenger.R.string.LoomDeviceAppLockSetting)).perform(click());LoomTelegramEndToEndTest.dialogPositive(android.R.string.ok).perform(click());}
    /** A system credential prompt need not pause the Activity. The actual
     * authenticated disable then refreshes Settings in place; if it did pause,
     * real lock-and-drain restoration returns through Dialogs. Both must show
     * the persisted disabled policy via the real Settings UI before reopening. */
    private void awaitAuthenticatedDisable(LaunchActivity a)throws Exception{
        await("Actual authenticated disable did not reveal an unlocked route",()->ui(()->(settingsShown(a)||dialogs(a))&&lock(a.getWindow().getDecorView())==null&&a.hasWindowFocus()));
        if(ui(()->dialogs(a)))settings();
        revealLockSetting(a);
        LoomTelegramEndToEndTest.visible(allOf(withText(org.telegram.messenger.R.string.LoomDeviceAppLockDisabled),
                isDescendantOfA(allOf(isAssignableFrom(SettingsActivity.SettingCell.class),
                        withTagValue(org.hamcrest.Matchers.is((Object)SettingsActivity.LoomSettingsAction.APP_LOCK))))));
        androidx.test.espresso.Espresso.pressBack();awaitDialogs(a);
    }
    private void reopen()throws Exception{shell("input keyevent 3");Thread.sleep(500);shell("am start -n "+PKG+"/org.telegram.ui.LaunchActivity");}
    @Test public void genuineDeviceCredentialAppLock()throws Exception{
        android.accessibilityservice.AccessibilityServiceInfo ai=automation.getServiceInfo();ai.flags|=android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;automation.setServiceInfo(ai);Bundle args=InstrumentationRegistry.getArguments();assertEquals(ORIGIN,args.getString("loomTestNode"));assertEquals("true",args.getString("loomDisposablePinFixture"));Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();assertEquals(PKG,context.getPackageName());assertTrue(((KeyguardManager)context.getSystemService(Context.KEYGUARD_SERVICE)).isDeviceSecure());
        KeyStore trust=KeyStore.getInstance(KeyStore.getDefaultType());trust.load(null);trust.setCertificateEntry("disposable",CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(Base64.decode(args.getString("loomTestCa"),Base64.DEFAULT))));TrustManagerFactory managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());managers.init(trust);SSLContext tls=SSLContext.getInstance("TLS");tls.init(null,managers.getTrustManagers(),null);SSLSocketFactory prior=HttpsURLConnection.getDefaultSSLSocketFactory();HttpsURLConnection.setDefaultSSLSocketFactory(tls.getSocketFactory());
        try{JSONObject raw=new JSONObject(NodeTransport.fetchDiscovery(ORIGIN));DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(ORIGIN,raw.getString("endpoint"),raw.getString("protocol"),raw.getString("nodeId"),raw.getString("publicKey"),raw.getString("signature"));
            try(ActivityScenario<LaunchActivity> app=ActivityScenario.launch(LaunchActivity.class)){
                AtomicReference<LaunchActivity> ref=new AtomicReference<>();app.onActivity(ref::set);LaunchActivity a=ref.get();assertNotNull(a);stage("actual-launcher");LoomLoginUiHarness login=new LoomLoginUiHarness(app);login.node(ORIGIN);login.pressContinue();login.trust(n.fingerprint);login.chooseCreate();login.credentials("lock"+UUID.randomUUID().toString().replace("-","").substring(0,12),"Lock fixture","disposable-lock-ci-password-42");login.submitCreate();login.backupLater(false);awaitDialogs(a);
                settings();settingClick(a);pin(true);LoomTelegramEndToEndTest.visible(withText(org.telegram.messenger.R.string.LoomDeviceAppLockEnabled));stage("explicit-system-opt-in");
                reopen();cancelCredential();opaque(a);stage("background-opaque-cancel");tapUnlock(a);pin(false);await("Actual OS rejected wrong PIN",this::wrongPinObserved);cancelCredential();opaque(a);tapUnlock(a);pin(true);awaitDialogs(a);stage("verified-unlock");
                // Recreate actual launcher (not fabricated host or forced auth callback).
                app.recreate();app.onActivity(ref::set);LaunchActivity recreated=ref.get();assertNotSame(a,recreated);cancelCredential();opaque(recreated);tapUnlock(recreated);pin(true);awaitDialogs(recreated);stage("recreation-retains-opt-in");
                settings();settingClick(recreated);pin(true);awaitAuthenticatedDisable(recreated);reopen();awaitDialogs(recreated);stage("authenticated-disable");
                Bundle evidence=new Bundle();for(String key:new String[]{"LoomLockGateLauncher","LoomLockGateOptInSystemAuth","LoomLockGateBackgroundOpaque","LoomLockGateCancelWrongPin","LoomLockGateVerifiedUnlock","LoomLockGateRecreation","LoomLockGateDisableAuthenticated"})evidence.putString(key,"pass");InstrumentationRegistry.getInstrumentation().sendStatus(1,evidence);
            }
        }finally{HttpsURLConnection.setDefaultSSLSocketFactory(prior);}
    }
}
