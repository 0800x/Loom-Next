package io.loom.next.bootstrap;

import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.session.AccountApi;
import io.loom.next.session.AccountEnrollment;
import io.loom.next.session.KeystoreVault;
import io.loom.next.session.MessengerController;
import io.loom.next.transport.NodeTransport;
import io.loom.next.ui.LoomOnboardingView;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** Native onboarding. The controller does not expose a credential form until a live
 * signed nonce challenge and the encrypted local record have been checked. */
public final class NodeActivity extends ComponentActivity {
    private static final String DEVICE_NAME="Loom Android";
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private LoomOnboardingView view;
    private AccountEnrollment enrollment;
    private DiscoveryVerifier.Verified verifiedNode;
    private MessengerController messenger;
    private SharedPreferences pins;
    private boolean alive(){return !isDestroyed()&&!isFinishing();}
    private void ui(Runnable r){runOnUiThread(()->{if(alive())r.run();});}

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        // Passwords, recovery words and subsequent conversation content must not appear
        // in screenshots, recents thumbnails or non-secure screen mirroring.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        pins=getSharedPreferences("loom_public_node_pins",MODE_PRIVATE);
        view=new LoomOnboardingView(this,new LoomOnboardingView.Delegate(){
            public void checkNode(String address){request(address);}
            public void submitAccount(String username,char[] password,boolean register,String displayName){
                submit(username,password,register,displayName);
            }
        });
        installContent(view);
        getOnBackPressedDispatcher().addCallback(this,new OnBackPressedCallback(true){
            @Override public void handleOnBackPressed(){
                if(messenger!=null&&messenger.view().handleBack())return;
                setEnabled(false);getOnBackPressedDispatcher().onBackPressed();setEnabled(true);
            }
        });
        String selected=pins.getString("selected_endpoint",null);
        if(selected!=null){view.setNodeAddress(selected);view.setBusy(true);request(selected);}
    }
    private void installContent(View root){
        WindowCompat.setDecorFitsSystemWindows(getWindow(),false);
        setContentView(root);
        boolean dark=(getResources().getConfiguration().uiMode&android.content.res.Configuration.UI_MODE_NIGHT_MASK)==android.content.res.Configuration.UI_MODE_NIGHT_YES;
        androidx.core.view.WindowInsetsControllerCompat controller=WindowCompat.getInsetsController(getWindow(),root);
        controller.setAppearanceLightStatusBars(!dark);controller.setAppearanceLightNavigationBars(!dark);
        ViewCompat.setOnApplyWindowInsetsListener(root,(v,insets)->{
            Insets safe=insets.getInsets(WindowInsetsCompat.Type.systemBars()|WindowInsetsCompat.Type.displayCutout());
            Insets keyboard=insets.getInsets(WindowInsetsCompat.Type.ime());
            v.setPadding(safe.left,safe.top,safe.right,Math.max(safe.bottom,keyboard.bottom));
            return WindowInsetsCompat.CONSUMED;
        });
        ViewCompat.requestApplyInsets(root);
    }
    private void request(String address){
        view.showStatus(getString(R.string.checking));
        enrollment=null;
        worker.submit(()->{
            try{
                JSONObject doc=new JSONObject(NodeTransport.fetchDiscovery(address));
                DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(address,doc.getString("endpoint"),doc.getString("protocol"),
                        doc.getString("nodeId"),doc.getString("publicKey"),doc.getString("signature"));
                NodeInfo info=new NodeInfo(NodeTransport.fetch(n.endpoint));
                if(!n.nodeId.equals(info.nodeId))throw new SecurityException("Metadata identity mismatch");
                String old=pins.getString(n.authority,null);
                if(old!=null){
                    if(!DiscoveryVerifier.matchesPin(n,old))throw new SecurityException("Node pin mismatch");
                    authorize(n);return;
                }
                ui(()->{
                    view.setAwaitingConfirmation();
                    new AlertDialog.Builder(this).setTitle(R.string.confirm_pin)
                    .setMessage(getString(R.string.compare_fingerprint)+"\n\n"+n.authority+"\n"+n.fingerprint)
                    .setPositiveButton(R.string.trust_node,(d,w)->{
                        String existing=pins.getString(n.authority,null);
                        if(existing!=null&&!DiscoveryVerifier.matchesPin(n,existing)){blocked();return;}
                        if(!pins.edit().putString(n.authority,n.nodeId).commit()){blocked();return;}
                        view.setBusy(true);worker.submit(()->{try{authorize(n);}catch(Exception e){failure(e);}});
                    })
                    .setNegativeButton(android.R.string.cancel,(d,w)->view.setBusy(false))
                    .setOnCancelListener(d->view.setBusy(false)).show();
                });
            }catch(Exception e){failure(e);}
        });
    }
    private void authorize(DiscoveryVerifier.Verified n)throws Exception{
        AccountApi api=new AccountApi(n,pins.getString(n.authority,null));
        api.verifyLiveNode();
        AccountEnrollment candidate=new AccountEnrollment(new KeystoreVault(this),api);
        AccountEnrollment.NodeSelection selection=candidate.selectNode(()->{
            if(!pins.edit().putString("selected_endpoint",n.endpoint).commit())throw new java.io.IOException("Local pin persistence failed");
        });
        ui(()->{enrollment=candidate;verifiedNode=n;render(selection.state,selection.username);});
    }
    private void render(AccountEnrollment.State state,String username){
        if(state==null || state==AccountEnrollment.State.PREPARED || state==AccountEnrollment.State.PREPARED_RESELECT || state==AccountEnrollment.State.RESTORE_PREPARED || state==AccountEnrollment.State.APPROVED || state==AccountEnrollment.State.REGISTRATION_REQUESTED || state==AccountEnrollment.State.SIGNED_OUT || state==AccountEnrollment.State.RECOVERY_REQUIRED){
            view.showAccountAfterVerifiedChallenge(true,true);
            view.configureAccount(username,state==AccountEnrollment.State.PREPARED||state==AccountEnrollment.State.PREPARED_RESELECT,state!=null,
                    state!=AccountEnrollment.State.RESTORE_PREPARED&&state!=AccountEnrollment.State.PREPARED_RESELECT);
            if(state==AccountEnrollment.State.PREPARED_RESELECT)view.showStatus(getString(R.string.loom_register_rejected_retry));
            if(state==AccountEnrollment.State.RECOVERY_REQUIRED)view.showStatus(getString(R.string.loom_recovery_required));
            if(state==AccountEnrollment.State.APPROVED)view.showStatus(getString(R.string.loom_approved));
            if(state==AccountEnrollment.State.REGISTRATION_REQUESTED)view.showStatus(getString(R.string.loom_registration_unknown));
            return;
        }
        if(state==AccountEnrollment.State.PENDING_APPROVAL){
            view.showAction(R.string.loom_check_approval,()->worker.submit(()->{try{enrollment.pollPending();refreshState();}catch(Exception e){operationFailed();}}));
            view.showStatus(getString(R.string.loom_pending));return;
        }
        if(state==AccountEnrollment.State.DEVICE_KEYS_SAVED){
            view.showAction(R.string.loom_finish_enrollment,()->worker.submit(()->{try{enrollment.resumePublication();refreshState();}catch(Exception e){operationFailed();}}));
            view.showStatus(getString(R.string.loom_resume));
            view.showSecondaryAction(R.string.loom_chat_recover_session,this::confirmLocalRecovery);return;
        }
        if(state==AccountEnrollment.State.REJECTED){view.showEnrolled();view.showStatus(getString(R.string.loom_rejected));return;}
        if(state==AccountEnrollment.State.ENROLLED&&verifiedNode!=null){
            if(messenger!=null)messenger.close();
            messenger=new MessengerController(this,verifiedNode,pins.getString(verifiedNode.authority,null),enrollment,()->{
                messenger.close();messenger=null;installContent(view);
                worker.submit(()->{try{refreshState();}catch(Exception e){operationFailed();}});
            });
            installContent(messenger.view());messenger.start();return;
        }
        view.showEnrolled();view.showStatus(getString(R.string.loom_enrolled));
    }
    private void refreshState()throws Exception{
        AccountEnrollment.State state=enrollment.state();String username=enrollment.username();
        ui(()->render(state,username));
    }
    private void submit(String username,char[] secret,boolean register,String displayName){
        AccountEnrollment target=enrollment;
        String normalized=username.trim().toLowerCase(Locale.ROOT);
        if(target==null || !normalized.matches("[a-z0-9_][a-z0-9_.-]{2,31}") ||
                (register&&(secret.length<12||secret.length>256||displayName.trim().isEmpty()||displayName.length()>80)) ||
                (!register&&(secret.length<10||secret.length>512))){
            Arrays.fill(secret,'\0');view.setBusy(false);view.showStatus(getString(R.string.loom_invalid_credentials));return;
        }
        worker.submit(()->{
            try{
                if(register){
                    AccountEnrollment.State existing=target.state();
                    List<String> words;
                    if(existing==null||existing==AccountEnrollment.State.PREPARED_RESELECT)words=target.prepareRegistration(normalized);
                    else{
                        if(existing!=AccountEnrollment.State.PREPARED||!normalized.equals(target.username()))throw new SecurityException("Existing preparation mismatch");
                        words=target.recoveryWords();
                    }
                    runOnUiThread(()->{if(alive())recoveryDialog(target,normalized,secret,displayName,words);else Arrays.fill(secret,'\0');});
                }else runOnUiThread(()->{if(alive())recoveryDialog(target,normalized,secret,displayName,null);else Arrays.fill(secret,'\0');});
            }catch(Exception e){Arrays.fill(secret,'\0');operationFailed();}
        });
    }
    private void recoveryDialog(AccountEnrollment target,String username,char[] password,String displayName,List<String> words){
        boolean register=words!=null;
        LinearLayout form=new LinearLayout(this);form.setOrientation(LinearLayout.VERTICAL);
        int p=(int)(20*getResources().getDisplayMetrics().density);form.setPadding(p,p,p,p);
        TextView instructions=new TextView(this);
        instructions.setText(register?R.string.loom_write_recovery:R.string.loom_enter_recovery);
        form.addView(instructions);
        if(register){
            TextView secret=new TextView(this);StringBuilder phrase=new StringBuilder();
            for(int i=0;i<words.size();i++){if(i>0)phrase.append(i%4==0?'\n':' ');phrase.append(i+1).append(". ").append(words.get(i));}
            secret.setText(phrase);secret.setTextDirection(View.TEXT_DIRECTION_LTR);secret.setTextSize(16);secret.setPadding(0,p,0,p);form.addView(secret);
        }
        EditText recovery=new EditText(this);
        recovery.setHint(R.string.loom_recovery_hint);recovery.setTextDirection(View.TEXT_DIRECTION_LTR);
        recovery.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS|InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        recovery.setSaveEnabled(false);
        if(android.os.Build.VERSION.SDK_INT>=26){recovery.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);recovery.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);}
        form.addView(recovery);
        ScrollView scroll=new ScrollView(this);scroll.addView(form);
        boolean[] submitted={false};
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(R.string.loom_recovery_title).setView(scroll)
                .setPositiveButton(register?R.string.loom_confirm_recovery:R.string.loom_sign_in,null)
                .setNegativeButton(android.R.string.cancel,null).create();
        dialog.setOnDismissListener(d->{
            recovery.getText().clear();
            if(!submitted[0]){Arrays.fill(password,'\0');if(alive()){view.setBusy(true);worker.submit(()->{try{refreshState();}catch(Exception e){operationFailed();}});}}
        });
        view.setAwaitingConfirmation();
        dialog.show();
        if(dialog.getWindow()!=null)dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String phrase=recovery.getText().toString().trim().toLowerCase(Locale.ROOT);
            if(phrase.split("\\s+").length!=24){recovery.setError(getString(R.string.loom_recovery_hint));return;}
            submitted[0]=true;view.setBusy(true);dialog.dismiss();
            worker.submit(()->{
                try{
                    if(register)target.register(username,displayName,password,DEVICE_NAME,phrase);
                    else target.login(username,password,DEVICE_NAME,phrase);
                    refreshState();
                }catch(Exception e){operationFailed();}
                finally{Arrays.fill(password,'\0');}
            });
        });
    }
    private void confirmLocalRecovery(){
        new AlertDialog.Builder(this).setTitle(R.string.loom_chat_recover_session).setMessage(R.string.loom_chat_recovery_confirm)
            .setPositiveButton(R.string.loom_chat_recover_session,(d,w)->{
                view.setBusy(true);worker.submit(()->{try{enrollment.prepareDeviceRecovery();refreshState();}catch(Exception e){operationFailed();}});
            }).setNegativeButton(android.R.string.cancel,null).show();
    }
    private void operationFailed(){
        try{
            AccountEnrollment.State state=enrollment.state();String user=enrollment.username();
            ui(()->{render(state,user);
                if(state!=AccountEnrollment.State.PREPARED_RESELECT&&state!=AccountEnrollment.State.RECOVERY_REQUIRED)view.showStatus(getString(R.string.loom_operation_failed));});
        }catch(Exception e){ui(()->{view.closeAccountGate();view.setBusy(false);view.showStatus(getString(R.string.loom_operation_failed));});}
    }
    private void blocked(){view.closeAccountGate();view.setBusy(false);view.showStatus(getString(R.string.identity_changed));}
    private void failure(Exception e){ui(()->{if(e instanceof SecurityException)blocked();else{view.closeAccountGate();view.setBusy(false);view.showStatus(getString(R.string.failed));}});}
    @Override protected void onResume(){super.onResume();if(messenger!=null)messenger.start();}
    @Override protected void onPause(){if(messenger!=null)messenger.pause();super.onPause();}
    @Override protected void onDestroy(){if(messenger!=null)messenger.close();worker.shutdownNow();super.onDestroy();}
}