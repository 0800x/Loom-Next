package org.telegram.ui;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

/** Actual original NotificationsSettingsActivity local source lifecycle.
 * Runtime notification/permission effects remain in the separate OS instrumentation gate. */
@RunWith(AndroidJUnit4.class)
public class LoomNotificationSettingsPresentationTest {
    @Test public void actualNotificationSettingsRequireHostConfirmedOptInAndDoNotRequestOnOpen() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            AtomicInteger refresh=new AtomicInteger(), closed=new AtomicInteger();
            NotificationsSettingsActivity.LoomNotificationState off=
                new NotificationsSettingsActivity.LoomNotificationState(false,false,false,true,false,"");
            NotificationsSettingsActivity screen=NotificationsSettingsActivity.forLoom(new NotificationsSettingsActivity.LoomNotificationsSource(){
                @Override public NotificationsSettingsActivity.LoomNotificationState snapshot(){return off;}
                @Override public void refresh(NotificationsSettingsActivity screen){refresh.incrementAndGet();}
                @Override public void setEnabled(NotificationsSettingsActivity screen,boolean enabled){fail("No permission or opt-in without user click");}
                @Override public void openSystemSettings(NotificationsSettingsActivity screen){fail("No automatic system settings");}
                @Override public void closed(NotificationsSettingsActivity screen){closed.incrementAndGet();}
            });
            assertTrue(screen.isLoomTransport()); assertTrue(screen.onFragmentCreate());
            assertSame(off,screen.getLoomNotificationState());
            assertEquals(0,refresh.get());
            NotificationsSettingsActivity.LoomNotificationState waiting=
                new NotificationsSettingsActivity.LoomNotificationState(true,false,false,true,true,"Android notifications unavailable");
            screen.showLoomNotificationState(waiting);
            assertTrue(screen.getLoomNotificationState().optedIn);
            assertFalse(screen.getLoomNotificationState().effective);
            try {
                new NotificationsSettingsActivity.LoomNotificationState(false,true,false,true,false,"");
                fail("Effective without opt-in");
            }catch(IllegalArgumentException expected){}
            screen.onFragmentDestroy(); assertEquals(1,closed.get());
            screen.showLoomNotificationState(waiting); assertNull(screen.getLoomNotificationState());
        });
    }
}
