/*
 * Adapted from Telegram Android v.5.x.x, org.telegram.ui.Components.LayoutHelper.
 * Licensed under GNU GPL v.2 or later; see LICENSE in repository root.
 * Copyright Nikolai Kudashov, 2013-2018.
 * Loom Next adaptation: dependency-free sizing, logical start/end padding.
 */
package io.loom.next.ui;

import android.content.Context;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

/** First isolated Telegram UI layout slice; no Telegram controller or network dependency. */
public final class LayoutHelper {
    public static final int MATCH_PARENT=-1, WRAP_CONTENT=-2;
    private LayoutHelper() {}
    public static int dp(Context context,float size) {
        return size<0?(int)size:(int)Math.ceil(size*context.getResources().getDisplayMetrics().density);
    }
    public static FrameLayout.LayoutParams createFrame(Context context,int width,float height,int gravity) {
        return new FrameLayout.LayoutParams(dp(context,width),dp(context,height),gravity);
    }
    public static LinearLayout.LayoutParams createLinear(Context context,int width,float height,int gravity,
                float start,float top,float end,float bottom) {
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(dp(context,width),dp(context,height));
        p.gravity=gravity; p.setMargins(0,dp(context,top),0,dp(context,bottom));
        p.setMarginStart(dp(context,start)); p.setMarginEnd(dp(context,end)); return p;
    }
}
