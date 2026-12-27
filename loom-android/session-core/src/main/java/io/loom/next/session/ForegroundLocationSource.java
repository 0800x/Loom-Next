/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;
import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.concurrent.TimeUnit;
import io.loom.next.auth.LocationContentCodec;

/** Explicit one-shot platform GPS measurement. No last-known, network provider,
 * map SDK, third-party location SDK, background subscription or synthetic fix. */
public final class ForegroundLocationSource implements AutoCloseable {
    public enum Failure { PERMISSION, DISABLED, UNAVAILABLE, TIMEOUT }
    public interface Port {void result(long generation,Fix fix,Failure failure);}
    public static final class Fix {
        public final double latitude,longitude;public final float accuracyMeters;public final long capturedAtMillis;
        private final long elapsedNanos;
        private Fix(Location value){latitude=value.getLatitude();longitude=value.getLongitude();accuracyMeters=value.hasAccuracy()?value.getAccuracy():-1f;capturedAtMillis=value.getTime();elapsedNanos=value.getElapsedRealtimeNanos();}
        public boolean fresh(){long age=SystemClock.elapsedRealtimeNanos()-elapsedNanos;return age>=0&&age<TimeUnit.SECONDS.toNanos(15);}
        public long remainingFreshMillis(){long age=SystemClock.elapsedRealtimeNanos()-elapsedNanos;return age<0?0:Math.max(0,TimeUnit.NANOSECONDS.toMillis(TimeUnit.SECONDS.toNanos(15)-age));}
        @Override public String toString(){return "ForegroundLocationFix[private]";}
    }
    private final Context app;private final LocationManager manager;private final Handler main=new Handler(Looper.getMainLooper());private final Port port;
    private LocationListener listener;private Runnable deadline;private long activeGeneration=-1;private boolean closed;
    public ForegroundLocationSource(Context context,Port port){app=context.getApplicationContext();manager=(LocationManager)app.getSystemService(Context.LOCATION_SERVICE);this.port=java.util.Objects.requireNonNull(port);}
    private static void main(){if(Looper.myLooper()!=Looper.getMainLooper())throw new IllegalStateException("Location source requires main thread");}
    public boolean permissionGranted(){return app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED;}
    public boolean available(){return manager!=null&&app.getPackageManager().hasSystemFeature(PackageManager.FEATURE_LOCATION_GPS);}
    public void request(long generation){main();cancel();if(closed)return;if(generation<=0)throw new IllegalArgumentException("Location generation required");activeGeneration=generation;
        if(!permissionGranted()){finish(generation,null,Failure.PERMISSION);return;}if(!available()){finish(generation,null,Failure.UNAVAILABLE);return;}
        try{if(!manager.isProviderEnabled(LocationManager.GPS_PROVIDER)){finish(generation,null,Failure.DISABLED);return;}}catch(RuntimeException failure){finish(generation,null,Failure.UNAVAILABLE);return;}
        final long started=SystemClock.elapsedRealtimeNanos();listener=new LocationListener(){
            @Override public void onLocationChanged(Location location){if(activeGeneration!=generation||closed)return;if(!permissionGranted()){finish(generation,null,Failure.PERMISSION);return;}if(valid(location,started)){Fix measured=new Fix(location);if(measured.fresh())finish(generation,measured,null);}}
            @Override public void onProviderDisabled(String provider){if(activeGeneration==generation)finish(generation,null,Failure.DISABLED);}
            @Override public void onProviderEnabled(String provider){}
            @Override public void onStatusChanged(String provider,int status,Bundle extras){}
        };deadline=()->finish(generation,null,Failure.TIMEOUT);
        try{manager.requestLocationUpdates(LocationManager.GPS_PROVIDER,500L,0f,listener,Looper.getMainLooper());main.postDelayed(deadline,20000L);}catch(SecurityException denied){finish(generation,null,Failure.PERMISSION);}catch(RuntimeException failure){finish(generation,null,Failure.UNAVAILABLE);}
    }
    static boolean valid(Location value,long started){
        if(value==null||!LocationManager.GPS_PROVIDER.equals(value.getProvider())||value.isFromMockProvider()||!value.hasAccuracy()||!Float.isFinite(value.getAccuracy())||value.getAccuracy()<=0f||value.getAccuracy()>10000f||!Double.isFinite(value.getLatitude())||!Double.isFinite(value.getLongitude())||Math.abs(value.getLatitude())>90||Math.abs(value.getLongitude())>180)return false;
        long elapsed=value.getElapsedRealtimeNanos(),now=SystemClock.elapsedRealtimeNanos(),wall=value.getTime();return elapsed>=started&&elapsed<=now&&now-elapsed<=TimeUnit.SECONDS.toNanos(10)&&wall>=LocationContentCodec.MIN_TIME&&wall<LocationContentCodec.MAX_TIME&&Math.abs(System.currentTimeMillis()-wall)<=120000;
    }
    private void finish(long generation,Fix fix,Failure failure){if(closed||activeGeneration!=generation)return;cancel();port.result(generation,fix,failure);}
    public void cancel(){main();activeGeneration=-1;if(deadline!=null){main.removeCallbacks(deadline);deadline=null;}LocationListener old=listener;listener=null;if(old!=null&&manager!=null)try{manager.removeUpdates(old);}catch(RuntimeException ignored){}}
    @Override public void close(){main();cancel();closed=true;}
}
