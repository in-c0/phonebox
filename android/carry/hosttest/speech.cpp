// Runs the phone's speech settings on 16 kHz mono s16 raw clips. usage: speech model.bin ko|en|auto clip.raw...
#include <chrono>
#include <cstdio>
#include <fstream>
#include <iterator>
#include <thread>
#include <vector>
#include "speech.h"
int main(int argc, char ** argv) {
    if (argc < 4) return 2;
    whisper_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
    whisper_context * c = carry::speech_load(argv[1]); if (!c) { puts("LOAD FAILED"); return 1; }
    for (int i = 3; i < argc; i++) {
        std::ifstream f(argv[i], std::ios::binary); std::vector<char> b((std::istreambuf_iterator<char>(f)), {});
        std::vector<float> pcm(b.size() / 2); for (size_t k = 0; k < pcm.size(); k++) pcm[k] = ((const short *) b.data())[k] / 32768.0f;
        const auto t0 = std::chrono::steady_clock::now();
        const std::string s = carry::speech_text(c, pcm.data(), (int) pcm.size(), argv[2], 5);
        printf("%s | %.1f s audio | %lld ms | %s\n", argv[i], pcm.size() / 16000.0, (long long) std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - t0).count(), s.c_str());
    }
    // A caption's reading must end at once when the reading that counts arrives, and leave nothing behind.
    std::ifstream f(argv[3], std::ios::binary); std::vector<char> b((std::istreambuf_iterator<char>(f)), {});
    std::vector<float> pcm(b.size() / 2); for (size_t k = 0; k < pcm.size(); k++) pcm[k] = ((const short *) b.data())[k] / 32768.0f;
    const std::string lang = std::string(argv[2]) == "auto" ? "en" : argv[2];
    const std::string before = carry::speech_text(c, pcm.data(), (int) pcm.size(), lang, 5); bool ok = true; int slow = 0;
    for (int wait : {0, 10, 30, 60, 100, 150}) {
        carry::speech_drop = false; std::chrono::steady_clock::time_point asked;
        std::thread t([&] { std::this_thread::sleep_for(std::chrono::milliseconds(wait)); asked = std::chrono::steady_clock::now(); carry::speech_drop = true; });
        carry::speech_text(c, pcm.data(), (int) pcm.size(), lang, 5); const auto end = std::chrono::steady_clock::now(); t.join();
        const double late = std::chrono::duration<double, std::milli>(end - asked).count(); carry::speech_drop = false;
        const bool same = carry::speech_text(c, pcm.data(), (int) pcm.size(), lang, 5) == before; ok = ok && same; slow += late >= 100;
        printf("dropped after %d ms: %s, ended %.0f ms later, next reading %s\n", wait, late < 0 ? "was already done" : "gave up", late, same ? "unchanged" : "CHANGED");
    }
    // Settling the language must not be given up, whenever the owner pauses.
    for (int k = 3; k < argc; k++) {
        std::ifstream g(argv[k], std::ios::binary); std::vector<char> v((std::istreambuf_iterator<char>(g)), {});
        std::vector<float> a(v.size() / 2); for (size_t m = 0; m < a.size(); m++) a[m] = ((const short *) v.data())[m] / 32768.0f;
        carry::speech_drop = false; const std::string want = carry::speech_lang(c, a.data(), (int) a.size(), 5); ok = ok && !want.empty();
        const std::string file = argv[k]; const char first = file[file.find_last_of('/') + 1];      // k1.raw is Korean, e1.raw English
        if ((first == 'k' && want != "ko") || (first == 'e' && want != "en")) { ok = false; printf("%s: wrong language %s\n", argv[k], want.c_str()); }
        for (int wait : {-1, 10, 40, 80}) {
            carry::speech_drop = wait < 0; std::thread t([&] { if (wait >= 0) { std::this_thread::sleep_for(std::chrono::milliseconds(wait)); carry::speech_drop = true; } });
            const std::string got = carry::speech_lang(c, a.data(), (int) a.size(), 5); t.join(); if (got != want) { ok = false; printf("%s: language %s became %s\n", argv[k], want.c_str(), got.c_str()); }
        }
        printf("%s: language %s, kept while dropping\n", argv[k], want.c_str());
    }
    ok = ok && slow <= 1;       // one may be late on a busy computer
    puts(ok ? "PASS" : "FAIL"); whisper_free(c); return ok ? 0 : 1;
}
