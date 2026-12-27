package io.loom.next.ui;

import org.junit.Test;
import static org.junit.Assert.*;

public class LoomMessengerModelsTest {
    @Test public void unreadCannotBecomeNegative(){
        LoomMessengerView.Chat c=new LoomMessengerView.Chat("c1","Alice",null,0,-12);
        assertEquals(0,c.unreadCount);
        assertEquals("",c.preview);
        assertEquals("c1",c.id);
    }
    @Test public void messageKeepsControllerProvidedStatusAndPersian(){
        String body="سلام، خوبی؟";
        LoomMessengerView.Message m=new LoomMessengerView.Message("m1",body,1000,true,LoomMessengerView.Status.QUEUED);
        assertEquals(body,m.text);
        assertEquals(LoomMessengerView.Status.QUEUED,m.status);
        assertTrue(m.outgoing);
        assertEquals(1000,m.epochMillis);
    }
    @Test(expected=NullPointerException.class) public void messageRejectsMissingStatus(){
        new LoomMessengerView.Message("m1","Example",0,false,null);
    }
}
