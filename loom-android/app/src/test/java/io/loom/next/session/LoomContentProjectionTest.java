package io.loom.next.session;
import org.junit.Test;
import static org.junit.Assert.*;
public class LoomContentProjectionTest{
 @Test public void keysAndCapabilitiesNeverRendered()throws Exception{
    String prefix=LoomContentProjection.PREFIX;
    String media=prefix+"{\"v\":1,\"text\":\"caption\",\"attachment\":{\"kind\":\"file\",\"key\":\"PRIVATE\",\"url\":\"https://node/secret\"}}";
    assertEquals("caption\nAttachment",LoomContentProjection.display(media,"Attachment","Location","Unsupported"));
    assertNull(LoomContentProjection.display(prefix+"{\"v\":1,\"text\":\"\",\"control\":{\"op\":\"typing\"}}","Attachment","Location","Unsupported"));
    assertEquals("Unsupported",LoomContentProjection.display(prefix+"bad","Attachment","Location","Unsupported"));
    assertEquals("plain text",LoomContentProjection.display("plain text","Attachment","Location","Unsupported"));
    String literal=prefix+"{\"v\":1,\"text\":\"\",\"control\":{}}";
    assertEquals(literal,LoomContentProjection.display(LoomContentProjection.encodeLiteral(literal),"Attachment","Location","Unsupported"));
    assertEquals(literal,LoomContentProjection.display(LoomContentProjection.encodeLiteral("\u00a0"+literal+"\u2003"),"Attachment","Location","Unsupported"));
 }

    @Test public void rejectsHostileNestingAndTrailingDocument(){
        StringBuilder raw=new StringBuilder(LoomContentProjection.PREFIX+"{\"v\":1,\"text\":\"safe\",\"attachment\":");
        for(int i=0;i<5000;i++)raw.append('[');
        raw.append('0');
        for(int i=0;i<5000;i++)raw.append(']');
        raw.append('}');
        assertEquals("unsupported",LoomContentProjection.display(raw.toString(),"attachment","location","unsupported"));
        assertEquals("unsupported",LoomContentProjection.display(LoomContentProjection.PREFIX+"{\"v\":1,\"text\":\"ok\"} {}", "attachment","location","unsupported"));
        assertEquals("a{[b]}\nattachment",LoomContentProjection.display(LoomContentProjection.PREFIX+"{\"v\":1,\"text\":\"a{[b]}\",\"attachment\":{\"inner\":[{\"a\":1}]}}","attachment","location","unsupported"));
    }

 @Test public void repliesUseOnlyLocalSafePreviewAndBoundedExcerpt()throws Exception{
    String prefix=LoomContentProjection.PREFIX;
    String key=java.util.Base64.getUrlEncoder().encodeToString(new byte[32]);
    String capability="https://node.example:8443/api/v1/attachments/att_"+"ab".repeat(32);
    String media=prefix+new org.json.JSONObject().put("v",1).put("text","")
        .put("attachment",new org.json.JSONObject().put("kind","file").put("url",capability).put("key",key).put("bytes",42).put("name","file.txt")).toString();
    String preview=LoomContentProjection.quotePreview(media,"node.example:8443","Attachment","Location","Unsupported");
    assertEquals("Attachment file.txt",preview);
    assertFalse(preview.contains(key));assertFalse(preview.contains(capability));
    String reply=LoomContentProjection.encodeReply("  actual reply ", "client-id", preview, "@alice:node.example:8443");
    org.json.JSONObject wire=new org.json.JSONObject(reply.substring(prefix.length()));
    assertEquals("actual reply",wire.getString("text"));assertEquals("client-id",wire.getJSONObject("reply").getString("clientId"));
    assertTrue(LoomContentProjection.replyMatches(reply,"client-id","@alice:node.example:8443"));
    assertFalse(LoomContentProjection.replyMatches(reply,"different-client","@alice:node.example:8443"));
    assertFalse(reply.contains(key));assertFalse(reply.contains(capability));
    assertEquals("a".repeat(1023),LoomContentProjection.boundedExcerpt("a".repeat(1023)+"😀"));
    assertNull(LoomContentProjection.quotePreview(prefix+"{\"v\":1,\"text\":\"\",\"control\":{\"op\":\"typing\"}}","node.example:8443","Attachment","Location","Unsupported"));
 }
}
