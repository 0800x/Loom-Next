/* Original Loom BLE capability with explicit API29+ L2CAP slice, GPL-3.0. */
package io.loom.next.dtn.radio;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

public final class BleCapability {
    public enum Status { UNSUPPORTED, PERMISSION_REQUIRED, UNAVAILABLE, READY }
    public static final class Snapshot {
        public final Status status;public final boolean canScan,canAdvertise;
        private Snapshot(Status status,boolean scan,boolean advertise){this.status=status;canScan=scan;canAdvertise=advertise;}
    }
    public static String[] requiredRuntimePermissions(){return Build.VERSION.SDK_INT>=31?new String[]{Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_ADVERTISE,Manifest.permission.BLUETOOTH_CONNECT}:new String[]{Manifest.permission.ACCESS_FINE_LOCATION};}
    public static Snapshot inspect(Context context){if(context==null||Build.VERSION.SDK_INT<29||!context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE))return new Snapshot(Status.UNSUPPORTED,false,false);return Api29.inspect(context);}
    @android.annotation.TargetApi(29) private static final class Api29 {
        static Snapshot inspect(Context context){try{
            android.bluetooth.BluetoothManager manager=(android.bluetooth.BluetoothManager)context.getSystemService(Context.BLUETOOTH_SERVICE);if(manager==null||manager.getAdapter()==null)return new Snapshot(Status.UNSUPPORTED,false,false);
            for(String permission:requiredRuntimePermissions())if(context.checkSelfPermission(permission)!=PackageManager.PERMISSION_GRANTED)return new Snapshot(Status.PERMISSION_REQUIRED,false,false);
            if(Build.VERSION.SDK_INT<31){android.location.LocationManager l=(android.location.LocationManager)context.getSystemService(Context.LOCATION_SERVICE);if(l==null||!l.isLocationEnabled())return new Snapshot(Status.UNAVAILABLE,false,false);}
            android.bluetooth.BluetoothAdapter adapter=manager.getAdapter();if(!adapter.isEnabled())return new Snapshot(Status.UNAVAILABLE,false,false);
            boolean scan=adapter.getBluetoothLeScanner()!=null,advertise=adapter.getBluetoothLeAdvertiser()!=null;
            return new Snapshot(scan||advertise?Status.READY:Status.UNAVAILABLE,scan,advertise);
        }catch(SecurityException unavailable){return new Snapshot(Status.PERMISSION_REQUIRED,false,false);}catch(RuntimeException unavailable){return new Snapshot(Status.UNAVAILABLE,false,false);}}
    }
    private BleCapability(){}
}
