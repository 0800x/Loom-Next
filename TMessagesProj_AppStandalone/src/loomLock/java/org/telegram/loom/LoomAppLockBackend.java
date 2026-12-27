/* SPDX-License-Identifier: GPL-3.0-only */
package org.telegram.loom;
import android.app.Activity;import android.content.Context;import android.content.SharedPreferences;import android.os.Handler;import android.os.Looper;import android.os.SystemClock;
import java.util.Map;import java.util.concurrent.CompletableFuture;
/** Internal candidate only. No custom PIN; application privacy gate, not a
 * replacement of existing AndroidKeyStore chat encryption. */
public final class LoomAppLockBackend extends LoomAppLockFacade {
    private static final String POLICY="loom_app_lock_policy_v1";
    /** A recreated Activity cannot bypass an unfinished/failed old process drain. */
    private static CompletableFuture<Void> processDrain=CompletableFuture.completedFuture(null);
    private static synchronized CompletableFuture<Void> currentDrain(){return processDrain;}
    private static synchronized CompletableFuture<Void> reserveDrain(){if(!processDrain.isDone()||processDrain.isCompletedExceptionally())return processDrain;processDrain=new CompletableFuture<>();return processDrain;}
    private final Activity activity;private final Port port;private final AppLockGate gate;private final SystemLockAuthenticator auth;private final Handler main=new Handler(Looper.getMainLooper());
    private boolean closed,started;private long autoPrompted;private final Runnable advanceTask=this::advance;
    public LoomAppLockBackend(Activity activity,Port port){this.activity=activity;this.port=java.util.Objects.requireNonNull(port);SharedPreferences prefs=activity.getSharedPreferences(POLICY,Context.MODE_PRIVATE);boolean enabled=readEnabled(prefs);CompletableFuture<Void> pending=currentDrain();gate=new AppLockGate(enabled,pending.isDone()&&!pending.isCompletedExceptionally(),value->{try{return prefs.edit().putInt("version",1).putBoolean("enabled",value).commit();}catch(RuntimeException failure){return false;}});if(enabled&&!pending.isDone()||enabled&&pending.isCompletedExceptionally()){gate.inheritedDrain(false,pending.isCompletedExceptionally());observeDrain(pending,gate.lockGeneration());}auth=new SystemLockAuthenticator(activity,this::authResult);}
    private static boolean readEnabled(SharedPreferences prefs){try{Map<String,?> all=prefs.getAll();if(all.isEmpty())return false;Object version=all.get("version"),enabled=all.get("enabled");if(all.size()!=2||!Integer.valueOf(1).equals(version)||!(enabled instanceof Boolean))return true;return (Boolean)enabled;}catch(RuntimeException failure){return true;}}
    private static void main(){if(Looper.myLooper()!=Looper.getMainLooper())throw new IllegalStateException("App lock requires main thread");}
    @Override public boolean enabled(){return gate.enabled();}@Override public boolean locked(){return gate.locked();}
    @Override public void start(){main();if(started||closed)return;started=true;publish();}
    @Override public void foreground(){main();if(closed)return;if(gate.foreground(auth.secure(),auth.deviceLocked()))beginDrain();advance();}
    @Override public void background(){main();if(closed)return;if(gate.background())beginDrain();publish();}
    private void beginDrain(){
        publish();long generation=gate.lockGeneration();CompletableFuture<Void> prior=currentDrain();CompletableFuture<Void> reserved=reserveDrain();
        if(reserved!=prior){try{CompletableFuture<Void> actual=port.lockAndDrain();if(actual==null)throw new IllegalStateException("Missing lock cleanup");actual.whenComplete((unused,error)->{if(error==null)reserved.complete(null);else reserved.completeExceptionally(new IllegalStateException("App lock cleanup incomplete"));});}catch(RuntimeException failure){reserved.completeExceptionally(new IllegalStateException("App lock cleanup incomplete"));}}
        observeDrain(reserved,generation);
    }
    private void observeDrain(CompletableFuture<Void> future,long generation){future.whenComplete((unused,error)->main.post(()->{if(closed)return;gate.drainFinished(generation,error==null);advance();}));}
    @Override public void request(Mode mode){main();if(closed||!started)return;long token=gate.begin(AppLockGate.Mode.valueOf(mode.name()),auth.secure(),SystemClock.elapsedRealtime());publish();if(token==0)return;
        auth.start(token,activity.getString(org.telegram.messenger.R.string.LoomDeviceAppLockSetting),activity.getString(org.telegram.messenger.R.string.LoomUnlockWithDevice));main.removeCallbacks(advanceTask);main.postDelayed(advanceTask,60001L);}
    private void authResult(long token,boolean success){main();if(closed)return;gate.osResult(token,success,auth.secure(),SystemClock.elapsedRealtime());advance();}
    private void advance(){if(closed)return;main.removeCallbacks(advanceTask);boolean wasLocked=gate.locked();AppLockGate.Outcome outcome=gate.consume(auth.secure(),auth.deviceLocked(),SystemClock.elapsedRealtime());if(!gate.authenticating())auth.cancel();publish();if(wasLocked&&!gate.locked()&&(outcome==AppLockGate.Outcome.UNLOCKED||outcome==AppLockGate.Outcome.DISABLED)){port.appUnlocked();return;}
        if(gate.authenticating()){main.postDelayed(advanceTask,gate.hasApprovedResult()?150L:1000L);return;}
        if(gate.canAuthenticate(auth.secure())&&autoPrompted!=gate.lockGeneration()){autoPrompted=gate.lockGeneration();request(Mode.UNLOCK);}
    }
    private void publish(){if(!started||closed)return;boolean secure=auth.secure();port.appLockState(new Snapshot(gate.enabled(),gate.locked(),gate.authenticating(),gate.canAuthenticate(secure),gate.locked()&&!gate.drained(),secure,Failure.valueOf(gate.failure().name())));}
    @Override public boolean activityResult(int requestCode,int resultCode){main();return auth.activityResult(requestCode,resultCode);}
    @Override public void close(){main();if(closed)return;closed=true;main.removeCallbacks(advanceTask);auth.close();}
}
