// Runs the phone's speech settings on 16 kHz mono s16 raw clips. usage: speech model.bin ko|en|auto clip.raw...
#include <chrono>
#include <cstdio>
#include <fstream>
#include <iterator>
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
    whisper_free(c); return 0;
}
