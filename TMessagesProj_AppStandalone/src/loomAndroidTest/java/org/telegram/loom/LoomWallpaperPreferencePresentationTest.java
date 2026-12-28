package org.telegram.loom;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.telegram.ui.WallpapersListActivity;
import org.telegram.ui.Cells.WallpaperCell;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Actual original selector/cell callback + production nonsecret preference read/write,
 * without real user preference mutation. The real enrolled host route is separately exercised by LoomWallpaperE2E. */
@RunWith(AndroidJUnit4.class)
public class LoomWallpaperPreferencePresentationTest {
    @Test public void actualLocalSelectorSavesApprovedColorAndRecreatedSourceRestoresIt(){
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            Context target=InstrumentationRegistry.getInstrumentation().getTargetContext();
            String fixture="loom_wallpaper_fixture_"+java.util.UUID.randomUUID();
            Context context=new ContextWrapper(target){
                @Override public Context getApplicationContext(){return this;}
                @Override public SharedPreferences getSharedPreferences(String name,int mode){return target.getSharedPreferences(fixture,mode);}
            };
            try {
                LoomWallpaperPreference pref=new LoomWallpaperPreference(context);
                assertEquals(WallpapersListActivity.LOOM_WALLPAPER_DEFAULT,pref.read());
                int blue=0xffD3DFEA;
                WallpapersListActivity.LoomWallpaperSource source=new WallpapersListActivity.LoomWallpaperSource(){
                    @Override public int selectedWallpaper(){return pref.read();}
                    @Override public void selectWallpaper(WallpapersListActivity screen,int choice){assertTrue(pref.write(choice));screen.showLoomWallpaper(choice);}
                };
                WallpapersListActivity screen=WallpapersListActivity.forLoom(source);assertTrue(screen.onFragmentCreate());
                WallpaperCell cell=WallpaperCell.forLoom(target,choice->source.selectWallpaper(screen,choice));
                cell.setLoomWallpaper(0,blue,false);assertEquals(WallpapersListActivity.LOOM_WALLPAPER_DEFAULT,pref.read());
                cell.getChildAt(0).performClick();assertEquals(blue,pref.read());assertEquals(blue,screen.getLoomWallpaperChoice());
                assertFalse(pref.write(0xff010203));assertEquals(blue,pref.read());screen.onFragmentDestroy();
                LoomWallpaperPreference recreated=new LoomWallpaperPreference(context);
                WallpapersListActivity restored=WallpapersListActivity.forLoom(new WallpapersListActivity.LoomWallpaperSource(){
                    @Override public int selectedWallpaper(){return recreated.read();}
                    @Override public void selectWallpaper(WallpapersListActivity screen,int choice){fail("No implicit selection on recreate");}
                });
                assertTrue(restored.onFragmentCreate());assertEquals(blue,restored.getLoomWallpaperChoice());restored.onFragmentDestroy();
            }finally{target.deleteSharedPreferences(fixture);}
        });
    }
}
