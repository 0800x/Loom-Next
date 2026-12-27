/* SPDX-License-Identifier: GPL-3.0-only */
package org.telegram.loom;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.provider.MediaStore;
import io.loom.next.auth.VerifiedFileAttachment;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** Explicit local MediaStore audio-list query. No arbitrary provider, no paths,
 * no external metadata or album-art request, no permission lifetime extension. */
final class LoomLocalMusicPicker {
    static final int MAX_ROWS=256;
    static final class Track {
        final String token,name,title,artist;final Uri uri;final long size;final int duration;
        Track(Uri uri,String name,String title,String artist,long size,int duration){this.token=UUID.randomUUID().toString();this.uri=uri;this.name=name;this.title=title;this.artist=artist;this.size=size;this.duration=duration;}
    }
    static String permission(){return Build.VERSION.SDK_INT>=33?android.Manifest.permission.READ_MEDIA_AUDIO:android.Manifest.permission.READ_EXTERNAL_STORAGE;}
    static List<Track> query(ContentResolver resolver,CancellationSignal signal){
        Uri collection=MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        String[] columns={MediaStore.Audio.Media._ID,MediaStore.Audio.Media.DISPLAY_NAME,MediaStore.Audio.Media.TITLE,MediaStore.Audio.Media.ARTIST,MediaStore.Audio.Media.SIZE,MediaStore.Audio.Media.DURATION};
        String selection=MediaStore.Audio.Media.IS_MUSIC+" != 0 AND "+MediaStore.Audio.Media.SIZE+" > 0 AND "+MediaStore.Audio.Media.SIZE+" <= ? AND "+MediaStore.Audio.Media.DURATION+" > 0 AND "+MediaStore.Audio.Media.DURATION+" <= ?";
        String[] args={String.valueOf(VerifiedFileAttachment.MAX_MUSIC_BYTES),String.valueOf(VerifiedFileAttachment.MAX_MUSIC_MS)};
        Cursor cursor;
        if(Build.VERSION.SDK_INT>=26){Bundle q=new Bundle();q.putString(ContentResolver.QUERY_ARG_SQL_SELECTION,selection);q.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,args);q.putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS,new String[]{MediaStore.Audio.Media.TITLE,MediaStore.Audio.Media._ID});q.putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION,ContentResolver.QUERY_SORT_DIRECTION_ASCENDING);q.putInt(ContentResolver.QUERY_ARG_LIMIT,MAX_ROWS);cursor=resolver.query(collection,columns,q,signal);}
        else cursor=resolver.query(collection,columns,selection,args,MediaStore.Audio.Media.TITLE+" ASC, "+MediaStore.Audio.Media._ID+" ASC",signal);
        ArrayList<Track> rows=new ArrayList<>();try(Cursor c=cursor){if(c==null)return Collections.emptyList();
            // Bound traversed rows even when provider ignores query limit or filters.
            for(int scanned=0;scanned<MAX_ROWS&&c.moveToNext();scanned++){signal.throwIfCanceled();long id=c.getLong(0),size=c.getLong(4),duration=c.getLong(5);if(id<=0||size<=0||size>VerifiedFileAttachment.MAX_MUSIC_BYTES||duration<=0||duration>VerifiedFileAttachment.MAX_MUSIC_MS)continue;
                String rawName=c.getString(1);String name;try{name=VerifiedFileAttachment.sanitizeName(rawName==null?"music":rawName);}catch(SecurityException invalid){continue;}String title=tag(c.getString(2));if(title.isEmpty())title=name;String artist=tag(c.getString(3));if("<unknown>".equalsIgnoreCase(artist))artist="";
                rows.add(new Track(ContentUris.withAppendedId(collection,id),name,title,artist,size,(int)duration));
            }
        }return Collections.unmodifiableList(rows);
    }
    static String tag(String raw){if(raw==null)return "";StringBuilder safe=new StringBuilder();for(int i=0;i<raw.length()&&safe.length()<200;){int cp=raw.codePointAt(i);i+=Character.charCount(cp);int t=Character.getType(cp);if(t==Character.CONTROL||t==Character.FORMAT||t==Character.SURROGATE||t==Character.LINE_SEPARATOR||t==Character.PARAGRAPH_SEPARATOR)continue;if(safe.length()+Character.charCount(cp)>200)break;safe.appendCodePoint(cp);}return safe.toString().trim();}
}
