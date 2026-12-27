# Loom file attachment transport
The new `FileAttachmentApi` in session-core implements the original Loom
0.10.18 and 0.10.19 single-stream encrypted attachment HTTP contract. It
requires the confirmed Node discovery pin and matching enrolled account/session.
It never receives plaintext or a file key.

Usage on a serialized worker:
```java
try (FileAttachmentApi files = new FileAttachmentApi(node, pin, session, signingSeed);
     MediaCipher.Sealed sealed = MediaCipher.encrypt(clearBytes)) {
    byte[] encrypted = sealed.ciphertext();
    try {
        FileAttachmentApi.Receipt receipt = files.upload(conversationId, encrypted, sealed.clearBytes());
        String content = VerifiedFileAttachment.encode(caption, filename, receipt.url, node.authority, sealed);
        // Persist this generated content ONLY in authenticated encrypted custody;
        // prepare the immutable recipient-bound signed direct text envelope once.
        // Never call encodeLiteral() on this internally generated media content.
    } finally { Arrays.fill(encrypted, (byte)0); }
}
```
For a previously authenticated direct-message plaintext, parse
`VerifiedFileAttachment.parse(content,node.authority)`, then call
`files.download(descriptor)` to retrieve ciphertext. Only
`MediaCipher.decrypt(descriptor,ciphertext)` verifies the AES-GCM tag and
returns clear bytes. Do not provide descriptors/URLs/keys to Telegram views,
intents, logs or plaintext preferences. The 8 MiB cap is intentional for the
first bounded slice; actual server policy is queried before each upload.

The upload uses a fresh live Node challenge, recomputes current maximum from
server metadata, copies the binary AEAD ciphertext, signs the exact body hash,
sends it with fixed length, no redirect, and accepts only HTTP 201 with matching
attachment ID/size/SHA-256 and generic octet-stream receipt. Downloads require
the pinned exact authority, strict capability path, no query/fragment/userinfo,
fresh live challenge, no bearer or device proof, exactly the declared ciphertext
length and generic MIME. No transport response is interpreted as plaintext.

No server resumability exists. An uncertain upload may have stored an orphan
object; retrying all encrypted bytes creates a distinct capability. Never publish
an unconfirmed descriptor. After confirmed upload and durable message envelope,
retry the immutable envelope/clientId rather than uploading again. Local
storage and Android file picker/UI are separate integration tasks.

## Verification
The existing `RealNodeIntegrationTest.signedEnrollmentRefreshAndEncryptedRoundTrip`
continues to exercise the exact release gate and additionally uploads a 2 MiB+71
random binary fixture using production FileAttachmentApi and MediaCipher, rejects
a wrong signer, verifies encrypted content-v1 envelope/no plaintext metadata,
sync/decrypt, exact ciphertext, authenticated clear byte equality, corrupted tag,
malformed capabilities, missing capability, idempotent retry, delivery/read.
The disposable TLS proxy explicitly rejects Authorization/Cookie/X-Loom headers
on capability GET. No real credentials or production Node are touched.

Local validation: exact 08c8fdb candidate Java sources, agent media crypto files,
JRE 21 with Eclipse ECJ targeting Java 17 and JUnit 4.13.2.
Original Node source pins:
- 0.10.18: 0cc390fb33183b5c303e112efc2277dc07cd3a54
- 0.10.19: f8e6fe326bc33d8ec6da04e8b7a6225cd6849825
Both real local Node integration runs passed. Android runtime, storage/restart
for file jobs, actual Flutter UI and full APK media acceptance are not claimed.
