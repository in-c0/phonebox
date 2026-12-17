#include <jni.h>
#include <android/log.h>
#include <string>
#include <vector>
#include "engine.h"
#include "ggml-backend.h"
#include "speech.h"

static std::string str(JNIEnv * e, jbyteArray a) {
    std::string s; if (!a) return s;
    s.resize(e->GetArrayLength(a));
    e->GetByteArrayRegion(a, 0, (jsize) s.size(), (jbyte *) s.data());
    return s;
}
// Raw UTF-8 both ways: NewStringUTF aborts on a character cut in half.
static jbyteArray bytes(JNIEnv * e, const std::string & s) {
    jbyteArray a = e->NewByteArray((jsize) s.size());
    if (a) e->SetByteArrayRegion(a, 0, (jsize) s.size(), (const jbyte *) s.data());
    return a;
}
static void log_line(ggml_log_level l, const char * t, void *) {
    if (l >= GGML_LOG_LEVEL_WARN) __android_log_write(l == GGML_LOG_LEVEL_ERROR ? ANDROID_LOG_ERROR : ANDROID_LOG_WARN, "CarryNative", t);
}
using carry::Engine;

extern "C" {
JNIEXPORT jbyteArray JNICALL Java_carry_Native_backends(JNIEnv * e, jclass, jbyteArray dir) {
    llama_log_set(log_line, nullptr);
    whisper_log_set(log_line, nullptr);
    mtmd_log_set(log_line, nullptr);
    ggml_backend_load_all_from_path(str(e, dir).c_str());
    return bytes(e, llama_print_system_info());
}
// result[0]: error text. Returns 0 on failure.
JNIEXPORT jlong JNICALL Java_carry_Native_load(JNIEnv * e, jclass, jbyteArray model, jbyteArray mmproj, jbyteArray system, jbyteArray saved, jboolean gpu, jint threads, jint imageTokens, jobjectArray result) {
    carry::LoadOpts o; o.model = str(e, model); o.mmproj = str(e, mmproj); o.system = str(e, system); o.saved = str(e, saved);
    o.gpu = gpu; o.threads = threads; o.image_tokens = imageTokens;
    std::string err;
    Engine * en = Engine::load(o, err);
    char b[256]; if (en) snprintf(b, sizeof b, "{\"load_ms\":%.0f,\"prefix_ms\":%.0f,\"prefix_saved\":%s}", en->load_ms, en->prefix_ms, en->prefix_from_disk ? "true" : "false");
    e->SetObjectArrayElement(result, 0, bytes(e, en ? std::string(b) : err));
    if (en) e->SetObjectArrayElement(result, 1, bytes(e, en->info()));
    return (jlong) en;
}
JNIEXPORT void JNICALL Java_carry_Native_free(JNIEnv *, jclass, jlong h) { delete (Engine *) h; }
JNIEXPORT void JNICALL Java_carry_Native_cancel(JNIEnv *, jclass, jlong h) { if (h) ((Engine *) h)->cancel(); else Engine::cancel_load(); }
// result: [reply, stats json, error]
JNIEXPORT jboolean JNICALL Java_carry_Native_step(JNIEnv * e, jclass, jlong h, jbyteArray user, jbyteArray rgb, jint w, jint ht, jbyteArray prefill, jint maxTokens, jboolean useCache, jobjectArray result) {
    std::string out, err; carry::StepStats st;
    std::string img = str(e, rgb);
    if (rgb && img.size() != (size_t) w * ht * 3) return false;
    const bool ok = ((Engine *) h)->step(str(e, user), rgb ? (const uint8_t *) img.data() : nullptr, w, ht, str(e, prefill), "</tool_call>", maxTokens, useCache, out, st, err);
    e->SetObjectArrayElement(result, 0, bytes(e, out)); e->SetObjectArrayElement(result, 1, bytes(e, st.json())); e->SetObjectArrayElement(result, 2, bytes(e, err));
    return ok;
}
JNIEXPORT jlong JNICALL Java_carry_Native_sttLoad(JNIEnv * e, jclass, jbyteArray path) {
    return (jlong) carry::speech_load(str(e, path).c_str());
}
JNIEXPORT void JNICALL Java_carry_Native_sttDrop(JNIEnv *, jclass, jboolean on) { carry::speech_drop = on; }
JNIEXPORT void JNICALL Java_carry_Native_sttFree(JNIEnv *, jclass, jlong h) { if (h) whisper_free((whisper_context *) h); }
JNIEXPORT jbyteArray JNICALL Java_carry_Native_sttLang(JNIEnv * e, jclass, jlong h, jfloatArray pcm, jint threads) {
    const jsize n = e->GetArrayLength(pcm);
    std::vector<float> a(n); e->GetFloatArrayRegion(pcm, 0, n, a.data());
    return bytes(e, carry::speech_lang((whisper_context *) h, a.data(), n, threads));
}
JNIEXPORT jbyteArray JNICALL Java_carry_Native_stt(JNIEnv * e, jclass, jlong h, jfloatArray pcm, jbyteArray lang, jint threads) {
    const jsize n = e->GetArrayLength(pcm);
    std::vector<float> a(n); e->GetFloatArrayRegion(pcm, 0, n, a.data());
    return bytes(e, carry::speech_text((whisper_context *) h, a.data(), n, str(e, lang), threads));
}
}
