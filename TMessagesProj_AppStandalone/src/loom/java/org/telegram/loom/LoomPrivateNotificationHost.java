package org.telegram.loom;

import android.Manifest;import android.app.Activity;import android.app.PendingIntent;import android.content.Context;import android.content.Intent;import android.content.SharedPreferences;import android.content.pm.PackageManager;import android.net.Uri;import android.os.Build;import android.provider.Settings;
import io.loom.next.session.PrivateMessageNotifications;
import org.telegram.ui.LaunchActivity;
/** Main-thread private foreground notification preference and permission boundary.
 * No account ID, peer, message, conversation, URI or key enters notification/intents. */
final class LoomPrivateNotificationHost {
    static final int REQUEST=7408;
    static final String INBOX_ACTION="org.telegram.loom.PRIVATE_INBOX";
    private final Activity activity;private final SharedPreferences preferences;private final PrivateMessageNotifications manager;
    private final String randomTag=java.util.UUID.randomUUID().toString().replace("-","")+java.util.UUID.randomUUID().toString().replace("-","");
    private Object pendingBinding;private boolean forcedOff;
    LoomPrivateNotificationHost(Activity activity,int icon){this.activity=activity;preferences=activity.getSharedPreferences("loom_private_notification_opt_in_v1",Context.MODE_PRIVATE);PrivateMessageNotifications m=null;try{m=new PrivateMessageNotifications(activity,icon);m.clearOwnMessages();}catch(RuntimeException unavailable){}manager=m;}
    boolean supported(){return manager!=null;}
    boolean optedIn(){try{return !forcedOff&&preferences.getBoolean("enabled",false);}catch(RuntimeException invalid){return false;}}
    boolean ready(){return manager!=null&&manager.permissionReady();}
    boolean pending(){return pendingBinding!=null;}
    /** Explicit gesture from genuine notification settings only. */
    boolean setEnabled(boolean enabled,Object binding){if(!enabled){clear(false);forcedOff=true;return persist(false);}if(!supported()||binding==null||pending())return false;
        if(Build.VERSION.SDK_INT>=33&&activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){pendingBinding=binding;try{activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},REQUEST);return true;}catch(RuntimeException error){pendingBinding=null;return false;}}
        if(ready()&&persist(true)){forcedOff=false;return true;}return false;
    }
    private boolean persist(boolean value){try{return preferences.edit().putBoolean("enabled",value).commit();}catch(RuntimeException error){return false;}}
    boolean permissionResult(int request,String[] permissions,int[] results,Object authorizedBinding){if(request!=REQUEST)return false;Object expected=pendingBinding;pendingBinding=null;if(expected!=null&&expected==authorizedBinding&&permissions!=null&&permissions.length==1&&Manifest.permission.POST_NOTIFICATIONS.equals(permissions[0])&&results!=null&&results.length==1&&results[0]==PackageManager.PERMISSION_GRANTED&&ready()&&persist(true))forcedOff=false;return true;}
    void cancelPending(){pendingBinding=null;}
    void clear(boolean forgetOptIn){pendingBinding=null;if(manager!=null)manager.clearOwnMessages();if(forgetOptIn){forcedOff=true;persist(false);}}
    void post(){if(!optedIn()||!ready())return;try{Intent inbox=new Intent(activity,LaunchActivity.class).setAction(INBOX_ACTION).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);PendingIntent tap=PendingIntent.getActivity(activity,REQUEST,inbox,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);manager.show(randomTag,tap,true);}catch(RuntimeException unavailable){}}
    boolean inbox(Intent intent){if(intent==null||!INBOX_ACTION.equals(intent.getAction())||intent.getData()!=null||intent.getExtras()!=null)return false;if(manager!=null)manager.clearOwnMessages();return true;}
    void systemSettings(){try{Intent intent=Build.VERSION.SDK_INT>=26?new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,activity.getPackageName()):new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+activity.getPackageName()));activity.startActivity(intent);}catch(RuntimeException unavailable){}}
}
