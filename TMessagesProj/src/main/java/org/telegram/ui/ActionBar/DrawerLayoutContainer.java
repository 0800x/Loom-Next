/*
 * This is the source code of Telegram for Android v. 5.x.x.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2013-2018.
 */

package org.telegram.ui.ActionBar;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.animation.DecelerateInterpolator;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;

public class DrawerLayoutContainer extends FrameLayout {

    private INavigationLayout parentActionBarLayout;
    private ActionBarLayout actionBarLayout;
    private boolean inLayout;

    // Restored Loom drawer behavior from the historical Telegram drawer
    // (release-11.4.2-5469, fb2e545101f41303f1e2712de2e7611a9335f1c3).
    // No Telegram account, image loading or network hooks are initialized here.
    private FrameLayout loomDrawerOverlay;
    private FrameLayout loomDrawerPanel;
    private View loomDrawerScrim;
    private View loomDrawerContent;
    private ValueAnimator loomDrawerAnimation;
    private boolean loomDrawerOpening;
    private float loomDrawerPosition;
    private int loomPreviousContentAccessibility;
    private boolean loomAccessibilityHidden;

    /** The actual Launcher supplies an account-free RecyclerListView. */
    public void setLoomDrawer(@Nullable View drawer) {
        closeLoomDrawerImmediately();
        if (loomDrawerOverlay != null) {
            removeView(loomDrawerOverlay);
            loomDrawerOverlay = null;
            loomDrawerPanel = null;
            loomDrawerScrim = null;
            loomDrawerContent = null;
        }
        if (drawer == null) return;
        if (drawer.getParent() != null) {
            throw new IllegalArgumentException("Drawer already attached");
        }

        loomDrawerOverlay = new FrameLayout(getContext());
        // Insets are handled directly below, rather than dispatching to this
        // overlay a second time via the original root child-dispatch routine.
        loomDrawerOverlay.setTag("loom_drawer_overlay");
        loomDrawerOverlay.setVisibility(GONE);
        loomDrawerScrim = new View(getContext());
        loomDrawerScrim.setBackgroundColor(0x99000000);
        loomDrawerScrim.setOnClickListener(v -> closeLoomDrawer());
        loomDrawerScrim.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        loomDrawerOverlay.addView(loomDrawerScrim,
                new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        loomDrawerPanel = new FrameLayout(getContext());
        loomDrawerPanel.setLayoutDirection(LocaleController.isRTL ? LAYOUT_DIRECTION_RTL : LAYOUT_DIRECTION_LTR);
        loomDrawerPanel.setBackgroundColor(Theme.getColor(Theme.key_chats_menuBackground));
        loomDrawerPanel.setClickable(true); // blank panel area must not dismiss or pass taps through
        FrameLayout.LayoutParams panelParams = new FrameLayout.LayoutParams(
                drawerWidth(), LayoutParams.MATCH_PARENT, LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
        loomDrawerOverlay.addView(loomDrawerPanel, panelParams);
        loomDrawerContent = drawer;
        loomDrawerContent.setLayoutDirection(loomDrawerPanel.getLayoutDirection());
        loomDrawerPanel.addView(loomDrawerContent,
                new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        addView(loomDrawerOverlay,
                new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        applyLoomDrawerInsets();
    }

    private int drawerWidth() {
        int width = getWidth() > 0 ? getWidth() : AndroidUtilities.displaySize.x;
        return Math.max(AndroidUtilities.dp(120),
                Math.min(AndroidUtilities.dp(320), width - AndroidUtilities.dp(64)));
    }

    private void applyLoomDrawerInsets() {
        if (loomDrawerPanel == null) return;
        loomDrawerPanel.setPadding(systemAndCutoutInsets.left, systemAndCutoutInsets.top,
                systemAndCutoutInsets.right, systemAndCutoutInsets.bottom);
        if (loomDrawerContent != null) {
            loomDrawerContent.setPadding(0, 0, 0, 0);
        }
    }

    private void setLoomDrawerPosition(float progress) {
        loomDrawerPosition = Math.max(0f, Math.min(1f, progress));
        if (loomDrawerPanel == null) return;
        int direction = LocaleController.isRTL ? 1 : -1;
        loomDrawerPanel.setTranslationX(direction * (1f - loomDrawerPosition) * drawerWidth());
        loomDrawerScrim.setAlpha(loomDrawerPosition);
    }

    public boolean isLoomDrawerOpen() {
        return loomDrawerOverlay != null && loomDrawerOverlay.getVisibility() == VISIBLE;
    }

    public void openLoomDrawer() {
        if (loomDrawerOverlay == null || loomDrawerOpening || loomDrawerPosition >= 1f ||
                parentActionBarLayout == null || parentActionBarLayout.getFragmentStack() == null || parentActionBarLayout.getFragmentStack().size() != 1) return;
        if (parentActionBarLayout.checkTransitionAnimation()) return;
        if (parentActionBarLayout.getParentActivity() != null) {
            View focus = parentActionBarLayout.getParentActivity().getCurrentFocus();
            if (focus != null) AndroidUtilities.hideKeyboard(focus);
        }
        loomDrawerOverlay.bringToFront();
        loomDrawerOverlay.setVisibility(VISIBLE);
        if (actionBarLayout != null && !loomAccessibilityHidden) {
            loomPreviousContentAccessibility = actionBarLayout.getImportantForAccessibility();
            actionBarLayout.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            loomAccessibilityHidden = true;
        }
        animateLoomDrawer(true);
    }

    public void closeLoomDrawer() {
        if (!isLoomDrawerOpen()) return;
        animateLoomDrawer(false);
    }

    public void closeLoomDrawerImmediately() {
        loomDrawerOpening = false;
        cancelLoomDrawerAnimation();
        setLoomDrawerPosition(0f);
        if (loomDrawerOverlay != null) loomDrawerOverlay.setVisibility(GONE);
        restoreLoomDrawerAccessibility();
    }

    private void restoreLoomDrawerAccessibility() {
        if (actionBarLayout != null && loomAccessibilityHidden) {
            actionBarLayout.setImportantForAccessibility(loomPreviousContentAccessibility);
        }
        loomAccessibilityHidden = false;
    }

    private void cancelLoomDrawerAnimation() {
        ValueAnimator old = loomDrawerAnimation;
        loomDrawerAnimation = null;
        if (old != null) old.cancel();
    }

    private void animateLoomDrawer(boolean open) {
        cancelLoomDrawerAnimation();
        loomDrawerOpening = open;
        ValueAnimator animation = ValueAnimator.ofFloat(loomDrawerPosition, open ? 1f : 0f);
        loomDrawerAnimation = animation;
        animation.setInterpolator(new DecelerateInterpolator());
        animation.setDuration(Math.max(80, (long) (250 * Math.abs((open ? 1f : 0f) - loomDrawerPosition))));
        animation.addUpdateListener(value -> setLoomDrawerPosition((float) value.getAnimatedValue()));
        animation.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator animator) {
                if (loomDrawerAnimation != animation) return;
                loomDrawerAnimation = null;
                loomDrawerOpening = false;
                if (!open) {
                    setLoomDrawerPosition(0f);
                    loomDrawerOverlay.setVisibility(GONE);
                    restoreLoomDrawerAccessibility();
                }
            }
        });
        animation.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        closeLoomDrawerImmediately();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (loomDrawerPanel != null) {
            ViewGroup.LayoutParams lp = loomDrawerPanel.getLayoutParams();
            int newWidth = drawerWidth();
            if (lp.width != newWidth) {
                lp.width = newWidth;
                loomDrawerPanel.setLayoutParams(lp);
            }
            setLoomDrawerPosition(loomDrawerPosition);
        }
    }

    public DrawerLayoutContainer(Context context) {
        super(context);

        ViewCompat.setOnApplyWindowInsetsListener(this, this::onApplyWindowInsets);
        setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }

    public void setParentActionBarLayout(INavigationLayout layout) {
        parentActionBarLayout = layout;
    }

    public void setActionBarLayout(ActionBarLayout actionBarLayout) {
        this.actionBarLayout = actionBarLayout;
    }

    public boolean isDrawCurrentPreviewFragmentAbove() {
        return false;
    }

    public boolean onTouchEvent(MotionEvent ev) {
        return false;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        return parentActionBarLayout != null && parentActionBarLayout.checkTransitionAnimation();
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        inLayout = true;
        final int childCount = getChildCount();
        for (int i = 0; i < childCount; i++) {
            final View child = getChildAt(i);

            if (child.getVisibility() == GONE) {
                continue;
            }

            final LayoutParams lp = (LayoutParams) child.getLayoutParams();
            try {
                child.layout(lp.leftMargin, lp.topMargin + getPaddingTop(), lp.leftMargin + child.getMeasuredWidth(), lp.topMargin + child.getMeasuredHeight() + getPaddingTop());
            } catch (Exception e) {
                FileLog.e(e);
                if (BuildVars.DEBUG_VERSION) {
                    throw e;
                }
            }
        }
        inLayout = false;
    }

    @Override
    public void requestLayout() {
        if (!inLayout) {
            super.requestLayout();
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int widthSize = MeasureSpec.getSize(widthMeasureSpec);
        int heightSize = MeasureSpec.getSize(heightMeasureSpec);

        setMeasuredDimension(widthSize, heightSize);

        final int newDisplayWidth = widthSize
            - systemAndCutoutInsets.left
            - systemAndCutoutInsets.right;

        final int newDisplayHeight = heightSize
            - systemAndCutoutInsets.top
            - systemAndCutoutInsets.bottom;

        AndroidUtilities.displaySize.x = newDisplayWidth;
        AndroidUtilities.displaySize.y = newDisplayHeight;

        final int childCount = getChildCount();
        for (int i = 0; i < childCount; i++) {
            final View child = getChildAt(i);

            if (child.getVisibility() == GONE) {
                continue;
            }

            final LayoutParams lp = (LayoutParams) child.getLayoutParams();

            final int contentWidthSpec = MeasureSpec.makeMeasureSpec(widthSize - lp.leftMargin - lp.rightMargin, MeasureSpec.EXACTLY);
            final int contentHeightSpec;
            if (lp.height > 0) {
                contentHeightSpec = MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY);
            } else {
                contentHeightSpec = MeasureSpec.makeMeasureSpec(heightSize - lp.topMargin - lp.bottomMargin, MeasureSpec.EXACTLY);
            }
            if (child instanceof ActionBarLayout) {
                ActionBarLayout actionBarLayout = (ActionBarLayout) child;
                //fix keyboard measuring
                if (actionBarLayout.storyViewerAttached()) {
                    child.forceLayout();
                }
            }
            child.measure(contentWidthSpec, contentHeightSpec);
        }
    }

    @Override
    protected void dispatchDraw(@NonNull Canvas canvas) {
        if (actionBarLayout != null && actionBarLayout.getParent() == this) {
            actionBarLayout.parentDraw(this, canvas);
        }

        super.dispatchDraw(canvas);
    }

    @Override
    public boolean hasOverlappingRendering() {
        return false;
    }

    private final Paint internalNavbarPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public Paint getInternalNavbarPaint() {
        return internalNavbarPaint;
    }

    public void setInternalNavigationBarColor(int color) {
        if (internalNavbarPaint.getColor() != color) {
            internalNavbarPaint.setColor(color);
            invalidate();

            for (int a = 0, N = getChildCount(); a < N; a++) {
                getChildAt(a).invalidate();
            }
        }
    }

    @Override
    public void addView(View child, int index, ViewGroup.LayoutParams params) {
        super.addView(child, index, params);
        if (lastWindowInsetsCompat != null) {
            dispatchApplyWindowInsetsInternal(child, lastWindowInsetsCompat);
        }
    }

    private @Nullable WindowInsetsCompat lastWindowInsetsCompat;
    private @NonNull Insets systemAndCutoutInsets = Insets.NONE;
    private @NonNull Insets systemAndCutoutAndImeInsets = Insets.NONE;

    private void dispatchApplyWindowInsetsInternal(View child, WindowInsetsCompat insets) {
        boolean canApplyInsets = child instanceof ActionBarLayout || child.getTag() == null;
        if (canApplyInsets) {
            ViewCompat.dispatchApplyWindowInsets(child, insets);
        }
    }

    @NonNull
    private WindowInsetsCompat onApplyWindowInsets(@NonNull View ignoredV, @NonNull WindowInsetsCompat insets) {
        lastWindowInsetsCompat = insets;

        final Insets systemInsets = AndroidUtilities.getDefaultWindowInsets(insets, false);
        final Insets systemAndImeInsets = AndroidUtilities.getDefaultWindowInsets(insets, true);

        if (!systemAndCutoutInsets.equals(systemInsets) || !systemAndCutoutAndImeInsets.equals(systemAndImeInsets)) {
            AndroidUtilities.statusBarHeight = systemInsets.top;
            AndroidUtilities.navigationBarHeight = systemInsets.bottom;

            systemAndCutoutInsets = systemInsets;
            systemAndCutoutAndImeInsets = systemAndImeInsets;
            if (loomDrawerPanel != null) applyLoomDrawerInsets();
            if (parentActionBarLayout != null && parentActionBarLayout.getFragmentStack() != null && org.telegram.messenger.BuildConfig.LOOM_NATIVE) {
                for (BaseFragment fragment : parentActionBarLayout.getFragmentStack()) {
                    if (fragment.getActionBar() != null) {
                        fragment.getActionBar().setStatusBarInsetOverride(systemInsets.top);
                    }
                }
            }
            requestLayout();
        }

        for (int a = 0, N = getChildCount(); a < N; a++) {
            final View child = getChildAt(a);
            dispatchApplyWindowInsetsInternal(child, insets);
        }

        invalidate();
        return WindowInsetsCompat.CONSUMED;
    }
}
