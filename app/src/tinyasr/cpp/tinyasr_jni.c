#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include "tinyasr.h"
#include "tinylid.h"

#define JNI_METHOD(name) Java_com_dimowner_audiorecorder_v2_transcription_TinyAsrNative_##name
#define FILE_PTR(handle) ((tinyasr_file *)(intptr_t)(handle))

static void fail(JNIEnv *env, const char *reason) {
    jclass error = (*env)->FindClass(env, "java/io/IOException");
    if (error) (*env)->ThrowNew(env, error, reason);
}

JNIEXPORT jlong JNICALL JNI_METHOD(open)(JNIEnv *env, jobject self, jstring path,
                                         jstring vad_path, jint threads) {
    (void)self;
    const char *model = (*env)->GetStringUTFChars(env, path, NULL);
    if (!model) return 0;
    const char *vad = (*env)->GetStringUTFChars(env, vad_path, NULL);
    if (!vad) {
        (*env)->ReleaseStringUTFChars(env, path, model);
        return 0;
    }
    char err[512] = {0};
    tinyasr_models *models = tinyasr_load_file(model, vad, err, sizeof(err));
    (*env)->ReleaseStringUTFChars(env, vad_path, vad);
    (*env)->ReleaseStringUTFChars(env, path, model);
    if (!models) {
        fail(env, err);
        return 0;
    }
    tinyasr_set_threads(models, (uint32_t)threads);
    return (jlong)(intptr_t)models;
}

JNIEXPORT void JNICALL JNI_METHOD(close)(JNIEnv *env, jobject self, jlong handle) {
    (void)env;
    (void)self;
    tinyasr_free((tinyasr_models *)(intptr_t)handle);
}

JNIEXPORT jstring JNICALL JNI_METHOD(detect)(JNIEnv *env, jobject self, jbyteArray weights,
        jbyteArray vad, jint threads, jfloatArray input, jint count) {
    (void)self;
    if (count < 1 || count > (*env)->GetArrayLength(env, input)) {
        fail(env, "Invalid TinyLID audio length");
        return NULL;
    }
    const jsize size = (*env)->GetArrayLength(env, weights);
    const jsize vad_size = (*env)->GetArrayLength(env, vad);
    jbyte *data = (*env)->GetByteArrayElements(env, weights, NULL);
    if (!data) return NULL;
    TinylidModel *model = tinylid_load((const uint8_t *)data, (size_t)size);
    (*env)->ReleaseByteArrayElements(env, weights, data, JNI_ABORT);
    if (!model) {
        fail(env, "Invalid TinyLID model");
        return NULL;
    }
    jstring result = NULL;
    float *pcm = NULL;
    data = (*env)->GetByteArrayElements(env, vad, NULL);
    if (!data) goto done;
    int status = tinylid_set_vad(model, (const uint8_t *)data, (size_t)vad_size);
    (*env)->ReleaseByteArrayElements(env, vad, data, JNI_ABORT);
    if (status != 0) {
        fail(env, "Cannot configure TinyLID speech detection");
        goto done;
    }
    // Never hold a JVM array across inference. Input is a bounded 16 kHz window.
    pcm = malloc((size_t)count * sizeof(float));
    if (!pcm) {
        fail(env, "Cannot allocate TinyLID audio buffer");
        goto done;
    }
    (*env)->GetFloatArrayRegion(env, input, 0, count, pcm);
    if ((*env)->ExceptionCheck(env)) goto done;
    tinylid_set_threads(model, (uint32_t)threads);
    char lang[32] = {0};
    status = tinylid_detect(model, pcm, (size_t)count, "ru,en", lang, sizeof(lang), NULL);
    if (status < 0) fail(env, "TinyLID detection failed");
    if (status == 1) result = (*env)->NewStringUTF(env, lang);
done:
    free(pcm);
    tinylid_free(model);
    return result;
}

JNIEXPORT jlong JNICALL JNI_METHOD(begin)(JNIEnv *env, jobject self, jlong handle, jboolean english) {
    (void)self;
    char err[512] = {0};
    tinyasr_file *file = tinyasr_file_new((tinyasr_models *)(intptr_t)handle, english ? "en" : "ru", 4, err, sizeof(err));
    if (!file) fail(env, err);
    return (jlong)(intptr_t)file;
}

JNIEXPORT void JNICALL JNI_METHOD(push)(JNIEnv *env, jobject self, jlong handle, jfloatArray input,
                                        jint offset, jint count) {
    (void)self;
    // Copy up to one second. Never pin a Java array while the model is running.
    float samples[16000];
    if (count < 0 || count > 16000) {
        fail(env, "Invalid TinyASR block length");
        return;
    }
    (*env)->GetFloatArrayRegion(env, input, offset, count, samples);
    if (!(*env)->ExceptionCheck(env)) tinyasr_file_push(FILE_PTR(handle), samples, (size_t)count);
}

JNIEXPORT jbyteArray JNICALL JNI_METHOD(next)(JNIEnv *env, jobject self, jlong handle) {
    (void)self;
    const char *words = tinyasr_file_next(FILE_PTR(handle));
    if (!words) return NULL;
    // The UTF-8 buffer belongs to the decoder until the next call.
    jsize size = (jsize)strlen(words);
    jbyteArray result = (*env)->NewByteArray(env, size);
    if (result) (*env)->SetByteArrayRegion(env, result, 0, size, (const jbyte *)words);
    return result;
}

JNIEXPORT void JNICALL JNI_METHOD(finish)(JNIEnv *env, jobject self, jlong handle) {
    (void)env;
    (void)self;
    tinyasr_file_finish(FILE_PTR(handle));
}

JNIEXPORT void JNICALL JNI_METHOD(end)(JNIEnv *env, jobject self, jlong handle) {
    (void)env;
    (void)self;
    tinyasr_file_free(FILE_PTR(handle));
}
