package org.telegram.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.telegram.ui.Cells.WallpaperCell;
import org.telegram.ui.Components.SizeNotifierFrameLayout;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

/** Actual original local wallpaper cell and static background, no Telegram RPC or gradient JNI. */
@RunWith(AndroidJUnit4.class)
public class LoomWallpaperPresentationTest {
    @Test public void actualLocalWallpaperPaletteAndBundledPatternHaveBoundedStaticRendering(){
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
            int upstreamBlue=0xffD3DFEA;
            assertTrue(WallpapersListActivity.isLoomWallpaperChoice(upstreamBlue));
            assertFalse(WallpapersListActivity.isLoomWallpaperChoice(0xff010203));
            AtomicInteger clicked=new AtomicInteger(-1);
            WallpaperCell cell=WallpaperCell.forLoom(context,clicked::set);
            cell.setParams(3,true,true);cell.setLoomWallpaper(0,upstreamBlue,true);
            assertTrue(cell.getChildAt(0).isSelected());
            cell.getChildAt(0).performClick();assertEquals(upstreamBlue,clicked.get());
            cell.setLoomWallpaper(0,null,false);cell.getChildAt(0).performClick();assertEquals(upstreamBlue,clicked.get());
            Drawable pattern=WallpapersListActivity.createLoomWallpaper(context,WallpapersListActivity.LOOM_WALLPAPER_PATTERN);
            assertTrue("Actual bundled SVG must rasterize",pattern instanceof BitmapDrawable);
            Bitmap bitmap=((BitmapDrawable)pattern).getBitmap();assertFalse(bitmap.isMutable());
            assertTrue((long)bitmap.getWidth()*bitmap.getHeight()<=600_000L);
            Drawable solid=WallpapersListActivity.createLoomWallpaper(context,upstreamBlue);
            assertEquals(upstreamBlue,((ColorDrawable)solid).getColor());
            SizeNotifierFrameLayout root=new SizeNotifierFrameLayout(context);
            root.setLoomStaticWallpaper(pattern);assertSame(pattern,root.getBackgroundImage());
            root.setLoomStaticWallpaper(solid);assertSame(solid,root.getBackgroundImage());
            AtomicInteger closed=new AtomicInteger();
            WallpapersListActivity screen=WallpapersListActivity.forLoom(new WallpapersListActivity.LoomWallpaperSource(){
                @Override public int selectedWallpaper(){return upstreamBlue;}
                @Override public void selectWallpaper(WallpapersListActivity screen,int choice){fail("No selection without user click");}
                @Override public void closed(WallpapersListActivity screen){closed.incrementAndGet();}
            });
            assertTrue(screen.isLoomTransport());assertTrue(screen.onFragmentCreate());
            screen.showLoomWallpaper(WallpapersListActivity.LOOM_WALLPAPER_PATTERN);assertEquals(WallpapersListActivity.LOOM_WALLPAPER_PATTERN,screen.getLoomWallpaperChoice());
            screen.onFragmentDestroy();assertEquals(1,closed.get());
        });
    }
}
