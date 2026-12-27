package io.loom.next.session;
import org.json.JSONObject;
import org.junit.Test;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.Assert.*;
public class GroupConferenceValidationTest {
    private static final String ROOM="11111111-1111-1111-1111-111111111111",PEER="p_22222222-2222-2222-2222-222222222222";
    private static String fixture()throws Exception{return Files.readString(Path.of(System.getenv("LOOM_CONFERENCE_JWT_FIXTURE"))).trim();}
    private static JSONObject claims(String token)throws Exception{return new JSONObject(new String(Base64.getUrlDecoder().decode(token.split("\\.")[1]),StandardCharsets.UTF_8));}
    private static String edit(String token,JSONObject claims){String[] p=token.split("\\.");return p[0]+"."+Base64.getUrlEncoder().withoutPadding().encodeToString(claims.toString().getBytes(StandardCharsets.UTF_8))+"."+p[2];}
    @Test public void actualOriginalSdkJwtAndUnsafeClaimsRejected()throws Exception{
        String token=fixture();JSONObject c=claims(token);long now=c.getLong("nbf")*1000;
        assertEquals(c.getLong("exp")*1000,GroupConferenceApi.validateToken(token,ROOM,PEER,now));
        assertThrows(SecurityException.class,()->GroupConferenceApi.validateToken(token,ROOM,"p_33333333-3333-3333-3333-333333333333",now));
        assertThrows(SecurityException.class,()->GroupConferenceApi.validateToken(token,ROOM,PEER,now+120000));
        for(String flag:new String[]{"canSubscribe","canPublish","canPublishData","roomAdmin","canUpdateOwnMetadata"}){
            JSONObject changed=claims(token);changed.getJSONObject("video").put(flag,true);
            assertThrows(SecurityException.class,()->GroupConferenceApi.validateToken(edit(token,changed),ROOM,PEER,now));
        }
        JSONObject extra=claims(token);extra.getJSONObject("video").put("unexpectedGrant",true);
        assertThrows(Exception.class,()->GroupConferenceApi.validateToken(edit(token,extra),ROOM,PEER,now));
    }
    @Test public void onlyExactPinnedConferenceGateway()throws Exception{
        GroupConferenceApi.validateGateway(URI.create("wss://127.0.0.1:18483/conference"),"127.0.0.1:18483");
        for(String bad:new String[]{"ws://127.0.0.1:18483/conference","wss://127.0.0.1:18484/conference","wss://user@127.0.0.1:18483/conference","wss://127.0.0.1:18483/conference?access_token=x","wss://127.0.0.1:18483/conference#x","wss://127.0.0.1:18483/rtc","wss://external.invalid/conference"})
            assertThrows(SecurityException.class,()->GroupConferenceApi.validateGateway(URI.create(bad),"127.0.0.1:18483"));
    }
}
