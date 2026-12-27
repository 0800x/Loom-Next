package io.loom.next.session;

import io.loom.next.auth.DirectMessageCodec;
import org.json.JSONObject;
import java.util.Objects;

/**
 * Reply IDs are Node metadata, not client IDs or UI row identifiers. Loom
 * 0.10.18/0.10.19 same-node delivery uses msg_UUID for the sender's row,
 * fevt_UUID for routing, and rmsg_UUID for the recipient's row. Only the
 * prefix changes; this allows resolution of the signed remote reply ID to
 * a known, authenticated local counterpart. Never resolve by quote text.
 */
final class LoomReplyBinding {
    private static final String UUID="[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private LoomReplyBinding(){}
    static boolean isServerId(String id){return id!=null&&id.matches("(?:msg_|rmsg_)"+UUID);}
    static String suffix(String id){return isServerId(id)?id.substring(id.indexOf('_')+1):null;}
    static String alias(String id){
        if(!isServerId(id))return null;
        return (id.startsWith("msg_")?"rmsg_":"msg_")+suffix(id);
    }
    static boolean sameServerMessage(String a,String b){
        String key=suffix(a);return key!=null&&key.equals(suffix(b));
    }
    static boolean eligible(JSONObject row)throws org.json.JSONException{
        if(row==null||!isServerId(row.optString("messageId",null))||row.optLong("order",0)<1)return false;
        String status=row.optString("status");
        return "SENT".equals(status)||"DELIVERED".equals(status)||"READ".equals(status)||"RECEIVED".equals(status);
    }
    /** A row saved in the authenticated vault was verified before insertion.
     * Check that its inspected signed envelope is the same one as the stored
     * verified sender/signature; legacy rows may lack the redundant replyId. */
    static DirectMessageCodec.Header authenticatedHeader(JSONObject row)throws org.json.JSONException{
        DirectMessageCodec.Header h=DirectMessageCodec.inspect(row.getString("ciphertext"));
        if(!h.senderIdentityId.equals(row.getString("senderIdentity"))||!h.signature.equals(row.getString("signature")))
            throw new SecurityException("Stored reply envelope binding mismatch");
        if(row.has("replyId")&&!Objects.equals(h.replyToMessageId,row.isNull("replyId")?null:row.getString("replyId")))
            throw new SecurityException("Stored reply ID differs from signed envelope");
        return h;
    }
    static boolean targetPrecedes(JSONObject reply,JSONObject candidate)throws org.json.JSONException{
        long replyOrder=reply.optLong("order",0),targetOrder=candidate.optLong("order",0);
        // Durable outgoing unsent replies have no server order yet. Their
        // target must already have a confirmed server order.
        return targetOrder>0&&(replyOrder>targetOrder||(replyOrder==0&&reply.getBoolean("outgoing")));
    }
}
