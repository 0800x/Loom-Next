package io.loom.next.bootstrap;

import io.loom.next.transport.NodeTransport;
import io.loom.next.identity.DiscoveryVerifier;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import org.json.JSONObject;

import android.app.Activity;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.widget.ImageView;
import io.loom.next.ui.LayoutHelper;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** An integration harness, deliberately isolated from all Telegram classes. */
public final class NodeActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private EditText origin;
    private Button check;
    private TextView result;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroll = new ScrollView(this);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int padding = LayoutHelper.dp(this,24);
        layout.setPadding(padding, LayoutHelper.dp(this,32),padding,padding);
        ImageView mark=new ImageView(this);
        mark.setImageResource(R.mipmap.loom_next_launcher);
        layout.addView(mark, LayoutHelper.createLinear(this,92,92,Gravity.CENTER_HORIZONTAL,0,0,0,24));
        TextView title = new TextView(this);
        title.setText(R.string.title);
        title.setTextSize(28);
        title.setGravity(Gravity.CENTER_HORIZONTAL);
        title.setTypeface(android.graphics.Typeface.DEFAULT,android.graphics.Typeface.BOLD);
        layout.addView(title,LayoutHelper.createLinear(this,LayoutHelper.MATCH_PARENT,LayoutHelper.WRAP_CONTENT,Gravity.CENTER_HORIZONTAL,0,0,0,10));
        TextView notice = new TextView(this);
        notice.setText(R.string.notice);
        notice.setGravity(Gravity.CENTER_HORIZONTAL);
        notice.setTextSize(16);
        layout.addView(notice,LayoutHelper.createLinear(this,LayoutHelper.MATCH_PARENT,LayoutHelper.WRAP_CONTENT,Gravity.CENTER_HORIZONTAL,0,0,0,24));
        origin = new EditText(this);
        origin.setHint(R.string.hint);
        origin.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        origin.setSingleLine(true);
        layout.addView(origin,LayoutHelper.createLinear(this,LayoutHelper.MATCH_PARENT,56,Gravity.CENTER_HORIZONTAL,0,0,0,12));
        check = new Button(this);
        check.setText(R.string.check);
        layout.addView(check,LayoutHelper.createLinear(this,LayoutHelper.MATCH_PARENT,56,Gravity.CENTER_HORIZONTAL,0,0,0,18));
        result = new TextView(this);
        result.setText(R.string.unverified);
        result.setAccessibilityLiveRegion(TextView.ACCESSIBILITY_LIVE_REGION_POLITE);
        result.setTextIsSelectable(true);
        layout.addView(result,LayoutHelper.createLinear(this,LayoutHelper.MATCH_PARENT,LayoutHelper.WRAP_CONTENT,Gravity.CENTER_HORIZONTAL,0,0,0,0));
        scroll.addView(layout);
        setContentView(scroll);
        check.setOnClickListener(v -> request());
    }
    private void request() {
        String address = origin.getText().toString();
        check.setEnabled(false);
        result.setText(R.string.checking);
        worker.submit(() -> {
            try {
                JSONObject doc = new JSONObject(NodeTransport.fetchDiscovery(address));
                DiscoveryVerifier.Verified verified = DiscoveryVerifier.verify(address,
                        doc.getString("endpoint"), doc.getString("protocol"),
                        doc.getString("nodeId"), doc.getString("publicKey"), doc.getString("signature"));
                SharedPreferences pins = getSharedPreferences("loom_public_node_pins", MODE_PRIVATE);
                boolean pinned = DiscoveryVerifier.matchesPin(verified, pins.getString(verified.authority, null));
                NodeInfo info = new NodeInfo(NodeTransport.fetch(verified.endpoint));
                if (!verified.nodeId.equals(info.nodeId)) throw new SecurityException("Metadata identity mismatch");
                runOnUiThread(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    String summary = info.display() + "\n\n" + verified.fingerprint;
                    result.setText(getString(pinned ? R.string.pinned : R.string.not_pinned) + "\n\n" + summary);
                    if (pinned) { check.setEnabled(true); return; }
                    new AlertDialog.Builder(this).setTitle(R.string.confirm_pin)
                            .setMessage(getString(R.string.compare_fingerprint) + "\n\n" + verified.authority + "\n" + verified.fingerprint)
                            .setPositiveButton(R.string.trust_node, (dialog, which) -> {
                                if (pins.getString(verified.authority, null) != null) {
                                    result.setText(R.string.identity_changed);
                                    return;
                                }
                                boolean saved = pins.edit().putString(verified.authority, verified.nodeId).commit();
                                result.setText(getString(saved ? R.string.pinned : R.string.failed) + "\n\n" + summary);
                            }).setNegativeButton(android.R.string.cancel, null)
                            .setOnDismissListener(dialog -> check.setEnabled(true)).show();
                });
            } catch (SecurityException error) {
                runOnUiThread(() -> { if (!isDestroyed() && !isFinishing()) { result.setText(R.string.identity_changed); check.setEnabled(true); } });
            } catch (Exception error) {
                runOnUiThread(() -> { if (!isDestroyed() && !isFinishing()) { result.setText(R.string.failed); check.setEnabled(true); } });
            }
        });
    }
    @Override protected void onDestroy() { worker.shutdownNow(); super.onDestroy(); }
}
