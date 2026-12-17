// Cache test: the same step must give the same reply with the slot as with the system prompt read again, also after
// other steps ran in between and after steps that were cancelled part way. usage: slots model.gguf mmproj.gguf system.txt shot.ppm [gpu|cpu [saved-prompt-file]]
// With a file, the model is loaded a second time from the saved prompt and must still give the same replies.
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <sstream>
#include <thread>
#include "engine.h"
using namespace carry;
static std::string slurp(const char * p) { std::ifstream f(p, std::ios::binary); std::stringstream s; s << f.rdbuf(); return s.str(); }
int main(int c, char ** a) {
    if (c < 5) return 2;
    llama_log_set([](ggml_log_level l, const char * t, void *) { if (l == GGML_LOG_LEVEL_ERROR) fputs(t, stderr); }, nullptr);
    ggml_backend_load_all();
    const std::string ppm = slurp(a[4]);
    int w, h, off; if (sscanf(ppm.c_str(), "P6 %d %d 255%n", &w, &h, &off) != 2) return 2;
    const uint8_t * rgb = (const uint8_t *) ppm.data() + off + 1;
    if (c > 6) remove(a[6]);
    LoadOpts o; o.model = a[1]; o.mmproj = a[2]; o.system = slurp(a[3]); o.gpu = c > 5 && std::string(a[5]) == "gpu"; if (c > 6) o.saved = a[6]; std::string err;
    Engine * e = Engine::load(o, err);
    if (!e) { printf("LOAD FAILED %s\n", err.c_str()); return 1; }
    printf("load_ms %.0f prefix_ms %.0f devices %s\n", e->load_ms, e->prefix_ms, e->info().c_str());
    const std::string pre = "<think>\n\n</think>\n\n";
    const char * tasks[] = { "Task:\nTurn on Wi-Fi\n\nHistory:", "Task:\nOpen Bluetooth settings\n\nHistory:", "Task:\nTurn on Airplane mode\n\nHistory:" };
    std::string fresh[3]; StepStats s; int bad = 0;
    for (int i = 0; i < 3; i++) { if (!e->step(tasks[i], rgb, w, h, pre, "</tool_call>", 200, false, fresh[i], s, err)) { printf("FAIL %s\n", err.c_str()); return 1; } printf("fresh  %d %s\n   %s\n", i, s.json().c_str(), fresh[i].c_str()); }
    if (c > 6) {
        delete e; e = Engine::load(o, err); if (!e) { printf("RELOAD FAILED %s\n", err.c_str()); return 1; }
        printf("reload prefix_ms %.0f from disk %d\n", e->prefix_ms, e->prefix_from_disk); bad += !e->prefix_from_disk;
        LoadOpts other = o; other.system += "\nBe brief."; Engine * x = Engine::load(other, err); bad += !x || x->prefix_from_disk; printf("other prompt uses the file: %d\n", x && x->prefix_from_disk); delete x;
        std::thread t([] { std::this_thread::sleep_for(std::chrono::milliseconds(40)); Engine::cancel_load(); });
        Engine * y = Engine::load(o, err); t.join(); printf("load cancelled: %s\n", y ? "no, it had finished" : err.c_str()); delete y; err.clear();
    }
    for (int r = 0; r < 2; r++) for (int i = 0; i < 3; i++) {
        std::string out; if (!e->step(tasks[i], rgb, w, h, pre, "</tool_call>", 200, true, out, s, err)) { printf("FAIL %s\n", err.c_str()); return 1; }
        const bool same = out == fresh[i]; bad += !same;
        printf("cached %d %s %s\n", i, same ? "SAME" : "DIFFERENT", s.json().c_str()); if (!same) printf("   %s\n", out.c_str());
    }
    for (int ms : {5, 60, 150, 300, 450, 1000, 2000, 3000}) {
        std::string out, why;
        std::thread t([&] { std::this_thread::sleep_for(std::chrono::milliseconds(ms)); e->cancel(); });
        const auto t0 = std::chrono::steady_clock::now();
        const bool done = e->step(tasks[1], rgb, w, h, pre, "</tool_call>", 200, true, out, s, why); t.join();
        const long took = (long) std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - t0).count();
        if (!done && took > ms + 700) { bad++; printf("STOPPED TOO LATE: %ld ms after the cancel\n", took - ms); }
        err.clear();
        if (!e->step(tasks[0], rgb, w, h, pre, "</tool_call>", 200, true, out, s, err)) { printf("FAIL after cancel: %s\n", err.c_str()); return 1; }
        const bool same = out == fresh[0]; bad += !same;
        printf("cancel at %d ms (%s, returned at %ld), next step %s cached_tokens %d\n", ms, done ? "had finished" : why.c_str(), took, same ? "SAME" : "DIFFERENT", s.cached_tokens);
    }
    delete e; printf(bad ? "RESULT FAIL %d\n" : "RESULT PASS\n", bad); return bad != 0;
}
