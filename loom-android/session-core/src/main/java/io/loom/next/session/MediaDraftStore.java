package io.loom.next.session;

import android.content.Context;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import org.json.JSONObject;
import org.json.JSONArray;
import io.loom.next.auth.VerifiedFileAttachment;

/**
 * Durable, device-scoped file-transfer staging. The vault contains only
 * authenticated metadata (including the media key); separate app-private,
 * no-backup files contain independently encrypted media bytes, never plaintext.
 * Serialized process-wide operations reload the atomic vault before mutations,
 * allowing an activity/controller to restart without an old snapshot race.
 */
final class MediaDraftStore {
    static final class UncertainStage extends IOException {UncertainStage(){super("Encrypted file draft custody uncertain");}}
    static final int MAX_CLEAR_BYTES=8*1024*1024, MAX_DRAFTS=8;
    private static final int MAX_VAULT=512*1024, OVERHEAD=28;
    private static final Object LOCK=new Object();
    private final KeystoreVault vault;
    private final File directory;
    private final String node,account,device,identity;

    static final class Draft {
        final String id,conversation,name,caption,sha256,content,mime;
        final boolean photo,voice,music,video;
        final int durationMillis;
        final double[] waveform;
        final int width,height;
        final int clearBytes;
        final long createdAt;
        final boolean failed;
        private final JSONObject sealMetadata;
        Draft(JSONObject record)throws Exception{
            id=record.getString("id");conversation=record.getString("conversation");
            name=record.getString("name");caption=record.getString("caption");
            String kind=record.optString("kind","file");photo="image".equals(kind);voice="audio".equals(kind);music="music".equals(kind);video="video".equals(kind);
            if(!photo&&!voice&&!music&&!video&&!"file".equals(kind))throw new SecurityException("Unknown stored media kind");
            mime=photo?record.getString("mime"):null;width=photo||video?record.getInt("width"):0;height=photo||video?record.getInt("height"):0;
            if(photo&&(!"image/png".equals(mime)&&!"image/jpeg".equals(mime)||width<1||height<1||width>PhotoPreparation.MAX_SEND_DIMENSION||height>PhotoPreparation.MAX_SEND_DIMENSION))throw new SecurityException("Invalid normalized photo draft");
            clearBytes=record.getInt("clearBytes");sha256=record.getString("sha256");
            durationMillis=voice||music||video?record.getInt("durationMs"):0;waveform=voice||music?readWaveform(record.getJSONArray("waveform")):new double[0];
            if(voice)VerifiedFileAttachment.requireVoiceInfo(clearBytes,durationMillis,waveform);else if(music)VerifiedFileAttachment.requireMusicInfo(clearBytes,durationMillis,waveform);else if(video)VerifiedFileAttachment.requireVideoInfo(clearBytes,width,height,durationMillis);
            createdAt=record.getLong("createdAt");failed=record.optBoolean("failed",false);
            content=record.isNull("content")?null:record.getString("content");
            sealMetadata=new JSONObject(record.getJSONObject("sealed").toString());
        }
        // Internal media-crypto restoration only. Never return this to a UI.
        JSONObject vaultAuthenticatedSeal()throws Exception{return new JSONObject(sealMetadata.toString());}
    }

    MediaDraftStore(Context context,AccountApi.Session session)throws Exception{
        if(context==null||session==null)throw new IllegalArgumentException("Media custody context required");
        node=session.nodeId;account=session.accountId;device=session.deviceId;identity=session.identityId;
        String suffix=hex(MessageDigest.getInstance("SHA-256").digest(device.getBytes(StandardCharsets.UTF_8))).substring(0,32);
        vault=new KeystoreVault(context,"media-"+suffix,"LoomNextMediaDraftVault-v1:"+device,MAX_VAULT);
        File base=context.getApplicationContext().getNoBackupFilesDir().getCanonicalFile();
        directory=new File(base,"loom-media-"+suffix).getCanonicalFile();
        if(!base.equals(directory.getParentFile()))throw new SecurityException("Invalid media staging directory");
    }

    private static String hex(byte[] bytes){
        StringBuilder out=new StringBuilder(bytes.length*2);
        for(byte b:bytes)out.append(String.format(Locale.ROOT,"%02x",b&255));
        return out.toString();
    }
    private static String sha(byte[] bytes)throws Exception{return hex(MessageDigest.getInstance("SHA-256").digest(bytes));}
    private static void id(String id){
        if(id==null||!id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
            throw new IllegalArgumentException("Invalid transfer identifier");
    }
    private File path(String id)throws Exception{
        id(id);File file=new File(directory,id+".sealed").getCanonicalFile();
        if(!directory.equals(file.getParentFile()))throw new SecurityException("Invalid media file path");
        return file;
    }
    private JSONObject read()throws Exception{
        byte[] raw=vault.load();
        if(raw==null)return new JSONObject().put("v",4).put("node",node).put("account",account)
            .put("device",device).put("identity",identity).put("drafts",new JSONObject());
        try{
            JSONObject root=new JSONObject(new String(raw,StandardCharsets.UTF_8));
            if((root.getInt("v")!=1&&root.getInt("v")!=2&&root.getInt("v")!=3&&root.getInt("v")!=4)||!node.equals(root.getString("node"))||!account.equals(root.getString("account"))
               ||!device.equals(root.getString("device"))||!identity.equals(root.getString("identity")))
                throw new SecurityException("Media draft belongs to another account/device");
            JSONObject drafts=root.getJSONObject("drafts");
            if(drafts.length()>MAX_DRAFTS)throw new SecurityException("Media draft limit exceeded");
            return root;
        }finally{Arrays.fill(raw,(byte)0);}
    }
    private void save(JSONObject root)throws Exception{
        root.put("v",4);byte[] raw=root.toString().getBytes(StandardCharsets.UTF_8);
        try{
            if(raw.length>MAX_VAULT)throw new IOException("Media draft vault is full");
            vault.save(raw);
        }finally{Arrays.fill(raw,(byte)0);}
    }
    private static void checkDraft(String conversation,String name,String caption,int clearBytes,byte[] encrypted,JSONObject metadata)throws Exception{
        if(conversation==null||conversation.isEmpty()||conversation.length()>1024||name==null||name.isEmpty()||name.length()>200
           ||caption==null||caption.length()>4096||clearBytes<1||clearBytes>MAX_CLEAR_BYTES
           ||encrypted==null||encrypted.length!=clearBytes+OVERHEAD||metadata==null||metadata.toString().length()>2048)
            throw new IllegalArgumentException("Invalid bounded file draft");
    }
    private static double[] readWaveform(JSONArray array)throws Exception{
        if(array.length()>VerifiedFileAttachment.MAX_WAVEFORM)throw new SecurityException("Invalid voice draft waveform");
        double[] values=new double[array.length()];for(int i=0;i<values.length;i++){
            Object value=array.get(i);if(!(value instanceof Number))throw new SecurityException("Invalid voice draft sample");values[i]=((Number)value).doubleValue();
            if(!Double.isFinite(values[i])||values[i]<0||values[i]>1)throw new SecurityException("Invalid voice draft sample");
        }return values;
    }
    private static JSONArray waveformJson(double[] waveform)throws Exception{
        JSONArray json=new JSONArray();for(double value:waveform)json.put(value);return json;
    }
    void stageVoice(String id,String conversation,String name,int clearBytes,byte[] encrypted,JSONObject metadata,int durationMillis,double[] waveform)throws Exception{
        if(waveform==null)throw new IllegalArgumentException("Voice metadata required");
        stage(id,conversation,name,"",clearBytes,encrypted,metadata,null,0,0,durationMillis,waveform.clone(),false,false);
    }
    void stageMusic(String id,String conversation,String name,String caption,int clearBytes,byte[] encrypted,JSONObject metadata,int durationMillis)throws Exception{
        stage(id,conversation,name,caption,clearBytes,encrypted,metadata,null,0,0,durationMillis,new double[0],true,false);
    }
    void stageVideo(String id,String conversation,String name,String caption,int clearBytes,byte[] encrypted,JSONObject metadata,int width,int height,int durationMillis)throws Exception{
        stage(id,conversation,name,caption,clearBytes,encrypted,metadata,null,width,height,durationMillis,new double[0],false,true);
    }
    void stage(String id,String conversation,String name,String caption,int clearBytes,byte[] encrypted,JSONObject metadata)throws Exception{
        stage(id,conversation,name,caption,clearBytes,encrypted,metadata,null,0,0);
    }
    void stage(String id,String conversation,String name,String caption,int clearBytes,byte[] encrypted,JSONObject metadata,String mime,int width,int height)throws Exception{
        stage(id,conversation,name,caption,clearBytes,encrypted,metadata,mime,width,height,0,new double[0],false,false);
    }
    private void stage(String id,String conversation,String name,String caption,int clearBytes,byte[] encrypted,JSONObject metadata,String mime,int width,int height,int durationMillis,double[] waveform,boolean music,boolean video)throws Exception{
        boolean photo=mime!=null,voice=durationMillis!=0&&!music&&!video;
        if(video){if(photo||music||waveform.length!=0)throw new IllegalArgumentException("Invalid video draft");VerifiedFileAttachment.requireVideoInfo(clearBytes,width,height,durationMillis);}
        else if(music){if(photo||waveform.length!=0)throw new IllegalArgumentException("Invalid music draft");VerifiedFileAttachment.requireMusicInfo(clearBytes,durationMillis,waveform);}
        else if(voice){if(photo||!caption.isEmpty())throw new IllegalArgumentException("Invalid voice draft");VerifiedFileAttachment.requireVoiceInfo(clearBytes,durationMillis,waveform);}
        else if(waveform.length!=0)throw new IllegalArgumentException("Unexpected voice metadata");
        String kind=photo?"image":voice?"audio":music?"music":video?"video":"file";
        if(photo&&(!"image/png".equals(mime)&&!"image/jpeg".equals(mime)||width<1||height<1||width>PhotoPreparation.MAX_SEND_DIMENSION||height>PhotoPreparation.MAX_SEND_DIMENSION)||!photo&&!video&&(width!=0||height!=0))
            throw new IllegalArgumentException("Invalid photo draft metadata");
        checkDraft(conversation,name,caption,clearBytes,encrypted,metadata);id(id);
        synchronized(LOCK){
            JSONObject root=read(), drafts=root.getJSONObject("drafts");
            if(drafts.has(id))throw new SecurityException("Duplicate file draft");
            if(drafts.length()>=MAX_DRAFTS)throw new IOException("Too many pending file transfers");
            if(!directory.isDirectory()&&!directory.mkdirs())throw new IOException("Cannot create protected media staging");
            File target=path(id);
            if(target.exists())throw new SecurityException("Transfer ciphertext already exists");
            AtomicFile atomic=new AtomicFile(target);
            FileOutputStream out=null;boolean committed=false;
            try{
                out=atomic.startWrite();out.write(encrypted);atomic.finishWrite(out);out=null;
                String digest=sha(encrypted);
                MessageDigest readback=MessageDigest.getInstance("SHA-256");int count=0;
                try(FileInputStream in=atomic.openRead()){
                    byte[] block=new byte[8192];int n;
                    while((n=in.read(block))!=-1){count+=n;if(count>encrypted.length)throw new IOException("Staged ciphertext length changed");readback.update(block,0,n);}
                    Arrays.fill(block,(byte)0);
                }
                if(count!=encrypted.length||!digest.equals(hex(readback.digest())))throw new SecurityException("Staged ciphertext write was not verified");
                drafts.put(id,new JSONObject().put("id",id).put("conversation",conversation).put("name",name)
                    .put("caption",caption).put("clearBytes",clearBytes).put("sha256",digest)
                    .put("sealed",new JSONObject(metadata.toString())).put("content",JSONObject.NULL)
                    .put("createdAt",System.currentTimeMillis()).put("failed",false).put("kind",kind)
                    .put("mime",photo?mime:JSONObject.NULL).put("width",width).put("height",height)
                    .put("durationMs",durationMillis).put("waveform",waveformJson(waveform)));
                try{save(root);committed=true;}
                catch(Exception failure){
                    // Distinguish a definite failed save from a committed write
                    // whose readback was interrupted; preserve exact draft ID.
                    JSONObject actual;
                    try{actual=read().getJSONObject("drafts").optJSONObject(id);}
                    catch(Exception unreadable){throw new UncertainStage();}
                    if(actual==null)throw failure;
                    if(!conversation.equals(actual.getString("conversation"))||!digest.equals(actual.getString("sha256"))||clearBytes!=actual.getInt("clearBytes")||!kind.equals(actual.optString("kind","file"))||photo&&(!mime.equals(actual.optString("mime"))||width!=actual.optInt("width")||height!=actual.optInt("height"))||(voice||music)&&(durationMillis!=actual.optInt("durationMs")||!Arrays.equals(waveform,readWaveform(actual.getJSONArray("waveform"))))||video&&(width!=actual.optInt("width")||height!=actual.optInt("height")||durationMillis!=actual.optInt("durationMs")))
                        throw new SecurityException("Uncertain draft record differs");
                    committed=true;
                }
            }finally{
                if(out!=null)atomic.failWrite(out);
                if(!committed){
                    // A save may have committed before a readback/IO error. Never
                    // destroy ciphertext unless authenticated read proves no record.
                    try{if(!read().getJSONObject("drafts").has(id))atomic.delete();}catch(Exception ignored){}
                }
            }
        }
    }
    List<Draft> drafts()throws Exception{
        synchronized(LOCK){
            JSONObject drafts=read().getJSONObject("drafts");
            List<Draft> result=new ArrayList<>();
            Iterator<String> keys=drafts.keys();
            while(keys.hasNext()){
                String key=keys.next();id(key);Draft draft=new Draft(drafts.getJSONObject(key));
                if(!key.equals(draft.id)||draft.clearBytes<1||draft.clearBytes>MAX_CLEAR_BYTES||!draft.sha256.matches("[0-9a-f]{64}"))
                    throw new SecurityException("Invalid media draft record");
                result.add(draft);
            }
            return result;
        }
    }
    byte[] ciphertext(Draft draft)throws Exception{
        synchronized(LOCK){
            JSONObject fresh=read().getJSONObject("drafts").optJSONObject(draft.id);
            if(fresh==null||!draft.sha256.equals(fresh.getString("sha256"))||draft.clearBytes!=fresh.getInt("clearBytes"))
                throw new SecurityException("Stale file draft");
            int expected=draft.clearBytes+OVERHEAD;
            byte[] data=new byte[expected];boolean ok=false;
            try(FileInputStream in=new AtomicFile(path(draft.id)).openRead()){
                int offset=0;
                while(offset<data.length){int n=in.read(data,offset,data.length-offset);if(n<0)throw new IOException("Truncated staged ciphertext");if(n==0)continue;offset+=n;}
                if(in.read()!=-1||!draft.sha256.equals(sha(data)))throw new SecurityException("Staged ciphertext changed");
                ok=true;return data;
            }finally{if(!ok)Arrays.fill(data,(byte)0);}
        }
    }
    void uploaded(String id,String authenticatedContent)throws Exception{
        id(id);
        if(authenticatedContent==null||!authenticatedContent.startsWith(LoomContentProjection.PREFIX)||authenticatedContent.length()>65536)
            throw new IllegalArgumentException("Invalid uploaded attachment content");
        synchronized(LOCK){
            JSONObject root=read(),draft=root.getJSONObject("drafts").optJSONObject(id);
            if(draft==null)throw new SecurityException("Unknown file transfer");
            if(!draft.isNull("content")){
                if(!authenticatedContent.equals(draft.getString("content")))throw new SecurityException("Upload receipt changed");
                return;
            }
            draft.put("content",authenticatedContent).put("failed",false);save(root);
        }
    }
    void setFailed(String id,boolean failed)throws Exception{
        id(id);
        synchronized(LOCK){
            JSONObject root=read(),draft=root.getJSONObject("drafts").optJSONObject(id);
            if(draft==null)return;
            draft.put("failed",failed);save(root);
        }
    }
    /** Explicit discard of a failed pre-message upload, never a chat outbox row. */
    void discardFailed(String id)throws Exception{
        id(id);
        synchronized(LOCK){
            JSONObject root=read(),drafts=root.getJSONObject("drafts"),draft=drafts.optJSONObject(id);
            if(draft==null)return;
            if(!draft.optBoolean("failed",false))throw new SecurityException("Only a failed file draft may be discarded");
            drafts.remove(id);save(root);new AtomicFile(path(id)).delete();
        }
    }
    /** Call only after the immutable Direct-v1 message has been durably queued. */
    void complete(String id)throws Exception{
        id(id);
        synchronized(LOCK){
            JSONObject root=read(),drafts=root.getJSONObject("drafts");
            if(!drafts.has(id))return;
            if(drafts.getJSONObject(id).isNull("content"))throw new SecurityException("Uncommitted upload");
            drafts.remove(id);save(root);
            new AtomicFile(path(id)).delete();
        }
    }
    /** Remove only orphan encrypted files, after successfully reading the vault.
     * A vault error never causes a staged transfer to be deleted. */
    void cleanOrphans()throws Exception{
        synchronized(LOCK){
            JSONObject drafts=read().getJSONObject("drafts");
            File[] files=directory.listFiles();if(files==null)return;
            for(File file:files){
                String name=file.getName();
                if(!name.matches("[0-9a-f-]{36}\\.sealed(?:\\.new|\\.bak)?"))continue;
                String id=name.substring(0,36);
                try{id(id);}catch(IllegalArgumentException ignored){continue;}
                if(!drafts.has(id)&&directory.equals(file.getCanonicalFile().getParentFile()))new AtomicFile(path(id)).delete();
            }
        }
    }
}

