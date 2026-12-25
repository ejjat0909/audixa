#include <jni.h>
#include <stdlib.h>
#include <stdint.h>
#include "lame/lame.h"

JNIEXPORT jlong JNICALL Java_com_ijat_audioflow_Mp3Encoder_nInit(JNIEnv *env, jclass c, jint channels, jint rate, jint kbps) {
    lame_t l = lame_init();
    if (!l) return 0;
    lame_set_in_samplerate(l, rate);
    lame_set_num_channels(l, channels);
    lame_set_mode(l, channels == 1 ? MONO : JOINT_STEREO);
    lame_set_brate(l, kbps);
    lame_set_quality(l, 2);
    if (lame_init_params(l) < 0) { lame_close(l); return 0; }
    return (jlong)(intptr_t)l;
}

JNIEXPORT jint JNICALL Java_com_ijat_audioflow_Mp3Encoder_nEncode(JNIEnv *env, jclass c, jlong h, jshortArray pcm, jint frames, jint channels, jbyteArray out) {
    lame_t l = (lame_t)(intptr_t)h;
    jshort *in = (*env)->GetShortArrayElements(env, pcm, NULL);
    jbyte *o = (*env)->GetByteArrayElements(env, out, NULL);
    jsize cap = (*env)->GetArrayLength(env, out);
    int n = channels == 1
        ? lame_encode_buffer(l, in, in, frames, (unsigned char*)o, cap)
        : lame_encode_buffer_interleaved(l, in, frames, (unsigned char*)o, cap);
    (*env)->ReleaseShortArrayElements(env, pcm, in, JNI_ABORT);
    (*env)->ReleaseByteArrayElements(env, out, o, 0);
    return n;
}

JNIEXPORT jint JNICALL Java_com_ijat_audioflow_Mp3Encoder_nFlush(JNIEnv *env, jclass c, jlong h, jbyteArray out) {
    lame_t l = (lame_t)(intptr_t)h;
    jbyte *o = (*env)->GetByteArrayElements(env, out, NULL);
    int n = lame_encode_flush(l, (unsigned char*)o, (*env)->GetArrayLength(env, out));
    (*env)->ReleaseByteArrayElements(env, out, o, 0);
    return n;
}

JNIEXPORT void JNICALL Java_com_ijat_audioflow_Mp3Encoder_nClose(JNIEnv *env, jclass c, jlong h) {
    if (h) lame_close((lame_t)(intptr_t)h);
}
