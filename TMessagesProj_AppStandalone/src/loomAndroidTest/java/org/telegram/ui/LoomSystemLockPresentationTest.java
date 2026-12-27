package org.telegram.ui;

import android.view.View;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.telegram.ui.Components.PasscodeView;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

/** Actual PasscodeView local branch must be opaque by default and cannot self-accept or show Telegram keypad. */
@RunWith(AndroidJUnit4.class)
public class LoomSystemLockPresentationTest {
    @Test public void actualPasscodeViewRequiresExplicitSystemAuthAndCannotSelfUnlock() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            AtomicInteger calls = new AtomicInteger();
            PasscodeView view = PasscodeView.forLoom(InstrumentationRegistry.getInstrumentation().getTargetContext(),
                    null, lock -> calls.incrementAndGet());
            assertTrue(view.isLoomLockView());
            assertEquals(View.VISIBLE,view.getVisibility());
            assertFalse(view.getLoomUnlockButton().isEnabled());
            view.getLoomUnlockButton().performClick();
            assertEquals(0,calls.get());
            view.showLoomLocked("",false,true);
            assertTrue(view.getLoomUnlockButton().isEnabled());
            view.getLoomUnlockButton().performClick();
            assertEquals(1,calls.get());
            assertTrue(view.isLoomAuthenticating());
            view.getLoomUnlockButton().performClick();
            assertEquals(1,calls.get());
            view.dismiss();
            view.onShow(true,false);
            assertEquals(View.VISIBLE,view.getVisibility());
            assertEquals(1,calls.get());
            view.showLoomLocked("Canceled",false,true);
            assertTrue(view.getLoomUnlockButton().isEnabled());
            view.clearLoomLockSource();
            assertFalse(view.getLoomUnlockButton().isEnabled());
            assertEquals(View.VISIBLE,view.getVisibility());
        });
    }
}
