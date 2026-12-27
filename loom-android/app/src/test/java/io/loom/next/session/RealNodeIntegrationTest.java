package io.loom.next.session;

import io.loom.next.auth.AccountIdentity;
import io.loom.next.auth.DeviceBundle;
import io.loom.next.auth.DeviceProofSigner;
import io.loom.next.auth.DirectMessageCodec;
import io.loom.next.auth.VerifiedDevice;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.transport.NodeTransport;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** JVM integration against a genuine isolated Loom server, never a production URL. */
public class RealNodeIntegrationTest {
    private static final String ORIGIN = "https://127.0.0.1:17483";
    private static final String PASSWORD = "local-disposable-account-" + UUID.randomUUID();
    private static final byte[] EMPTY = new byte[0];

    private static class Person {
        final byte[] identity = DeviceBundle.generateSecret();
        final byte[] signing = DeviceBundle.generateSecret();
        final byte[] agreement = DeviceBundle.generateSecret();
        final String username;
        final AccountIdentity key = AccountIdentity.fromEntropy(identity);
        AccountApi.Session session;
        Person(AccountApi api, String label) throws Exception {
            username = label + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            AccountApi.Registration r = api.register(username,label,PASSWORD,"CI Device",key);
            assertNotNull(r.session);
            session = r.session;
            DeviceBundle bundle = DeviceBundle.create(identity,signing,agreement,session.deviceId,"CI Device",System.currentTimeMillis());
            AccountApi.PublishedDevice enrolled = api.publishInitialBundle(session,bundle,signing);
            // Republish identical bytes with an authenticated proof: retry after a lost response.
            api.publishInitialBundle(session,bundle,signing);
            session = api.refresh(session,enrolled,signing);
            assertEquals(key.identityId,session.identityId);
        }
    }

    private static JSONObject request(Person person, String method, String path, JSONObject json, int expected) throws Exception {
        byte[] body = json == null ? EMPTY : json.toString().getBytes(StandardCharsets.UTF_8);
        URI target = URI.create(ORIGIN + path);
        HttpsURLConnection c = (HttpsURLConnection) target.toURL().openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(5000);
        c.setReadTimeout(5000);
        c.setInstanceFollowRedirects(false);
        c.setRequestProperty("Accept","application/json");
        c.setRequestProperty("Authorization","Bearer " + person.session.accessToken);
        for(Map.Entry<String,String> h : DeviceProofSigner.headers(person.signing,method,target,body,person.session.deviceId,person.session.accessToken).entrySet())
            c.setRequestProperty(h.getKey(),h.getValue());
        try {
            if(json != null) {
                c.setRequestProperty("Content-Type","application/json");
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(body.length);
                try(OutputStream out = c.getOutputStream()) { out.write(body); }
            }
            assertEquals("Unexpected response for " + path,expected,c.getResponseCode());
            try(InputStream in = c.getInputStream()) {
                return new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
            }
        } finally { c.disconnect(); }
    }

    private static List<VerifiedDevice> devices(Person requester, Person owner) throws Exception {
        JSONObject profile = request(requester,"POST","/api/v1/users/resolve",new JSONObject().put("address",owner.session.address),200);
        JSONObject identity = profile.getJSONObject("identity");
        assertEquals(owner.key.identityId,identity.getString("identityId"));
        assertEquals(owner.key.publicKey,identity.getString("publicKey"));
        JSONArray raw = profile.getJSONArray("devices");
        List<VerifiedDevice> result = new ArrayList<>();
        for(int i=0;i<raw.length();i++) result.add(VerifiedDevice.verify(raw.getJSONObject(i),owner.key.identityId,owner.key.publicKey));
        assertEquals(1,result.size());
        return result;
    }

    private static JSONObject awaitEvent(Person person, String kind, String clientId) throws Exception {
        long deadline = System.nanoTime()+15_000_000_000L;
        do {
            JSONArray events = request(person,"GET","/api/v1/sync?limit=200",null,200).getJSONArray("events");
            for(int i=0;i<events.length();i++) {
                JSONObject event = events.getJSONObject(i);
                JSONObject payload = event.getJSONObject("payload");
                if(kind.equals(event.getString("kind")) && clientId.equals(payload.optString("clientId"))) return payload;
            }
            Thread.sleep(150);
        } while(System.nanoTime()<deadline);
        throw new AssertionError("Missing real Node event: " + kind);
    }

    @Test public void signedEnrollmentRefreshAndEncryptedRoundTrip() throws Exception {
        String endpoint = System.getenv("LOOM_TEST_NODE_URL");
        assumeTrue("Set by scripts/with-staging-node.sh only",endpoint != null);
        assertEquals("Production URLs are forbidden",ORIGIN,endpoint);
        KeyStore trust = KeyStore.getInstance("PKCS12");
        try(InputStream in = Files.newInputStream(Path.of(System.getenv("LOOM_TEST_NODE_TRUSTSTORE")))) { trust.load(in,"changeit".toCharArray()); }
        TrustManagerFactory managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        managers.init(trust);
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(null,managers.getTrustManagers(),null);
        SSLSocketFactory original = HttpsURLConnection.getDefaultSSLSocketFactory();
        HttpsURLConnection.setDefaultSSLSocketFactory(ssl.getSocketFactory());
        try {
            JSONObject raw = new JSONObject(NodeTransport.fetchDiscovery(ORIGIN));
            DiscoveryVerifier.Verified node = DiscoveryVerifier.verify(ORIGIN,raw.getString("endpoint"),raw.getString("protocol"),
                raw.getString("nodeId"),raw.getString("publicKey"),raw.getString("signature"));
            AccountApi api = new AccountApi(node,node.nodeId);
            Person alice = new Person(api,"alice");
            Person bob = new Person(api,"bob");

            // Resolve actual server-published dual-signed devices.
            VerifiedDevice aliceDevice = devices(bob,alice).get(0);
            VerifiedDevice bobDevice = devices(alice,bob).get(0);
            String conversation = request(alice,"POST","/api/v1/conversations",new JSONObject().put("address",bob.session.address),201).getString("conversationId");
            String plaintext = "سلام از تست واقعی 🌱 " + UUID.randomUUID();
            List<VerifiedDevice> active = List.of(aliceDevice,bobDevice);
            String ciphertext = DirectMessageCodec.encrypt(alice.session.address,aliceDevice,alice.signing,bob.key.identityId,active,plaintext,null);
            assertFalse(ciphertext.contains(plaintext));
            String clientId = UUID.randomUUID().toString();
            JSONObject outgoing = new JSONObject().put("conversationId",conversation).put("clientId",clientId)
                .put("type","TEXT").put("ciphertext",ciphertext).put("protocolVersion","Loom-Direct-v1").put("metadata",new JSONObject().put("e2ee",true));
            JSONObject receipt = request(alice,"POST","/api/v1/messages",outgoing,201);
            assertEquals("durably_queued",receipt.getString("routing"));
            assertEquals(receipt.getString("messageId"),request(alice,"POST","/api/v1/messages",outgoing,201).getString("messageId"));
            JSONObject incoming = awaitEvent(bob,"message.created",clientId);
            assertFalse(conversation.equals(incoming.getString("conversationId")));
            assertEquals(alice.session.address,incoming.getString("senderAddress"));
            assertEquals(ciphertext,incoming.getString("ciphertext"));
            assertEquals(plaintext,DirectMessageCodec.decrypt(incoming.getString("ciphertext"),alice.session.address,aliceDevice,bobDevice,bob.agreement,alice.key.identityId,null));
            request(bob,"POST","/api/v1/messages/received",new JSONObject().put("clientIds",new JSONArray().put(clientId)),200);
            assertEquals("recipient-device",awaitEvent(alice,"message.delivered",clientId).getString("deliveryEvidence"));
            request(bob,"POST","/api/v1/conversations/"+incoming.getString("conversationId")+"/read",new JSONObject().put("throughOrder",incoming.getLong("serverOrder")),200);
            awaitEvent(alice,"message.read",clientId);
        } finally { HttpsURLConnection.setDefaultSSLSocketFactory(original); }
    }
}
