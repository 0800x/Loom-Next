package org.telegram.ui;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.UiAutomation;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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
    private static boolean actualClick(AccessibilityNodeInfo node){return node!=null&&node.isVisibleToUser()&&node.isEnabled()&&node.isClickable()&&node.performAction(AccessibilityNodeInfo.ACTION_CLICK);}
    public void backupNow()throws Exception{dialogAction(R.string.loom_native_backup_now,"android:id/button1","login-backup-now");}
    public void backupLater(boolean fromPhrase)throws Exception{
        dialogAction(R.string.loom_native_backup_later,fromPhrase?"android:id/button3":"android:id/button2","login-backup-later");
    }
    private void dialogAction(int labelId,String buttonId,String name)throws Exception{
        stage(name+"-before");UiAutomation automation=InstrumentationRegistry.getInstrumentation().getUiAutomation();
        AccessibilityServiceInfo info=automation.getServiceInfo();int flags=info.flags;info.flags|=AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;automation.setServiceInfo(info);
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(45);
        try{do{AccessibilityNodeInfo root=automation.getRootInActiveWindow();if(root!=null){try{
            if(root.getPackageName()!=null&&activity.getPackageName().contentEquals(root.getPackageName())){
                String label=activity.getString(labelId);List<AccessibilityNodeInfo> buttons=root.findAccessibilityNodeInfosByViewId(buttonId);
                boolean clicked=false;for(AccessibilityNodeInfo button:buttons){try{if(TextUtils.equals(button.getText(),label)&&actualClick(button))clicked=true;}finally{button.recycle();}}
                if(clicked){stage(name+"-after");return;}
            }
        }finally{root.recycle();}}Thread.sleep(150);}while(System.nanoTime()<end);}
        finally{info.flags=flags;automation.setServiceInfo(info);}
        throw new AssertionError("Actual setup backup dialog choice unavailable");
    }
    /** Actual native Android trust dialog: require visible exact disposable fingerprint and actual positive button. */
    public void trust(String knownFingerprint)throws Exception{
        stage("login-trust-visible-before");UiAutomation automation=InstrumentationRegistry.getInstrumentation().getUiAutomation();
        AccessibilityServiceInfo info=automation.getServiceInfo();int flags=info.flags;info.flags|=AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;automation.setServiceInfo(info);
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(45);
        try{do{
            AccessibilityNodeInfo root=automation.getRootInActiveWindow();if(root!=null){try{
                String packageName=String.valueOf(root.getPackageName());
                if(activity.getPackageName().equals(packageName)){
                    boolean observed=false;List<AccessibilityNodeInfo> texts=root.findAccessibilityNodeInfosByText(knownFingerprint);
                    for(AccessibilityNodeInfo n:texts){try{if(n.isVisibleToUser()&&n.getText()!=null&&n.getText().toString().contains(knownFingerprint))observed=true;}finally{n.recycle();}}
                    if(observed){
                        stage("login-trust-visible-after");String label=activity.getString(R.string.trust_node);List<AccessibilityNodeInfo> positives=root.findAccessibilityNodeInfosByViewId("android:id/button1");
                        boolean clicked=false;for(AccessibilityNodeInfo n:positives){try{if(TextUtils.equals(n.getText(),label)&&actualClick(n))clicked=true;}finally{n.recycle();}}
                        if(clicked){stage("login-trust-positive-after");return;}
                    }
                }
            }finally{root.recycle();}}
            Thread.sleep(150);
        }while(System.nanoTime()<end);}finally{info.flags=flags;automation.setServiceInfo(info);}
        throw new AssertionError("Actual node fingerprint confirmation dialog or positive action not reached");
    }
}
