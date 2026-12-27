/* Explicit read-only compatibility gate for the isolated Loom Aware port; GPL-3.0. */
package io.loom.next.dtn.radio;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

/** This facade can be called on Android 7/8 without loading API29 radio implementation. */
public final class AwareCapability {
    public enum Status { UNSUPPORTED, PERMISSION_REQUIRED, UNAVAILABLE, READY }
    public static String[] requiredRuntimePermissions(){return Build.VERSION.SDK_INT>=33?new String[]{Manifest.permission.NEARBY_WIFI_DEVICES}:new String[]{Manifest.permission.ACCESS_FINE_LOCATION};}
    public static Status inspect(Context context){
        if(context==null||Build.VERSION.SDK_INT<29||!context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE))return Status.UNSUPPORTED;
        return Api29.inspect(context);
    }
    @android.annotation.TargetApi(29) private static final class Api29 {
        static Status inspect(Context context){
            try {
                android.net.wifi.aware.WifiAwareManager manager=(android.net.wifi.aware.WifiAwareManager)context.getSystemService(Context.WIFI_AWARE_SERVICE);
                if(manager==null)return Status.UNSUPPORTED;
                for(String permission:requiredRuntimePermissions())if(context.checkSelfPermission(permission)!=PackageManager.PERMISSION_GRANTED)return Status.PERMISSION_REQUIRED;
                if(Build.VERSION.SDK_INT<33){android.location.LocationManager location=(android.location.LocationManager)context.getSystemService(Context.LOCATION_SERVICE);if(location==null||!location.isLocationEnabled())return Status.UNAVAILABLE;}
                return manager.isAvailable()?Status.READY:Status.UNAVAILABLE;
            }catch(SecurityException unavailable){return Status.PERMISSION_REQUIRED;}catch(RuntimeException unavailable){return Status.UNAVAILABLE;}
        }
    }
    private AwareCapability(){}
}
