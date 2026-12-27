/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package io.loom.next.mls;

/**
 * Minimal stateless JNI byte bridge to the exact original Rust Loom MLS core.
 * Internal worker-only integration seam; no Telegram account initialization, no
 * fallback crypto, no mutable native handle. Caller owns both arrays and must
 * wipe temporary request/response secrets. Neither byte array is a UI DTO.
 *
 * The future typed coordinator must parse the authenticated response, validate
 * local binding and generation, and atomically persist the sealed next state
 * plus exact outbox before network transport. Do not expose this to untrusted
 * intents, plugins, remote requests or JavaScript.
 */
public final class NativeMlsBridge {
    public static final int MAX_WIRE_BYTES=16*1024*1024;
    private static volatile boolean loaded;
    private NativeMlsBridge(){}

    /** Explicit load failure is an unavailable MLS feature, never a fallback. */
    private static synchronized void load(){
        if(loaded)return;
        System.loadLibrary("loom_mls_jni");
        loaded=true;
    }
    public static byte[] request(byte[] utf8Request){
        if(utf8Request==null||utf8Request.length==0||utf8Request.length>MAX_WIRE_BYTES)
            throw new IllegalArgumentException("Invalid MLS request length");
        load();
        byte[] response=requestNative(utf8Request);
        if(response==null||response.length==0||response.length>MAX_WIRE_BYTES)
            throw new IllegalStateException("Invalid MLS native response");
        return response;
    }
    private static native byte[] requestNative(byte[] utf8Request);
}
