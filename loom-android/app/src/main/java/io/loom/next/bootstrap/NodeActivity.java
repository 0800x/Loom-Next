package io.loom.next.bootstrap;

import io.loom.next.transport.NodeTransport;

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
            String message;
            try {
                NodeInfo info = new NodeInfo(NodeTransport.fetch(address));
                message = getString(R.string.unverified) + "\n\n" + info.display();
            } catch (Exception error) {
                message = getString(R.string.failed);
            }
            final String output = message;
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                result.setText(output);
                check.setEnabled(true);
            });
        });
    }
    @Override protected void onDestroy() { worker.shutdownNow(); super.onDestroy(); }
}
