package io.loom.next.dtn.radio;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.bluetooth.*;
import android.location.LocationManager;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Actual Android platform capability only; no permission grant, scan, advertisement or BLE connection. */
@RunWith(AndroidJUnit4.class)
public final class BleCapabilityInstrumentedTest {
    @Test public void actualAndroidBleCapabilityWithoutImplicitRadio(){
        Context c=InstrumentationRegistry.getInstrumentation().getTargetContext();BleCapability.Snapshot state=BleCapability.inspect(c);
        assertArrayEquals(Build.VERSION.SDK_INT>=31?new String[]{Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_ADVERTISE,Manifest.permission.BLUETOOTH_CONNECT}:new String[]{Manifest.permission.ACCESS_FINE_LOCATION},BleCapability.requiredRuntimePermissions());
        if(Build.VERSION.SDK_INT<29||!c.getPackageManager().hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE))assertEquals(BleCapability.Status.UNSUPPORTED,state.status);
        else{
            BluetoothManager manager=(BluetoothManager)c.getSystemService(Context.BLUETOOTH_SERVICE);BluetoothAdapter adapter=manager==null?null:manager.getAdapter();
            if(adapter==null)assertEquals(BleCapability.Status.UNSUPPORTED,state.status);
            else{boolean permission=true;for(String p:BleCapability.requiredRuntimePermissions())permission&=c.checkSelfPermission(p)==PackageManager.PERMISSION_GRANTED;
                if(!permission)assertEquals(BleCapability.Status.PERMISSION_REQUIRED,state.status);
                else if(Build.VERSION.SDK_INT<31&&!((LocationManager)c.getSystemService(Context.LOCATION_SERVICE)).isLocationEnabled())assertEquals(BleCapability.Status.UNAVAILABLE,state.status);
                else if(!adapter.isEnabled())assertEquals(BleCapability.Status.UNAVAILABLE,state.status);
                else{assertEquals(adapter.getBluetoothLeScanner()!=null,state.canScan);assertEquals(adapter.getBluetoothLeAdvertiser()!=null,state.canAdvertise);assertEquals(state.canScan||state.canAdvertise?BleCapability.Status.READY:BleCapability.Status.UNAVAILABLE,state.status);}
            }
        }
        if(state.status!=BleCapability.Status.READY){assertFalse(state.canScan);assertFalse(state.canAdvertise);}
        if(Build.VERSION.SDK_INT>=29){try{BleCocAdapter.open(c,()->false);fail("Unauthorized BLE adapter opened");}catch(SecurityException expected){}
            if(state.status!=BleCapability.Status.READY)try{BleCocAdapter.open(c,()->true);fail("Unready BLE adapter opened");}catch(IllegalStateException expected){}
        }
    }
}
