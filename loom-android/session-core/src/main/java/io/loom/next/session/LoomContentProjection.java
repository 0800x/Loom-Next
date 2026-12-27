package io.loom.next.session;

import org.json.JSONObject;
import org.json.JSONTokener;

/** Display-only projection of original Loom content-v1. The authenticated raw
 * content remains in encrypted storage for deduplication; no attachment key,
 * capability URL or control frame is ever passed to the Telegram UI. */
public final class LoomContentProjection {
    public static final String PREFIX="\u2063loom.content.v1:";
    private LoomContentProjection(){}
    public static String encodeLiteral(String text)throws org.json.JSONException{
        if(text==null)throw new IllegalArgumentException("Missing text");
        // Match original Flutter's escaping of user text starting with content prefix.
        String normalized=io.loom.next.auth.DirectMessageCodec.trimDart(text);
        return normalized.startsWith(PREFIX)?PREFIX+new JSONObject().put("v",1).put("text",normalized).toString():text;
    }
    private static boolean boundedJson(String raw){
        int depth=0;boolean quoted=false,escaped=false;
        for(int i=0;i<raw.length();i++){
            char c=raw.charAt(i);
            if(quoted){
                if(escaped){escaped=false;continue;}
                if(c=='\\'){escaped=true;continue;}
                if(c=='"')quoted=false;
            }else if(c=='"'){quoted=true;}
            else if(c=='\''||c=='/'||c=='#'||c=='='||c==';')return false;
            else if(c=='{'||c=='['){if(++depth>24)return false;}
            else if(c=='}'||c==']'){if(--depth<0)return false;}
        }
        return !quoted&&depth==0;
    }
    /** null means an authenticated non-bubble control document. */
    public static String display(String wire,String attachmentLabel,String locationLabel,String unsupportedLabel){
        if(wire==null)return unsupportedLabel;
        if(!wire.startsWith(PREFIX))return wire;
        if(wire.length()>65536)return unsupportedLabel;
        try{
            String raw=wire.substring(PREFIX.length());
            if(!boundedJson(raw))return unsupportedLabel;
            JSONTokener tokener=new JSONTokener(raw);
            Object parsed=tokener.nextValue();
            if(!(parsed instanceof JSONObject)||tokener.nextClean()!=0)return unsupportedLabel;
            JSONObject content=(JSONObject)parsed;
            if(!Integer.valueOf(1).equals(content.opt("v"))||!(content.opt("text") instanceof String))return unsupportedLabel;
            String text=(String)content.opt("text");
            if(content.has("control")&&!content.isNull("control"))return null;
            boolean attachment=content.optJSONObject("attachment")!=null,location=content.optJSONObject("location")!=null;
            if(content.has("attachment")&&!content.isNull("attachment")&&!attachment)return unsupportedLabel;
            if(content.has("location")&&!content.isNull("location")&&!location)return unsupportedLabel;
            String extra=attachment?attachmentLabel:location?locationLabel:"";
            if(!extra.isEmpty())return text.isEmpty()?extra:text+"\n"+extra;
            return text.isEmpty()?unsupportedLabel:text;
        }catch(Exception e){return unsupportedLabel;}
    }
}
