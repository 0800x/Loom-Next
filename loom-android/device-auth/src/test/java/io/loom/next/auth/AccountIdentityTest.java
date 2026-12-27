package io.loom.next.auth;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.bouncycastle.util.encoders.Hex;
import org.junit.Test;
import static org.junit.Assert.*;

public class AccountIdentityTest {
    private static final byte[] SEED = Hex.decode("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60");
    @Test public void rfc8032IdentityDerivationMatchesIndependentFixture() {
        AccountIdentity key = AccountIdentity.fromEntropy(SEED);
        assertEquals("11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=",key.publicKey);
        assertEquals("chn:If4x36FUomFia_hUBG_SJxt77UtqvkWqWId-9H-XIbk",key.identityId);
        assertEquals("21FE 31DF A154 A261 626B F854 046F D227 1B7B ED4B 6ABE 45AA 5887 7EF4 7F97 21B9",key.fingerprint);
        assertEquals("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b",Hex.toHexString(AccountIdentity.sign(SEED,new byte[0])));
    }
    @Test public void proofHeadersMatchIndependentlySignedRefreshFixture() {
        byte[] nonce = new byte[24]; for(int i=0;i<nonce.length;i++) nonce[i]=(byte)i;
        byte[] body = "{\"refreshToken\":\"test-token\"}".getBytes(StandardCharsets.UTF_8);
        Map<String,String> h = DeviceProofSigner.headersAt(SEED,"POST",URI.create("https://node.example/api/v1/auth/refresh"),body,
            "dev_00000000-0000-0000-0000-000000000001","test-token",1760000000123L,nonce);
        assertEquals("AAECAwQFBgcICQoLDA0ODxAREhMUFRYX",h.get("X-Loom-Request-Nonce"));
        assertEquals("WDj3IRwkjz1kALEm5A2rPbqpttx6u8fwIq3WeZKo9glJvdNjg/MB7JvK8ekl0a8LzEFRNaMJban7UW+EpB/CAw==",h.get("X-Loom-Request-Signature"));
        assertEquals("1760000000123",h.get("X-Loom-Request-Timestamp"));
    }
    @Test(expected=IllegalArgumentException.class) public void rejectsWrongEntropyLength() { AccountIdentity.fromEntropy(new byte[16]); }
}
