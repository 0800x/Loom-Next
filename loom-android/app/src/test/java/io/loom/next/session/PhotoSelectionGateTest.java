package io.loom.next.session;
import org.junit.Test;
import static org.junit.Assert.*;
public class PhotoSelectionGateTest {
    @Test public void canceledBeforeWorkerCannotOpenProvider(){
        PhotoSelectionGate gate=new PhotoSelectionGate();gate.reserve("old");
        assertTrue(gate.cancel(new String("old")));assertFalse(gate.matches("old"));
    }
    @Test public void staleCancelCannotAffectReplacement(){
        PhotoSelectionGate gate=new PhotoSelectionGate();gate.reserve("old");assertEquals("old",gate.clear());gate.reserve("new");
        assertFalse(gate.cancel("old"));assertFalse(gate.matches("old"));assertTrue(gate.matches("new"));assertTrue(gate.cancel("new"));
    }
}
