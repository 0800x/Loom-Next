package io.loom.next.session;

import io.loom.next.auth.LocationContentCodec;
import java.util.LinkedHashSet;
import org.json.JSONObject;

/** Session-local notification policy over already-authoritative authenticated
 * store rows ONLY. An initial catch-up never rings; unknown/legacy candidate,
 * hidden control, duplicate, visible, deleted, muted and own messages do not
 * produce OS notifications. No plaintext or address in its output. */
public final class ForegroundNotificationPolicy {
    private static final int LIMIT=4096;
    private final LinkedHashSet<String> seen=new LinkedHashSet<>(),liveSessions=new LinkedHashSet<>();
    private boolean armed;
    /** Invoke after successful authoritative catch-up for this enrollment only. */
    public synchronized void caughtUp(){armed=true;}
    public synchronized void reset(){armed=false;seen.clear();liveSessions.clear();}
    private static boolean remember(LinkedHashSet<String> set,String key){
        if(!set.add(key))return false;
        while(set.size()>LIMIT)set.remove(set.iterator().next());return true;
    }
    /** Caller passes the authenticated local row after its durable server event
     * has committed. Do not call with staged/quarantined events or legacy hints.
     * `visible` covers the actual current conversation rather than raw Activity
     * visibility. This policy supports foreground notifications only. */
    synchronized boolean shouldNotify(JSONObject row,boolean enabled,boolean foreground,boolean visible,boolean muted,boolean deleted){
        if(row==null||!"TEXT".equals(row.optString("type","TEXT"))||row.optBoolean("outgoing",true)||row.optLong("order",0)<=0)return false;
        String message=row.optString("messageId",""),conversation=row.optString("conversation",""),sender=row.optString("senderIdentity","");
        if(!message.matches("rmsg_[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")||conversation.isEmpty()||conversation.length()>512||sender.isEmpty())return false;
        if(!remember(seen,conversation+"\n"+message))return false;
        String wire=row.optString("text","");
        if(wire.startsWith(LoomContentProjection.PREFIX)){
            try{
                LocationContentCodec.Point point=LocationContentCodec.decode(wire);
                if(point!=null&&point.kind==LocationContentCodec.Kind.LIVE){
                    // A live location is a series, not a notification every update.
                    if(!remember(liveSessions,conversation+"\n"+sender+"\n"+point.sessionId())||point.stopped)return false;
                }
            }catch(RuntimeException malformed){return false;}
            String projection=LoomContentProjection.display(wire,"Attachment","Location","\u0000");if(projection==null||"\u0000".equals(projection))return false;
        }
        return armed&&enabled&&foreground&&!visible&&!muted&&!deleted&&"RECEIVED".equals(row.optString("status"));
    }
}
