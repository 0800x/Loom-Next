package org.telegram.loom;

import android.content.Intent;
import android.content.res.Configuration;
import android.os.Bundle;
import org.telegram.messenger.BuildConfig;
import org.telegram.ui.LaunchActivity;

/** Explicit backend seam for the genuine Telegram-derived launcher. The regular
 * upstream build remains unchanged; a Loom build may never fall back to MTProto. */
public final class LoomNativeBridge {
    public interface Factory { Host create(LaunchActivity activity, Bundle state); }
    public interface Host {
        void resume();
        void pause();
        void destroy();
        boolean back();
        default void inboxIntent(Intent intent) {}
        default void configurationChanged(Configuration c) {}
        default void activityResult(int requestCode,int resultCode,Intent data) {}
        default void permissionResult(int requestCode,String[] permissions,int[] grantResults) {}
    }
    private static volatile Factory factory;
    private LoomNativeBridge(){}
    public static synchronized void install(Factory value) {
        if (!BuildConfig.LOOM_NATIVE || value == null || factory != null)
            throw new IllegalStateException("Invalid Loom runtime installation");
        factory = value;
    }
    public static Host create(LaunchActivity activity, Bundle state) {
        Factory value = factory;
        if (!BuildConfig.LOOM_NATIVE || value == null)
            throw new IllegalStateException("Loom runtime not installed; Telegram fallback forbidden");
        Host host = value.create(activity,state);
        if (host == null) throw new IllegalStateException("Loom runtime failed");
        return host;
    }
}
