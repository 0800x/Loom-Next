package io.loom.next.session;
import io.loom.next.auth.LocationContentCodec;
import org.json.JSONObject;
import org.junit.Test;
import java.util.UUID;
import static org.junit.Assert.*;
public class ForegroundNotificationPolicyTest {
 private static JSONObject row(String type,String text)throws Exception{return new JSONObject().put("messageId","rmsg_"+UUID.randomUUID()).put("conversation","conv-local").put("senderIdentity","chn:verified").put("order",5).put("status","RECEIVED").put("type",type).put("outgoing",false).put("text",text);}
 @Test public void initialCatchupNeverRingsAndRealNewVisiblePolicy()throws Exception{
  ForegroundNotificationPolicy p=new ForegroundNotificationPolicy();JSONObject old=row("TEXT","old");assertFalse(p.shouldNotify(old,true,true,false,false,false));p.caughtUp();assertFalse(p.shouldNotify(old,true,true,false,false,false));
  JSONObject visible=row("TEXT","visible");assertFalse(p.shouldNotify(visible,true,true,true,false,false));assertFalse(p.shouldNotify(visible,true,true,false,false,false));
  assertTrue(p.shouldNotify(row("TEXT","new encrypted"),true,true,false,false,false));assertFalse(p.shouldNotify(row("TEXT","muted"),true,true,false,true,false));assertFalse(p.shouldNotify(row("TEXT","deleted"),true,true,false,false,true));
  assertFalse(p.shouldNotify(row("SYSTEM","control"),true,true,false,false,false));assertFalse(p.shouldNotify(row("TEXT","own").put("outgoing",true),true,true,false,false,false));assertFalse(p.shouldNotify(row("TEXT","candidate").put("order",0),true,true,false,false,false));assertFalse(p.shouldNotify(row("TEXT","background"),true,false,false,false,false));assertFalse(p.shouldNotify(row("TEXT","disabled"),false,true,false,false,false));
 }
 @Test public void unsupportedOrMalformedControlsNeverAlert()throws Exception{
  ForegroundNotificationPolicy p=new ForegroundNotificationPolicy();p.caughtUp();
  assertFalse(p.shouldNotify(row("TEXT",LoomContentProjection.PREFIX+"{not json}"),true,true,false,false,false));
  assertFalse(p.shouldNotify(row("TEXT",LoomContentProjection.PREFIX+"{\"v\":1,\"text\":\"\",\"control\":{\"op\":\"delete\"}}"),true,true,false,false,false));
 }
 @Test public void liveUpdatesAndStopsDoNotSpamAndResetDisarms()throws Exception{
  ForegroundNotificationPolicy p=new ForegroundNotificationPolicy();String session=LocationContentCodec.newSessionId();long at=System.currentTimeMillis();long until=at+900000;String start=LocationContentCodec.encodeLive(1,2,at,session,until,false,"");
  p.caughtUp();assertTrue(p.shouldNotify(row("TEXT",start),true,true,false,false,false));assertFalse(p.shouldNotify(row("TEXT",LocationContentCodec.encodeLive(1.1,2.1,at+30000,session,until,false,"")),true,true,false,false,false));assertFalse(p.shouldNotify(row("TEXT",LocationContentCodec.encodeLive(1.1,2.1,at+40000,session,until,true,"")),true,true,false,false,false));p.reset();assertFalse(p.shouldNotify(row("TEXT","historical"),true,true,false,false,false));
 }
}
