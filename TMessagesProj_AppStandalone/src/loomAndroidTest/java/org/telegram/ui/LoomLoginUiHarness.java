package org.telegram.ui;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.UiAutomation;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Build;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import org.telegram.messenger.web.R;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.FragmentFloatingButton;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import io.loom.next.auth.AccountIdentity;
import io.loom.next.auth.RecoveryPhrase;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import static org.junit.Assert.*;

/** Test-only actual LoginActivity controls. No host API, fake UI, credential
 * logging or bypass of real discovery, fingerprint confirmation and enrollment.
 * Avoid Espresso's unbounded global idle/IME stabilization while genuine original
 * login progress/cursor animations run. Every UI task has a hard five-second wait. */
public final class LoomLoginUiHarness {
    private final LaunchActivity activity;
    private final Handler main=new Handler(Looper.getMainLooper());
    public LoomLoginUiHarness(ActivityScenario<LaunchActivity> app){
        AtomicReference<LaunchActivity> ref=new AtomicReference<>();app.onActivity(ref::set);activity=ref.get();assertNotNull(activity);
        assertEquals(LaunchActivity.class,activity.getClass());
        assertEquals("https://127.0.0.1:17483",InstrumentationRegistry.getArguments().getString("loomTestNode"));
    }
    private static void stage(String name){Bundle b=new Bundle();b.putString("LoomStage",name);InstrumentationRegistry.getInstrumentation().sendStatus(1,b);}
    private interface Main<T>{T run()throws Exception;}
    private <T>T ui(Main<T> action)throws Exception{
        CountDownLatch done=new CountDownLatch(1);AtomicReference<T> result=new AtomicReference<>();AtomicReference<Throwable> error=new AtomicReference<>();
        assertTrue("Actual setup main handler unavailable",main.post(()->{try{result.set(action.run());}catch(Throwable e){error.set(e);}finally{done.countDown();}}));
        if(!done.await(5,TimeUnit.SECONDS)){
            // Test process only: main-thread method names/line numbers, never heap,
            // UI tree, view text, account identifiers or recovery material.
            StringBuilder stack=new StringBuilder();int count=0;
            for(StackTraceElement frame:Looper.getMainLooper().getThread().getStackTrace()){
                if(count++==24)break;if(stack.length()>0)stack.append(" | ");
                stack.append(frame.getClassName()).append(".").append(frame.getMethodName()).append(":").append(frame.getLineNumber());
            }
            Bundle diagnostic=new Bundle();diagnostic.putString("LoomSetupMainStack",stack.toString());
            InstrumentationRegistry.getInstrumentation().sendStatus(1,diagnostic);
            throw new AssertionError("Actual setup main thread did not execute a visible-control operation within five seconds");
        }
        if(error.get()!=null)throw new AssertionError("Actual setup control operation failed",error.get());return result.get();
    }
    private View loginRoot(){
        if(activity.isDestroyed()||activity.isFinishing()||activity.actionBarLayout==null||activity.actionBarLayout.getFragmentStack().isEmpty())return null;
        BaseFragment top=activity.actionBarLayout.getFragmentStack().get(activity.actionBarLayout.getFragmentStack().size()-1);
        return top.getClass()==LoginActivity.class?activity.getWindow().getDecorView():null;
    }
    private static boolean visible(View v){Rect rect=new Rect();return v.isShown()&&v.isEnabled()&&v.getAlpha()>.5f&&v.getGlobalVisibleRect(rect)&&rect.width()>8&&rect.height()>8;}
    private static void collect(View root,Predicate<View> wanted,List<View> out){
        if(root==null||!root.isShown())return;
        if(visible(root)&&wanted.test(root))out.add(root);
        if(root instanceof ViewGroup){ViewGroup group=(ViewGroup)root;for(int i=0;i<group.getChildCount();i++)collect(group.getChildAt(i),wanted,out);}
    }
    private View unique(Predicate<View> wanted){ArrayList<View> out=new ArrayList<>();collect(loginRoot(),wanted,out);assertTrue("Ambiguous actual setup control",out.size()<=1);return out.isEmpty()?null:out.get(0);}
    public void fill(int hint,String value,String stageName)throws Exception{
        stage(stageName+"-before");long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(45);String expected=activity.getString(hint);
        do{boolean changed=ui(()->{
            View v=unique(w->w instanceof EditTextBoldCursor&&TextUtils.equals(((EditTextBoldCursor)w).getHint(),expected));
            if(v==null)return false;
            // Programmatically replace actual visible edit field using its own TextWatchers,
            // without opening an IME or waiting for unrelated animations. Never call host API.
            EditTextBoldCursor field=(EditTextBoldCursor)v;field.setText(value);field.setSelection(field.length());
            assertTrue("Actual field did not accept disposable input",TextUtils.equals(field.getText(),value));return true;
        });if(changed){stage(stageName+"-after");return;}Thread.sleep(150);}while(System.nanoTime()<end);
        throw new AssertionError("Actual setup edit field unavailable");
    }
    private void click(Predicate<View> match,String stageName)throws Exception{
        stage(stageName+"-before");long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(45);
        do{boolean clicked=ui(()->{View v=unique(match);if(v==null)return false;assertTrue("Original visible setup action rejected click",v.performClick());return true;});
            if(clicked){stage(stageName+"-after");return;}Thread.sleep(150);}while(System.nanoTime()<end);
        throw new AssertionError("Actual setup action unavailable");
    }
    public void node(String origin)throws Exception{fill(R.string.loom_node_address,origin,"login-node-field");}
    public void pressContinue()throws Exception{String title=activity.getString(R.string.loom_continue);click(v->v instanceof FragmentFloatingButton&&v.isClickable()&&TextUtils.equals(v.getContentDescription(),title),"login-node-continue");}
    public void chooseCreate()throws Exception{String title=activity.getString(R.string.loom_create_account);click(v->v instanceof TextView&&v.isClickable()&&TextUtils.equals(((TextView)v).getText(),title),"login-choose-create");}
    public void credentials(String username,String display,String password)throws Exception{
        fill(R.string.loom_username,username,"login-username");fill(R.string.loom_display_name,display,"login-display");fill(R.string.loom_password,password,"login-password");
    }
    public void submitCreate()throws Exception{String title=activity.getString(R.string.loom_create_account);click(v->v instanceof FragmentFloatingButton&&v.isClickable()&&TextUtils.equals(v.getContentDescription(),title),"login-submit-create");}
    private static boolean advertisesClick(AccessibilityNodeInfo node){return node.getActionList().stream().anyMatch(a->a.getId()==AccessibilityNodeInfo.ACTION_CLICK);}
    private static boolean actualClick(AccessibilityNodeInfo node){return node!=null&&node.isVisibleToUser()&&node.isEnabled()&&(node.isClickable()||advertisesClick(node))&&node.performAction(AccessibilityNodeInfo.ACTION_CLICK);}
    public void backupNow()throws Exception{dialogAction(R.string.loom_native_backup_now,"android:id/button1","login-backup-now");}
    public void backupLater(boolean fromPhrase)throws Exception{
        dialogAction(R.string.loom_native_backup_later,fromPhrase?"android:id/button3":"android:id/button2","login-backup-later");
    }
    private void dialogAction(int labelId,String buttonId,String name)throws Exception{
        NativeDialogProbe diagnostic=new NativeDialogProbe();
        try(RecoveryUi recovery=new RecoveryUi()){
            String label=activity.getString(labelId);
            recovery.await(name,root->clickNativeDialogButton(root,buttonId,label,diagnostic)?Boolean.TRUE:null);
        }finally{diagnostic.report(name);}
    }
    /** One aggregate diagnostic per actual dialog selection. Never emit text, UI
     * trees, fingerprint, credentials, resource values or recovery material. */
    private static final class NativeDialogProbe {
        int found;boolean samePackage,visible,enabled,clickable,action,label,clicked;
        void report(String stageName){Bundle b=new Bundle();b.putString("LoomDialogProbeStage",stageName);b.putInt("LoomDialogIdCount",found);b.putBoolean("LoomDialogPackageMatch",samePackage);b.putBoolean("LoomDialogVisible",visible);b.putBoolean("LoomDialogEnabled",enabled);b.putBoolean("LoomDialogClickable",clickable);b.putBoolean("LoomDialogClickAction",action);b.putBoolean("LoomDialogLabelMatch",label);b.putBoolean("LoomDialogClicked",clicked);InstrumentationRegistry.getInstrumentation().sendStatus(1,b);}
    }
    private boolean clickNativeDialogButton(AccessibilityNodeInfo root,String exactId,String exactLabel,NativeDialogProbe diagnostic){
        if(!"android:id/button1".equals(exactId)&&!"android:id/button2".equals(exactId)&&!"android:id/button3".equals(exactId))throw new AssertionError("Invalid native dialog button selector");
        List<AccessibilityNodeInfo> nodes=root.findAccessibilityNodeInfosByViewId(exactId);AccessibilityNodeInfo match=null;
        try{diagnostic.found=Math.max(diagnostic.found,nodes.size());for(AccessibilityNodeInfo node:nodes){
            boolean sameId=exactId.equals(node.getViewIdResourceName());
            boolean samePackage=node.getPackageName()!=null&&activity.getPackageName().contentEquals(node.getPackageName());
            boolean visible=node.isVisibleToUser(),enabled=node.isEnabled(),clickable=node.isClickable(),action=advertisesClick(node),label=sameLabel(node.getText(),exactLabel,true);
            diagnostic.samePackage|=samePackage;diagnostic.visible|=visible;diagnostic.enabled|=enabled;diagnostic.clickable|=clickable;diagnostic.action|=action;diagnostic.label|=label;
            if(sameId&&samePackage&&visible&&enabled&&(clickable||action)&&label){if(match!=null)throw new AssertionError("Ambiguous actual native dialog action");match=node;}
        }if(match==null)return false;diagnostic.clicked=actualClick(match);return diagnostic.clicked;
        }finally{for(AccessibilityNodeInfo node:nodes)node.recycle();}
    }
    /** Sensitive recovery UI only. Never hand a displayed phrase or an editable
     * credential to Espresso, an assertion comparison, a screenshot, or an
     * exception cause. Actual accessibility operations are individually bounded. */
    private final class RecoveryUi implements AutoCloseable {
        final ExecutorService worker=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"Loom recovery UI fixture");t.setDaemon(true);return t;});
        UiAutomation automation;
        int originalFlags;
        boolean flagsSet;
        RecoveryUi(){try{call(()->{automation=InstrumentationRegistry.getInstrumentation().getUiAutomation();AccessibilityServiceInfo info=automation.getServiceInfo();originalFlags=info.flags;info.flags|=AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;automation.setServiceInfo(info);flagsSet=true;return Boolean.TRUE;});}catch(Throwable unavailable){worker.shutdownNow();throw new AssertionError("Actual dialog accessibility session unavailable");}}
        private <T>T call(Callable<T> action){Future<T> task=worker.submit(action);try{return task.get(5,TimeUnit.SECONDS);}catch(Throwable unavailable){task.cancel(true);throw new AssertionError("Actual dialog accessibility operation incomplete");}}
        private interface Probe<T>{T read(AccessibilityNodeInfo root)throws Exception;}
        <T>T await(String stageName,Probe<T> probe)throws Exception{
            stage(stageName+"-before");long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(45);
            do{T result=call(()->{AccessibilityNodeInfo root=automation.getRootInActiveWindow();if(root==null)return null;try{if(!activity.getPackageName().contentEquals(root.getPackageName()==null?"":root.getPackageName()))return null;return probe.read(root);}finally{root.recycle();}});
                if(result!=null){stage(stageName+"-after");return result;}Thread.sleep(150);
            }while(System.nanoTime()<end);
            throw new AssertionError("Expected actual dialog control not reached: "+stageName);
        }
        @Override public void close(){try{if(flagsSet)call(()->{AccessibilityServiceInfo info=automation.getServiceInfo();info.flags=originalFlags;automation.setServiceInfo(info);return Boolean.TRUE;});}catch(Throwable ignored){/* no sensitive cause */}finally{worker.shutdownNow();}}
    }
    private static boolean sameLabel(CharSequence actual,String expected,boolean allowCaseFold){return actual!=null&&(allowCaseFold?expected.equalsIgnoreCase(actual.toString()):TextUtils.equals(actual,expected));}
    private static boolean hasVisibleLabel(AccessibilityNodeInfo root,String label){List<AccessibilityNodeInfo> nodes=root.findAccessibilityNodeInfosByText(label);boolean found=false;try{for(AccessibilityNodeInfo node:nodes)if(node.isVisibleToUser()&&sameLabel(node.getText(),label,false))found=true;return found;}finally{for(AccessibilityNodeInfo node:nodes)node.recycle();}}
    private static AccessibilityNodeInfo uniqueNode(AccessibilityNodeInfo root,Predicate<AccessibilityNodeInfo> predicate){List<AccessibilityNodeInfo> matches=new ArrayList<>();try{scanRecoveryNodes(root,predicate,matches,0,new int[]{0});if(matches.size()>1)throw new AssertionError("Ambiguous actual recovery control");return matches.isEmpty()?null:AccessibilityNodeInfo.obtain(matches.get(0));}finally{for(AccessibilityNodeInfo node:matches)node.recycle();}}
    private static void scanRecoveryNodes(AccessibilityNodeInfo node,Predicate<AccessibilityNodeInfo> predicate,List<AccessibilityNodeInfo> matches,int depth,int[] visited){if(depth>32||++visited[0]>512)throw new AssertionError("Recovery accessibility tree bound exceeded");if(predicate.test(node))matches.add(AccessibilityNodeInfo.obtain(node));for(int i=0;i<node.getChildCount();i++){AccessibilityNodeInfo child=node.getChild(i);if(child==null)continue;try{scanRecoveryNodes(child,predicate,matches,depth+1,visited);}finally{child.recycle();}}}
    private static boolean positive(AccessibilityNodeInfo root,String exactLabel){List<AccessibilityNodeInfo> buttons=root.findAccessibilityNodeInfosByViewId("android:id/button1");AccessibilityNodeInfo match=null;try{for(AccessibilityNodeInfo node:buttons)if(node.isVisibleToUser()&&node.isEnabled()&&sameLabel(node.getText(),exactLabel,true)){if(match!=null)throw new AssertionError("Ambiguous recovery modal positive button");match=node;}return match!=null&&actualClick(match);}finally{for(AccessibilityNodeInfo node:buttons)node.recycle();}}
    private static String numberedPhrase(CharSequence text){if(text==null||text.length()>1024||!text.toString().startsWith("1. "))return null;Matcher word=Pattern.compile("([1-9][0-9]?)\\. ([a-z]{1,16})(?:[ \\n]|$)").matcher(text);StringBuilder phrase=new StringBuilder();int position=0;try{for(int n=1;n<=24;n++){if(!word.find()||word.start()!=position||!Integer.toString(n).equals(word.group(1)))return null;position=word.end();if(n>1)phrase.append(' ');phrase.append(word.group(2));}if(position!=text.length())return null;return phrase.toString();}finally{for(int i=0;i<phrase.length();i++)phrase.setCharAt(i,'\0');}}
    private boolean tapVisibleSetting(RecoveryUi recovery,AccessibilityNodeInfo root,String label){AccessibilityNodeInfo row=uniqueNode(root,node->node.isVisibleToUser()&&node.isEnabled()&&"android.widget.TextView".contentEquals(node.getClassName()==null?"":node.getClassName())&&sameLabel(node.getText(),label,false));if(row==null){AccessibilityNodeInfo list=uniqueNode(root,node->node.isVisibleToUser()&&node.isScrollable()&&("androidx.recyclerview.widget.RecyclerView".contentEquals(node.getClassName()==null?"":node.getClassName())||"org.telegram.ui.Components.RecyclerListView".contentEquals(node.getClassName()==null?"":node.getClassName())));if(list!=null)try{list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);}finally{list.recycle();}return false;}try{if(actualClick(row))return true;Rect bounds=new Rect();row.getBoundsInScreen(bounds);if(bounds.width()<8||bounds.height()<8)return false;long time=SystemClock.uptimeMillis();MotionEvent down=MotionEvent.obtain(time,time,MotionEvent.ACTION_DOWN,bounds.exactCenterX(),bounds.exactCenterY(),0);MotionEvent up=MotionEvent.obtain(time,SystemClock.uptimeMillis(),MotionEvent.ACTION_UP,bounds.exactCenterX(),bounds.exactCenterY(),0);down.setSource(InputDevice.SOURCE_TOUCHSCREEN);up.setSource(InputDevice.SOURCE_TOUCHSCREEN);try{return recovery.automation.injectInputEvent(down,true)&&recovery.automation.injectInputEvent(up,true);}finally{down.recycle();up.recycle();}}finally{row.recycle();}}
    /** Actual Settings recovery reveal, confirmation and identity derivation.
     * Only the derived public identity leaves this method; no phrase string
     * escapes to a test matcher or failure message. The server pin check in
     * the caller still independently proves the displayed words' root identity. */
    public AccountIdentity revealAndConfirmRecovery()throws Exception{
        try(RecoveryUi recovery=new RecoveryUi()){
            if(Build.VERSION.SDK_INT<26)throw new AssertionError("Recovery fixture requires actual editable hint metadata");
            boolean settings=ui(()->activity.actionBarLayout!=null&&!activity.actionBarLayout.getFragmentStack().isEmpty()&&activity.actionBarLayout.getFragmentStack().get(activity.actionBarLayout.getFragmentStack().size()-1).getClass()==SettingsActivity.class);if(!settings)throw new AssertionError("Expected actual SettingsActivity");
            String backupTitle=activity.getString(R.string.loom_native_backup_title),backupNow=activity.getString(R.string.loom_native_backup_now),recoveryTitle=activity.getString(R.string.loom_recovery_title),hint=activity.getString(R.string.loom_recovery_hint),ok=activity.getString(android.R.string.ok),confirmed=activity.getString(R.string.loom_native_backup_confirmed);
            recovery.await("settings-backup-row",root->tapVisibleSetting(recovery,root,backupTitle)?Boolean.TRUE:null);
            recovery.await("settings-backup-reveal-consent",root->hasVisibleLabel(root,backupTitle)&&positive(root,backupNow)?Boolean.TRUE:null);
            String phrase=recovery.await("settings-recovery-words-visible",root->{if(!hasVisibleLabel(root,recoveryTitle))return null;AccessibilityNodeInfo words=uniqueNode(root,node->node.isVisibleToUser()&&"android.widget.TextView".contentEquals(node.getClassName()==null?"":node.getClassName())&&node.getText()!=null&&node.getText().length()<=1024&&node.getText().toString().startsWith("1. "));if(words==null)return null;try{return numberedPhrase(words.getText());}finally{words.recycle();}});
            byte[] entropy=null;AccountIdentity identity;try{entropy=RecoveryPhrase.decode(phrase);identity=AccountIdentity.fromEntropy(entropy);}catch(Throwable invalid){throw new AssertionError("Displayed recovery words did not decode to a valid identity");}finally{if(entropy!=null)Arrays.fill(entropy,(byte)0);}
            recovery.await("settings-recovery-input",root->{if(!hasVisibleLabel(root,recoveryTitle))return null;AccessibilityNodeInfo edit=uniqueNode(root,node->node.isEditable()&&node.isEnabled()&&sameLabel(node.getHintText(),hint,false));if(edit==null){AccessibilityNodeInfo scroll=uniqueNode(root,node->node.isVisibleToUser()&&node.isScrollable()&&"android.widget.ScrollView".contentEquals(node.getClassName()==null?"":node.getClassName()));if(scroll!=null)try{scroll.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);}finally{scroll.recycle();}return null;}try{if(!edit.isVisibleToUser()){edit.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId());return null;}Bundle args=new Bundle();args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,phrase);try{return edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,args)?Boolean.TRUE:null;}finally{args.clear();}}finally{edit.recycle();}});
            recovery.await("settings-recovery-confirm",root->{if(!hasVisibleLabel(root,recoveryTitle))return null;AccessibilityNodeInfo edit=uniqueNode(root,node->node.isEditable()&&node.isEnabled()&&sameLabel(node.getHintText(),hint,false));if(edit==null)return null;try{if(!edit.isPassword()&&!TextUtils.equals(edit.getText(),phrase))return null;}finally{edit.recycle();}return positive(root,ok)?Boolean.TRUE:null;});
            recovery.await("settings-recovery-confirmed",root->{List<AccessibilityNodeInfo> messages=root.findAccessibilityNodeInfosByViewId("android:id/message");int exact=0;try{for(AccessibilityNodeInfo message:messages)if(message.isVisibleToUser()&&sameLabel(message.getText(),confirmed,false))exact++;}finally{for(AccessibilityNodeInfo message:messages)message.recycle();}if(exact>1)throw new AssertionError("Ambiguous actual recovery result");return exact==1&&positive(root,ok)?Boolean.TRUE:null;});
            recovery.await("settings-recovery-dialog-closed",root->{if(hasVisibleLabel(root,recoveryTitle)||hasVisibleLabel(root,confirmed))return null;return ui(()->activity.hasWindowFocus()&&activity.actionBarLayout!=null&&!activity.actionBarLayout.getFragmentStack().isEmpty()&&activity.actionBarLayout.getFragmentStack().get(activity.actionBarLayout.getFragmentStack().size()-1).getClass()==SettingsActivity.class)?Boolean.TRUE:null;});
            return identity;
        }catch(Throwable failure){throw new AssertionError("Actual protected Settings recovery reveal or confirmation failed; see last nonsecret recovery stage");}
    }
    /** Actual native Android trust dialog: require visible exact disposable fingerprint and actual positive button. */
    public void trust(String knownFingerprint)throws Exception{
        NativeDialogProbe diagnostic=new NativeDialogProbe();boolean[] observedOnce={false};
        stage("login-trust-visible-before");
        try(RecoveryUi recovery=new RecoveryUi()){
            String label=activity.getString(R.string.trust_node);
            recovery.await("login-trust-positive",root->{
                boolean observed=false;List<AccessibilityNodeInfo> texts=root.findAccessibilityNodeInfosByText(knownFingerprint);
                try{for(AccessibilityNodeInfo n:texts)if(n.isVisibleToUser()&&n.getPackageName()!=null&&activity.getPackageName().contentEquals(n.getPackageName())&&n.getText()!=null&&n.getText().toString().contains(knownFingerprint))observed=true;}finally{for(AccessibilityNodeInfo n:texts)n.recycle();}
                if(!observed)return null;
                if(!observedOnce[0]){observedOnce[0]=true;stage("login-trust-visible-after");}
                return clickNativeDialogButton(root,"android:id/button1",label,diagnostic)?Boolean.TRUE:null;
            });
        }finally{diagnostic.report("login-trust-positive");}
    }
}
