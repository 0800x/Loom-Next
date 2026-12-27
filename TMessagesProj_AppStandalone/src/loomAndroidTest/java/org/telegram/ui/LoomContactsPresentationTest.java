package org.telegram.ui;

import android.content.Context;
import android.widget.FrameLayout;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.telegram.ui.Adapters.ContactsAdapter;
import org.telegram.ui.Cells.UserCell;
import org.telegram.ui.Cells.TextCell;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

/** Actual ContactsActivity/ContactsAdapter/UserCell presentation regression;
 * real account and Node acceptance are tested separately. */
@RunWith(AndroidJUnit4.class)
public class LoomContactsPresentationTest {
    @Test public void actualAdapterLocalFilterAndExplicitLookup() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            AtomicInteger remoteCalls = new AtomicInteger();
            ContactsActivity fragment = ContactsActivity.forLoom(new ContactsActivity.LoomContactsSource() {
                @Override public void refresh(ContactsActivity screen) { }
                @Override public void resolve(ContactsActivity screen, String exactAddress) { remoteCalls.incrementAndGet(); }
            });
            ContactsAdapter adapter = new ContactsAdapter(context, fragment, 1, false, null, null, 0);
            ContactsActivity.LoomContactRow alice = new ContactsActivity.LoomContactRow("@alice:example.org", "Alice", "conv_a", false);
            ContactsActivity.LoomContactRow bob = new ContactsActivity.LoomContactRow("@bob:example.org", "Bob", null, true);
            adapter.setLoomRows(Arrays.asList(alice, bob), "");
            assertEquals(2, adapter.getItemCount());
            adapter.filterLoomRows("Al");
            assertEquals(1, adapter.getItemCount());
            assertSame(alice, adapter.getItem(0));
            FrameLayout parent = new FrameLayout(context);
            RecyclerView.ViewHolder holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0));
            assertTrue(holder.itemView instanceof UserCell);
            adapter.onBindViewHolder(adapter.getSectionForPosition(0), adapter.getPositionInSectionForPosition(0), holder);
            assertEquals("Alice, @alice:example.org", holder.itemView.getContentDescription().toString());
            adapter.filterLoomRows("bob");
            assertEquals(1, adapter.getItemCount());
            assertSame(bob, adapter.getItem(0));
            assertFalse(adapter.isEnabled(holder, adapter.getSectionForPosition(0), adapter.getPositionInSectionForPosition(0)));
            adapter.filterLoomRows("@unknown:example.org");
            assertEquals(1, adapter.getItemCount());
            assertTrue(adapter.getItem(0) instanceof ContactsAdapter.LoomLookupRow);
            RecyclerView.ViewHolder lookup = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0));
            assertTrue(lookup.itemView instanceof TextCell);
            adapter.onBindViewHolder(adapter.getSectionForPosition(0), adapter.getPositionInSectionForPosition(0), lookup);
            assertTrue(lookup.itemView.getContentDescription().toString().contains("@unknown:example.org"));
            assertEquals(0, remoteCalls.get()); // typing/filtering cannot contact network
            assertFalse(ContactsActivity.isLoomLookupQuery("al"));
            assertFalse(ContactsActivity.isLoomLookupQuery("http://x"));
            assertTrue(ContactsActivity.isLoomLookupQuery("alice"));
            assertTrue(ContactsActivity.isLoomLookupQuery("@alice:example.org:17483"));
            adapter.clearLoomRows();
            assertEquals(0, adapter.getItemCount());
        });
    }
}
