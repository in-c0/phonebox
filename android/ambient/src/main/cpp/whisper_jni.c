// Minimal JNI bridge to whisper.cpp for the Ambient wake confirmer and dictation (CVF #1195).
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include "whisper.h"
#include "ggml-backend.h"

// Loads the best libggml-cpu-android_*.so this CPU supports from the app's native library dir. Returns what was
// picked (whisper's system info: CPU features in use), for diagnostics.
JNIEXPORT jstring JNICALL Java_ambient_voice_android_Whisper_nBackends(JNIEnv *env, jclass cls, jstring dir) {
    const char *d = (*env)->GetStringUTFChars(env, dir, NULL);
    ggml_backend_load_all_from_path(d);
    (*env)->ReleaseStringUTFChars(env, dir, d);
    return (*env)->NewStringUTF(env, whisper_print_system_info());
}

JNIEXPORT jlong JNICALL Java_ambient_voice_android_Whisper_nInit(JNIEnv *env, jclass cls, jstring path) {
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    struct whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = false;      // CPU variants only; mobile GPU backends are slower to start than the whole clip
    cp.flash_attn = true;
    struct whisper_context *ctx = whisper_init_from_file_with_params(p, cp);
    (*env)->ReleaseStringUTFChars(env, path, p);
    return (jlong) ctx;
}

JNIEXPORT void JNICALL Java_ambient_voice_android_Whisper_nFree(JNIEnv *env, jclass cls, jlong ctx) {
    if (ctx) whisper_free((struct whisper_context *) ctx);
}

JNIEXPORT jstring JNICALL Java_ambient_voice_android_Whisper_nTranscribe(JNIEnv *env, jclass cls, jlong ctx, jfloatArray pcm,
                                                                        jstring lang, jstring prompt, jint threads, jint audioCtx, jint maxTokens) {
    if (!ctx) return NULL;
    jsize n = (*env)->GetArrayLength(env, pcm);
    jfloat *a = (*env)->GetFloatArrayElements(env, pcm, NULL);
    const char *l = (*env)->GetStringUTFChars(env, lang, NULL);
    const char *pr = (*env)->GetStringUTFChars(env, prompt, NULL);
    struct whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.print_progress = false; p.print_realtime = false; p.print_timestamps = false; p.print_special = false;
    p.translate = false; p.language = l; p.n_threads = threads; p.no_timestamps = true; p.single_segment = false;
    p.initial_prompt = pr;
    p.audio_ctx = audioCtx;       // encoder sized to the clip instead of a padded 30 s (WhisperRun.audioCtx)
    p.temperature_inc = 0.0f;     // no re-decoding at higher temperatures; the caller retries on a wider window
    p.max_tokens = maxTokens;     // a repetition loop stops at the cap (WhisperRun.maxTokens)
    p.suppress_nst = true;        // no "[두근]" / "(댄스)" non-speech tokens
    int rc = whisper_full((struct whisper_context *) ctx, p, a, n);
    (*env)->ReleaseFloatArrayElements(env, pcm, a, JNI_ABORT);
    char out[2048]; out[0] = 0;
    if (rc == 0) {
        int segs = whisper_full_n_segments((struct whisper_context *) ctx);
        for (int i = 0; i < segs; i++) strncat(out, whisper_full_get_segment_text((struct whisper_context *) ctx, i), sizeof(out) - strlen(out) - 1);
    }
    (*env)->ReleaseStringUTFChars(env, lang, l);
    (*env)->ReleaseStringUTFChars(env, prompt, pr);
    return rc == 0 ? (*env)->NewStringUTF(env, out) : NULL;
}
