package org.telegram.ui;

import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.telegram.messenger.R;
import org.telegram.ui.Components.ChatActivityEnterView;
import org.telegram.ui.Components.EmojiView;
import org.telegram.ui.Components.SizeNotifierFrameLayout;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.concurrent.atomic.AtomicReference;
import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.matcher.ViewMatchers.*;
import static org.hamcrest.Matchers.allOf;
import static org.junit.Assert.*;

/** Actual original local composer/EmojiView/ImageViewEmoji selection fixture.
 * No account enrollment, Telegram server, custom emoji, or send invocation. */
@RunWith(AndroidJUnit4.class)
public final class LoomEmojiPresentationTest {
    @Test public void actualUnicodePickerInsertsAtSelectionAndDeletesWholeEmoji()throws Exception {
        AtomicReference<ChatActivityEnterView> composerRef=new AtomicReference<>();
        try(ActivityScenario<LaunchActivity> app=ActivityScenario.launch(LaunchActivity.class)){
            app.onActivity(activity->{
                org.telegram.ui.ActionBar.Theme.createChatResources(activity,false);
                SizeNotifierFrameLayout root=new SizeNotifierFrameLayout(activity);root.setBackgroundColor(0xffeeeeee);root.setClickable(true);
                ChatActivityEnterView composer=ChatActivityEnterView.forLoom(activity,root,null,null,text->fail("Emoji selection must never send"));composerRef.set(composer);
                root.addView(composer,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));activity.addContentView(root,new FrameLayout.LayoutParams(-1,-1));
                assertEquals(View.GONE,composer.getLoomEmojiButton().getVisibility());
                composer.setLoomSendAllowed(true);composer.setLoomEmojiSupported(true);composer.getEditField().setText("ab");composer.getEditField().setSelection(1);
            });
            onView(allOf(withContentDescription(R.string.AccDescrEmojiButton),isDisplayed())).perform(click());
            app.onActivity(a->{ChatActivityEnterView composer=composerRef.get();assertTrue(composer.hasLoomEmojiPicker());assertEquals(EmojiView.class,composer.getLoomEmojiPicker().getClass());assertTrue(composer.getLoomEmojiPicker().isLoomUnicodeOnly());assertNotNull(composer.getLoomEmojiPicker().getLoomEmojiGrid());});
            // The actual bundled original glyph must finish decoding, not merely be a clickable blank cell.
            long deadline=android.os.SystemClock.elapsedRealtime()+15_000;boolean loaded=false;
            while(android.os.SystemClock.elapsedRealtime()<deadline){java.util.concurrent.atomic.AtomicBoolean ready=new java.util.concurrent.atomic.AtomicBoolean();app.onActivity(a->{android.view.ViewGroup grid=composerRef.get().getLoomEmojiPicker().getLoomEmojiGrid();for(int i=0;i<grid.getChildCount();i++){View v=grid.getChildAt(i);if(v instanceof EmojiView.ImageViewEmoji&&"😀".contentEquals(v.getContentDescription())){android.graphics.drawable.Drawable d=((EmojiView.ImageViewEmoji)v).getDrawable();ready.set(d instanceof org.telegram.messenger.Emoji.EmojiDrawable&&((org.telegram.messenger.Emoji.EmojiDrawable)d).isLoaded());}}});if(ready.get()){loaded=true;break;}Thread.sleep(150);}
            assertTrue("Actual bundled Unicode emoji artwork must load",loaded);
            onView(allOf(isAssignableFrom(EmojiView.ImageViewEmoji.class),withContentDescription("😀"),isDisplayed())).perform(click());
            app.onActivity(a->assertEquals("a😀b",composerRef.get().getLoomDraft()));
            onView(allOf(withContentDescription(R.string.AccDescrBackspace),isDisplayed())).perform(click());
            app.onActivity(a->{ChatActivityEnterView composer=composerRef.get();assertEquals("ab",composer.getLoomDraft());
                composer.getEditField().setText("a👨‍👩‍👧‍👦b");composer.getEditField().setSelection(composer.getEditField().length()-1);
                ChatActivityEnterView.deleteLoomUnicode(composer.getEditField());assertEquals("ab",composer.getLoomDraft());
                assertTrue(composer.closeLoomEmojiPicker());assertFalse(composer.hasLoomEmojiPicker());composer.setLoomEmojiSupported(false);assertEquals(View.GONE,composer.getLoomEmojiButton().getVisibility());composer.onDestroy();});
        }
    }
}
