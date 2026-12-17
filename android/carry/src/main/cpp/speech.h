#pragma once
#include <algorithm>
#include <atomic>
#include <string>
#include <vector>
#include "whisper.h"
// One spoken command to text. Shared by the app and hosttest/speech.cpp, so the Mac test runs the phone's settings.
namespace carry {
extern std::atomic<bool> speech_drop;       // give up the reading in progress: its words are no longer wanted
extern std::atomic<bool> speech_keep;              // the language is being settled: speech_drop waits
inline whisper_context * speech_load(const char * path) {
    whisper_context_params p = whisper_context_default_params();
    p.use_gpu = false; p.flash_attn = true;
    return whisper_init_from_file_with_params(path, p);
}
// Korean or English, whichever is likelier. Costs as much as reading the clip, so the app asks while the owner still talks.
// Before the first speech_text of a context this looks at 30 s instead of 10 (whisper keeps the last size), so warm up first.
// Never given up half way, whatever speech_drop says: a wrong language would spoil the whole command. Empty when it failed.
inline std::string speech_lang(whisper_context * c, const float * pcm, int n, int threads) {
    std::vector<float> p(whisper_lang_max_id() + 1);
    speech_keep = true; const bool ok = whisper_pcm_to_mel(c, pcm, n, threads) == 0 && whisper_lang_auto_detect(c, 0, threads, p.data()) >= 0; speech_keep = false;
    return !ok ? "" : p[whisper_lang_id("ko")] > p[whisper_lang_id("en")] ? "ko" : "en";
}
// lang: "ko", "en", or "auto" to find out first.
inline std::string speech_text(whisper_context * c, const float * pcm, int n, std::string lang, int threads) {
    if (lang != "ko" && lang != "en") lang = speech_lang(c, pcm, n, threads);
    if (lang.empty()) lang = "en";
    whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.print_progress = p.print_realtime = p.print_timestamps = p.print_special = false;
    p.language = lang.c_str(); p.n_threads = threads; p.no_timestamps = true; p.single_segment = true; p.no_context = true;
    p.initial_prompt = lang == "ko" ? "유튜브 열어줘. 설정 열어줘. 카톡 열어줘. 홈으로 가줘. 뒤로 가줘. 아래로 내려줘. 검색 눌러줘." : "Open YouTube. Open Settings. Go home. Go back. Scroll down. Tap Search.";
    p.temperature_inc = 0.0f; p.max_tokens = 48;
    // Encoder sized to the clip, not a padded 30 s. Below 512 short commands come back repeated ("Go back. Go back. ..."):
    // 7 of 10 did at the clip's own size, none at 400 or more (hosttest/speech).
    p.audio_ctx = std::min(1500, std::max(512, n / 320 + 64));
    p.abort_callback = [](void *) { return speech_drop.load(); };
    std::string out;
    if (whisper_full(c, p, pcm, n) == 0)
        for (int i = 0; i < whisper_full_n_segments(c); i++) out += whisper_full_get_segment_text(c, i);
    return out;
}
}
