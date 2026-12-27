package io.loom.next.dtn.radio;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.net.wifi.aware.WifiAwareManager;
import android.location.LocationManager;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;

/** Actual Android platform capability and real local socket fixture. No Aware
 * publish/subscribe, permission grant, physical radio or external account. */
@RunWith(AndroidJUnit4.class)
public final class AwareCapabilityInstrumentedTest {
    @Test public void actualAndroidCapabilityFailClosedWithoutUserAuthorization(){
        Context c=InstrumentationRegistry.getInstrumentation().getTargetContext();
        AwareCapability.Status status=AwareCapability.inspect(c);
        assertArrayEquals(Build.VERSION.SDK_INT>=33?new String[]{Manifest.permission.NEARBY_WIFI_DEVICES}:new String[]{Manifest.permission.ACCESS_FINE_LOCATION},AwareCapability.requiredRuntimePermissions());
        if(Build.VERSION.SDK_INT<29||!c.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE))assertEquals(AwareCapability.Status.UNSUPPORTED,status);
        else{
            WifiAwareManager m=(WifiAwareManager)c.getSystemService(Context.WIFI_AWARE_SERVICE);
            if(m==null)assertEquals(AwareCapability.Status.UNSUPPORTED,status);
            else if(c.checkSelfPermission(AwareCapability.requiredRuntimePermissions()[0])!=PackageManager.PERMISSION_GRANTED)assertEquals(AwareCapability.Status.PERMISSION_REQUIRED,status);
            else if(Build.VERSION.SDK_INT<33&&!((LocationManager)c.getSystemService(Context.LOCATION_SERVICE)).isLocationEnabled())assertEquals(AwareCapability.Status.UNAVAILABLE,status);
            else assertEquals(m.isAvailable()?AwareCapability.Status.READY:AwareCapability.Status.UNAVAILABLE,status);
        }
        if(Build.VERSION.SDK_INT>=29){
            try{WifiAwareAdapter.open(c,()->false);fail("Unauthorized adapter opened");}catch(SecurityException expected){}
            if(status!=AwareCapability.Status.READY){try{WifiAwareAdapter.open(c,()->true);fail("Unsupported or unready adapter opened");}catch(IllegalStateException expected){}}
        }
    }
    @Test public void actualAndroidSocketFixtureOriginalBigEndianFraming()throws Exception{
        InetAddress loop=InetAddress.getByAddress(new byte[]{127,0,0,1});ScheduledExecutorService deadlines=Executors.newSingleThreadScheduledExecutor();
        try(ServerSocket server=new ServerSocket(0,1,loop);Socket client=new Socket(loop,server.getLocalPort());Socket peer=server.accept()){
            FramedRawLink link=new FramedRawLink(peer,()->true,()->{},deadlines);try{
                byte[] bytes={3,17,99,-1};DataOutputStream out=new DataOutputStream(client.getOutputStream());out.writeInt(bytes.length);out.write(bytes);out.flush();assertArrayEquals(bytes,link.receive(1000));
                link.send(bytes,1000);client.setSoTimeout(1000);DataInputStream in=new DataInputStream(client.getInputStream());assertEquals(bytes.length,in.readInt());byte[] actual=new byte[bytes.length];in.readFully(actual);assertArrayEquals(bytes,actual);
                out.writeInt(RawLink.MAX_FRAME_BYTES+1);out.flush();try{link.receive(1000);fail("Oversized frame accepted");}catch(IOException expected){}assertTrue(link.isClosed());assertTrue(link.transportClosed());
            }finally{link.close();}
        }finally{deadlines.shutdownNow();}
    }
}
