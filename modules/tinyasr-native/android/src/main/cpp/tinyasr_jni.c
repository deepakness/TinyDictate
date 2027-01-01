#define _GNU_SOURCE
#include <android/log.h>
#include <jni.h>
#include <sched.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "tinyasr.h"
#include "tinylid.h"

#define LOG_TAG "TinyAsrJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

static double monotonic_seconds(void) {
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) {
        return 0.0;
    }
    return (double)ts.tv_sec + (double)ts.tv_nsec * 1e-9;
}

static void throw_runtime_exception(JNIEnv *env, const char *message) {
    jclass ex_cls = (*env)->FindClass(env, "java/lang/RuntimeException");
    if (ex_cls != NULL) {
        (*env)->ThrowNew(env, ex_cls, message != NULL ? message : "TinyASR native error");
    }
}

/* Cores with at least min_percent of the fastest core's capacity. 0: unknown, and nothing is pinned. */
static int cores_at_least(int min_percent, int pin) {
    int cap[CPU_SETSIZE];
    int n = 0;
    int max_cap = 0;
    int big = 0;
    for (; n < CPU_SETSIZE; n++) {
        char path[64];
        snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        FILE *f = fopen(path, "r");
        if (f == NULL) {
            break;
        }
        if (fscanf(f, "%d", &cap[n]) != 1) {
            cap[n] = 0;
        }
        fclose(f);
        if (cap[n] > max_cap) {
            max_cap = cap[n];
        }
    }
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < n; i++) {
        if (max_cap > 0 && cap[i] * 100 >= max_cap * min_percent) {
            CPU_SET(i, &set);
            big++;
        }
    }
    if (big > 0 && pin) {
        if (sched_setaffinity(0, sizeof(set), &set) != 0) {
            return 0;
        }
    }
    return big;
}

JNIEXPORT jint JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeVersion(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return (jint)tinyasr_version();
}

JNIEXPORT jint JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativePinToBigCores(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    int big = cores_at_least(90, 1);
    LOGI("Pinned engine thread to %d big cores", big);
    return (jint)big;
}

/* Files are transcribed in separate pieces, so unlike the steps of one pass they can also use the middle cores. */
JNIEXPORT jint JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeFastCoreCount(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return (jint)cores_at_least(50, 0);
}

JNIEXPORT jint JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativePinToFastCores(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return (jint)cores_at_least(50, 1);
}

JNIEXPORT jlong JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeLoadFile(
    JNIEnv *env,
    jclass clazz,
    jstring j_asr_path,
    jstring j_vad_path
) {
    (void)clazz;
    if (j_asr_path == NULL || j_vad_path == NULL) {
        throw_runtime_exception(env, "ASR or VAD path is null");
        return 0;
    }

    const char *asr_path = (*env)->GetStringUTFChars(env, j_asr_path, NULL);
    const char *vad_path = (*env)->GetStringUTFChars(env, j_vad_path, NULL);
    char err[512];
    err[0] = '\0';

    tinyasr_models *models = tinyasr_load_file(asr_path, vad_path, err, sizeof(err));

    (*env)->ReleaseStringUTFChars(env, j_asr_path, asr_path);
    (*env)->ReleaseStringUTFChars(env, j_vad_path, vad_path);

    if (models == NULL) {
        LOGE("tinyasr_load_file failed: %s", err);
        throw_runtime_exception(env, err[0] != '\0' ? err : "tinyasr_load_file failed");
        return 0;
    }

    return (jlong)(uintptr_t)models;
}

JNIEXPORT jboolean JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeSetParaFile(
    JNIEnv *env,
    jclass clazz,
    jlong model_ptr,
    jstring j_para_path
) {
    (void)clazz;
    tinyasr_models *models = (tinyasr_models *)(uintptr_t)model_ptr;
    if (models == NULL) {
        return JNI_FALSE;
    }
    char err[512];
    err[0] = '\0';
    if (j_para_path == NULL) {
        int ok = tinyasr_set_para(models, NULL, 0, err, sizeof(err));
        return ok ? JNI_TRUE : JNI_FALSE;
    }

    const char *para_path = (*env)->GetStringUTFChars(env, j_para_path, NULL);
    int ok = tinyasr_set_para_file(models, para_path, err, sizeof(err));
    (*env)->ReleaseStringUTFChars(env, j_para_path, para_path);

    if (!ok) {
        LOGE("tinyasr_set_para_file failed: %s", err);
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeSetThreads(
    JNIEnv *env,
    jclass clazz,
    jlong model_ptr,
    jint threads
) {
    (void)env;
    (void)clazz;
    tinyasr_models *models = (tinyasr_models *)(uintptr_t)model_ptr;
    if (models != NULL && threads > 0) {
        tinyasr_set_threads(models, (uint32_t)threads);
    }
}

JNIEXPORT jint JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeChunkMs(
    JNIEnv *env,
    jclass clazz,
    jlong model_ptr
) {
    (void)env;
    (void)clazz;
    const tinyasr_models *models = (const tinyasr_models *)(uintptr_t)model_ptr;
    return (jint)tinyasr_chunk_ms(models);
}

JNIEXPORT jobjectArray JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeGetLanguages(
    JNIEnv *env,
    jclass clazz,
    jlong model_ptr
) {
    (void)clazz;
    const tinyasr_models *models = (const tinyasr_models *)(uintptr_t)model_ptr;
    uint32_t count = tinyasr_lang_count(models);
    jclass string_cls = (*env)->FindClass(env, "java/lang/String");
    jobjectArray result = (*env)->NewObjectArray(env, (jsize)count, string_cls, NULL);
    if (result == NULL) {
        return NULL;
    }
    for (uint32_t i = 0; i < count; i++) {
        const char *lang = tinyasr_lang(models, i);
        jstring j_lang = (*env)->NewStringUTF(env, lang != NULL ? lang : "");
        (*env)->SetObjectArrayElement(env, result, (jsize)i, j_lang);
        (*env)->DeleteLocalRef(env, j_lang);
    }
    return result;
}

JNIEXPORT void JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeFreeModel(
    JNIEnv *env,
    jclass clazz,
    jlong model_ptr
) {
    (void)env;
    (void)clazz;
    tinyasr_models *models = (tinyasr_models *)(uintptr_t)model_ptr;
    if (models != NULL) {
        tinyasr_free(models);
    }
}

JNIEXPORT jlong JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeSessionNew(
    JNIEnv *env,
    jclass clazz,
    jlong model_ptr,
    jstring j_lang,
    jint beam,
    jboolean low_cpu
) {
    (void)clazz;
    const tinyasr_models *models = (const tinyasr_models *)(uintptr_t)model_ptr;
    if (models == NULL || j_lang == NULL) {
        throw_runtime_exception(env, "Model pointer or language is null");
        return 0;
    }

    const char *lang = (*env)->GetStringUTFChars(env, j_lang, NULL);
    char err[512];
    err[0] = '\0';

    tinyasr_session *session = tinyasr_session_new(
        models,
        lang,
        monotonic_seconds,
        (uint32_t)(beam >= 0 ? beam : 0),
        low_cpu ? 1 : 0,
        err,
        sizeof(err)
    );

    (*env)->ReleaseStringUTFChars(env, j_lang, lang);

    if (session == NULL) {
        LOGE("tinyasr_session_new failed: %s", err);
        throw_runtime_exception(env, err[0] != '\0' ? err : "tinyasr_session_new failed");
        return 0;
    }

    return (jlong)(uintptr_t)session;
}

JNIEXPORT jstring JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeSessionPush(
    JNIEnv *env,
    jclass clazz,
    jlong session_ptr,
    jfloatArray j_pcm,
    jint length
) {
    (void)clazz;
    tinyasr_session *session = (tinyasr_session *)(uintptr_t)session_ptr;
    if (session == NULL || j_pcm == NULL || length <= 0) {
        return (*env)->NewStringUTF(env, "[]");
    }

    jsize arr_len = (*env)->GetArrayLength(env, j_pcm);
    if (arr_len <= 0) {
        return (*env)->NewStringUTF(env, "[]");
    }
    size_t n = (size_t)(length < arr_len ? length : arr_len);

    jfloat *pcm = (*env)->GetFloatArrayElements(env, j_pcm, NULL);
    if (pcm == NULL) {
        return (*env)->NewStringUTF(env, "[]");
    }

    const char *json = tinyasr_session_push(session, pcm, n);
    (*env)->ReleaseFloatArrayElements(env, j_pcm, pcm, JNI_ABORT);

    return (*env)->NewStringUTF(env, json != NULL ? json : "[]");
}

JNIEXPORT jstring JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeSessionFinish(
    JNIEnv *env,
    jclass clazz,
    jlong session_ptr
) {
    (void)clazz;
    tinyasr_session *session = (tinyasr_session *)(uintptr_t)session_ptr;
    if (session == NULL) {
        return (*env)->NewStringUTF(env, "[]");
    }
    const char *json = tinyasr_session_finish(session);
    return (*env)->NewStringUTF(env, json != NULL ? json : "[]");
}

JNIEXPORT void JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeSessionSetContext(
    JNIEnv *env,
    jclass clazz,
    jlong session_ptr,
    jstring j_title,
    jstring j_description,
    jstring j_caption,
    jfloat score
) {
    (void)clazz;
    tinyasr_session *session = (tinyasr_session *)(uintptr_t)session_ptr;
    if (session == NULL) return;
    const char *title = j_title != NULL ? (*env)->GetStringUTFChars(env, j_title, NULL) : NULL;
    const char *desc = j_description != NULL ? (*env)->GetStringUTFChars(env, j_description, NULL) : NULL;
    const char *caption = j_caption != NULL ? (*env)->GetStringUTFChars(env, j_caption, NULL) : NULL;
    tinyasr_session_set_context(session, title, desc, caption, score);
    if (title != NULL) (*env)->ReleaseStringUTFChars(env, j_title, title);
    if (desc != NULL) (*env)->ReleaseStringUTFChars(env, j_description, desc);
    if (caption != NULL) (*env)->ReleaseStringUTFChars(env, j_caption, caption);
}

JNIEXPORT void JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeSessionFree(
    JNIEnv *env,
    jclass clazz,
    jlong session_ptr
) {
    (void)env;
    (void)clazz;
    tinyasr_session *session = (tinyasr_session *)(uintptr_t)session_ptr;
    if (session != NULL) {
        tinyasr_session_free(session);
    }
}

JNIEXPORT jlong JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeFileNew(
    JNIEnv *env,
    jclass clazz,
    jlong model_ptr,
    jstring j_lang,
    jint beam
) {
    (void)clazz;
    const tinyasr_models *models = (const tinyasr_models *)(uintptr_t)model_ptr;
    if (models == NULL || j_lang == NULL) {
        throw_runtime_exception(env, "Model pointer or language is null");
        return 0;
    }
    const char *lang = (*env)->GetStringUTFChars(env, j_lang, NULL);
    char err[512];
    err[0] = '\0';
    tinyasr_file *file = tinyasr_file_new(
        models,
        lang,
        (uint32_t)(beam >= 0 ? beam : 0),
        err,
        sizeof(err)
    );
    (*env)->ReleaseStringUTFChars(env, j_lang, lang);
    if (file == NULL) {
        throw_runtime_exception(env, err[0] != '\0' ? err : "tinyasr_file_new failed");
        return 0;
    }
    return (jlong)(uintptr_t)file;
}

JNIEXPORT void JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeFileSetContext(
    JNIEnv *env,
    jclass clazz,
    jlong file_ptr,
    jstring j_title,
    jstring j_description,
    jstring j_caption,
    jfloat score
) {
    (void)clazz;
    tinyasr_file *file = (tinyasr_file *)(uintptr_t)file_ptr;
    if (file == NULL) return;
    const char *title = j_title != NULL ? (*env)->GetStringUTFChars(env, j_title, NULL) : NULL;
    const char *desc = j_description != NULL ? (*env)->GetStringUTFChars(env, j_description, NULL) : NULL;
    const char *caption = j_caption != NULL ? (*env)->GetStringUTFChars(env, j_caption, NULL) : NULL;
    tinyasr_file_set_context(file, title, desc, caption, score);
    if (title != NULL) (*env)->ReleaseStringUTFChars(env, j_title, title);
    if (desc != NULL) (*env)->ReleaseStringUTFChars(env, j_description, desc);
    if (caption != NULL) (*env)->ReleaseStringUTFChars(env, j_caption, caption);
}

JNIEXPORT void JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeFilePush(
    JNIEnv *env,
    jclass clazz,
    jlong file_ptr,
    jfloatArray j_pcm,
    jint length
) {
    (void)clazz;
    tinyasr_file *file = (tinyasr_file *)(uintptr_t)file_ptr;
    if (file == NULL || j_pcm == NULL || length <= 0) return;
    jsize arr_len = (*env)->GetArrayLength(env, j_pcm);
    if (arr_len <= 0) return;
    size_t n = (size_t)(length < arr_len ? length : arr_len);
    jfloat *pcm = (*env)->GetFloatArrayElements(env, j_pcm, NULL);
    if (pcm == NULL) return;
    tinyasr_file_push(file, pcm, n);
    (*env)->ReleaseFloatArrayElements(env, j_pcm, pcm, JNI_ABORT);
}

JNIEXPORT void JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeFileFinish(
    JNIEnv *env,
    jclass clazz,
    jlong file_ptr
) {
    (void)env;
    (void)clazz;
    tinyasr_file *file = (tinyasr_file *)(uintptr_t)file_ptr;
    if (file != NULL) {
        tinyasr_file_finish(file);
    }
}

JNIEXPORT jstring JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeFileNext(
    JNIEnv *env,
    jclass clazz,
    jlong file_ptr
) {
    (void)clazz;
    tinyasr_file *file = (tinyasr_file *)(uintptr_t)file_ptr;
    if (file == NULL) return NULL;
    const char *piece = tinyasr_file_next(file);
    if (piece == NULL) return NULL;
    return (*env)->NewStringUTF(env, piece);
}

JNIEXPORT jfloat JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeFileProgress(
    JNIEnv *env,
    jclass clazz,
    jlong file_ptr
) {
    (void)env;
    (void)clazz;
    const tinyasr_file *file = (const tinyasr_file *)(uintptr_t)file_ptr;
    return (jfloat)tinyasr_file_progress(file);
}

JNIEXPORT jfloat JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeFilePosition(
    JNIEnv *env,
    jclass clazz,
    jlong file_ptr
) {
    (void)env;
    (void)clazz;
    const tinyasr_file *file = (const tinyasr_file *)(uintptr_t)file_ptr;
    return (jfloat)tinyasr_file_position(file);
}

JNIEXPORT void JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeFileFree(
    JNIEnv *env,
    jclass clazz,
    jlong file_ptr
) {
    (void)env;
    (void)clazz;
    tinyasr_file *file = (tinyasr_file *)(uintptr_t)file_ptr;
    if (file != NULL) {
        tinyasr_file_free(file);
    }
}

JNIEXPORT jstring JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeTranscribePcm(
    JNIEnv *env,
    jclass clazz,
    jlong model_ptr,
    jstring j_lang,
    jfloatArray j_pcm,
    jint beam
) {
    (void)clazz;
    const tinyasr_models *models = (const tinyasr_models *)(uintptr_t)model_ptr;
    if (models == NULL || j_lang == NULL || j_pcm == NULL) {
        throw_runtime_exception(env, "Invalid arguments to nativeTranscribePcm");
        return NULL;
    }

    const char *lang = (*env)->GetStringUTFChars(env, j_lang, NULL);
    char err[512];
    err[0] = '\0';

    tinyasr_file *file = tinyasr_file_new(models, lang, (uint32_t)(beam >= 0 ? beam : 0), err, sizeof(err));
    (*env)->ReleaseStringUTFChars(env, j_lang, lang);

    if (file == NULL) {
        throw_runtime_exception(env, err[0] != '\0' ? err : "tinyasr_file_new failed");
        return NULL;
    }

    jsize arr_len = (*env)->GetArrayLength(env, j_pcm);
    jfloat *pcm = (*env)->GetFloatArrayElements(env, j_pcm, NULL);
    if (pcm == NULL) {
        tinyasr_file_free(file);
        throw_runtime_exception(env, "Failed to access PCM buffer");
        return NULL;
    }

    // Collect pieces as a JSON array of word arrays: [ [...], [...] ]
    size_t cap = 4096;
    size_t used = 1;
    char *out = (char *)malloc(cap);
    if (out == NULL) {
        (*env)->ReleaseFloatArrayElements(env, j_pcm, pcm, JNI_ABORT);
        tinyasr_file_free(file);
        throw_runtime_exception(env, "Out of memory");
        return NULL;
    }
    out[0] = '[';
    int first = 1;

    const size_t chunk = 16000; // 1 second chunks
    size_t offset = 0;
    while (offset < (size_t)arr_len) {
        size_t n = (size_t)arr_len - offset;
        if (n > chunk) n = chunk;
        tinyasr_file_push(file, pcm + offset, n);
        offset += n;

        const char *piece;
        while ((piece = tinyasr_file_next(file)) != NULL) {
            size_t plen = strlen(piece);
            if (used + plen + 4 >= cap) {
                while (used + plen + 4 >= cap) cap *= 2;
                char *grown = (char *)realloc(out, cap);
                if (grown == NULL) {
                    free(out);
                    (*env)->ReleaseFloatArrayElements(env, j_pcm, pcm, JNI_ABORT);
                    tinyasr_file_free(file);
                    throw_runtime_exception(env, "Out of memory");
                    return NULL;
                }
                out = grown;
            }
            if (!first) {
                out[used++] = ',';
            }
            first = 0;
            memcpy(out + used, piece, plen);
            used += plen;
        }
    }

    (*env)->ReleaseFloatArrayElements(env, j_pcm, pcm, JNI_ABORT);

    tinyasr_file_finish(file);
    const char *piece;
    while ((piece = tinyasr_file_next(file)) != NULL) {
        size_t plen = strlen(piece);
        if (used + plen + 4 >= cap) {
            while (used + plen + 4 >= cap) cap *= 2;
            char *grown = (char *)realloc(out, cap);
            if (grown == NULL) {
                free(out);
                tinyasr_file_free(file);
                throw_runtime_exception(env, "Out of memory");
                return NULL;
            }
            out = grown;
        }
        if (!first) {
            out[used++] = ',';
        }
        first = 0;
        memcpy(out + used, piece, plen);
        used += plen;
    }

    out[used++] = ']';
    out[used] = '\0';

    tinyasr_file_free(file);
    jstring result = (*env)->NewStringUTF(env, out);
    free(out);
    return result;
}

static uint8_t *read_entire_file(const char *path, size_t *out_len) {
    if (path == NULL || out_len == NULL) return NULL;
    FILE *f = fopen(path, "rb");
    if (f == NULL) return NULL;
    if (fseek(f, 0, SEEK_END) != 0) {
        fclose(f);
        return NULL;
    }
    long sz = ftell(f);
    if (sz <= 0 || sz > 128L * 1024L * 1024L) {
        fclose(f);
        return NULL;
    }
    rewind(f);
    uint8_t *buf = (uint8_t *)malloc((size_t)sz);
    if (buf == NULL) {
        fclose(f);
        return NULL;
    }
    size_t got = fread(buf, 1, (size_t)sz, f);
    fclose(f);
    if (got != (size_t)sz) {
        free(buf);
        return NULL;
    }
    *out_len = got;
    return buf;
}

JNIEXPORT jlong JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeLidLoadFile(
    JNIEnv *env,
    jclass clazz,
    jstring j_lid_path,
    jstring j_vad_path
) {
    (void)clazz;
    if (j_lid_path == NULL) {
        throw_runtime_exception(env, "TinyLID model path is null");
        return 0;
    }

    const char *lid_path = (*env)->GetStringUTFChars(env, j_lid_path, NULL);
    size_t lid_len = 0;
    uint8_t *lid_buf = read_entire_file(lid_path, &lid_len);
    (*env)->ReleaseStringUTFChars(env, j_lid_path, lid_path);

    if (lid_buf == NULL) {
        throw_runtime_exception(env, "Failed to read tinylid.bin from disk");
        return 0;
    }

    TinylidModel *lid = tinylid_load(lid_buf, lid_len);
    free(lid_buf);

    if (lid == NULL) {
        LOGE("tinylid_load failed");
        throw_runtime_exception(env, "tinylid_load failed: invalid tinylid.bin model");
        return 0;
    }

    if (j_vad_path != NULL) {
        const char *vad_path = (*env)->GetStringUTFChars(env, j_vad_path, NULL);
        size_t vad_len = 0;
        uint8_t *vad_buf = read_entire_file(vad_path, &vad_len);
        (*env)->ReleaseStringUTFChars(env, j_vad_path, vad_path);
        if (vad_buf != NULL) {
            int rc = tinylid_set_vad(lid, vad_buf, vad_len);
            free(vad_buf);
            if (rc != 0) {
                LOGE("tinylid_set_vad returned %d", rc);
            }
        }
    }

    LOGI("Loaded TinyLID (%u languages)", tinylid_num_languages(lid));
    return (jlong)(uintptr_t)lid;
}

JNIEXPORT void JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeLidSetThreads(
    JNIEnv *env,
    jclass clazz,
    jlong lid_ptr,
    jint threads
) {
    (void)env;
    (void)clazz;
    TinylidModel *lid = (TinylidModel *)(uintptr_t)lid_ptr;
    if (lid != NULL && threads > 0) {
        tinylid_set_threads(lid, (uint32_t)threads);
    }
}

JNIEXPORT jstring JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeLidDetect(
    JNIEnv *env,
    jclass clazz,
    jlong lid_ptr,
    jfloatArray j_pcm,
    jint length,
    jstring j_candidates
) {
    (void)clazz;
    const TinylidModel *lid = (const TinylidModel *)(uintptr_t)lid_ptr;
    if (lid == NULL || j_pcm == NULL || length <= 0) {
        return NULL;
    }

    jsize arr_len = (*env)->GetArrayLength(env, j_pcm);
    if (arr_len <= 0) {
        return NULL;
    }
    size_t n = (size_t)(length < arr_len ? length : arr_len);
    jfloat *pcm = (*env)->GetFloatArrayElements(env, j_pcm, NULL);
    if (pcm == NULL) {
        return NULL;
    }

    const char *candidates = NULL;
    if (j_candidates != NULL) {
        candidates = (*env)->GetStringUTFChars(env, j_candidates, NULL);
    }

    char lang_out[64];
    lang_out[0] = '\0';
    float prob = 0.0f;
    int32_t rc = tinylid_detect(lid, pcm, n, candidates, lang_out, sizeof(lang_out), &prob);

    if (candidates != NULL) {
        (*env)->ReleaseStringUTFChars(env, j_candidates, candidates);
    }
    (*env)->ReleaseFloatArrayElements(env, j_pcm, pcm, JNI_ABORT);

    if (rc != 1 || lang_out[0] == '\0') {
        return NULL;
    }

    char formatted[96];
    snprintf(formatted, sizeof(formatted), "%s:%.4f", lang_out, prob);
    return (*env)->NewStringUTF(env, formatted);
}

JNIEXPORT jint JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeLidSpeechSamples(
    JNIEnv *env,
    jclass clazz,
    jlong lid_ptr,
    jfloatArray j_pcm,
    jint length
) {
    (void)clazz;
    const TinylidModel *lid = (const TinylidModel *)(uintptr_t)lid_ptr;
    if (lid == NULL || j_pcm == NULL || length <= 0) {
        return -1;
    }
    jsize arr_len = (*env)->GetArrayLength(env, j_pcm);
    if (arr_len <= 0) {
        return -1;
    }
    size_t n = (size_t)(length < arr_len ? length : arr_len);
    jfloat *pcm = (*env)->GetFloatArrayElements(env, j_pcm, NULL);
    if (pcm == NULL) {
        return -1;
    }
    float *scratch = (float *)malloc(n * sizeof(float));
    if (scratch == NULL) {
        (*env)->ReleaseFloatArrayElements(env, j_pcm, pcm, JNI_ABORT);
        return -1;
    }
    int64_t speech_samples = tinylid_speech(lid, pcm, n, scratch);
    free(scratch);
    (*env)->ReleaseFloatArrayElements(env, j_pcm, pcm, JNI_ABORT);
    if (speech_samples < 0) return -1;
    return (jint)(speech_samples > (int64_t)n ? (int64_t)n : speech_samples);
}

/*
 * Single-pass TinyLID analysis: runs Silero VAD once (tinylid_speech), runs the neural encoder once
 * (tinylid_predict_parallel with exact=0 for fast short-clip tracking or exact=1 for 30s-padded
 * accuracy), and applies tinylid_restrict in microseconds.
 *
 * Returns "<speechSamples>|<code1>:<prob1>,<code2>:<prob2>,..." (or "<speechSamples>|" when VAD
 * found no speech, skipping the encoder completely).
 */
JNIEXPORT jstring JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeLidAnalyze(
    JNIEnv *env,
    jclass clazz,
    jlong lid_ptr,
    jfloatArray j_pcm,
    jint length,
    jstring j_candidates,
    jboolean exact
) {
    (void)clazz;
    const TinylidModel *lid = (const TinylidModel *)(uintptr_t)lid_ptr;
    if (lid == NULL || j_pcm == NULL || length <= 0) {
        return NULL;
    }

    uint32_t num_langs = tinylid_num_languages(lid);
    if (num_langs == 0) {
        return NULL;
    }

    jsize arr_len = (*env)->GetArrayLength(env, j_pcm);
    if (arr_len <= 0) {
        return NULL;
    }
    size_t n = (size_t)(length < arr_len ? length : arr_len);
    jfloat *pcm = (*env)->GetFloatArrayElements(env, j_pcm, NULL);
    if (pcm == NULL) {
        return NULL;
    }

    float *speech_buf = (float *)malloc(n * sizeof(float));
    if (speech_buf == NULL) {
        (*env)->ReleaseFloatArrayElements(env, j_pcm, pcm, JNI_ABORT);
        return NULL;
    }

    const float *audio_in = pcm;
    size_t audio_len = n;
    int64_t speech_samples = tinylid_speech(lid, pcm, n, speech_buf);
    if (speech_samples == 0) {
        free(speech_buf);
        (*env)->ReleaseFloatArrayElements(env, j_pcm, pcm, JNI_ABORT);
        return (*env)->NewStringUTF(env, "0|");
    } else if (speech_samples > 0) {
        audio_in = speech_buf;
        audio_len = (size_t)(speech_samples > (int64_t)n ? (int64_t)n : speech_samples);
        speech_samples = (int64_t)audio_len;
    } else {
        /* VAD not attached: treat full buffer as speech */
        speech_samples = (int64_t)n;
    }

    float *probs = (float *)calloc(num_langs, sizeof(float));
    if (probs == NULL) {
        free(speech_buf);
        (*env)->ReleaseFloatArrayElements(env, j_pcm, pcm, JNI_ABORT);
        return NULL;
    }

    int32_t rc = tinylid_predict_parallel(lid, audio_in, audio_len, 16000, exact ? 1 : 0, probs);
    free(speech_buf);
    (*env)->ReleaseFloatArrayElements(env, j_pcm, pcm, JNI_ABORT);

    if (rc != 0) {
        free(probs);
        return NULL;
    }

    if (j_candidates != NULL) {
        const char *candidates = (*env)->GetStringUTFChars(env, j_candidates, NULL);
        if (candidates != NULL) {
            if (candidates[0] != '\0') {
                rc = tinylid_restrict(lid, probs, candidates, probs);
            }
            (*env)->ReleaseStringUTFChars(env, j_candidates, candidates);
            if (rc != 0) {
                free(probs);
                return NULL;
            }
        }
    }

    size_t cap = (size_t)num_langs * 32 + 64;
    char *out = (char *)malloc(cap);
    if (out == NULL) {
        free(probs);
        return NULL;
    }

    int header = snprintf(out, cap, "%lld|", (long long)speech_samples);
    if (header < 0 || (size_t)header >= cap) {
        free(out);
        free(probs);
        return NULL;
    }
    size_t used = (size_t)header;
    int first = 1;
    for (uint32_t i = 0; i < num_langs; i++) {
        float p = probs[i];
        if (p < 0.0001f) continue;
        const char *code = tinylid_language(lid, i);
        if (code == NULL || code[0] == '\0') continue;
        size_t need = strlen(code) + 16;
        if (used + need >= cap) {
            cap = (used + need) * 2;
            char *grown = (char *)realloc(out, cap);
            if (grown == NULL) {
                free(out);
                free(probs);
                return NULL;
            }
            out = grown;
        }
        int wrote = snprintf(out + used, cap - used, "%s%s:%.4f", first ? "" : ",", code, p);
        if (wrote > 0 && (size_t)wrote < cap - used) {
            used += (size_t)wrote;
            first = 0;
        }
    }

    free(probs);
    jstring result = (*env)->NewStringUTF(env, out);
    free(out);
    return result;
}

JNIEXPORT void JNICALL
Java_expo_modules_tinyasr_engine_TinyAsrNative_nativeLidFree(
    JNIEnv *env,
    jclass clazz,
    jlong lid_ptr
) {
    (void)env;
    (void)clazz;
    TinylidModel *lid = (TinylidModel *)(uintptr_t)lid_ptr;
    if (lid != NULL) {
        tinylid_free(lid);
    }
}
