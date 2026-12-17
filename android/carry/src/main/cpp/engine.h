// Carry's resident vision model: one llama.cpp context that stays loaded, with two cache slots.
//   slot 0 (PREFIX)  the evaluated system prompt. Written once per load, never appended to.
//   slot 1 (WORK)    one step: a copy of slot 0, then task + history + screenshot + reply.
// Sico-GUI is a Qwen3.5 hybrid (3 of 4 layers are linear attention). Its recurrent state cannot be cut back to an
// earlier position, so the usual "keep the common prefix, drop the tail" reuse does not work. Copying a frozen slot does.
// No Android or JNI here: the same file is compiled by hosttest/ on the Mac.
#pragma once
#include <atomic>
#include <functional>
#include <string>
#include <vector>
#include "llama.h"
#include "mtmd.h"

namespace carry {

struct LoadOpts {
    std::string model, mmproj, system;
    std::string saved;         // where the evaluated system prompt is kept between starts; empty: not kept
    bool gpu = false;          // offload the language model and vision encoder to the first GPU device
    int threads = 4;
    int n_ctx = 4096;
    int image_tokens = 512;    // upper bound for one screenshot
};

struct StepStats {
    double restore_ms = 0, encode_ms = 0, prompt_ms = 0, first_token_ms = 0, gen_ms = 0, total_ms = 0;
    int cached_tokens = 0, read_tokens = 0, image_tokens = 0, out_tokens = 0;
    std::string json() const;
};

class Engine {
public:
    // Returns null and fills err on failure.
    static Engine * load(const LoadOpts & o, std::string & err);
    ~Engine();
    // user: text before the screenshot. prefill: text put in the reply's mouth (skips reasoning when it closes <think>).
    // Stops at the end-of-turn token, at `stop`, at max_tokens, or when cancel() is called. rgb may be null (text only).
    // use_cache=false evaluates the system prompt again; it exists so the benchmark can measure what the slot saves.
    bool step(const std::string & user, const uint8_t * rgb, int w, int h, const std::string & prefill,
              const std::string & stop, int max_tokens, bool use_cache, std::string & out, StepStats & st, std::string & err);
    void cancel() { cancel_ = true; }
    static void cancel_load();   // gives up a load in progress; err is then "cancelled"
    bool prefix_from_disk = false;
    std::string info() const { return info_; }
    double load_ms = 0, prefix_ms = 0;

private:
    Engine() = default;
    bool eval_prefix(std::string & err);
    bool restore_prefix();
    void save_prefix();
    std::vector<llama_token> tokens(const std::string & text) const;
    std::string prefix_text() const;
    bool eval_text(const std::string & text, llama_seq_id seq, llama_pos & pos, bool logits_last, int & n_tokens);
    LoadOpts o_;
    llama_model * model_ = nullptr;
    llama_context * ctx_ = nullptr;
    mtmd_context * vision_ = nullptr;
    llama_sampler * greedy_ = nullptr;
    llama_pos prefix_pos_ = 0;
    int prefix_tokens_ = 0;
    std::string info_;
    std::atomic<bool> cancel_{false};
    std::atomic<bool> loading_{true};
    int nodes_ = 0;
};

} // namespace carry
