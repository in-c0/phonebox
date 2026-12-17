#pragma once
#include <algorithm>
#include <string>
#include <vector>
#include "whisper.h"
// One spoken command to text. Shared by the app and hosttest/speech.cpp, so the Mac test runs the phone's settings.
namespace carry {
inline whisper_context * speech_load(const char * path) {
    whisper_context_params p = whisper_context_default_params();
    p.use_gpu = false; p.flash_attn = true;
    return whisper_init_from_file_with_params(path, p);
}
// lang: "ko", "en", or "auto" to pick the likelier of the two.
inline std::string speech_text(whisper_context * c, const float * pcm, int n, std::string lang, int threads) {
    if (lang != "ko" && lang != "en") {
        std::vector<float> p(whisper_lang_max_id() + 1);
        lang = whisper_pcm_to_mel(c, pcm, n, threads) == 0 && whisper_lang_auto_detect(c, 0, threads, p.data()) >= 0 && p[whisper_lang_id("ko")] > p[whisper_lang_id("en")] ? "ko" : "en";
    }
    whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.print_progress = p.print_realtime = p.print_timestamps = p.print_special = false;
    p.language = lang.c_str(); p.n_threads = threads; p.no_timestamps = true; p.single_segment = true; p.no_context = true;
    p.initial_prompt = lang == "ko" ? "유튜브 열어줘. 설정 열어줘. 카톡 열어줘. 홈으로 가줘. 뒤로 가줘. 아래로 내려줘. 검색 눌러줘." : "Open YouTube. Open Settings. Go home. Go back. Scroll down. Tap Search.";
    p.temperature_inc = 0.0f; p.max_tokens = 48;
    // Encoder sized to the clip, not a padded 30 s. Below 512 short commands come back repeated ("Go back. Go back. ..."):
    // 7 of 10 did at the clip's own size, none at 400 or more (hosttest/speech).
    p.audio_ctx = std::min(1500, std::max(512, n / 320 + 64));
    std::string out;
    if (whisper_full(c, p, pcm, n) == 0)
        for (int i = 0; i < whisper_full_n_segments(c); i++) out += whisper_full_get_segment_text(c, i);
    return out;
}
}
