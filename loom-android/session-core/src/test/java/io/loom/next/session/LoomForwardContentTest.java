package io.loom.next.session;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;
public class LoomForwardContentTest {
 @Test public void exactTextForwardDropsReplyAndNeverCopiesSecrets()throws Exception{
  String quote=LoomContentProjection.encodeReply("سلام 🌱","source","private quote","alice@example.test");
  String forwarded=LoomContentProjection.encodeForward(quote);assertEquals("سلام 🌱",LoomContentProjection.display(forwarded,"File","Location","Unsupported"));assertTrue(LoomContentProjection.isForwardedText(forwarded));
  JSONObject content=new JSONObject(forwarded.substring(LoomContentProjection.PREFIX.length()));assertEquals(3,content.length());assertFalse(content.has("reply"));assertFalse(forwarded.contains("private quote"));assertFalse(forwarded.contains("alice"));
  for(String raw:new String[]{"",LoomContentProjection.PREFIX+"{}",LoomContentProjection.PREFIX+"{\"v\":1,\"text\":\"secret\",\"attachment\":{}}",LoomContentProjection.PREFIX+"{\"v\":1,\"text\":\"secret\",\"location\":{}}",LoomContentProjection.PREFIX+"{\"v\":1,\"text\":\"secret\",\"control\":{}}"})assertThrows(SecurityException.class,()->LoomContentProjection.encodeForward(raw));
  String escaped=LoomContentProjection.encodeLiteral(LoomContentProjection.PREFIX+"literal");assertEquals(LoomContentProjection.PREFIX+"literal",LoomContentProjection.forwardableText(escaped));assertFalse(LoomContentProjection.isForwardedText(escaped));
 }
}
