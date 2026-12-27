package io.loom.next.session;
import android.location.Location;import android.os.SystemClock;import androidx.test.ext.junit.runners.AndroidJUnit4;import org.junit.Test;import org.junit.runner.RunWith;import static org.junit.Assert.*;
/** Actual platform Location objects, fixture only in instrumentation. Production source never injects a fix. */
@RunWith(AndroidJUnit4.class)
public final class ForegroundLocationSourceInstrumentationTest {
 private Location measured(String provider,long elapsed){Location value=new Location(provider);value.setLatitude(35.25);value.setLongitude(52.125);value.setAccuracy(5);value.setElapsedRealtimeNanos(elapsed);value.setTime(System.currentTimeMillis());return value;}
 @Test public void freshnessProviderBoundsAndMockAreFailClosed(){long now=SystemClock.elapsedRealtimeNanos(),start=now-1000000000L;Location good=measured("gps",now);assertTrue(ForegroundLocationSource.valid(good,start));assertFalse(ForegroundLocationSource.valid(measured("network",now),start));assertFalse(ForegroundLocationSource.valid(measured("gps",start-1),start));Location bad=measured("gps",now);bad.setLatitude(91);assertFalse(ForegroundLocationSource.valid(bad,start));bad=measured("gps",now);bad.setAccuracy(0);assertFalse(ForegroundLocationSource.valid(bad,start));bad=measured("gps",now);bad.setTime(System.currentTimeMillis()-180000);assertFalse(ForegroundLocationSource.valid(bad,start));if(android.os.Build.VERSION.SDK_INT>=31){bad=measured("gps",now);bad.setMock(true);assertFalse(ForegroundLocationSource.valid(bad,start));}}
}
