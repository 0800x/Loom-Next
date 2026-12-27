/* SPDX-License-Identifier: GPL-3.0-only */
package org.telegram.loom;
import android.app.Activity;import android.app.KeyguardManager;import android.content.Context;import android.content.Intent;import android.os.Build;import android.os.CancellationSignal;
/** Real system credential/BIOMETRIC_STRONG only. Never collects user PIN or
 * emulates a credential result. Unique request codes plus generation callbacks. */
final class SystemLockAuthenticator implements AutoCloseable {
    interface Result {void complete(long token,boolean success);}
    private final Activity activity;private final Result callback;private long active,mechanism;private int requestCode;private CancellationSignal cancellation;
    SystemLockAuthenticator(Activity activity,Result callback){this.activity=activity;this.callback=callback;}
    boolean secure(){KeyguardManager keyguard=keyguard();return keyguard!=null&&keyguard.isDeviceSecure();}
    boolean deviceLocked(){KeyguardManager keyguard=keyguard();return keyguard==null||keyguard.isDeviceLocked();}
    private KeyguardManager keyguard(){return (KeyguardManager)activity.getSystemService(Context.KEYGUARD_SERVICE);}
    void start(long token,CharSequence title,CharSequence detail){cancel();if(token<=0||token>4095||!secure()){callback.complete(token,false);return;}active=token;long attempt=++mechanism;
        if(Build.VERSION.SDK_INT>=30){try{if(Api30.available(activity)){CancellationSignal signal=new CancellationSignal();cancellation=signal;Api30.start(activity,signal,title,detail,success->finish(token,attempt,success));return;}}catch(RuntimeException failure){mechanism++;CancellationSignal old=cancellation;cancellation=null;if(old!=null)old.cancel();}}
        try{KeyguardManager keyguard=keyguard();Intent intent=keyguard==null?null:keyguard.createConfirmDeviceCredentialIntent(title,detail);if(intent==null){finish(token,mechanism,false);return;}requestCode=0x6000+(int)token;activity.startActivityForResult(intent,requestCode);}catch(RuntimeException failure){finish(token,mechanism,false);}
    }
    boolean activityResult(int request,int result){if(request<0x6001||request>0x6fff)return false;if(active!=0&&request==requestCode)finish(active,mechanism,result==Activity.RESULT_OK&&secure());return true;}
    private void finish(long token,long attempt,boolean success){if(active!=token||token==0||mechanism!=attempt)return;active=0;requestCode=0;cancellation=null;callback.complete(token,success&&secure());}
    void cancel(){mechanism++;active=0;requestCode=0;CancellationSignal old=cancellation;cancellation=null;if(old!=null)try{old.cancel();}catch(RuntimeException ignored){}}
    @Override public void close(){cancel();}
    private static final class Api30 {
        static int authenticators(){return android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG|android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL;}
        static boolean available(Activity activity){android.hardware.biometrics.BiometricManager manager=activity.getSystemService(android.hardware.biometrics.BiometricManager.class);return manager!=null&&manager.canAuthenticate(authenticators())==android.hardware.biometrics.BiometricManager.BIOMETRIC_SUCCESS;}
        static void start(Activity activity,CancellationSignal signal,CharSequence title,CharSequence detail,java.util.function.Consumer<Boolean> result){android.hardware.biometrics.BiometricPrompt prompt=new android.hardware.biometrics.BiometricPrompt.Builder(activity).setTitle(title).setSubtitle(detail).setAllowedAuthenticators(authenticators()).build();prompt.authenticate(signal,activity.getMainExecutor(),new android.hardware.biometrics.BiometricPrompt.AuthenticationCallback(){@Override public void onAuthenticationSucceeded(android.hardware.biometrics.BiometricPrompt.AuthenticationResult success){int type=success.getAuthenticationType();result.accept(type==android.hardware.biometrics.BiometricPrompt.AUTHENTICATION_RESULT_TYPE_BIOMETRIC||type==android.hardware.biometrics.BiometricPrompt.AUTHENTICATION_RESULT_TYPE_DEVICE_CREDENTIAL);}@Override public void onAuthenticationError(int code,CharSequence error){result.accept(false);}});}
    }
}
