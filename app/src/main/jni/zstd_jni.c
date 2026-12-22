/* JNI bridge to libzstd's streaming decompressor (ZstdDecoder.kt). */
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <zstd.h>
#include <zstd_errors.h>

JNIEXPORT jlong JNICALL
Java_com_nikosm_filemanager_ui_ZstdDecoder_nativeCreate(JNIEnv *env, jclass cls) {
    (void) env; (void) cls;
    ZSTD_DStream *ds = ZSTD_createDStream();
    if (ds == NULL) return 0;
    size_t r = ZSTD_initDStream(ds);
    if (ZSTD_isError(r)) {
        ZSTD_freeDStream(ds);
        return 0;
    }
    return (jlong) (intptr_t) ds;
}

JNIEXPORT void JNICALL
Java_com_nikosm_filemanager_ui_ZstdDecoder_nativeFree(JNIEnv *env, jclass cls, jlong handle) {
    (void) env; (void) cls;
    if (handle != 0) ZSTD_freeDStream((ZSTD_DStream *) (intptr_t) handle);
}

/* One ZSTD_decompressStream step: returns bytes written to dst, or a negative error code.
 * info[0] = input bytes consumed, info[1] = ZSTD hint (0 = current frame complete). */
JNIEXPORT jint JNICALL
Java_com_nikosm_filemanager_ui_ZstdDecoder_nativeDecompress(JNIEnv *env, jclass cls, jlong handle,
        jbyteArray src, jint srcOff, jint srcLen, jbyteArray dst, jint dstOff, jint dstCap,
        jintArray info) {
    (void) cls;
    if (handle == 0) return -(jint) ZSTD_error_GENERIC;
    ZSTD_DStream *ds = (ZSTD_DStream *) (intptr_t) handle;
    jbyte *in = (*env)->GetPrimitiveArrayCritical(env, src, NULL);
    if (in == NULL) return -(jint) ZSTD_error_GENERIC;
    jbyte *out = (*env)->GetPrimitiveArrayCritical(env, dst, NULL);
    if (out == NULL) {
        (*env)->ReleasePrimitiveArrayCritical(env, src, in, JNI_ABORT);
        return -(jint) ZSTD_error_GENERIC;
    }
    ZSTD_inBuffer ib = { in + srcOff, (size_t) srcLen, 0 };
    ZSTD_outBuffer ob = { out + dstOff, (size_t) dstCap, 0 };
    size_t r = ZSTD_decompressStream(ds, &ob, &ib);
    jint used = (jint) ib.pos;
    jint written = (jint) ob.pos;
    int errcode = ZSTD_isError(r) ? (int) ZSTD_getErrorCode(r) : 0;
    (*env)->ReleasePrimitiveArrayCritical(env, src, in, JNI_ABORT);
    (*env)->ReleasePrimitiveArrayCritical(env, dst, out, 0);
    jint values[2];
    values[0] = used;
    values[1] = errcode != 0 ? -1 : (jint) r;
    (*env)->SetIntArrayRegion(env, info, 0, 2, values);
    if (errcode != 0) return -errcode;
    return written;
}
