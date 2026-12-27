package org.telegram.ui;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.*;

/** Presentation fixture only; real membership effects and explicit click path are covered by the real Node group device gate. */
@RunWith(AndroidJUnit4.class)
public class LoomGroupProfilePresentationTest {
    private static ProfileActivity.LoomGroupMember member(String id, String token, boolean current, boolean known, boolean remove) {
        return new ProfileActivity.LoomGroupMember(id, token, known ? "@fixture:example.org" : null,
                known ? "identity-fingerprint-fixture" : null, known ? "device-fingerprint-fixture" : null,
                "mls-signature-fingerprint-" + id, current ? "Owner" : "Member", current, known, remove);
    }
    private static ProfileActivity.LoomGroupProfile profile(String group, long epoch, long revision, boolean active,
            boolean add, String pending, java.util.List<ProfileActivity.LoomGroupMember> members) {
        return new ProfileActivity.LoomGroupProfile(group, "Fixture MLS conversation", epoch, revision,
                "Owner", active, add, "Ready", pending, members);
    }
    @Test public void actualRosterProfileRejectsStaleAndForeignCheckpointWithoutMutation() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            ProfileActivity.LoomGroupMember owner = member("self", null, true, true, true);
            ProfileActivity.LoomGroupMember unknown = member("other", "opaque-target", false, false, true);
            assertFalse(owner.canRemove);
            assertNull(unknown.address);
            assertNull(unknown.identityFingerprint);
            assertNull(unknown.deviceFingerprint);
            assertTrue(unknown.canRemove);
            assertNotNull(unknown.mlsFingerprint);
            ArrayList<ProfileActivity.LoomGroupMember> list = new ArrayList<>(Arrays.asList(owner, unknown));
            ProfileActivity.LoomGroupProfile first = profile("group-fixture", 3, 5, true, true, "", list);
            list.clear();
            assertEquals(2, first.members.size());
            ProfileActivity fragment = ProfileActivity.forLoomGroup(first, new ProfileActivity.LoomGroupSource() {
                @Override public void refresh(ProfileActivity screen, String group) { fail("Unexpected refresh"); }
                @Override public void addMember(ProfileActivity screen, String group) { fail("No action without UI"); }
                @Override public void retryMembership(ProfileActivity screen, String group) { fail("No action without UI"); }
                @Override public void prepareRemoval(ProfileActivity screen, String group, String token) { fail("No action without UI"); }
                @Override public void confirmRemoval(ProfileActivity screen, String group, String token) { fail("No action without UI"); }
            });
            assertTrue(fragment.isLoomTransport());
            assertTrue(fragment.onFragmentCreate());
            assertFalse(fragment.showLoomGroup(profile("different-fixture", 4, 6, true, true, "", first.members)));
            assertFalse(fragment.confirmLoomGroupRemoval(first.group, 2, 4, "expired", unknown));
            assertTrue(fragment.showLoomGroup(profile(first.group, 4, 6, true, false, "Awaiting receipt", first.members)));
            assertFalse(fragment.showLoomGroup(first));
            assertFalse(fragment.confirmLoomGroupRemoval(first.group, 3, 5, "old", unknown));
            try {
                profile(first.group, 4, 6, true, false, "", Arrays.asList(owner, owner));
                fail("Duplicate member accepted");
            } catch (IllegalArgumentException expected) { }
            assertFalse(profile(first.group, 4, 6, false, true, "", Collections.emptyList()).canAdd);
            fragment.onFragmentDestroy();
        });
    }
}
