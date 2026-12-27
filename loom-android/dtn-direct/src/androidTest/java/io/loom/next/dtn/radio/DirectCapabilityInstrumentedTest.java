package io.loom.next.dtn.radio;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.net.wifi.WifiManager;
import android.location.LocationManager;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Actual Android platform feature/permission state. No group creation, discovery or permission grant. */
@RunWith(AndroidJUnit4.class)
public final class DirectCapabilityInstrumentedTest {
    @Test public void actualAndroidP2pCapabilityNoImplicitGroupCreation(){
        Context c=InstrumentationRegistry.getInstrumentation().getTargetContext();DirectCapability.Status status=DirectCapability.inspect(c);
        assertArrayEquals(Build.VERSION.SDK_INT>=33?new String[]{Manifest.permission.NEARBY_WIFI_DEVICES}:new String[]{Manifest.permission.ACCESS_FINE_LOCATION},DirectCapability.requiredRuntimePermissions());
        if(Build.VERSION.SDK_INT<29||!c.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)||c.getSystemService(Context.WIFI_P2P_SERVICE)==null)assertEquals(DirectCapability.Status.UNSUPPORTED,status);
        else if(c.checkSelfPermission(DirectCapability.requiredRuntimePermissions()[0])!=PackageManager.PERMISSION_GRANTED)assertEquals(DirectCapability.Status.PERMISSION_REQUIRED,status);
        else if(Build.VERSION.SDK_INT<33&&!((LocationManager)c.getSystemService(Context.LOCATION_SERVICE)).isLocationEnabled())assertEquals(DirectCapability.Status.UNAVAILABLE,status);
        else{WifiManager wifi=(WifiManager)c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);assertEquals(wifi!=null&&wifi.isWifiEnabled()?DirectCapability.Status.READY:DirectCapability.Status.UNAVAILABLE,status);}
        if(Build.VERSION.SDK_INT>=29){
            try{WifiDirectAdapter.open(c,()->false);fail("Unauthorized channel opened");}catch(SecurityException expected){}
            if(status!=DirectCapability.Status.READY){try{WifiDirectAdapter.open(c,()->true);fail("Unready P2P channel opened");}catch(IllegalStateException expected){}}
        }
    }
}
