package org.telegram.ui;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Genuine fragment construction and immutable pin-presentation guard;
 * actual row rendering and Node trust resolution belong to the E2E gate. */
@RunWith(AndroidJUnit4.class)
public class LoomPeerProfilePresentationTest {
    @Test public void actualProfileCannotReplacePinnedIdentity() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            ProfileActivity.LoomPeerProfile peer = new ProfileActivity.LoomPeerProfile(
                    "conv_real_fixture", "@alice:example.org", "Alice", "fp-verified-test", true);
            ProfileActivity fragment = ProfileActivity.forLoom(peer, (screen,id) -> fail("No message action before view click"));
            assertTrue(fragment.isLoomTransport());
            assertTrue(fragment.onFragmentCreate());
            assertTrue(fragment.showLoomPeer(new ProfileActivity.LoomPeerProfile(peer.conversationId, peer.address,
                    "Alice updated", peer.fingerprint, true)));
            assertFalse(fragment.showLoomPeer(new ProfileActivity.LoomPeerProfile(peer.conversationId, peer.address,
                    peer.displayName, "different-pin", true)));
            assertFalse(fragment.showLoomPeer(peer));
            try {
                new ProfileActivity.LoomPeerProfile(peer.conversationId, peer.address, peer.displayName, "", true);
                fail("missing fingerprint");
            } catch (IllegalArgumentException expected) { }
        });
    }
}
