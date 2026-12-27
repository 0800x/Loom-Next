/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.auth;
import java.util.HashMap;
import java.util.Map;
import java.nio.charset.StandardCharsets;
/** Original Loom content-v1 direct control document, only meaningful after
 * Direct-v1 verification and an authoritative SYSTEM event. No typing state. */
public final class DirectControl {
    public enum Op { REACT, EDIT, DELETE }
    public static final String PREFIX="\u2063loom.content.v1:";
    public final Op op;public final String target,value;
    private DirectControl(Op op,String target,String value){this.op=op;this.target=target;this.value=value;}
    public static DirectControl react(String target,String emoji){return make(Op.REACT,target,emoji);}
    public static DirectControl edit(String target,String text){return make(Op.EDIT,target,text);}
    public static DirectControl delete(String target){return make(Op.DELETE,target,"");}
    private static DirectControl make(Op op,String target,String value){
        DirectWire.token(target,160);if(value==null)throw DirectWire.fail("Missing control value");DirectWire.q(value);
        if(op==Op.REACT){if(value.length()>24)throw DirectWire.fail("Reaction too long");for(int i=0;i<value.length();){int cp=value.codePointAt(i);i+=Character.charCount(cp);if(Character.isWhitespace(cp)||Character.isSpaceChar(cp)||Character.isISOControl(cp)||(Character.getType(cp)==Character.FORMAT&&cp!=0x200D&&cp!=0x200C&&(cp<0xE0020||cp>0xE007F))||cp=='<'||cp=='>')throw DirectWire.fail("Invalid reaction");}}
        else if(op==Op.EDIT){if(value.length()>32000||DirectMessageCodec.trimDart(value).isEmpty())throw DirectWire.fail("Invalid edit text");}
        else if(!value.isEmpty())throw DirectWire.fail("Unexpected delete value");
        return new DirectControl(op,target,value);
    }
    public String encode(){String control="{\"op\":"+DirectWire.q(op.name().toLowerCase(java.util.Locale.ROOT))+",\"target\":"+DirectWire.q(target)+(op==Op.REACT?",\"emoji\":"+DirectWire.q(value):op==Op.EDIT?",\"text\":"+DirectWire.q(value):"")+"}";String document=PREFIX+"{\"v\":1,\"text\":\"\",\"control\":"+control+"}";if(document.length()>8192||document.getBytes(StandardCharsets.UTF_8).length>DirectMessageCodec.MAX_PLAINTEXT_BYTES)throw DirectWire.fail("Control document too large");return document;}
    /** Strict exact schema. Unknown/future/typing/framing violations are hidden,
     * never interpreted as an edit or rendered as raw JSON. */
    public static DirectControl parse(String authenticated){
        if(authenticated==null||!authenticated.startsWith(PREFIX)||authenticated.length()>8192||authenticated.getBytes(StandardCharsets.UTF_8).length>DirectMessageCodec.MAX_PLAINTEXT_BYTES)throw DirectWire.fail("Invalid control document");
        Reader r=new Reader(authenticated.substring(PREFIX.length()));Map<String,Object> doc=r.obj(1);r.ws();if(r.i!=r.s.length()||doc.size()!=3||!Integer.valueOf(1).equals(doc.get("v"))||!"".equals(doc.get("text"))||!(doc.get("control") instanceof Map))throw DirectWire.fail("Invalid control framing");
        @SuppressWarnings("unchecked") Map<String,Object> c=(Map<String,Object>)doc.get("control");Object target=c.get("target"),op=c.get("op");if(!(target instanceof String)||!(op instanceof String))throw DirectWire.fail("Missing control target");
        if("react".equals(op)&&c.size()==3&&c.get("emoji") instanceof String)return react((String)target,(String)c.get("emoji"));
        if("edit".equals(op)&&c.size()==3&&c.get("text") instanceof String)return edit((String)target,(String)c.get("text"));
        if("delete".equals(op)&&c.size()==2)return delete((String)target);
        throw DirectWire.fail("Unsupported control operation");
    }
    /** Bounded 2-level JSON subset, rejects duplicate keys, trailing input,
     * malformed UTF-16, lenient parser syntax and array/deep nesting. */
    private static final class Reader {
        final String s;int i;Reader(String s){this.s=s;}
        void ws(){while(i<s.length()&&(s.charAt(i)==' '||s.charAt(i)=='\r'||s.charAt(i)=='\n'||s.charAt(i)=='\t'))i++;}
        boolean peek(char c){return i<s.length()&&s.charAt(i)==c;}
        void take(char c){ws();if(!peek(c))bad();i++;}
        Map<String,Object> obj(int depth){if(depth>2)bad();take('{');Map<String,Object> m=new HashMap<>();ws();if(peek('}')){i++;return m;}while(true){if(m.size()>=4)bad();String k=str();if(k.length()>32||m.containsKey(k))bad();take(':');ws();Object v;if(peek('{'))v=obj(depth+1);else if(peek('"'))v=str();else if(peek('1')){i++;v=1;}else{bad();return null;}m.put(k,v);ws();if(peek('}')){i++;return m;}take(',');}}
        String str(){take('"');StringBuilder b=new StringBuilder();while(i<s.length()){char c=s.charAt(i++);if(c=='"'){String v=b.toString();DirectWire.q(v);return v;}if(c<32)bad();if(c!='\\'){b.append(c);continue;}if(i>=s.length())bad();switch(s.charAt(i++)){case '"':b.append('"');break;case '\\':b.append('\\');break;case '/':b.append('/');break;case 'b':b.append('\b');break;case 'f':b.append('\f');break;case 'n':b.append('\n');break;case 'r':b.append('\r');break;case 't':b.append('\t');break;case 'u':if(i+4>s.length())bad();int cp=0;for(int n=0;n<4;n++){char h=s.charAt(i++);int digit=h>='0'&&h<='9'?h-'0':h>='a'&&h<='f'?h-'a'+10:h>='A'&&h<='F'?h-'A'+10:-1;if(digit<0)bad();cp=(cp<<4)|digit;}b.append((char)cp);break;default:bad();}}bad();return null;}
        static void bad(){throw DirectWire.fail("Malformed control JSON");}
    }
}
