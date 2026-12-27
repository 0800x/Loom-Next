/*
 * Loom Next JNI transport for the unmodified Loom MLS core C ABI.
 * SPDX-License-Identifier: GPL-3.0-only
 * The caller owns the input/output Java arrays and must wipe sensitive bytes.
 * This module performs no cryptographic operations and has no fallback.
 */
#include <jni.h>
#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>

typedef struct {
    uint8_t *data;
    size_t len;
} LoomMlsOutput;

extern LoomMlsOutput *loom_mls_request(const uint8_t *data, size_t len);
extern void loom_mls_release(LoomMlsOutput *output);

/* Native ABI supports 128 MiB. Keep an intentionally tighter mobile bridge
 * bound until the typed coordinator acquires explicit memory/state budgets. */
#define MAX_WIRE_BYTES ((size_t)16 * 1024 * 1024)

static void wipe(void *bytes, size_t len) {
    volatile uint8_t *p = (volatile uint8_t *)bytes;
    while (len-- != 0) *p++ = 0;
}

static void failure(JNIEnv *env, const char *type, const char *message) {
    if ((*env)->ExceptionCheck(env)) return;
    jclass exception = (*env)->FindClass(env, type);
    if (exception != NULL) {
        (*env)->ThrowNew(env, exception, message);
        (*env)->DeleteLocalRef(env, exception);
    }
}

JNIEXPORT jbyteArray JNICALL
Java_io_loom_next_mls_NativeMlsBridge_requestNative(JNIEnv *env, jclass type,
                                                    jbyteArray request) {
    (void)type;
    if (request == NULL) {
        failure(env, "java/lang/IllegalArgumentException", "Missing MLS request");
        return NULL;
    }
    const jsize length = (*env)->GetArrayLength(env, request);
    if (length <= 0 || (size_t)length > MAX_WIRE_BYTES) {
        failure(env, "java/lang/IllegalArgumentException", "MLS request exceeds bridge bound");
        return NULL;
    }

    /* Never pin a Java array or hold a JNI critical section across a Rust call. */
    uint8_t *input = (uint8_t *)malloc((size_t)length);
    if (input == NULL) {
        failure(env, "java/lang/OutOfMemoryError", "MLS request allocation failed");
        return NULL;
    }
    (*env)->GetByteArrayRegion(env, request, 0, length, (jbyte *)input);
    if ((*env)->ExceptionCheck(env)) {
        wipe(input, (size_t)length);
        free(input);
        return NULL;
    }

    LoomMlsOutput *output = loom_mls_request(input, (size_t)length);
    wipe(input, (size_t)length);
    free(input);

    jbyteArray result = NULL;
    if (output == NULL || output->data == NULL ||
        output->len == 0 || output->len > MAX_WIRE_BYTES ||
        output->len > (size_t)INT32_MAX) {
        failure(env, "java/lang/IllegalStateException", "Invalid MLS native response");
        goto done;
    }
    result = (*env)->NewByteArray(env, (jsize)output->len);
    if (result == NULL || (*env)->ExceptionCheck(env)) goto done;
    (*env)->SetByteArrayRegion(env, result, 0, (jsize)output->len,
                              (const jbyte *)output->data);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->DeleteLocalRef(env, result);
        result = NULL;
    }
done:
    /* Release invokes the core's own zeroizing deallocator. Never free Rust
     * allocated buffers in libc; release exactly once even on JNI error. */
    if (output != NULL) loom_mls_release(output);
    return result;
}
