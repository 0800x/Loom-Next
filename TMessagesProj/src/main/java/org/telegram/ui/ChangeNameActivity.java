/*
 * This is the source code of Telegram for Android v. 5.x.x.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2013-2018.
 */

package org.telegram.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.InputType;
import android.text.InputFilter;
import android.text.Editable;
import android.text.TextWatcher;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.tl.TL_account;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenu;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.ThemeBind;
import org.telegram.ui.ActionBar.ThemeDescription;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;

import java.util.ArrayList;
import java.util.HashSet;

public class ChangeNameActivity extends BaseFragment {

    private EditTextBoldCursor firstNameField;
    private EditTextBoldCursor lastNameField;
    private View headerLabelView;
    private View doneButton;

    private Theme.ResourcesProvider resourcesProvider;

    private final static int done_button = 1;

    // The genuine upstream editor may be backed by Loom's authenticated
    // profile API instead of a Telegram account. Only presentation crosses
    // this seam; no token, network request, or synthetic Telegram user.
    public interface LoomNameSource {
        void saveName(ChangeNameActivity screen, String name);
        default void closed(ChangeNameActivity screen) {}
    }
    private boolean loomTransport;
    private boolean loomSaving;
    private String loomDraft;
    private CharSequence loomSaveError;
    private LoomNameSource loomNameSource;
    private TextView loomStatus;

    public static ChangeNameActivity forLoom(String displayName, LoomNameSource source) {
        return forLoom(displayName, source, null);
    }

    public static ChangeNameActivity forLoom(String displayName, LoomNameSource source, Theme.ResourcesProvider resourcesProvider) {
        if (source == null || displayName == null || !displayName.equals(normalizeLoomName(displayName))) {
            throw new IllegalArgumentException("Invalid verified Loom profile");
        }
        ChangeNameActivity activity = new ChangeNameActivity(resourcesProvider);
        activity.loomTransport = true;
        activity.loomDraft = displayName;
        activity.loomNameSource = source;
        return activity;
    }

    @Override
    protected boolean usesTelegramAccountRequests() {
        return !loomTransport;
    }

    public boolean isLoomTransport() { return loomTransport; }

    public ChangeNameActivity(Theme.ResourcesProvider resourcesProvider) {
        this.resourcesProvider = resourcesProvider;
    }

    @Override
    public View createView(Context context) {
        ThemeBind.actionBarItemsBackgroundColor(actionBar, Theme.key_avatar_actionBarSelectorBlue, resourcesProvider, false);
        ThemeBind.actionBarItemsColor(actionBar, Theme.key_actionBarDefaultIcon, resourcesProvider, false);
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setTitle(LocaleController.getString(R.string.EditName));
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    if (!loomTransport || !loomSaving) finishFragment();
                } else if (id == done_button) {
                    if (loomTransport) {
                        submitLoomName();
                    } else if (firstNameField.getText().length() != 0) {
                        saveName();
                        finishFragment();
                    }
                }
            }
        });

        ActionBarMenu menu = actionBar.createMenu();
        doneButton = menu.addItemWithWidth(done_button, R.drawable.ic_ab_done, AndroidUtilities.dp(56), LocaleController.getString(R.string.Done));

        TLRPC.User user = null;
        if (!loomTransport) {
            user = MessagesController.getInstance(currentAccount).getUser(UserConfig.getInstance(currentAccount).getClientUserId());
            if (user == null) {
                user = UserConfig.getInstance(currentAccount).getCurrentUser();
            }
        }

        LinearLayout linearLayout = new LinearLayout(context);
        fragmentView = linearLayout;
        fragmentView.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        ((LinearLayout) fragmentView).setOrientation(LinearLayout.VERTICAL);
        fragmentView.setOnTouchListener((v, event) -> true);

        firstNameField = new EditTextBoldCursor(context) {
            @Override
            protected Theme.ResourcesProvider getResourcesProvider() {
                return resourcesProvider;
            }
        };
        firstNameField.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
        ThemeBind.hintTextColor(firstNameField, Theme.key_windowBackgroundWhiteHintText, resourcesProvider);
        ThemeBind.textColor(firstNameField, Theme.key_windowBackgroundWhiteBlackText, resourcesProvider);
        firstNameField.setBackgroundDrawable(null);
        ThemeBind.lineColors(firstNameField, Theme.key_windowBackgroundWhiteInputField, Theme.key_windowBackgroundWhiteInputFieldActivated, Theme.key_text_RedRegular, getResourceProvider());
        firstNameField.setMaxLines(1);
        firstNameField.setLines(1);
        firstNameField.setSingleLine(true);
        firstNameField.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
        firstNameField.setInputType(InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_AUTO_CORRECT);
        firstNameField.setImeOptions(loomTransport ? EditorInfo.IME_ACTION_DONE : EditorInfo.IME_ACTION_NEXT);
        firstNameField.setHint(loomTransport ? context.getString(R.string.loom_profile_display_name_label) : LocaleController.getString(R.string.FirstName));
        ThemeBind.cursorColor(firstNameField, Theme.key_windowBackgroundWhiteBlackText, resourcesProvider);
        firstNameField.setCursorSize(AndroidUtilities.dp(20));
        firstNameField.setCursorWidth(1.5f);
        linearLayout.addView(firstNameField, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 36, 24, 24, 24, 0));
        firstNameField.setOnEditorActionListener((textView, i, keyEvent) -> {
            if (loomTransport && i == EditorInfo.IME_ACTION_DONE) {
                submitLoomName();
                return true;
            }
            if (!loomTransport && i == EditorInfo.IME_ACTION_NEXT) {
                lastNameField.requestFocus();
                lastNameField.setSelection(lastNameField.length());
                return true;
            }
            return false;
        });

        if (loomTransport) {
            // Same original ActionBar and EditTextBoldCursor styling, one
            // Loom display name rather than Telegram first/last-name fields.
            firstNameField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            firstNameField.setFilters(new InputFilter[] { new InputFilter.LengthFilter(512) });
            firstNameField.setText(loomDraft);
            firstNameField.setSelection(firstNameField.length());
            firstNameField.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                    loomDraft = value.toString();
                }
                @Override public void afterTextChanged(Editable value) {}
            });
            firstNameField.setSaveEnabled(false);
            firstNameField.setImeOptions(EditorInfo.IME_ACTION_DONE);
            loomStatus = new TextView(context);
            loomStatus.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
            loomStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            loomStatus.setVisibility(View.GONE);
            linearLayout.addView(loomStatus, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 24, 12, 24, 0));
            renderLoomSaveState(loomSaveError);
            return fragmentView;
        }

        lastNameField = new EditTextBoldCursor(context) {
            @Override
            protected Theme.ResourcesProvider getResourcesProvider() {
                return resourcesProvider;
            }
        };
        lastNameField.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
        ThemeBind.hintTextColor(lastNameField, Theme.key_windowBackgroundWhiteHintText, resourcesProvider);
        ThemeBind.textColor(lastNameField, Theme.key_windowBackgroundWhiteBlackText, resourcesProvider);
        lastNameField.setBackgroundDrawable(null);
        ThemeBind.lineColors(lastNameField, Theme.key_windowBackgroundWhiteInputField, Theme.key_windowBackgroundWhiteInputFieldActivated, Theme.key_text_RedRegular, getResourceProvider());
        lastNameField.setMaxLines(1);
        lastNameField.setLines(1);
        lastNameField.setSingleLine(true);
        lastNameField.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
        lastNameField.setInputType(InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_AUTO_CORRECT);
        lastNameField.setImeOptions(EditorInfo.IME_ACTION_DONE);
        lastNameField.setHint(LocaleController.getString(R.string.LastName));
        ThemeBind.cursorColor(lastNameField, Theme.key_windowBackgroundWhiteBlackText, resourcesProvider);
        lastNameField.setCursorSize(AndroidUtilities.dp(20));
        lastNameField.setCursorWidth(1.5f);
        linearLayout.addView(lastNameField, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 36, 24, 16, 24, 0));
        lastNameField.setOnEditorActionListener((textView, i, keyEvent) -> {
            if (i == EditorInfo.IME_ACTION_DONE) {
                doneButton.performClick();
                return true;
            }
            return false;
        });

        if (user != null) {
            firstNameField.setText(user.first_name);
            firstNameField.setSelection(firstNameField.length());
            lastNameField.setText(user.last_name);
        }

        return fragmentView;
    }

    @Override
    public void onResume() {
        super.onResume();
        if (loomTransport) return;
        SharedPreferences preferences = MessagesController.getGlobalMainSettings();
        boolean animations = preferences.getBoolean("view_animations", true);
        if (!animations) {
            firstNameField.requestFocus();
            AndroidUtilities.showKeyboard(firstNameField);
        }
    }

    private void saveName() {
        if (loomTransport) throw new IllegalStateException("Telegram name request forbidden in Loom");
        TLRPC.User currentUser = UserConfig.getInstance(currentAccount).getCurrentUser();
        if (currentUser == null || lastNameField.getText() == null || firstNameField.getText() == null) {
            return;
        }
        String newFirst = firstNameField.getText().toString();
        String newLast = lastNameField.getText().toString();
        if (currentUser.first_name != null && currentUser.first_name.equals(newFirst) && currentUser.last_name != null && currentUser.last_name.equals(newLast)) {
            return;
        }
        TL_account.updateProfile req = new TL_account.updateProfile();
        req.flags = 3;
        currentUser.first_name = req.first_name = newFirst;
        currentUser.last_name = req.last_name = newLast;
        TLRPC.User user = MessagesController.getInstance(currentAccount).getUser(UserConfig.getInstance(currentAccount).getClientUserId());
        if (user != null) {
            user.first_name = req.first_name;
            user.last_name = req.last_name;
        }
        UserConfig.getInstance(currentAccount).saveConfig(true);
        NotificationCenter.getInstance(currentAccount).postNotificationName(NotificationCenter.mainUserInfoChanged);
        NotificationCenter.getInstance(currentAccount).postNotificationName(NotificationCenter.updateInterfaces, MessagesController.UPDATE_MASK_NAME);
        ConnectionsManager.getInstance(currentAccount).sendRequest(req, (response, error) -> {

        });
    }

    /** Exact UI preflight for the bounded Loom profile display name; the
     * authenticated backend performs its own authoritative validation. */
    private static String normalizeLoomName(String input) {
        if (input == null || input.length() > 512) throw new IllegalArgumentException("Invalid display name");
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c < 32 || c == 127 || c >= 0x202a && c <= 0x202e || c >= 0x2066 && c <= 0x2069)
                throw new IllegalArgumentException("Invalid display name");
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= input.length() || !Character.isLowSurrogate(input.charAt(++i)))
                    throw new IllegalArgumentException("Invalid display name");
            } else if (Character.isLowSurrogate(c)) throw new IllegalArgumentException("Invalid display name");
        }
        int start = 0, end = input.length();
        while (start < end && loomSpace(input.charAt(start))) start++;
        while (end > start && loomSpace(input.charAt(end - 1))) end--;
        String name = input.substring(start, end);
        if (name.isEmpty() || name.length() > 80) throw new IllegalArgumentException("Invalid display name");
        return name;
    }

    private static boolean loomSpace(char c) {
        return c == ' ' || c == 0xa0 || c == 0x1680 || c >= 0x2000 && c <= 0x200a ||
                c == 0x2028 || c == 0x2029 || c == 0x202f || c == 0x205f || c == 0x3000 || c == 0xfeff;
    }

    private void submitLoomName() {
        if (!loomTransport || loomSaving || isFinished || loomNameSource == null || firstNameField == null) return;
        final String normalized;
        try {
            normalized = normalizeLoomName(firstNameField.getText().toString());
        } catch (IllegalArgumentException invalid) {
            renderLoomSaveState(firstNameField.getContext().getString(R.string.loom_profile_name_invalid));
            return;
        }
        loomSaving = true;
        AndroidUtilities.hideKeyboard(firstNameField);
        renderLoomSaveState(null);
        try {
            loomNameSource.saveName(this, normalized);
        } catch (RuntimeException rejected) {
            finishLoomSave(false, null);
        }
    }

    private void renderLoomSaveState(CharSequence error) {
        loomSaveError = error;
        if (firstNameField == null || loomStatus == null || doneButton == null) return;
        firstNameField.setEnabled(!loomSaving);
        doneButton.setEnabled(!loomSaving);
        doneButton.setAlpha(loomSaving ? .45f : 1f);
        boolean hasError = error != null && error.length() != 0;
        CharSequence message = loomSaving
                ? loomStatus.getContext().getString(R.string.loom_profile_name_saving)
                : hasError ? error : "";
        loomStatus.setTextColor(getThemedColor(hasError ? Theme.key_text_RedRegular : Theme.key_windowBackgroundWhiteGrayText2));
        loomStatus.setText(message);
        loomStatus.setVisibility(message.length() == 0 ? View.GONE : View.VISIBLE);
    }

    /** Main-thread result from the actual Loom profile API. It is not an
     * optimistic local update: only a confirmed server save closes this editor. */
    public void finishLoomSave(boolean confirmed, CharSequence error) {
        if (Looper.myLooper() != Looper.getMainLooper())
            throw new IllegalStateException("Loom profile result must be applied on the main thread");
        if (!loomTransport || !loomSaving || isFinished || loomNameSource == null) return;
        loomSaving = false;
        if (confirmed) {
            if (firstNameField != null) AndroidUtilities.hideKeyboard(firstNameField);
            finishFragment();
        } else {
            if (error == null || error.length() == 0)
                error = firstNameField.getContext().getString(R.string.loom_profile_name_save_failed);
            renderLoomSaveState(error);
        }
    }

    @Override
    public boolean onBackPressed(boolean invoked) {
        if (loomTransport && loomSaving) return false;
        return super.onBackPressed(invoked);
    }

    @Override
    public boolean isSwipeBackEnabled(MotionEvent event) {
        return (!loomTransport || !loomSaving) && super.isSwipeBackEnabled(event);
    }

    @Override
    public boolean canBeginSlide() {
        return (!loomTransport || !loomSaving) && super.canBeginSlide();
    }

    @Override
    public void onFragmentDestroy() {
        LoomNameSource source = loomNameSource;
        loomNameSource = null;
        loomSaving = false;
        loomDraft = null;
        loomSaveError = null;
        super.onFragmentDestroy();
        if (source != null) source.closed(this);
    }

    @Override
    public Theme.ResourcesProvider getResourceProvider() {
        return resourcesProvider;
    }

    @Override
    public void onTransitionAnimationEnd(boolean isOpen, boolean backward) {
        if (isOpen) {
            AndroidUtilities.runOnUIThread(() -> {
                if (firstNameField != null && !isFinished && (!loomTransport || !loomSaving)) {
                    firstNameField.requestFocus();
                    AndroidUtilities.showKeyboard(firstNameField);
                }
            }, 100);
        }
    }

    @Override
    public ArrayList<ThemeDescription> getThemeDescriptions() {
        ArrayList<ThemeDescription> themeDescriptions = new ArrayList<>();



        themeDescriptions.add(new ThemeDescription(firstNameField, ThemeDescription.FLAG_BACKGROUNDFILTER, null, null, null, null, Theme.key_windowBackgroundWhiteInputField));
        themeDescriptions.add(new ThemeDescription(firstNameField, ThemeDescription.FLAG_BACKGROUNDFILTER | ThemeDescription.FLAG_DRAWABLESELECTEDSTATE, null, null, null, null, Theme.key_windowBackgroundWhiteInputFieldActivated));
        if (!loomTransport) {
            themeDescriptions.add(new ThemeDescription(lastNameField, ThemeDescription.FLAG_BACKGROUNDFILTER, null, null, null, null, Theme.key_windowBackgroundWhiteInputField));
            themeDescriptions.add(new ThemeDescription(lastNameField, ThemeDescription.FLAG_BACKGROUNDFILTER | ThemeDescription.FLAG_DRAWABLESELECTEDSTATE, null, null, null, null, Theme.key_windowBackgroundWhiteInputFieldActivated));
        }

        return themeDescriptions;
    }

    /** theme editor: colors this page shows (former ThemeDescription keys) */
    @Override
    public void addThemeColorKeys(HashSet<Integer> keys) {
        super.addThemeColorKeys(keys);
        keys.add(Theme.key_actionBarDefaultSelector);
        keys.add(Theme.key_actionBarDefaultTitle);
        keys.add(Theme.key_actionBarDefault);
        keys.add(Theme.key_windowBackgroundWhite);
    }
}
