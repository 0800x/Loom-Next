/*
 * This is the source code of Telegram for Android v. 5.x.x.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 * Copyright Nikolai Kudashov, 2013-2018.
 *
 * Loom transport restoration of the original drawer profile header geometry
 * from DrKLO/Telegram fb2e545101f41303f1e2712de2e7611a9335f1c3.
 * Only actual confirmed account snapshot text and a local AvatarDrawable.
 * No Telegram account, remote avatar, phone lookup, premium, emoji, or RLottie.
 */
package org.telegram.ui.Cells;

import android.content.Context;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.LayoutHelper;

public class DrawerProfileCell extends FrameLayout {
    private final AvatarDrawable avatarDrawable;
    private final ImageView avatarImageView;
    private final TextView nameTextView;
    private final TextView addressTextView;

    public DrawerProfileCell(Context context) {
        super(context);
        final boolean rtl = LocaleController.isRTL;
        final int gravity = rtl ? Gravity.RIGHT : Gravity.LEFT;
        setBackgroundColor(Theme.getColor(Theme.key_chats_menuTopBackground));

        avatarDrawable = new AvatarDrawable();
        avatarImageView = new ImageView(context);
        avatarImageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        avatarImageView.setImageDrawable(avatarDrawable);
        addView(avatarImageView, LayoutHelper.createFrame(64, 64, gravity | Gravity.BOTTOM,
                rtl ? 0 : 16, 0, rtl ? 16 : 0, 67));

        nameTextView = new TextView(context);
        nameTextView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        nameTextView.setTextColor(Theme.getColor(Theme.key_chats_menuName));
        nameTextView.setTypeface(AndroidUtilities.bold());
        nameTextView.setGravity(gravity | Gravity.CENTER_VERTICAL);
        nameTextView.setSingleLine(true);
        nameTextView.setEllipsize(TextUtils.TruncateAt.END);
        addView(nameTextView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 24,
                gravity | Gravity.BOTTOM, 16, 0, 16, 28));

        addressTextView = new TextView(context);
        addressTextView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        addressTextView.setTextColor(Theme.getColor(Theme.key_chats_menuPhone));
        addressTextView.setGravity(gravity | Gravity.CENTER_VERTICAL);
        addressTextView.setTextDirection(TEXT_DIRECTION_LTR);
        addressTextView.setSingleLine(true);
        addressTextView.setEllipsize(TextUtils.TruncateAt.END);
        addView(addressTextView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 20,
                gravity | Gravity.BOTTOM, 16, 0, 16, 9));
    }

    public void setProfile(String displayName, String address) {
        final String actualAddress = address == null ? "" : address;
        final String actualName = displayName == null ? "" : displayName;
        nameTextView.setText(actualName.isEmpty() ? actualAddress : actualName);
        addressTextView.setText(actualAddress);
        // Local deterministic visual key only, with the original account-free
        // AvatarDrawable overload (no TLRPC or UserConfig access).
        avatarDrawable.setInfo(actualAddress.hashCode(), actualName.isEmpty() ? actualAddress : actualName, null);
        avatarImageView.invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(AndroidUtilities.dp(148), MeasureSpec.EXACTLY));
    }
}
