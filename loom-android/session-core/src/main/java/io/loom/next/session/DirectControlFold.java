/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;
import io.loom.next.auth.DirectControl;
import java.util.*;
import org.json.JSONObject;
/** Read-only deterministic fold of authenticated durable direct rows. Candidate
 * DTN packets never reach this input. Authority belongs to pinned identities,
 * never outer display names, hints, unverified timestamps or client ID alone. */
final class DirectControlFold {
    static final class State {
        boolean edited,deleted;String editedText;
        private final LinkedHashMap<String,String> reactions=new LinkedHashMap<>();
        Map<String,String> reactions(){return Collections.unmodifiableMap(new LinkedHashMap<>(reactions));}
        String reactionOf(String identity){return reactions.get(identity);}
    }
    static boolean system(JSONObject row){return "SYSTEM".equals(row.optString("type","TEXT"));}
    static boolean normal(JSONObject row){return "TEXT".equals(row.optString("type","TEXT"));}
    static Map<String,State> fold(List<JSONObject> verifiedRows,String conversation,String ownIdentity,String peerIdentity){
        Map<String,JSONObject> byClient=new HashMap<>();Set<String> duplicates=new HashSet<>();Map<Long,Integer> orders=new HashMap<>();ArrayList<JSONObject> controls=new ArrayList<>();
        if(ownIdentity==null||peerIdentity==null||ownIdentity.equals(peerIdentity))return Collections.emptyMap();
        for(JSONObject row:verifiedRows){if(!conversation.equals(row.optString("conversation")))continue;String author=row.optString("senderIdentity"),client=row.optString("clientId");if(!ownIdentity.equals(author)&&!peerIdentity.equals(author)||client.isEmpty())continue;
            if(byClient.putIfAbsent(client,row)!=null)duplicates.add(client);long order=row.optLong("order",0);if(order>0)orders.put(order,orders.getOrDefault(order,0)+1);
            if(system(row)&&order>0)controls.add(row);
        }
        controls.sort(Comparator.comparingLong(r->r.optLong("order",0)));Map<String,State> result=new HashMap<>();
        for(JSONObject event:controls){try{long order=event.getLong("order");if(orders.getOrDefault(order,0)!=1||duplicates.contains(event.getString("clientId")))continue;DirectControl control=DirectControl.parse(event.getString("text"));JSONObject target=byClient.get(control.target);if(target==null||duplicates.contains(control.target)||!normal(target))continue;
            long prior=target.optLong("order",0);if(prior<1||prior>=order||orders.getOrDefault(prior,0)!=1)continue;
            String author=event.getString("senderIdentity"),targetAuthor=target.getString("senderIdentity");if(control.op!=DirectControl.Op.REACT&&!author.equals(targetAuthor))continue;
            State state=result.computeIfAbsent(target.getString("id"),ignored->new State());if(state.deleted)continue;
            switch(control.op){case REACT:if(control.value.isEmpty()||control.value.equals(state.reactions.get(author)))state.reactions.remove(author);else state.reactions.put(author,control.value);break;case EDIT:state.edited=true;state.editedText=control.value;break;case DELETE:state.deleted=true;state.edited=false;state.editedText=null;state.reactions.clear();break;}
        }catch(Exception invalid){/* Hidden immutable row; never mutate target. */}}
        return Collections.unmodifiableMap(result);
    }
}
