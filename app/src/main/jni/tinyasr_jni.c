#define _GNU_SOURCE
#include <jni.h>
#include <sched.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "tinyasr.h"

static double monotonic_seconds(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (double)ts.tv_sec + (double)ts.tv_nsec * 1e-9;
}

static int pin_to_big_cores(void) {
    int cap[CPU_SETSIZE];
    int n = 0;
    int max = 0;
    int big = 0;
    for (; n < CPU_SETSIZE; n++) {
        char path[64];
        snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        FILE *f = fopen(path, "r");
        if (f == NULL) break;
        if (fscanf(f, "%d", &cap[n]) != 1) cap[n] = 0;
        fclose(f);
        if (cap[n] > max) max = cap[n];
    }
    if (n <= 0 || max <= 0) return 0;
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < n; i++) {
        if (cap[i] * 10 >= max * 9) {
            CPU_SET(i, &set);
            big++;
        }
    }
    if (big > 0) {
        sched_setaffinity(0, sizeof(set), &set);
    }
    return big;
}

JNIEXPORT jint JNICALL
Java_com_glidevoice_keyboard_TinyAsrEngine_nativeVersion(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return (jint)tinyasr_version();
}

JNIEXPORT jlong JNICALL
Java_com_glidevoice_keyboard_TinyAsrEngine_nativeLoadFile(
    JNIEnv *env, jclass clazz, jstring asrPath, jstring vadPath, jint threads
) {
    (void)clazz;
    if (asrPath == NULL || vadPath == NULL) return 0;

    const char *asr = (*env)->GetStringUTFChars(env, asrPath, NULL);
    const char *vad = (*env)->GetStringUTFChars(env, vadPath, NULL);
    if (asr == NULL || vad == NULL) {
        if (asr != NULL) (*env)->ReleaseStringUTFChars(env, asrPath, asr);
        if (vad != NULL) (*env)->ReleaseStringUTFChars(env, vadPath, vad);
        return 0;
    }

    char err[512];
    err[0] = '\0';
    tinyasr_models *m = tinyasr_load_file(asr, vad, err, sizeof(err));
    (*env)->ReleaseStringUTFChars(env, asrPath, asr);
    (*env)->ReleaseStringUTFChars(env, vadPath, vad);

    if (m == NULL) {
        jclass ex = (*env)->FindClass(env, "java/lang/RuntimeException");
        if (ex != NULL) {
            (*env)->ThrowNew(env, ex, err[0] ? err : "tinyasr_load_file failed");
        }
        return 0;
    }

    int use_threads = (int)threads;
    if (use_threads <= 0) {
        int big = pin_to_big_cores();
        use_threads = big > 0 ? (big > 2 ? 2 : big) : 2;
    }
    tinyasr_set_threads(m, (uint32_t)use_threads);
    return (jlong)(uintptr_t)m;
}

JNIEXPORT void JNICALL
Java_com_glidevoice_keyboard_TinyAsrEngine_nativeFreeModels(JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    tinyasr_models *m = (tinyasr_models *)(uintptr_t)handle;
    tinyasr_free(m);
}

JNIEXPORT jint JNICALL
Java_com_glidevoice_keyboard_TinyAsrEngine_nativePinBigCores(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return (jint)pin_to_big_cores();
}

JNIEXPORT jlong JNICALL
Java_com_glidevoice_keyboard_TinyAsrEngine_nativeSessionNew(
    JNIEnv *env, jclass clazz, jlong modelsHandle, jstring langStr, jint beam, jboolean lowCpu
) {
    (void)clazz;
    tinyasr_models *m = (tinyasr_models *)(uintptr_t)modelsHandle;
    if (m == NULL) return 0;

    const char *lang = langStr != NULL ? (*env)->GetStringUTFChars(env, langStr, NULL) : NULL;
    char err[512];
    err[0] = '\0';
    tinyasr_session *s = tinyasr_session_new(
        m,
        lang != NULL ? lang : "en",
        monotonic_seconds,
        (uint32_t)(beam > 0 ? beam : 4),
        lowCpu ? 1 : 0,
        err,
        sizeof(err)
    );
    if (lang != NULL) (*env)->ReleaseStringUTFChars(env, langStr, lang);

    if (s == NULL) {
        jclass ex = (*env)->FindClass(env, "java/lang/RuntimeException");
        if (ex != NULL) {
            (*env)->ThrowNew(env, ex, err[0] ? err : "tinyasr_session_new failed");
        }
        return 0;
    }
    return (jlong)(uintptr_t)s;
}

JNIEXPORT jstring JNICALL
Java_com_glidevoice_keyboard_TinyAsrEngine_nativeSessionPush(
    JNIEnv *env, jclass clazz, jlong sessionHandle, jfloatArray pcm, jint len
) {
    (void)clazz;
    tinyasr_session *s = (tinyasr_session *)(uintptr_t)sessionHandle;
    if (s == NULL || pcm == NULL || len <= 0) {
        return (*env)->NewStringUTF(env, "[]");
    }

    jfloat *buf = (*env)->GetFloatArrayElements(env, pcm, NULL);
    if (buf == NULL) return (*env)->NewStringUTF(env, "[]");

    const char *json = tinyasr_session_push(s, (const float *)buf, (size_t)len);
    (*env)->ReleaseFloatArrayElements(env, pcm, buf, JNI_ABORT);

    return (*env)->NewStringUTF(env, json != NULL ? json : "[]");
}

JNIEXPORT jstring JNICALL
Java_com_glidevoice_keyboard_TinyAsrEngine_nativeSessionFinish(
    JNIEnv *env, jclass clazz, jlong sessionHandle
) {
    (void)clazz;
    tinyasr_session *s = (tinyasr_session *)(uintptr_t)sessionHandle;
    if (s == NULL) return (*env)->NewStringUTF(env, "[]");

    const char *json = tinyasr_session_finish(s);
    return (*env)->NewStringUTF(env, json != NULL ? json : "[]");
}

JNIEXPORT void JNICALL
Java_com_glidevoice_keyboard_TinyAsrEngine_nativeSessionFree(
    JNIEnv *env, jclass clazz, jlong sessionHandle
) {
    (void)env;
    (void)clazz;
    tinyasr_session *s = (tinyasr_session *)(uintptr_t)sessionHandle;
    tinyasr_session_free(s);
}
