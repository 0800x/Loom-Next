package org.telegram.loom;

import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.app.Activity;
import android.content.Intent;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Build;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.activity.OnBackPressedCallback;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.session.AccountApi;
import io.loom.next.session.AccountEnrollment;
import io.loom.next.session.KeystoreVault;
import io.loom.next.session.LoomMessengerCoordinator;
import io.loom.next.transport.NodeTransport;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.web.R;
import org.telegram.ui.ActionBar.ActionBarLayout;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.DialogsActivity;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.LaunchActivity;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Loom transport attached to the real upstream Launcher / ActionBarLayout.
 * Only real enrolled accounts can enter the actual DialogsActivity and ChatActivity.
 * There is never a fallback to the historical preview UI. */
public final class LoomNativeHost implements LoomNativeBridge.Host, DialogsActivity.LoomDialogsSource, ChatActivity.LoomChatSource, LoomMessengerCoordinator.Port {
    private static final String DEVICE_NAME="Loom Android";
    private final LaunchActivity activity;
    private final ActionBarLayout layout;
    private final SharedPreferences pins;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private LoginFragment login;
    private DialogsActivity dialogs;
    private ChatActivity chat;
    private DiscoveryVerifier.Verified node;
    private AccountEnrollment enrollment;
    private LoomMessengerCoordinator coordinator;
    private boolean destroyed,foreground,revealWhenResumed;
    private AlertDialog sensitiveDialog;
    private boolean awaitingRecoveryAuthentication;
    private static final int RECOVERY_AUTH_REQUEST=7401;
    private String listStatus="";
    private List<LoomMessengerCoordinator.ChatRow> latestChats=Collections.emptyList();

    public LoomNativeHost(LaunchActivity activity){
        this.activity=activity;
        pins=activity.getSharedPreferences("loom_public_node_pins",Context.MODE_PRIVATE);
        AndroidUtilities.checkDisplaySize(activity,activity.getResources().getConfiguration());
        AndroidUtilities.fillStatusBarHeight(activity,false);
        // Actual upstream navigation and theme resources, no Telegram account initialization.
        Theme.createDialogsResources(activity);
        layout=new ActionBarLayout(activity,false);
        activity.actionBarLayout=layout;
        FrameLayout root=new FrameLayout(activity);
        root.addView(layout,new FrameLayout.LayoutParams(-1,-1));
        activity.frameLayout=root;activity.setContentView(root);
        layout.setFragmentStack(new ArrayList<BaseFragment>());
        activity.getOnBackPressedDispatcher().addCallback(activity,new OnBackPressedCallback(true){
            @Override public void handleOnBackPressed(){if(!back())activity.finish();}
        });
        showLogin();
    }
    private String text(int id){return activity.getString(id);}
    private boolean alive(){return !destroyed&&!activity.isFinishing()&&!activity.isDestroyed();}
    private void ui(Runnable action){activity.runOnUiThread(()->{if(alive())action.run();});}
    private void submit(Runnable action){if(!destroyed)worker.submit(action);}
    private void replace(BaseFragment screen){
        if(layout.getFragmentStack().isEmpty()){
            if(!layout.addFragmentToStack(screen))throw new IllegalStateException("Upstream fragment rejected");
            layout.showLastFragment();
        }else if(!layout.presentFragment(screen,true,true,false,false))throw new IllegalStateException("Upstream navigation rejected");
    }
    private void showLogin(){
        if(coordinator!=null){coordinator.close();coordinator=null;}dialogs=null;chat=null;
        login=new LoginFragment(this);replace(login);
        String selected=pins.getString("selected_endpoint",null);
        if(selected!=null){login.setAddress(selected);checkNode(selected);}
    }
    private void checkNode(String address){
        if(login==null)return;login.busy(true);login.status(text(R.string.checking));
        enrollment=null;node=null;
        submit(()->{
            try{
                JSONObject raw=new JSONObject(NodeTransport.fetchDiscovery(address));
                DiscoveryVerifier.Verified verified=DiscoveryVerifier.verify(address,raw.getString("endpoint"),raw.getString("protocol"),
                    raw.getString("nodeId"),raw.getString("publicKey"),raw.getString("signature"));
                JSONObject metadata=new JSONObject(NodeTransport.fetch(verified.endpoint));
                if(!verified.nodeId.equals(metadata.getString("nodeId")))throw new SecurityException("Node metadata changed");
                String old=pins.getString(verified.authority,null);
                if(old!=null){
                    if(!DiscoveryVerifier.matchesPin(verified,old))throw new SecurityException("Saved pin mismatch");
                    authorize(verified);return;
                }
                ui(()->new AlertDialog.Builder(activity).setTitle(R.string.confirm_pin)
                    .setMessage(text(R.string.compare_fingerprint)+"\n\n"+verified.authority+"\n"+verified.fingerprint)
                    .setPositiveButton(R.string.trust_node,(d,w)->{
                        String prior=pins.getString(verified.authority,null);
                        if(prior!=null&&!DiscoveryVerifier.matchesPin(verified,prior)){failed(true);return;}
                        if(!pins.edit().putString(verified.authority,verified.nodeId).commit()){failed(false);return;}
                        submit(()->{try{authorize(verified);}catch(Exception e){failed(e instanceof SecurityException);}});
                    }).setNegativeButton(android.R.string.cancel,(d,w)->login.busy(false))
                    .setOnCancelListener(d->login.busy(false)).show());
            }catch(Exception e){failed(e instanceof SecurityException);}
        });
    }
    private void authorize(DiscoveryVerifier.Verified verified)throws Exception{
        AccountApi api=new AccountApi(verified,pins.getString(verified.authority,null));api.verifyLiveNode();
        AccountEnrollment candidate=new AccountEnrollment(new KeystoreVault(activity),api);
        AccountEnrollment.State state=candidate.state();String user=candidate.username();
        if(!pins.edit().putString("selected_endpoint",verified.endpoint).commit())throw new java.io.IOException("Pin write failed");
        ui(()->{node=verified;enrollment=candidate;render(state,user);});
    }
    private void failed(boolean security){ui(()->{if(login!=null){login.nodeStep();login.status(text(security?R.string.identity_changed:R.string.failed));login.busy(false);}});}
    private void refreshEnrollment()throws Exception{
        AccountEnrollment.State state=enrollment.state();String user=enrollment.username();
        ui(()->render(state,user));
    }
    private void enrollmentFailed(){
        try{
            AccountEnrollment.State state=enrollment.state();String user=enrollment.username();
            ui(()->{render(state,user);if(login!=null)login.status(text(state==AccountEnrollment.State.PREPARED_RESELECT?R.string.loom_register_rejected_retry:R.string.loom_operation_failed));});
        }catch(Exception ignored){failed(true);}
    }
    private void render(AccountEnrollment.State state,String user){
        if(state==AccountEnrollment.State.ENROLLED){showDialogs();return;}
        if(login==null)return;
        if(state==AccountEnrollment.State.PENDING_APPROVAL){
            login.action(R.string.loom_check_approval,()->submit(()->{try{enrollment.pollPending();refreshEnrollment();}catch(Exception e){enrollmentFailed();}}));
            login.status(text(R.string.loom_pending));return;
        }
        if(state==AccountEnrollment.State.DEVICE_KEYS_SAVED){
            login.action(R.string.loom_finish_enrollment,()->submit(()->{try{enrollment.resumePublication();refreshEnrollment();}catch(Exception e){enrollmentFailed();}}));
            login.secondary(R.string.loom_chat_recover_session,()->new AlertDialog.Builder(activity)
                .setTitle(R.string.loom_chat_recover_session)
                .setMessage(R.string.loom_native_partial_recovery)
                .setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(android.R.string.ok,(d,w)->{
                    login.busy(true);
                    submit(()->{try{enrollment.prepareDeviceRecovery();refreshEnrollment();}catch(Exception e){enrollmentFailed();}});
                }).show());
            login.status(text(R.string.loom_resume));return;
        }
        if(state==AccountEnrollment.State.REJECTED){login.blocked();login.status(text(R.string.loom_rejected));return;}
        boolean register=state==AccountEnrollment.State.PREPARED||state==AccountEnrollment.State.PREPARED_RESELECT;
        boolean lockUser=state!=null&&state!=AccountEnrollment.State.RESTORE_PREPARED&&state!=AccountEnrollment.State.PREPARED_RESELECT;
        login.accountStep(user,register,state!=null,lockUser);
        if(state==AccountEnrollment.State.REGISTRATION_REQUESTED)login.status(text(R.string.loom_registration_unknown));
        if(state==AccountEnrollment.State.APPROVED)login.status(text(R.string.loom_approved));
        if(state==AccountEnrollment.State.PREPARED_RESELECT)login.status(text(R.string.loom_register_rejected_retry));
        if(state==AccountEnrollment.State.RECOVERY_REQUIRED)login.status(text(R.string.loom_recovery_required));
    }
    private void credentials(String username,String display,char[] password,boolean register){
        final String normalized=username.trim().toLowerCase(Locale.ROOT);
        if(enrollment==null||!normalized.matches("[a-z0-9_][a-z0-9_.-]{2,31}")||password.length<10||
            (register&&(password.length<12||display.trim().isEmpty()||display.length()>80))){
            Arrays.fill(password,'\0');login.busy(false);login.status(text(R.string.loom_invalid_credentials));return;
        }
        login.busy(true);
        submit(()->{
            try{
                if(register){
                    enrollment.prepareRegistrationIdentity(normalized);
                    activity.runOnUiThread(()->{if(alive())chooseBackup(normalized,display,password);else Arrays.fill(password,'\0');});
                }else if(enrollment.canUseSavedIdentity(normalized)){
                    try{enrollment.loginWithSavedIdentity(normalized,password,DEVICE_NAME);refreshEnrollment();}
                    finally{Arrays.fill(password,'\0');}
                }else activity.runOnUiThread(()->{if(alive())phraseDialog(null,phrase->doLogin(normalized,password,phrase),()->cancelPassword(password));else Arrays.fill(password,'\0');});
            }catch(Exception e){Arrays.fill(password,'\0');enrollmentFailed();}
        });
    }
    private void cancelPassword(char[] password){Arrays.fill(password,'\0');submit(()->{try{refreshEnrollment();}catch(Exception e){enrollmentFailed();}});}
    private void chooseBackup(String username,String display,char[] password){
        if(!foreground){cancelPassword(password);return;}
        boolean[] chosen={false};
        AlertDialog d=new AlertDialog.Builder(activity).setTitle(R.string.loom_native_backup_title).setMessage(R.string.loom_native_backup_warning)
            .setPositiveButton(R.string.loom_native_backup_now,(dialog,which)->{
                chosen[0]=true;
                submit(()->{try{
                    List<String> words=enrollment.recoveryWords();
                    activity.runOnUiThread(()->{if(alive())phraseDialog(words,phrase->doRegister(username,display,password,phrase,false),()->cancelPassword(password));else Arrays.fill(password,'\0');});
                }catch(Exception e){Arrays.fill(password,'\0');enrollmentFailed();}});
            })
            .setNegativeButton(R.string.loom_native_backup_later,(dialog,which)->{chosen[0]=true;doRegister(username,display,password,null,true);}).create();
        d.setOnDismissListener(dialog->{if(sensitiveDialog==d)sensitiveDialog=null;if(!chosen[0])cancelPassword(password);});
        sensitiveDialog=d;if(d.getWindow()!=null)d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);d.show();
    }
    private void doRegister(String username,String display,char[] password,String phrase,boolean deferred){
        submit(()->{try{
            if(deferred)enrollment.registerDeferred(username,display,password,DEVICE_NAME);
            else enrollment.register(username,display,password,DEVICE_NAME,phrase);
            refreshEnrollment();
        }catch(Exception e){enrollmentFailed();}finally{Arrays.fill(password,'\0');}});
    }
    private void doLogin(String username,char[] password,String phrase){
        submit(()->{try{enrollment.login(username,password,DEVICE_NAME,phrase);refreshEnrollment();}
            catch(Exception e){enrollmentFailed();}finally{Arrays.fill(password,'\0');}});
    }
    private interface PhraseAction{void accept(String phrase);}
    private void phraseDialog(List<String> words,PhraseAction accepted,Runnable cancelled){
        if(!foreground){cancelled.run();return;}
        ScrollView scroll=new ScrollView(activity);LinearLayout body=new LinearLayout(activity);body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(AndroidUtilities.dp(20),AndroidUtilities.dp(12),AndroidUtilities.dp(20),AndroidUtilities.dp(12));scroll.addView(body);
        TextView instructions=new TextView(activity);instructions.setText(words==null?R.string.loom_enter_recovery:R.string.loom_write_recovery);body.addView(instructions);
        TextView shown=words==null?null:new TextView(activity);
        if(shown!=null){StringBuilder b=new StringBuilder();for(int i=0;i<words.size();i++){if(i>0)b.append(i%4==0?'\n':' ');b.append(i+1).append(". ").append(words.get(i));}shown.setText(b);shown.setTextDirection(View.TEXT_DIRECTION_LTR);shown.setTextIsSelectable(false);
            if(Build.VERSION.SDK_INT>=29)shown.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO);body.addView(shown);}
        EditTextBoldCursor input=new EditTextBoldCursor(activity);input.setHint(R.string.loom_recovery_hint);input.setTextDirection(View.TEXT_DIRECTION_LTR);
        input.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS|InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD|InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setSaveEnabled(false);if(Build.VERSION.SDK_INT>=26){input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);}if(Build.VERSION.SDK_INT>=29)input.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO);body.addView(input);
        boolean[] submitted={false};
        AlertDialog dialog=new AlertDialog.Builder(activity).setTitle(R.string.loom_recovery_title).setView(scroll)
            .setPositiveButton(android.R.string.ok,null).setNegativeButton(android.R.string.cancel,null).create();
        dialog.setOnDismissListener(d->{input.getText().clear();if(shown!=null)shown.setText("");if(sensitiveDialog==dialog)sensitiveDialog=null;if(!submitted[0])cancelled.run();});
        sensitiveDialog=dialog;if(dialog.getWindow()!=null)dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String phrase=input.getText().toString().trim().toLowerCase(Locale.ROOT);
            if(phrase.split("\\s+").length!=24){input.setError(text(R.string.loom_recovery_hint));return;}
            submitted[0]=true;dialog.dismiss();accepted.accept(phrase);
        });
    }
    private void showDialogs(){
        if(node==null||enrollment==null)throw new SecurityException("Enrollment missing");
        if(coordinator!=null)return;
        dialogs=DialogsActivity.forLoom(this);
        coordinator=new LoomMessengerCoordinator(activity,node,pins.getString(node.authority,null),enrollment,this::showLogin,this);
        replace(dialogs);login=null;if(foreground)coordinator.start();
    }
    @Override public CharSequence title(){return text(R.string.loom_welcome);}
    @Override public CharSequence status(){return listStatus;}
    @Override public void refresh(DialogsActivity screen){if(coordinator!=null)coordinator.refreshChats();}
    @Override public void requestSearch(DialogsActivity screen){
        EditTextBoldCursor input=new EditTextBoldCursor(activity);input.setHint(R.string.loom_username);input.setTextDirection(View.TEXT_DIRECTION_LTR);
        new AlertDialog.Builder(activity).setTitle(R.string.loom_msg_find_user).setView(input)
            .setPositiveButton(R.string.loom_msg_find_user,(d,w)->{if(coordinator!=null)coordinator.openSearch(input.getText().toString().trim());})
            .setNegativeButton(android.R.string.cancel,null).show();
    }
    @Override public void requestSettings(DialogsActivity screen){
        String[] actions={text(R.string.loom_native_backup_title),text(R.string.loom_chat_own_identity),text(R.string.loom_chat_recover_session),text(R.string.loom_msg_sign_out)};
        new AlertDialog.Builder(activity).setTitle(R.string.loom_native_settings).setItems(actions,(d,w)->{
            if(coordinator==null)return;
            if(w==0)revealBackup();
            else if(w==1)coordinator.showOwnIdentity();
            else if(w==2)coordinator.recoverSession();
            else if(w==3)coordinator.signOut();
        }).show();
    }
    private void revealBackup(){
        submit(()->{
            try{
                AccountEnrollment.RecoveryBackup state=enrollment.backupState();
                ui(()->new AlertDialog.Builder(activity).setTitle(R.string.loom_native_backup_title)
                    .setMessage(text(R.string.loom_native_backup_reveal)+"\n\n"+text(state==AccountEnrollment.RecoveryBackup.CONFIRMED?R.string.loom_native_backup_confirmed:R.string.loom_native_backup_unconfirmed))
                    .setPositiveButton(R.string.loom_native_backup_now,(d,w)->authenticateRecoveryReveal())
                    .setNegativeButton(android.R.string.cancel,null).show());
            }catch(Exception e){ui(()->new AlertDialog.Builder(activity).setMessage(R.string.loom_operation_failed).setPositiveButton(android.R.string.ok,null).show());}
        });
    }
    private void authenticateRecoveryReveal(){
        KeyguardManager manager=(KeyguardManager)activity.getSystemService(Context.KEYGUARD_SERVICE);
        if(manager!=null&&manager.isDeviceSecure()){
            Intent confirm=manager.createConfirmDeviceCredentialIntent(text(R.string.loom_native_backup_title),text(R.string.loom_native_backup_reveal));
            if(confirm==null){new AlertDialog.Builder(activity).setMessage(R.string.loom_operation_failed).setPositiveButton(android.R.string.ok,null).show();return;}
            awaitingRecoveryAuthentication=true;activity.startActivityForResult(confirm,RECOVERY_AUTH_REQUEST);
        }else showRecoveryWords();
    }
    @Override public void activityResult(int requestCode,int resultCode,Intent data){
        if(requestCode==RECOVERY_AUTH_REQUEST&&awaitingRecoveryAuthentication){awaitingRecoveryAuthentication=false;
            if(resultCode==Activity.RESULT_OK){if(foreground)showRecoveryWords();else revealWhenResumed=true;}}
    }
    private void showRecoveryWords(){
        submit(()->{try{
            List<String> words=enrollment.recoveryWords();
            ui(()->phraseDialog(words,phrase->submit(()->{
                try{enrollment.confirmRecoveryBackup(phrase);ui(()->new AlertDialog.Builder(activity).setMessage(R.string.loom_native_backup_confirmed).setPositiveButton(android.R.string.ok,null).show());}
                catch(Exception e){ui(()->new AlertDialog.Builder(activity).setMessage(R.string.loom_operation_failed).setPositiveButton(android.R.string.ok,null).show());}
            }),()->{}));
        }catch(Exception e){ui(()->new AlertDialog.Builder(activity).setMessage(R.string.loom_operation_failed).setPositiveButton(android.R.string.ok,null).show());}});
    }
    @Override public void openConversation(DialogsActivity screen,String id){
        String title=id;for(LoomMessengerCoordinator.ChatRow c:latestChats)if(id.equals(c.id)){title=c.title;break;}
        navigateToConversation(id,title);
    }
    @Override public void closed(DialogsActivity screen){}
    @Override public void showChats(List<LoomMessengerCoordinator.ChatRow> chats,boolean loading,CharSequence error){
        if(chats!=null)latestChats=new ArrayList<>(chats);
        listStatus=error!=null?error.toString():loading?text(R.string.loom_msg_loading):latestChats.isEmpty()?text(R.string.loom_msg_empty_chats):"";
        ArrayList<DialogsActivity.LoomDialogRow> rows=new ArrayList<>();
        for(LoomMessengerCoordinator.ChatRow c:latestChats)rows.add(new DialogsActivity.LoomDialogRow(c.id,DialogsActivity.LoomDialogRow.avatarSeed(c.id),c.title,c.preview,c.epochMillis/1000L,c.unreadCount,org.telegram.ui.Cells.DialogCell.SENT_STATE_NOTHING));
        if(dialogs!=null)dialogs.showLoomDialogs(rows,listStatus);
    }
    @Override public void navigateToConversation(String id,CharSequence title){
        if(coordinator==null||dialogs==null)return;
        if(chat!=null&&id.equals(chat.loomConversationId())){coordinator.openChat(id);return;}
        ChatActivity next=ChatActivity.forLoom(id,title,this);
        chat=next;
        if(!layout.presentFragment(next,false,true,false,false)){chat=null;throw new IllegalStateException("Upstream ChatActivity rejected");}
        coordinator.openChat(id);
    }
    @Override public void refresh(ChatActivity screen,String id){if(screen==chat&&coordinator!=null)coordinator.refreshMessages(id);}
    @Override public void sendText(ChatActivity screen,String id,String message){if(screen==chat&&coordinator!=null)coordinator.sendText(id,message);}
    @Override public void closed(ChatActivity screen,String id){if(screen==chat){chat=null;if(coordinator!=null)coordinator.refreshChats();}}
    private CharSequence delivery(LoomMessengerCoordinator.Status status){
        switch(status){
            case QUEUED:return text(R.string.loom_msg_queued);
            case SENDING:return text(R.string.loom_msg_sending);
            case SENT:return text(R.string.loom_msg_sent);
            case DELIVERED:return text(R.string.loom_msg_delivered);
            case READ:return text(R.string.loom_msg_read);
            case FAILED:return text(R.string.loom_msg_failed);
            default:return "";
        }
    }
    @Override public void showConversation(String id,CharSequence title,List<LoomMessengerCoordinator.MessageRow> messages,boolean loading,CharSequence error,boolean canSend){
        if(chat==null||!id.equals(chat.loomConversationId()))return;
        List<ChatActivity.LoomMessageRow> rows=null;
        if(messages!=null){rows=new ArrayList<>();for(LoomMessengerCoordinator.MessageRow m:messages)
            rows.add(new ChatActivity.LoomMessageRow(m.id,m.text,m.epochMillis,m.outgoing,m.outgoing?delivery(m.status):""));}
        CharSequence status=error!=null?error:loading?text(R.string.loom_msg_loading):messages!=null&&messages.isEmpty()?text(R.string.loom_msg_empty_messages):"";
        chat.showLoomMessages(id,title,rows,status,canSend);
    }
    @Override public void sendFinished(String id,boolean ok,CharSequence error){if(chat!=null&&id.equals(chat.loomConversationId()))chat.finishLoomSend(id,ok,error);}
    @Override public void clearSensitiveState(){
        latestChats=Collections.emptyList();if(dialogs!=null)dialogs.showLoomDialogs(Collections.emptyList(),"");
        if(chat!=null)chat.showLoomMessages(chat.loomConversationId(),null,Collections.emptyList(),"",false);
    }
    @Override public void resume(){foreground=true;layout.onResume();if(coordinator!=null)coordinator.start();if(revealWhenResumed){revealWhenResumed=false;showRecoveryWords();}}
    @Override public void pause(){foreground=false;if(sensitiveDialog!=null)sensitiveDialog.dismiss();if(coordinator!=null)coordinator.pause();layout.onPause();}
    @Override public void destroy(){destroyed=true;foreground=false;awaitingRecoveryAuthentication=false;revealWhenResumed=false;if(sensitiveDialog!=null)sensitiveDialog.dismiss();if(coordinator!=null)coordinator.close();worker.shutdownNow();layout.removeAllFragments();}
    @Override public boolean back(){if(layout.getFragmentStack().size()>1){layout.onBackPressed();return true;}return false;}
    @Override public void configurationChanged(Configuration c){AndroidUtilities.checkDisplaySize(activity,c);layout.requestLayout();}

    /** Protocol-specific auth form uses the actual Telegram fragment/action bar
     * and EditTextBoldCursor, not the independent preview Activity. */
    private static final class LoginFragment extends BaseFragment {
        private final LoomNativeHost host;
        private LinearLayout body,account;
        private EditTextBoldCursor node,user,display,password;
        private TextView status;
        private Button verify,submit,switchMode,action,secondary;
        private boolean registering,busy;
        LoginFragment(LoomNativeHost host){this.host=host;}
        @Override protected boolean usesTelegramAccountRequests(){return false;}
        @Override public View createView(Context context){
            actionBar.setTitle(host.text(R.string.loom_welcome));
            ScrollView scroll=new ScrollView(context);scroll.setFillViewport(true);
            body=new LinearLayout(context);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(AndroidUtilities.dp(24),AndroidUtilities.dp(20),AndroidUtilities.dp(24),AndroidUtilities.dp(24));scroll.addView(body);
            fragmentView=scroll;scroll.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
            node=field(context,R.string.loom_node_address,InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);node.setTextDirection(View.TEXT_DIRECTION_LTR);
            body.addView(node,row());verify=button(context,R.string.loom_continue);body.addView(verify,row());
            status=new TextView(context);status.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));status.setGravity(Gravity.CENTER);body.addView(status,row());
            account=new LinearLayout(context);account.setOrientation(LinearLayout.VERTICAL);body.addView(account,row());
            user=field(context,R.string.loom_username,InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);account.addView(user,row());
            display=field(context,R.string.loom_display_name,InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_CAP_WORDS);account.addView(display,row());
            password=field(context,R.string.loom_password,InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);if(Build.VERSION.SDK_INT>=26){password.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);password.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);}if(Build.VERSION.SDK_INT>=29)password.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO);account.addView(password,row());
            submit=button(context,R.string.loom_sign_in);account.addView(submit,row());switchMode=button(context,R.string.loom_create_account);account.addView(switchMode,row());
            action=button(context,R.string.loom_continue);body.addView(action,row());
            secondary=button(context,R.string.loom_chat_recover_session);body.addView(secondary,row());
            verify.setOnClickListener(v->{if(!busy)host.checkNode(node.getText().toString().trim());});
            switchMode.setOnClickListener(v->{if(!busy)mode(!registering);});
            submit.setOnClickListener(v->{
                if(busy)return;android.text.Editable value=password.getText();char[] pass=new char[value.length()];value.getChars(0,value.length(),pass,0);value.clear();
                host.credentials(user.getText().toString(),display.getText().toString(),pass,registering);
            });
            nodeStep();status(host.text(R.string.loom_verify_node));return fragmentView;
        }
        private EditTextBoldCursor field(Context context,int hint,int type){
            EditTextBoldCursor v=new EditTextBoldCursor(context);v.setHint(hint);v.setInputType(type);v.setSingleLine(true);v.setSaveEnabled(false);
            v.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));v.setHintTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteHintText));v.setTextSize(17);v.setMinHeight(AndroidUtilities.dp(52));return v;
        }
        private Button button(Context c,int title){Button b=new Button(c);b.setText(title);b.setAllCaps(false);return b;}
        private LinearLayout.LayoutParams row(){LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.bottomMargin=AndroidUtilities.dp(10);return p;}
        void setAddress(String value){node.setText(value);}
        void status(String value){status.setText(value);}
        void busy(boolean value){busy=value;verify.setEnabled(!value);submit.setEnabled(!value);switchMode.setEnabled(!value);action.setEnabled(!value);secondary.setEnabled(!value);}
        void nodeStep(){account.setVisibility(View.GONE);action.setVisibility(View.GONE);secondary.setVisibility(View.GONE);node.setVisibility(View.VISIBLE);verify.setVisibility(View.VISIBLE);busy(false);}
        void accountStep(String username,boolean register,boolean lockMode,boolean lockUser){
            node.setVisibility(View.GONE);verify.setVisibility(View.GONE);action.setVisibility(View.GONE);secondary.setVisibility(View.GONE);account.setVisibility(View.VISIBLE);
            if(username!=null)user.setText(username);user.setEnabled(!lockUser);switchMode.setVisibility(lockMode?View.GONE:View.VISIBLE);mode(register);busy(false);status(host.text(R.string.loom_verified_node));
        }
        void action(int label,Runnable operation){blocked();action.setVisibility(View.VISIBLE);action.setText(label);action.setOnClickListener(v->{if(!busy){busy(true);operation.run();}});busy(false);}
        void secondary(int label,Runnable operation){secondary.setVisibility(View.VISIBLE);secondary.setText(label);secondary.setOnClickListener(v->{if(!busy)operation.run();});}
        void blocked(){node.setVisibility(View.GONE);verify.setVisibility(View.GONE);account.setVisibility(View.GONE);action.setVisibility(View.GONE);secondary.setVisibility(View.GONE);busy(false);}
        private void mode(boolean value){registering=value;display.setVisibility(value?View.VISIBLE:View.GONE);submit.setText(value?R.string.loom_create_account:R.string.loom_sign_in);switchMode.setText(value?R.string.loom_existing_account:R.string.loom_create_account);}
    }
}
