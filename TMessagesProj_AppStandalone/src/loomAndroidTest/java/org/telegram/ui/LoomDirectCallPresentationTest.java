package org.telegram.ui;

import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.telegram.ui.Components.voip.AcceptDeclineView;
import org.telegram.ui.Components.voip.VoIPWindowView;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

/** Actual original foreground call presentation with recording callbacks, no real call/media claim. */
@RunWith(AndroidJUnit4.class)
public final class LoomDirectCallPresentationTest {
    private static VoIPFragment.LoomCallSnapshot state(long generation,VoIPFragment.LoomCallPhase phase,boolean microphone,boolean playout){
        boolean connected=phase==VoIPFragment.LoomCallPhase.CONNECTED;
        return new VoIPFragment.LoomCallSnapshot(generation,"conv-real","@alice:example.org","Alice",true,false,phase,microphone,false,playout,
                connected,false,connected,false,false,connected?"1234":null,connected?Arrays.asList("🐢","🦊","🐙"):null,
                connected?System.currentTimeMillis()-1000:0,"");
    }
    private static final class Recording implements VoIPFragment.LoomCallSource {
        final AtomicInteger answer=new AtomicInteger(),decline=new AtomicInteger(),end=new AtomicInteger(),mic=new AtomicInteger(),audio=new AtomicInteger(),close=new AtomicInteger();
        public void answer(long generation){answer.incrementAndGet();}
        public void decline(long generation){decline.incrementAndGet();}
        public void end(long generation){end.incrementAndGet();}
        public void setMicrophone(long generation,boolean enabled){assertTrue(enabled);mic.incrementAndGet();}
        public void setCamera(long generation,boolean enabled){fail("Unsupported camera called");}
        public void setPlayout(long generation,boolean enabled){assertTrue(enabled);audio.incrementAndGet();}
        public void setSpeaker(long generation,boolean enabled){fail("Unsupported speaker called");}
        public void closed(long generation){close.incrementAndGet();}
    }
    @Test public void actualUpstreamCallWindowExplicitAnswerDeclineAndNoOptimisticMedia(){
        try(ActivityScenario<LaunchActivity> scenario=ActivityScenario.launch(LaunchActivity.class)){
            scenario.onActivity(activity->{
                Recording recording=new Recording();
                VoIPFragment fragment=VoIPFragment.showLoom(activity,state(7,VoIPFragment.LoomCallPhase.INCOMING,false,false),recording);
                assertNotNull(fragment);assertSame(VoIPFragment.class,fragment.getClass());assertSame(fragment,VoIPFragment.getLoomInstance());assertNull(VoIPFragment.getInstance());
                VoIPWindowView window=fragment.getLoomWindow();assertNotNull(window);assertTrue(window.getParent()!=null);
                WindowManager.LayoutParams params=(WindowManager.LayoutParams)window.getLayoutParams();assertNotEquals(0,params.flags&WindowManager.LayoutParams.FLAG_SECURE);
                assertEquals(0,params.flags&(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED|WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON));
                AcceptDeclineView incoming=fragment.getLoomIncomingControls();assertEquals(View.VISIBLE,incoming.getVisibility());assertEquals(0,recording.answer.get());assertEquals(0,recording.mic.get());assertEquals(0,recording.audio.get());
                assertTrue(incoming.getAccessibilityNodeProvider().performAction(0,AccessibilityNodeInfo.ACTION_CLICK,null));assertEquals(1,recording.answer.get());
                incoming.getAccessibilityNodeProvider().performAction(0,AccessibilityNodeInfo.ACTION_CLICK,null);assertEquals(1,recording.answer.get()); // pending duplicate ignored
                fragment.updateLoomCall(state(6,VoIPFragment.LoomCallPhase.CONNECTED,false,false));assertEquals(VoIPFragment.LoomCallPhase.INCOMING,fragment.getLoomCallSnapshot().phase);
                fragment.updateLoomCall(state(7,VoIPFragment.LoomCallPhase.CONNECTED,false,false));assertEquals(View.GONE,incoming.getVisibility());
                assertEquals("1234",fragment.getLoomCallSnapshot().verificationDigits);assertEquals(0,recording.mic.get());assertEquals(0,recording.audio.get());
                View speaker=window.findViewWithTag("loom-call-speaker"),camera=window.findViewWithTag("loom-call-camera"),microphone=window.findViewWithTag("loom-call-microphone"),playout=window.findViewWithTag("loom-call-playout"),end=window.findViewWithTag("loom-call-end");
                assertEquals(View.GONE,speaker.getVisibility());assertEquals(View.GONE,camera.getVisibility());
                assertEquals(View.VISIBLE,microphone.getVisibility());assertEquals(View.VISIBLE,playout.getVisibility());
                microphone.performClick();assertEquals(1,recording.mic.get());assertFalse(fragment.getLoomCallSnapshot().microphone);
                fragment.finishLoomAction(7);playout.performClick();assertEquals(1,recording.audio.get());assertFalse(fragment.getLoomCallSnapshot().playout);
                assertTrue(end.isEnabled());end.performClick();assertEquals(1,recording.end.get()); // privacy hangup while control is pending
                fragment.updateLoomCall(state(7,VoIPFragment.LoomCallPhase.ENDING,false,false));fragment.updateLoomCall(state(7,VoIPFragment.LoomCallPhase.CONNECTED,true,true));
                assertEquals(VoIPFragment.LoomCallPhase.ENDING,fragment.getLoomCallSnapshot().phase); // no stale connected resurrection
                fragment.updateLoomCall(state(7,VoIPFragment.LoomCallPhase.ENDED,false,false));VoIPFragment.dismissLoom();assertNull(VoIPFragment.getLoomInstance());assertEquals(1,recording.close.get());
                Recording second=new Recording();VoIPFragment newCall=VoIPFragment.showLoom(activity,state(8,VoIPFragment.LoomCallPhase.INCOMING,false,false),second);assertNotNull(newCall);
                newCall.getLoomIncomingControls().getAccessibilityNodeProvider().performAction(1,AccessibilityNodeInfo.ACTION_CLICK,null);assertEquals(1,second.decline.get());assertEquals(0,second.answer.get());
                VoIPFragment.dismissLoom();assertEquals(1,second.close.get());
            });
        }finally{androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync(VoIPFragment::dismissLoom);}
    }
}
