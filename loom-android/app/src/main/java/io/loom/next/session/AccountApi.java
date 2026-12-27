package io.loom.next.session;

import io.loom.next.auth.AccountIdentity;
import io.loom.next.auth.DeviceProofSigner;
import io.loom.next.auth.DeviceBundle;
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
import java.security.SecureRandom;
import java.security.GeneralSecurityException;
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
    public static final class HttpError extends IOException{
        public final int status;
        private final String safeCode;
        HttpError(int status,String code){
            super("Account request failed: HTTP "+status);this.status=status;
            safeCode=("username_taken".equals(code)||"registration_closed".equals(code))?code:"";
        }
        boolean definitePreRegistrationRejection(){
            return status==409&&"username_taken".equals(safeCode)||status==403&&"registration_closed".equals(safeCode);
        }
    }
    static final class Response {
        final int status; final JSONObject body;
        Response(int status,JSONObject body) { this.status=status; this.body=body; }
    }
    interface Exchange {
        Response request(String method, URI target, byte[] body, Map<String,String> headers, boolean allowCreated) throws IOException, JSONException;
    }
    public AccountApi(DiscoveryVerifier.Verified node, String confirmedPin) {
        this(node,confirmedPin,AccountApi::httpsRequest);
    }
    AccountApi(DiscoveryVerifier.Verified node, String confirmedPin, Exchange exchange) {
        if (node==null || !DiscoveryVerifier.matchesPin(node,confirmedPin)) throw new SecurityException("Confirm the node identity first");
        this.node=node; this.exchange=exchange;
    }
    String pinnedEndpoint(){return node.endpoint;}
    String pinnedNodeId(){return node.nodeId;}
    public static final class Session {
        public final String accountId, deviceId, address, identityId, nodeId;
        public final String accessToken, refreshToken;
        public final int expiresInSeconds;
        private Session(JSONObject obj,String address,String expectedIdentity,boolean requireIdentity,String nodeId) throws JSONException, IOException {
            this.nodeId=nodeId;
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
    /** A 202 registration is a pending approval, never a successful session. */
    public static final class Registration {
        public final Session session;
        public final String requestId, status;
        private Registration(Session session,String requestId,String status) {
            this.session=session; this.requestId=requestId; this.status=status;
        }
    }
    public void verifyLiveNode() throws IOException,JSONException {
        byte[] nonce=new byte[32]; new SecureRandom().nextBytes(nonce);
        // Java test runtime cannot use Android's Base64 implementation; encode URL-safe manually.
        String challenge=base64Url(nonce);
        Response proof=exchange.request("POST",path("/api/v1/server/challenge"),encode(new JSONObject().put("challenge",challenge)),Collections.emptyMap(),false);
        if(proof.status!=200) throw new IOException("Node challenge failed");
        DiscoveryVerifier.verifyChallenge(node,challenge,text(proof.body,"nodeId",256),text(proof.body,"challenge",512),text(proof.body,"signature",128));
    }
    private static String base64Url(byte[] bytes) {
        char[] chars="ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray();
        StringBuilder out=new StringBuilder(); int accumulator=0,bits=0;
        for(byte b:bytes) { accumulator=(accumulator<<8)|(b&255); bits+=8; while(bits>=6) { bits-=6; out.append(chars[(accumulator>>>bits)&63]); } }
        if(bits>0) out.append(chars[(accumulator<<(6-bits))&63]);
        return out.toString();
    }
    interface RegistrationIntent {void persist()throws IOException,JSONException,GeneralSecurityException;}
    public Registration register(String username,String displayName,String password,String deviceName,AccountIdentity identity) throws IOException,JSONException {
        try{return register(username,displayName,password,deviceName,identity,()->{});}
        catch(GeneralSecurityException impossible){throw new IllegalStateException(impossible);}
    }
    Registration register(String username,String displayName,String password,String deviceName,AccountIdentity identity,RegistrationIntent intent) throws IOException,JSONException,GeneralSecurityException {
        validateUsername(username);
        if(displayName==null || displayName.trim().isEmpty() || displayName.trim().length()>80 || password==null || password.length()<12 || password.length()>256 || deviceName==null || deviceName.trim().isEmpty() || deviceName.length()>80 || identity==null)
            throw new IllegalArgumentException("Invalid registration data");
        JSONObject publicIdentity=new JSONObject().put("identityId",identity.identityId).put("publicKey",identity.publicKey).put("fingerprint",identity.fingerprint);
        JSONObject request=new JSONObject().put("username",username).put("displayName",displayName.trim()).put("password",password).put("deviceName",deviceName.trim()).put("identity",publicIdentity).put("protocolVersion","Loom-Identity-v1");
        verifyLiveNode();
        // Durable registration intent is written only after the signed preflight
        // and before credential bytes leave this process.
        intent.persist();
        Response response=exchange.request("POST",path("/api/v1/auth/register"),encode(request),Collections.emptyMap(),true);
        if(response.status==202) {
            String id=text(response.body,"requestId",256);
            String status=text(response.body,"status",80);
            if(!validRegistrationId(id) || !"pending".equals(status) || !username.equals(text(response.body,"username",32))) throw new IOException("Invalid pending registration receipt");
            return new Registration(null,id,status);
        }
        if(response.status!=200 && response.status!=201) throw new HttpError(response.status,response.body.optString("error",""));
        return new Registration(new Session(response.body,address(username),identity.identityId,false,node.nodeId),null,null);
    }
    private static boolean validRegistrationId(String id) {return id!=null && id.matches("reg_[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");}
    /** Approval status is read-only and never grants a session. */
    public String registrationStatus(String requestId,String username)throws IOException,JSONException {
        if(!validRegistrationId(requestId))throw new IllegalArgumentException("Invalid registration request ID");
        validateUsername(username);verifyLiveNode();
        Response response=exchange.request("GET",path("/api/v1/auth/registrations/"+requestId),new byte[0],Collections.emptyMap(),false);
        if(response.status!=200 || !requestId.equals(text(response.body,"requestId",256)) || !username.equals(text(response.body,"username",32)))
            throw new IOException("Unexpected registration status response");
        String status=text(response.body,"status",32);
        if(!"pending".equals(status) && !"approved".equals(status) && !"rejected".equals(status))throw new IOException("Invalid registration status");
        if("approved".equals(status) && !address(username).equalsIgnoreCase(text(response.body,"address",512)))throw new IOException("Unexpected approved account address");
        return status;
    }
    public Session login(String username,String password) throws IOException, JSONException {
        if(username==null) throw new IllegalArgumentException("Invalid username");
        String normalized=username.trim().toLowerCase(Locale.ROOT);
        validateUsername(normalized);
        if(password==null || password.length()<10 || password.length()>512) throw new IllegalArgumentException("Invalid password");
        JSONObject request=new JSONObject().put("username",normalized).put("password",password);
        verifyLiveNode();
        Response response=exchange.request("POST",path("/api/v1/auth/login"),encode(request),Collections.emptyMap(),false);
        if(response.status!=200) throw new IOException("Login failed");
        return new Session(response.body,address(normalized),null,true,node.nodeId);
    }
    /** Issued after an actual successful bootstrap publication; not equivalent to login. */
    public static final class PublishedDevice {
        private final String nodeId,identityId,deviceId,signingPublicKey;
        private PublishedDevice(String nodeId,DeviceBundle b) {
            this.nodeId=nodeId;identityId=b.identityId;deviceId=b.deviceId;signingPublicKey=b.signingPublicKey;
        }
    }
    public PublishedDevice publishInitialBundle(Session session,DeviceBundle bundle,byte[] signingSeed) throws IOException,JSONException {
        if(session==null || bundle==null || !node.nodeId.equals(session.nodeId) || !bundle.identityId.equals(session.identityId) || !bundle.deviceId.equals(session.deviceId) || !AccountIdentity.fromEntropy(signingSeed).publicKey.equals(bundle.signingPublicKey))
            throw new SecurityException("Device bundle does not match the account session");
        verifyLiveNode();
        URI target=path("/api/v1/devices/"+bundle.deviceId+"/key-bundle");
        byte[] body=bundle.wireBytes();
        // Always sign, even on first publication: the server permits unsigned bootstrap
        // only until a key exists. An identical signed retry reconciles a lost response.
        Map<String,String> headers=new java.util.HashMap<>(DeviceProofSigner.headers(signingSeed,"PUT",target,body,session.deviceId,session.accessToken));
        headers.put("Authorization","Bearer "+session.accessToken);
        Response response=exchange.request("PUT",target,body,headers,false);
        if(response.status!=200 && response.status!=204) throw new IOException("Device enrollment failed");
        return new PublishedDevice(node.nodeId,bundle);
    }
    // Only AccountEnrollment may restore this capability from an authenticated encrypted
    // account record and its independently reconstructed, matching device bundle.
    PublishedDevice restoredPublication(Session session,DeviceBundle bundle) {
        if(!node.nodeId.equals(session.nodeId) || !session.deviceId.equals(bundle.deviceId) || !session.identityId.equals(bundle.identityId))
            throw new SecurityException("Stored publication is not bound to the session");
        return new PublishedDevice(node.nodeId,bundle);
    }
    Session restoreSession(JSONObject record) throws JSONException,IOException {
        String username=record.getString("username");validateUsername(username);
        JSONObject obj=new JSONObject(record.toString()).put("accessTokenExpiresInSeconds",1);
        return new Session(obj,address(username),record.getString("identityId"),true,node.nodeId);
    }
    public Session refresh(Session previous,PublishedDevice device,byte[] deviceSigningSeed) throws IOException, JSONException {
        if(previous==null || device==null || !node.nodeId.equals(previous.nodeId) || !node.nodeId.equals(device.nodeId) || !previous.identityId.equals(device.identityId) ||
                !previous.deviceId.equals(device.deviceId) || !AccountIdentity.fromEntropy(deviceSigningSeed).publicKey.equals(device.signingPublicKey))
            throw new SecurityException("A matching enrolled device is required");
        verifyLiveNode();
        URI target=path("/api/v1/auth/refresh");
        byte[] body=encode(new JSONObject().put("refreshToken",previous.refreshToken));
        Map<String,String> proof=DeviceProofSigner.headers(deviceSigningSeed,"POST",target,body,previous.deviceId,previous.refreshToken);
        Response response=exchange.request("POST",target,body,proof,false);
        if(response.status!=200) throw new IOException("Session refresh failed");
        Session next=new Session(response.body,previous.address,previous.identityId,false,node.nodeId);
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
    private static Response httpsRequest(String method,URI uri,byte[] body,Map<String,String> headers,boolean allowCreated) throws IOException,JSONException {
        HttpsURLConnection c=(HttpsURLConnection)uri.toURL().openConnection();
        c.setConnectTimeout(8000); c.setReadTimeout(12000);
        c.setInstanceFollowRedirects(false); c.setUseCaches(false);
        c.setRequestMethod(method);
        if(!"GET".equals(method)) {c.setDoOutput(true); c.setFixedLengthStreamingMode(body.length);}
        c.setRequestProperty("Accept","application/json"); c.setRequestProperty("Content-Type","application/json");
        for(Map.Entry<String,String> h:headers.entrySet()) c.setRequestProperty(h.getKey(),h.getValue());
        try {
            if(!"GET".equals(method)) {try(OutputStream out=c.getOutputStream()) { out.write(body); }}
            int status=c.getResponseCode();
            if(status!=200 && !("PUT".equals(method) && status==204) && !(allowCreated && (status==201 || status==202))) {
                // Only classify the two exact documented pre-create registration
                // errors. Never expose or log a raw error body from the server.
                String code="";
                if(allowCreated&&(status==403||status==409)){
                    try(InputStream error=c.getErrorStream()){
                        if(error!=null){
                            ByteArrayOutputStream data=new ByteArrayOutputStream();byte[] b=new byte[512];int n;
                            while((n=error.read(b))!=-1){if(n>4096-data.size()){data.reset();break;}data.write(b,0,n);}
                            if(data.size()>0)code=new JSONObject(new String(data.toByteArray(),StandardCharsets.UTF_8)).optString("error","");
                        }
                    }catch(Exception ignored){/* classification remains ambiguous */}
                }
                throw new HttpError(status,code);
            }
            if("PUT".equals(method)) return new Response(status,new JSONObject());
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
            return new Response(status,new JSONObject(new String(out.toByteArray(),StandardCharsets.UTF_8)));
        } finally { c.disconnect(); }
    }
}
