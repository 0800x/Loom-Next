package io.loom.next.session;

import io.loom.next.auth.AccountIdentity;
import io.loom.next.auth.DeviceProofSigner;
import io.loom.next.identity.DiscoveryVerifier;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONException;
import org.json.JSONObject;

/** Existing Loom v1 account API. Requires a freshly verified + explicitly pinned node.
 * The UI must not call this until secure local custody/recovery is available.
 * Session secrets are transient and are never logged or persisted here.
 */
public final class AccountApi {
    private final DiscoveryVerifier.Verified node;
    private final Exchange exchange;
    private static final int MAX_BYTES=128*1024;
    interface Exchange {
        JSONObject post(URI target, byte[] body, Map<String,String> headers, boolean allowCreated) throws IOException, JSONException;
    }
    public AccountApi(DiscoveryVerifier.Verified node, String confirmedPin) {
        this(node,confirmedPin,AccountApi::httpsPost);
    }
    AccountApi(DiscoveryVerifier.Verified node, String confirmedPin, Exchange exchange) {
        if (node==null || !DiscoveryVerifier.matchesPin(node,confirmedPin)) throw new SecurityException("Confirm the node identity first");
        this.node=node; this.exchange=exchange;
    }
    public static final class Session {
        public final String accountId, deviceId, address, identityId;
        public final String accessToken, refreshToken;
        public final int expiresInSeconds;
        private Session(JSONObject obj,String address,String expectedIdentity,boolean requireIdentity) throws JSONException, IOException {
            accountId=text(obj,"accountId",512);
            deviceId=text(obj,"deviceId",256);
            this.address=text(obj,"address",512);
            if(!this.address.equalsIgnoreCase(address)) throw new IOException("Unexpected account address");
            identityId=requireIdentity ? text(obj,"identityId",256) : expectedIdentity;
            if(expectedIdentity!=null && obj.has("identityId") && !expectedIdentity.equals(text(obj,"identityId",256))) throw new IOException("Unexpected identity");
            accessToken=text(obj,"accessToken",8192); refreshToken=text(obj,"refreshToken",1024);
            Object lifetime=obj.get("accessTokenExpiresInSeconds");
            if (!(lifetime instanceof Integer || lifetime instanceof Long) || ((Number)lifetime).longValue()<=0 || ((Number)lifetime).longValue()>86400) throw new IOException("Invalid token lifetime");
            expiresInSeconds=((Number)lifetime).intValue();
        }
    }
    public Session register(String username,String displayName,String password,String deviceName,AccountIdentity identity) throws IOException, JSONException {
        validateUsername(username);
        if(displayName==null || displayName.trim().isEmpty() || displayName.trim().length()>80 || password==null || password.length()<12 || password.length()>256 || deviceName==null || deviceName.trim().isEmpty() || deviceName.length()>80 || identity==null)
            throw new IllegalArgumentException("Invalid registration data");
        JSONObject publicIdentity=new JSONObject().put("identityId",identity.identityId).put("publicKey",identity.publicKey).put("fingerprint",identity.fingerprint);
        JSONObject request=new JSONObject().put("username",username).put("displayName",displayName.trim()).put("password",password).put("deviceName",deviceName.trim()).put("identity",publicIdentity).put("protocolVersion","Loom-Identity-v1");
        return new Session(exchange.post(path("/api/v1/auth/register"),encode(request),Collections.emptyMap(),true),address(username),identity.identityId,false);
    }
    public Session login(String username,String password) throws IOException, JSONException {
        if(username==null) throw new IllegalArgumentException("Invalid username");
        String normalized=username.trim().toLowerCase(Locale.ROOT);
        validateUsername(normalized);
        if(password==null || password.length()<10 || password.length()>512) throw new IllegalArgumentException("Invalid password");
        JSONObject request=new JSONObject().put("username",normalized).put("password",password);
        return new Session(exchange.post(path("/api/v1/auth/login"),encode(request),Collections.emptyMap(),false),address(normalized),null,true);
    }
    public Session refresh(Session previous,byte[] deviceSigningSeed) throws IOException, JSONException {
        URI target=path("/api/v1/auth/refresh");
        byte[] body=encode(new JSONObject().put("refreshToken",previous.refreshToken));
        Map<String,String> proof=DeviceProofSigner.headers(deviceSigningSeed,"POST",target,body,previous.deviceId,previous.refreshToken);
        Session next=new Session(exchange.post(target,body,proof,false),previous.address,previous.identityId,false);
        if(!next.accountId.equals(previous.accountId) || !next.deviceId.equals(previous.deviceId)) throw new IOException("Unexpected refreshed session");
        return next;
    }
    private URI path(String path) { return URI.create(node.endpoint).resolve(path); }
    private String address(String username) { return "@"+username+":"+node.authority; }
    private static void validateUsername(String value) {
        if(value==null || !value.matches("[a-z0-9_][a-z0-9_.-]{2,31}")) throw new IllegalArgumentException("Invalid username");
    }
    private static byte[] encode(JSONObject obj) { return obj.toString().getBytes(StandardCharsets.UTF_8); }
    private static String text(JSONObject obj,String key,int max) throws JSONException, IOException {
        Object value=obj.get(key);
        if(!(value instanceof String)) throw new IOException("Invalid session response");
        String s=(String)value;
        if(s.isEmpty() || s.length()>max || !s.equals(s.trim()) || s.matches("(?s).*[\\r\\n].*")) throw new IOException("Invalid session response");
        return s;
    }
    private static JSONObject httpsPost(URI uri,byte[] body,Map<String,String> headers,boolean allowCreated) throws IOException,JSONException {
        HttpsURLConnection c=(HttpsURLConnection)uri.toURL().openConnection();
        c.setConnectTimeout(8000); c.setReadTimeout(12000);
        c.setInstanceFollowRedirects(false); c.setUseCaches(false);
        c.setRequestMethod("POST"); c.setDoOutput(true); c.setFixedLengthStreamingMode(body.length);
        c.setRequestProperty("Accept","application/json"); c.setRequestProperty("Content-Type","application/json");
        for(Map.Entry<String,String> h:headers.entrySet()) c.setRequestProperty(h.getKey(),h.getValue());
        try {
            try(OutputStream out=c.getOutputStream()) { out.write(body); }
            int status=c.getResponseCode();
            if(status!=200 && !(allowCreated && status==201)) throw new IOException("Account request failed: HTTP "+status);
            String type=c.getContentType();
            if(type==null || !"application/json".equalsIgnoreCase(type.split(";",2)[0].trim()) || c.getContentLength()>MAX_BYTES) throw new IOException("Invalid account response");
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            try(InputStream in=c.getInputStream()) {
                byte[] buffer=new byte[4096]; int n;
                while((n=in.read(buffer))!=-1) {
                    if(n>MAX_BYTES-out.size()) throw new IOException("Account response too large");
                    out.write(buffer,0,n);
                }
            }
            return new JSONObject(new String(out.toByteArray(),StandardCharsets.UTF_8));
        } finally { c.disconnect(); }
    }
}
