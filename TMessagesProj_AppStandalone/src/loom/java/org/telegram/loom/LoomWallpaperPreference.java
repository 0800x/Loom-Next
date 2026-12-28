package org.telegram.loom;

import android.content.Context;
import android.content.SharedPreferences;
import org.telegram.ui.WallpapersListActivity;

/** App-owned, nonsecret local UI preference. No account IDs, paths, URLs, media or Node request. */
final class LoomWallpaperPreference {
    private static final String FILE="loom_local_appearance", KEY="wallpaper_choice";
    private final SharedPreferences preferences;
    private int committedChoice;
    LoomWallpaperPreference(Context context){preferences=context.getApplicationContext().getSharedPreferences(FILE,Context.MODE_PRIVATE);committedChoice=readStored();}
    private int readStored(){
        try{int choice=preferences.getInt(KEY,WallpapersListActivity.LOOM_WALLPAPER_DEFAULT);
            return WallpapersListActivity.isLoomWallpaperChoice(choice)?choice:WallpapersListActivity.LOOM_WALLPAPER_DEFAULT;
        }catch(RuntimeException invalid){return WallpapersListActivity.LOOM_WALLPAPER_DEFAULT;}
    }
    synchronized int read(){return committedChoice;}
    synchronized boolean write(int choice){
        if(!WallpapersListActivity.isLoomWallpaperChoice(choice))return false;
        if(choice==committedChoice)return true;
        try{if(preferences.edit().putInt(KEY,choice).commit()){committedChoice=choice;return true;}}
        catch(RuntimeException failure){}
        // SharedPreferences can update memory before a failed disk commit.
        // Restore the last acknowledged value and never render a failed write.
        try{preferences.edit().putInt(KEY,committedChoice).commit();}catch(RuntimeException ignored){}
        return false;
    }
}
