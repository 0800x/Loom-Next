package io.loom.next.bootstrap;

import io.loom.next.transport.NodeTransport;
import io.loom.next.identity.DiscoveryVerifier;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import org.json.JSONObject;

import android.app.Activity;
import android.os.Bundle;
import android.text.InputType;
import android.view.ViewGroup;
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
        int padding = Math.round(24 * getResources().getDisplayMetrics().density);
        layout.setPadding(padding, padding, padding, padding);
        TextView title = new TextView(this);
        title.setText(R.string.title);
        title.setTextSize(28);
        layout.addView(title);
        TextView notice = new TextView(this);
        notice.setText(R.string.notice);
        layout.addView(notice);
        origin = new EditText(this);
        origin.setHint(R.string.hint);
        origin.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        origin.setSingleLine(true);
        layout.addView(origin, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        check = new Button(this);
        check.setText(R.string.check);
        layout.addView(check);
        result = new TextView(this);
        result.setText(R.string.unverified);
        result.setAccessibilityLiveRegion(TextView.ACCESSIBILITY_LIVE_REGION_POLITE);
        result.setTextIsSelectable(true);
        layout.addView(result);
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
