/* Original Loom Wi-Fi Direct capability, explicit API29+ engineering slice, GPL-3.0. */
package io.loom.next.dtn.radio;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

public final class DirectCapability {
    public enum Status { UNSUPPORTED, PERMISSION_REQUIRED, UNAVAILABLE, READY }
    public static String[] requiredRuntimePermissions(){return Build.VERSION.SDK_INT>=33?new String[]{Manifest.permission.NEARBY_WIFI_DEVICES}:new String[]{Manifest.permission.ACCESS_FINE_LOCATION};}
    public static Status inspect(Context context){
        if(context==null||Build.VERSION.SDK_INT<29||!context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT))return Status.UNSUPPORTED;
        return Api29.inspect(context);
    }
    @android.annotation.TargetApi(29) private static final class Api29 {
        static Status inspect(Context context){try{
            if(context.getSystemService(Context.WIFI_P2P_SERVICE)==null)return Status.UNSUPPORTED;
            for(String permission:requiredRuntimePermissions())if(context.checkSelfPermission(permission)!=PackageManager.PERMISSION_GRANTED)return Status.PERMISSION_REQUIRED;
            if(Build.VERSION.SDK_INT<33){android.location.LocationManager location=(android.location.LocationManager)context.getSystemService(Context.LOCATION_SERVICE);if(location==null||!location.isLocationEnabled())return Status.UNAVAILABLE;}
            android.net.wifi.WifiManager wifi=(android.net.wifi.WifiManager)context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            return wifi!=null&&wifi.isWifiEnabled()?Status.READY:Status.UNAVAILABLE;
        }catch(SecurityException unavailable){return Status.PERMISSION_REQUIRED;}catch(RuntimeException unavailable){return Status.UNAVAILABLE;}}
    }
    private DirectCapability(){}
}
