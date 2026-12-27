package io.loom.next.session;

import io.loom.next.auth.DeviceProofSigner;
import io.loom.next.auth.MediaCipher;
import io.loom.next.auth.VerifiedFileAttachment;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.transport.NodeTransport;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.HttpsURLConnection;

/**
 * Loom media-v1 binary transport to the verified and explicitly pinned Home Node.
 * Only already-encrypted file bytes cross this API. Capability downloads carry
 * no account authorization or device proof. The caller must authenticate/decrypt
 * the complete downloaded ciphertext before rendering or exporting it.
 * Call on a worker thread. This is single-request upload, not a resumption protocol.
 */
public final class FileAttachmentApi implements AutoCloseable {
    public static final int MAX_CLEAR_BYTES = MediaCipher.MAX_CLEAR_BYTES;
    private static final int GCM_OVERHEAD = MediaCipher.OVERHEAD_BYTES;
    private static final int MAX_RECEIPT_BYTES = 16 * 1024;
    private static final String OCTET = "application/octet-stream";
    private static final ScheduledExecutorService DEADLINES = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t=new Thread(r,"Loom attachment deadlines");t.setDaemon(true);return t;
    });
    private static final String UPLOAD_PATH = "/api/v1/attachments";
    private static final String CAPABILITY_PATH = "/api/v1/attachments/att_[a-f0-9]{64}";
    private final DiscoveryVerifier.Verified node;
    private final AccountApi.Session session;
    private final AccountApi accountApi;
    private byte[] signingSeed;

    public FileAttachmentApi(DiscoveryVerifier.Verified node,String confirmedPin,AccountApi.Session session,byte[] signingSeed) {
        if(node==null || !DiscoveryVerifier.matchesPin(node,confirmedPin)||session==null||
                !node.nodeId.equals(session.nodeId)||!localAddress(session.address,node.authority)||
                session.deviceId==null||!session.deviceId.matches("dev_[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")||
                signingSeed==null||signingSeed.length!=32)
            throw new SecurityException("A verified node and enrolled account are required");
        this.node=node;this.session=session;this.accountApi=new AccountApi(node,confirmedPin);
        this.signingSeed=signingSeed.clone();
    }

    /** The one confirmed capability is sensitive; never use it in logs or UI labels. */
    public static final class Receipt {
        public final String attachmentId, url, sha256, contentType;
        public final int sizeBytes;
        private Receipt(String id,String url,String sha256,String type,int bytes){
            attachmentId=id;this.url=url;this.sha256=sha256;contentType=type;sizeBytes=bytes;
        }
    }

    /** Query current Home Node policy, rather than relying on an old UI limit. */
    public int maxMediaBytes() throws IOException,JSONException {
        requireOpen();
        accountApi.verifyLiveNode();
        JSONObject info=parseJson(NodeTransport.fetch(node.endpoint));
        if(!node.nodeId.equals(field(info,"nodeId",256)))throw new SecurityException("Node media policy identity changed");
        JSONObject limits=info.getJSONObject("limits");
        long encrypted=integer(limits,"maxAttachmentBytes"),clear=integer(limits,"maxMediaBytes");
        if(encrypted<GCM_OVERHEAD+1||encrypted>2L*1024*1024*1024||clear!=encrypted-GCM_OVERHEAD)
            throw new IOException("Invalid node media policy");
        return (int)Math.min(clear,MAX_CLEAR_BYTES);
    }

    /**
     * Upload nonce||ciphertext||tag using a fresh device proof over the exact
     * request-body hash. Validates the server's SHA-256, size and capability ID.
     * An ambiguous upload failure is NOT an attachment receipt; caller may
     * retry the whole ciphertext but must not publish an unconfirmed descriptor.
     */
    public Receipt upload(String conversationId,byte[] ciphertext,int clearBytes) throws IOException,JSONException {
        requireConversation(conversationId);
        int expected=encryptedLength(clearBytes);
        if(ciphertext==null||ciphertext.length!=expected)throw new IllegalArgumentException("Invalid encrypted attachment size");
        int currentLimit=maxMediaBytes(); // also a fresh signed-node challenge before any credential upload
        if(clearBytes>currentLimit)throw new IOException("Encrypted attachment exceeds current node media limit");
        byte[] body=ciphertext.clone();
        byte[] seed=copySeed();
        HttpsURLConnection connection=null;
        ScheduledFuture<?> deadline=null;
        try{
            URI uri=URI.create(node.endpoint).resolve(UPLOAD_PATH);
            validateOrigin(uri);
            String digest=sha256(body);
            Map<String,String> proof=DeviceProofSigner.headers(seed,"POST",uri,body,session.deviceId,session.accessToken);
            connection=open(uri,"POST",60_000);
            deadline=deadline(connection,180);
            connection.setRequestProperty("Accept","application/json");
            connection.setRequestProperty("Content-Type",OCTET);
            connection.setRequestProperty("X-Loom-Encrypted-Content-Type",OCTET);
            connection.setRequestProperty("X-Loom-Conversation",conversationId);
            connection.setRequestProperty("Authorization","Bearer "+session.accessToken);
            for(Map.Entry<String,String> header:proof.entrySet())connection.setRequestProperty(header.getKey(),header.getValue());
            connection.setDoOutput(true);connection.setFixedLengthStreamingMode(body.length);
            try(OutputStream out=connection.getOutputStream()){out.write(body);}
            int status=connection.getResponseCode();
            if(status!=201)throw new HttpError(status);
            requireMime(connection,"application/json");
            requireIdentityEncoding(connection);
            JSONObject json=parseJson(readBoundedJson(connection));
            String id=field(json,"attachmentId",68),hash=field(json,"sha256",64),type=field(json,"contentType",128);
            long size=integer(json,"sizeBytes");
            if(!id.matches("att_[a-f0-9]{64}")||!hash.matches("[a-f0-9]{64}")||
               !digest.equals(hash)||size!=body.length||!OCTET.equals(type))
                throw new SecurityException("Attachment receipt does not match encrypted upload");
            URI capability=URI.create(node.endpoint).resolve(UPLOAD_PATH+"/"+id);
            validateCapability(capability);
            return new Receipt(id,capability.toString(),hash,type,body.length);
        }catch(HttpError safe){
            throw safe;
        }catch(JSONException unsafe){
            // A malformed receipt can include a capability; do not retain raw JSON diagnostics.
            throw new IOException("Invalid attachment receipt");
        }catch(IOException unsafe){
            throw new IOException("Encrypted attachment upload failed");
        }finally{
            if(deadline!=null)deadline.cancel(false);
            Arrays.fill(seed,(byte)0);Arrays.fill(body,(byte)0);
            if(connection!=null)connection.disconnect();
        }
    }

    /** Only an already-authenticated typed descriptor may initiate a capability download. */
    public byte[] download(VerifiedFileAttachment descriptor) throws IOException,JSONException {
        if(descriptor==null)throw new IllegalArgumentException("Missing authenticated attachment descriptor");
        int expected=encryptedLength(descriptor.clearBytes());
        URI capability=descriptor.downloadUri();
        validateCapability(capability); // reject hostile authority/path before any network operation
        requireOpen();
        accountApi.verifyLiveNode(); // capability itself is confidential; pin fresh identity first
        HttpsURLConnection connection=null;
        ScheduledFuture<?> deadline=null;
        byte[] encrypted=null;
        boolean complete=false;
        try{
            connection=open(capability,"GET",60_000);
            deadline=deadline(connection,120);
            // Intentionally NO bearer, device proof, conversation ID, or key on GET.
            connection.setRequestProperty("Accept",OCTET);
            int status=connection.getResponseCode();
            if(status!=200)throw new HttpError(status);
            requireMime(connection,OCTET);
            requireIdentityEncoding(connection);
            long length=declaredLength(connection);
            if(length!=-1&&length!=expected)throw new IOException("Encrypted attachment length mismatch");
            encrypted=new byte[expected];
            try(InputStream in=connection.getInputStream()){
                int used=0;
                while(used<expected){
                    int n=in.read(encrypted,used,expected-used);
                    if(n<0)throw new IOException("Incomplete encrypted attachment");
                    if(n==0)throw new IOException("Stalled encrypted attachment");
                    used+=n;
                }
                if(in.read()!=-1)throw new IOException("Encrypted attachment exceeds expected size");
            }
            complete=true;
            return encrypted;
        }catch(HttpError safe){
            throw safe;
        }catch(IOException unsafe){
            // URLConnection failures can include the secret capability in their
            // message/cause; never propagate that raw diagnostic to a caller.
            throw new IOException("Encrypted attachment download failed");
        }finally{
            if(deadline!=null)deadline.cancel(false);
            if(!complete&&encrypted!=null)Arrays.fill(encrypted,(byte)0);
            if(connection!=null)connection.disconnect();
        }
    }

    /** No URL-bearing exception or untrusted response detail is retained. */
    public static final class HttpError extends IOException {
        private static final long serialVersionUID=1L;
        public final int status;
        HttpError(int status){super("Attachment operation failed (HTTP "+status+")");this.status=status;}
    }
    /** Bound stalled writes/drip downloads in addition to the socket idle timeouts. */
    private static ScheduledFuture<?> deadline(HttpsURLConnection connection,int seconds){
        return DEADLINES.schedule(()->{try{connection.disconnect();}catch(RuntimeException ignored){}},seconds,TimeUnit.SECONDS);
    }
    private HttpsURLConnection open(URI uri,String method,int readTimeout) throws IOException {
        validateOrigin(uri);
        HttpsURLConnection connection=(HttpsURLConnection)uri.toURL().openConnection();
        connection.setRequestMethod(method);connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);connection.setConnectTimeout(8000);connection.setReadTimeout(readTimeout);
        connection.setRequestProperty("Accept-Encoding","identity");
        connection.setRequestProperty("Cache-Control","no-store");
        return connection;
    }
    private void validateOrigin(URI uri){
        if(uri==null||!"https".equals(uri.getScheme())||uri.getHost()==null||uri.getRawAuthority()==null||
                !node.authority.equals(uri.getRawAuthority().toLowerCase(Locale.ROOT))||
                uri.getRawUserInfo()!=null||uri.getRawQuery()!=null||uri.getRawFragment()!=null)
            throw new SecurityException("Untrusted attachment origin");
    }
    void validateCapability(URI uri){
        validateOrigin(uri);
        if(uri.getRawPath()==null||!uri.getRawPath().matches(CAPABILITY_PATH))
            throw new SecurityException("Invalid attachment capability");
    }
    private static void requireMime(HttpsURLConnection connection,String expected)throws IOException{
        String type=connection.getContentType();
        if(type==null||!expected.equalsIgnoreCase(type.split(";",2)[0].trim()))throw new IOException("Unexpected attachment response content type");
    }
    private static void requireIdentityEncoding(HttpsURLConnection connection)throws IOException{
        String encoding=connection.getHeaderField("Content-Encoding");
        if(encoding!=null&&!"identity".equalsIgnoreCase(encoding.trim()))throw new IOException("Unexpected attachment response encoding");
    }
    private static long declaredLength(HttpsURLConnection connection)throws IOException{
        String raw=connection.getHeaderField("Content-Length");
        if(raw==null)return -1;
        if(!raw.matches("[0-9]{1,18}"))throw new IOException("Invalid attachment response length");
        try{return Long.parseLong(raw);}catch(NumberFormatException e){throw new IOException("Invalid attachment response length");}
    }
    private static String readBoundedJson(HttpsURLConnection connection)throws IOException{
        long length=declaredLength(connection);
        if(length>MAX_RECEIPT_BYTES)throw new IOException("Attachment receipt exceeds bound");
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(InputStream in=connection.getInputStream()){
            byte[] buffer=new byte[4096];int n;
            while((n=in.read(buffer))!=-1){
                if(n==0||n>MAX_RECEIPT_BYTES-bytes.size())throw new IOException("Invalid attachment receipt size");
                bytes.write(buffer,0,n);
            }
        }
        if(length!=-1&&length!=bytes.size())throw new IOException("Incomplete attachment receipt");
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
    }
    private static JSONObject parseJson(String raw)throws IOException,JSONException{
        int depth=0;boolean quoted=false,escaped=false;
        for(int i=0;i<raw.length();i++){
            char c=raw.charAt(i);
            if(quoted){if(escaped)escaped=false;else if(c=='\\')escaped=true;else if(c=='"')quoted=false;continue;}
            if(c=='"')quoted=true;
            else if(c=='{'||c=='['){if(++depth>24)throw new IOException("Invalid attachment response JSON");}
            else if(c=='}'||c==']'){if(--depth<0)throw new IOException("Invalid attachment response JSON");}
        }
        if(depth!=0||quoted)throw new IOException("Invalid attachment response JSON");
        JSONTokener tokener=new JSONTokener(raw);Object object=tokener.nextValue();
        if(!(object instanceof JSONObject)||tokener.nextClean()!=0)throw new IOException("Invalid attachment response JSON");
        return (JSONObject)object;
    }
    private static String field(JSONObject object,String name,int maximum)throws IOException,JSONException{
        Object value=object.get(name);
        if(!(value instanceof String))throw new IOException("Invalid attachment response field");
        String text=(String)value;
        if(text.isEmpty()||text.length()>maximum||!text.equals(text.trim())||text.indexOf('\r')>=0||text.indexOf('\n')>=0||text.indexOf('\0')>=0)
            throw new IOException("Invalid attachment response field");
        return text;
    }
    private static long integer(JSONObject object,String name)throws IOException,JSONException{
        Object raw=object.get(name);
        if(!(raw instanceof Integer||raw instanceof Long))throw new IOException("Invalid attachment response number");
        return ((Number)raw).longValue();
    }
    private static String sha256(byte[] input){
        try{
            byte[] digest=MessageDigest.getInstance("SHA-256").digest(input);
            StringBuilder result=new StringBuilder(64);
            for(byte b:digest)result.append(String.format(Locale.ROOT,"%02x",b&255));
            return result.toString();
        }catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    private static int encryptedLength(int clear){
        if(clear<1||clear>MAX_CLEAR_BYTES)throw new IllegalArgumentException("Attachment exceeds supported local file size");
        return clear+GCM_OVERHEAD;
    }
    private static void requireConversation(String value){
        if(value==null||!value.matches("conv_[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
            throw new IllegalArgumentException("Invalid conversation ID");
    }
    private static boolean localAddress(String value,String authority){
        if(value==null||!value.startsWith("@"))return false;
        int split=value.indexOf(':',1);
        return split>1&&value.substring(1,split).matches("[a-z0-9_][a-z0-9_.-]{2,31}")&&value.substring(split+1).equals(authority);
    }
    private synchronized void requireOpen(){if(signingSeed==null)throw new IllegalStateException("Attachment session closed");}
    private synchronized byte[] copySeed(){requireOpen();return signingSeed.clone();}
    @Override public synchronized void close(){if(signingSeed!=null){Arrays.fill(signingSeed,(byte)0);signingSeed=null;}}
}
