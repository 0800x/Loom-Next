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
}
