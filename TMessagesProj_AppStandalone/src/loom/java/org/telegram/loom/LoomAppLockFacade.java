/* SPDX-License-Identifier: GPL-3.0-only */
package org.telegram.loom;
import android.app.Activity;
import java.util.concurrent.CompletableFuture;
/** Neutral seam: default genuine APK has no lock backend. Only explicit internal
 * candidate source set packages the actual device-auth policy. */
public abstract class LoomAppLockFacade implements AutoCloseable {
    public enum Mode { ENABLE,DISABLE,UNLOCK }
    public enum Failure { NONE,NO_DEVICE_SECURITY,CANCELLED,EXPIRED,STORAGE,CLEANUP }
    public static final class Snapshot {
        public final boolean enabled,locked,authenticating,canAuthenticate,cleanupPending,deviceSecure;public final Failure failure;
        public Snapshot(boolean enabled,boolean locked,boolean authenticating,boolean canAuthenticate,boolean cleanupPending,boolean deviceSecure,Failure failure){this.enabled=enabled;this.locked=locked;this.authenticating=authenticating;this.canAuthenticate=canAuthenticate;this.cleanupPending=cleanupPending;this.deviceSecure=deviceSecure;this.failure=failure;}
    }
    public interface Port {
        void appLockState(Snapshot state);
        /** Must hide old UI synchronously and complete only after genuine media/worker cleanup. */
        CompletableFuture<Void> lockAndDrain();
        /** Verified OS auth and cleanup complete; create fresh direct-session views. */
        void appUnlocked();
    }
    public static LoomAppLockFacade openIfPackaged(Activity activity,Port port,boolean expected){if(!expected)return null;try{Class<?> type=Class.forName("org.telegram.loom.LoomAppLockBackend");return (LoomAppLockFacade)type.getConstructor(Activity.class,Port.class).newInstance(activity,port);}catch(ClassNotFoundException absent){throw new IllegalStateException("Required app lock backend absent",absent);}catch(ReflectiveOperationException|LinkageError failure){throw new IllegalStateException("Packaged app lock unavailable",failure);}}
    public abstract boolean enabled(); public abstract boolean locked();
    public abstract void start(); public abstract void foreground(); public abstract void background();
    public abstract void request(Mode mode); public abstract boolean activityResult(int requestCode,int resultCode);
    @Override public abstract void close();
}
