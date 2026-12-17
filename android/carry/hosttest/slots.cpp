// Cache test: the same step must give the same reply with the slot as with the system prompt read again, also after
// other steps ran in between and after steps that were cancelled part way. usage: slots model.gguf mmproj.gguf system.txt shot.ppm [gpu]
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
    LoadOpts o; o.model = a[1]; o.mmproj = a[2]; o.system = slurp(a[3]); o.gpu = c > 5; std::string err;
    Engine * e = Engine::load(o, err);
    if (!e) { printf("LOAD FAILED %s\n", err.c_str()); return 1; }
    printf("load_ms %.0f prefix_ms %.0f devices %s\n", e->load_ms, e->prefix_ms, e->info().c_str());
    const std::string pre = "<think>\n\n</think>\n\n";
    const char * tasks[] = { "Task:\nTurn on Wi-Fi\n\nHistory:", "Task:\nOpen Bluetooth settings\n\nHistory:", "Task:\nTurn on Airplane mode\n\nHistory:" };
    std::string fresh[3]; StepStats s; int bad = 0;
    for (int i = 0; i < 3; i++) { if (!e->step(tasks[i], rgb, w, h, pre, "</tool_call>", 200, false, fresh[i], s, err)) { printf("FAIL %s\n", err.c_str()); return 1; } printf("fresh  %d %s\n   %s\n", i, s.json().c_str(), fresh[i].c_str()); }
    for (int r = 0; r < 2; r++) for (int i = 0; i < 3; i++) {
        std::string out; if (!e->step(tasks[i], rgb, w, h, pre, "</tool_call>", 200, true, out, s, err)) { printf("FAIL %s\n", err.c_str()); return 1; }
        const bool same = out == fresh[i]; bad += !same;
        printf("cached %d %s %s\n", i, same ? "SAME" : "DIFFERENT", s.json().c_str()); if (!same) printf("   %s\n", out.c_str());
    }
    for (int ms : {5, 60, 150, 300, 450}) {
        std::string out, why;
        std::thread t([&] { std::this_thread::sleep_for(std::chrono::milliseconds(ms)); e->cancel(); });
        const bool done = e->step(tasks[1], rgb, w, h, pre, "</tool_call>", 200, true, out, s, why); t.join();
        err.clear();
        if (!e->step(tasks[0], rgb, w, h, pre, "</tool_call>", 200, true, out, s, err)) { printf("FAIL after cancel: %s\n", err.c_str()); return 1; }
        const bool same = out == fresh[0]; bad += !same;
        printf("cancel at %d ms (%s), next step %s cached_tokens %d\n", ms, done ? "had finished" : why.c_str(), same ? "SAME" : "DIFFERENT", s.cached_tokens);
    }
    delete e; printf(bad ? "RESULT FAIL %d\n" : "RESULT PASS\n", bad); return bad != 0;
}
