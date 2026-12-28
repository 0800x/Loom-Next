package io.loom.next.session;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import java.util.LinkedHashSet;

/** Android OS notification boundary. Only an opaque local digest and an
 * app-owned immutable inbox PendingIntent are accepted; no sender, content,
 * coordinate, URL, conversation ID or key crosses the OS notification API.
 * Explicit user opt-in and permission belong to the host. */
public final class PrivateMessageNotifications {
    private static final String CHANNEL="loom.encrypted.messages.v1";
    private final Context app;private final NotificationManager manager;private final int icon;
    private final LinkedHashSet<String> posted=new LinkedHashSet<>();
    public PrivateMessageNotifications(Context context,int appOwnedSmallIcon){
        app=context.getApplicationContext();manager=(NotificationManager)app.getSystemService(Context.NOTIFICATION_SERVICE);
        if(appOwnedSmallIcon==0||!app.getPackageName().equals(app.getResources().getResourcePackageName(appOwnedSmallIcon)))throw new IllegalArgumentException("App-owned notification icon required");
        icon=appOwnedSmallIcon;
    }
    public boolean permissionReady(){try{if(manager==null||!manager.areNotificationsEnabled()||(Build.VERSION.SDK_INT>=33&&app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED))return false;
        if(Build.VERSION.SDK_INT>=26){NotificationChannel channel=manager.getNotificationChannel(CHANNEL);if(channel!=null&&channel.getImportance()==NotificationManager.IMPORTANCE_NONE)return false;}return true;}catch(RuntimeException unavailable){return false;}}
    private Notification.Builder builder(){return Build.VERSION.SDK_INT>=26?new Notification.Builder(app,CHANNEL):new Notification.Builder(app);}
    private Notification generic(PendingIntent tap){
        CharSequence title=app.getApplicationInfo().loadLabel(app.getPackageManager());
        Notification.Builder b=builder().setSmallIcon(icon).setContentTitle(title).setContentText(app.getString(io.loom.next.session.core.R.string.loom_private_message_notification))
            .setCategory(Notification.CATEGORY_MESSAGE).setVisibility(Notification.VISIBILITY_PRIVATE).setLocalOnly(true).setOnlyAlertOnce(true).setAutoCancel(true);
        if(tap!=null)b.setContentIntent(tap);
        return b.build();
    }
    /** The caller already proved authoritative incoming policy and explicit
     * preference. The OS may still deny delivery; no success claim otherwise. */
    public synchronized boolean show(String opaqueDigest,PendingIntent inbox,boolean explicitOptIn){
        if(!explicitOptIn||!permissionReady()||opaqueDigest==null||!opaqueDigest.matches("[0-9a-f]{64}")||inbox==null||!app.getPackageName().equals(inbox.getCreatorPackage()))return false;
        if(Build.VERSION.SDK_INT>=31&&!inbox.isImmutable())return false;
        try{
            if(Build.VERSION.SDK_INT>=26){NotificationChannel channel=new NotificationChannel(CHANNEL,app.getString(io.loom.next.session.core.R.string.loom_private_message_channel),NotificationManager.IMPORTANCE_DEFAULT);channel.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);manager.createNotificationChannel(channel);}
            String tag="loom.notice."+opaqueDigest;
            Notification.Builder b=builder().setSmallIcon(icon).setContentTitle(app.getApplicationInfo().loadLabel(app.getPackageManager())).setContentText(app.getString(io.loom.next.session.core.R.string.loom_private_message_notification)).setPublicVersion(generic(null)).setCategory(Notification.CATEGORY_MESSAGE).setVisibility(Notification.VISIBILITY_PRIVATE).setLocalOnly(true).setOnlyAlertOnce(true).setAutoCancel(true).setContentIntent(inbox);
            while(posted.size()>=256){String old=posted.iterator().next();manager.cancel(old,1);posted.remove(old);}
            manager.notify(tag,1,b.build());posted.add(tag);return true;
        }catch(RuntimeException unavailable){return false;}
    }
    public synchronized void clearOwnMessages(){if(manager==null)return;for(String tag:posted){try{manager.cancel(tag,1);}catch(RuntimeException ignored){}}posted.clear();try{for(android.service.notification.StatusBarNotification n:manager.getActiveNotifications()){String tag=n.getTag();if(n.getId()==1&&tag!=null&&tag.matches("loom\\.notice\\.[0-9a-f]{64}"))manager.cancel(tag,1);}}catch(RuntimeException ignored){}}
}
