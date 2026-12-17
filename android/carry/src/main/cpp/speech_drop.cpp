// whisper looks at its abort callback only between whole graphs, and the encoder is one graph, the longest part of a reading.
// CMake renames whisper's calls of ggml_backend_sched_graph_compute to carry_sched_compute, which tells the CPU to look all the time.
#undef ggml_backend_sched_graph_compute
#include <atomic>
#include "ggml-backend.h"
namespace carry { std::atomic<bool> speech_drop{false}, speech_keep{false}; }
extern "C" enum ggml_status carry_sched_compute(ggml_backend_sched_t sched, struct ggml_cgraph * graph) {
    for (int i = 0; i < ggml_backend_sched_get_n_backends(sched); i++) {
        ggml_backend_t b = ggml_backend_sched_get_backend(sched, i); ggml_backend_dev_t dev = ggml_backend_get_device(b); if (!dev) continue;
        auto set = (ggml_backend_set_abort_callback_t) ggml_backend_reg_get_proc_address(ggml_backend_dev_backend_reg(dev), "ggml_backend_set_abort_callback");
        if (set) set(b, [](void *) { return carry::speech_drop.load() && !carry::speech_keep.load(); }, nullptr);
    }
    return ggml_backend_sched_graph_compute(sched, graph);
}
