package org.telegram.ui;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.telegram.ui.Cells.ChatMessageCell;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

/** Presentation-only regression checks. Not a substitute for real SAF/Node E2E. */
@RunWith(AndroidJUnit4.class)
public class LoomAttachmentPresentationTest {
    @Test public void metadataAndRecycledCellCannotLeakStaleAction() {
        final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            ChatActivity.LoomAttachment file = new ChatActivity.LoomAttachment(
                    "گزارش\u202e/\\\n.pdf", 1024, ChatActivity.LoomAttachment.State.AVAILABLE, -1, "");
            assertEquals("گزارش.pdf", file.displayName);
            assertTrue(file.canDownload());
            assertEquals(1024, file.sizeBytes);
            assertEquals(file.displayName, new ChatActivity.LoomAttachmentDraft(file.displayName, 1024, false).displayName);
            assertEquals(-1L, new ChatActivity.LoomAttachmentDraft(file.displayName, -1, false).sizeBytes);
            assertNull(new ChatActivity.LoomMessageRow("m0", "text", 0, true, "").attachment);
            AtomicInteger exports = new AtomicInteger();
            ChatMessageCell cell = ChatMessageCell.forLoom(context, null);
            cell.setLoomMessage("caption", 0, false, "", file, exports::incrementAndGet);
            assertTrue(cell.getContentDescription().toString().contains(file.displayName));
            assertTrue(cell.getContentDescription().toString().contains("caption"));
            assertTrue(cell.isClickable());
            cell.performClick();
            assertEquals(1, exports.get());
            ChatActivity.LoomAttachment pending = new ChatActivity.LoomAttachment("pending.bin", 32,
                    ChatActivity.LoomAttachment.State.TRANSFERRING, 17, "");
            assertFalse(pending.canDownload());
            cell.setLoomMessage("", 0, false, "", pending, exports::incrementAndGet);
            assertFalse(cell.isClickable());
            assertFalse(cell.hasOnClickListeners());
            assertTrue(cell.getContentDescription().toString().contains("17%"));
            cell.setLoomText("new text", 0, false, "");
            assertFalse(cell.isClickable());
            assertFalse(cell.hasOnClickListeners());
            assertEquals("new text", cell.getContentDescription().toString());
            cell.performClick();
            assertEquals(1, exports.get());
        });
    }

    @Test public void invalidDtoRejectedAndDefaultSourceFailClosed() {
        try {
            new ChatActivity.LoomAttachment("f", -1, ChatActivity.LoomAttachment.State.AVAILABLE, 0, "");
            fail("negative file size");
        } catch (IllegalArgumentException expected) { }
        try {
            new ChatActivity.LoomAttachment("f", 0, ChatActivity.LoomAttachment.State.AVAILABLE, 101, "");
            fail("invalid progress");
        } catch (IllegalArgumentException expected) { }
        ChatActivity.LoomChatSource source = new ChatActivity.LoomChatSource() {
            @Override public void refresh(ChatActivity screen, String id) { }
            @Override public void sendText(ChatActivity screen, String id, String text) { }
            @Override public void closed(ChatActivity screen, String id) { }
        };
        assertFalse(source.supportsAttachments(null, "conversation"));
    }
}
