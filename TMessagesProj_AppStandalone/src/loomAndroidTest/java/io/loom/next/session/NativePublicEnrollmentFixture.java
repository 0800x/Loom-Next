package io.loom.next.session;

import android.content.Context;
import io.loom.next.identity.DiscoveryVerifier;

/** Instrumentation-only known public identity of the genuine disposable app enrollment.
 * No recovery display, no key export, no mode supported outside the exact test endpoint. */
public final class NativePublicEnrollmentFixture {
    public final String address,identityId,rootPublicKey,identityFingerprint,deviceId,deviceFingerprint;
    private NativePublicEnrollmentFixture(AccountEnrollment.DeviceContext local){
        address=local.session.address;identityId=local.session.identityId;rootPublicKey=local.identityPublicKey;
        identityFingerprint=local.identityFingerprint;deviceId=local.session.deviceId;deviceFingerprint=local.local.fingerprint;
    }
    public static NativePublicEnrollmentFixture read(Context context,DiscoveryVerifier.Verified n)throws Exception{
        if(!"https://127.0.0.1:17483".equals(n.endpoint))throw new SecurityException("Disposable fixture only");
        AccountEnrollment enrollment=new AccountEnrollment(new KeystoreVault(context),new AccountApi(n,n.nodeId));
        try(AccountEnrollment.DeviceContext local=enrollment.openDeviceContext()){return new NativePublicEnrollmentFixture(local);}
    }
}
