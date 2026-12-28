package org.telegram.loom;

import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.app.Activity;
import android.content.Intent;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.os.Build;
import android.os.CancellationSignal;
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
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import org.telegram.ui.ActionBar.DrawerLayoutContainer;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.auth.MediaCipher;
import io.loom.next.auth.VerifiedFileAttachment;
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
import org.telegram.ui.LocationActivity;
import org.telegram.ui.LoginActivity;
import org.telegram.ui.SettingsActivity;
import org.telegram.ui.NotificationsSettingsActivity;
import org.telegram.ui.WallpapersListActivity;
import org.telegram.ui.ChangeNameActivity;
import org.telegram.ui.ContactsActivity;
import org.telegram.ui.ProfileActivity;
import org.telegram.ui.GroupCreateActivity;
import org.telegram.ui.GroupCreateFinalActivity;
import org.telegram.ui.VoIPFragment;
import org.telegram.ui.Adapters.DrawerLayoutAdapter;
import org.telegram.ui.Components.RecyclerListView;
import androidx.recyclerview.widget.LinearLayoutManager;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Loom transport attached to the real upstream Launcher / ActionBarLayout.
 * Only real enrolled accounts can enter the actual DialogsActivity and ChatActivity.
 * There is never a fallback to the historical preview UI. */
public final class LoomNativeHost implements LoomNativeBridge.Host, DialogsActivity.LoomDialogsSource, ChatActivity.LoomChatSource, SettingsActivity.LoomSettingsSource, ChangeNameActivity.LoomNameSource, ContactsActivity.LoomContactsSource, LoginActivity.LoomLoginSource, ProfileActivity.LoomPeerSource, LoomMessengerCoordinator.Port, GroupCreateActivity.LoomGroupSource, GroupCreateFinalActivity.LoomGroupFinalSource, ProfileActivity.LoomGroupSource, LoomGroupFacade.Port, LoomCallFacade.Port, VoIPFragment.LoomCallSource, LocationActivity.LoomLocationSource, LoomAppLockFacade.Port, NotificationsSettingsActivity.LoomNotificationsSource, WallpapersListActivity.LoomWallpaperSource {
    private static final String DEVICE_NAME="Loom Android";
    private final LaunchActivity activity;
    private final LoomAppLockFacade appLock;
    private final FrameLayout lockShell;
    private org.telegram.ui.Components.PasscodeView lockView;
    private LoomAppLockFacade.Snapshot appLockSnapshot;
    private boolean lockAddedSecure;private int lockPreviousAccessibility,lockPreviousDescendantFocus;
    private AlertDialog appLockConfirmation;
    private static final int LOCATION_PERMISSION_REQUEST=7407;
    private final io.loom.next.session.ForegroundLocationSource locationSource;
    private LocationActivity locationScreen;
    private String locationConversation,locationRowId;
    private long locationGeneration;
    private boolean locationSending;
    private io.loom.next.session.ForegroundLocationSource.Fix currentFix;
    private LoomMessengerCoordinator.LocationRow viewedLocation,approvedMapPoint;
    private final android.os.Handler locationMain=new android.os.Handler(android.os.Looper.getMainLooper());
    private final ActionBarLayout layout;
    private final DrawerLayoutContainer root;
    private final SharedPreferences pins;
    private final LoomPrivateNotificationHost privateNotices;
    private NotificationsSettingsActivity noticeScreen;
    private final LoomWallpaperPreference wallpaperPreference;
    private WallpapersListActivity wallpaperScreen;
    private boolean pendingInbox;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    // Password arrays may be awaiting a worker or a user backup choice. The
    // host owns them until every completion or Activity destruction.
    private final java.util.Set<char[]> ownedPasswords=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<char[],Boolean>());
    private synchronized void trackPassword(char[] password){ownedPasswords.add(password);}
    private synchronized void wipePassword(char[] password){Arrays.fill(password,'\0');ownedPasswords.remove(password);}
    private synchronized void wipeAllPasswords(){for(char[] password:ownedPasswords)Arrays.fill(password,'\0');ownedPasswords.clear();}
    private LoginActivity login;
    private AccountEnrollment.State renderedEnrollmentState;
    private DialogsActivity dialogs;
    private ChatActivity chat;
    private DialogsActivity forwardSelector;private String forwardSourceConversation,forwardSourceRow;
    private SettingsActivity settings;
    private ContactsActivity contacts;
    private ProfileActivity peerProfile;
    private ChangeNameActivity nameEditor;
    private DrawerLayoutAdapter drawerAdapter;
    private String accountDisplayName="",accountAddress="";
    private DiscoveryVerifier.Verified node;
    private AccountEnrollment enrollment;
    private LoomMessengerCoordinator coordinator;
    private LoomGroupFacade groups;
    private LoomCallFacade calls;
    private boolean directCallAllowed,callNeedsReview;
    private String richConversationId; private boolean directRichAllowed,federatedTextOnly;
    private boolean richAllowedFor(String id){return id!=null&&chat!=null&&id.equals(chat.loomConversationId())&&id.equals(richConversationId)&&directRichAllowed&&!federatedTextOnly;}
    private long pendingIceToken,awaitingCallMicGeneration;
    private String pendingCallConversation;
    private org.telegram.ui.ActionBar.AlertDialog callNetworkDialog;
    private static final int CALL_MICROPHONE_PERMISSION_REQUEST=7405;
    private GroupCreateActivity groupSelector;private GroupCreateFinalActivity groupFinal;
    private ProfileActivity groupProfile;private String groupProfileId,addingMemberGroup;
    private boolean groupProfileNeedsReopen,pendingGroupMemberAdd;
    private org.telegram.ui.ActionBar.AlertDialog groupAddConfirmation;
    private String pendingGroupDeviceToken,pendingGroupTitle,pendingGroupId;
    private boolean groupNeedsReopen;
    private final java.util.LinkedHashMap<String,LoomGroupFacade.Row> groupRows=new java.util.LinkedHashMap<>();
    private final java.util.HashMap<String,Long> groupReadSequence=new java.util.HashMap<>();
    private final java.util.HashMap<String,String> confirmedCreatedTitles=new java.util.HashMap<>();
    private final io.loom.next.session.VoiceDraftController voiceDraft;
    private static final int VOICE_PERMISSION_REQUEST=7404;
    private String awaitingVoicePermission;
    private boolean destroyed,foreground,revealWhenResumed;
    private AlertDialog sensitiveDialog;
    private boolean awaitingRecoveryAuthentication;
    private static final int RECOVERY_AUTH_REQUEST=7401, FILE_PICK_REQUEST=7402, FILE_EXPORT_REQUEST=7403;
    private Uri selectedFile;
    private static final int MUSIC_PERMISSION_REQUEST=7406;
    private long musicPickerGeneration;
    private String awaitingMusicPermission;
    private CancellationSignal musicPickerSignal;
    private org.telegram.ui.ActionBar.BottomSheet musicPickerSheet;
    private ChatActivity.LoomMusicInfo selectedMusicInfo;
    private String selectedVideoRequest,selectedVideoCaption="",deferredVideoConversation;private Uri deferredVideoUri;
    private ChatActivity.LoomVideoInfo selectedVideoInfo;
    private boolean videoPreparing;
    private long videoViewerGeneration;private String activeVideoConversation,activeVideoRow;
    private org.telegram.ui.PhotoViewer.LoomVideoViewer videoViewer;
    private io.loom.next.session.VideoPlaybackSession videoPlayer,undrainedVideoPlayer;
    private String audioPlayingConversation,audioPlayingId;private ChatActivity.LoomAudioState audioPlayingState=ChatActivity.LoomAudioState.STOPPED;private float audioPlayingProgress;
    private final java.util.WeakHashMap<io.loom.next.session.MusicPreparation.Artwork,Bitmap> musicArtwork=new java.util.WeakHashMap<>();
    private ChatActivity.LoomAttachmentKind pendingPickKind=ChatActivity.LoomAttachmentKind.FILE,selectedKind=ChatActivity.LoomAttachmentKind.FILE;
    private String selectedPhotoRequest;private Bitmap selectedPhotoPreview;private boolean photoPreparing;
    private String selectedFileName,selectedFileConversation,pendingPickConversation,pendingExportConversation,pendingExportMessage;
    private long selectedFileSize=-1;
    private boolean fileBusy,fileAllowed;
    private long fileSelectionGeneration;
    private CancellationSignal fileInfoSignal;
    private static final java.util.concurrent.ExecutorService FILE_INFO=new java.util.concurrent.ThreadPoolExecutor(0,2,30,java.util.concurrent.TimeUnit.SECONDS,new java.util.concurrent.SynchronousQueue<Runnable>(),r->{Thread t=new Thread(r,"Loom file metadata");t.setDaemon(true);return t;});
    private static final java.util.concurrent.ScheduledExecutorService FILE_INFO_DEADLINES=java.util.concurrent.Executors.newScheduledThreadPool(2,r->{Thread t=new Thread(r,"Loom file metadata deadline");t.setDaemon(true);return t;});
    private final java.util.HashMap<String,LoomMessengerCoordinator.AttachmentRow> latestAttachments=new java.util.HashMap<>();
    private String listStatus="";
    private List<LoomMessengerCoordinator.ChatRow> latestChats=Collections.emptyList();

    public LoomNativeHost(LaunchActivity activity){
        this.activity=activity;
        locationSource=new io.loom.next.session.ForegroundLocationSource(activity,this::locationFixResult);
        voiceDraft=new io.loom.next.session.VoiceDraftController(activity,activity::runOnUiThread,new io.loom.next.session.VoiceDraftController.Port(){
            @Override public void changed(String conversation,io.loom.next.session.VoiceDraftController.Snapshot snapshot){renderVoiceDraft(conversation,snapshot);}
            @Override public void stage(String conversation,long token,io.loom.next.session.VoicePreparation.Prepared prepared){
                if(destroyed||!foreground||chat==null||!conversation.equals(chat.loomConversationId())||coordinator==null){prepared.close();voiceDraft.finishSend(conversation,token,false);return;}
                coordinator.stageVoice(conversation,token,prepared);
            }
        });
        pins=activity.getSharedPreferences("loom_public_node_pins",Context.MODE_PRIVATE);
        privateNotices=new LoomPrivateNotificationHost(activity,R.drawable.loom_private_notice);
        wallpaperPreference=new LoomWallpaperPreference(activity);
        AndroidUtilities.checkDisplaySize(activity,activity.getResources().getConfiguration());
        AndroidUtilities.fillStatusBarHeight(activity,false);
        // Actual upstream navigation and theme resources, no Telegram account initialization.
        Theme.createDialogsResources(activity);
        layout=new ActionBarLayout(activity,false);
        layout.setFragmentStack(new ArrayList<BaseFragment>());
        activity.actionBarLayout=layout;
        WindowCompat.setDecorFitsSystemWindows(activity.getWindow(),false);
        root=new DrawerLayoutContainer(activity);
        root.setParentActionBarLayout(layout);root.setActionBarLayout(layout);layout.setDrawerLayoutContainer(root);
        activity.drawerLayoutContainer=root;
        root.addView(layout,new FrameLayout.LayoutParams(-1,-1));
        activity.frameLayout=root;appLock=LoomAppLockFacade.openIfPackaged(activity,this,org.telegram.messenger.web.BuildConfig.LOOM_APP_LOCK_CANDIDATE);if(appLock==null){lockShell=null;activity.setContentView(root);}else{lockShell=new FrameLayout(activity);lockShell.addView(root,new FrameLayout.LayoutParams(-1,-1));activity.setContentView(lockShell);}
        androidx.core.view.WindowInsetsControllerCompat bars=WindowCompat.getInsetsController(activity.getWindow(),root);
        bars.setAppearanceLightStatusBars(androidx.core.graphics.ColorUtils.calculateLuminance(Theme.getColor(Theme.key_actionBarDefault))>0.5);
        bars.setAppearanceLightNavigationBars(androidx.core.graphics.ColorUtils.calculateLuminance(Theme.getColor(Theme.key_windowBackgroundWhite))>0.5);
        ViewCompat.requestApplyInsets(root);
        activity.getOnBackPressedDispatcher().addCallback(activity,new OnBackPressedCallback(true){
            @Override public void handleOnBackPressed(){if(!back())activity.finish();}
        });
        if(appLock!=null)appLock.start();if(!appLocked())showLogin();
    }
    private boolean appLocked(){return appLock!=null&&appLock.locked();}
    private String text(int id){return activity.getString(id);}
    private boolean alive(){return !destroyed&&!appLocked()&&!activity.isFinishing()&&!activity.isDestroyed();}
    private void ui(Runnable action){activity.runOnUiThread(()->{if(alive())action.run();});}
    private void submit(Runnable action){if(appLock==null){if(!destroyed)worker.submit(action);return;}if(!destroyed&&!appLocked())worker.submit(()->{if(!destroyed&&!appLocked())action.run();});}
    private void replace(BaseFragment screen){
        if(layout.getFragmentStack().isEmpty()){
            if(!layout.addFragmentToStack(screen))throw new IllegalStateException("Upstream fragment rejected");
            layout.showLastFragment();
        }else if(!layout.presentFragment(screen,true,true,false,false))throw new IllegalStateException("Upstream navigation rejected");
    }
    private void showLogin(){
        if(appLocked()||destroyed)return;
        clearPrivateNotices(false);noticeScreen=null;wallpaperScreen=null;
        closeCallCapability();directCallAllowed=false;
        voiceDraft.cancelCurrent();awaitingVoicePermission=null;
        if(groups!=null){groups.close();groups=null;}groupRows.clear();groupReadSequence.clear();confirmedCreatedTitles.clear();groupSelector=null;groupFinal=null;groupProfile=null;groupProfileId=null;addingMemberGroup=null;groupProfileNeedsReopen=false;pendingGroupMemberAdd=false;if(groupAddConfirmation!=null){groupAddConfirmation.dismiss();groupAddConfirmation=null;}pendingGroupDeviceToken=null;pendingGroupTitle=null;pendingGroupId=null;
        if(coordinator!=null){coordinator.close();coordinator=null;}dialogs=null;chat=null;settings=null;nameEditor=null;contacts=null;peerProfile=null;
        root.closeLoomDrawer();root.setLoomDrawer(null);drawerAdapter=null;accountDisplayName="";accountAddress="";clearFileSelection();pendingPickConversation=null;pendingExportConversation=null;pendingExportMessage=null;latestAttachments.clear();fileAllowed=false;richConversationId=null;directRichAllowed=false;federatedTextOnly=false;
        // Sign-out/recovery must not retain an earlier authenticated fragment under admission.
        layout.removeAllFragments();renderedEnrollmentState=null;login=LoginActivity.forLoom(this);replace(login);
        String selected=pins.getString("selected_endpoint",null);
        if(selected!=null){login.loomSetAddress(selected);checkNode(selected);}
    }
    @Override public CharSequence text(LoginActivity.LoomLoginLabel label){
        switch(label){
            case WELCOME:return text(R.string.loom_welcome);
            case NODE_ADDRESS:return text(R.string.loom_node_address);
            case CONTINUE:return text(R.string.loom_continue);
            case VERIFY_NODE:return text(R.string.loom_verify_node);
            case VERIFIED_NODE:return text(R.string.loom_verified_node);
            case USERNAME:return text(R.string.loom_username);
            case DISPLAY_NAME:return text(R.string.loom_display_name);
            case PASSWORD:return text(R.string.loom_password);
            case SIGN_IN:return text(R.string.loom_sign_in);
            case CREATE_ACCOUNT:return text(R.string.loom_create_account);
            case EXISTING_ACCOUNT:return text(R.string.loom_existing_account);
            default:throw new IllegalArgumentException("Unsupported Loom admission label");
        }
    }
    @Override public boolean canReturnToNode(){return login!=null&&renderedEnrollmentState==null;}
    @Override public void checkNode(String address){
        if(login==null)return;final LoginActivity admission=login;login.loomBusy(true);login.loomStatus(text(R.string.checking));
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
                ui(()->{
                    if(login!=admission||!alive())return;
                    if(!foreground){admission.loomBusy(false);admission.loomStatus(text(R.string.loom_verify_node));return;}
                    // Verified discovery has completed. A user decision is not
                    // active network work: stop the genuine FAB progress loop.
                    admission.loomConfirmationPending(true);
                    new AlertDialog.Builder(activity).setTitle(R.string.confirm_pin)
                    .setMessage(text(R.string.compare_fingerprint)+"\n\n"+verified.authority+"\n"+verified.fingerprint)
                    .setPositiveButton(R.string.trust_node,(d,w)->{
                        if(login!=admission||!alive())return;
                        if(!foreground){admission.loomBusy(false);admission.loomStatus(text(R.string.loom_verify_node));return;}
                        String prior=pins.getString(verified.authority,null);
                        if(prior!=null&&!DiscoveryVerifier.matchesPin(verified,prior)){failed(true);return;}
                        if(!pins.edit().putString(verified.authority,verified.nodeId).commit()){failed(false);return;}
                        admission.loomConfirmationPending(false);admission.loomBusy(true);
                        submit(()->{try{authorize(verified);}catch(Exception e){failed(e instanceof SecurityException);}});
                    }).setNegativeButton(android.R.string.cancel,(d,w)->{if(login==admission)admission.loomBusy(false);})
                    .setOnCancelListener(d->{if(login==admission)admission.loomBusy(false);}).show();
                });
            }catch(Exception e){failed(e instanceof SecurityException);}
        });
    }
    private void authorize(DiscoveryVerifier.Verified verified)throws Exception{
        AccountApi api=new AccountApi(verified,pins.getString(verified.authority,null));api.verifyLiveNode();
        AccountEnrollment candidate=new AccountEnrollment(new KeystoreVault(activity),api);
        AccountEnrollment.NodeSelection selection=candidate.selectNode(()->{
            if(!pins.edit().putString("selected_endpoint",verified.endpoint).commit())throw new java.io.IOException("Pin write failed");
        });
        ui(()->{node=verified;enrollment=candidate;render(selection.state,selection.username,selection.revocationPending);});
    }
    private void failed(boolean security){ui(()->{if(login!=null){login.loomNodeStep();login.loomStatus(text(security?R.string.identity_changed:R.string.failed));login.loomBusy(false);}});}
    private void refreshEnrollment()throws Exception{
        AccountEnrollment.NodeSelection selection=enrollment.presentationSelection();
        ui(()->render(selection.state,selection.username,selection.revocationPending));
    }
    private void enrollmentFailed(){
        try{
            AccountEnrollment.NodeSelection selection=enrollment.presentationSelection();
            ui(()->{render(selection.state,selection.username,selection.revocationPending);if(login!=null&&!selection.revocationPending)login.loomStatus(text(selection.state==AccountEnrollment.State.PREPARED_RESELECT?R.string.loom_register_rejected_retry:R.string.loom_operation_failed));});
        }catch(Exception ignored){failed(true);}
    }
    private void render(AccountEnrollment.State state,String user,boolean revocationPending){
        renderedEnrollmentState=state;
        if(revocationPending){
            if(login==null)return;
            login.loomAction(text(R.string.loom_chat_recover_session),()->{
                login.loomConfirmationPending(true);
                new AlertDialog.Builder(activity).setTitle(R.string.loom_chat_recover_session).setMessage(R.string.loom_native_partial_recovery)
                .setNegativeButton(android.R.string.cancel,(d,w)->login.loomBusy(false))
                .setOnCancelListener(d->login.loomBusy(false))
                .setPositiveButton(android.R.string.ok,(d,w)->{login.loomConfirmationPending(false);submit(()->{try{enrollment.prepareDeviceRecovery();refreshEnrollment();}catch(Exception e){enrollmentFailed();}});}).show();
            });
            login.loomStatus(activity.getString(io.loom.next.session.core.R.string.loom_revocation_pending));return;
        }
        if(state==AccountEnrollment.State.ENROLLED){showDialogs();return;}
        if(login==null)return;
        if(state==AccountEnrollment.State.PENDING_APPROVAL){
            login.loomAction(text(R.string.loom_check_approval),()->submit(()->{try{enrollment.pollPending();refreshEnrollment();}catch(Exception e){enrollmentFailed();}}));
            login.loomStatus(text(R.string.loom_pending));return;
        }
        if(state==AccountEnrollment.State.DEVICE_KEYS_SAVED){
            login.loomAction(text(R.string.loom_finish_enrollment),()->submit(()->{try{enrollment.resumePublication();refreshEnrollment();}catch(Exception e){enrollmentFailed();}}));
            login.loomSecondary(text(R.string.loom_chat_recover_session),()->new AlertDialog.Builder(activity)
                .setTitle(R.string.loom_chat_recover_session)
                .setMessage(R.string.loom_native_partial_recovery)
                .setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(android.R.string.ok,(d,w)->{
                    login.loomBusy(true);
                    submit(()->{try{enrollment.prepareDeviceRecovery();refreshEnrollment();}catch(Exception e){enrollmentFailed();}});
                }).show());
            login.loomStatus(text(R.string.loom_resume));return;
        }
        if(state==AccountEnrollment.State.REJECTED){login.loomBlocked();login.loomStatus(text(R.string.loom_rejected));return;}
        boolean register=state==AccountEnrollment.State.PREPARED||state==AccountEnrollment.State.PREPARED_RESELECT;
        boolean lockUser=state!=null&&state!=AccountEnrollment.State.RESTORE_PREPARED&&state!=AccountEnrollment.State.PREPARED_RESELECT;
        login.loomAccountStep(user,register,state!=null,lockUser);
        if(state==AccountEnrollment.State.REGISTRATION_REQUESTED)login.loomStatus(text(R.string.loom_registration_unknown));
        if(state==AccountEnrollment.State.APPROVED)login.loomStatus(text(R.string.loom_approved));
        if(state==AccountEnrollment.State.PREPARED_RESELECT)login.loomStatus(text(R.string.loom_register_rejected_retry));
        if(state==AccountEnrollment.State.RECOVERY_REQUIRED)login.loomStatus(text(R.string.loom_recovery_required));
    }
    @Override public void credentials(String username,String display,char[] password,boolean register){
        if(destroyed){wipePassword(password);return;}trackPassword(password);
        final String normalized=username.trim().toLowerCase(Locale.ROOT);
        if(enrollment==null||!normalized.matches("[a-z0-9_][a-z0-9_.-]{2,31}")||password.length<10||
            (register&&(password.length<12||display.trim().isEmpty()||display.length()>80))){
            wipePassword(password);login.loomBusy(false);login.loomStatus(text(R.string.loom_invalid_credentials));return;
        }
        login.loomBusy(true);
        submit(()->{
            try{
                if(register){
                    enrollment.prepareRegistrationIdentity(normalized);
                    activity.runOnUiThread(()->{if(alive())chooseBackup(normalized,display,password);else wipePassword(password);});
                }else if(enrollment.canUseSavedIdentity(normalized)){
                    try{enrollment.loginWithSavedIdentity(normalized,password,DEVICE_NAME);refreshEnrollment();}
                    finally{wipePassword(password);}
                }else activity.runOnUiThread(()->{if(alive())phraseDialog(null,phrase->doLogin(normalized,password,phrase),()->cancelPassword(password));else wipePassword(password);});
            }catch(Exception e){wipePassword(password);enrollmentFailed();}
        });
    }
    private void cancelPassword(char[] password){wipePassword(password);submit(()->{try{refreshEnrollment();}catch(Exception e){enrollmentFailed();}});}
    private void chooseBackup(String username,String display,char[] password){
        if(!foreground){cancelPassword(password);return;}
        if(login!=null)login.loomConfirmationPending(true);
        boolean[] chosen={false};
        AlertDialog d=new AlertDialog.Builder(activity).setTitle(R.string.loom_native_backup_title).setMessage(R.string.loom_native_backup_warning)
            .setPositiveButton(R.string.loom_native_backup_now,(dialog,which)->{
                chosen[0]=true;
                if(login!=null){login.loomConfirmationPending(false);login.loomBusy(true);}
                submit(()->{try{
                    List<String> words=enrollment.recoveryWords();
                    activity.runOnUiThread(()->{if(alive())phraseDialog(words,phrase->doRegister(username,display,password,phrase,false),()->cancelPassword(password),()->doRegister(username,display,password,null,true));else wipePassword(password);});
                }catch(Exception e){wipePassword(password);enrollmentFailed();}});
            })
            .setNegativeButton(R.string.loom_native_backup_later,(dialog,which)->{chosen[0]=true;doRegister(username,display,password,null,true);}).create();
        d.setOnDismissListener(dialog->{if(sensitiveDialog==d)sensitiveDialog=null;if(!chosen[0])cancelPassword(password);});
        sensitiveDialog=d;if(d.getWindow()!=null)d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);d.show();
    }
    private void doRegister(String username,String display,char[] password,String phrase,boolean deferred){
        if(login!=null){login.loomConfirmationPending(false);login.loomBusy(true);}
        submit(()->{try{
            if(deferred)enrollment.registerDeferred(username,display,password,DEVICE_NAME);
            else enrollment.register(username,display,password,DEVICE_NAME,phrase);
            refreshEnrollment();
        }catch(Exception e){enrollmentFailed();}finally{wipePassword(password);}});
    }
    private void doLogin(String username,char[] password,String phrase){
        if(login!=null){login.loomConfirmationPending(false);login.loomBusy(true);}
        submit(()->{try{enrollment.login(username,password,DEVICE_NAME,phrase);refreshEnrollment();}
            catch(Exception e){enrollmentFailed();}finally{wipePassword(password);}});
    }
    private interface PhraseAction{void accept(String phrase);}
    private void phraseDialog(List<String> words,PhraseAction accepted,Runnable cancelled){phraseDialog(words,accepted,cancelled,null);}
    private void phraseDialog(List<String> words,PhraseAction accepted,Runnable cancelled,Runnable defer){
        if(!foreground){cancelled.run();return;}
        if(login!=null)login.loomConfirmationPending(true);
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
        AlertDialog.Builder builder=new AlertDialog.Builder(activity).setTitle(R.string.loom_recovery_title).setView(scroll)
            .setPositiveButton(android.R.string.ok,null).setNegativeButton(android.R.string.cancel,null);
        if(defer!=null)builder.setNeutralButton(R.string.loom_native_backup_later,(d,w)->{submitted[0]=true;defer.run();});
        AlertDialog dialog=builder.create();
        dialog.setOnDismissListener(d->{input.getText().clear();if(shown!=null)shown.setText("");if(sensitiveDialog==dialog)sensitiveDialog=null;if(!submitted[0])cancelled.run();});
        sensitiveDialog=dialog;if(dialog.getWindow()!=null)dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String phrase=input.getText().toString().trim().toLowerCase(Locale.ROOT);
            if(phrase.split("\\s+").length!=24){input.setError(text(R.string.loom_recovery_hint));return;}
            submitted[0]=true;dialog.dismiss();accepted.accept(phrase);
        });
    }
    private void showDialogs(){
        if(appLocked()||destroyed)return;
        if(node==null||enrollment==null)throw new SecurityException("Enrollment missing");
        if(coordinator!=null)return;
        dialogs=DialogsActivity.forLoom(this);
        coordinator=new LoomMessengerCoordinator(activity,node,pins.getString(node.authority,null),enrollment,this::showLogin,this);
        refreshPrivateNoticePolicy();
        try{groups=LoomGroupFacade.openIfPackaged(activity,node,pins.getString(node.authority,null),enrollment,this);}catch(IllegalStateException unavailable){groups=null;}
        try{calls=LoomCallFacade.openIfPackaged(activity,node,pins.getString(node.authority,null),enrollment,this);}catch(IllegalStateException unavailable){calls=null;}
        replace(dialogs);login=null;buildDrawer();if(foreground){coordinator.start();if(groups!=null)groups.start();if(calls!=null)calls.foreground();}
    }
    @Override public CharSequence title(){return text(R.string.loom_welcome);}
    @Override public CharSequence status(){return listStatus;}
    @Override public void refresh(DialogsActivity screen){if(coordinator!=null)coordinator.refreshChats();if(groups!=null)groups.refreshCatalogue();}
    @Override public void requestSearch(DialogsActivity screen){if(screen==dialogs&&coordinator!=null)openContacts(true);}
    private void openContacts(boolean startSearch){
        if(contacts!=null||coordinator==null||dialogs==null||chat!=null||settings!=null)return;
        root.closeLoomDrawerImmediately();
        ContactsActivity next=ContactsActivity.forLoom(this,startSearch);contacts=next;
        if(!layout.presentFragment(next,false,true,false,false)){contacts=null;throw new IllegalStateException("Upstream ContactsActivity rejected");}
    }
    @Override public void refresh(ContactsActivity screen){if(screen==contacts&&coordinator!=null)coordinator.refreshContacts();}
    @Override public void resolve(ContactsActivity screen,String address){if(screen==contacts&&coordinator!=null)coordinator.openSearch(address);}
    @Override public void closed(ContactsActivity screen){if(screen==contacts){contacts=null;if(coordinator!=null)coordinator.closeContacts();}}
    @Override public void showContacts(List<LoomMessengerCoordinator.ContactRow> contactsRows,boolean loading,CharSequence error){
        if(groupSelector!=null){ArrayList<GroupCreateActivity.Contact> verified=new ArrayList<>();if(contactsRows!=null)for(LoomMessengerCoordinator.ContactRow row:contactsRows)if(!row.blocked&&coordinator!=null&&coordinator.localRichAddress(row.address)){try{verified.add(new GroupCreateActivity.Contact(row.address,row.displayName));}catch(IllegalArgumentException unsafe){}}
            groupSelector.showLoomContacts(verified,error!=null?error:loading?text(R.string.loom_msg_loading):"");}
        if(contacts==null)return;
        ArrayList<ContactsActivity.LoomContactRow> rows=new ArrayList<>();
        if(contactsRows!=null)for(LoomMessengerCoordinator.ContactRow row:contactsRows)rows.add(
            new ContactsActivity.LoomContactRow(row.address,row.displayName,row.conversationId,row.blocked));
        contacts.showLoomContacts(rows,error!=null?error:loading?text(R.string.loom_msg_loading):"");
    }
    private void buildDrawer(){
        RecyclerListView list=new RecyclerListView(activity);
        list.setLayoutManager(new LinearLayoutManager(activity));
        List<DrawerLayoutAdapter.Item> items=new ArrayList<>();
        items.add(new DrawerLayoutAdapter.Item(1,activity.getString(org.telegram.messenger.R.string.NewMessageTitle),org.telegram.messenger.R.drawable.msg_contacts));
        if(groups!=null)items.add(new DrawerLayoutAdapter.Item(3,activity.getString(org.telegram.messenger.R.string.NewGroup),org.telegram.messenger.R.drawable.msg_groups));
        items.add(new DrawerLayoutAdapter.Item(2,activity.getString(org.telegram.messenger.R.string.Settings),org.telegram.messenger.R.drawable.msg_settings));
        final DrawerLayoutAdapter installed=new DrawerLayoutAdapter(activity,accountDisplayName,accountAddress,items);
        drawerAdapter=installed;list.setAdapter(installed);
        list.setOnItemClickListener((v,position)->{
            if(drawerAdapter!=installed||dialogs==null||coordinator==null)return;
            int id=installed.getId(position);
            if(id<0)return;root.closeLoomDrawerImmediately();
            if(id==1)requestNewChat(dialogs);
            else if(id==2)requestSettings(dialogs);else if(id==3)openGroupSelector();
        });
        root.setLoomDrawer(list);
    }
    @Override public void requestNavigation(DialogsActivity screen){
        if(screen==dialogs&&coordinator!=null&&settings==null&&chat==null&&contacts==null)root.openLoomDrawer();
    }
    @Override public void requestNewChat(DialogsActivity screen){if(screen==dialogs&&coordinator!=null)openContacts(false);}
    @Override public void requestSettings(DialogsActivity screen){
        if(screen!=dialogs||coordinator==null||settings!=null)return;
        if(accountDisplayName.isEmpty()||accountAddress.isEmpty()){coordinator.refreshChats();fileMessage(io.loom.next.session.core.R.string.loom_profile_load_failed);return;}
        root.closeLoomDrawerImmediately();
        SettingsActivity next=SettingsActivity.forLoom(this);settings=next;
        if(!layout.presentFragment(next,false,true,false,false)){settings=null;throw new IllegalStateException("Upstream SettingsActivity rejected");}
    }
    @Override public String displayName(){return accountDisplayName;}
    @Override public String address(){return accountAddress;}
    @Override public boolean supportsCallNetwork(){return calls!=null;}
    @Override public boolean supportsAppLock(){return appLock!=null;}
    private void secureLockWindow(boolean secure){if(secure){if((activity.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)==0){activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);lockAddedSecure=true;}}else if(lockAddedSecure){activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);lockAddedSecure=false;}}
    @Override public void appLockState(LoomAppLockFacade.Snapshot snapshot){
        if(destroyed)return;LoomAppLockFacade.Snapshot previous=appLockSnapshot;appLockSnapshot=snapshot;secureLockWindow(snapshot.enabled||snapshot.locked);
        if(!snapshot.locked){refreshPrivateNoticePolicy();if(settings!=null)settings.refreshLoomSettings();if(snapshot.failure==LoomAppLockFacade.Failure.STORAGE&&(previous==null||previous.failure!=snapshot.failure))fileMessage(io.loom.next.session.core.R.string.loom_app_lock_storage_failed);return;}
        if(lockView==null){lockPreviousAccessibility=root.getImportantForAccessibility();lockPreviousDescendantFocus=root.getDescendantFocusability();}root.closeLoomDrawerImmediately();root.setVisibility(View.INVISIBLE);root.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);root.setDescendantFocusability(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        if(lockView==null){lockView=org.telegram.ui.Components.PasscodeView.forLoom(activity,null,view->{if(view==lockView&&appLock!=null&&appLock.locked())appLock.request(LoomAppLockFacade.Mode.UNLOCK);});lockShell.addView(lockView,new FrameLayout.LayoutParams(-1,-1));lockView.bringToFront();lockView.requestFocus();}
        int message=0;if(snapshot.failure==LoomAppLockFacade.Failure.CLEANUP)message=io.loom.next.session.core.R.string.loom_app_lock_cleanup_failed;else if(snapshot.cleanupPending)message=io.loom.next.session.core.R.string.loom_app_lock_cleaning;else if(snapshot.failure==LoomAppLockFacade.Failure.STORAGE)message=io.loom.next.session.core.R.string.loom_app_lock_storage_failed;else if(!snapshot.deviceSecure)message=org.telegram.messenger.R.string.LoomDeviceAuthenticationUnavailable;else if(snapshot.failure==LoomAppLockFacade.Failure.CANCELLED||snapshot.failure==LoomAppLockFacade.Failure.EXPIRED)message=io.loom.next.session.core.R.string.loom_app_lock_retry;
        lockView.showLoomLocked(message==0?"":activity.getString(message),snapshot.authenticating,snapshot.canAuthenticate);
    }
    @Override public java.util.concurrent.CompletableFuture<Void> lockAndDrain(){
        clearPrivateNotices(false);noticeScreen=null;wallpaperScreen=null;
        // Gate is already LOCKED and opaque. No prior sensitive frame can be navigated or announced.
        try{android.view.View focus=activity.getCurrentFocus();if(focus!=null)AndroidUtilities.hideKeyboard(focus);}catch(RuntimeException ignored){}
        if(appLockConfirmation!=null){appLockConfirmation.dismiss();appLockConfirmation=null;}
        if(sensitiveDialog!=null){sensitiveDialog.dismiss();sensitiveDialog=null;}
        awaitingRecoveryAuthentication=false;revealWhenResumed=false;awaitingVoicePermission=null;awaitingMusicPermission=null;wipeAllPasswords();
        clearLocation(false);closeVideoViewer();closeMusicPicker();musicArtwork.clear();clearFileSelection();pendingPickConversation=null;pendingExportConversation=null;pendingExportMessage=null;latestAttachments.clear();audioPlayingId=null;audioPlayingConversation=null;
        java.util.concurrent.CompletableFuture<Void> voiceDone=voiceDraft.cancelAndDrain();LoomMessengerCoordinator old=coordinator;coordinator=null;java.util.concurrent.CompletableFuture<Void> chatDone=old==null?java.util.concurrent.CompletableFuture.completedFuture(null):old.closeAndDrain();
        // This build is direct-only. An unexpected optional transport is a fail-closed configuration error.
        boolean incompatible=groups!=null||calls!=null;if(groups!=null){groups.pause();groups.close();groups=null;}if(calls!=null){calls.stopAndDrain();closeCallCapability();}
        login=null;dialogs=null;chat=null;settings=null;contacts=null;peerProfile=null;nameEditor=null;forwardSelector=null;forwardSourceConversation=null;forwardSourceRow=null;groupSelector=null;groupFinal=null;groupProfile=null;groupRows.clear();groupReadSequence.clear();confirmedCreatedTitles.clear();root.closeLoomDrawerImmediately();root.setLoomDrawer(null);drawerAdapter=null;accountDisplayName="";accountAddress="";latestChats=Collections.emptyList();listStatus="";fileAllowed=false;directCallAllowed=false;
        layout.removeAllFragments();layout.onPause();
        java.util.concurrent.CompletableFuture<Void> hostDone=new java.util.concurrent.CompletableFuture<>();try{worker.execute(()->{node=null;enrollment=null;renderedEnrollmentState=null;hostDone.complete(null);});}catch(RuntimeException failure){hostDone.completeExceptionally(new IllegalStateException("Host cleanup incomplete"));}
        java.util.concurrent.CompletableFuture<Void> all=java.util.concurrent.CompletableFuture.allOf(voiceDone,chatDone,hostDone);if(undrainedVideoPlayer!=null||incompatible)all.completeExceptionally(new IllegalStateException("Native cleanup incomplete"));
        java.util.concurrent.ScheduledFuture<?> limit=FILE_INFO_DEADLINES.schedule(()->all.completeExceptionally(new IllegalStateException("Host cleanup deadline")),45,java.util.concurrent.TimeUnit.SECONDS);all.whenComplete((unused,error)->limit.cancel(false));return all;
    }
    @Override public void appUnlocked(){if(destroyed||appLocked())return;if(lockView!=null){lockView.clearLoomLockSource();lockShell.removeView(lockView);lockView=null;}root.setImportantForAccessibility(lockPreviousAccessibility);root.setDescendantFocusability(lockPreviousDescendantFocus);root.setVisibility(View.VISIBLE);showLogin();if(foreground)layout.onResume();}
    private void confirmAppLock(){if(appLock==null||appLocked()||!foreground||appLockSnapshot==null)return;if(!appLockSnapshot.deviceSecure){fileMessage(org.telegram.messenger.R.string.LoomDeviceAppLockNeedsSecureDevice);return;}
        if(appLockConfirmation!=null)appLockConfirmation.dismiss();boolean enabling=!appLock.enabled();AlertDialog dialog=new AlertDialog.Builder(activity).setTitle(org.telegram.messenger.R.string.LoomDeviceAppLockSetting).setMessage(enabling?io.loom.next.session.core.R.string.loom_app_lock_enable_warning:io.loom.next.session.core.R.string.loom_app_lock_disable_warning).setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok,(d,w)->{if(appLock!=null&&!appLocked()&&foreground)appLock.request(enabling?LoomAppLockFacade.Mode.ENABLE:LoomAppLockFacade.Mode.DISABLE);}).create();appLockConfirmation=dialog;dialog.setOnDismissListener(d->{if(appLockConfirmation==dialog)appLockConfirmation=null;});dialog.show();
    }
    @Override public boolean supportsPrivateNotifications(){return privateNotices.supported();}
    private boolean noticeUnlocked(){return !appLocked()&&(appLock==null||!appLock.enabled());}
    private boolean privateNoticeAllowed(){return privateNotices.supported()&&foreground&&!destroyed&&noticeUnlocked()&&privateNotices.optedIn()&&privateNotices.ready()&&coordinator!=null;}
    private void refreshPrivateNoticePolicy(){if(coordinator!=null)coordinator.setForegroundNotifications(privateNoticeAllowed());if(!noticeUnlocked())privateNotices.clear(false);if(noticeScreen!=null)noticeScreen.showLoomNotificationState(snapshot());if(settings!=null)settings.refreshLoomSettings();}
    private void clearPrivateNotices(boolean forgetOptIn){pendingInbox=false;privateNotices.clear(forgetOptIn);if(coordinator!=null)coordinator.setForegroundNotifications(false);}
    private String notificationStatus(){return activity.getString(!noticeUnlocked()?io.loom.next.session.core.R.string.loom_notice_lock_disabled:!privateNotices.optedIn()?io.loom.next.session.core.R.string.loom_notice_off:privateNotices.ready()?io.loom.next.session.core.R.string.loom_notice_on:io.loom.next.session.core.R.string.loom_notice_system_blocked);}
    @Override public NotificationsSettingsActivity.LoomNotificationState snapshot(){return new NotificationsSettingsActivity.LoomNotificationState(privateNotices.optedIn(),privateNoticeAllowed(),privateNotices.pending(),noticeUnlocked()&&privateNotices.supported()&&foreground&&coordinator!=null,privateNotices.supported()&&!privateNotices.ready(),notificationStatus());}
    @Override public void refresh(NotificationsSettingsActivity screen){if(screen==noticeScreen)refreshPrivateNoticePolicy();}
    @Override public void setEnabled(NotificationsSettingsActivity screen,boolean enabled){if(screen!=noticeScreen||!alive()||!foreground||coordinator==null||enabled&&!noticeUnlocked())return;if(!privateNotices.setEnabled(enabled,coordinator))fileMessage(io.loom.next.session.core.R.string.loom_notice_system_blocked);refreshPrivateNoticePolicy();}
    @Override public void openSystemSettings(NotificationsSettingsActivity screen){if(screen==noticeScreen&&alive()&&foreground&&!privateNotices.ready())privateNotices.systemSettings();}
    @Override public void closed(NotificationsSettingsActivity screen){if(screen==noticeScreen){noticeScreen=null;privateNotices.cancelPending();}}
    private void openPrivateNotificationSettings(){if(settings==null||noticeScreen!=null||!supportsPrivateNotifications())return;NotificationsSettingsActivity next=NotificationsSettingsActivity.forLoom(this);noticeScreen=next;if(!layout.presentFragment(next,false,true,false,false)){noticeScreen=null;throw new IllegalStateException("Upstream notification settings rejected");}}
    @Override public void privateMessageAvailable(){if(privateNoticeAllowed())privateNotices.post();}
    @Override public void inboxIntent(Intent intent){if(!privateNotices.inbox(intent)||appLocked()||destroyed)return;pendingInbox=true;if(foreground)openNoticeInbox();}
    private void openNoticeInbox(){if(!pendingInbox||!foreground||appLocked()||destroyed)return;pendingInbox=false;if(coordinator==null||dialogs==null)return;root.closeLoomDrawerImmediately();if(chat!=null&&layout.getFragmentStack().size()==2&&layout.getFragmentStack().get(1)==chat&&!fileBusy&&sensitiveDialog==null&&VoIPFragment.getLoomInstance()==null)layout.onBackPressed();else if(layout.getFragmentStack().size()==1)coordinator.refreshChats();}
    @Override public boolean supportsChatWallpaper(){return true;}
    @Override public int selectedWallpaper(){return wallpaperPreference.read();}
    @Override public int localWallpaper(ChatActivity screen,String conversationId){
        return alive()&&coordinator!=null&&screen==chat&&conversationId!=null&&conversationId.equals(screen.loomConversationId())?wallpaperPreference.read():WallpapersListActivity.LOOM_WALLPAPER_DEFAULT;
    }
    private boolean currentWallpaperScreen(WallpapersListActivity screen){
        List<BaseFragment> stack=layout.getFragmentStack();
        return screen!=null&&screen==wallpaperScreen&&settings!=null&&coordinator!=null&&alive()&&foreground&&stack!=null&&!stack.isEmpty()&&stack.get(stack.size()-1)==screen;
    }
    private void openWallpaperSettings(){
        List<BaseFragment> stack=layout.getFragmentStack();
        if(!alive()||!foreground||coordinator==null||settings==null||wallpaperScreen!=null||stack==null||stack.isEmpty()||stack.get(stack.size()-1)!=settings)return;
        WallpapersListActivity next=WallpapersListActivity.forLoom(this);wallpaperScreen=next;
        if(!layout.presentFragment(next,false,true,false,false)){wallpaperScreen=null;throw new IllegalStateException("Upstream wallpaper settings rejected");}
    }
    @Override public void selectWallpaper(WallpapersListActivity screen,int choice){
        if(!currentWallpaperScreen(screen)||!WallpapersListActivity.isLoomWallpaperChoice(choice))return;
        if(!wallpaperPreference.write(choice)){fileMessage(org.telegram.messenger.R.string.LoomWallpaperSaveFailed);return;}
        if(!currentWallpaperScreen(screen))return;
        screen.showLoomWallpaper(choice);if(settings!=null)settings.refreshLoomSettings();
        ChatActivity active=chat;
        if(active!=null&&active==chat&&active.loomConversationId()!=null)active.showLoomWallpaper(choice);
    }
    @Override public void closed(WallpapersListActivity screen){if(screen==wallpaperScreen)wallpaperScreen=null;}
    @Override public CharSequence actionSubtitle(SettingsActivity.LoomSettingsAction action){if(action==SettingsActivity.LoomSettingsAction.CHAT_WALLPAPER)return WallpapersListActivity.loomWallpaperLabel(activity,wallpaperPreference.read());if(action==SettingsActivity.LoomSettingsAction.PRIVATE_NOTIFICATIONS)return notificationStatus();if(action==SettingsActivity.LoomSettingsAction.CALL_NETWORK&&calls!=null)return activity.getString(calls.approved()&&!callNeedsReview?io.loom.next.session.core.R.string.loom_call_network_enabled:io.loom.next.session.core.R.string.loom_call_network_disabled);if(action==SettingsActivity.LoomSettingsAction.APP_LOCK&&appLock!=null)return activity.getString(appLock.enabled()?org.telegram.messenger.R.string.LoomDeviceAppLockEnabled:org.telegram.messenger.R.string.LoomDeviceAppLockDisabled);return null;}
    @Override public CharSequence actionTitle(SettingsActivity.LoomSettingsAction action){
        switch(action){
            case EDIT_DISPLAY_NAME:return activity.getString(io.loom.next.session.core.R.string.loom_profile_edit_name);
            case BACKUP_RECOVERY:return text(R.string.loom_native_backup_title);
            case IDENTITY_FINGERPRINT:return text(R.string.loom_chat_own_identity);
            case RECOVER_SESSION:return text(R.string.loom_chat_recover_session);
            case CALL_NETWORK:return activity.getString(io.loom.next.session.core.R.string.loom_call_network_setting);
            case APP_LOCK:return activity.getString(org.telegram.messenger.R.string.LoomDeviceAppLockSetting);
            case PRIVATE_NOTIFICATIONS:return activity.getString(org.telegram.messenger.R.string.NotificationsAndSounds);
            case CHAT_WALLPAPER:return activity.getString(org.telegram.messenger.R.string.ChatBackground);
            case SIGN_OUT:return text(R.string.loom_msg_sign_out);
            default:throw new IllegalArgumentException("Unsupported Loom setting");
        }
    }
    @Override public void onAction(SettingsActivity screen,SettingsActivity.LoomSettingsAction action){
        if(screen!=settings||coordinator==null)return;
        switch(action){
            case EDIT_DISPLAY_NAME:coordinator.openProfileEditor();break;
            case BACKUP_RECOVERY:revealBackup();break;
            case IDENTITY_FINGERPRINT:coordinator.showOwnIdentity();break;
            case RECOVER_SESSION:voiceDraft.cancelAndThen(()->{if(coordinator!=null)coordinator.recoverSession();});break;
            case CALL_NETWORK:if(calls!=null&&foreground&&pendingIceToken==0){calls.foreground();pendingCallConversation=null;pendingIceToken=calls.inspectIce();}break;
            case APP_LOCK:confirmAppLock();break;
            case PRIVATE_NOTIFICATIONS:openPrivateNotificationSettings();break;
            case CHAT_WALLPAPER:openWallpaperSettings();break;
            case SIGN_OUT:voiceDraft.cancelAndThen(()->{if(coordinator!=null)coordinator.signOut();});break;
        }
    }
    @Override public void closed(SettingsActivity screen){if(settings==screen){settings=null;wallpaperScreen=null;}}
    @Override public void accountPresentationChanged(String displayName,String address){
        accountDisplayName=displayName;accountAddress=address;
        if(drawerAdapter!=null)drawerAdapter.setProfile(displayName,address);
        if(settings!=null)settings.showLoomProfile(displayName,address);
    }
    @Override public void openOwnProfileEditor(String displayName){
        if(settings==null||coordinator==null||nameEditor!=null)return;
        ChangeNameActivity next=ChangeNameActivity.forLoom(displayName,this,null);nameEditor=next;
        if(!layout.presentFragment(next,false,true,false,false)){nameEditor=null;throw new IllegalStateException("Upstream ChangeNameActivity rejected");}
    }
    @Override public void saveName(ChangeNameActivity screen,String name){if(screen==nameEditor&&coordinator!=null)coordinator.saveProfileName(name);}
    @Override public void closed(ChangeNameActivity screen){if(nameEditor==screen){nameEditor=null;if(coordinator!=null)coordinator.closeProfileEditor();}}
    @Override public void profileEditResult(boolean accepted,String name,CharSequence error){
        if(nameEditor!=null)nameEditor.finishLoomSave(accepted,error);
        else if(settings!=null&&!accepted)new AlertDialog.Builder(activity).setMessage(error).setPositiveButton(android.R.string.ok,null).show();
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
        if(appLock!=null&&appLock.activityResult(requestCode,resultCode))return;if(appLocked())return;
        if(requestCode==FILE_PICK_REQUEST){String conversation=pendingPickConversation;ChatActivity.LoomAttachmentKind kind=pendingPickKind;pendingPickConversation=null;pendingPickKind=ChatActivity.LoomAttachmentKind.FILE;if(conversation!=null&&resultCode==Activity.RESULT_OK&&data!=null){if(kind==ChatActivity.LoomAttachmentKind.PHOTO)selectedPhotoDocument(conversation,data.getData());else if(kind==ChatActivity.LoomAttachmentKind.VIDEO){if(foreground)selectedVideoDocument(conversation,data.getData());else{deferredVideoConversation=conversation;deferredVideoUri=data.getData();}}else selectedDocument(conversation,data.getData());}return;}
        if(requestCode==FILE_EXPORT_REQUEST){String conversation=pendingExportConversation,message=pendingExportMessage;pendingExportConversation=null;pendingExportMessage=null;if(conversation!=null&&message!=null&&resultCode==Activity.RESULT_OK&&data!=null&&data.getData()!=null&&coordinator!=null)coordinator.exportAttachment(conversation,message,data.getData());return;}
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
        if(isGroup(id)){LoomGroupFacade.Row row=groupRows.get(id);if(row==null||groups==null)return;openGroupChat(id,groupTitle(id));return;}
        String title=id;for(LoomMessengerCoordinator.ChatRow c:latestChats)if(id.equals(c.id)){title=c.title;break;}
        navigateToConversation(id,title);
    }
    @Override public void closed(DialogsActivity screen){}
    @Override public void showChats(List<LoomMessengerCoordinator.ChatRow> chats,boolean loading,CharSequence error){
        if(forwardSelector!=null&&foreground&&coordinator!=null)coordinator.forwardTargets(forwardSourceConversation,forwardSourceRow);
        if(chats!=null)latestChats=new ArrayList<>(chats);
        listStatus=error!=null?error.toString():loading?text(R.string.loom_msg_loading):latestChats.isEmpty()&&groupRows.isEmpty()?text(R.string.loom_msg_empty_chats):"";
        renderDialogRows();
    }
    private void renderDialogRows(){
        ArrayList<DialogsActivity.LoomDialogRow> rows=new ArrayList<>();
        for(LoomMessengerCoordinator.ChatRow c:latestChats)rows.add(new DialogsActivity.LoomDialogRow(c.id,DialogsActivity.LoomDialogRow.avatarSeed(c.id),c.title,c.preview,c.epochMillis/1000L,c.unreadCount,org.telegram.ui.Cells.DialogCell.SENT_STATE_NOTHING));
        for(LoomGroupFacade.Row group:groupRows.values())rows.add(DialogsActivity.LoomDialogRow.forGroup(group.id,DialogsActivity.LoomDialogRow.avatarSeed(group.id),groupTitle(group.id),group.preview==null?"":group.preview,group.epochMillis/1000L,group.unreadUncertain?0:group.unreadCount,org.telegram.ui.Cells.DialogCell.SENT_STATE_NOTHING,groupStatusLine(group)));
        java.util.Collections.sort(rows,(a,b)->Integer.compare(b.date,a.date));
        if(dialogs!=null)dialogs.showLoomDialogs(rows,listStatus);
    }
    @Override public void navigateToConversation(String id,CharSequence title){
        if(coordinator==null||dialogs==null)return;
        if(isGroup(id)){openGroupChat(id,title);return;}
        if(groups!=null)groups.closeConversation();
        if(chat!=null&&id.equals(chat.loomConversationId())){coordinator.openChat(id);return;}
        if(!fileBusy||photoPreparing||videoPreparing)clearFileSelection();latestAttachments.clear();fileAllowed=false;directCallAllowed=false;richConversationId=null;directRichAllowed=false;federatedTextOnly=false;
        ChatActivity next=ChatActivity.forLoom(id,title,this);
        chat=next;
        if(!layout.presentFragment(next,contacts!=null,true,false,false)){chat=null;throw new IllegalStateException("Upstream ChatActivity rejected");}
        coordinator.openChat(id);
    }
    @Override public void refresh(ChatActivity screen,String id){if(screen!=chat)return;if(isGroup(id)){if(groups!=null&&!groupNeedsReopen&&groupRows.containsKey(id))groups.refresh(id);}else if(coordinator!=null)coordinator.refreshMessages(id);}
    @Override public void sendText(ChatActivity screen,String id,String message){if(screen!=chat)return;if(isGroup(id)){if(groups!=null)groups.send(id,message);}else if(coordinator!=null)coordinator.sendText(id,message);}
    @Override public void openProfile(ChatActivity screen,String conversationId){
        if(screen!=chat||!conversationId.equals(screen.loomConversationId()))return;
        if(isGroup(conversationId)){if(groups!=null&&groupRows.containsKey(conversationId)&&groupProfile==null)openGroupProfile(conversationId);return;}
        if(coordinator!=null&&peerProfile==null)coordinator.openPeerProfile(conversationId);
    }
    @Override public void directCapabilitiesChanged(String conversationId,boolean richAllowed,boolean federated){if(chat!=null&&conversationId.equals(chat.loomConversationId())){richConversationId=conversationId;directRichAllowed=richAllowed;federatedTextOnly=federated;}}
    @Override public void peerPresentationChanged(String conversationId,String displayName,String address,boolean profileAllowed){
        if(chat!=null&&conversationId.equals(chat.loomConversationId()))chat.showLoomPeer(conversationId,displayName,address,profileAllowed);
    }
    @Override public void openPeerProfile(String conversationId,String displayName,String address,String fingerprint,boolean canMessage){
        if(chat==null||!conversationId.equals(chat.loomConversationId())||coordinator==null||peerProfile!=null)return;
        ProfileActivity next=ProfileActivity.forLoom(new ProfileActivity.LoomPeerProfile(conversationId,address,displayName,fingerprint,canMessage),this);
        peerProfile=next;
        if(!layout.presentFragment(next,false,true,false,false)){peerProfile=null;throw new IllegalStateException("Upstream ProfileActivity rejected");}
    }
    @Override public void message(ProfileActivity screen,String conversationId){
        if(screen==peerProfile&&chat!=null&&conversationId.equals(chat.loomConversationId()))screen.finishFragment();
    }
    @Override public void closed(ProfileActivity screen){if(screen==peerProfile)peerProfile=null;}
    @Override public boolean supportsControls(ChatActivity screen,String conversationId){return foreground&&!destroyed&&screen==chat&&coordinator!=null&&richAllowedFor(conversationId);}
    @Override public void editText(ChatActivity screen,String conversation,String row,String newText){if(supportsControls(screen,conversation))coordinator.editMessage(conversation,row,newText);else screen.finishLoomControl(conversation,row,ChatActivity.LoomControlAction.EDIT,false,text(io.loom.next.session.core.R.string.loom_control_failed));}
    @Override public void deleteForEveryone(ChatActivity screen,String conversation,String row){if(supportsControls(screen,conversation))coordinator.deleteMessageForEveryone(conversation,row);else screen.finishLoomControl(conversation,row,ChatActivity.LoomControlAction.DELETE,false,text(io.loom.next.session.core.R.string.loom_control_failed));}
    @Override public void react(ChatActivity screen,String conversation,String row,String emoji){if(supportsControls(screen,conversation))coordinator.reactToMessage(conversation,row,emoji);else screen.finishLoomControl(conversation,row,ChatActivity.LoomControlAction.REACT,false,text(io.loom.next.session.core.R.string.loom_control_failed));}
    @Override public void controlFinished(String conversation,String row,LoomMessengerCoordinator.ControlAction action,boolean accepted,CharSequence error){if(chat!=null&&conversation.equals(chat.loomConversationId()))chat.finishLoomControl(conversation,row,ChatActivity.LoomControlAction.valueOf(action.name()),accepted,error);}
    @Override public void directMessageDeleted(String conversation,String row){
        if(Objects.equals(activeVideoConversation,conversation)&&Objects.equals(activeVideoRow,row))closeVideoViewer();
        if(Objects.equals(locationConversation,conversation)&&Objects.equals(locationRowId,row))clearLocation(true);
        if(chat!=null&&conversation.equals(chat.loomConversationId()))chat.dismissLoomDeletedMedia(conversation,row);
        LoomMessengerCoordinator.AttachmentRow old=latestAttachments.remove(row);if(old!=null&&old.musicInfo!=null&&old.musicInfo.artwork!=null)musicArtwork.remove(old.musicInfo.artwork);
    }
    @Override public boolean supportsForward(ChatActivity screen,String conversationId){return foreground&&!destroyed&&screen==chat&&coordinator!=null&&richAllowedFor(conversationId);}
    @Override public void requestForward(ChatActivity screen,String conversationId,String sourceRowId){
        if(!supportsForward(screen,conversationId)||forwardSelector!=null||sourceRowId==null)return;
        DialogsActivity next=DialogsActivity.forLoomForward(conversationId,sourceRowId,new DialogsActivity.LoomForwardSource(){
            @Override public void refresh(DialogsActivity screen){if(screen==forwardSelector&&foreground&&coordinator!=null)coordinator.forwardTargets(forwardSourceConversation,forwardSourceRow);}
            @Override public void forwardConfirmed(DialogsActivity screen,String source,String row,String target){
                if(screen==forwardSelector&&foreground&&coordinator!=null&&Objects.equals(source,forwardSourceConversation)&&Objects.equals(row,forwardSourceRow)&&richAllowedFor(source)&&!isGroup(target))coordinator.forwardConfirmed(source,row,target);
                else screen.finishLoomForward(source,row,target,false,text(io.loom.next.session.core.R.string.loom_forward_unavailable));
            }
            @Override public void closed(DialogsActivity screen){if(screen==forwardSelector){forwardSelector=null;forwardSourceConversation=null;forwardSourceRow=null;}}
        });
        forwardSelector=next;forwardSourceConversation=conversationId;forwardSourceRow=sourceRowId;
        if(!layout.presentFragment(next,false,true,false,false)){forwardSelector=null;forwardSourceConversation=null;forwardSourceRow=null;return;}
        coordinator.forwardTargets(conversationId,sourceRowId);
    }
    @Override public void showForwardTargets(String source,String row,List<LoomMessengerCoordinator.ForwardTarget> targets,CharSequence error){
        if(!foreground||forwardSelector==null||!Objects.equals(source,forwardSourceConversation)||!Objects.equals(row,forwardSourceRow))return;
        List<DialogsActivity.LoomForwardTarget> list=new ArrayList<>();for(LoomMessengerCoordinator.ForwardTarget target:targets)list.add(new DialogsActivity.LoomForwardTarget(target.id,target.title,target.address));
        forwardSelector.showLoomForwardTargets(list,error!=null?error:list.isEmpty()?text(io.loom.next.session.core.R.string.loom_forward_no_targets):"");
    }
    @Override public void forwardFinished(String source,String row,String target,boolean queued,CharSequence error){
        if(forwardSelector!=null&&Objects.equals(source,forwardSourceConversation)&&Objects.equals(row,forwardSourceRow))forwardSelector.finishLoomForward(source,row,target,queued,error);
    }
    /** Local Unicode is ordinary verified plaintext inside the existing authenticated send path, not a rich/federated capability or a new transport. */
    @Override public boolean supportsLocalEmoji(ChatActivity screen,String conversationId){
        if(!alive()||!foreground||screen==null||screen!=chat||conversationId==null||!conversationId.equals(screen.loomConversationId())||!screen.isLoomSendReady()||fileBusy||voiceDraft.active(conversationId))return false;
        List<BaseFragment> stack=layout.getFragmentStack();if(stack==null||stack.isEmpty()||stack.get(stack.size()-1)!=screen)return false;
        if(isGroup(conversationId))return groups!=null&&!groupNeedsReopen&&groupRows.containsKey(conversationId);
        return coordinator!=null;
    }
    @Override public boolean supportsReplies(ChatActivity screen,String conversationId){return screen==chat&&coordinator!=null&&richAllowedFor(conversationId);}
    @Override public void sendReply(ChatActivity screen,String conversationId,String message,String targetRowId){
        if(supportsReplies(screen,conversationId))coordinator.sendText(conversationId,message,targetRowId);else if(screen==chat)screen.finishLoomSend(conversationId,false,text(io.loom.next.session.core.R.string.loom_reply_unavailable));
    }
    @Override public void closed(ChatActivity screen,String id){if(screen==chat){clearLocation(true);closeVideoViewer();closeMusicPicker();musicArtwork.clear();audioPlayingId=null;audioPlayingConversation=null;awaitingMusicPermission=null;directCallAllowed=false;if(isGroup(id)&&groups!=null){groupNeedsReopen=false;groups.closeConversation();groups.refreshCatalogue();}voiceDraft.cancel(id);awaitingVoicePermission=null;if(coordinator!=null)coordinator.stopVoicePlayback();chat=null;fileAllowed=false;richConversationId=null;directRichAllowed=false;federatedTextOnly=false;latestAttachments.clear();if(!fileBusy||photoPreparing||videoPreparing)clearFileSelection();if(coordinator!=null)coordinator.refreshChats();}}
    @Override public boolean supportsAttachments(ChatActivity screen,String conversation){
        return coordinator!=null&&coordinator.attachmentsAllowed()&&chat==screen&&richAllowedFor(conversation);
    }
    private void fileMessage(int res){
        if(!alive())return;
        new AlertDialog.Builder(activity).setMessage(res).setPositiveButton(android.R.string.ok,null).show();
    }
    private void clearFileSelection(){
        closeVideoViewer();closeMusicPicker();selectedMusicInfo=null;deferredVideoConversation=null;deferredVideoUri=null;
        if(selectedVideoRequest!=null&&coordinator!=null)coordinator.cancelPreparedVideo(selectedVideoRequest);selectedVideoRequest=null;selectedVideoInfo=null;selectedVideoCaption="";videoPreparing=false;
        fileSelectionGeneration++;
        CancellationSignal signal=fileInfoSignal;fileInfoSignal=null;if(signal!=null)FILE_INFO_DEADLINES.execute(()->{try{signal.cancel();}catch(RuntimeException ignored){}});
        if(selectedPhotoRequest!=null&&coordinator!=null)coordinator.cancelPreparedPhoto(selectedPhotoRequest);
        selectedPhotoRequest=null;selectedPhotoPreview=null;photoPreparing=false;selectedKind=ChatActivity.LoomAttachmentKind.FILE;
        selectedFile=null;selectedFileName=null;selectedFileConversation=null;selectedFileSize=-1;fileBusy=false;
    }
    @Override public boolean supportsPhotos(ChatActivity screen,String conversation){return supportsAttachments(screen,conversation);}
    @Override public boolean supportsLocation(ChatActivity screen,String conversation){return foreground&&screen==chat&&coordinator!=null&&richAllowedFor(conversation);}
    @Override public void requestLocation(ChatActivity screen,String conversation){
        if(!supportsLocation(screen,conversation)||!fileAllowed||fileBusy||voiceDraft.active(conversation)||locationScreen!=null)return;
        clearLocation(false);locationConversation=conversation;LocationActivity next=LocationActivity.forLoom(this);locationScreen=next;
        if(!layout.presentFragment(next,false,true,false,false)){clearLocation(false);fileMessage(io.loom.next.session.core.R.string.loom_location_failed);}
    }
    private void clearLocation(boolean dismiss){locationGeneration++;locationSource.cancel();currentFix=null;locationSending=false;LocationActivity old=locationScreen;locationScreen=null;locationConversation=null;locationRowId=null;viewedLocation=null;approvedMapPoint=null;if(dismiss&&old!=null)old.finishFragment();}
    private boolean validLocationScreen(LocationActivity screen){return alive()&&foreground&&screen!=null&&screen==locationScreen&&chat!=null&&locationConversation!=null&&locationConversation.equals(chat.loomConversationId())&&coordinator!=null;}
    @Override public boolean supportsLive(){return false;}
    @Override public void requestFix(LocationActivity screen){
        if(!validLocationScreen(screen)||locationRowId!=null||!fileAllowed||locationSending)return;
        currentFix=null;locationSource.cancel();long token=++locationGeneration;
        if(!locationSource.permissionGranted()){screen.showLoomFix(null,false,false,activity.getString(io.loom.next.session.core.R.string.loom_location_permission));activity.requestPermissions(new String[]{android.Manifest.permission.ACCESS_COARSE_LOCATION,android.Manifest.permission.ACCESS_FINE_LOCATION},LOCATION_PERMISSION_REQUEST);return;}
        screen.showLoomFix(null,true,false,activity.getString(io.loom.next.session.core.R.string.loom_location_measuring));locationSource.request(token);
    }
    private void locationFixResult(long generation,io.loom.next.session.ForegroundLocationSource.Fix fix,io.loom.next.session.ForegroundLocationSource.Failure failure){
        LocationActivity screen=locationScreen;if(generation!=locationGeneration||!validLocationScreen(screen)||locationRowId!=null)return;
        currentFix=fix;if(fix==null){int res=failure==io.loom.next.session.ForegroundLocationSource.Failure.PERMISSION?io.loom.next.session.core.R.string.loom_location_permission:failure==io.loom.next.session.ForegroundLocationSource.Failure.DISABLED?io.loom.next.session.core.R.string.loom_location_disabled:failure==io.loom.next.session.ForegroundLocationSource.Failure.TIMEOUT?io.loom.next.session.core.R.string.loom_location_timeout:io.loom.next.session.core.R.string.loom_location_failed;screen.showLoomFix(null,false,false,activity.getString(res));return;}
        screen.showLoomFix(new LocationActivity.LoomLocationFix(fix.latitude,fix.longitude,fix.accuracyMeters,fix.capturedAtMillis),false,true,"");
        locationMain.postDelayed(()->{if(generation==locationGeneration&&currentFix==fix&&validLocationScreen(screen)&&!locationSending&&!fix.fresh()){currentFix=null;screen.showLoomFix(null,false,false,activity.getString(io.loom.next.session.core.R.string.loom_location_stale));}},Math.max(1L,fix.remainingFreshMillis()));
    }
    @Override public void sendCurrent(LocationActivity screen){
        if(!validLocationScreen(screen)||locationRowId!=null||!fileAllowed||locationSending)return;
        io.loom.next.session.ForegroundLocationSource.Fix fix=currentFix;if(fix==null||!fix.fresh()||!locationSource.permissionGranted()){currentFix=null;screen.showLoomFix(null,false,false,activity.getString(io.loom.next.session.core.R.string.loom_location_stale));screen.finishLoomLocationSend(false,activity.getString(io.loom.next.session.core.R.string.loom_location_stale));return;}
        locationSending=true;locationSource.cancel();coordinator.sendCurrentLocation(locationConversation,locationGeneration,fix);
    }
    @Override public void locationSendFinished(String conversation,long token,boolean accepted,CharSequence error){
        if(token!=locationGeneration||!conversation.equals(locationConversation)||!validLocationScreen(locationScreen))return;
        locationSending=false;LocationActivity screen=locationScreen;boolean finished=screen.finishLoomLocationSend(accepted,error);if(accepted){currentFix=null;if(!finished)clearLocation(true);}else if(currentFix==null||!currentFix.fresh())screen.showLoomFix(null,false,false,activity.getString(io.loom.next.session.core.R.string.loom_location_stale));
    }
    @Override public void startLive(LocationActivity screen,int minutes){if(validLocationScreen(screen))screen.finishLoomLocationSend(false,activity.getString(io.loom.next.session.core.R.string.loom_location_failed));}
    @Override public void stopLive(LocationActivity screen){}
    @Override public void stopLiveLocation(ChatActivity screen,String conversation,String rowId){}
    @Override public void closed(LocationActivity screen){if(screen==locationScreen)clearLocation(false);}
    private ChatActivity.LoomLocationRow locationPresentation(LoomMessengerCoordinator.LocationRow row){return row==null?null:new ChatActivity.LoomLocationRow(row.latitude,row.longitude,row.reportedAtMillis,row.expiresAtMillis,ChatActivity.LoomLocationState.valueOf(row.state.name()),row.canOpenMaps,row.canStop);}
    @Override public void requestOpenLocation(ChatActivity screen,String conversation,String rowId){
        if(!supportsLocation(screen,conversation)||locationScreen!=null||rowId==null)return;clearLocation(false);locationConversation=conversation;locationRowId=rowId;coordinator.requestLocationPresentation(conversation,rowId,locationGeneration,false);
    }
    @Override public void openMaps(LocationActivity screen){if(!validLocationScreen(screen)||locationRowId==null||viewedLocation==null||!viewedLocation.canOpenMaps)return;approvedMapPoint=viewedLocation;coordinator.requestLocationPresentation(locationConversation,locationRowId,++locationGeneration,true);}
    @Override public void locationPresentation(String conversation,String rowId,long token,boolean openMaps,LoomMessengerCoordinator.LocationRow row,CharSequence error){
        if(!foreground||token!=locationGeneration||!conversation.equals(locationConversation)||!rowId.equals(locationRowId)||chat==null||!conversation.equals(chat.loomConversationId()))return;
        if(row==null||!row.canOpenMaps){clearLocation(true);fileMessage(io.loom.next.session.core.R.string.loom_location_failed);return;}
        if(openMaps){LoomMessengerCoordinator.LocationRow approved=approvedMapPoint;approvedMapPoint=null;if(!validLocationScreen(locationScreen)||approved==null)return;if(Double.compare(row.latitude,approved.latitude)!=0||Double.compare(row.longitude,approved.longitude)!=0||row.reportedAtMillis!=approved.reportedAtMillis){viewedLocation=row;locationScreen.showLoomLocation(locationPresentation(row),activity.getString(io.loom.next.session.core.R.string.loom_location_stale));return;}String point=String.format(java.util.Locale.US,"%.6f,%.6f",row.latitude,row.longitude);try{activity.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("geo:"+point+"?q="+point)));}catch(android.content.ActivityNotFoundException|SecurityException failure){fileMessage(io.loom.next.session.core.R.string.loom_location_open_failed);}return;}
        if(locationScreen!=null)return;viewedLocation=row;LocationActivity next=LocationActivity.forLoomView(locationPresentation(row),this);locationScreen=next;if(!layout.presentFragment(next,false,true,false,false)){clearLocation(false);fileMessage(io.loom.next.session.core.R.string.loom_location_failed);}
    }
    @Override public boolean supportsMusic(ChatActivity screen,String conversation){return supportsAttachments(screen,conversation)&&foreground;}
    @Override public boolean supportsVideos(ChatActivity screen,String conversation){return supportsAttachments(screen,conversation)&&foreground;}
    private void closeVideoViewer(){
        activeVideoConversation=null;activeVideoRow=null;
        videoViewerGeneration++;if(coordinator!=null)coordinator.cancelVideoLoad();
        io.loom.next.session.VideoPlaybackSession oldPlayer=videoPlayer;videoPlayer=null;if(oldPlayer!=null&&!oldPlayer.closeAndDrain())undrainedVideoPlayer=oldPlayer;if(undrainedVideoPlayer!=null&&undrainedVideoPlayer.closeAndDrain())undrainedVideoPlayer=null;
        org.telegram.ui.PhotoViewer.LoomVideoViewer oldViewer=videoViewer;videoViewer=null;if(oldViewer!=null)oldViewer.close();
    }
    private void selectedVideoDocument(String conversation,Uri uri){
        if(uri==null||!"content".equals(uri.getScheme())||chat==null||!supportsAttachments(chat,conversation)||!fileAllowed){fileMessage(io.loom.next.session.core.R.string.loom_file_selection_failed);return;}
        clearFileSelection();selectedKind=ChatActivity.LoomAttachmentKind.VIDEO;selectedFileConversation=conversation;selectedVideoRequest=java.util.UUID.randomUUID().toString();selectedVideoInfo=new ChatActivity.LoomVideoInfo(0,0,0,null);selectedFileName="video.mp4";videoPreparing=true;fileBusy=true;
        chat.setLoomAttachmentDraft(conversation,new ChatActivity.LoomAttachmentDraft(selectedFileName,-1,true,activity.getString(io.loom.next.session.core.R.string.loom_file_transferring),selectedKind,null,null,selectedVideoInfo));
        coordinator.prepareVideo(conversation,uri,selectedVideoRequest);
    }
    @Override public void videoSelected(String conversation,String requestId,LoomMessengerCoordinator.AttachmentRow video){
        if(!requestId.equals(selectedVideoRequest)||!conversation.equals(selectedFileConversation))return;
        if(video==null||chat==null||!supportsVideos(chat,conversation)||!fileAllowed){clearFileSelection();if(chat!=null&&conversation.equals(chat.loomConversationId()))chat.setLoomAttachmentDraft(conversation,null);fileMessage(io.loom.next.session.core.R.string.loom_file_selection_failed);return;}
        videoPreparing=false;fileBusy=false;selectedFileName=video.displayName;selectedFileSize=video.sizeBytes;selectedVideoInfo=new ChatActivity.LoomVideoInfo(video.width,video.height,video.durationMillis,video.preview);
        chat.setLoomAttachmentDraft(conversation,new ChatActivity.LoomAttachmentDraft(selectedFileName,selectedFileSize,false,"",selectedKind,null,null,selectedVideoInfo));
        requestVideoDraftPreview(chat,conversation);
    }
    @Override public void requestVideoDraftPreview(ChatActivity screen,String conversation){if(supportsVideos(screen,conversation)&&fileAllowed&&!fileBusy&&selectedKind==ChatActivity.LoomAttachmentKind.VIDEO&&selectedVideoRequest!=null&&conversation.equals(selectedFileConversation))openVideo(screen,conversation,selectedVideoRequest,true);}
    @Override public void requestVideoPreview(ChatActivity screen,String conversation,String messageId){if(!supportsVideos(screen,conversation)||messageId==null)return;if(messageId.startsWith("draft:")){downloadAttachment(screen,conversation,messageId);return;}LoomMessengerCoordinator.AttachmentRow row=latestAttachments.get(messageId);if(row==null||row.kind!=LoomMessengerCoordinator.AttachmentKind.VIDEO)return;openVideo(screen,conversation,messageId,false);}
    private void openVideo(ChatActivity screen,String conversation,String rowId,boolean draft){
        if(!supportsVideos(screen,conversation)||coordinator==null||voiceDraft.active(conversation))return;closeVideoViewer();if(undrainedVideoPlayer!=null){fileMessage(io.loom.next.session.core.R.string.loom_file_failed);return;}activeVideoConversation=conversation;activeVideoRow=rowId;long token=videoViewerGeneration;coordinator.requestVideo(conversation,rowId,token,draft);
    }
    @Override public void videoLoaded(String conversation,String rowId,long token,LoomMessengerCoordinator.AttachmentRow video,io.loom.next.session.VideoPreparation.Loaded loaded){
        if(token!=videoViewerGeneration||!Objects.equals(activeVideoConversation,conversation)||!Objects.equals(activeVideoRow,rowId)||chat==null||!supportsVideos(chat,conversation)||!fileAllowed){if(loaded!=null)loaded.close();return;}
        if(video==null||loaded==null){if(loaded!=null)loaded.close();fileMessage(io.loom.next.session.core.R.string.loom_file_selection_failed);return;}
        boolean draft=rowId.equals(selectedVideoRequest)&&conversation.equals(selectedFileConversation);if(!draft&&!latestAttachments.containsKey(rowId)){loaded.close();return;}ChatActivity screen=chat;
        ChatActivity.LoomVideoInfo info=new ChatActivity.LoomVideoInfo(video.width,video.height,video.durationMillis,video.preview);
        try{
            videoPlayer=new io.loom.next.session.VideoPlaybackSession(loaded,(state,position,duration,seek)->{if(token==videoViewerGeneration&&videoViewer!=null)videoViewer.showState(new org.telegram.ui.PhotoViewer.LoomVideoPlayback(org.telegram.ui.PhotoViewer.LoomVideoState.valueOf(state.name()),position,duration,seek,""));});
            videoViewer=org.telegram.ui.PhotoViewer.createLoomVideoViewer(activity,null,info,video.displayName,draft?selectedVideoCaption:null,
                draft?caption->{if(token==videoViewerGeneration&&rowId.equals(selectedVideoRequest))selectedVideoCaption=caption;}:null,
                draft?()->{if(rowId.equals(selectedVideoRequest)&&screen==chat&&conversation.equals(selectedFileConversation))sendAttachment(screen,conversation,selectedVideoCaption);}:null,
                draft?null:()->downloadAttachment(screen,conversation,rowId),new org.telegram.ui.PhotoViewer.LoomVideoPort(){
                    @Override public void surfaceChanged(android.view.Surface surface){if(token==videoViewerGeneration&&videoPlayer!=null)videoPlayer.surfaceChanged(surface);}
                    @Override public void togglePlayback(){if(token!=videoViewerGeneration||videoPlayer==null||!foreground)return;if(videoPlayer.state()==io.loom.next.session.VideoPlaybackSession.State.FAILED){closeVideoViewer();openVideo(screen,conversation,rowId,draft);}else videoPlayer.toggle();}
                    @Override public void seekTo(float progress){if(token==videoViewerGeneration&&videoPlayer!=null&&foreground)videoPlayer.seek(progress);}
                    @Override public void closed(){if(token==videoViewerGeneration){activeVideoConversation=null;activeVideoRow=null;io.loom.next.session.VideoPlaybackSession old=videoPlayer;videoPlayer=null;videoViewer=null;if(old!=null&&!old.closeAndDrain())undrainedVideoPlayer=old;}}
                });
            activeVideoConversation=conversation;activeVideoRow=rowId;videoViewer.getDialog().show();videoPlayer.startPreparation();
        }catch(Exception|OutOfMemoryError failure){loaded.close();closeVideoViewer();fileMessage(io.loom.next.session.core.R.string.loom_file_selection_failed);}
    }
    private void closeMusicPicker(){
        musicPickerGeneration++;CancellationSignal signal=musicPickerSignal;musicPickerSignal=null;
        if(signal!=null)FILE_INFO_DEADLINES.execute(()->{try{signal.cancel();}catch(RuntimeException ignored){}});
        org.telegram.ui.ActionBar.BottomSheet sheet=musicPickerSheet;musicPickerSheet=null;if(sheet!=null)sheet.dismiss();
    }
    private void requestMusicPicker(ChatActivity screen,String conversation){
        if(!supportsMusic(screen,conversation)||!fileAllowed||fileBusy||voiceDraft.active(conversation))return;
        String permission=LoomLocalMusicPicker.permission();
        if(activity.checkSelfPermission(permission)!=android.content.pm.PackageManager.PERMISSION_GRANTED){awaitingMusicPermission=conversation;activity.requestPermissions(new String[]{permission},MUSIC_PERMISSION_REQUEST);return;}
        closeMusicPicker();final long generation=musicPickerGeneration;final CancellationSignal signal=new CancellationSignal();musicPickerSignal=signal;
        final java.util.concurrent.atomic.AtomicBoolean done=new java.util.concurrent.atomic.AtomicBoolean();
        final java.util.concurrent.ScheduledFuture<?> timeout=FILE_INFO_DEADLINES.schedule(()->{
            if(done.compareAndSet(false,true)){ui(()->{if(generation==musicPickerGeneration){closeMusicPicker();fileMessage(io.loom.next.session.core.R.string.loom_file_selection_failed);}});try{signal.cancel();}catch(RuntimeException ignored){}}
        },8,java.util.concurrent.TimeUnit.SECONDS);
        try{FILE_INFO.execute(()->{
            List<LoomLocalMusicPicker.Track> found=null;
            try{found=LoomLocalMusicPicker.query(activity.getContentResolver(),signal);}catch(RuntimeException ignored){}
            if(!done.compareAndSet(false,true))return;timeout.cancel(false);final List<LoomLocalMusicPicker.Track> tracks=found;
            ui(()->{
                if(generation!=musicPickerGeneration||!supportsMusic(screen,conversation)||!fileAllowed)return;
                musicPickerSignal=null;if(tracks==null){fileMessage(io.loom.next.session.core.R.string.loom_file_selection_failed);return;}
                ArrayList<org.telegram.ui.Components.ChatAttachAlertAudioLayout.LoomMusicTrack> rows=new ArrayList<>();
                java.util.HashMap<String,LoomLocalMusicPicker.Track> allowed=new java.util.HashMap<>();
                for(LoomLocalMusicPicker.Track track:tracks){allowed.put(track.token,track);rows.add(new org.telegram.ui.Components.ChatAttachAlertAudioLayout.LoomMusicTrack(track.token,new ChatActivity.LoomMusicInfo(track.title,track.artist,track.duration,null),track.size));}
                musicPickerSheet=org.telegram.ui.Components.ChatAttachAlertAudioLayout.createLoomMusicPicker(activity,null,rows,"",token->{
                    LoomLocalMusicPicker.Track track=allowed.get(token);allowed.clear();
                    if(generation!=musicPickerGeneration||track==null||!supportsMusic(screen,conversation)||!fileAllowed||fileBusy)return;
                    musicPickerSheet=null;clearFileSelection();selectedKind=ChatActivity.LoomAttachmentKind.MUSIC;selectedFile=track.uri;selectedFileConversation=conversation;selectedFileName=track.name;selectedFileSize=track.size;
                    selectedMusicInfo=new ChatActivity.LoomMusicInfo(track.title,track.artist,track.duration,null);
                    screen.setLoomAttachmentDraft(conversation,new ChatActivity.LoomAttachmentDraft(selectedFileName,selectedFileSize,false,"",selectedKind,null,selectedMusicInfo));
                },()->{allowed.clear();if(generation==musicPickerGeneration)musicPickerSheet=null;});
                musicPickerSheet.show();
            });
        });}catch(java.util.concurrent.RejectedExecutionException e){done.set(true);timeout.cancel(false);closeMusicPicker();fileMessage(io.loom.next.session.core.R.string.loom_file_selection_failed);}
    }
    private ChatActivity.LoomMusicInfo musicPresentation(LoomMessengerCoordinator.AttachmentRow row){
        io.loom.next.session.MusicPreparation.Info info=row.musicInfo;Bitmap art=null;
        if(info!=null&&info.artwork!=null){art=musicArtwork.get(info.artwork);if(art==null){try{art=Bitmap.createBitmap(info.artwork.copyArgb(),info.artwork.width,info.artwork.height,Bitmap.Config.ARGB_8888);if(ChatActivity.validLoomMusicArtwork(art))musicArtwork.put(info.artwork,art);else art=null;}catch(RuntimeException|OutOfMemoryError ignored){art=null;}}}
        String title=info==null||info.title==null?row.displayName:info.title;String artist=info==null||info.artist==null?"":info.artist;
        return new ChatActivity.LoomMusicInfo(title,artist,row.durationMillis,art);
    }
    @Override public boolean supportsVoice(ChatActivity screen,String conversation){
        return screen==chat&&coordinator!=null&&foreground&&fileAllowed&&richAllowedFor(conversation)
            &&!fileBusy&&selectedFileConversation==null&&activity.getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_MICROPHONE);
    }
    private CharSequence voiceLabel(int id){return activity.getString(id);}
    private void renderVoiceDraft(String conversation,io.loom.next.session.VoiceDraftController.Snapshot snap){
        if(destroyed||chat==null||!conversation.equals(chat.loomConversationId()))return;
        if(snap==null){chat.showLoomVoiceDraft(conversation,null);return;}
        CharSequence status="";
        switch(snap.phase){
            case STARTING:status=voiceLabel(io.loom.next.session.core.R.string.loom_voice_starting);break;
            case STOPPING:status=voiceLabel(io.loom.next.session.core.R.string.loom_voice_processing);break;
            case FAILED:status=voiceLabel(io.loom.next.session.core.R.string.loom_voice_failed);break;
            case SENDING:status=voiceLabel(io.loom.next.session.core.R.string.loom_file_queued);break;
            default:break;
        }
        chat.showLoomVoiceDraft(conversation,new ChatActivity.LoomVoiceDraft(ChatActivity.LoomVoiceDraft.Phase.valueOf(snap.phase.name()),snap.durationMillis,status,snap.locked,false,snap.canPreview,snap.playing,snap.progress,snap.peaks));
    }
    @Override public void startVoice(ChatActivity screen,String conversation,boolean locked){
        if(!supportsVoice(screen,conversation)||voiceDraft.active(conversation))return;
        if(activity.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
            awaitingVoicePermission=conversation;
            activity.requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO},VOICE_PERMISSION_REQUEST);
            return;
        }
        if(coordinator!=null)coordinator.stopVoicePlayback();
        voiceDraft.start(conversation,locked);
    }
    @Override public void permissionResult(int requestCode,String[] permissions,int[] grantResults){
        if(privateNotices.permissionResult(requestCode,permissions,grantResults,alive()&&noticeUnlocked()&&noticeScreen!=null?coordinator:null)){refreshPrivateNoticePolicy();return;}
        if(appLocked())return;
        if(requestCode==LOCATION_PERMISSION_REQUEST){if(locationScreen!=null&&locationRowId==null)locationScreen.showLoomFix(null,false,false,activity.getString(io.loom.next.session.core.R.string.loom_location_permission));return;}
        if(requestCode==CALL_MICROPHONE_PERMISSION_REQUEST){long generation=awaitingCallMicGeneration;awaitingCallMicGeneration=0;if(generation>0){finishCallAction(generation);android.widget.Toast.makeText(activity,voiceLabel(activity.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)==android.content.pm.PackageManager.PERMISSION_GRANTED?io.loom.next.session.core.R.string.loom_call_mic_ready:io.loom.next.session.core.R.string.loom_voice_permission_denied),android.widget.Toast.LENGTH_SHORT).show();}return;}
        if(requestCode==MUSIC_PERMISSION_REQUEST){String conversation=awaitingMusicPermission;awaitingMusicPermission=null;if(conversation!=null&&chat!=null&&conversation.equals(chat.loomConversationId()))android.widget.Toast.makeText(activity,activity.getString(activity.checkSelfPermission(LoomLocalMusicPicker.permission())==android.content.pm.PackageManager.PERMISSION_GRANTED?io.loom.next.session.core.R.string.loom_music_permission_ready:io.loom.next.session.core.R.string.loom_music_permission_denied),android.widget.Toast.LENGTH_SHORT).show();return;}
        if(requestCode!=VOICE_PERMISSION_REQUEST)return;
        String conversation=awaitingVoicePermission;awaitingVoicePermission=null;
        if(destroyed||conversation==null||chat==null||!conversation.equals(chat.loomConversationId()))return;
        boolean granted=permissions!=null&&permissions.length==1&&android.Manifest.permission.RECORD_AUDIO.equals(permissions[0])&&grantResults!=null&&grantResults.length==1&&grantResults[0]==android.content.pm.PackageManager.PERMISSION_GRANTED;
        // Permission dialog ends the original hold gesture. Require a fresh,
        // explicit tap/hold instead of remotely starting microphone capture.
        android.widget.Toast.makeText(activity,voiceLabel(granted?io.loom.next.session.core.R.string.loom_voice_permission_ready:io.loom.next.session.core.R.string.loom_voice_permission_denied),android.widget.Toast.LENGTH_SHORT).show();
    }
    @Override public void stopVoice(ChatActivity screen,String conversation){if(screen==chat)voiceDraft.stop(conversation);}
    @Override public void cancelVoice(ChatActivity screen,String conversation){if(screen==chat)voiceDraft.cancel(conversation);}
    @Override public void lockVoice(ChatActivity screen,String conversation){if(screen==chat)voiceDraft.lock(conversation);}
    @Override public void playVoiceDraft(ChatActivity screen,String conversation){if(screen==chat&&foreground)voiceDraft.togglePreview(conversation);}
    @Override public void sendVoiceDraft(ChatActivity screen,String conversation){if(supportsVoice(screen,conversation))voiceDraft.send(conversation);}
    @Override public void voiceStageFinished(String conversation,long token,boolean accepted,CharSequence error){voiceDraft.finishSend(conversation,token,accepted);}
    @Override public boolean supportsAudioPlayback(ChatActivity screen,String conversation){return screen==chat&&coordinator!=null&&foreground&&richAllowedFor(conversation);}
    @Override public void toggleAudioPlayback(ChatActivity screen,String conversation,String messageId){if(supportsAudioPlayback(screen,conversation)&&!voiceDraft.active(conversation))coordinator.toggleVoicePlayback(conversation,messageId);}
    @Override public void seekAudio(ChatActivity screen,String conversation,String messageId,float fraction){if(supportsAudioPlayback(screen,conversation))coordinator.seekVoicePlayback(conversation,messageId,fraction);}
    @Override public void voicePlaybackChanged(String conversation,String messageId,io.loom.next.session.VoiceMessagePlayer.State state,float progress){if(chat!=null&&foreground&&conversation.equals(chat.loomConversationId())){if(conversation.equals(audioPlayingConversation)&&audioPlayingId!=null&&!audioPlayingId.equals(messageId))chat.showLoomAudioPlayback(conversation,audioPlayingId,ChatActivity.LoomAudioState.STOPPED,0);audioPlayingConversation=conversation;audioPlayingId=messageId;audioPlayingState=ChatActivity.LoomAudioState.valueOf(state.name());audioPlayingProgress=progress;chat.showLoomAudioPlayback(conversation,messageId,audioPlayingState,progress);}}

    @Override public void requestAttachment(ChatActivity screen,String conversation){requestAttachment(screen,conversation,ChatActivity.LoomAttachmentKind.FILE);}
    @Override public void requestAttachment(ChatActivity screen,String conversation,ChatActivity.LoomAttachmentKind kind){
        if(!supportsAttachments(screen,conversation)||!fileAllowed||!foreground||pendingPickConversation!=null||kind==null||
                kind==ChatActivity.LoomAttachmentKind.PHOTO&&!supportsPhotos(screen,conversation))return;
        if(fileBusy){fileMessage(io.loom.next.session.core.R.string.loom_file_transferring);return;}
        if(kind==ChatActivity.LoomAttachmentKind.LOCATION){requestLocation(screen,conversation);return;}
        if(kind==ChatActivity.LoomAttachmentKind.MUSIC){requestMusicPicker(screen,conversation);return;}
        closeMusicPicker();pendingPickConversation=conversation;pendingPickKind=kind;
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(kind==ChatActivity.LoomAttachmentKind.PHOTO?"image/*":kind==ChatActivity.LoomAttachmentKind.VIDEO?"video/mp4":"*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try{activity.startActivityForResult(intent,FILE_PICK_REQUEST);}
        catch(Exception e){pendingPickConversation=null;pendingPickKind=ChatActivity.LoomAttachmentKind.FILE;fileMessage(io.loom.next.session.core.R.string.loom_file_selection_failed);}
    }
    private void selectedPhotoDocument(String conversation,Uri uri){
        if(uri==null||!"content".equals(uri.getScheme())||chat==null||!supportsPhotos(chat,conversation)||!fileAllowed){
            fileMessage(io.loom.next.session.core.R.string.loom_file_selection_failed);return;
        }
        clearFileSelection();
        selectedKind=ChatActivity.LoomAttachmentKind.PHOTO;selectedFileConversation=conversation;
        selectedPhotoRequest=java.util.UUID.randomUUID().toString();selectedFileName=activity.getString(io.loom.next.session.core.R.string.loom_photo_name);
        fileBusy=true;photoPreparing=true;
        chat.setLoomAttachmentDraft(conversation,new ChatActivity.LoomAttachmentDraft(selectedFileName,-1,true,
                activity.getString(io.loom.next.session.core.R.string.loom_photo_preparing),selectedKind,null));
        coordinator.preparePhoto(conversation,uri,selectedPhotoRequest);
    }
    @Override public void photoSelected(String conversation,String requestId,LoomMessengerCoordinator.AttachmentRow photo){
        if(!requestId.equals(selectedPhotoRequest)||!conversation.equals(selectedFileConversation))return;
        if(chat==null||!supportsPhotos(chat,conversation)||photo==null||photo.preview==null){
            clearFileSelection();
            if(chat!=null&&conversation.equals(chat.loomConversationId()))chat.setLoomAttachmentDraft(conversation,null);
            fileMessage(io.loom.next.session.core.R.string.loom_photo_preview_failed);return;
        }
        fileBusy=false;photoPreparing=false;selectedPhotoPreview=photo.preview;selectedFileName=photo.displayName;selectedFileSize=photo.sizeBytes;
        chat.setLoomAttachmentDraft(conversation,new ChatActivity.LoomAttachmentDraft(selectedFileName,selectedFileSize,false,"",selectedKind,selectedPhotoPreview));
    }
    @Override public void requestPhotoPreview(ChatActivity screen,String conversation,String messageId){
        if(!supportsPhotos(screen,conversation)||coordinator==null)return;
        if(messageId!=null&&messageId.startsWith("draft:")){downloadAttachment(screen,conversation,messageId);return;}
        coordinator.requestPhotoPreview(conversation,messageId);
    }
    private void selectedDocument(String conversation,Uri uri){
        if(uri==null||!"content".equals(uri.getScheme())){fileMessage(io.loom.next.session.core.R.string.loom_file_selection_failed);return;}
        clearFileSelection();
        if(chat!=null&&conversation.equals(chat.loomConversationId()))chat.setLoomAttachmentDraft(conversation,null);
        final long generation=fileSelectionGeneration;
        final CancellationSignal signal=new CancellationSignal();fileInfoSignal=signal;
        final java.util.concurrent.atomic.AtomicBoolean done=new java.util.concurrent.atomic.AtomicBoolean();
        final java.util.concurrent.ScheduledFuture<?> timeout=FILE_INFO_DEADLINES.schedule(()->{
            if(done.compareAndSet(false,true)){
                ui(()->{if(generation==fileSelectionGeneration)fileMessage(io.loom.next.session.core.R.string.loom_file_selection_failed);});
                try{signal.cancel();}catch(RuntimeException ignored){}
            }
        },10,java.util.concurrent.TimeUnit.SECONDS);
        try{FILE_INFO.execute(()->{
            String name="file";long size=-1;int error=0;
            try(Cursor c=activity.getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null,signal)){
                if(c!=null&&c.moveToFirst()){
                    int n=c.getColumnIndex(OpenableColumns.DISPLAY_NAME),l=c.getColumnIndex(OpenableColumns.SIZE);
                    if(n>=0&&!c.isNull(n))name=c.getString(n);
                    if(l>=0&&!c.isNull(l))size=c.getLong(l);
                }
                name=VerifiedFileAttachment.sanitizeName(name);
                if(size>MediaCipher.MAX_CLEAR_BYTES||size==0)error=io.loom.next.session.core.R.string.loom_file_size_limit;
            }catch(Exception e){error=io.loom.next.session.core.R.string.loom_file_selection_failed;}
            if(!done.compareAndSet(false,true))return;
            timeout.cancel(false);
            final String safeName=name;final long reported=size<0?-1:size;final int failure=error;
            ui(()->{
                if(generation!=fileSelectionGeneration)return;
                fileInfoSignal=null;
                if(chat==null||!supportsAttachments(chat,conversation)||!fileAllowed)return;
                if(failure!=0){fileMessage(failure);return;}
                selectedFile=uri;selectedFileConversation=conversation;selectedFileName=safeName;selectedFileSize=reported;
                chat.setLoomAttachmentDraft(conversation,new ChatActivity.LoomAttachmentDraft(safeName,reported,false,reported<0?activity.getString(io.loom.next.session.core.R.string.loom_file_size_unknown):""));
            });
        });}catch(java.util.concurrent.RejectedExecutionException e){done.set(true);timeout.cancel(false);fileInfoSignal=null;fileMessage(io.loom.next.session.core.R.string.loom_file_selection_failed);}
    }
    @Override public void clearAttachment(ChatActivity screen,String conversation){
        if(screen!=chat||fileBusy||!conversation.equals(screen.loomConversationId()))return;
        clearFileSelection();screen.setLoomAttachmentDraft(conversation,null);
    }
    @Override public void sendAttachment(ChatActivity screen,String conversation,String caption){
        boolean photo=selectedKind==ChatActivity.LoomAttachmentKind.PHOTO,video=selectedKind==ChatActivity.LoomAttachmentKind.VIDEO;
        if(!supportsAttachments(screen,conversation)||!foreground||!fileAllowed||fileBusy||!conversation.equals(selectedFileConversation)||
                (selectedKind==ChatActivity.LoomAttachmentKind.MUSIC&&selectedMusicInfo==null)||
                (photo?(selectedPhotoRequest==null||selectedPhotoPreview==null):video?(selectedVideoRequest==null||selectedVideoInfo==null||!selectedVideoInfo.hasMetadata()):selectedFile==null)){
            if(screen==chat)screen.finishLoomAttachmentSend(conversation,false,activity.getString(io.loom.next.session.core.R.string.loom_file_unavailable));return;
        }
        if(video&&(caption==null||caption.isEmpty()))caption=selectedVideoCaption;
        if(caption!=null&&caption.length()>4096){
            screen.finishLoomAttachmentSend(conversation,false,activity.getString(io.loom.next.session.core.R.string.loom_file_caption_limit));return;
        }
        fileBusy=true;
        screen.setLoomAttachmentDraft(conversation,new ChatActivity.LoomAttachmentDraft(selectedFileName,selectedFileSize,true,activity.getString(io.loom.next.session.core.R.string.loom_file_transferring),selectedKind,selectedPhotoPreview,selectedMusicInfo,selectedVideoInfo));
        if(photo)coordinator.sendPreparedPhoto(conversation,selectedPhotoRequest,caption);else if(video){closeVideoViewer();coordinator.sendPreparedVideo(conversation,selectedVideoRequest,caption);}else if(selectedKind==ChatActivity.LoomAttachmentKind.MUSIC)coordinator.sendMusicAttachment(conversation,selectedFile,selectedFileName,selectedFileSize,caption,(int)selectedMusicInfo.durationMillis);else coordinator.sendAttachment(conversation,selectedFile,selectedFileName,selectedFileSize,caption);
    }
    @Override public void fileDraftFinished(String conversation,boolean accepted,boolean clearSelection,CharSequence error){
        if(!conversation.equals(selectedFileConversation))return;
        fileBusy=false;
        if(clearSelection)clearFileSelection();
        if(chat!=null&&conversation.equals(chat.loomConversationId())){
            chat.finishLoomAttachmentSend(conversation,accepted,error);
            if(clearSelection&&!accepted)chat.setLoomAttachmentDraft(conversation,null);
            if(!accepted&&selectedFile!=null)chat.setLoomAttachmentDraft(conversation,new ChatActivity.LoomAttachmentDraft(selectedFileName,selectedFileSize,false,error,selectedKind,selectedPhotoPreview,selectedMusicInfo,selectedVideoInfo));
        }else if(!accepted)clearFileSelection();
    }


    @Override public boolean supportsCalls(ChatActivity screen,String id){
        return calls!=null&&foreground&&directCallAllowed&&screen==chat&&richAllowedFor(id);
    }
    @Override public void requestCall(ChatActivity screen,String id){
        if(!supportsCalls(screen,id)||pendingIceToken!=0)return;
        voiceDraft.cancelAndThen(()->{if(!supportsCalls(screen,id))return;if(coordinator!=null)coordinator.stopVoicePlayback();
            calls.foreground();if(calls.approved()&&!callNeedsReview)calls.startOutgoing(id,false);
            else {pendingCallConversation=id;pendingIceToken=calls.inspectIce();}
        });
    }
    @Override public void iceReview(long token,LoomCallFacade.IceReview review,LoomCallFacade.Failure failure){
        if(destroyed||!foreground||calls==null||token!=pendingIceToken)return;
        if(review==null){pendingIceToken=0;pendingCallConversation=null;showCallNotice(failure);return;}
        if(!review.authority.equals(node.authority)||!review.nodeId.equals(node.nodeId)){calls.cancelIce(token);pendingIceToken=0;pendingCallConversation=null;showCallNotice(LoomCallFacade.Failure.AUTHORIZATION);return;}
        StringBuilder message=new StringBuilder(activity.getString(io.loom.next.session.core.R.string.loom_call_network_explanation)).append("\n\n").append(review.authority).append("\n");
        if(review.urls.isEmpty())message.append(activity.getString(io.loom.next.session.core.R.string.loom_call_no_ice));
        else for(String url:review.urls)message.append("\n").append(url);
        final boolean[] submitted={false};
        org.telegram.ui.ActionBar.AlertDialog.Builder builder=new org.telegram.ui.ActionBar.AlertDialog.Builder(activity);
        builder.setTitle(activity.getString(io.loom.next.session.core.R.string.loom_call_network_review));builder.setMessage(message);
        builder.setNegativeButton(activity.getString(org.telegram.messenger.R.string.Cancel),null);
        builder.setPositiveButton(activity.getString(io.loom.next.session.core.R.string.loom_call_network_approve),(d,w)->{
            if(calls==null||!foreground||pendingIceToken!=token)return;
            submitted[0]=true;calls.approveIce(token,review.urls);
        });
        org.telegram.ui.ActionBar.AlertDialog dialog=builder.create();callNetworkDialog=dialog;
        dialog.setOnDismissListener(d->{if(callNetworkDialog==dialog)callNetworkDialog=null;if(!submitted[0]&&calls!=null&&pendingIceToken==token){calls.cancelIce(token);pendingIceToken=0;pendingCallConversation=null;}});
        dialog.show();if(!dialog.isShowing()&&callNetworkDialog==dialog){callNetworkDialog=null;calls.cancelIce(token);pendingIceToken=0;pendingCallConversation=null;}
    }
    @Override public void iceApproval(long token,boolean accepted,LoomCallFacade.Failure failure){
        if(destroyed||calls==null||token!=pendingIceToken)return;
        String id=pendingCallConversation;pendingIceToken=0;pendingCallConversation=null;
        if(!accepted){showCallNotice(failure);return;}
        callNeedsReview=false;if(settings!=null)settings.refreshLoomSettings();
        if(foreground&&chat!=null&&id!=null&&supportsCalls(chat,id))calls.startOutgoing(id,false);
    }
    private CharSequence callFailureLabel(LoomCallFacade.Failure failure){
        int res;
        switch(failure){
            case NONE:return "";
            case UNTRUSTED_PEER:res=io.loom.next.session.core.R.string.loom_call_untrusted;break;
            case MULTIPLE_DEVICES:res=io.loom.next.session.core.R.string.loom_call_multiple_devices;break;
            case ICE_NOT_APPROVED:res=io.loom.next.session.core.R.string.loom_call_ice_changed;break;
            case UNSUPPORTED_VIDEO:res=io.loom.next.session.core.R.string.loom_call_video_unavailable;break;
            case TIMEOUT:res=io.loom.next.session.core.R.string.loom_call_timeout;break;
            case MEDIA_PERMISSION:res=io.loom.next.session.core.R.string.loom_voice_permission_denied;break;
            case CLEANUP_INCOMPLETE:res=io.loom.next.session.core.R.string.loom_call_cleanup;break;
            case DECLINED:res=io.loom.next.session.core.R.string.loom_call_declined;break;
            case BUSY:res=io.loom.next.session.core.R.string.loom_call_busy;break;
            case REMOTE_ENDED:res=io.loom.next.session.core.R.string.loom_call_remote_ended;break;
            default:res=io.loom.next.session.core.R.string.loom_call_failed;break;
        }
        return activity.getString(res);
    }
    private void showCallNotice(LoomCallFacade.Failure failure){
        if(failure==LoomCallFacade.Failure.ICE_NOT_APPROVED)callNeedsReview=true;
        CharSequence label=callFailureLabel(failure);
        if(!destroyed&&foreground&&label.length()>0)android.widget.Toast.makeText(activity,label,android.widget.Toast.LENGTH_LONG).show();
    }
    @Override public void callUnavailable(LoomCallFacade.Failure failure){showCallNotice(failure);}
    @Override public void callSnapshot(LoomCallFacade.Snapshot snap){
        if(destroyed||!foreground||calls==null||snap==null)return;
        if(snap.failure==LoomCallFacade.Failure.ICE_NOT_APPROVED)callNeedsReview=true;
        VoIPFragment active=VoIPFragment.getLoomInstance();
        if(snap.phase==LoomCallFacade.Phase.IDLE){if(active!=null)VoIPFragment.dismissLoom();return;}
        if(snap.generation<=0||snap.peerAddress==null||snap.peerAddress.isEmpty()||snap.conversationId==null){showCallNotice(snap.failure);return;}
        if(coordinator==null||!coordinator.localRichAddress(snap.peerAddress)){if(snap.phase!=LoomCallFacade.Phase.ENDED&&snap.phase!=LoomCallFacade.Phase.FAILED)calls.end(snap.generation);return;}
        if(active!=null&&active.getLoomCallSnapshot()!=null&&active.getLoomCallSnapshot().generation!=snap.generation){VoIPFragment.dismissLoom();active=null;}
        // Actual backend state only. Starting/answering never implies connected,
        // media consent or verified DTLS. No speaker/video controls in audio slice.
        VoIPFragment.LoomCallSnapshot projected=new VoIPFragment.LoomCallSnapshot(snap.generation,snap.conversationId,snap.peerAddress,snap.displayName,snap.incoming,snap.video,VoIPFragment.LoomCallPhase.valueOf(snap.phase.name()),snap.microphone,snap.camera,snap.playout,snap.microphoneAvailable,snap.cameraAvailable,snap.playoutAvailable,false,false,snap.verificationDigits,snap.verificationEmoji,snap.connectedAtMillis,callFailureLabel(snap.failure));
        if(active==null){voiceDraft.cancelCurrent();if(coordinator!=null)coordinator.stopVoicePlayback();active=VoIPFragment.showLoom(activity,projected,this);if(active==null&&snap.phase!=LoomCallFacade.Phase.ENDED&&snap.phase!=LoomCallFacade.Phase.FAILED)calls.end(snap.generation);}
        else active.updateLoomCall(projected);
    }
    private boolean exactCall(long generation){
        LoomCallFacade.Snapshot s=calls==null?null:calls.snapshot();return s!=null&&s.generation==generation&&foreground&&!destroyed;
    }
    private void finishCallAction(long generation){VoIPFragment active=VoIPFragment.getLoomInstance();if(active!=null)active.finishLoomAction(generation);}
    @Override public void answer(long generation){if(exactCall(generation))calls.accept(generation);}
    @Override public void decline(long generation){if(exactCall(generation))calls.reject(generation);}
    @Override public void end(long generation){if(exactCall(generation))calls.end(generation);}
    @Override public void setMicrophone(long generation,boolean enabled){
        if(!exactCall(generation)){finishCallAction(generation);return;}
        if(enabled&&activity.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
            awaitingCallMicGeneration=generation;finishCallAction(generation);
            // Do not keep microphone or playout active during OS permission UI.
            calls.setMicrophone(generation,false);calls.setPlayout(generation,false);
            activity.requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO},CALL_MICROPHONE_PERMISSION_REQUEST);return;
        }
        calls.setMicrophone(generation,enabled);
    }
    @Override public void setCamera(long generation,boolean enabled){if(exactCall(generation)&&!enabled)calls.setCamera(generation,false);else finishCallAction(generation);}
    @Override public void setPlayout(long generation,boolean enabled){if(exactCall(generation))calls.setPlayout(generation,enabled);else finishCallAction(generation);}
    @Override public void setSpeaker(long generation,boolean enabled){finishCallAction(generation);}
    @Override public void closed(long generation){
        LoomCallFacade.Snapshot snap=calls==null?null:calls.snapshot();
        if(snap!=null&&snap.generation==generation&&snap.phase!=LoomCallFacade.Phase.ENDED&&snap.phase!=LoomCallFacade.Phase.FAILED&&snap.phase!=LoomCallFacade.Phase.IDLE&&snap.phase!=LoomCallFacade.Phase.ENDING)calls.end(generation);
    }
    private void pauseCallCapability(){
        if(callNetworkDialog!=null){callNetworkDialog.dismiss();callNetworkDialog=null;}
        pendingIceToken=0;pendingCallConversation=null;
        if(calls!=null){calls.stopAndDrain();if(VoIPFragment.getLoomInstance()!=null)VoIPFragment.dismissLoom();}
    }
    private void closeCallCapability(){
        pauseCallCapability();if(calls!=null){calls.close();calls=null;}callNeedsReview=false;awaitingCallMicGeneration=0;
    }
    @Override public void beforeEnrollmentChange(Runnable ready){
        clearLocation(true);
        closeVideoViewer();if(undrainedVideoPlayer!=null){fileMessage(io.loom.next.session.core.R.string.loom_file_failed);return;}if(selectedVideoRequest!=null)clearFileSelection();
        voiceDraft.cancelAndThen(()->{
            LoomCallFacade facade=calls;
            if(facade==null){ready.run();return;}
            facade.stopAndDrain().whenComplete((unused,error)->activity.runOnUiThread(()->{
                if(destroyed||calls!=facade)return;
                if(error!=null){showCallNotice(LoomCallFacade.Failure.CLEANUP_INCOMPLETE);return;}
                if(VoIPFragment.getLoomInstance()!=null)VoIPFragment.dismissLoom();
                ready.run();
            }));
        });
    }
    private static boolean isGroup(String id){return id!=null&&id.startsWith("mls:");}
    private String groupTitle(String id){
        LoomGroupFacade.Row row=groupRows.get(id);
        if(row!=null&&row.title!=null&&!row.title.isEmpty())return row.title;
        String created=confirmedCreatedTitles.get(id);
        return created==null?activity.getString(io.loom.next.session.core.R.string.loom_group_encrypted):created;
    }
    private CharSequence groupStatus(LoomGroupFacade.Status status){
        switch(status){
            case READY:case CREATED:case SENT:case UPDATED:return "";
            case WAITING_WELCOME:return activity.getString(io.loom.next.session.core.R.string.loom_group_waiting);
            case CATCHING_UP:return activity.getString(io.loom.next.session.core.R.string.loom_group_syncing);
            case LOCAL_ONLY:return activity.getString(io.loom.next.session.core.R.string.loom_group_local_only);
            case INACTIVE:return activity.getString(io.loom.next.session.core.R.string.loom_group_inactive);
            case RETRY_PENDING:return activity.getString(io.loom.next.session.core.R.string.loom_group_pending);
            case VERIFY_DEVICE:return activity.getString(io.loom.next.session.core.R.string.loom_group_verify);
            case BUSY:return activity.getString(io.loom.next.session.core.R.string.loom_group_busy);
            case QUEUED:return text(R.string.loom_msg_queued);
            case FAILED:default:return activity.getString(io.loom.next.session.core.R.string.loom_group_failed);
        }
    }
    private CharSequence groupStatusLine(LoomGroupFacade.Row row){
        CharSequence status=groupStatus(row.status);
        if(status.length()==0&&row.unreadUncertain&&row.hasUnread)return activity.getString(io.loom.next.session.core.R.string.loom_group_unread);
        return status;
    }
    private void openGroupSelector(){
        if(groups==null||coordinator==null||groupSelector!=null||groupFinal!=null||chat!=null||contacts!=null||settings!=null)return;
        GroupCreateActivity next=GroupCreateActivity.forLoom(this);groupSelector=next;
        if(!layout.presentFragment(next,false,true,false,false)){groupSelector=null;throw new IllegalStateException("Upstream GroupCreateActivity rejected");}
    }
    @Override public void refreshContacts(GroupCreateActivity screen){if(screen==groupSelector&&coordinator!=null)coordinator.refreshContacts();}
    @Override public void inspectDevices(GroupCreateActivity screen,String address){if(screen==groupSelector&&groups!=null&&coordinator!=null&&coordinator.localRichAddress(address)){pendingGroupDeviceToken=null;groups.inspectDevices(address);}}
    @Override public void confirmDevice(GroupCreateActivity screen,String token){
        if(screen==groupSelector&&groups!=null&&pendingGroupDeviceToken==null){pendingGroupDeviceToken=token;groups.confirmDevice(token);}
    }
    @Override public void openFinal(GroupCreateActivity screen,GroupCreateActivity.Selection selection){
        if(screen!=groupSelector||groups==null||groupFinal!=null||selection==null||!selection.solo()&&(coordinator==null||!coordinator.localRichAddress(selection.address)))return;
        if(addingMemberGroup!=null){confirmGroupMemberAdd(screen,selection);return;}
        GroupCreateFinalActivity next=GroupCreateFinalActivity.forLoom(selection,this);groupFinal=next;pendingGroupTitle=null;pendingGroupId=null;
        if(!layout.presentFragment(next,false,true,false,false)){groupFinal=null;throw new IllegalStateException("Upstream GroupCreateFinalActivity rejected");}
    }
    @Override public void closed(GroupCreateActivity screen){if(screen==groupSelector){groupSelector=null;pendingGroupDeviceToken=null;addingMemberGroup=null;pendingGroupMemberAdd=false;if(groupAddConfirmation!=null){groupAddConfirmation.dismiss();groupAddConfirmation=null;}if(coordinator!=null&&contacts==null)coordinator.closeContacts();}}
    @Override public void create(GroupCreateFinalActivity screen,String title,String confirmedTokenOrNull){
        if(screen==groupFinal&&groups!=null&&pendingGroupTitle==null){pendingGroupTitle=title;groups.create(title,confirmedTokenOrNull);}
    }
    @Override public void closed(GroupCreateFinalActivity screen){if(screen==groupFinal){groupFinal=null;pendingGroupTitle=null;pendingGroupId=null;}}
    @Override public void catalogue(List<LoomGroupFacade.Row> rows,LoomGroupFacade.Status status){
        if(destroyed||groups==null||!foreground)return;
        groupRows.clear();for(LoomGroupFacade.Row row:rows)if(isGroup(row.id))groupRows.put(row.id,row);
        if(latestChats.isEmpty()&&!groupRows.isEmpty()&&listStatus.equals(text(R.string.loom_msg_empty_chats)))listStatus="";
        renderDialogRows();
        if(groupNeedsReopen&&chat!=null&&isGroup(chat.loomConversationId())&&groupRows.containsKey(chat.loomConversationId())){
            groupNeedsReopen=false;groups.open(chat.loomConversationId());
        }
        if(groupProfileNeedsReopen&&groupProfile!=null&&groupProfileId!=null&&groupRows.containsKey(groupProfileId)){groupProfileNeedsReopen=false;groups.openRoster(groupProfileId);}
    }
    @Override public void conversation(String id,List<LoomGroupFacade.Message> messages,boolean canSend,LoomGroupFacade.Status status){
        if(destroyed||groups==null||!foreground||chat==null||!id.equals(chat.loomConversationId())||!isGroup(id))return;
        fileAllowed=false;directCallAllowed=false;latestAttachments.clear();
        ArrayList<ChatActivity.LoomMessageRow> rows=new ArrayList<>();long incoming=0;
        for(LoomGroupFacade.Message m:messages){
            ChatActivity.LoomDeliveryState deliveryState=m.outgoing?ChatActivity.LoomDeliveryState.valueOf(m.delivery.name()):ChatActivity.LoomDeliveryState.NONE;
            CharSequence delivery=m.outgoing?delivery(LoomMessengerCoordinator.Status.valueOf(m.delivery.name())):"";
            String body=m.unsupported?activity.getString(io.loom.next.session.core.R.string.loom_group_unsupported):m.text;
            rows.add(ChatActivity.LoomMessageRow.forGroup(m.id,body,m.epochMillis,m.outgoing,delivery,deliveryState,m.sender,null,m.sequence));
            if(!m.outgoing)incoming=Math.max(incoming,m.sequence);
        }
        chat.showLoomGroupHeader(id,groupTitle(id),groups!=null);
        chat.showLoomMessages(id,groupTitle(id),rows,groupStatus(status),canSend);
        if(canSend&&incoming>groupReadSequence.getOrDefault(id,0L)){groupReadSequence.put(id,incoming);groups.markRead(id);}
    }
    @Override public void deviceChoices(String address,List<LoomGroupFacade.Device> choices,LoomGroupFacade.Status status){
        if(groupSelector==null||groups==null||destroyed||!foreground)return;
        ArrayList<GroupCreateActivity.Device> rows=new ArrayList<>();for(LoomGroupFacade.Device d:choices)try{
            rows.add(new GroupCreateActivity.Device(d.token,d.address,d.displayName,d.identityFingerprint,d.deviceFingerprint,d.alreadyConfirmed));
        }catch(IllegalArgumentException unsafe){}
        groupSelector.showLoomDevices(address,rows,groupStatus(status));
    }
    @Override public void action(LoomGroupFacade.Result result){
        if(groups==null||destroyed||!foreground)return;
        if(result.action==LoomGroupFacade.Action.DEVICE_CONFIRM&&pendingGroupDeviceToken!=null&&groupSelector!=null){
            String expected=pendingGroupDeviceToken;pendingGroupDeviceToken=null;
            groupSelector.finishLoomDeviceConfirmation(expected,result.status==LoomGroupFacade.Status.READY&&expected.equals(result.deviceToken),groupStatus(result.status));return;
        }
        if(result.action==LoomGroupFacade.Action.CREATE&&groupFinal!=null){
            if(result.status==LoomGroupFacade.Status.CREATED&&isGroup(result.group)){
                String title=pendingGroupTitle;confirmedCreatedTitles.put(result.group,title==null?groupTitle(result.group):title);
                GroupCreateFinalActivity completed=groupFinal;GroupCreateActivity selector=groupSelector;
                completed.finishLoomCreation(true,false,activity.getString(org.telegram.messenger.R.string.LoomGroupCreated));
                // Both completed wizard screens must close synchronously. An animated
                // removal leaves ActionBarLayout rejecting the next presentFragment call.
                layout.removeFragmentFromStack(completed,true);if(selector!=null)layout.removeFragmentFromStack(selector,true);
                groupFinal=null;groupSelector=null;pendingGroupTitle=null;pendingGroupId=null;
                openGroupChat(result.group,groupTitle(result.group));
            }else{
                boolean pending=result.status==LoomGroupFacade.Status.RETRY_PENDING;
                pendingGroupId=result.group;groupFinal.finishLoomCreation(false,pending,groupStatus(result.status));if(!pending)pendingGroupTitle=null;
            }
        }else if(result.action==LoomGroupFacade.Action.ADD_MEMBER&&pendingGroupMemberAdd&&addingMemberGroup!=null&&addingMemberGroup.equals(result.group)){
            if(result.status==LoomGroupFacade.Status.QUEUED||result.status==LoomGroupFacade.Status.UPDATED||result.status==LoomGroupFacade.Status.RETRY_PENDING){
                GroupCreateActivity selector=groupSelector;if(selector!=null)layout.removeFragmentFromStack(selector);groupSelector=null;addingMemberGroup=null;pendingGroupMemberAdd=false;
                if(groupProfileId!=null)groups.refreshRoster(groupProfileId);
            }else {pendingGroupMemberAdd=false;showGroupNotice(groupStatus(result.status));}
        }else if(result.action==LoomGroupFacade.Action.REMOVE_MEMBER||result.action==LoomGroupFacade.Action.PREPARE_REMOVE){
            if(result.status==LoomGroupFacade.Status.FAILED||result.status==LoomGroupFacade.Status.VERIFY_DEVICE||result.status==LoomGroupFacade.Status.BUSY)showGroupNotice(groupStatus(result.status));
            if(groupProfile!=null&&groupProfileId!=null&&(result.action==LoomGroupFacade.Action.REMOVE_MEMBER||result.status!=LoomGroupFacade.Status.READY))groups.refreshRoster(groupProfileId);
        }else if(result.action==LoomGroupFacade.Action.SEND&&chat!=null&&result.group!=null&&result.group.equals(chat.loomConversationId())){
            if(result.status==LoomGroupFacade.Status.QUEUED)chat.finishLoomSend(result.group,true,null);
            else if(result.operation==null&&result.status!=LoomGroupFacade.Status.SENT)chat.finishLoomSend(result.group,false,groupStatus(result.status));
        }else if(result.action==LoomGroupFacade.Action.READ&&result.status!=LoomGroupFacade.Status.READY&&result.group!=null)groupReadSequence.remove(result.group);
    }
    @Override public void clearGroupState(){
        groupRows.clear();groupReadSequence.clear();
        if(groupProfile!=null&&groupProfileId!=null){groupProfileNeedsReopen=true;groupProfile.showLoomGroup(emptyGroupProfile(groupProfileId));}
        if(groupAddConfirmation!=null){groupAddConfirmation.dismiss();groupAddConfirmation=null;}
        if(groupSelector!=null&&pendingGroupDeviceToken!=null){groupSelector.finishLoomDeviceConfirmation(pendingGroupDeviceToken,false,activity.getString(io.loom.next.session.core.R.string.loom_group_verify));pendingGroupDeviceToken=null;}
        if(groupFinal!=null&&groupFinal.isLoomCreatePending())groupFinal.finishLoomCreation(false,true,activity.getString(io.loom.next.session.core.R.string.loom_group_pending));
        if(chat!=null&&isGroup(chat.loomConversationId())){groupNeedsReopen=true;chat.showLoomMessages(chat.loomConversationId(),null,Collections.emptyList(),groupStatus(LoomGroupFacade.Status.CATCHING_UP),false);}
        renderDialogRows();
    }

    private String groupRole(LoomGroupFacade.Role role){
        int res;
        switch(role){
            case OWNER:res=io.loom.next.session.core.R.string.loom_group_role_owner;break;
            case ADMIN:res=io.loom.next.session.core.R.string.loom_group_role_admin;break;
            case MEMBER:res=io.loom.next.session.core.R.string.loom_group_role_member;break;
            default:res=io.loom.next.session.core.R.string.loom_group_role_unknown;break;
        }
        return activity.getString(res);
    }
    private ProfileActivity.LoomGroupProfile emptyGroupProfile(String id){
        return new ProfileActivity.LoomGroupProfile(id,groupTitle(id),0,0,groupRole(LoomGroupFacade.Role.NONE),false,false,groupStatus(LoomGroupFacade.Status.CATCHING_UP).toString(),"",Collections.emptyList());
    }
    private void openGroupProfile(String id){
        if(groups==null||groupProfile!=null)return;
        ProfileActivity next=ProfileActivity.forLoomGroup(emptyGroupProfile(id),this);
        groupProfile=next;groupProfileId=id;groupProfileNeedsReopen=false;
        if(!layout.presentFragment(next,false,true,false,false)){groupProfile=null;groupProfileId=null;throw new IllegalStateException("Upstream MLS profile rejected");}
        groups.openRoster(id);
    }
    @Override public void refresh(ProfileActivity screen,String id){
        if(screen==groupProfile&&groups!=null&&!groupProfileNeedsReopen&&id.equals(groupProfileId)&&groupRows.containsKey(id))groups.refreshRoster(id);
    }
    @Override public void addMember(ProfileActivity screen,String id){
        if(screen!=groupProfile||groups==null||groupProfileNeedsReopen||groupSelector!=null||!id.equals(groupProfileId))return;
        addingMemberGroup=id;pendingGroupMemberAdd=false;
        GroupCreateActivity next=GroupCreateActivity.forLoomAddMember(this);groupSelector=next;
        if(!layout.presentFragment(next,false,true,false,false)){groupSelector=null;addingMemberGroup=null;throw new IllegalStateException("Upstream add-member selector rejected");}
    }
    private void confirmGroupMemberAdd(GroupCreateActivity screen,GroupCreateActivity.Selection selection){
        String id=addingMemberGroup;
        if(groups==null||groupProfile==null||id==null||!id.equals(groupProfileId)||selection==null||selection.solo()||pendingGroupMemberAdd||groupAddConfirmation!=null)return;
        org.telegram.ui.ActionBar.AlertDialog.Builder builder=new org.telegram.ui.ActionBar.AlertDialog.Builder(activity);
        builder.setTitle(activity.getString(io.loom.next.session.core.R.string.loom_group_add_confirm));
        builder.setMessage(selection.displayName+"\n"+selection.address+"\n\n"+selection.deviceFingerprint);
        builder.setNegativeButton(activity.getString(org.telegram.messenger.R.string.Cancel),null);
        builder.setPositiveButton(activity.getString(io.loom.next.session.core.R.string.loom_group_add_confirm),(dialog,which)->{
            if(groups==null||groupSelector!=screen||!id.equals(addingMemberGroup)||!id.equals(groupProfileId)||pendingGroupMemberAdd)return;
            pendingGroupMemberAdd=true;groups.addMember(id,selection.token);
        });
        org.telegram.ui.ActionBar.AlertDialog confirmation=builder.create();groupAddConfirmation=confirmation;
        confirmation.setOnDismissListener(dialog->{if(groupAddConfirmation==confirmation)groupAddConfirmation=null;});confirmation.show();
        if(!confirmation.isShowing()&&groupAddConfirmation==confirmation)groupAddConfirmation=null;
    }
    @Override public void prepareRemoval(ProfileActivity screen,String id,String memberToken){
        if(screen==groupProfile&&groups!=null&&id.equals(groupProfileId)&&!groupProfileNeedsReopen)groups.prepareRemoval(id,memberToken);
    }
    @Override public void confirmRemoval(ProfileActivity screen,String id,String confirmationToken){
        if(screen==groupProfile&&groups!=null&&id.equals(groupProfileId)&&!groupProfileNeedsReopen)groups.confirmRemoval(id,confirmationToken);
    }
    @Override public void retryMembership(ProfileActivity screen,String id){
        if(screen==groupProfile&&groups!=null&&id.equals(groupProfileId)&&!groupProfileNeedsReopen)groups.retry(id);
    }
    @Override public void closed(ProfileActivity screen,String id){
        if(screen==groupProfile){groupProfile=null;groupProfileId=null;groupProfileNeedsReopen=false;addingMemberGroup=null;pendingGroupMemberAdd=false;
            if(groupAddConfirmation!=null){groupAddConfirmation.dismiss();groupAddConfirmation=null;}if(groups!=null)groups.closeRoster();}
    }
    private ProfileActivity.LoomGroupMember projectGroupMember(LoomGroupFacade.Member member){
        return new ProfileActivity.LoomGroupMember(member.id,member.token,member.address,member.identityFingerprint,member.deviceFingerprint,member.mlsFingerprint,groupRole(member.role),member.currentDevice,member.identityKnown,member.canRemove);
    }
    @Override public void roster(LoomGroupFacade.Roster roster){
        if(groupProfile==null||groupProfileId==null||!groupProfileId.equals(roster.group)||destroyed||!foreground)return;
        ArrayList<ProfileActivity.LoomGroupMember> rows=new ArrayList<>();for(LoomGroupFacade.Member member:roster.members)rows.add(projectGroupMember(member));
        String pending="";
        if(roster.pending!=null){
            pending=activity.getString(roster.pending.stage==LoomGroupFacade.PendingStage.STAGED?io.loom.next.session.core.R.string.loom_group_membership_staged:io.loom.next.session.core.R.string.loom_group_membership_echo);
            if(roster.pending.address!=null)pending+="\n"+roster.pending.address;
            if(roster.pending.mlsFingerprint!=null)pending+="\n"+roster.pending.mlsFingerprint;
        }
        String title=roster.title==null||roster.title.isEmpty()?groupTitle(roster.group):roster.title;
        groupProfile.showLoomGroup(new ProfileActivity.LoomGroupProfile(roster.group,title,roster.epoch,roster.revision,groupRole(roster.selfRole),roster.active,roster.canAdd,groupStatus(roster.status).toString(),pending,rows));
    }
    @Override public void removalConfirmation(LoomGroupFacade.RemovalConfirmation confirmation){
        if(groupProfile==null||groupProfileId==null||!groupProfileId.equals(confirmation.group)||destroyed||!foreground||groups==null)return;
        if(!groupProfile.confirmLoomGroupRemoval(confirmation.group,confirmation.epoch,confirmation.revision,confirmation.token,projectGroupMember(confirmation.member)))groups.refreshRoster(confirmation.group);
    }
    private void showGroupNotice(CharSequence status){
        if(destroyed||!foreground||status==null||status.length()==0)return;
        new org.telegram.ui.ActionBar.AlertDialog.Builder(activity).setMessage(status).setPositiveButton(activity.getString(org.telegram.messenger.R.string.OK),null).show();
    }
    private void openGroupChat(String id,CharSequence title){
        if(groups==null||!isGroup(id)||dialogs==null)return;
        if(chat!=null&&id.equals(chat.loomConversationId())){groups.open(id);return;}
        voiceDraft.cancelCurrent();if(coordinator!=null){coordinator.stopVoicePlayback();coordinator.refreshChats();}clearFileSelection();latestAttachments.clear();fileAllowed=false;
        ChatActivity next=ChatActivity.forLoom(id,title,this);chat=next;
        if(!layout.presentFragment(next,false,true,false,false)){chat=null;throw new IllegalStateException("Upstream group ChatActivity rejected");}
        groups.open(id);
        LoomGroupFacade.Row row=groupRows.get(id);
        if(row!=null&&row.status==LoomGroupFacade.Status.RETRY_PENDING)new AlertDialog.Builder(activity)
            .setMessage(groupStatus(row.status)).setPositiveButton(io.loom.next.session.core.R.string.loom_group_retry,(d,w)->{if(groups!=null&&chat==next)groups.retry(id);})
            .setNegativeButton(android.R.string.cancel,null).show();
    }
    @Override public void downloadAttachment(ChatActivity screen,String conversation,String messageId){
        if(screen!=chat||coordinator==null||!conversation.equals(screen.loomConversationId())||pendingExportMessage!=null)return;
        LoomMessengerCoordinator.AttachmentRow attachment=latestAttachments.get(messageId);
        if(attachment==null)return;
        if(messageId.startsWith("draft:")){
            if(attachment.state!=LoomMessengerCoordinator.AttachmentState.FAILED)return;
            CharSequence retry=activity.getString(io.loom.next.session.core.R.string.loom_file_retry);
            CharSequence discard=activity.getString(io.loom.next.session.core.R.string.loom_file_discard);
            boolean retryAllowed=fileAllowed;
            CharSequence[] actions=retryAllowed?new CharSequence[]{retry,discard}:new CharSequence[]{discard};
            new AlertDialog.Builder(activity).setTitle(attachment.displayName).setItems(actions,(d,w)->{
                if(chat!=screen||coordinator==null||!conversation.equals(screen.loomConversationId()))return;
                if(retryAllowed&&w==0){if(fileAllowed)coordinator.retryAttachment(conversation,messageId);else fileMessage(io.loom.next.session.core.R.string.loom_file_unavailable);return;}
                new AlertDialog.Builder(activity).setMessage(io.loom.next.session.core.R.string.loom_file_discard_confirm)
                    .setPositiveButton(io.loom.next.session.core.R.string.loom_file_discard,(confirm,which)->{
                        if(chat==screen&&coordinator!=null)coordinator.discardAttachment(conversation,messageId);
                    }).setNegativeButton(android.R.string.cancel,null).show();
            }).show();return;
        }
        if(attachment.state==LoomMessengerCoordinator.AttachmentState.TRANSFERRING||attachment.state==LoomMessengerCoordinator.AttachmentState.UNAVAILABLE)return;
        pendingExportConversation=conversation;pendingExportMessage=messageId;
        Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(attachment.kind==LoomMessengerCoordinator.AttachmentKind.VIDEO?"video/mp4":attachment.kind==LoomMessengerCoordinator.AttachmentKind.VOICE?"audio/mp4":attachment.kind==LoomMessengerCoordinator.AttachmentKind.PHOTO&&attachment.mime!=null?attachment.mime:"application/octet-stream").putExtra(Intent.EXTRA_TITLE,attachment.displayName).addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        try{activity.startActivityForResult(intent,FILE_EXPORT_REQUEST);}
        catch(Exception e){pendingExportConversation=null;pendingExportMessage=null;fileMessage(io.loom.next.session.core.R.string.loom_file_export_failed);}
    }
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
        boolean rich=richAllowedFor(id);fileAllowed=canSend&&rich&&coordinator!=null&&coordinator.attachmentsAllowed();directCallAllowed=canSend&&rich&&coordinator!=null;
        if(!fileAllowed)voiceDraft.cancel(id);
        List<ChatActivity.LoomMessageRow> rows=null;
        if(messages!=null){rows=new ArrayList<>();latestAttachments.clear();LoomMessengerCoordinator.LocationRow visibleLocation=null;for(LoomMessengerCoordinator.MessageRow m:messages){
            if(locationScreen!=null&&id.equals(locationConversation)&&m.id.equals(locationRowId))visibleLocation=m.location;
            ChatActivity.LoomAttachment attachment=null;ChatActivity.LoomAudioRow audio=null;
            if(!federatedTextOnly&&m.attachment!=null){
                latestAttachments.put(m.id,m.attachment);
                if(m.attachment.kind==LoomMessengerCoordinator.AttachmentKind.VOICE||m.attachment.kind==LoomMessengerCoordinator.AttachmentKind.MUSIC){
                    float[] peaks=new float[m.attachment.waveform.length];for(int i=0;i<peaks.length;i++)peaks[i]=(float)m.attachment.waveform[i];
                    boolean playable=!m.id.startsWith("draft:")&&canSend&&m.attachment.state!=LoomMessengerCoordinator.AttachmentState.UNAVAILABLE;
                    boolean music=m.attachment.kind==LoomMessengerCoordinator.AttachmentKind.MUSIC;
                    boolean current=id.equals(audioPlayingConversation)&&m.id.equals(audioPlayingId);
                    audio=new ChatActivity.LoomAudioRow(m.attachment.durationMillis,peaks,music,playable,current?audioPlayingState:ChatActivity.LoomAudioState.STOPPED,current?audioPlayingProgress:0,music?musicPresentation(m.attachment):null);
                    attachment=new ChatActivity.LoomAttachment(m.attachment.displayName,m.attachment.sizeBytes,ChatActivity.LoomAttachment.State.valueOf(m.attachment.state.name()),m.attachment.progressPercent,m.attachment.status,ChatActivity.LoomAttachmentKind.FILE,null);
                }else {
                    ChatActivity.LoomAttachmentKind kind=ChatActivity.LoomAttachmentKind.valueOf(m.attachment.kind.name());
                    // The coordinator's shared bitmap slot is media-kind specific.
                    // Preserve strict native DTO contracts: only PHOTO may use the
                    // generic preview; VIDEO carries an authenticated bounded cover
                    // solely in its nested video metadata. Never pass a stale bitmap.
                    Bitmap preview=ChatActivity.validLoomPhotoPreview(m.attachment.preview)?m.attachment.preview:null;
                    ChatActivity.LoomVideoInfo video=kind==ChatActivity.LoomAttachmentKind.VIDEO?
                            new ChatActivity.LoomVideoInfo(m.attachment.width,m.attachment.height,m.attachment.durationMillis,
                                    m.attachment.width>0&&m.attachment.height>0&&m.attachment.durationMillis>0?preview:null):null;
                    attachment=new ChatActivity.LoomAttachment(m.attachment.displayName,m.attachment.sizeBytes,
                            ChatActivity.LoomAttachment.State.valueOf(m.attachment.state.name()),m.attachment.progressPercent,m.attachment.status,
                            kind,kind==ChatActivity.LoomAttachmentKind.PHOTO?preview:null,video);
                }
            }
            ChatActivity.LoomReplyRow reply=federatedTextOnly||m.reply==null?null:new ChatActivity.LoomReplyRow(m.reply.targetId,m.reply.sender,m.reply.preview);
            ChatActivity.LoomDeliveryState deliveryState=m.outgoing?ChatActivity.LoomDeliveryState.valueOf(m.status.name()):ChatActivity.LoomDeliveryState.NONE;
            List<ChatActivity.LoomReactionRow> reactions=new ArrayList<>();for(LoomMessengerCoordinator.ReactionRow reaction:m.reactions)reactions.add(new ChatActivity.LoomReactionRow(reaction.emoji,reaction.count,reaction.mine));
            ChatActivity.LoomControlRow control=new ChatActivity.LoomControlRow(m.edited,m.deleted,rich&&m.canEdit,rich&&m.canDelete,rich&&m.canReact,federatedTextOnly?Collections.emptyList():reactions);
            rows.add(new ChatActivity.LoomMessageRow(m.id,m.text,m.epochMillis,m.outgoing,m.outgoing?delivery(m.status):"",attachment,rich&&m.canReply,reply,deliveryState,audio,!federatedTextOnly&&m.forwarded,rich&&m.canForward,control,locationPresentation(federatedTextOnly?null:m.location)));
        }if(locationScreen!=null&&locationRowId!=null&&id.equals(locationConversation)){if(visibleLocation==null||!visibleLocation.canOpenMaps)clearLocation(true);else{viewedLocation=visibleLocation;locationScreen.showLoomLocation(locationPresentation(visibleLocation),"");}}}
        CharSequence status=error!=null?error:loading?text(R.string.loom_msg_loading):messages!=null&&messages.isEmpty()?text(R.string.loom_msg_empty_messages):"";
        chat.showLoomMessages(id,title,rows,status,canSend);
    }
    @Override public void sendFinished(String id,boolean ok,CharSequence error){if(chat!=null&&id.equals(chat.loomConversationId()))chat.finishLoomSend(id,ok,error);}
    @Override public void clearSensitiveState(){
        clearPrivateNotices(true);noticeScreen=null;wallpaperScreen=null;
        clearLocation(true);
        if(forwardSelector!=null)forwardSelector.showLoomForwardTargets(Collections.emptyList(),"");
        closeVideoViewer();
        closeMusicPicker();musicArtwork.clear();audioPlayingId=null;audioPlayingConversation=null;awaitingMusicPermission=null;
        if(groups!=null)groups.pause();groupRows.clear();groupReadSequence.clear();confirmedCreatedTitles.clear();groupProfileNeedsReopen=false;
        voiceDraft.cancelCurrent();awaitingVoicePermission=null;
        clearFileSelection();pendingPickConversation=null;pendingExportConversation=null;pendingExportMessage=null;latestAttachments.clear();fileAllowed=false;richConversationId=null;directRichAllowed=false;federatedTextOnly=false;
        latestChats=Collections.emptyList();if(dialogs!=null)dialogs.showLoomDialogs(Collections.emptyList(),"");
        if(chat!=null)chat.showLoomMessages(chat.loomConversationId(),null,Collections.emptyList(),"",false);
    }
    @Override public void resume(){foreground=true;if(appLock!=null){appLock.foreground();if(appLocked())return;}if(calls!=null)calls.foreground();if(groups!=null){groupNeedsReopen=chat!=null&&isGroup(chat.loomConversationId());groupProfileNeedsReopen=groupProfile!=null;}layout.onResume();refreshPrivateNoticePolicy();openNoticeInbox();if(coordinator!=null){coordinator.start();if(forwardSelector!=null)coordinator.forwardTargets(forwardSourceConversation,forwardSourceRow);}if(deferredVideoConversation!=null){String conversation=deferredVideoConversation;Uri uri=deferredVideoUri;deferredVideoConversation=null;deferredVideoUri=null;selectedVideoDocument(conversation,uri);}if(groups!=null)groups.start();if(revealWhenResumed){revealWhenResumed=false;showRecoveryWords();}}
    @Override public void pause(){foreground=false;if(coordinator!=null)coordinator.setForegroundNotifications(false);if(appLock!=null){appLock.background();if(appLocked())return;}locationGeneration++;locationSource.cancel();currentFix=null;approvedMapPoint=null;if(locationScreen!=null&&locationRowId==null){if(locationSending)locationScreen.finishLoomLocationSend(false,activity.getString(io.loom.next.session.core.R.string.loom_location_stale));locationScreen.showLoomFix(null,false,false,activity.getString(io.loom.next.session.core.R.string.loom_location_stale));}locationSending=false;if(forwardSelector!=null)forwardSelector.showLoomForwardTargets(Collections.emptyList(),"");closeVideoViewer();if(selectedVideoRequest!=null&&(!fileBusy||videoPreparing)){String conversation=selectedFileConversation;clearFileSelection();if(chat!=null&&conversation!=null&&conversation.equals(chat.loomConversationId()))chat.setLoomAttachmentDraft(conversation,null);}closeMusicPicker();musicArtwork.clear();audioPlayingId=null;audioPlayingConversation=null;pauseCallCapability();voiceDraft.cancelCurrent();if(groups!=null)groups.pause();if(sensitiveDialog!=null)sensitiveDialog.dismiss();if(coordinator!=null)coordinator.pause();layout.onPause();}
    @Override public void destroy(){clearPrivateNotices(false);noticeScreen=null;wallpaperScreen=null;if(appLock!=null){appLock.background();appLock.close();}destroyed=true;foreground=false;clearLocation(false);locationSource.close();locationMain.removeCallbacksAndMessages(null);closeVideoViewer();closeMusicPicker();musicArtwork.clear();audioPlayingId=null;audioPlayingConversation=null;awaitingMusicPermission=null;closeCallCapability();if(groups!=null){groups.close();groups=null;}voiceDraft.close();awaitingVoicePermission=null;clearFileSelection();pendingPickConversation=null;pendingExportConversation=null;pendingExportMessage=null;latestAttachments.clear();awaitingRecoveryAuthentication=false;revealWhenResumed=false;if(sensitiveDialog!=null)sensitiveDialog.dismiss();if(coordinator!=null)coordinator.close();if(appLock==null)worker.shutdownNow();else worker.shutdown();wipeAllPasswords();layout.removeAllFragments();}
    @Override public boolean back(){if(appLocked())return true;VoIPFragment active=calls==null?null:VoIPFragment.getLoomInstance();if(active!=null&&calls!=null){VoIPFragment.LoomCallSnapshot snap=active.getLoomCallSnapshot();if(snap!=null){if(snap.phase==VoIPFragment.LoomCallPhase.INCOMING)calls.reject(snap.generation);else calls.end(snap.generation);return true;}}if(login!=null)return !login.onBackPressed(true);if(root.isLoomDrawerOpen()){root.closeLoomDrawer();return true;}if(layout.getFragmentStack().size()>1){layout.onBackPressed();return true;}return false;}
    @Override public void configurationChanged(Configuration c){AndroidUtilities.checkDisplaySize(activity,c);layout.requestLayout();}

}
