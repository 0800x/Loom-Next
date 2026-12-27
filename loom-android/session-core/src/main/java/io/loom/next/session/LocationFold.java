/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;

import io.loom.next.auth.DirectMessageCodec;
import io.loom.next.auth.LocationContentCodec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.json.JSONObject;

/** Rebuild the stable live-location projection from the existing authenticated encrypted direct
 * history after every revision/restart; no second mutable writer, GPS access, network or UI.
 * Only actual authoritative message rows (positive server order + valid server IDs) contribute. */
final class LocationFold {
    private static final long FUTURE_SKEW_MS=5*60*1000L,STALE_MS=75000L;
    private static final int MAX_ROWS=4096;
    enum Status { STATIC, FORWARDED_SNAPSHOT, UNKNOWN, ACTIVE, STALE, STOPPED, EXPIRED }
    static final class Anchor {
        final String rowId,senderAddress,positionRowId;final long anchorServerOrder,anchorServerTime,latestServerOrder,positionServerTime,reportedAtMillis,expiresAtMillis;
        final double latitude,longitude;final Status status;final String caption;
        private Anchor(Row anchor,Row latest,Row position,long expiry,Status status){rowId=anchor.id;senderAddress=anchor.senderAddress;positionRowId=position.id;anchorServerOrder=anchor.order;anchorServerTime=anchor.serverTime;latestServerOrder=latest.order;positionServerTime=position.serverTime;reportedAtMillis=position.point.atMillis;expiresAtMillis=expiry;latitude=position.point.latitude;longitude=position.point.longitude;caption=position.point.caption();this.status=status;}
        @Override public String toString(){return "LocationAnchor[private]";}
    }
    static final class Result {
        final List<Anchor> anchors;final Set<String> suppressedRowIds,invalidRowIds;
        private Result(List<Anchor> anchors,Set<String> suppressed,Set<String> invalid){this.anchors=Collections.unmodifiableList(new ArrayList<>(anchors));suppressedRowIds=Collections.unmodifiableSet(new HashSet<>(suppressed));invalidRowIds=Collections.unmodifiableSet(new HashSet<>(invalid));}
        @Override public String toString(){return "LocationProjection[private]";}
    }
    private static final class Row {
        final String id,identity,senderAddress;final long order,serverTime;final LocationContentCodec.Point point;
        private Row(String id,String identity,String senderAddress,long order,long serverTime,LocationContentCodec.Point point){this.id=id;this.identity=identity;this.senderAddress=senderAddress;this.order=order;this.serverTime=serverTime;this.point=point;}
    }
    private static final class Live {
        final Row anchor;final long signedUntil,effectiveUntil;Row latest,position;boolean stopped;
        Live(Row anchor){this.anchor=anchor;latest=anchor;position=anchor;signedUntil=anchor.point.untilMillis;effectiveUntil=Math.min(signedUntil,anchor.serverTime+LocationContentCodec.MAX_LIVE_MS);}
    }
    private LocationFold(){}
    private static boolean time(long value){return value>=LocationContentCodec.MIN_TIME&&value<LocationContentCodec.MAX_TIME;}
    private static String binding(String a,String b){if(a.equals(b)||a.indexOf('|')>=0||b.indexOf('|')>=0)throw new SecurityException("Invalid location participant binding");return "Loom-Direct-Participants-v1|"+(a.compareTo(b)<0?a+"|"+b:b+"|"+a);}
    private static String hash(String ciphertext)throws Exception{byte[] bytes=ciphertext.getBytes(StandardCharsets.UTF_8);try{byte[] digest=MessageDigest.getInstance("SHA-256").digest(bytes);String hex="0123456789abcdef";char[] out=new char[digest.length*2];for(int i=0;i<digest.length;i++){out[i*2]=hex.charAt((digest[i]&255)>>>4);out[i*2+1]=hex.charAt(digest[i]&15);}return new String(out);}finally{Arrays.fill(bytes,(byte)0);}}
    /** verifiedServerNowMillis is a fresh authenticated server chronology sample supplied by the
     * worker; zero means unknown. A stale historical message timestamp alone cannot prove active
     * sharing. Caller uses the current enrolled session and the same existing serialized store. */
    static Result fromStore(EncryptedChatStore store,AccountApi.Session scope,String conversation,long verifiedServerNowMillis)throws Exception{
        Objects.requireNonNull(store);Objects.requireNonNull(scope);if(verifiedServerNowMillis!=0&&!time(verifiedServerNowMillis))throw new SecurityException("Invalid server chronology");
        JSONObject c=store.conversation(conversation);if(c==null)throw new SecurityException("Unknown location conversation");String peer=c.getString("peer");JSONObject pin=store.pinFor(peer);if(pin==null||!scope.nodeId.equals(pin.getString("node"))||!peer.equals(pin.getString("address")))throw new SecurityException("Location peer is not pinned");String peerIdentity=pin.getString("identity");String participantBinding=binding(scope.identityId,peerIdentity);
        List<JSONObject> stored=store.messages();if(stored.size()>MAX_ROWS)throw new IllegalStateException("Location projection history bound; no partial projection");List<Row> rows=new ArrayList<>();Set<String> invalid=new HashSet<>(),suppressed=new HashSet<>();Map<Long,Integer> orderCounts=new HashMap<>();long lowerBound=0;
        for(JSONObject row:stored){if(!conversation.equals(row.getString("conversation")))continue;if(!LoomReplyBinding.eligible(row))continue;long order=row.getLong("order"),serverTime=row.getLong("time");Integer count=orderCounts.get(order);orderCounts.put(order,count==null?1:count+1);if(time(serverTime))lowerBound=Math.max(lowerBound,serverTime);
            if(!DirectControlFold.normal(row))continue;String content=row.getString("text");if(!content.startsWith(LocationContentCodec.PREFIX))continue;LocationContentCodec.Point point;try{point=LocationContentCodec.decode(content);}catch(SecurityException malformed){invalid.add(row.getString("id"));continue;}if(point==null)continue;String rowId=row.getString("id");
            try{DirectMessageCodec.Header h=LoomReplyBinding.authenticatedHeader(row);boolean own=row.getBoolean("outgoing");String sender=row.getString("senderIdentity"),client=row.getString("clientId");if(!time(serverTime)||!rowId.equals(sender+"|"+client)||own!=scope.identityId.equals(sender)||!sender.equals(own?scope.identityId:peerIdentity)||!h.senderAddress.equals(own?scope.address:peer)||!h.conversationId.equals(participantBinding)||!hash(row.getString("ciphertext")).equals(row.getString("envelopeDigest")))throw new SecurityException("Unverified stored location row");rows.add(new Row(rowId,sender,h.senderAddress,order,serverTime,point));}
            catch(SecurityException|org.json.JSONException invalidRow){invalid.add(rowId);}
        }
        // Actual server order defines accepted chronology. Do not select one of conflicting equal
        // order rows; identity/time/ciphertext from previous authenticated vault event are not GPS accuracy.
        Collections.sort(rows,(a,b)->Long.compare(a.order,b.order));List<Anchor> anchors=new ArrayList<>();Map<String,Live> sessions=new LinkedHashMap<>();
        for(Row row:rows){if(orderCounts.get(row.order)!=1){invalid.add(row.id);suppressed.add(row.id);continue;}LocationContentCodec.Point p=row.point;
            if(p.kind==LocationContentCodec.Kind.STATIC||p.kind==LocationContentCodec.Kind.FORWARDED_SNAPSHOT){anchors.add(new Anchor(row,row,row,0,p.kind==LocationContentCodec.Kind.STATIC?Status.STATIC:Status.FORWARDED_SNAPSHOT));continue;}
            // Live event's at is a signed sender claim. Bound future skew by actual acceptance time;
            // a delayed accepted start can remain historical/expired, never become fresh by receipt.
            if(p.atMillis>row.serverTime+FUTURE_SKEW_MS){invalid.add(row.id);suppressed.add(row.id);continue;}
            String key=row.identity+"|"+p.sessionId();Live live=sessions.get(key);
            if(live==null){if(p.stopped){invalid.add(row.id);suppressed.add(row.id);continue;}sessions.put(key,new Live(row));continue;}
            suppressed.add(row.id);
            if(!live.anchor.senderAddress.equals(row.senderAddress)||p.untilMillis!=live.signedUntil||live.stopped){invalid.add(row.id);continue;}
            if(p.stopped){
                // Original terminal stop wins even with older at. It may arrive after expiry;
                // don't rewind/reinvent coordinate or extend sharing. Preserve previous accepted
                // point when terminal stop is stale/late, but record its authoritative stop order.
                live.stopped=true;live.latest=row;if(p.atMillis>=live.position.point.atMillis&&row.serverTime>=live.position.serverTime&&row.serverTime<live.effectiveUntil&&p.atMillis<=live.effectiveUntil)live.position=row;continue;
            }
            // Same sender/session/immutable expiry; strictly newer reported point and actual
            // accepted chronological row before expiry. No delayed or resurrected coordinate.
            if(p.atMillis<=live.position.point.atMillis||row.serverTime<live.position.serverTime||row.serverTime>=live.effectiveUntil||p.atMillis>=live.effectiveUntil){invalid.add(row.id);continue;}
            live.latest=row;live.position=row;
        }
        long clock=verifiedServerNowMillis>=lowerBound?verifiedServerNowMillis:0;
        for(Live live:sessions.values()){
            Status status;if(live.stopped)status=Status.STOPPED;else if(lowerBound>=live.effectiveUntil||(clock!=0&&clock>=live.effectiveUntil))status=Status.EXPIRED;else if(clock==0)status=Status.UNKNOWN;else if(clock-live.position.serverTime>STALE_MS)status=Status.STALE;else status=Status.ACTIVE;
            anchors.add(new Anchor(live.anchor,live.latest,live.position,live.effectiveUntil,status));
        }
        Collections.sort(anchors,(a,b)->{int byTime=Long.compare(a.anchorServerTime,b.anchorServerTime);return byTime!=0?byTime:Long.compare(a.anchorServerOrder,b.anchorServerOrder);});return new Result(anchors,suppressed,invalid);
    }
}
