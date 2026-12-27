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
    /** Original Flutter forwards are a fresh independently encrypted text
     * document carrying only a boolean flag. Never copy a reply target,
     * capability, location, control, or claimed original author. */
    public static String encodeForward(String verifiedSource)throws org.json.JSONException{
        String text=forwardableText(verifiedSource);
        if(text==null)throw new SecurityException("Authenticated text-only forward source required");
        return PREFIX+new JSONObject().put("v",1).put("text",text).put("forwarded",true).toString();
    }
    public static String forwardableText(String wire){
        if(wire==null||wire.length()>65536)return null;
        String text=wire;
        if(wire.startsWith(PREFIX))try{
            JSONObject content=parseContent(wire);if(content==null)return null;
            if(content.has("attachment")||content.has("location")||content.has("control"))return null;
            java.util.Iterator<String> keys=content.keys();while(keys.hasNext()){
                String k=keys.next();if(!k.equals("v")&&!k.equals("text")&&!k.equals("reply")&&!k.equals("forwarded"))return null;
            }
            if(content.has("forwarded")&&!(content.opt("forwarded") instanceof Boolean))return null;
            text=content.getString("text");
        }catch(Exception invalid){return null;}
        String normalized=io.loom.next.auth.DirectMessageCodec.trimDart(text);
        if(normalized.isEmpty()||normalized.length()>32000||normalized.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>32000)return null;
        return normalized;
    }
    public static boolean isForwardedText(String wire){
        if(wire==null||!wire.startsWith(PREFIX)||forwardableText(wire)==null)return false;
        try{JSONObject content=parseContent(wire);return content!=null&&Boolean.TRUE.equals(content.opt("forwarded"));}catch(Exception invalid){return false;}
    }
    /** Exact original Flutter quote content: the E2EE envelope's signed
     * replyToMessageId independently binds the real server target. */
    public static String encodeReply(String text,String clientId,String excerpt,String sender)throws org.json.JSONException{
        if(text==null||clientId==null||clientId.isEmpty()||clientId.length()>256||sender==null||sender.isEmpty()||sender.length()>512)
            throw new IllegalArgumentException("Invalid verified reply target");
        String normalized=io.loom.next.auth.DirectMessageCodec.trimDart(text);
        if(normalized.isEmpty()||normalized.length()>32000)throw new IllegalArgumentException("Invalid reply text");
        String bounded=boundedExcerpt(excerpt);
        return PREFIX+new JSONObject().put("v",1).put("text",normalized)
            .put("reply",new JSONObject().put("clientId",clientId).put("text",bounded).put("sender",sender)).toString();
    }
    static String boundedExcerpt(String text){
        if(text==null)return "";
        int end=Math.min(text.length(),1024);
        if(end>0&&Character.isHighSurrogate(text.charAt(end-1)))end--;
        return text.substring(0,end);
    }
    /**
     * Optional content-v1 reply metadata can be checked against the locally
     * authenticated target, but the sender-provided text is NEVER displayed.
     * Header-only messages from an older client remain interoperable.
     */
    static boolean replyMatches(String raw,String clientId,String sender){
        if(raw==null)return false;
        if(!raw.startsWith(PREFIX))return true;
        try{
            JSONObject content=parseContent(raw);
            if(content==null)return false;
            if(!content.has("reply")||content.isNull("reply"))return true;
            JSONObject reply=content.optJSONObject("reply");
            if(reply==null||!(reply.opt("text") instanceof String)||((String)reply.opt("text")).length()>1024)return false;
            return clientId.equals(reply.opt("clientId"))&&sender.equals(reply.opt("sender"));
        }catch(Exception invalid){return false;}
    }
    /** Local authenticated row only: never copy structured attachment fields,
     * URLs, keys, control operations or supplied fallback quote text. */
    static String quotePreview(String wire,String authority,String attachmentLabel,String locationLabel,String unsupportedLabel){
        if(wire!=null&&wire.startsWith(PREFIX)){
            try(io.loom.next.auth.VerifiedFileAttachment file=io.loom.next.auth.VerifiedFileAttachment.parse(wire,authority)){
                String caption=io.loom.next.auth.DirectMessageCodec.trimDart(file.caption());
                return boundedExcerpt(caption.isEmpty()?attachmentLabel+" "+file.name():caption);
            }catch(RuntimeException ignored){}
        }
        String projected=display(wire,attachmentLabel,locationLabel,unsupportedLabel);
        if(projected==null)return null;
        return boundedExcerpt(projected);
    }
    private static JSONObject parseContent(String wire)throws org.json.JSONException{
        if(wire==null||!wire.startsWith(PREFIX)||wire.length()>65536)return null;
        String raw=wire.substring(PREFIX.length());
        if(!boundedJson(raw))return null;
        JSONTokener tokener=new JSONTokener(raw);Object parsed=tokener.nextValue();
        if(!(parsed instanceof JSONObject)||tokener.nextClean()!=0)return null;
        JSONObject content=(JSONObject)parsed;
        return Integer.valueOf(1).equals(content.opt("v"))&&content.opt("text") instanceof String?content:null;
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
            JSONObject content=parseContent(wire);
            if(content==null)return unsupportedLabel;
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
