package android.os;
/** Host compilation seam only. Real Android uses platform elapsedRealtime;
 * real Node fixture injects explicit clock and does not call this method. */
public final class SystemClock {
    private SystemClock(){}
    public static long elapsedRealtime(){throw new UnsupportedOperationException("Android runtime clock unavailable on host");}
}
