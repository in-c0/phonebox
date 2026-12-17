#include "engine.h"
#include <chrono>
#include <cstdio>
#include "ggml-backend.h"
#include "mtmd-helper.h"

namespace carry {

static double now_ms() {
    using namespace std::chrono;
    return duration<double, std::milli>(steady_clock::now().time_since_epoch()).count();
}

static constexpr llama_seq_id PREFIX = 0, WORK = 1;
static std::atomic<bool> give_up{false};
void Engine::cancel_load() { give_up = true; }

std::string StepStats::json() const {
    char b[512];
    snprintf(b, sizeof b,
        "{\"restore_ms\":%.1f,\"encode_ms\":%.1f,\"prompt_ms\":%.1f,\"first_token_ms\":%.1f,\"gen_ms\":%.1f,\"total_ms\":%.1f,"
        "\"cached_tokens\":%d,\"read_tokens\":%d,\"image_tokens\":%d,\"out_tokens\":%d}",
        restore_ms, encode_ms, prompt_ms, first_token_ms, gen_ms, total_ms, cached_tokens, read_tokens, image_tokens, out_tokens);
    return b;
}

Engine * Engine::load(const LoadOpts & o, std::string & err) {
    const double t0 = now_ms();
    Engine * e = new Engine();
    give_up = false;
    e->o_ = o;
    ggml_backend_dev_t gpu = nullptr;
    for (size_t i = 0; i < ggml_backend_dev_count(); i++) {
        ggml_backend_dev_t d = ggml_backend_dev_get(i);
        const auto type = ggml_backend_dev_type(d);
        if (!gpu && (type == GGML_BACKEND_DEVICE_TYPE_GPU || type == GGML_BACKEND_DEVICE_TYPE_IGPU)) gpu = d;
        e->info_ += std::string(e->info_.empty() ? "" : "; ") + ggml_backend_dev_name(d) + " " + ggml_backend_dev_description(d);
    }
    if (o.gpu && !gpu) { err = "no GPU device (" + e->info_ + ")"; delete e; return nullptr; }
    ggml_backend_dev_t devs[2] = { o.gpu ? gpu : nullptr, nullptr };

    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = o.gpu ? -1 : 0;
    mp.devices = devs;                       // an empty list keeps a CPU run off the GPU entirely
    mp.progress_callback = [](float, void *) { return !give_up.load(); };
    e->model_ = llama_model_load_from_file(o.model.c_str(), mp);
    if (!e->model_) { err = give_up ? "cancelled" : "model did not load"; delete e; return nullptr; }

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = o.n_ctx;
    cp.n_batch = 1024;
    cp.n_ubatch = 512;
    cp.n_seq_max = 2;
    cp.kv_unified = true;                    // the two slots share the prefix cells, so the copy moves no data
    cp.n_threads = cp.n_threads_batch = o.threads;
    cp.offload_kqv = o.gpu;
    cp.op_offload = o.gpu;
    cp.abort_callback = [](void * p) { auto * x = static_cast<Engine *>(p); return x->cancel_.load() || (x->loading_ && give_up.load()); };
    cp.abort_callback_data = e;
    e->ctx_ = llama_init_from_model(e->model_, cp);
    if (!e->ctx_) { err = "context did not start"; delete e; return nullptr; }

    if (!o.mmproj.empty()) {
        mtmd_context_params vp = mtmd_context_params_default();
        vp.use_gpu = o.gpu;
        vp.n_threads = o.threads;
        vp.print_timings = false;
        vp.warmup = true;
        vp.image_max_tokens = o.image_tokens;
        // Reading a screenshot takes minutes on a slow CPU and has no abort of its own. Look at cancel_ every few operations.
        vp.cb_eval = [](ggml_tensor *, bool ask, void * p) { auto * x = static_cast<Engine *>(p); return ask ? x->cancel_.load() || ++x->nodes_ % (x->o_.gpu ? 64 : 4) == 0 : !x->cancel_.load(); };
        vp.cb_eval_user_data = e;
        e->vision_ = mtmd_init_from_file(o.mmproj.c_str(), e->model_, vp);
        if (!e->vision_) { err = "vision encoder did not load"; delete e; return nullptr; }
    }
    e->greedy_ = llama_sampler_init_greedy();
    e->load_ms = now_ms() - t0;
    const double t1 = now_ms();
    e->prefix_from_disk = e->restore_prefix();
    if (!e->prefix_from_disk) { if (!e->eval_prefix(err)) { if (give_up) err = "cancelled"; delete e; return nullptr; } e->save_prefix(); }
    e->loading_ = false;                     // a load given up from now on is not this one
    e->prefix_ms = now_ms() - t1;
    return e;
}

Engine::~Engine() {
    if (greedy_) llama_sampler_free(greedy_);
    if (vision_) mtmd_free(vision_);
    if (ctx_) llama_free(ctx_);
    if (model_) llama_model_free(model_);
}

std::vector<llama_token> Engine::tokens(const std::string & text) const {
    std::vector<llama_token> t(text.size() + 8);
    const int n = llama_tokenize(llama_model_get_vocab(model_), text.data(), (int) text.size(), t.data(), (int) t.size(), false, true);
    t.resize(std::max(n, 0));
    return t;
}
std::string Engine::prefix_text() const { return "<|im_start|>system\n" + o_.system + "<|im_end|>\n"; }

// The file carries its tokens: a changed system prompt does not match and is read again. The caller names the file after
// the model, because a state from another model of the same shape would load.
bool Engine::restore_prefix() {
    if (o_.saved.empty()) return false;
    FILE * f = fopen(o_.saved.c_str(), "rb"); if (!f) return false; fclose(f);
    const std::vector<llama_token> want = tokens(prefix_text());
    std::vector<llama_token> got(want.size() + 1); size_t n = 0;
    const bool ok = llama_state_seq_load_file(ctx_, o_.saved.c_str(), PREFIX, got.data(), got.size(), &n) > 0;
    got.resize(std::min(n, got.size()));
    if (!ok || got != want) { llama_memory_clear(llama_get_memory(ctx_), true); remove(o_.saved.c_str()); return false; }
    prefix_pos_ = prefix_tokens_ = (int) n;
    return true;
}
void Engine::save_prefix() {
    if (o_.saved.empty()) return;
    const std::vector<llama_token> t = tokens(prefix_text()); const std::string part = o_.saved + ".part";
    if (llama_state_seq_save_file(ctx_, part.c_str(), PREFIX, t.data(), t.size()) == 0 || rename(part.c_str(), o_.saved.c_str()) != 0) remove(part.c_str());
}

bool Engine::eval_text(const std::string & text, llama_seq_id seq, llama_pos & pos, bool logits_last, int & n_tokens) {
    const std::vector<llama_token> t = tokens(text);
    const int n = (int) t.size();
    llama_batch b = llama_batch_init(1024, 0, 1);
    bool ok = true;
    for (int i = 0; i < n && ok; i += 1024) {
        b.n_tokens = std::min(1024, n - i);
        for (int k = 0; k < b.n_tokens; k++) {
            b.token[k] = t[i + k]; b.pos[k] = pos + i + k; b.n_seq_id[k] = 1; b.seq_id[k][0] = seq;
            b.logits[k] = logits_last && i + k == n - 1;
        }
        ok = llama_decode(ctx_, b) == 0;
    }
    llama_batch_free(b);
    pos += n; n_tokens += n;
    return ok;
}

bool Engine::eval_prefix(std::string & err) {
    llama_memory_clear(llama_get_memory(ctx_), true);
    prefix_pos_ = 0; prefix_tokens_ = 0;
    if (!eval_text(prefix_text(), PREFIX, prefix_pos_, false, prefix_tokens_)) {
        err = "system prompt did not evaluate"; prefix_pos_ = 0; return false;
    }
    llama_synchronize(ctx_);
    return true;
}

bool Engine::step(const std::string & user, const uint8_t * rgb, int w, int h, const std::string & prefill,
                  const std::string & stop, int max_tokens, bool use_cache, std::string & out, StepStats & st, std::string & err) {
    const double t0 = now_ms();
    cancel_ = false;
    out.clear(); st = StepStats();
    llama_memory_t mem = llama_get_memory(ctx_);
    if (!use_cache || prefix_pos_ == 0) {
        if (!eval_prefix(err)) return false;
        st.read_tokens += prefix_tokens_;
    } else st.cached_tokens = prefix_tokens_;
    llama_memory_seq_rm(mem, WORK, -1, -1);
    llama_memory_seq_cp(mem, PREFIX, WORK, -1, -1);
    llama_pos pos = prefix_pos_;
    st.restore_ms = now_ms() - t0;

    const double t1 = now_ms();
    int n = 0;
    bool ok = eval_text("<|im_start|>user\n" + user, WORK, pos, false, n);
    if (ok && rgb) {
        if (!vision_) { err = "no vision encoder loaded"; return false; }
        mtmd_bitmap * bmp = mtmd_bitmap_init(w, h, rgb);
        mtmd_input_chunks * chunks = mtmd_input_chunks_init();
        const std::string mark = mtmd_get_marker(vision_);
        mtmd_input_text in{ mark.c_str(), mark.size(), false, true };
        const mtmd_bitmap * bmps[1] = { bmp };
        ok = mtmd_tokenize(vision_, chunks, &in, bmps, 1) == 0;
        for (size_t i = 0; ok && i < mtmd_input_chunks_size(chunks); i++) {
            const mtmd_input_chunk * c = mtmd_input_chunks_get(chunks, i);
            const int ct = (int) mtmd_input_chunk_get_n_tokens(c);
            llama_pos next = pos;
            if (mtmd_input_chunk_get_type(c) == MTMD_INPUT_CHUNK_TYPE_IMAGE) {
                const double te = now_ms();
                ok = !cancel_ && mtmd_encode_chunk(vision_, c) == 0;
                st.encode_ms += now_ms() - te;
                ok = ok && !cancel_;             // a picture read half way looks like a success
                if (ok) ok = mtmd_helper_decode_image_chunk(vision_, ctx_, c, mtmd_get_output_embd(vision_), pos, WORK, 512, &next, nullptr, nullptr) == 0;
                st.image_tokens += ct;
            } else ok = mtmd_helper_eval_chunk_single(vision_, ctx_, c, pos, WORK, 512, false, &next) == 0;
            pos = next; n += ct;
        }
        mtmd_input_chunks_free(chunks);
        mtmd_bitmap_free(bmp);
    }
    if (ok) ok = eval_text("<|im_end|>\n<|im_start|>assistant\n" + prefill, WORK, pos, true, n);
    st.read_tokens += n;
    if (!ok) { err = cancel_ ? "cancelled" : "prompt did not evaluate"; return false; }
    llama_synchronize(ctx_);
    st.prompt_ms = now_ms() - t1 - st.encode_ms;

    const double t2 = now_ms();
    const llama_vocab * v = llama_model_get_vocab(model_);
    llama_batch b = llama_batch_init(1, 0, 1);
    for (int i = 0; i < max_tokens; i++) {
        const llama_token tok = llama_sampler_sample(greedy_, ctx_, -1);
        if (i == 0) st.first_token_ms = now_ms() - t0;
        if (llama_vocab_is_eog(v, tok)) break;
        char piece[256];
        const int k = llama_token_to_piece(v, tok, piece, sizeof piece, 0, true);
        if (k > 0) out.append(piece, k);
        st.out_tokens++;
        if (!stop.empty() && out.size() >= stop.size() && out.find(stop, out.size() - std::min(out.size(), stop.size() + 32)) != std::string::npos) break;
        if (cancel_ || pos + 1 >= o_.n_ctx) break;
        b.n_tokens = 1; b.token[0] = tok; b.pos[0] = pos++; b.n_seq_id[0] = 1; b.seq_id[0][0] = WORK; b.logits[0] = true;
        if (llama_decode(ctx_, b) != 0) { if (!cancel_) err = "generation failed"; break; }
    }
    llama_batch_free(b);
    st.gen_ms = now_ms() - t2;
    st.total_ms = now_ms() - t0;
    if (cancel_) err = "cancelled";
    return err.empty();
}

} // namespace carry
