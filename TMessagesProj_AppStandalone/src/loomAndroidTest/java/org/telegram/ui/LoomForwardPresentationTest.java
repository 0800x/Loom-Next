package org.telegram.ui;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.*;

/** Actual fragment and source-projection guard. Real forwarding and user clicks belong to the separate real Node E2E gate. */
@RunWith(AndroidJUnit4.class)
public class LoomForwardPresentationTest {
    @Test public void genuineSelectorRequiresVerifiedTargetAndExplicitPendingOutcome() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            DialogsActivity selector = DialogsActivity.forLoomForward("source", "message", new DialogsActivity.LoomForwardSource() {
                @Override public void refresh(DialogsActivity screen) {}
                @Override public void forwardConfirmed(DialogsActivity screen, String source, String row, String target) {
                    fail("No forward without explicit target and positive confirmation");
                }
                @Override public void closed(DialogsActivity screen) {}
            });
            assertTrue(selector.isLoomTransport()); assertTrue(selector.isLoomForwardMode());
            assertTrue(selector.onFragmentCreate());
            DialogsActivity.LoomForwardTarget source = new DialogsActivity.LoomForwardTarget("source","Source","@source:example.org");
            DialogsActivity.LoomForwardTarget target = new DialogsActivity.LoomForwardTarget("target","Target","@target:example.org");
            selector.showLoomForwardTargets(Arrays.asList(source,target),"");
            assertEquals(1,selector.getLoomForwardTargetCount());
            assertFalse(selector.finishLoomForward("source","message","target",true,""));
            try {
                selector.showLoomForwardTargets(Arrays.asList(target,target),"");
                fail("Duplicate eligible target accepted");
            } catch (IllegalArgumentException expected) {}
            assertEquals(1,selector.getLoomForwardTargetCount());
            selector.showLoomForwardTargets(Collections.emptyList(),"Unavailable");
            assertEquals(0,selector.getLoomForwardTargetCount());
            selector.onFragmentDestroy();
        });
    }
    @Test public void onlyActualConfirmedTextCanExposeForwardAndMarkerIsNotInferred() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            ChatActivity.LoomMessageRow queued = new ChatActivity.LoomMessageRow("queued","text",1,true,"",
                    null,false,null,ChatActivity.LoomDeliveryState.QUEUED,null,false,true);
            assertFalse(queued.canForward);
            ChatActivity.LoomMessageRow verified = new ChatActivity.LoomMessageRow("verified","text",1,true,"",
                    null,false,null,ChatActivity.LoomDeliveryState.SENT,null,true,true);
            assertTrue(verified.canForward); assertTrue(verified.forwarded);
            ChatActivity.LoomMessageRow textOnly = new ChatActivity.LoomMessageRow("old","Forwarded message",1,false,"");
            assertFalse(textOnly.canForward); assertFalse(textOnly.forwarded);
            ChatActivity.LoomAttachment attachment = new ChatActivity.LoomAttachment("fixture",1,ChatActivity.LoomAttachment.State.AVAILABLE,0,"");
            ChatActivity.LoomMessageRow media = new ChatActivity.LoomMessageRow("media","caption",1,false,"",
                    attachment,false,null,ChatActivity.LoomDeliveryState.NONE,null,false,true);
            assertFalse(media.canForward);
        });
    }
}
