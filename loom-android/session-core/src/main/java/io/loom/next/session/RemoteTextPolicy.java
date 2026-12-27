/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;
import io.loom.next.auth.DirectMessageCodec;
import io.loom.next.auth.VerifiedDevice;
import java.util.List;
import org.json.*;
import java.util.HashSet;
import java.util.Set;
/** First federated slice is literal text only. No capability URL, media/control/location/reply,
 * typing, forwarded author metadata or automatic remote traffic. The literal content-v1 escape
 * used by native plain text is permitted, not arbitrary additive fields. */
final class RemoteTextPolicy {
    private static final String PREFIX="\u2063loom.content.v1:";
    private RemoteTextPolicy(){}
    static void require(String text,String reply,String type){
        if(!"TEXT".equals(type)||reply!=null||text==null||text.length()>DirectMessageCodec.MAX_PLAINTEXT_BYTES)throw fail();
        String normalized=DirectMessageCodec.trimDart(text);if(normalized.isEmpty())throw fail();if(!normalized.startsWith(PREFIX))return;
        String raw=normalized.substring(PREFIX.length());try{
            // Exactly two top-level fields, strict JSON strings and integer v=1. Android JSONObject
            // duplicate keys are otherwise permissive, so do not simply rely on its final key set.
            Scan s=new Scan(raw);if(!s.eat('{'))throw fail();Set<String> seen=new HashSet<>();do{String key=s.string();if(!seen.add(key)||!s.eat(':'))throw fail();if("v".equals(key)){s.ws();if(s.i>=raw.length()||raw.charAt(s.i++)!='1')throw fail();}else if("text".equals(key)){if(s.string().length()>DirectMessageCodec.MAX_PLAINTEXT_BYTES)throw fail();}else throw fail();}while(s.eat(','));if(!s.eat('}'))throw fail();s.ws();if(s.i!=raw.length()||seen.size()!=2)throw fail();JSONObject o=new JSONObject(raw);if(o.length()!=2||!Integer.valueOf(1).equals(o.opt("v"))||!(o.opt("text") instanceof String))throw fail();
        }catch(JSONException|IllegalArgumentException malformed){throw fail();}
    }
    /** Call only after production canonical sender signature and own AEAD verification. Exact
     * signed recipient identities/device IDs must equal fresh verified directory; fingerprints
     * additionally remain bound by the authenticated local outbox's immutable device snapshot. */
    static void requireRecipients(String canonicalEnvelope,List<VerifiedDevice> own,List<VerifiedDevice> peer)throws JSONException{
        Set<String> expected=new HashSet<>();for(VerifiedDevice d:own)if(!expected.add(d.identityId+"|"+d.deviceId))throw fail();for(VerifiedDevice d:peer)if(!expected.add(d.identityId+"|"+d.deviceId))throw fail();JSONArray boxes=new JSONObject(canonicalEnvelope).getJSONArray("boxes");Set<String> actual=new HashSet<>();for(int i=0;i<boxes.length();i++){JSONObject b=boxes.getJSONObject(i);if(!actual.add(b.getString("identityId")+"|"+b.getString("deviceId")))throw fail();}if(!expected.equals(actual))throw new SecurityException("Federated signed recipients differ from verified active devices");
    }
    private static SecurityException fail(){return new SecurityException("Federated direct supports literal text only");}
    private static final class Scan{final String s;int i;Scan(String s){this.s=s;}void ws(){while(i<s.length()&&" \r\n\t".indexOf(s.charAt(i))>=0)i++;}boolean eat(char c){ws();if(i<s.length()&&s.charAt(i)==c){i++;return true;}return false;}String string()throws JSONException{ws();int start=i;if(!eat('"'))throw fail();while(i<s.length()){char c=s.charAt(i++);if(c=='"'){String st=new JSONArray("["+s.substring(start,i)+"]").getString(0);for(int j=0;j<st.length();j++){char v=st.charAt(j);if(Character.isHighSurrogate(v)){if(++j>=st.length()||!Character.isLowSurrogate(st.charAt(j)))throw fail();}else if(Character.isLowSurrogate(v))throw fail();}return st;}if(c<32)throw fail();if(c=='\\'){if(i>=s.length())throw fail();char e=s.charAt(i++);if(e=='u'){for(int x=0;x<4;x++)if(i>=s.length()||"0123456789abcdefABCDEF".indexOf(s.charAt(i++))<0)throw fail();}else if("\"\\/bfnrt".indexOf(e)<0)throw fail();}}throw fail();}}
}
