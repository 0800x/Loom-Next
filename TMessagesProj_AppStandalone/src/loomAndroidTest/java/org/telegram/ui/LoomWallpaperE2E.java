package org.telegram.ui;

import android.content.Context;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.DialogCell;
import org.telegram.ui.Cells.DrawerActionCell;
import org.telegram.ui.Cells.WallpaperCell;
import org.telegram.ui.Components.SizeNotifierFrameLayout;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import static androidx.test.espresso.Espresso.pressBack;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.matcher.ViewMatchers.*;
import static org.hamcrest.Matchers.allOf;
import static org.junit.Assert.*;

/** Real enrolled host: actual original Settings/wallpaper cells, durable local
 * choice and real chat background. No fake node or programmatic source selection. */
public final class LoomWallpaperE2E {
    private LoomWallpaperE2E(){}
    private static Context context(){return InstrumentationRegistry.getInstrumentation().getTargetContext();}
    private static BaseFragment top(LaunchActivity a){java.util.List<BaseFragment> stack=a.actionBarLayout.getFragmentStack();assertFalse(stack.isEmpty());return stack.get(stack.size()-1);}
    private static void fragment(ActivityScenario<LaunchActivity> app,Class<?> expected)throws Exception{LoomTelegramEndToEndTest.fragment(app,expected);}
    private static RecyclerView list(View v){if(v instanceof RecyclerView)return (RecyclerView)v;if(v instanceof ViewGroup){ViewGroup g=(ViewGroup)v;for(int i=0;i<g.getChildCount();i++){RecyclerView child=list(g.getChildAt(i));if(child!=null)return child;}}return null;}
    private static boolean shown(View v,String expected,boolean desc){
        CharSequence value=desc?v.getContentDescription():v instanceof TextView?((TextView)v).getText():null;
        Rect bounds=new Rect();if(value!=null&&expected.contentEquals(value)&&v.isShown()&&v.getGlobalVisibleRect(bounds)&&bounds.width()>0&&bounds.height()>0)return true;
        if(v instanceof ViewGroup){ViewGroup group=(ViewGroup)v;for(int i=0;i<group.getChildCount();i++)if(shown(group.getChildAt(i),expected,desc))return true;}return false;
    }
    /** Scroll the actual current original RecyclerView until the exact visible
     * localized row/cell label is present, then the actual Espresso touch clicks it. */
    private static void scrollToVisible(ActivityScenario<LaunchActivity> app,Class<?> expected,String label,boolean desc)throws Exception {
        AtomicInteger position=new AtomicInteger();long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);
        while(System.nanoTime()<end){AtomicBoolean found=new AtomicBoolean();app.onActivity(a->{BaseFragment current=top(a);assertEquals(expected,current.getClass());RecyclerView recycler=list(current.getFragmentView());assertNotNull(recycler);assertNotNull(recycler.getAdapter());if(shown(recycler,label,desc)){found.set(true);return;}int next=position.getAndIncrement();if(next>=recycler.getAdapter().getItemCount())throw new AssertionError("Exact local wallpaper row missing from original adapter");recycler.scrollToPosition(next);});if(found.get())return;Thread.sleep(150);}
        throw new AssertionError("Exact local wallpaper row not visible within deadline");
    }
    private static int selection(ActivityScenario<LaunchActivity> app){AtomicInteger choice=new AtomicInteger();app.onActivity(a->{BaseFragment current=top(a);assertEquals(WallpapersListActivity.class,current.getClass());WallpapersListActivity screen=(WallpapersListActivity)current;assertNotNull(screen.getLoomWallpaperList());choice.set(screen.getLoomWallpaperChoice());});return choice.get();}
    private static void pick(ActivityScenario<LaunchActivity> app,int choice)throws Exception {
        String label=WallpapersListActivity.loomWallpaperLabel(context(),choice).toString();
        scrollToVisible(app,WallpapersListActivity.class,label,true);
        LoomTelegramEndToEndTest.visible(allOf(withContentDescription(label),isDescendantOfA(isAssignableFrom(WallpaperCell.class)))).perform(click());
        assertEquals(choice,selection(app));
        LoomTelegramEndToEndTest.visible(allOf(withContentDescription(label),isDescendantOfA(isAssignableFrom(WallpaperCell.class)),isSelected()));
    }
    private static void openWallpaper(ActivityScenario<LaunchActivity> app)throws Exception {
        String title=context().getString(org.telegram.messenger.R.string.ChatBackground);scrollToVisible(app,SettingsActivity.class,title,false);
        LoomTelegramEndToEndTest.visible(withText(org.telegram.messenger.R.string.ChatBackground)).perform(click());fragment(app,WallpapersListActivity.class);
    }
    static void openSettings(ActivityScenario<LaunchActivity> app)throws Exception {
        fragment(app,DialogsActivity.class);
        LoomTelegramEndToEndTest.visible(withContentDescription(org.telegram.messenger.R.string.AccDescrOpenMenu)).perform(click());
        LoomTelegramEndToEndTest.visible(allOf(withText(org.telegram.messenger.R.string.Settings),isDescendantOfA(isAssignableFrom(DrawerActionCell.class)))).perform(click());fragment(app,SettingsActivity.class);
    }
    private static void openChatAndCheckPattern(ActivityScenario<LaunchActivity> app)throws Exception{
        fragment(app,DialogsActivity.class);LoomTelegramEndToEndTest.visible(isAssignableFrom(DialogCell.class)).perform(click());fragment(app,ChatActivity.class);
        app.onActivity(a->{BaseFragment current=top(a);assertEquals(ChatActivity.class,current.getClass());assertTrue(current.getFragmentView() instanceof SizeNotifierFrameLayout);SizeNotifierFrameLayout root=(SizeNotifierFrameLayout)current.getFragmentView();assertTrue("Actual chat must display the verified local bundled pattern",root.getBackgroundImage() instanceof BitmapDrawable);BitmapDrawable d=(BitmapDrawable)root.getBackgroundImage();assertFalse(d.getBitmap().isMutable());assertTrue((long)d.getBitmap().getWidth()*d.getBitmap().getHeight()<=600000);});
    }
    public static void saveAndRecreate(ActivityScenario<LaunchActivity> app)throws Exception{
        fragment(app,SettingsActivity.class);openWallpaper(app);int prior=selection(app);
        AtomicInteger color=new AtomicInteger();app.onActivity(a->color.set(Theme.isCurrentThemeDark()?0xff1D2D3C:0xffD3DFEA));
        pick(app,color.get());pick(app,WallpapersListActivity.LOOM_WALLPAPER_PATTERN);
        pressBack();fragment(app,SettingsActivity.class);pressBack();fragment(app,DialogsActivity.class);openChatAndCheckPattern(app);
        app.recreate();fragment(app,DialogsActivity.class);openChatAndCheckPattern(app);pressBack();fragment(app,DialogsActivity.class);
        openSettings(app);openWallpaper(app);assertEquals(WallpapersListActivity.LOOM_WALLPAPER_PATTERN,selection(app));
        String selected=WallpapersListActivity.loomWallpaperLabel(context(),WallpapersListActivity.LOOM_WALLPAPER_PATTERN).toString();
        scrollToVisible(app,WallpapersListActivity.class,selected,true);LoomTelegramEndToEndTest.visible(allOf(withContentDescription(selected),isDescendantOfA(isAssignableFrom(WallpaperCell.class)),isSelected()));
        pick(app,prior);pressBack();fragment(app,SettingsActivity.class);
    }
}
