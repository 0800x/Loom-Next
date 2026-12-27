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
}
