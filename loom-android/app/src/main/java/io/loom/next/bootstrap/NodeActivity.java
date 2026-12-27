package io.loom.next.bootstrap;

import io.loom.next.transport.NodeTransport;
import io.loom.next.identity.DiscoveryVerifier;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import org.json.JSONObject;

import android.app.Activity;
import android.os.Bundle;
import io.loom.next.ui.LoomOnboardingView;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** An integration harness, deliberately isolated from all Telegram classes. */
public final class NodeActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private LoomOnboardingView view;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        view=new LoomOnboardingView(this,new LoomOnboardingView.Delegate(){
            @Override public void checkNode(String address){request(address);}
            @Override public void submitAccount(String username,char[] password,boolean register,String displayName){
                // Defensive only: this build never opens the credential gate.
                Arrays.fill(password,'\0');
                view.closeAccountGate();view.setBusy(false);view.showStatus(getString(R.string.loom_account_locked));
            }
        });
        setContentView(view);
        view.showStatus(getString(R.string.loom_account_locked));
    }
    private void request(String address) {
        view.showStatus(getString(R.string.checking));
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
                    String summary = info.display() + "\n\n" + verified.fingerprint + "\n\n" + getString(R.string.loom_account_locked);
                    view.showStatus(getString(pinned ? R.string.pinned : R.string.not_pinned) + "\n\n" + summary);
                    if (pinned) { view.setBusy(false); return; }
                    new AlertDialog.Builder(this).setTitle(R.string.confirm_pin)
                            .setMessage(getString(R.string.compare_fingerprint) + "\n\n" + verified.authority + "\n" + verified.fingerprint)
                            .setPositiveButton(R.string.trust_node, (dialog, which) -> {
                                if (pins.getString(verified.authority, null) != null) {
                                    view.showStatus(getString(R.string.identity_changed));
                                    return;
                                }
                                boolean saved = pins.edit().putString(verified.authority, verified.nodeId).commit();
                                view.showStatus(getString(saved ? R.string.pinned : R.string.failed) + "\n\n" + summary);
                            }).setNegativeButton(android.R.string.cancel, null)
                            .setOnDismissListener(dialog -> view.setBusy(false)).show();
                });
            } catch (SecurityException error) {
                runOnUiThread(() -> { if (!isDestroyed() && !isFinishing()) { view.showStatus(getString(R.string.identity_changed)); view.setBusy(false); } });
            } catch (Exception error) {
                runOnUiThread(() -> { if (!isDestroyed() && !isFinishing()) { view.showStatus(getString(R.string.failed)); view.setBusy(false); } });
            }
        });
    }
    @Override protected void onDestroy() { worker.shutdownNow(); super.onDestroy(); }
}
