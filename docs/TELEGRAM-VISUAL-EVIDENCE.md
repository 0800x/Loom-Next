# Actual Telegram-derived visual acceptance evidence

This is a test-only companion to the existing genuine Android/Node E2E gate.
It does not replace the exact test, encrypted message/file interoperability,
cold-start and off-node packet counters, signing, or ARM64 equivalence checks.

Only the isolated disposable Node and freshly cleared Android test package are
used. Setup and account-form screenshots are captured from actual LoginActivity
with every visible editable field empty, before entering any credentials. No
recovery, password-filled, identity fingerprint or real user account screenshots
are captured. Settings is captured before entering the
recovery-word flow. The production app retains FLAG_SECURE; only Android
instrumentation briefly lifts and verifies/restores it for seven safe synthetic
screens (setup, account, contacts, dialogs, chat, drawer, settings). The captured files remain in the test app's private directory until
the exact successful E2E extracts them with run-as.

Each PNG is paired with metadata created on device, containing only:
- exact genuine top fragment class;
- expected actual visible header/form role (actual empty LoginActivity
  input for setup/account, original ActionBar title in contacts/chats/dialogs,
  actual drawer profile address view, actual settings name view);
- screenshot pixel dimensions, visible header rectangle and status-bar boundary;
- SHA-256 of the PNG, plus the count of verified-empty visible inputs on
  setup/account (zero on other screens).

No name, address, fingerprint, credentials or message text is included in the
metadata. The visible anchor is checked for visibility, unclipped geometry,
correct expected title/selector and status-bar separation. The screenshot
capture refuses a different foreground activity/window. The shell still
requires all exact AndroidJUnitRunner success markers before extraction.

`scripts/verify-telegram-visuals.py` independently decodes the real PNGs,
checks bounded dimensions, PNG chunk CRC, exact hash/runtime metadata,
nonblank screen and header pixel contrast, full opacity, no duplicate image
and stable same-emulator geometry. This is correlated evidence, not OCR or
a complete subjective visual review. Its synthetic unit fixtures are temporary
parser tests only, never represented as screenshots or preview evidence.

The exact acceptance artifact includes the seven `loom-ci-*.png` files only
if the earlier job steps succeed, alongside the `loom-ci-*.json` runtime
metadata and `visual-validation.json`. Screenshots are not included in the
public downloadable preview APK artifact. Failed E2E publishes no screenshots.

Local verification on the overlay: all 13 synthetic validator tests pass
(including RGB/RGBA and all five PNG filters, corrupt CRC, blank screen/header,
duplicate, bad hash, missing/forged metadata, clipped header, geometry change,
missing empty-login-field proof).
Shell and workflow syntax checked. Actual Android screenshot pixels must still
be inspected from the successful exact commit's acceptance artifact.


## Merge into the newest genuine E2E

The full Java source in this overlay is based on ac14 and shows the previous
four capture call sites; **do not overwrite newer LoginActivity/ContactsActivity
or reply/profile test changes with it**. Copy the capture helper from
`docs/visual-capture-helper.java.txt` in place of the old `captureScreen`
method, add the imports listed below, and insert all seven calls at their
actual safe screen checkpoints. The shell/validator intentionally fails if
any role is absent.

Additional Java imports (keep existing ones):
```java
import android.graphics.Rect;
import android.view.ViewGroup;
import android.widget.EditText;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
```

Actual setup and account form calls, before filling any username, display name
or password (the setup endpoint itself is blank):
```java
fragment(app,LoginActivity.class);
captureScreen(app,"setup",LoginActivity.class,"setup-node-field",null,
        withHint(R.string.loom_node_address));
// Enter disposable endpoint, verify, trust, and if needed choose Create account.
fragment(app,LoginActivity.class);
captureScreen(app,"account",LoginActivity.class,"account-username-field",null,
        withHint(R.string.loom_username));
// Now enter the synthetic account credentials, never capture a filled form.
```
If actual LoginActivity uses a custom-drawn title/hint rather than Android's
TextView hint, use the actual visible outlined input/FAB/title selector for
the role. The helper also independently asserts all visible EditTexts empty
before and immediately ahead of the capture. Do not waive that assertion.

After establishing the pinned peer, open the real ContactsActivity in the
non-search known-contact list state and assert its actual upstream UserCell
for the known test peer visible before capture:
```java
fragment(app,ContactsActivity.class);
visible(isAssignableFrom(org.telegram.ui.Cells.UserCell.class));
// Keep your existing exact known-pinned-peer assertion here.
captureScreen(app,"contacts",ContactsActivity.class,"contacts-title",
        org.telegram.messenger.LocaleController.getString(org.telegram.messenger.R.string.NewMessageTitle),null);
```
The actual Loom ContactsActivity overlay uses NewMessageTitle. Capture after
returning from search so its genuine title is visible.

The existing four calls from the overlay remain:
```java
captureScreen(app,"settings",SettingsActivity.class,"settings-display-name",null,withText("Loom Android CI Renamed")); // before recovery
captureScreen(app,"dialogs",DialogsActivity.class,"dialogs-title",
        InstrumentationRegistry.getInstrumentation().getTargetContext().getString(R.string.loom_welcome),null);
captureScreen(app,"drawer",DialogsActivity.class,"drawer-address",null,
        org.hamcrest.Matchers.allOf(withText(nativeAddress),isDescendantOfA(isAssignableFrom(org.telegram.ui.Cells.DrawerProfileCell.class))));
captureScreen(app,"chat",ChatActivity.class,"chat-title",PEER_NAME,null);
```
