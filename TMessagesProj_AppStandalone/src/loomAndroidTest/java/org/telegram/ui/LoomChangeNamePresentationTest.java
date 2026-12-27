package org.telegram.ui;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.espresso.ViewInteraction;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.BaseFragment;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.Espresso.pressBack;
import static androidx.test.espresso.action.ViewActions.*;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.ViewMatchers.*;
import static org.hamcrest.Matchers.not;
import static org.junit.Assert.*;

/** Actual upstream presentation regression only; real profile persistence is
 * verified separately by the authentic Node E2E, not by this fake callback.
 * Run on a fresh isolated app fixture. */
@RunWith(AndroidJUnit4.class)
public class LoomChangeNamePresentationTest {
    private static ViewInteraction field() { return onView(withHint(R.string.loom_profile_display_name_label)); }
    private static ViewInteraction done() { return onView(withContentDescription(R.string.Done)); }
    private static BaseFragment top(LaunchActivity a) {
        return a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);
    }
    @Test public void actualNameEditorWaitsForConfirmationAndPreservesFailedDraft() {
        AtomicInteger submits=new AtomicInteger(),closes=new AtomicInteger();
        AtomicReference<String> request=new AtomicReference<>();
        AtomicReference<ChangeNameActivity> editorRef=new AtomicReference<>();
        try(ActivityScenario<LaunchActivity> app=ActivityScenario.launch(LaunchActivity.class)){
            app.onActivity(a->{
                ChangeNameActivity editor=ChangeNameActivity.forLoom("Original name",new ChangeNameActivity.LoomNameSource(){
                    @Override public void saveName(ChangeNameActivity screen,String name){request.set(name);submits.incrementAndGet();}
                    @Override public void closed(ChangeNameActivity screen){closes.incrementAndGet();}
                });
                editorRef.set(editor);
                assertTrue(a.actionBarLayout.presentFragment(editor,false,true,false,false));
                assertSame(editor,top(a));
            });
            ChangeNameActivity editor=editorRef.get();
            field().check(matches(withText("Original name")));
            field().perform(replaceText("   "),closeSoftKeyboard());done().perform(click());
            assertEquals(0,submits.get());
            onView(withText(R.string.loom_profile_name_invalid)).check(matches(isDisplayed()));
            field().perform(replaceText("نام نمایشی تازه"),closeSoftKeyboard());done().perform(click());
            assertEquals(1,submits.get());assertEquals("نام نمایشی تازه",request.get());
            assertEquals(0,closes.get());
            field().check(matches(not(isEnabled())));done().check(matches(not(isEnabled())));
            onView(withText(R.string.loom_profile_name_saving)).check(matches(isDisplayed()));
            pressBack();app.onActivity(a->assertSame(editor,top(a)));
            app.onActivity(a->editor.finishLoomSave(false,"Confirmed failure"));
            field().check(matches(isEnabled()));field().check(matches(withText("نام نمایشی تازه")));
            done().check(matches(isEnabled()));
            onView(withText("Confirmed failure")).check(matches(isDisplayed()));
            assertEquals(0,closes.get());
            done().perform(click());assertEquals(2,submits.get());
            app.onActivity(a->editor.finishLoomSave(true,null));
            // Real ActionBarLayout may destroy the fragment after its transition.
            long deadline=android.os.SystemClock.elapsedRealtime()+10_000L;
            while(closes.get()==0&&android.os.SystemClock.elapsedRealtime()<deadline)
                android.os.SystemClock.sleep(50L);
            assertEquals(1,closes.get());
            app.onActivity(a->assertNotSame(editor,top(a)));
        }
        assertEquals(1,closes.get());
    }
}
