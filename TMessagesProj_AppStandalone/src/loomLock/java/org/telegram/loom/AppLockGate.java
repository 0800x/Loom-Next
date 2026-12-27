/* SPDX-License-Identifier: GPL-3.0-only */
package org.telegram.loom;
/** Pure process-local authentication state. No PIN, credentials or Android UI.
 * A successful OS result cannot reveal anything until foreground, fresh and
 * cleanup complete. Persisting opt-in/disable is the caller's exact commit. */
final class AppLockGate {
    enum Mode { ENABLE, DISABLE, UNLOCK }
    enum Outcome { NONE, ENABLED, DISABLED, UNLOCKED }
    enum Failure { NONE, NO_DEVICE_SECURITY, CANCELLED, EXPIRED, STORAGE, CLEANUP }
    interface Persistence {boolean save(boolean enabled);}
    private static final long AUTH_LIMIT_MS=60000,RESULT_FRESH_MS=5000;
    private final Persistence persistence;private boolean enabled,locked,foreground,drained,cleanupFailed;
    private long lockGeneration,sequence,authToken,started,approved=-1;private Mode pending;private Failure failure=Failure.NONE;
    AppLockGate(boolean enabled,boolean processDrained,Persistence persistence){this.enabled=enabled;locked=enabled;drained=processDrained;lockGeneration=enabled?1:0;this.persistence=persistence;}
    boolean enabled(){return enabled;}boolean locked(){return locked;}boolean foreground(){return foreground;}boolean drained(){return drained;}boolean authenticating(){return pending!=null;}boolean hasApprovedResult(){return pending!=null&&approved!=-1;}long lockGeneration(){return lockGeneration;}long authToken(){return authToken;}Failure failure(){return failure;}
    /** True only when this transition first hides previously sensitive UI. */
    boolean background(){foreground=false;return enterLock();}
    boolean foreground(boolean secure,boolean deviceLocked){foreground=true;if(enabled&&(!secure||deviceLocked)){if(!secure){cancelInternal();failure=Failure.NO_DEVICE_SECURITY;}return enterLock();}return false;}
    private boolean enterLock(){if(!enabled||locked)return false;locked=true;drained=false;cleanupFailed=false;lockGeneration++;return true;}
    void drainFinished(long generation,boolean success){if(!locked||generation!=lockGeneration)return;drained=success;cleanupFailed=!success;if(!success){cancelInternal();failure=Failure.CLEANUP;}}
    /** Existing unfinished/failed process cleanup inherited by cold recreation. */
    void inheritedDrain(boolean complete,boolean failed){drained=complete;cleanupFailed=failed;if(failed)failure=Failure.CLEANUP;}
    boolean canAuthenticate(boolean secure){return foreground&&secure&&locked&&drained&&!cleanupFailed&&pending==null;}
    long begin(Mode mode,boolean secure,long now){expire(now);if(!foreground||!secure||pending!=null||cleanupFailed){if(!secure)failure=Failure.NO_DEVICE_SECURITY;return 0;}if(mode==Mode.ENABLE&&(enabled||locked)||mode==Mode.DISABLE&&(!enabled||locked)||mode==Mode.UNLOCK&&(!enabled||!locked||!drained))return 0;pending=mode;authToken=++sequence;started=now;approved=-1;failure=Failure.NONE;return authToken;}
    void osResult(long token,boolean success,boolean secure,long now){expire(now);if(pending==null||authToken!=token||approved!=-1)return;if(!success||!secure){cancelInternal();failure=secure?Failure.CANCELLED:Failure.NO_DEVICE_SECURITY;return;}approved=now;}
    void cancel(long token){if(pending!=null&&token==authToken){cancelInternal();failure=Failure.CANCELLED;}}
    private void cancelInternal(){pending=null;authToken=0;started=0;approved=-1;}
    void expire(long now){if(pending!=null&&(now<started||now-started>AUTH_LIMIT_MS||approved!=-1&&(now<approved||now-approved>RESULT_FRESH_MS))){cancelInternal();failure=Failure.EXPIRED;}}
    Outcome consume(boolean secure,boolean deviceLocked,long now){expire(now);if(pending==null||approved==-1||!foreground||deviceLocked)return Outcome.NONE;if(!secure){cancelInternal();failure=Failure.NO_DEVICE_SECURITY;return Outcome.NONE;}if(locked&&(!drained||cleanupFailed))return Outcome.NONE;Mode mode=pending;cancelInternal();
        if(mode==Mode.ENABLE){if(enabled||locked)return Outcome.NONE;if(!persistence.save(true)){failure=Failure.STORAGE;return Outcome.NONE;}enabled=true;failure=Failure.NONE;return Outcome.ENABLED;}
        if(mode==Mode.DISABLE){if(!enabled)return Outcome.NONE;if(!persistence.save(false)){failure=Failure.STORAGE;return Outcome.NONE;}enabled=false;locked=false;drained=true;failure=Failure.NONE;return Outcome.DISABLED;}
        if(!enabled||!locked)return Outcome.NONE;locked=false;failure=Failure.NONE;return Outcome.UNLOCKED;
    }
}
