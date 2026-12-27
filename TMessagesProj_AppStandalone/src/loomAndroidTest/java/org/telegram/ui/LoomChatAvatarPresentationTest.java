package org.telegram.ui;

import android.content.Context;
import android.view.View;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.telegram.ui.Components.ChatAvatarContainer;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

/** Actual native ChatAvatarContainer local geometry and trust-gated action.
 * The genuine Node E2E supplies the verified identity. */
@RunWith(AndroidJUnit4.class)
public class LoomChatAvatarPresentationTest {
    @Test public void actualHeaderIsNoninteractiveUntilFreshPeerProjection() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            AtomicInteger opens = new AtomicInteger();
            ChatAvatarContainer header = ChatAvatarContainer.forLoom(context, null, opens::incrementAndGet);
            assertTrue(header.isLoomPresentation());
            assertNull(header.getSharedMediaPreloader());
            assertNull(header.getAvatarImageView()); // no remote BackupImageView
            header.setLoomPeer("Conversation", "", false);
            header.setLoomStatus("Verifying");
            assertFalse(header.isClickable());
            header.performClick();
            assertEquals(0, opens.get());

            header.setLoomPeer("Alice", "@alice:example.org", true);
            header.setLoomStatus("");
            assertTrue(header.isClickable());
            assertTrue(header.hasVisibleAvatar());
            assertEquals("Alice, @alice:example.org", header.getContentDescription().toString());
            header.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(80, View.MeasureSpec.EXACTLY));
            header.layout(0, 0, 400, 80);
            header.performClick();
            assertEquals(1, opens.get());
            header.onDestroy();
            assertFalse(header.isClickable());
            header.performClick();
            assertEquals(1, opens.get());
        });
    }
}
