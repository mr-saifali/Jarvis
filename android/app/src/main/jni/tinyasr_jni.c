/* MARCUS — JNI bridge for Telegram's TinyASR (Apache-2.0, dkaraush/tinyasr).
 *
 * Built by scripts/build-tinyasr-android.sh into libtinyasr_jni.so alongside
 * libtinyasr.so for arm64-v8a; binaries are never committed.
 *
 * Audio contract: mono 16 kHz float PCM in [-1, 1], ONE language code per call.
 * Output: JSON array of pieces (each a JSON array of {"text","start","end"}).
 */
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include "tinyasr.h"

static tinyasr_models *g_models = NULL;
static char g_loaded_path[512] = {0};

static jstring jret(JNIEnv *env, const char *text) {
    return (*env)->NewStringUTF(env, text ? text : "");
}

JNIEXPORT jboolean JNICALL
Java_com_jarvis_agent_service_TinyAsrEngine_nativeAvailable(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return tinyasr_version() >= 8 ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_jarvis_agent_service_TinyAsrEngine_nativeLoad(
    JNIEnv *env, jclass cls, jstring asr_path_j, jstring vad_path_j
) {
    (void)cls;
    const char *asr = (*env)->GetStringUTFChars(env, asr_path_j, NULL);
    const char *vad = (*env)->GetStringUTFChars(env, vad_path_j, NULL);
    if (!asr || !vad) {
        if (asr) (*env)->ReleaseStringUTFChars(env, asr_path_j, asr);
        if (vad) (*env)->ReleaseStringUTFChars(env, vad_path_j, vad);
        return jret(env, "Cannot read model paths");
    }
    if (g_models && strcmp(g_loaded_path, asr) == 0) {
        (*env)->ReleaseStringUTFChars(env, asr_path_j, asr);
        (*env)->ReleaseStringUTFChars(env, vad_path_j, vad);
        return jret(env, "");
    }
    char err[512];
    err[0] = '\0';
    tinyasr_models *m = tinyasr_load_file(asr, vad, err, sizeof(err));
    (*env)->ReleaseStringUTFChars(env, asr_path_j, asr);
    (*env)->ReleaseStringUTFChars(env, vad_path_j, vad);
    if (!m) {
        return jret(env, err[0] ? err : "TinyASR model load failed");
    }
    if (g_models) tinyasr_free(g_models);
    g_models = m;
    tinyasr_set_threads(g_models, 2);
    strncpy(g_loaded_path, asr, sizeof(g_loaded_path) - 1);
    g_loaded_path[sizeof(g_loaded_path) - 1] = '\0';
    return jret(env, "");
}

JNIEXPORT jstring JNICALL
Java_com_jarvis_agent_service_TinyAsrEngine_nativeTranscribe(
    JNIEnv *env, jclass cls, jstring lang_j, jfloatArray pcm_j
) {
    (void)cls;
    if (!g_models) return jret(env, "");
    const char *lang = (*env)->GetStringUTFChars(env, lang_j, NULL);
    if (!lang) return jret(env, "");
    char err[512];
    err[0] = '\0';
    tinyasr_file *f = tinyasr_file_new(g_models, lang, 0, err, sizeof(err));
    (*env)->ReleaseStringUTFChars(env, lang_j, lang);
    if (!f) return jret(env, err[0] ? err : "TinyASR session failed");

    jsize n = (*env)->GetArrayLength(env, pcm_j);
    jfloat *pcm = (*env)->GetFloatArrayElements(env, pcm_j, NULL);
    if (pcm && n > 0) {
        const jsize chunk = 16000; /* 1 s at 16 kHz */
        for (jsize off = 0; off < n; off += chunk) {
            jsize len = (n - off < chunk) ? (n - off) : chunk;
            tinyasr_file_push(f, pcm + off, (size_t)len);
        }
    }
    if (pcm) (*env)->ReleaseFloatArrayElements(env, pcm_j, pcm, JNI_ABORT);
    tinyasr_file_finish(f);

    /* Join all returned JSON arrays into one outer array for Kotlin to parse. */
    size_t cap = 4096, used = 1;
    char *out = (char *)malloc(cap);
    if (!out) { tinyasr_file_free(f); return jret(env, ""); }
    out[0] = '[';
    const char *piece;
    int count = 0;
    while ((piece = tinyasr_file_next(f)) != NULL) {
        size_t len = strlen(piece);
        if (len == 0) continue;
        count++;
        size_t need = used + len + 3;
        if (need > cap) {
            while (cap < need) cap *= 2;
            char *grown = (char *)realloc(out, cap);
            if (!grown) { free(out); tinyasr_file_free(f); return jret(env, ""); }
            out = grown;
        }
        if (count > 1) out[used++] = ',';
        memcpy(out + used, piece, len);
        used += len;
    }
    if (used + 2 > cap) {
        char *grown = (char *)realloc(out, used + 2);
        if (!grown) { free(out); tinyasr_file_free(f); return jret(env, ""); }
        out = grown;
    }
    out[used++] = ']';
    out[used] = '\0';
    tinyasr_file_free(f);
    jstring result = jret(env, out);
    free(out);
    return result;
}

JNIEXPORT void JNICALL
Java_com_jarvis_agent_service_TinyAsrEngine_nativeRelease(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    if (g_models) {
        tinyasr_free(g_models);
        g_models = NULL;
        g_loaded_path[0] = '\0';
    }
}
