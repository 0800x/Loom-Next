package io.loom.next.session;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class LoomContactProjectionTest {
    @Test public void onlyPersistedPinsAreVisibleAndDuplicatesDoNotBecomeContacts()throws Exception{
        JSONObject alice=new JSONObject().put("address","@alice:node.test").put("identity","real-pinned-alice");
        JSONObject bob=new JSONObject().put("address","@bob:node.test").put("identity","real-pinned-bob");
        List<JSONObject> pins=Arrays.asList(alice,bob,alice);
        List<JSONObject> conversations=Arrays.asList(
            new JSONObject().put("peer","@alice:node.test").put("id","conv_a").put("title","Alice\u202e"),
            new JSONObject().put("peer","@not-pinned:node.test").put("id","conv_c").put("title","Not pinned"));
        List<LoomMessengerCoordinator.ContactRow> rows=LoomContactProjection.project(pins,conversations,
                new HashSet<>(Collections.singletonList("@bob:node.test")));
        assertEquals(2,rows.size());
        LoomMessengerCoordinator.ContactRow a=null,b=null;
        for(LoomMessengerCoordinator.ContactRow row:rows){if(row.address.equals("@alice:node.test"))a=row;if(row.address.equals("@bob:node.test"))b=row;}
        assertNotNull(a);assertEquals("Alice",a.displayName);assertEquals("conv_a",a.conversationId);assertFalse(a.blocked);
        assertNotNull(b);assertEquals("@bob:node.test",b.displayName);assertNull(b.conversationId);assertTrue(b.blocked);
    }
    @Test public void noPinsProducesNoFabricatedPhonebookEntries(){
        assertTrue(LoomContactProjection.project(Collections.emptyList(),Collections.emptyList(),Collections.emptySet()).isEmpty());
    }
}
