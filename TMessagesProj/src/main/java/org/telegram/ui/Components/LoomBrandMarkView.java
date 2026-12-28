/* SPDX-License-Identifier: GPL-3.0-only */
package org.telegram.ui.Components;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import org.telegram.messenger.BuildConfig;

/** Actual Loom-only onboarding mark; exact approved two-strand geometry, no
 * Telegram account, RLottie/JNI, audio, external asset or repeating animation. */
public final class LoomBrandMarkView extends View {
    public static final int BLUE = 0xff2493dd;
    private static final int WHITE = 0xffffffff, PULSE = 0xffc3e8ff;
    private static final long DURATION_MS = 2400L;
    private static final double COS = Math.cos(Math.toRadians(-28)), SIN = Math.sin(Math.toRadians(-28));
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path strand = new Path();
    private boolean started, settled;
    private long startedAt;

    public LoomBrandMarkView(Context context) {
        super(context);
        if (!BuildConfig.LOOM_NATIVE) throw new IllegalStateException("Loom branding only");
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setFocusable(false); setClickable(false); setSaveEnabled(false);
    }

    // Android Remove Animations / duration scale 0 gets the identical static mark.
    private boolean motionAllowed() {
        try {
            if (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled()) return false;
            return Settings.Global.getFloat(getContext().getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f;
        } catch (RuntimeException unavailable) { return false; }
    }
    private void beginIfVisible() {
        if (started || settled || !isAttachedToWindow() || !isShown() || getWindowVisibility() != VISIBLE || !hasWindowFocus()) return;
        if (!motionAllowed()) { settle(); return; }
        started = true;
        startedAt = SystemClock.uptimeMillis();
        invalidate();
    }
    /** Read-only actual motion state, including elapsed natural completion even
     * if the next draw has not yet been scheduled. Never initiates or ends motion. */
    public boolean isMotionSettled() { return settled || started && SystemClock.uptimeMillis()-startedAt >= DURATION_MS; }
    /** Page leave, background and detach immediately settle; never resume/pulse indefinitely. */
    public void settle() { if (!settled) { settled = true; invalidate(); } }
    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); beginIfVisible(); }
    @Override protected void onDetachedFromWindow() { settle(); super.onDetachedFromWindow(); }
    @Override public void onWindowFocusChanged(boolean focused) { super.onWindowFocusChanged(focused); if (focused) beginIfVisible(); else if (started) settle(); }
    @Override protected void onWindowVisibilityChanged(int visibility) { super.onWindowVisibilityChanged(visibility); if (visibility == VISIBLE) beginIfVisible(); else if (started) settle(); }
    @Override public void onVisibilityAggregated(boolean visible) { super.onVisibilityAggregated(visible); if (visible) beginIfVisible(); else if (started) settle(); }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        beginIfVisible();
        // Static mark before focus/after lifecycle pause; elapsed wall-clock is
        // bounded independent of animator scale or frame rate, no Handler jobs.
        long elapsed = !started || settled ? DURATION_MS : Math.max(0L,SystemClock.uptimeMillis()-startedAt);
        if (elapsed >= DURATION_MS) settled = started || settled;
        float seconds = Math.min(DURATION_MS, elapsed) / 1000f;
        final int save = canvas.save();
        float side = Math.min(getWidth(), getHeight());
        canvas.translate((getWidth()-side)/2f, (getHeight()-side)/2f);
        canvas.scale(side / 512f, side / 512f);
        render(canvas, seconds, paint, strand);
        canvas.restoreToCount(save);
        if (started && !settled && isShown() && hasWindowFocus()) postInvalidateOnAnimation();
    }

    /** Canonical normalized renderer shared by the actual view and deterministic
     * Android instrumentation. seconds=2.4 is the exact settled mark. */
    public static void renderNormalized(Canvas canvas, float seconds) {
        render(canvas, seconds, new Paint(Paint.ANTI_ALIAS_FLAG), new Path());
    }
    private static float clamp(float x) { return Math.max(0f,Math.min(1f,x)); }
    private static float ease(float x) { x=clamp(x); return x*x*(3f-2f*x); }
    private static float px(double t,int wave) { double x=(t-.5)*250, y=(wave==0?1:-1)*47*Math.cos(2*Math.PI*t); return (float)(256+x*COS-y*SIN); }
    private static float py(double t,int wave) { double x=(t-.5)*250, y=(wave==0?1:-1)*47*Math.cos(2*Math.PI*t); return (float)(256+x*SIN+y*COS); }
    private static void path(Canvas c,Paint p,Path path,int wave,float lo,float hi,float width,int color) {
        if (hi<=lo) return;
        int steps=Math.max(3,(int)((hi-lo)*200)); path.reset(); path.moveTo(px(lo,wave),py(lo,wave));
        for(int i=1;i<=steps;i++){double t=lo+(hi-lo)*i/steps;path.lineTo(px(t,wave),py(t,wave));}
        p.setColor(color); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(width); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND); c.drawPath(path,p);
    }
    private static void dot(Canvas c,Paint p,float t,int wave,float radius) { p.setStyle(Paint.Style.FILL); p.setColor(WHITE); c.drawCircle(px(t,wave),py(t,wave),radius,p); }
    private static void render(Canvas c,float seconds,Paint p,Path path) {
        seconds = Float.isFinite(seconds)?Math.max(0f,Math.min(2.4f,seconds)):2.4f;
        p.setStyle(Paint.Style.FILL); p.setColor(BLUE); c.drawRoundRect(0,0,512,512,112,112,p);
        float progress=clamp(seconds/1.05f), p0=ease(progress/.85f),p1=ease((progress-.10f)/.85f);
        path(c,p,path,0,0,p0,25,WHITE); path(c,p,path,1,0,p1,25,WHITE);
        for(int i=0;i<2;i++){
            float t=i==0?.25f:.75f, lo=t-.06f, hi=Math.min(t+.06f,i==0?p0:p1), other=i==0?p1:p0;
            if(hi>lo&&other>lo){ path(c,p,path,i,lo,hi,41,BLUE); path(c,p,path,i,Math.max(0,lo-.035f),Math.min(i==0?p0:p1,hi+.035f),25,WHITE); }
        }
        for(int i=0;i<2;i++) { float progressWave=i==0?p0:p1; if(progressWave>.01f)dot(c,p,0,i,17); if(progressWave>.02f)dot(c,p,progressWave,i,progressWave>.975f?17:15); }
        float pulse=seconds>1.10f&&seconds<1.85f?(seconds-1.10f)/.75f:0f;
        if(pulse>0){for(int i=0;i<4;i++){float q=Math.max(0,1-Math.abs(pulse-(.22f+i*.17f))/.27f);if(q>0){int wave=i%2;float t=i<2?0:1;p.setColor(PULSE);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(Math.max(1f/3f,2.5f*q));c.drawCircle(px(t,wave),py(t,wave),17+13*q,p);}}}
    }
}
