package io.loom.next.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.Editable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import io.loom.next.bootstrap.R;

/** Presentation only: an explicit controller has exclusive responsibility for network,
 * identity challenge, session custody and account submission. No Telegram runtime. */
public final class LoomOnboardingView extends ScrollView {
    public interface Delegate {
        void checkNode(String address);
        void submitAccount(String username, char[] password, boolean register, String displayName);
    }
    private final Delegate delegate;
    private final LinearLayout body;
    private final TextView message, welcomeDescription, secondaryAction;
    private final ImageView welcomeMark;
    private final RadialProgressView spinner;
    private final EditText node, username, password, displayName;
    private final LinearLayout accountForm;
    private final TextView primary, switchMode, submit, action;
    private final int background, text, secondary, accent, surface;
    private boolean accountEnabled, registering, busy, usernameLocked;

    public LoomOnboardingView(Context context, Delegate delegate) {
        super(context);
        this.delegate = delegate;
        final boolean dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        background = dark ? 0xff17212b : 0xffffffff;
        text = dark ? 0xfff0f3f6 : 0xff20252a;
        secondary = dark ? 0xffa4b2bf : 0xff68747d;
        accent = dark ? 0xff54d9a7 : 0xff0b8059;
        surface = dark ? 0xff232f3b : 0xffedf2f2;
        setFillViewport(true);
        setBackgroundColor(background);
        body = new LinearLayout(context);
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPaddingRelative(dp(24),dp(40),dp(24),dp(24));
        addView(body, new ScrollView.LayoutParams(-1,-2));
        welcomeMark = new ImageView(context);
        welcomeMark.setImageResource(R.mipmap.loom_next_launcher);
        welcomeMark.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        body.addView(welcomeMark, LayoutHelper.createLinear(context,96,96,Gravity.CENTER_HORIZONTAL,0,0,0,20));
        TextView title = label(R.string.loom_welcome,30,text);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        body.addView(title);
        welcomeDescription = label(R.string.loom_welcome_description,16,secondary);
        body.addView(welcomeDescription, row(0,12,0,28));
        node = field(R.string.loom_node_address,InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        node.setTextDirection(View.TEXT_DIRECTION_LTR);
        body.addView(node,row(0,0,0,12));
        primary = button(R.string.loom_continue);
        body.addView(primary,row(0,0,0,12));
        spinner = new RadialProgressView(context);
        spinner.setProgressColor(accent);
        spinner.setSize(dp(32));
        spinner.setVisibility(GONE);
        spinner.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        body.addView(spinner,LayoutHelper.createLinear(context,48,48,Gravity.CENTER_HORIZONTAL,0,0,0,8));
        message = label(R.string.loom_verify_node,14,secondary);
        message.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        message.setTextIsSelectable(true);
        body.addView(message,row(0,4,0,16));

        accountForm = new LinearLayout(context);
        accountForm.setOrientation(LinearLayout.VERTICAL);
        body.addView(accountForm,row(0,0,0,0));
        username=field(R.string.loom_username,InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        username.setSaveEnabled(false);
        accountForm.addView(username,row(0,0,0,12));
        displayName=field(R.string.loom_display_name,InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        displayName.setSaveEnabled(false);
        displayName.setVisibility(GONE);
        accountForm.addView(displayName,row(0,0,0,12));
        password=field(R.string.loom_password,InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setSaveEnabled(false);
        if(Build.VERSION.SDK_INT>=26) password.setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO);
        accountForm.addView(password,row(0,0,0,12));
        submit = button(R.string.loom_sign_in);
        accountForm.addView(submit,row(0,4,0,8));
        switchMode=label(R.string.loom_create_account,15,accent);
        switchMode.setMinHeight(dp(48));
        accountForm.addView(switchMode,row(0,0,0,0));
        accountForm.setVisibility(GONE);
        action=button(R.string.loom_continue);
        action.setVisibility(GONE);
        body.addView(action,row(0,4,0,8));
        secondaryAction=label(R.string.loom_continue,15,accent);
        secondaryAction.setMinHeight(dp(48));secondaryAction.setVisibility(GONE);
        body.addView(secondaryAction,row(0,4,0,8));
        primary.setOnClickListener(v -> {
            if(busy || node.getText().toString().trim().isEmpty()) return;
            closeAccountGate();
            setBusy(true);
            delegate.checkNode(node.getText().toString().trim());
        });
        switchMode.setOnClickListener(v -> {
            if(!accountEnabled || busy) return;
            setRegistrationMode(!registering);
        });
        submit.setOnClickListener(v -> {
            if(!accountEnabled || busy) return;
            Editable value=password.getText();
            if(value.length()==0 || username.getText().toString().trim().isEmpty()) {
                message.setText(R.string.loom_required_credentials);
                return;
            }
            char[] secret=new char[value.length()];
            value.getChars(0,value.length(),secret,0);
            value.clear();
            setBusy(true);
            // Controller receives ownership and must erase the char array when complete.
            try {
                delegate.submitAccount(username.getText().toString().trim(),secret,registering,
                     displayName.getText().toString().trim());
            } catch(RuntimeException error) {
                java.util.Arrays.fill(secret,'\0');
                setBusy(false);
                closeAccountGate();
                message.setText(R.string.loom_verify_node);
            }
        });
    }
    public void setNodeAddress(String address){node.setText(address);}
    public void showStatus(CharSequence status){message.setText(status);}
    public void setBusy(boolean value) {
        busy=value;
        spinner.setVisibility(value?VISIBLE:GONE);
        primary.setEnabled(!value);
        node.setEnabled(!value&&!accountEnabled);
        for(int i=0;i<accountForm.getChildCount();i++) accountForm.getChildAt(i).setEnabled(!value);
        action.setEnabled(!value);secondaryAction.setEnabled(!value);
        if(usernameLocked)username.setEnabled(false);
        if(!value) spinner.invalidate();
    }
    /** A verified network operation is now waiting for an explicit human
     * decision. Keep every underlying action locked, but do not animate an
     * indeterminate spinner when no network work is running. */
    public void setAwaitingConfirmation() {
        setBusy(true);
        spinner.setVisibility(GONE);
    }
    /** UI is not a security boundary: controller MUST enforce the same checks at submission.
      * Call only after pin confirmation, fresh signed nonce verification and local key custody. */
    public void showAccountAfterVerifiedChallenge(boolean freshChallengeVerified, boolean custodyReady) {
        closeAccountGate();
        if(!freshChallengeVerified || !custodyReady) return;
        accountEnabled=true;
        compact(true);
        node.setEnabled(false);
        primary.setVisibility(GONE);
        accountForm.setVisibility(VISIBLE);
        message.setText(R.string.loom_verified_node);
        setBusy(false);
    }
    public void configureAccount(String savedUsername,boolean register,boolean lockMode,boolean lockUsername){
        usernameLocked=lockUsername&&savedUsername!=null;
        if(savedUsername!=null)username.setText(savedUsername);
        username.setEnabled(!usernameLocked&&!busy);
        switchMode.setVisibility(lockMode?GONE:VISIBLE);
        setRegistrationMode(register);
    }
    private void setRegistrationMode(boolean register){
        registering=register;
        displayName.setVisibility(registering?VISIBLE:GONE);
        submit.setText(registering?R.string.loom_create_account:R.string.loom_sign_in);
        switchMode.setText(registering?R.string.loom_existing_account:R.string.loom_create_account);
    }
    public void showAction(int label,Runnable operation){
        closeAccountGate();compact(true);primary.setVisibility(GONE);node.setEnabled(false);
        action.setText(label);action.setVisibility(VISIBLE);
        action.setOnClickListener(v->{if(!busy){setBusy(true);operation.run();}});
        setBusy(false);node.setEnabled(false);
    }
    public void showSecondaryAction(int label,Runnable operation){
        secondaryAction.setText(label);secondaryAction.setVisibility(VISIBLE);
        secondaryAction.setOnClickListener(v->{if(!busy)operation.run();});
    }
    private void compact(boolean value){
        welcomeMark.setVisibility(value?GONE:VISIBLE);welcomeDescription.setVisibility(value?GONE:VISIBLE);
        node.setVisibility(value?GONE:VISIBLE);
        body.setPaddingRelative(dp(24),dp(value?16:40),dp(24),dp(24));
        if(value)scrollTo(0,0);
    }
    public void showEnrolled(){
        closeAccountGate();compact(true);primary.setVisibility(GONE);action.setVisibility(GONE);setBusy(false);node.setEnabled(false);
    }
    public void closeAccountGate(){
        accountEnabled=false;
        compact(false);action.setVisibility(GONE);secondaryAction.setVisibility(GONE);
        password.getText().clear();
        accountForm.setVisibility(GONE);
        primary.setVisibility(VISIBLE);
        node.setEnabled(!busy);
    }
    private EditText field(int hint,int inputType){
        EditText v=new EditText(getContext());
        v.setHint(hint);v.setInputType(inputType);v.setSingleLine(true);
        v.setTextColor(text);v.setHintTextColor(secondary);v.setTextSize(16);
        v.setPaddingRelative(dp(16),dp(12),dp(16),dp(12));v.setMinHeight(dp(56));
        v.setBackground(shape(surface,12));
        return v;
    }
    private TextView label(int res,int size,int color){
        TextView v=new TextView(getContext());
        v.setText(res);v.setTextSize(size);v.setTextColor(color);v.setGravity(Gravity.CENTER);
        return v;
    }
    private TextView button(int label){
        TextView v=label(label,16,Color.WHITE);
        int color=0xff0b8059;
        v.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff),shape(color,12),null));
        v.setMinHeight(dp(54));
        v.setFocusable(true);
        return v;
    }
    private GradientDrawable shape(int color,int radius){
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));return d;
    }
    private LinearLayout.LayoutParams row(int s,int t,int e,int b){
        return LayoutHelper.createLinear(getContext(),-1,-2,Gravity.CENTER_HORIZONTAL,s,t,e,b);
    }
    private int dp(int value){return LayoutHelper.dp(getContext(),value);}
}

