package io.loom.next.session;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONObject;

/** Presentation projection from the authenticated encrypted account-bound local
 * pin store only. No account directory, phonebook or Telegram identity lookup. */
final class LoomContactProjection {
    static List<LoomMessengerCoordinator.ContactRow> project(List<JSONObject> pins,List<JSONObject> conversations,Set<String> blocked) {
        Map<String,JSONObject> byAddress=new HashMap<>();
        for(JSONObject conversation:conversations) {
            String address=conversation.optString("peer"),id=conversation.optString("id");
            if(address.isEmpty()||id.isEmpty())continue;
            JSONObject prior=byAddress.get(address);
            if(prior==null||id.compareTo(prior.optString("id"))<0)byAddress.put(address,conversation);
        }
        List<LoomMessengerCoordinator.ContactRow> rows=new ArrayList<>();
        Set<String> seen=new HashSet<>();
        for(JSONObject pin:pins){
            String address=pin.optString("address");
            if(address.isEmpty()||!seen.add(address))continue;
            JSONObject conversation=byAddress.get(address);
            String display=conversation==null?address:safeName(conversation.optString("title"),address);
            rows.add(new LoomMessengerCoordinator.ContactRow(address,display,conversation==null?null:conversation.optString("id"),blocked.contains(address)));
        }
        java.text.Collator ordering=java.text.Collator.getInstance(Locale.getDefault());
        Collections.sort(rows,(left,right)->{
            int compare=ordering.compare(left.displayName,right.displayName);
            return compare!=0?compare:left.address.compareTo(right.address);
        });
        return rows;
    }
    private static String safeName(String name,String address){
        StringBuilder text=new StringBuilder();
        for(int i=0;i<name.length()&&text.length()<80;i++){
            int cp=name.codePointAt(i);if(Character.charCount(cp)==2)i++;
            if(Character.isISOControl(cp)||(cp>=0x202a&&cp<=0x202e)||(cp>=0x2066&&cp<=0x2069))continue;
            if(text.length()+Character.charCount(cp)>80)break;
            text.appendCodePoint(cp);
        }
        String clean=text.toString().trim();return clean.isEmpty()?address:clean;
    }
}
