package org.telegram.messenger;

import org.telegram.loom.LoomNativeBridge;
import org.telegram.loom.LoomNativeHost;

/** Actual upstream ApplicationLoader with the explicit Loom runtime factory.
 * The guarded base skips all Telegram native/account/push/billing startup. */
public final class LoomApplicationLoader extends ApplicationLoader {
    @Override public void onCreate() {
        super.onCreate();
        LoomNativeBridge.install((activity,state)->new LoomNativeHost(activity));
    }
    @Override protected String onGetApplicationId(){return getPackageName();}
    @Override protected boolean isStandalone(){return true;}
}
