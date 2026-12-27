package org.telegram.ui;

import android.content.Context;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.telegram.ui.Adapters.DialogsAdapter;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

/** Actual upstream adapter regression, synthetic test-only snapshots.
 * Not a substitute for real Node data and navigation acceptance. */
@RunWith(AndroidJUnit4.class)
public class LoomDialogsAdapterTest {
    @Test public void genuineAdapterPreservesOpaqueIdentityAndDiffUpdates() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            DialogsActivity fragment = DialogsActivity.forLoom(new DialogsActivity.LoomDialogsSource() {
                @Override public CharSequence title() { return "Loom"; }
                @Override public CharSequence status() { return ""; }
                @Override public void refresh(DialogsActivity screen) { }
                @Override public void requestSearch(DialogsActivity screen) { }
                @Override public void openConversation(DialogsActivity screen, String id) { }
                @Override public void closed(DialogsActivity screen) { }
            });
            DialogsAdapter adapter = new DialogsAdapter(fragment, context, DialogsActivity.DIALOGS_TYPE_DEFAULT,
                    0, false, new ArrayList<Long>(), 0, null);
            // Equal Java hashes and equal avatar seeds are deliberately not interchangeable.
            assertEquals("Aa".hashCode(), "BB".hashCode());
            DialogsActivity.LoomDialogRow first = new DialogsActivity.LoomDialogRow(
                    "Aa", 17, "Alice", "old", 100, 1, -1);
            DialogsActivity.LoomDialogRow second = new DialogsActivity.LoomDialogRow(
                    "BB", 17, "Bob", "second", 101, 0, -1);
            adapter.setLoomRows(Arrays.asList(first, second));
            assertTrue(adapter.hasStableIds());
            long a = adapter.getItemId(0), b = adapter.getItemId(1);
            assertNotEquals(a, b);
            assertEquals(first.id, adapter.getLoomRow(0).id);
            AtomicInteger updates = new AtomicInteger();
            adapter.registerAdapterDataObserver(new RecyclerView.AdapterDataObserver() {
                @Override public void onItemRangeChanged(int positionStart, int itemCount, Object payload) {
                    updates.addAndGet(itemCount);
                }
            });
            DialogsActivity.LoomDialogRow updated = new DialogsActivity.LoomDialogRow(
                    first.id, 17, "Alice", "changed", 102, 3, 1);
            adapter.setLoomRows(Arrays.asList(second, updated));
            assertEquals(b, adapter.getItemId(0));
            assertEquals(a, adapter.getItemId(1));
            assertEquals("changed", adapter.getLoomRow(1).preview);
            assertTrue(updates.get() > 0);
            try {
                adapter.setLoomRows(Arrays.asList(first, first));
                fail("duplicate opaque identity");
            } catch (IllegalArgumentException expected) { }
            assertEquals(2, adapter.getItemCount());
            adapter.clearLoomRows();
            assertEquals(0, adapter.getItemCount());
            assertNull(adapter.getLoomRow(0));
        });
    }
}
