#include <jni.h>
#include "llama.h"
#include "ggml-backend.h"
#include "ggml-cpu.h"
#include "mtmd.h"
#include "mtmd-helper.h"
#include "repetition_guard.h"
#include "speculative_decode.h"
#include "suffix_drafter.h"
#include "neural_drafter.h"
#include "cpu_topology.h"
#include "backend_loader.h"
#include "fd_model_loader.h"
#include "reasoning_budget.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <memory>
#include <unordered_map>
#include <string>
#include <thread>
#include <vector>

#if defined(__linux__)
#include <sched.h>
#endif

namespace {
using hanami::topo::CpuClusterInfo;

const CpuClusterInfo & cached_cpu_clusters() {
    static const CpuClusterInfo info = hanami::topo::detect_cpu_clusters(
            std::max(1u, std::thread::hardware_concurrency()),
            static_cast<unsigned>(GGML_MAX_N_THREADS));
    return info;
}

#if defined(__linux__)
thread_local bool g_saved_affinity_valid = false;
thread_local cpu_set_t g_saved_affinity_mask{};

void capture_calling_thread_cpu_affinity() {
    if (g_saved_affinity_valid) return;
    cpu_set_t mask;
    CPU_ZERO(&mask);
    if (sched_getaffinity(0, sizeof(mask), &mask) == 0) {
        g_saved_affinity_mask = mask;
        g_saved_affinity_valid = true;
    }
}
#endif

void attach_persistent_threadpools(
        llama_context * ctx,
        int32_t n_threads,
        int32_t n_threads_batch,
        ggml_threadpool_t & out_tp,
        ggml_threadpool_t & out_tp_batch) {
    out_tp = nullptr;
    out_tp_batch = nullptr;
    if (!ctx) return;
    auto * cpu_dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
    if (!cpu_dev) return;
    auto * reg = ggml_backend_dev_backend_reg(cpu_dev);
    if (!reg) return;
    auto * tp_new = reinterpret_cast<decltype(ggml_threadpool_new) *>(
            ggml_backend_reg_get_proc_address(reg, "ggml_threadpool_new"));
    auto * tp_free = reinterpret_cast<decltype(ggml_threadpool_free) *>(
            ggml_backend_reg_get_proc_address(reg, "ggml_threadpool_free"));
    if (!tp_new || !tp_free) return;
#if defined(__linux__)
    capture_calling_thread_cpu_affinity();
#endif

    const CpuClusterInfo & topo = cached_cpu_clusters();
    auto configure_pool = [&](int32_t nth, bool is_batch) {
        struct ggml_threadpool_params tpp = ggml_threadpool_params_default(nth);
        const std::vector<int> pinned = hanami::topo::select_pinned_cpus(topo, nth, is_batch);
        if (!pinned.empty()) {
            for (int cpu_idx : pinned) {
                if (cpu_idx >= 0 && cpu_idx < GGML_MAX_N_THREADS) {
                    tpp.cpumask[cpu_idx] = true;
                }
            }
            tpp.strict_cpu = true;
        }
        return tpp;
    };

    struct ggml_threadpool_params tpp = configure_pool(n_threads, /*is_batch=*/false);
    struct ggml_threadpool_params tpp_batch = configure_pool(n_threads_batch, /*is_batch=*/true);

    if (ggml_threadpool_params_match(&tpp, &tpp_batch)) {
        out_tp = tp_new(&tpp);
        if (out_tp) {
            llama_attach_threadpool(ctx, out_tp, out_tp);
        }
        return;
    }

    out_tp_batch = tp_new(&tpp_batch);
    if (!out_tp_batch) return;
    tpp.paused = true;
    out_tp = tp_new(&tpp);
    if (!out_tp) {
        tp_free(out_tp_batch);
        out_tp_batch = nullptr;
        return;
    }
    llama_attach_threadpool(ctx, out_tp, out_tp_batch);
}

void restore_calling_thread_cpu_affinity() {
#if defined(__linux__)
    if (g_saved_affinity_valid) {
        (void) sched_setaffinity(0, sizeof(g_saved_affinity_mask), &g_saved_affinity_mask);
        g_saved_affinity_valid = false;
        return;
    }
    const int32_t total = std::clamp<int32_t>(cached_cpu_clusters().total_cpus, 1, CPU_SETSIZE);
    cpu_set_t cpuset;
    CPU_ZERO(&cpuset);
    for (int32_t i = 0; i < total; ++i) {
        CPU_SET(i, &cpuset);
    }
    (void) sched_setaffinity(0, sizeof(cpuset), &cpuset);
#endif
}

void detach_and_free_threadpools(
        llama_context * ctx,
        ggml_threadpool_t & tp,
        ggml_threadpool_t & tp_batch) {
    if (ctx) {
        llama_detach_threadpool(ctx);
    }
    if (!tp && !tp_batch) return;
    auto * cpu_dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
    auto * reg = cpu_dev ? ggml_backend_dev_backend_reg(cpu_dev) : nullptr;
    auto * tp_free = reg ? reinterpret_cast<decltype(ggml_threadpool_free) *>(
            ggml_backend_reg_get_proc_address(reg, "ggml_threadpool_free")) : nullptr;
    if (tp_free) {
        if (tp_batch && tp_batch != tp) {
            tp_free(tp_batch);
        }
        if (tp) {
            tp_free(tp);
        }
    }
    tp = nullptr;
    tp_batch = nullptr;
    // ggml_threadpool_new(strict_cpu=true) pins the calling thread (workers[0]) to a single CPU.
    // Restore full CPU affinity after detaching so subsequent model loads, context probes, or
    // disposable pools on this worker thread never inherit a single-core mask.
    restore_calling_thread_cpu_affinity();
}

// Re-attaches the pinned decode threadpool as the batch pool during ngram-mod draft
// verification so 3-cluster (e.g. 1+3+4) and 4+4 SoCs with a wider unpinned prefill pool
// keep draft verification off little cores (ADR 0001 §4).
struct ScopedVerifyThreadpool {
    llama_context * ctx;
    ggml_threadpool_t decode_tp;
    ggml_threadpool_t batch_tp;
    hanami::spec::NeuralDrafter * drafter;

    ScopedVerifyThreadpool(llama_context * c, ggml_threadpool_t d, ggml_threadpool_t b,
                           hanami::spec::NeuralDrafter * nd = nullptr)
        : ctx(c), decode_tp(d), batch_tp(b), drafter(nd) {
        if (!drafter && ctx && decode_tp && batch_tp && decode_tp != batch_tp) {
            llama_attach_threadpool(ctx, decode_tp, decode_tp);
        }
    }

    ~ScopedVerifyThreadpool() {
        if (!drafter && ctx && decode_tp && batch_tp && decode_tp != batch_tp) {
            llama_attach_threadpool(ctx, decode_tp, batch_tp);
        }
    }
};

struct ModelHandle {
    struct PartialCheckpoint {
        size_t pos = 0; // evaluated token count [0..pos-1]
        std::vector<uint8_t> data; // LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY snapshot
    };

    llama_model * model = nullptr;
    llama_model * draft_model = nullptr;
    mtmd_context * multimodal = nullptr;
    std::string model_path;
    int model_fd = -1;
    std::string draft_model_path;
    std::string draft_label;
    std::string mmproj_path;
    bool gpu_offload_active = false;
    bool gpu_fallback = false;
    hanami::backend::GpuBackendMode active_gpu_mode = hanami::backend::GpuBackendMode::CPU;
    // Persistent text session (PocketPal / ChatterUI keep a live context for KV reuse).
    llama_context * ctx = nullptr;
    llama_batch_ext * batch = nullptr;
    ggml_threadpool_t threadpool = nullptr;
    ggml_threadpool_t threadpool_batch = nullptr;
    std::unique_ptr<hanami::spec::NeuralDrafter> neural_drafter;
    std::unique_ptr<hanami::spec::AdaptiveSuffixDrafter> suffix_drafter;
    std::vector<llama_token> cached_tokens;
    std::vector<llama_token> suffix_history;
    std::vector<PartialCheckpoint> checkpoints;
    int ctx_tokens = 0;
    int threads = 0;
    int n_rs_seq = 0;
    bool media_dirty = false;
    std::atomic<bool> cancelled{false};
    std::mutex decode_mutex;

    void release_session() {
        // Free neural_drafter BEFORE detaching threadpools & freeing ctx (ctx_dft holds ctx_other = ctx).
        neural_drafter.reset();
        if (batch) {
            llama_batch_ext_free(batch);
            batch = nullptr;
        }
        detach_and_free_threadpools(ctx, threadpool, threadpool_batch);
        if (ctx) {
            llama_free(ctx);
            ctx = nullptr;
        }
        cached_tokens.clear();
        checkpoints.clear();
        ctx_tokens = 0;
        threads = 0;
        n_rs_seq = 0;
        media_dirty = false;
    }

    ~ModelHandle() {
        release_session();
        if (draft_model) llama_model_free(draft_model);
        if (multimodal) mtmd_free(multimodal);
        if (model) llama_model_free(model);
#if defined(__unix__) || defined(__linux__) || defined(__ANDROID__)
        if (model_fd >= 0) {
            ::close(model_fd);
            model_fd = -1;
        }
#endif
    }
};
std::mutex registry_mutex;
std::unordered_map<jlong, std::shared_ptr<ModelHandle>> registry;
jlong next_handle = 1;
std::atomic<int> last_model_requested_gpu_mode{static_cast<int>(hanami::backend::GpuBackendMode::CPU)};
std::atomic<int> last_model_active_gpu_mode{static_cast<int>(hanami::backend::GpuBackendMode::CPU)};
std::atomic<bool> last_model_gpu_fallback{false};
std::string last_draft_label;

int recommended_mm_threads() {
    const int32_t cpu = std::max<int32_t>(1, cached_cpu_clusters().total_cpus);
    if (cpu <= 1) return 1;
    if (cpu <= 4) return cpu;
    return std::min<int32_t>(6, std::max<int32_t>(1, (cpu * 4) / 5));
}

// Restricts llama_model_load_from_file to CPU-only using llama.cpp's `--device none` idiom
// (non-null pointer to an empty null-terminated accelerator list `{ nullptr }`).
// Neither CPU fallback nor turning GPU offload OFF touches Vulkan/OpenCL drivers.
// Never put GGML_BACKEND_DEVICE_TYPE_CPU in params.devices: llama_context always appends its
// own `backend_cpu` and only attaches persistent threadpools to that `backend_cpu`, so passing
// a CPU device here creates a duplicate higher-priority CPU backend that bypasses
// `llama_attach_threadpool` and spawns disposable threadpools inheriting a single-core affinity.
std::array<ggml_backend_dev_t, 1> cpu_only_device_list() {
    return { nullptr };
}

llama_model_params make_cpu_only_model_params(std::array<ggml_backend_dev_t, 1> & cpu_devs) {
    llama_model_params params = llama_model_default_params();
    params.n_gpu_layers = 0;
    // AUTO → mmap on Android (llama.cpp default). ChatterUI also enables mlock;
    // Hanami intentionally skips mlock so the LMK can reclaim idle weight pages
    // (see docs/plans/background-mode.md).
    params.load_mode = LLAMA_LOAD_MODE_AUTO;
    params.devices = cpu_devs.data();
    return params;
}

struct FileCloser {
    void operator()(FILE * f) const noexcept {
        if (f) std::fclose(f);
    }
};

llama_model * load_llama_model_checked(
        const std::string & path,
        int model_fd,
        llama_model_params params) {
    try {
        if (model_fd >= 0) {
            bool mmap_ok = false;
            FILE * raw_fp = hanami::fdload::open_file_ptr_from_fd(model_fd, mmap_ok);
            if (!raw_fp) {
                return nullptr;
            }
            std::unique_ptr<FILE, FileCloser> fp(raw_fp);
            if (!mmap_ok) {
                params.load_mode = LLAMA_LOAD_MODE_NONE;
            }
            return llama_model_load_from_file_ptr(fp.get(), params);
        }
        if (path.empty()) {
            return nullptr;
        }
        return llama_model_load_from_file(path.c_str(), params);
    } catch (...) {
        return nullptr;
    }
}

std::shared_ptr<ModelHandle> find_model(jlong id) {
    std::lock_guard<std::mutex> lock(registry_mutex);
    auto found = registry.find(id);
    return found == registry.end() ? nullptr : found->second;
}

void setup_batch(llama_batch_ext * batch, const llama_token * tokens, int count,
                 llama_pos start, bool /*mrope*/) {
    llama_batch_ext_clear(batch);
    for (int i = 0; i < count; ++i) {
        const int index = llama_batch_ext_add_token(batch, 0, tokens[i]);
        const llama_pos positions[4] = { start + i, 0, 0, 0 };
        llama_batch_ext_set_pos(batch, index, positions);
    }
    llama_batch_ext_set_output_logits(batch, count - 1, true);
}

jstring make_string(JNIEnv * env, const std::string & value) {
    return env->NewStringUTF(value.c_str());
}

constexpr int32_t kMaxUbatchTokens = 512;

int32_t choose_batch_size(int context_tokens) {
    // Keep physical ubatch <= kMaxUbatchTokens (llama.cpp / PocketPal / ChatterUI default) so
    // activation scratch stays inside mobile L2/L3 cache and avoids prefill RSS spikes (trim=10).
    if (context_tokens >= kMaxUbatchTokens) return kMaxUbatchTokens;
    return std::max(64, context_tokens / 2);
}

int32_t choose_batch_threads(int32_t decode_threads, int32_t total_cpus) {
    // Keep in sync with Java CpuTopology.recommendedBatchThreads (ADR 0001 §4).
    return hanami::topo::choose_batch_threads(cached_cpu_clusters(), decode_threads, total_cpus);
}

llama_context_params make_ctx_params(ModelHandle * state, int context_tokens, int threads,
                                     int n_rs_seq = 0, bool use_gpu = false) {
    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.abort_callback = [](void * data) {
        return static_cast<std::atomic<bool> *>(data)->load();
    };
    ctx_params.abort_callback_data = &state->cancelled;
    ctx_params.n_ctx = context_tokens;
    const int32_t batch = choose_batch_size(context_tokens);
    ctx_params.n_batch = batch;
    ctx_params.n_ubatch = batch;
    ctx_params.n_rs_seq = static_cast<uint32_t>(std::max(0, n_rs_seq));
    // Explicitly disable KQV and compute-op GPU offload in CPU mode so a previously dlopen'd
    // Vulkan/OpenCL backend in the same process never intercepts CPU prefill or KV allocations.
    ctx_params.offload_kqv = use_gpu;
    ctx_params.op_offload = use_gpu;
    // flash_attn_type stays at llama.cpp default (AUTO); do not set it redundantly.
    const int32_t total_cpus = std::max<int32_t>(1, cached_cpu_clusters().total_cpus);
    ctx_params.n_threads = std::clamp<int32_t>(threads, 1, total_cpus);
    ctx_params.n_threads_batch = choose_batch_threads(ctx_params.n_threads, total_cpus);
    return ctx_params;
}

// Allocates a llama_context for state->model. If GPU offload is active and context allocation
// fails (e.g. Vulkan/OpenCL KV/compute OOM or driver error), frees the GPU model first to reclaim
// unified mobile RAM, reloads strictly on CPU (devices={CPU}, n_gpu_layers=0), re-attaches
// mmproj if present, and retries context allocation with offload_kqv=false and op_offload=false.
llama_context * init_context_with_cpu_fallback(
        ModelHandle * state, int context_tokens, int threads, int n_rs_seq,
        bool embeddings, llama_context_params & out_ctx_params) {
    if (!state || !state->model) return nullptr;
    auto create_ctx = [&](bool use_gpu) -> llama_context * {
        out_ctx_params = make_ctx_params(state, context_tokens, threads, n_rs_seq, use_gpu);
        out_ctx_params.embeddings = embeddings;
        return state->model ? llama_init_from_model(state->model, out_ctx_params) : nullptr;
    };
    auto reload_cpu_model = [&]() -> bool {
#if defined(HANAMI_ENABLE_VULKAN_OFFLOAD) || defined(HANAMI_ENABLE_OPENCL_OFFLOAD)
        if (state->model_path.empty() && state->model_fd < 0) return false;
        state->release_session();
        if (state->multimodal) {
            mtmd_free(state->multimodal);
            state->multimodal = nullptr;
        }
        if (state->model) {
            llama_model_free(state->model);
            state->model = nullptr;
        }
        last_model_active_gpu_mode.store(static_cast<int>(hanami::backend::GpuBackendMode::CPU));
        last_model_gpu_fallback.store(true);

        auto cpu_devs = cpu_only_device_list();
        llama_model_params cpu_params = make_cpu_only_model_params(cpu_devs);
        state->model = load_llama_model_checked(state->model_path, state->model_fd, cpu_params);
        if (!state->model) {
            return false;
        }
        if (!state->mmproj_path.empty()) {
            mtmd_context_params mm_params = mtmd_context_params_default();
            mm_params.use_gpu = false;
            mm_params.n_threads = recommended_mm_threads();
            state->multimodal = mtmd_init_from_file(state->mmproj_path.c_str(), state->model, mm_params);
            if (!state->multimodal) {
                return false;
            }
        }
        return true;
#else
        return false;
#endif
    };

    const bool was_gpu = state->gpu_offload_active;
    llama_context * ctx = hanami::backend::try_context_with_cpu_fallback<llama_context *>(
            state->gpu_offload_active, state->gpu_fallback, create_ctx, reload_cpu_model);
#if defined(__ANDROID__) && (defined(HANAMI_ENABLE_VULKAN_OFFLOAD) || defined(HANAMI_ENABLE_OPENCL_OFFLOAD))
    if (was_gpu && !state->gpu_offload_active) {
        __android_log_print(
                ctx ? ANDROID_LOG_WARN : ANDROID_LOG_ERROR, "HanamiNative",
                "GPU context allocation failed; CPU-only reload fallback %s",
                ctx ? "succeeded" : "failed");
    }
#else
    (void) was_gpu;
#endif
    return ctx;
}

bool ensure_text_session(ModelHandle * state, int context_tokens, int threads, int n_rs_seq,
                         std::string & error) {
    if (state->ctx && !state->media_dirty
            && state->ctx_tokens == context_tokens && state->threads == threads
            && state->n_rs_seq == n_rs_seq) {
        return true;
    }
    state->release_session();
    llama_context_params ctx_params{};
    state->ctx = init_context_with_cpu_fallback(
            state, context_tokens, threads, n_rs_seq, false, ctx_params);
    if (!state->ctx) {
        error = "Ran out of memory allocating the context. Close other apps or use a smaller model, then try again. Your chat is saved.";
        return false;
    }
    attach_persistent_threadpools(
            state->ctx, ctx_params.n_threads, ctx_params.n_threads_batch,
            state->threadpool, state->threadpool_batch);
    if (state->draft_model && n_rs_seq > 0) {
        std::string draft_err;
        state->neural_drafter = hanami::spec::NeuralDrafter::create(
                state->draft_model,
                state->ctx,
                ctx_params.n_threads,
                ctx_params.n_threads_batch,
                state->gpu_offload_active,
                state->threadpool,
                state->threadpool_batch,
                draft_err);
        if (!state->neural_drafter) {
#if defined(__ANDROID__)
            __android_log_print(ANDROID_LOG_WARN, "HanamiSpec",
                    "NeuralDrafter::create failed (%s); falling back to Adaptive Suffix",
                    draft_err.c_str());
#endif
            state->draft_label.clear();
            std::lock_guard<std::mutex> reg_lock(registry_mutex);
            last_draft_label.clear();
        }
    }
    state->batch = llama_batch_ext_init(state->ctx);
    if (!state->batch) {
        state->release_session();
        error = "Cannot allocate inference batch";
        return false;
    }
    state->ctx_tokens = context_tokens;
    state->threads = threads;
    state->n_rs_seq = n_rs_seq;
    state->media_dirty = false;
    return true;
}

size_t common_prefix_len(const std::vector<llama_token> & a, const std::vector<llama_token> & b) {
    const size_t n = std::min(a.size(), b.size());
    size_t i = 0;
    while (i < n && a[i] == b[i]) ++i;
    return i;
}

void report_progress(JNIEnv * env, jobject sink, jmethodID cb, const char * stage, int done, int total) {
    if (!cb || !sink || !stage) return;
    jstring jstage = env->NewStringUTF(stage);
    if (!jstage) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return;
    }
    env->CallVoidMethod(sink, cb, jstage, static_cast<jint>(done), static_cast<jint>(total));
    env->DeleteLocalRef(jstage);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

// Returns false on decode error or cancel. On cancel, sets error empty and
// cancelled stays true — caller must release_session() so cached_tokens cannot
// claim a partially evaluated prompt.
bool eval_tokens(ModelHandle * state, const llama_token * tokens, int count, int start_pos,
                 bool mrope, std::string & error,
                 JNIEnv * env = nullptr, jobject sink = nullptr,
                 jmethodID progress_cb = nullptr, int total_tokens = 0,
                 bool feed_drafter = false, bool preserve_tail_rollback = false) {
    int position = start_pos;
    int remaining = count;
    const int total = total_tokens > 0 ? total_tokens : (start_pos + count);
    const int chunk = static_cast<int>(choose_batch_size(state->ctx_tokens));
    if (remaining > 0) {
        report_progress(env, sink, progress_cb, "prefill", position, total);
    }
    while (remaining > 0) {
        if (state->cancelled.load()) {
            error.clear();
            return false;
        }
        int n = std::min(chunk, remaining);
        // llama_memory_recurrent only stores rollback snapshots when the final ubatch
        // has n_seq_tokens <= n_rs_seq + 1. Keep the last 2 prompt tokens in their own
        // final batch so cell.rs_max >= 1 and prompt-lookup tail trim always succeeds.
        if (preserve_tail_rollback && state->n_rs_seq > 0 && remaining > 2) {
            n = std::min(chunk, remaining - 2);
        }
        setup_batch(state->batch, tokens + (position - start_pos), n, position, mrope);
        if (llama_process(state->ctx, LLAMA_PROCESS_TYPE_DECODE, state->batch) != 0) {
            error = "Model failed while evaluating the prompt";
            return false;
        }
        if (feed_drafter && state->neural_drafter) {
            if (!state->neural_drafter->on_target_decoded(
                    tokens + (position - start_pos), static_cast<llama_pos>(position), n)) {
                state->neural_drafter->reset_kv();
            }
        }
        position += n;
        remaining -= n;
        report_progress(env, sink, progress_cb, "prefill", position, total);
    }
    return true;
}

constexpr size_t kMaxPartialCheckpointBytes = 512 * 1024; // 512 KB cap (pure recurrent state only)
constexpr size_t kMaxSwaSystemCheckpointBytes = 16 * 1024 * 1024; // per-checkpoint cap, SWA-hybrid LFM3
constexpr size_t kMaxCheckpointBudgetBytes = 32 * 1024 * 1024; // total RAM budget, all checkpoints
constexpr size_t kMaxPartialCheckpoints = 6;

// Save a lightweight recurrent partial state snapshot at pos (tokens [0..pos-1] evaluated).
// For SWA-hybrid models (e.g. LFM3 with llama_model_n_swa > 0), PARTIAL_ONLY also serializes
// sliding-window KV layers (~1.5-4 MB for the static system prompt). Per-turn checkpoints
// are allowed on SWA models within a hard total RAM budget (spec-prompt-kv-cache-prefill
// 5.2): without them seq_rm refusal collapses reuse to the system boundary and the whole
// history+ledger re-prefills every turn. Oldest non-system checkpoint evicts first.
void save_partial_checkpoint(ModelHandle * state, size_t pos, bool is_system_boundary = false,
                             JNIEnv * env = nullptr, jobject sink = nullptr,
                             jmethodID progress_cb = nullptr) {
    if (!state || !state->ctx || !state->model || pos == 0) return;
    if (!llama_model_is_hybrid(state->model) && !llama_model_is_recurrent(state->model)) return;
    const bool has_swa = llama_model_n_swa(state->model) > 0;
    const size_t max_bytes = has_swa ? kMaxSwaSystemCheckpointBytes : kMaxPartialCheckpointBytes;
    const size_t sz = llama_state_seq_get_size_ext(
            state->ctx, 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY);
    if (sz > max_bytes) {
        report_progress(env, sink, progress_cb, "sys_ckpt_skip",
                        static_cast<int>(sz / 1024), static_cast<int>(max_bytes / 1024));
        return;
    }
    if (sz <= 16) return;

    state->checkpoints.erase(
            std::remove_if(state->checkpoints.begin(), state->checkpoints.end(),
                           [pos](const ModelHandle::PartialCheckpoint & c) { return c.pos >= pos; }),
            state->checkpoints.end());

    // Keep checkpoint[0] (system prompt boundary) and evict oldest intermediate checkpoint if full.
    while (state->checkpoints.size() >= kMaxPartialCheckpoints) {
        if (state->checkpoints.size() > 1) {
            state->checkpoints.erase(state->checkpoints.begin() + 1);
        } else {
            state->checkpoints.erase(state->checkpoints.begin());
        }
    }

    auto total_bytes = [&]() {
        size_t t = 0;
        for (const auto & c : state->checkpoints) t += c.data.size();
        return t;
    };
    while (!state->checkpoints.empty() && total_bytes() + sz > kMaxCheckpointBudgetBytes) {
        // Evict oldest non-system checkpoint; system boundary is checkpoints[0]
        // only while it is the smallest pos. Never evict the last remaining one
        // if it alone fits the budget.
        if (state->checkpoints.size() > 1) {
            state->checkpoints.erase(state->checkpoints.begin() + 1);
        } else if (sz > kMaxCheckpointBudgetBytes) {
            return;
        } else {
            state->checkpoints.erase(state->checkpoints.begin());
        }
    }
    if (sz > kMaxCheckpointBudgetBytes) return;
    report_progress(env, sink, progress_cb, "ckpt_save",
                    static_cast<int>(pos), static_cast<int>(sz / 1024));
    std::vector<uint8_t> buf(sz);
    const size_t written = llama_state_seq_get_data_ext(
            state->ctx, buf.data(), buf.size(), 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY);
    if (written == 0) return;
    buf.resize(written);
    state->checkpoints.push_back({ pos, std::move(buf) });
}

// Find the token boundary right after the static ChatML system prompt ("<|im_end|>\n")
// so we can snapshot the recurrent state once on turn 1 and reuse it across future turns.
size_t find_system_prompt_boundary(const llama_vocab * vocab, const std::string & input,
                                   const std::vector<llama_token> & full_tokens) {
    if (input.find("<|im_start|>system") == std::string::npos) return 0;
    const std::string marker = "<|im_end|>\n";
    const size_t end_pos = input.find(marker);
    if (end_pos == std::string::npos) return 0;
    const size_t prefix_bytes = end_pos + marker.size();
    if (prefix_bytes >= input.size()) return 0;

    int n = llama_tokenize(vocab, input.data(), static_cast<int32_t>(prefix_bytes),
                           nullptr, 0, false, true);
    if (n < 0) n = -n;
    if (n < 32 || static_cast<size_t>(n) >= full_tokens.size()) return 0;
    std::vector<llama_token> sys_tokens(static_cast<size_t>(n));
    int converted = llama_tokenize(vocab, input.data(), static_cast<int32_t>(prefix_bytes),
                                   sys_tokens.data(), n, false, true);
    if (converted < 32 || static_cast<size_t>(converted) >= full_tokens.size()) return 0;
    for (int i = 0; i < converted; ++i) {
        if (sys_tokens[static_cast<size_t>(i)] != full_tokens[static_cast<size_t>(i)]) {
            return 0;
        }
    }
    return static_cast<size_t>(converted);
}

// Find the token boundary right before the variable RequestLedger suffix
// ("<|im_start|>user\n[Internal memory") so hybrid models can snapshot the stable
// conversation history and reuse it across turns instead of falling back to sys_end.
size_t find_ledger_boundary(const llama_vocab * vocab, const std::string & input,
                            const std::vector<llama_token> & full_tokens) {
    const std::string marker = "<|im_start|>user\n[Internal memory";
    const size_t marker_pos = input.rfind(marker);
    if (marker_pos == std::string::npos || marker_pos == 0 || marker_pos >= input.size()) {
        return 0;
    }
    int n = llama_tokenize(vocab, input.data(), static_cast<int32_t>(marker_pos),
                           nullptr, 0, false, true);
    if (n < 0) n = -n;
    if (n <= 0 || static_cast<size_t>(n) >= full_tokens.size()) return 0;
    std::vector<llama_token> prefix_tokens(static_cast<size_t>(n));
    int converted = llama_tokenize(vocab, input.data(), static_cast<int32_t>(marker_pos),
                                   prefix_tokens.data(), n, false, true);
    if (converted <= 0 || static_cast<size_t>(converted) >= full_tokens.size()) return 0;
    for (int i = 0; i < converted; ++i) {
        if (prefix_tokens[static_cast<size_t>(i)] != full_tokens[static_cast<size_t>(i)]) {
            return 0;
        }
    }
    return static_cast<size_t>(converted);
}

// Extract a plain literal trigger from simple patterns like "(<tool_call>)" so normal prose
// turns avoid O(N^2) per-token std::regex_search and upfront GBNF compilation.
std::string extract_literal_trigger(const std::string & pattern) {
    if (pattern.empty()) return {};
    std::string inner = pattern;
    if (inner.size() >= 2 && inner.front() == '(' && inner.back() == ')') {
        inner = inner.substr(1, inner.size() - 2);
    }
    if (inner.empty()) return {};
    for (char c : inner) {
        switch (c) {
            case '\\': case '.': case '*': case '+': case '?':
            case '[': case ']': case '(': case ')': case '{': case '}':
            case '|': case '^': case '$':
                return {};
            default:
                break;
        }
    }
    return inner;
}

// Drop positions [shared, ∞). Returns the retained prefix length (<= shared).
// LFM2/LFM3 are hybrid — partial seq_rm fails once distance exceeds n_rs_seq; in that case
// restore the deepest partial-state checkpoint <= shared instead of clearing all memory.
size_t trim_cached_prefix(ModelHandle * state, size_t shared) {
    llama_memory_t mem = llama_get_memory(state->ctx);
    if (!mem) {
        state->cached_tokens.clear();
        state->checkpoints.clear();
        return 0;
    }
    if (shared >= state->cached_tokens.size()) {
        return state->cached_tokens.size();
    }
    if (llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(shared), -1)) {
        if (state->neural_drafter) state->neural_drafter->trim_kv(static_cast<llama_pos>(shared));
        state->cached_tokens.resize(shared);
        state->checkpoints.erase(
                std::remove_if(state->checkpoints.begin(), state->checkpoints.end(),
                               [shared](const ModelHandle::PartialCheckpoint & c) {
                                   return c.pos > shared;
                               }),
                state->checkpoints.end());
        return shared;
    }
    // Hybrid/recurrent rollback fallback: restore the deepest partial checkpoint <= shared.
    int best_idx = -1;
    for (int i = static_cast<int>(state->checkpoints.size()) - 1; i >= 0; --i) {
        if (state->checkpoints[static_cast<size_t>(i)].pos > 0
                && state->checkpoints[static_cast<size_t>(i)].pos <= shared) {
            best_idx = i;
            break;
        }
    }
    if (best_idx >= 0) {
        const auto & ckpt = state->checkpoints[static_cast<size_t>(best_idx)];
        const size_t ckpt_pos = ckpt.pos;
        const size_t restored = llama_state_seq_set_data_ext(
                state->ctx, ckpt.data.data(), ckpt.data.size(), 0,
                LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY);
        if (restored > 0 && llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(ckpt_pos), -1)) {
            if (state->neural_drafter) state->neural_drafter->trim_kv(static_cast<llama_pos>(ckpt_pos));
            state->cached_tokens.resize(ckpt_pos);
            state->checkpoints.resize(static_cast<size_t>(best_idx) + 1);
            return ckpt_pos;
        }
    }
    llama_memory_clear(mem, true);
    if (state->neural_drafter) state->neural_drafter->reset_kv();
    state->cached_tokens.clear();
    state->checkpoints.clear();
    return 0;
}

// Convert complete UTF-8 codepoints into JNI UTF-16; carry incomplete bytes
// across tokenizer piece boundaries (important for Polish text and emoji).
std::u16string decode_utf8_prefix(std::string & pending) {
    std::u16string decoded;
    size_t i = 0;
    while (i < pending.size()) {
        const uint8_t lead = static_cast<uint8_t>(pending[i]);
        uint32_t cp = 0;
        size_t width = 0;
        if (lead < 0x80) { cp = lead; width = 1; }
        else if (lead >= 0xC2 && lead <= 0xDF) { cp = lead & 0x1F; width = 2; }
        else if (lead >= 0xE0 && lead <= 0xEF) { cp = lead & 0x0F; width = 3; }
        else if (lead >= 0xF0 && lead <= 0xF4) { cp = lead & 0x07; width = 4; }
        else { decoded.push_back(u'\uFFFD'); ++i; continue; }

        if (i + width > pending.size()) break;
        bool valid = true;
        for (size_t j = 1; j < width; ++j) {
            uint8_t x = static_cast<uint8_t>(pending[i + j]);
            if ((x & 0xC0) != 0x80) { valid = false; break; }
            cp = (cp << 6) | (x & 0x3F);
        }
        if (!valid || (width == 3 && cp < 0x800) || (width == 4 && cp < 0x10000)
            || (cp >= 0xD800 && cp <= 0xDFFF) || cp > 0x10FFFF) {
            decoded.push_back(u'\uFFFD');
            ++i;
            continue;
        }
        if (cp <= 0xFFFF) {
            decoded.push_back(static_cast<char16_t>(cp));
        } else {
            cp -= 0x10000;
            decoded.push_back(static_cast<char16_t>(0xD800 + (cp >> 10)));
            decoded.push_back(static_cast<char16_t>(0xDC00 + (cp & 0x3FF)));
        }
        i += width;
    }
    pending.erase(0, i);
    return decoded;
}

void deliver(JNIEnv * env, jobject sink, jmethodID method, const std::u16string & text) {
    if (text.empty()) return;
    jstring piece = env->NewString(reinterpret_cast<const jchar *>(text.data()),
                                   static_cast<jsize>(text.size()));
    if (piece) {
        env->CallVoidMethod(sink, method, piece);
        env->DeleteLocalRef(piece);
    }
}

hanami::backend::GpuBackendMode parse_gpu_backend_mode(jint raw_mode) {
    if (raw_mode == static_cast<jint>(hanami::backend::GpuBackendMode::VULKAN)) {
        return hanami::backend::GpuBackendMode::VULKAN;
    }
    if (raw_mode == static_cast<jint>(hanami::backend::GpuBackendMode::OPENCL)) {
        return hanami::backend::GpuBackendMode::OPENCL;
    }
    return hanami::backend::GpuBackendMode::CPU;
}

jlong load_model_impl(
        JNIEnv * env,
        jstring path,
        jint raw_model_fd,
        jstring mmproj_path,
        hanami::backend::GpuBackendMode requested_mode,
        jstring opencl_cache_dir) {
    using hanami::backend::GpuBackendMode;
    hanami::backend::ensure_backend_initialized();
    if (!hanami::backend::loaded_cpu_backend_info().available) {
        return 0;
    }
    std::string filename;
    if (path && env->GetStringLength(path) > 0) {
        const char * raw = env->GetStringUTFChars(path, nullptr);
        if (!raw) return 0;
        filename.assign(raw);
        env->ReleaseStringUTFChars(path, raw);
    }
    const int effective_fd = raw_model_fd >= 0
            ? static_cast<int>(raw_model_fd)
            : hanami::fdload::parse_proc_self_fd(filename);
    if (effective_fd < 0 && filename.empty()) {
        return 0;
    }

    std::string cache_dir;
    if (opencl_cache_dir && env->GetStringLength(opencl_cache_dir) > 0) {
        const char * raw_cache = env->GetStringUTFChars(opencl_cache_dir, nullptr);
        if (raw_cache) {
            cache_dir.assign(raw_cache);
            env->ReleaseStringUTFChars(opencl_cache_dir, raw_cache);
        }
    }

    auto cpu_devs = cpu_only_device_list();
    std::array<ggml_backend_dev_t, 2> selected_gpu_devs = { nullptr, nullptr };
    llama_model_params params = make_cpu_only_model_params(cpu_devs);
    GpuBackendMode active_mode = GpuBackendMode::CPU;
    bool gpu_fallback = false;

    if (requested_mode == GpuBackendMode::VULKAN) {
#ifdef HANAMI_ENABLE_VULKAN_OFFLOAD
        const auto vk = hanami::backend::ensure_vulkan_backend_loaded();
        ggml_backend_dev_t vk_dev = vk.loaded
                ? hanami::backend::find_gpu_backend_device("Vulkan")
                : nullptr;
        if (vk_dev != nullptr && llama_supports_gpu_offload()) {
            selected_gpu_devs = { vk_dev, nullptr };
            params = llama_model_default_params();
            params.devices = selected_gpu_devs.data();
            params.n_gpu_layers = -1; // all layers
            params.load_mode = LLAMA_LOAD_MODE_AUTO;
            active_mode = GpuBackendMode::VULKAN;
        } else {
            gpu_fallback = true;
        }
#else
        gpu_fallback = true;
#endif
    } else if (requested_mode == GpuBackendMode::OPENCL) {
#ifdef HANAMI_ENABLE_OPENCL_OFFLOAD
        const auto ocl = hanami::backend::ensure_opencl_backend_loaded(cache_dir);
        ggml_backend_dev_t ocl_dev = ocl.loaded
                ? hanami::backend::find_gpu_backend_device("OpenCL")
                : nullptr;
        if (ocl_dev != nullptr && llama_supports_gpu_offload()) {
            selected_gpu_devs = { ocl_dev, nullptr };
            params = llama_model_default_params();
            params.devices = selected_gpu_devs.data();
            params.n_gpu_layers = -1; // all layers
            params.load_mode = LLAMA_LOAD_MODE_AUTO;
            active_mode = GpuBackendMode::OPENCL;
        } else {
            gpu_fallback = true;
        }
#else
        (void) cache_dir;
        gpu_fallback = true;
#endif
    }

    auto state = std::make_shared<ModelHandle>();
    state->model_path = filename;
    if (effective_fd >= 0) {
        state->model_fd = hanami::fdload::dup_readable_fd(effective_fd);
        if (state->model_fd < 0) {
            return 0;
        }
    }
    state->model = load_llama_model_checked(state->model_path, state->model_fd, params);
#if defined(HANAMI_ENABLE_VULKAN_OFFLOAD) || defined(HANAMI_ENABLE_OPENCL_OFFLOAD)
    if (!state->model && active_mode != GpuBackendMode::CPU) {
        gpu_fallback = true;
        active_mode = GpuBackendMode::CPU;
        llama_model_params cpu_params = make_cpu_only_model_params(cpu_devs);
        state->model = load_llama_model_checked(state->model_path, state->model_fd, cpu_params);
    }
#endif
    if (!state->model) {
        return 0;
    }
    if (mmproj_path && env->GetStringLength(mmproj_path) > 0) {
        const char * raw_mmproj = env->GetStringUTFChars(mmproj_path, nullptr);
        if (!raw_mmproj) {
            return 0;
        }
        std::string mmproj_str(raw_mmproj);
        env->ReleaseStringUTFChars(mmproj_path, raw_mmproj);
        mtmd_context_params mm_params = mtmd_context_params_default();
        mm_params.use_gpu = false;
        mm_params.n_threads = recommended_mm_threads();
        state->multimodal = mtmd_init_from_file(mmproj_str.c_str(), state->model, mm_params);
        if (!state->multimodal) {
            return 0;
        }
        state->mmproj_path = std::move(mmproj_str);
    }
    state->gpu_offload_active = (active_mode != GpuBackendMode::CPU);
    state->active_gpu_mode = active_mode;
    state->gpu_fallback = gpu_fallback;
    last_model_requested_gpu_mode.store(static_cast<int>(requested_mode));
    last_model_active_gpu_mode.store(static_cast<int>(active_mode));
    last_model_gpu_fallback.store(gpu_fallback);
    std::lock_guard<std::mutex> lock(registry_mutex);
    const jlong id = next_handle++;
    registry.emplace(id, std::move(state));
    return id;
}
} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_notcherry_lfm3pocket_NativeBridge_isVulkanBuildEnabled(JNIEnv *, jclass) {
#ifdef HANAMI_ENABLE_VULKAN_OFFLOAD
    return JNI_TRUE;
#else
    return JNI_FALSE;
#endif
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_notcherry_lfm3pocket_NativeBridge_isOpenClBuildEnabled(JNIEnv *, jclass) {
#ifdef HANAMI_ENABLE_OPENCL_OFFLOAD
    return JNI_TRUE;
#else
    return JNI_FALSE;
#endif
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_notcherry_lfm3pocket_NativeBridge_loadModel(
        JNIEnv * env, jclass, jstring path, jstring mmproj_path) {
    return load_model_impl(env, path, -1, mmproj_path, hanami::backend::GpuBackendMode::CPU, nullptr);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_notcherry_lfm3pocket_NativeBridge_loadModelWithOptions(
        JNIEnv * env, jclass, jstring path, jstring mmproj_path, jboolean gpu_offload) {
    return load_model_impl(
            env,
            path,
            -1,
            mmproj_path,
            gpu_offload == JNI_TRUE
                    ? hanami::backend::GpuBackendMode::VULKAN
                    : hanami::backend::GpuBackendMode::CPU,
            nullptr);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_notcherry_lfm3pocket_NativeBridge_loadModelWithBackend(
        JNIEnv * env,
        jclass,
        jstring path,
        jstring mmproj_path,
        jint gpu_backend_mode,
        jstring opencl_cache_dir) {
    return load_model_impl(
            env,
            path,
            -1,
            mmproj_path,
            parse_gpu_backend_mode(gpu_backend_mode),
            opencl_cache_dir);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_notcherry_lfm3pocket_NativeBridge_loadModelWithBackendAndFd(
        JNIEnv * env,
        jclass,
        jstring path,
        jint model_fd,
        jstring mmproj_path,
        jint gpu_backend_mode,
        jstring opencl_cache_dir) {
    return load_model_impl(
            env,
            path,
            model_fd,
            mmproj_path,
            parse_gpu_backend_mode(gpu_backend_mode),
            opencl_cache_dir);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_notcherry_lfm3pocket_NativeBridge_loadDraftModel(
        JNIEnv * env, jclass, jlong handle, jstring draft_path) {
    auto state = find_model(handle);
    if (!state || !state->model || !draft_path || env->GetStringLength(draft_path) == 0) {
        return make_string(env, "");
    }
    const char * raw = env->GetStringUTFChars(draft_path, nullptr);
    if (!raw) return make_string(env, "");
    std::string path_str(raw);
    env->ReleaseStringUTFChars(draft_path, raw);

    std::lock_guard<std::mutex> lock(state->decode_mutex);
    state->release_session();
    if (state->draft_model) {
        llama_model_free(state->draft_model);
        state->draft_model = nullptr;
        state->draft_model_path.clear();
        state->draft_label.clear();
    }

    auto cpu_devs = cpu_only_device_list();
    llama_model_params dparams = make_cpu_only_model_params(cpu_devs);
    std::array<ggml_backend_dev_t, 2> selected_gpu_devs{ nullptr, nullptr };
#if defined(HANAMI_ENABLE_VULKAN_OFFLOAD) || defined(HANAMI_ENABLE_OPENCL_OFFLOAD)
    if (state->gpu_offload_active && llama_supports_gpu_offload()) {
        const char * dev_name = state->active_gpu_mode == hanami::backend::GpuBackendMode::OPENCL
                ? "OpenCL"
                : "Vulkan";
        ggml_backend_dev_t gpu_dev = hanami::backend::find_gpu_backend_device(dev_name);
        if (gpu_dev != nullptr) {
            selected_gpu_devs = { gpu_dev, nullptr };
            dparams = llama_model_default_params();
            dparams.devices = selected_gpu_devs.data();
            dparams.n_gpu_layers = -1;
            dparams.load_mode = LLAMA_LOAD_MODE_AUTO;
        }
    }
#endif
    llama_model * dmodel = llama_model_load_from_file(path_str.c_str(), dparams);
    if (!dmodel && state->gpu_offload_active) {
        llama_model_params cpu_params = make_cpu_only_model_params(cpu_devs);
        dmodel = llama_model_load_from_file(path_str.c_str(), cpu_params);
    }
    if (!dmodel) {
        std::lock_guard<std::mutex> reg_lock(registry_mutex);
        last_draft_label.clear();
        return make_string(env, "");
    }
    std::string val_err;
    if (!hanami::spec::NeuralDrafter::validate_draft_model(state->model, dmodel, val_err)) {
#if defined(__ANDROID__)
        __android_log_print(ANDROID_LOG_WARN, "HanamiSpec",
                "Rejected draft GGUF (%s)", val_err.c_str());
#endif
        llama_model_free(dmodel);
        std::lock_guard<std::mutex> reg_lock(registry_mutex);
        last_draft_label.clear();
        return make_string(env, "");
    }
    state->draft_model = dmodel;
    state->draft_model_path = std::move(path_str);
    state->draft_label = hanami::spec::NeuralDrafter::describe_draft_model(dmodel);
    {
        std::lock_guard<std::mutex> reg_lock(registry_mutex);
        last_draft_label = state->draft_label;
    }
    return make_string(env, state->draft_label);
}

extern "C" JNIEXPORT void JNICALL
Java_com_notcherry_lfm3pocket_NativeBridge_unloadDraftModel(
        JNIEnv *, jclass, jlong handle) {
    auto state = find_model(handle);
    if (!state) return;
    std::lock_guard<std::mutex> lock(state->decode_mutex);
    state->release_session();
    if (state->draft_model) {
        llama_model_free(state->draft_model);
        state->draft_model = nullptr;
    }
    state->draft_model_path.clear();
    state->draft_label.clear();
    std::lock_guard<std::mutex> reg_lock(registry_mutex);
    last_draft_label.clear();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_notcherry_lfm3pocket_NativeBridge_modelSupportsAudioIn(
        JNIEnv *, jclass, jlong handle) {
    auto state = find_model(handle);
    if (!state || !state->multimodal) {
        return JNI_FALSE;
    }
    return mtmd_support_audio(state->multimodal) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_notcherry_lfm3pocket_NativeBridge_unloadModel(
        JNIEnv *, jclass, jlong handle) {
    std::shared_ptr<ModelHandle> state;
    {
        std::lock_guard<std::mutex> lock(registry_mutex);
        auto found = registry.find(handle);
        if (found == registry.end()) return;
        state = found->second;
        state->cancelled.store(true);
        registry.erase(found);
    }
    // In-flight decode retains its own reference; destruction follows its return.
}

extern "C" JNIEXPORT void JNICALL
Java_com_notcherry_lfm3pocket_NativeBridge_requestStop(JNIEnv *, jclass, jlong handle) {
    if (auto state = find_model(handle)) state->cancelled.store(true);
}

extern "C" JNIEXPORT void JNICALL
Java_com_notcherry_lfm3pocket_NativeBridge_resetModelStop(JNIEnv *, jclass, jlong handle) {
    if (auto state = find_model(handle)) state->cancelled.store(false);
}

extern "C" JNIEXPORT void JNICALL
Java_com_notcherry_lfm3pocket_NativeBridge_releaseSession(JNIEnv *, jclass, jlong handle) {
    if (auto state = find_model(handle)) {
        std::lock_guard<std::mutex> lock(state->decode_mutex);
        state->release_session();
        state->suffix_history.clear();
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_notcherry_lfm3pocket_NativeBridge_prewarmPrefixUtf8(
        JNIEnv * env, jclass, jlong handle, jbyteArray prefix,
        jint context_tokens, jint threads, jboolean prompt_lookup) {
    auto state = find_model(handle);
    if (!state || !state->model || !prefix) return JNI_FALSE;
    std::unique_lock<std::mutex> decode_lock(state->decode_mutex, std::try_to_lock);
    if (!decode_lock.owns_lock()) return JNI_FALSE;
    if (state->cancelled.load()) return JNI_FALSE;

    const jsize input_size = env->GetArrayLength(prefix);
    if (input_size <= 0) return JNI_FALSE;
    std::string input(static_cast<size_t>(input_size), '\0');
    env->GetByteArrayRegion(prefix, 0, input_size, reinterpret_cast<jbyte *>(input.data()));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return JNI_FALSE;
    }

    const llama_vocab * vocab = llama_model_get_vocab(state->model);
    if (!vocab) return JNI_FALSE;
    // Match run_generate_utf8 tokenization flags (add_special=false, parse_special=true) so
    // Turn 1's common_prefix_len hits 100% of the pre-warmed system prefix.
    int count = llama_tokenize(vocab, input.data(), static_cast<int32_t>(input.size()),
                               nullptr, 0, false, true);
    if (count < 0) count = -count;
    if (count < 16 || count + 64 >= context_tokens) return JNI_FALSE;

    std::vector<llama_token> tokens(static_cast<size_t>(count));
    int converted = llama_tokenize(vocab, input.data(), static_cast<int32_t>(input.size()),
                                   tokens.data(), count, false, true);
    if (converted < 16 || converted + 64 >= context_tokens) return JNI_FALSE;
    tokens.resize(static_cast<size_t>(converted));

    const int wanted_rs_seq = (prompt_lookup == JNI_TRUE)
            ? hanami::spec::NeuralDrafter::recommended_rs_seq(state->draft_model) : 0;
    std::string error;
    if (!ensure_text_session(state.get(), context_tokens, threads, wanted_rs_seq, error)) {
        return JNI_FALSE;
    }
    if (common_prefix_len(state->cached_tokens, tokens) == tokens.size()) {
        return JNI_TRUE; // Already warm.
    }
    if (!state->cached_tokens.empty()) {
        return JNI_FALSE; // Never overwrite an active conversation's KV cache.
    }

    llama_memory_t mem = llama_get_memory(state->ctx);
    if (mem) llama_memory_clear(mem, true);
    if (state->neural_drafter) state->neural_drafter->reset_kv();
    state->checkpoints.clear();

    const bool mrope = state->multimodal && mtmd_decode_use_mrope(state->multimodal);
    const bool feed_drafter = (prompt_lookup == JNI_TRUE && state->neural_drafter != nullptr);
    if (!eval_tokens(state.get(), tokens.data(), converted, 0, mrope, error,
                     nullptr, nullptr, nullptr, converted, feed_drafter)) {
        if (state->cancelled.load()) {
            // Aborted because a real user turn or unload arrived: clear partial KV while
            // keeping the allocated context & persistent threadpools warm for the turn.
            if (mem) llama_memory_clear(mem, true);
            if (state->neural_drafter) state->neural_drafter->reset_kv();
            state->cached_tokens.clear();
            state->checkpoints.clear();
        } else {
            state->release_session();
        }
        return JNI_FALSE;
    }

    save_partial_checkpoint(state.get(), tokens.size(), /*is_system_boundary=*/true);
    state->cached_tokens = std::move(tokens);
    return JNI_TRUE;
}

// Legacy process-wide methods retained for the original smoke-test API only.
// Production adapters exclusively call the model-scoped methods above.
extern "C" JNIEXPORT void JNICALL
Java_com_notcherry_lfm3pocket_NativeBridge_stop(JNIEnv *, jclass) {
    std::lock_guard<std::mutex> lock(registry_mutex);
    for (auto & item : registry) item.second->cancelled.store(true);
}

extern "C" JNIEXPORT void JNICALL
Java_com_notcherry_lfm3pocket_NativeBridge_resetStop(JNIEnv *, jclass) {
    std::lock_guard<std::mutex> lock(registry_mutex);
    for (auto & item : registry) item.second->cancelled.store(false);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_notcherry_lfm3pocket_NativeBridge_nativeBuildInfo(JNIEnv * env, jclass) {
    const auto & backend = hanami::backend::loaded_cpu_backend_info();
    std::string arch;
    if (backend.dynamic_loaded) {
        arch = "arm64-v8a cpu_backend=" + backend.variant_tag + " (" + backend.isa_label + ")";
    } else if (!backend.available) {
        arch = "cpu_backend=unavailable (dir=" + (backend.dir_prefix.empty() ? "none" : backend.dir_prefix) +
                "; err=" + (backend.last_error.empty() ? "unknown" : backend.last_error) + ")";
    } else {
        arch = backend.isa_label + " cpu_backend=" + backend.variant_tag;
    }
    const auto requested_gpu = static_cast<hanami::backend::GpuBackendMode>(
            last_model_requested_gpu_mode.load());
    const auto active_gpu = static_cast<hanami::backend::GpuBackendMode>(
            last_model_active_gpu_mode.load());
    const std::string gpu = " | " + hanami::backend::format_gpu_offload_status(
            hanami::backend::current_vulkan_info(),
            hanami::backend::current_opencl_info(),
            requested_gpu,
            active_gpu,
            last_model_gpu_fallback.load());
#ifdef HANAMI_GGML_CPU_KLEIDIAI
    constexpr bool kKleidiaiCompiled = true;
#else
    constexpr bool kKleidiaiCompiled = false;
#endif
#ifndef HANAMI_LLAMA_CPP_REV
#define HANAMI_LLAMA_CPP_REV "unknown"
#endif
    const std::string kleidiai = " | " + hanami::backend::format_kleidiai_status(backend, kKleidiaiCompiled) +
            " | " + hanami::backend::format_hw_sme_status(backend);
    const CpuClusterInfo & topo = cached_cpu_clusters();
    const std::string topo_str = " | topo=" + hanami::topo::format_topology_tag(topo);
    std::string draft_info;
    {
        std::lock_guard<std::mutex> reg_lock(registry_mutex);
        draft_info = last_draft_label.empty()
                ? "spec=adaptive-suffix"
                : ("spec=" + last_draft_label + "+suffix");
    }
    std::string info = "Hanami native | " + arch +
            " | -O3 | GGML_NATIVE=OFF | GGML_OPENMP=OFF" + kleidiai +
            " | flash_attn=auto | n_batch<=512 | threadpool=persistent+cpumask" + topo_str +
            " | KV reuse=on | " + draft_info + " | ngram-mod prompt lookup (llama.cpp " HANAMI_LLAMA_CPP_REV ")" + gpu;
    return make_string(env, info);
}

static std::string jstring_utf8_or_empty(JNIEnv * env, jstring value) {
    if (!value) return {};
    const char * raw = env->GetStringUTFChars(value, nullptr);
    if (!raw) return {};
    std::string out(raw);
    env->ReleaseStringUTFChars(value, raw);
    return out;
}

static jstring run_generate_utf8(
        JNIEnv * env, jlong handle, jbyteArray prompt, jobjectArray media_paths,
        jint max_tokens, jint context_tokens, jint threads, jboolean prompt_lookup,
        jint reasoning_budget, jboolean thinking_prefilled,
        const std::string & grammar_str, const std::string & grammar_trigger, jobject sink) {
    if (!handle) return make_string(env, "Model has not been loaded");
    if (!prompt || !sink) return make_string(env, "Missing prompt or callback");
    if (!hanami::is_valid_context_tokens(context_tokens) ||
        threads < 1 || threads > 8 || max_tokens < 1 || max_tokens > context_tokens)
        return make_string(env, "Invalid inference settings");
    auto state = find_model(handle);
    if (!state || !state->model) return make_string(env, "Model handle is retired or invalid");
    std::unique_lock<std::mutex> decode_lock(state->decode_mutex, std::try_to_lock);
    if (!decode_lock.owns_lock()) return make_string(env, "Model is already generating");
    // Do not clear cancelled here — ChatSession/ModelRuntime call resetStop first.
    // Clearing would drop a Stop that raced ahead of this entry.
    if (state->cancelled.load()) return nullptr;
    llama_model * model = state->model;
    bool mrope = state->multimodal && mtmd_decode_use_mrope(state->multimodal);
    const llama_vocab * vocab = llama_model_get_vocab(model);

    const jsize input_size = env->GetArrayLength(prompt);
    std::string input(static_cast<size_t>(input_size), '\0');
    if (input_size > 0) env->GetByteArrayRegion(prompt, 0, input_size,
            reinterpret_cast<jbyte *>(input.data()));
    if (env->ExceptionCheck()) return nullptr; // Propagate JNI allocation/access failures to Java.

    int count = llama_tokenize(vocab, input.data(), static_cast<int32_t>(input.size()),
                               nullptr, 0, false, true);
    if (count < 0) count = -count;
    if (count <= 0) return make_string(env, "Prompt tokenizer returned no tokens");
    if (count + 1 >= context_tokens) return make_string(env, "Prompt is too long for the selected context");

    std::vector<llama_token> tokens(count);
    int converted = llama_tokenize(vocab, input.data(), static_cast<int32_t>(input.size()),
                                    tokens.data(), count, false, true);
    if (converted < 0) return make_string(env, "Failed to tokenize prompt");
    tokens.resize(static_cast<size_t>(converted));

    jclass sink_class = env->GetObjectClass(sink);
    jmethodID callback = sink_class ? env->GetMethodID(sink_class, "onToken", "(Ljava/lang/String;)V") : nullptr;
    if (!callback && env->ExceptionCheck()) env->ExceptionClear();
    jmethodID progress_cb = sink_class ? env->GetMethodID(sink_class, "onProgress", "(Ljava/lang/String;II)V") : nullptr;
    if (!progress_cb && env->ExceptionCheck()) env->ExceptionClear();
    if (sink_class) env->DeleteLocalRef(sink_class);

    std::string error;
    std::string pending;
    bool prompt_ready = false;
    if (!callback) {
        error = "Cannot locate Java token callback";
    } else {
        report_progress(env, sink, progress_cb, "tokenize", converted, context_tokens);
    }

    const jsize media_count = media_paths ? env->GetArrayLength(media_paths) : 0;
    const bool has_media = media_count > 0;
    int position = 0;

    if (error.empty() && has_media) {
        // Media turns rebuild the graph; drop any text KV session afterwards.
        state->release_session();
        llama_context_params ctx_params{};
        state->ctx = init_context_with_cpu_fallback(
                state.get(), context_tokens, threads, 0, false, ctx_params);
        if (!state->ctx) {
            error = "Ran out of memory allocating the context. Close other apps or use a smaller model, then try again. Your chat is saved.";
        } else {
            model = state->model;
            vocab = llama_model_get_vocab(model);
            mrope = state->multimodal && mtmd_decode_use_mrope(state->multimodal);
            attach_persistent_threadpools(
                    state->ctx, ctx_params.n_threads, ctx_params.n_threads_batch,
                    state->threadpool, state->threadpool_batch);
            state->batch = llama_batch_ext_init(state->ctx);
            if (!state->batch) {
                state->release_session();
                error = "Cannot allocate inference batch";
            } else {
                state->ctx_tokens = context_tokens;
                state->threads = threads;
                state->media_dirty = true;
                report_progress(env, sink, progress_cb, "threads",
                        llama_n_threads(state->ctx), llama_n_threads_batch(state->ctx));
            }
        }
        if (error.empty()) {
            if (!state->multimodal) {
                error = "This model has no multimodal projector loaded";
            } else {
                std::vector<mtmd_helper_bitmap_wrapper> wrappers;
                std::vector<const mtmd_bitmap *> bitmaps;
                wrappers.reserve(static_cast<size_t>(media_count));
                bitmaps.reserve(static_cast<size_t>(media_count));
                for (jsize i = 0; i < media_count && error.empty() && !state->cancelled.load(); ++i) {
                    auto path = static_cast<jstring>(env->GetObjectArrayElement(media_paths, i));
                    if (!path) {
                        error = "A selected media path is missing";
                        break;
                    }
                    const char * raw_media = env->GetStringUTFChars(path, nullptr);
                    if (!raw_media) {
                        env->DeleteLocalRef(path);
                        error = "Could not read a selected media path";
                        break;
                    }
                    mtmd_helper_bitmap_wrapper wrapper = mtmd_helper_bitmap_init_from_file(
                            state->multimodal, raw_media, false, mtmd_helper_init_opt_default());
                    env->ReleaseStringUTFChars(path, raw_media);
                    env->DeleteLocalRef(path);
                    if (!wrapper.bitmap) {
                        if (wrapper.video_ctx) mtmd_helper_video_free(wrapper.video_ctx);
                        error = "Could not read the selected image or audio file";
                        break;
                    }
                    wrappers.push_back(wrapper);
                    bitmaps.push_back(wrapper.bitmap);
                }
                if (error.empty() && !state->cancelled.load()) {
                    mtmd_input_chunks * chunks = mtmd_input_chunks_init();
                    mtmd_input_text text = { input.data(), input.size(), false, true };
                    if (!chunks || mtmd_tokenize(state->multimodal, chunks, &text,
                                                  bitmaps.data(), bitmaps.size()) != 0) {
                        error = "Could not prepare the selected media for LFM3";
                    } else if (!state->cancelled.load()) {
                        report_progress(env, sink, progress_cb, "projector", 0, static_cast<int>(media_count));
                        llama_pos next_position = 0;
                        if (mtmd_helper_eval_chunks(state->multimodal, state->ctx, chunks, 0, 0,
                                                    choose_batch_size(context_tokens), true,
                                                    &next_position) != 0) {
                            error = "Model failed while evaluating the selected media";
                        } else {
                            position = static_cast<int>(next_position);
                            report_progress(env, sink, progress_cb, "projector_done", position, context_tokens);
                            if (position + 1 >= context_tokens) {
                                error = "Selected media is too large for the selected phone context";
                            }
                        }
                    }
                    if (chunks) mtmd_input_chunks_free(chunks);
                }
                for (auto & wrapper : wrappers) {
                    if (wrapper.bitmap) mtmd_bitmap_free(wrapper.bitmap);
                    if (wrapper.video_ctx) mtmd_helper_video_free(wrapper.video_ctx);
                }
            }
        }
        // Do not reuse media KV for later text turns.
        state->cached_tokens.clear();
        prompt_ready = error.empty() && state->ctx != nullptr;
    }

    const bool has_lazy_grammar = !grammar_str.empty() && !grammar_trigger.empty();
    const std::string literal_trigger = has_lazy_grammar
            ? extract_literal_trigger(grammar_trigger) : std::string();
    const bool deferred_literal_grammar = has_lazy_grammar && !literal_trigger.empty();
    const bool ngram_grammar_ok = !has_lazy_grammar || deferred_literal_grammar;
    const int wanted_rs_seq = (prompt_lookup && ngram_grammar_ok)
            ? hanami::spec::NeuralDrafter::recommended_rs_seq(state->draft_model) : 0;

    const bool turn_may_speculate = prompt_lookup && ngram_grammar_ok && !has_media;
    bool neural_desynced = false;
    size_t dbg_kv_shared_raw = 0;
    int dbg_kv_reuse = 0;
    const auto dbg_prefill_start = std::chrono::steady_clock::now();
    double dbg_prefill_ms = 0.0;
    double dbg_decode_ms = 0.0;
    std::string dbg_spec_fb_err;

    auto eval_with_sys_checkpoint = [&](const std::vector<llama_token> & seq, size_t start_pos,
                                        bool feed_drafter, bool save_turn_ckpt,
                                        bool preserve_tail_rollback = false) -> bool {
        const int seq_len = static_cast<int>(seq.size());
        const bool is_hybrid_or_recr = state->model &&
                (llama_model_is_hybrid(state->model) || llama_model_is_recurrent(state->model));
        struct SplitPoint { size_t pos; bool is_sys; };
        std::vector<SplitPoint> splits;
        if (start_pos == 0 && is_hybrid_or_recr && state->checkpoints.empty() && vocab) {
            const size_t sys_end = find_system_prompt_boundary(vocab, input, seq);
            if (sys_end >= 32 && sys_end < seq.size()) {
                splits.push_back({ sys_end, true });
            }
        }
        size_t ledger_start = 0;
        if (is_hybrid_or_recr && save_turn_ckpt && vocab) {
            ledger_start = find_ledger_boundary(vocab, input, seq);
            if (ledger_start > start_pos && ledger_start < seq.size()) {
                splits.push_back({ ledger_start, false });
            } else {
                ledger_start = 0;
            }
        }
        std::sort(splits.begin(), splits.end(),
                  [](const SplitPoint & a, const SplitPoint & b) { return a.pos < b.pos; });
        size_t cursor = start_pos;
        for (const auto & sp : splits) {
            if (sp.pos <= cursor || sp.pos >= seq.size()) continue;
            if (!eval_tokens(state.get(), seq.data() + cursor,
                             static_cast<int>(sp.pos - cursor),
                             static_cast<int>(cursor), mrope, error,
                             env, sink, progress_cb, seq_len, feed_drafter,
                             /*preserve_tail_rollback=*/false)) {
                return false;
            }
            save_partial_checkpoint(state.get(), sp.pos, sp.is_sys, env, sink, progress_cb);
            cursor = sp.pos;
        }
        if (!eval_tokens(state.get(), seq.data() + cursor,
                         seq_len - static_cast<int>(cursor),
                         static_cast<int>(cursor), mrope, error,
                         env, sink, progress_cb, seq_len, feed_drafter,
                         preserve_tail_rollback)) {
            return false;
        }
        if (save_turn_ckpt && ledger_start == 0) {
            save_partial_checkpoint(state.get(), seq.size(), false, env, sink, progress_cb);
        }
        return true;
    };

    if (error.empty() && !has_media) {
        if (!ensure_text_session(state.get(), context_tokens, threads, wanted_rs_seq, error)) {
            // error set
        } else {
            model = state->model;
            vocab = llama_model_get_vocab(model);
            mrope = state->multimodal && mtmd_decode_use_mrope(state->multimodal);
            report_progress(env, sink, progress_cb, "threads",
                    llama_n_threads(state->ctx), llama_n_threads_batch(state->ctx));
            const bool is_hybrid_or_recr =
                    llama_model_is_hybrid(model) || llama_model_is_recurrent(model);
            const bool track_per_turn_checkpoints = is_hybrid_or_recr;
            if (!turn_may_speculate && state->neural_drafter) {
                // Non-speculative turns (reasoning budget, non-literal grammar, or lookup OFF)
                // skip draft feature injection completely; reset draft KV so a later speculative
                // turn starts clean without stale hidden states.
                state->neural_drafter->reset_kv();
            }
            auto eval_with_checkpoints = [&](size_t start_pos) -> bool {
                return eval_with_sys_checkpoint(
                        tokens, start_pos, turn_may_speculate && !neural_desynced,
                        track_per_turn_checkpoints,
                        turn_may_speculate && is_hybrid_or_recr);
            };

            size_t shared = common_prefix_len(state->cached_tokens, tokens);
            dbg_kv_shared_raw = shared;
            report_progress(env, sink, progress_cb, "kv_shared_raw",
                            static_cast<int>(shared), converted);
            if (shared == 0 && !state->cached_tokens.empty()) {
                // Fresh prompt with no shared prefix (conversation switch or reset): clear prior
                // conversation suffix tokens so unrelated turns cannot pollute tier statistics.
                state->suffix_history.clear();
            }
            // Need at least one token re-eval to refresh logits (or two tokens on hybrid
            // speculative turns so eval_tokens leaves cell.rs_max >= 1 for tail rollback).
            if (turn_may_speculate && is_hybrid_or_recr) {
                if (shared == tokens.size() && shared >= 2) {
                    shared -= 2;
                } else if (shared == tokens.size() && shared > 0) {
                    shared -= 1;
                } else if (shared + 1 == tokens.size() && shared >= 1) {
                    shared -= 1;
                }
            } else if (shared == tokens.size() && shared > 0) {
                shared -= 1;
            }
            if (shared < state->cached_tokens.size()) {
                // Hybrid LFM memory may reject partial seq_rm — trim_cached_prefix restores
                // the deepest partial-state checkpoint <= shared before falling back to 0.
                shared = trim_cached_prefix(state.get(), shared);
            } else {
                const size_t kv = hanami::kv_token_count(state->ctx, 0);
                if (kv > shared) {
                    shared = trim_cached_prefix(state.get(), shared);
                } else if (kv < shared) {
                    llama_memory_t mem = llama_get_memory(state->ctx);
                    if (mem) llama_memory_clear(mem, true);
                    if (state->neural_drafter) state->neural_drafter->reset_kv();
                    state->cached_tokens.clear();
                    state->checkpoints.clear();
                    shared = 0;
                }
            }
            if (turn_may_speculate && state->neural_drafter
                    && state->neural_drafter->is_dflash_family()
                    && state->neural_drafter->synced_kv_pos() < static_cast<llama_pos>(shared)) {
                if (shared < 256) {
                    llama_memory_t mem = llama_get_memory(state->ctx);
                    if (mem) llama_memory_clear(mem, true);
                    state->neural_drafter->reset_kv();
                    state->cached_tokens.clear();
                    state->checkpoints.clear();
                    shared = 0;
                } else {
                    neural_desynced = true;
                    report_progress(env, sink, progress_cb, "spec_draft_desync",
                            static_cast<int>(state->neural_drafter->synced_kv_pos()),
                            static_cast<int>(shared));
                }
            }
            position = static_cast<int>(shared);
            dbg_kv_reuse = position;
            report_progress(env, sink, progress_cb, "kv_reuse", position, converted);
            if (position < converted) {
                if (!eval_with_checkpoints(shared)) {
                    // Cancel or decode error: drop partial session so the next turn
                    // cannot reuse a half-evaluated prompt (blocking review #1).
                    state->release_session();
                    // If partial prefix reuse failed on a hybrid KV/recurrent session (e.g. after
                    // clear or compact), retry cleanly from position 0 on a fresh context.
                    if (shared > 0 && !state->cancelled.load()) {
                        error.clear();
                        if (ensure_text_session(state.get(), context_tokens, threads, wanted_rs_seq, error)) {
                            model = state->model;
                            vocab = llama_model_get_vocab(model);
                            mrope = state->multimodal && mtmd_decode_use_mrope(state->multimodal);
                            neural_desynced = false;
                            report_progress(env, sink, progress_cb, "kv_reuse", 0, converted);
                            if (!eval_with_checkpoints(0)) {
                                state->release_session();
                            } else {
                                position = converted;
                                prompt_ready = true;
                            }
                        }
                    }
                } else {
                    position = converted;
                    prompt_ready = true;
                }
            } else {
                prompt_ready = state->ctx != nullptr;
            }
        }
    }

    std::vector<llama_token> generated;
    bool use_ngram = turn_may_speculate && prompt_ready && state->ctx && error.empty();
    if (use_ngram) {
        const size_t target = static_cast<size_t>(converted);
        const size_t kv = hanami::kv_token_count(state->ctx, 0);
        if (kv != target) {
            llama_memory_t mem = llama_get_memory(state->ctx);
            if (mem) llama_memory_clear(mem, true);
            if (state->neural_drafter) state->neural_drafter->reset_kv();
            state->cached_tokens.clear();
            state->checkpoints.clear();
            neural_desynced = false;
            report_progress(env, sink, progress_cb, "kv_reuse", 0, converted);
            const bool rec_is_hybrid = state->model &&
                    (llama_model_is_hybrid(state->model) || llama_model_is_recurrent(state->model));
            if (!eval_with_sys_checkpoint(tokens, 0, /*feed_drafter=*/true, /*save_turn_ckpt=*/false,
                                          /*preserve_tail_rollback=*/rec_is_hybrid)) {
                state->release_session();
                prompt_ready = false;
                use_ngram = false;
            } else if (rec_is_hybrid) {
                save_partial_checkpoint(state.get(), tokens.size(), false, env, sink, progress_cb);
            }
        }
    }
    dbg_prefill_ms = std::chrono::duration<double, std::milli>(
            std::chrono::steady_clock::now() - dbg_prefill_start).count();
    const auto dbg_decode_start = std::chrono::steady_clock::now();
    if (error.empty() && prompt_ready && state->ctx && !state->cancelled.load()) {
        if (prompt_lookup && !use_ngram) {
            const int skip_reason = has_media ? 1 : (!ngram_grammar_ok ? 2 : 0);
            if (skip_reason > 0) {
                report_progress(env, sink, progress_cb, "spec_skip", skip_reason, 0);
            }
        }
        report_progress(env, sink, progress_cb, "decode", 0, max_tokens);
    }
    bool ngram_fallback_sequential = false;
    bool ngram_hit_tool_trigger = false;
    bool ngram_hit_think_trigger = false;
    bool ngram_handoff_needs_reprefill = false;
    const int pre_spec_room = std::min(
            static_cast<int>(max_tokens),
            std::max(0, context_tokens - position));
    const int pre_spec_think_budget =
            hanami::effective_reasoning_budget(reasoning_budget, pre_spec_room);
    hanami::ThinkBlockTracker turn_think_tracker(
            pre_spec_think_budget, thinking_prefilled == JNI_TRUE);
    if (use_ngram) {
        if (!state->suffix_drafter) {
            state->suffix_drafter = std::make_unique<hanami::spec::AdaptiveSuffixDrafter>();
        }
        hanami::spec::NeuralDrafter * active_neural_drafter =
                neural_desynced ? nullptr : state->neural_drafter.get();
        ScopedVerifyThreadpool verify_tp_guard(
                state->ctx, state->threadpool, state->threadpool_batch, active_neural_drafter);
        std::vector<llama_token> prompt_in_kv = tokens;
        hanami::TokenDelivery delivery;
        delivery.env = env;
        delivery.sink = sink;
        delivery.on_token = callback;
        delivery.pending = &pending;
        delivery.error = &error;
        hanami::SpecDecodeStats stats;
        std::vector<llama_token> session_tokens;
        const std::string stop_trigger = deferred_literal_grammar ? literal_trigger : std::string();
        if (!hanami::generate_ngram_mod(state->ctx, vocab, mrope, prompt_in_kv, max_tokens,
                context_tokens, &state->cancelled, &delivery, generated, &session_tokens, &stats,
                error, stop_trigger, &ngram_hit_tool_trigger, &ngram_handoff_needs_reprefill,
                &state->suffix_history, active_neural_drafter, state->suffix_drafter.get(),
                /*hit_think_trigger=*/nullptr, &turn_think_tracker)) {
            if (state->cancelled.load()) {
                error.clear();
            } else if (error == "Cannot trim KV tail before prompt lookup" ||
                       error == "Cannot trim last prompt token for prompt lookup (hybrid memory)" ||
                       error == "Cannot trim KV tail during prompt lookup (hybrid memory)") {
                // Hybrid memory cannot support ngram-mod tail trimming; fall back to sequential decode.
                dbg_spec_fb_err = error;
                error.clear();
                ngram_fallback_sequential = true;
                use_ngram = false;
                report_progress(env, sink, progress_cb, "spec_fallback", 0, 0);
            }
        } else {
            if (error.empty()) {
                report_progress(env, sink, progress_cb, "spec_ngram", stats.n_accept, stats.n_drafted);
                if (!session_tokens.empty()) {
                    state->cached_tokens = std::move(session_tokens);
                }
            }
        }
    }
    const bool ngram_handoff = ngram_hit_tool_trigger || ngram_hit_think_trigger || ngram_handoff_needs_reprefill;
    if (ngram_handoff && ngram_handoff_needs_reprefill && error.empty()
        && state->ctx && !state->cancelled.load()) {
        std::vector<llama_token> full = tokens;
        full.insert(full.end(), generated.begin(), generated.end());
        report_progress(env, sink, progress_cb, "spec_handoff_reprefill",
                        static_cast<int>(generated.size()), static_cast<int>(full.size()));
        llama_memory_t mem = llama_get_memory(state->ctx);
        if (mem) llama_memory_clear(mem, true);
        if (state->neural_drafter) state->neural_drafter->reset_kv();
        state->cached_tokens.clear();
        state->checkpoints.clear();
        if (static_cast<int>(full.size()) <= context_tokens) {
            if (!eval_with_sys_checkpoint(full, 0, /*feed_drafter=*/false, /*save_turn_ckpt=*/false)) {
                state->release_session();
                prompt_ready = false;
            } else {
                if (state->model && (llama_model_is_hybrid(state->model) || llama_model_is_recurrent(state->model))) {
                    save_partial_checkpoint(state.get(), full.size(), false, env, sink, progress_cb);
                }
                state->cached_tokens = std::move(full);
            }
        } else {
            // Reached context cap at trigger boundary; nothing more to decode sequentially.
            ngram_hit_tool_trigger = false;
            ngram_hit_think_trigger = false;
            ngram_handoff_needs_reprefill = false;
        }
    }
    if ((!use_ngram || ngram_fallback_sequential || ngram_hit_tool_trigger
         || ngram_hit_think_trigger || ngram_handoff_needs_reprefill)
        && error.empty() && prompt_ready && state->ctx && !state->cancelled.load()) {
        if (state->neural_drafter) {
            // Sequential-only decode (grammar handoff, or fallback) never calls
            // draft(); reset draft KV once instead of paying per-token draft injection overhead.
            state->neural_drafter->reset_kv();
        }
        bool grammar_active = (has_lazy_grammar && !deferred_literal_grammar) || ngram_hit_tool_trigger;
        bool grammar_triggered = ngram_hit_tool_trigger;
        std::string trigger_tail;
        const int remaining_gen_room = std::min(
                static_cast<int>(max_tokens) - static_cast<int>(generated.size()),
                std::max(0, context_tokens - (position + static_cast<int>(generated.size()))));
        int active_think_budget =
                hanami::effective_reasoning_budget(reasoning_budget, remaining_gen_room);
        const bool seq_initially_in_think =
                ngram_hit_think_trigger
                || turn_think_tracker.in_think()
                || (ngram_fallback_sequential
                    && thinking_prefilled == JNI_TRUE
                    && generated.empty());
        if (active_think_budget > 0 && turn_think_tracker.in_think() && turn_think_tracker.think_tokens() > 0) {
            active_think_budget = std::max(1, active_think_budget - turn_think_tracker.think_tokens());
        }
        hanami::ThinkBlockTracker think_tracker(active_think_budget, seq_initially_in_think);
        llama_sampler * sampler = grammar_active
                ? hanami::make_chat_sampler_with_lazy_grammar(
                        vocab, grammar_str.c_str(), "root", grammar_trigger.c_str())
                : hanami::make_chat_sampler(vocab);
        if (ngram_hit_tool_trigger && sampler) {
            try {
                const size_t replay_start = generated.size() > 64 ? generated.size() - 64 : 0;
                for (size_t k = replay_start; k < generated.size(); ++k) {
                    llama_sampler_accept(sampler, generated[k]);
                }
            } catch (...) {
                report_progress(env, sink, progress_cb, "spec_handoff_fail",
                                static_cast<int>(generated.size()), 0);
                llama_sampler_free(sampler);
                grammar_active = false;
                grammar_triggered = false;
                sampler = hanami::make_chat_sampler(vocab);
            }
        }

        while (sampler && !state->cancelled.load() &&
               static_cast<int>(generated.size()) < max_tokens &&
               position + static_cast<int>(generated.size()) < context_tokens) {
            llama_token next = LLAMA_TOKEN_NULL;
            try {
                next = llama_sampler_sample(sampler, state->ctx, -1);
            } catch (...) {
                if (grammar_active) {
                    llama_sampler_free(sampler);
                    grammar_active = false;
                    sampler = hanami::make_chat_sampler(vocab);
                    if (!sampler) { error = "Failed to initialize fallback sampler"; break; }
                    next = llama_sampler_sample(sampler, state->ctx, -1);
                } else {
                    error = "Sampler failed during generation";
                    break;
                }
            }
            if (llama_vocab_is_eog(vocab, next)) break;
            try {
                llama_sampler_accept(sampler, next);
            } catch (...) {
                if (grammar_active) {
                    llama_sampler_free(sampler);
                    grammar_active = false;
                    sampler = hanami::make_chat_sampler(vocab);
                    if (sampler) llama_sampler_accept(sampler, next);
                } else {
                    error = "Sampler accept failed during generation";
                    break;
                }
            }

            char piece[512];
            const int n = llama_token_to_piece(vocab, next, piece, sizeof(piece), 0, true);
            if (n < 0) { error = "Token decoding failed"; break; }
            if (deferred_literal_grammar && !grammar_triggered && n > 0) {
                trigger_tail.append(piece, static_cast<size_t>(n));
                if (trigger_tail.find(literal_trigger) != std::string::npos) {
                    grammar_triggered = true;
                    llama_sampler * constrained = hanami::make_chat_sampler_with_lazy_grammar(
                            vocab, grammar_str.c_str(), "root", grammar_trigger.c_str());
                    if (constrained) {
                        try {
                            const size_t replay_start =
                                    generated.size() > 63 ? generated.size() - 63 : 0;
                            for (size_t k = replay_start; k < generated.size(); ++k) {
                                llama_sampler_accept(constrained, generated[k]);
                            }
                            llama_sampler_accept(constrained, next);
                            llama_sampler_free(sampler);
                            sampler = constrained;
                            grammar_active = true;
                        } catch (...) {
                            llama_sampler_free(constrained);
                        }
                    }
                    trigger_tail.clear();
                } else if (trigger_tail.size() > literal_trigger.size() * 2) {
                    trigger_tail.erase(0, trigger_tail.size() - literal_trigger.size());
                }
            }
            pending.append(piece, static_cast<size_t>(n));
            deliver(env, sink, callback, decode_utf8_prefix(pending));
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                error = "Java callback failed";
                break;
            }

            if (position + static_cast<int>(generated.size()) + 1 >= context_tokens) {
                break;
            }
            const int next_pos = position + static_cast<int>(generated.size());
            setup_batch(state->batch, &next, 1, next_pos, mrope);
            if (llama_process(state->ctx, LLAMA_PROCESS_TYPE_DECODE, state->batch) != 0) {
                error = "Model failed while decoding response";
                break;
            }
            generated.push_back(next);
            if (active_think_budget > 0 && n > 0) {
                think_tracker.observe(std::string_view(piece, static_cast<size_t>(n)));
                if (think_tracker.should_force_close()) {
                    static constexpr const char kCloseThink[] = "</think>\n";
                    int close_count = llama_tokenize(
                            vocab, kCloseThink, static_cast<int32_t>(sizeof(kCloseThink) - 1),
                            nullptr, 0, false, true);
                    if (close_count < 0) close_count = -close_count;
                    if (close_count > 0 &&
                        position + static_cast<int>(generated.size()) + close_count < context_tokens &&
                        static_cast<int>(generated.size()) + close_count < max_tokens) {
                        std::vector<llama_token> close_tokens(static_cast<size_t>(close_count));
                        int converted_close = llama_tokenize(
                                vocab, kCloseThink, static_cast<int32_t>(sizeof(kCloseThink) - 1),
                                close_tokens.data(), close_count, false, true);
                        if (converted_close > 0) {
                            close_tokens.resize(static_cast<size_t>(converted_close));
                            bool closed_ok = true;
                            for (llama_token ct : close_tokens) {
                                try {
                                    llama_sampler_accept(sampler, ct);
                                } catch (...) {}
                                const int ct_pos = position + static_cast<int>(generated.size());
                                setup_batch(state->batch, &ct, 1, ct_pos, mrope);
                                if (llama_process(state->ctx, LLAMA_PROCESS_TYPE_DECODE, state->batch) != 0) {
                                    error = "Model failed while closing reasoning block";
                                    closed_ok = false;
                                    break;
                                }
                                generated.push_back(ct);
                            }
                            if (!closed_ok) break;
                            pending.append(kCloseThink, sizeof(kCloseThink) - 1);
                            deliver(env, sink, callback, decode_utf8_prefix(pending));
                            if (env->ExceptionCheck()) {
                                env->ExceptionClear();
                                error = "Java callback failed";
                                break;
                            }
                        }
                    }
                    think_tracker.mark_forced_closed();
                }
            }
            if (static_cast<int>(generated.size()) >= max_tokens) break;
            if (hanami::has_verbatim_token_loop(generated)) break;
        }
        if (sampler) llama_sampler_free(sampler);
    }
    dbg_decode_ms = std::chrono::duration<double, std::milli>(
            std::chrono::steady_clock::now() - dbg_decode_start).count();
    if (!pending.empty() && error.empty() && !state->cancelled.load())
        deliver(env, sink, callback, u"\uFFFD");

    if (state->cancelled.load() || !error.empty()) {
        // Cancel / error mid-turn leaves memory inconsistent with any cache claim.
        state->release_session();
    } else if (!has_media && state->ctx && !state->media_dirty && use_ngram
               && !ngram_fallback_sequential && !ngram_hit_tool_trigger
               && !ngram_hit_think_trigger && !ngram_handoff_needs_reprefill) {
        // cached_tokens already set from verified KV session list in the ngram-mod path.
        if (state->model && (llama_model_is_hybrid(state->model) || llama_model_is_recurrent(state->model))
                && state->cached_tokens.size() > tokens.size()
                && hanami::kv_token_count(state->ctx, 0) == state->cached_tokens.size()) {
            save_partial_checkpoint(state.get(), state->cached_tokens.size(), false, env, sink, progress_cb);
        }
    } else if (!has_media && state->ctx && !state->media_dirty) {
        state->cached_tokens = tokens;
        state->cached_tokens.insert(state->cached_tokens.end(), generated.begin(), generated.end());
        if (state->model && (llama_model_is_hybrid(state->model) || llama_model_is_recurrent(state->model))
                && state->cached_tokens.size() > tokens.size()
                && hanami::kv_token_count(state->ctx, 0) == state->cached_tokens.size()) {
            save_partial_checkpoint(state.get(), state->cached_tokens.size(), false, env, sink, progress_cb);
        }
    } else {
        state->release_session();
    }
#if defined(__ANDROID__)
    {
        const char * draft_lbl = state->neural_drafter
                ? state->neural_drafter->label().c_str()
                : (state->draft_label.empty() ? "none" : state->draft_label.c_str());
        __android_log_print(ANDROID_LOG_DEBUG, "HanamiKV",
                "kv_shared_raw=%zu kv_reuse=%d converted=%d gen=%zu prefill_ms=%.1f decode_ms=%.1f "
                "draft=%s use_ngram=%d seq_fb=%d neural_desynced=%d ckpt_count=%zu reasoning_budget=%d fb_err=%s",
                dbg_kv_shared_raw, dbg_kv_reuse, converted, generated.size(),
                dbg_prefill_ms, dbg_decode_ms, draft_lbl,
                use_ngram ? 1 : 0,
                ngram_fallback_sequential ? 1 : 0,
                neural_desynced ? 1 : 0,
                state->checkpoints.size(),
                static_cast<int>(reasoning_budget),
                dbg_spec_fb_err.empty() ? "none" : dbg_spec_fb_err.c_str());
    }
#endif

    // Retain cross-turn generated tokens in Adaptive Suffix session memory (bounded to 8,192 tokens)
    // so multi-turn follow-ups and edits hit immediately even after KV compaction.
    if (error.empty() && !state->cancelled.load() && !generated.empty()) {
        constexpr size_t kMaxSuffixHistoryTokens = 8192;
        if (!state->suffix_history.empty()) {
            state->suffix_history.push_back(hanami::spec::AdaptiveSuffixDrafter::kBoundarySentinel);
        }
        state->suffix_history.insert(state->suffix_history.end(), generated.begin(), generated.end());
        if (state->suffix_history.size() > kMaxSuffixHistoryTokens) {
            const size_t excess = state->suffix_history.size() - kMaxSuffixHistoryTokens;
            state->suffix_history.erase(
                    state->suffix_history.begin(),
                    state->suffix_history.begin() + static_cast<std::ptrdiff_t>(excess));
        }
    }

    return error.empty() || state->cancelled.load() ? nullptr : make_string(env, error);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_notcherry_lfm3pocket_NativeBridge_generateUtf8(
        JNIEnv * env, jclass, jlong handle, jbyteArray prompt, jobjectArray media_paths,
        jint max_tokens, jint context_tokens, jint threads, jboolean prompt_lookup,
        jint reasoning_budget, jboolean thinking_prefilled, jobject sink) {
    // Graceful OOM: a C++ allocation failure must surface as an error
    // string, never abort the process across the JNI boundary.
    try {
        return run_generate_utf8(env, handle, prompt, media_paths, max_tokens, context_tokens,
                threads, prompt_lookup, reasoning_budget, thinking_prefilled, {}, {}, sink);
    } catch (const std::bad_alloc &) {
        return make_string(env, "Ran out of memory while generating. Close other apps or use a "
                                "smaller model, then try again. Your chat is saved.");
    } catch (...) {
        return make_string(env, "Generation failed unexpectedly. Your chat is saved; try again.");
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_notcherry_lfm3pocket_NativeBridge_generateWithGrammarUtf8(
        JNIEnv * env, jclass, jlong handle, jbyteArray prompt, jobjectArray media_paths,
        jint max_tokens, jint context_tokens, jint threads, jboolean prompt_lookup,
        jint reasoning_budget, jboolean thinking_prefilled,
        jstring grammar, jstring grammar_trigger, jobject sink) {
    try {
        std::string grammar_str = jstring_utf8_or_empty(env, grammar);
        std::string trigger_str = jstring_utf8_or_empty(env, grammar_trigger);
        return run_generate_utf8(env, handle, prompt, media_paths, max_tokens, context_tokens,
                threads, prompt_lookup, reasoning_budget, thinking_prefilled, grammar_str, trigger_str, sink);
    } catch (const std::bad_alloc &) {
        return make_string(env, "Ran out of memory while generating. Close other apps or use a "
                                "smaller model, then try again. Your chat is saved.");
    } catch (...) {
        return make_string(env, "Generation failed unexpectedly. Your chat is saved; try again.");
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_notcherry_lfm3pocket_NativeBridge_runBenchmarkUtf8(
        JNIEnv * env, jclass, jlong handle, jint pp_tokens, jint tg_tokens,
        jint context_tokens, jint threads) {
    if (!handle) return make_string(env, "Model has not been loaded");
    if (!hanami::is_valid_context_tokens(context_tokens) ||
        threads < 1 || threads > 8 || pp_tokens < 16 || pp_tokens > 2048 ||
        tg_tokens < 8 || tg_tokens > 512 || pp_tokens + tg_tokens + 8 >= context_tokens)
        return make_string(env, "Invalid benchmark limits");
    auto state = find_model(handle);
    if (!state || !state->model) return make_string(env, "Model handle is retired or invalid");
    std::unique_lock<std::mutex> decode_lock(state->decode_mutex, std::try_to_lock);
    if (!decode_lock.owns_lock()) return make_string(env, "Model is already generating");
    if (state->cancelled.load()) return make_string(env, "Benchmark cancelled");
    // Free the chat session first so peak RAM is one context, not two.
    state->release_session();

    struct ScopedBenchCtx {
        llama_context * ctx = nullptr;
        llama_batch_ext * batch = nullptr;
        ggml_threadpool_t tp = nullptr;
        ggml_threadpool_t tp_batch = nullptr;
        std::unique_ptr<hanami::spec::NeuralDrafter> drafter;
        void reset() {
            drafter.reset();
            if (batch) { llama_batch_ext_free(batch); batch = nullptr; }
            detach_and_free_threadpools(ctx, tp, tp_batch);
            if (ctx) { llama_free(ctx); ctx = nullptr; }
        }
        ~ScopedBenchCtx() { reset(); }
    };

    ScopedBenchCtx bench;
    llama_context_params ctx_params{};
    bench.ctx = init_context_with_cpu_fallback(
            state.get(), context_tokens, threads, 0, false, ctx_params);
    if (!bench.ctx) return make_string(env, "Unable to allocate benchmark context; insufficient RAM?");
    attach_persistent_threadpools(
            bench.ctx, ctx_params.n_threads, ctx_params.n_threads_batch, bench.tp, bench.tp_batch);
    bench.batch = llama_batch_ext_init(bench.ctx);
    if (!bench.batch) {
        return make_string(env, "Cannot allocate benchmark batch");
    }

    const llama_vocab * vocab = llama_model_get_vocab(state->model);
    const llama_token bos = llama_vocab_bos(vocab);
    const llama_token pad_tok = bos != LLAMA_TOKEN_NULL ? bos : static_cast<llama_token>(1);

    // Build a realistic ChatML prompt of exact length pp_tokens so both sequential decode and
    // lossless speculative decoding (Adaptive Suffix + optional DSpark/DFlash) measure real
    // token distributions rather than degenerate BOS-only loops. Fall back to BOS padding on
    // tiny synthetic test vocabs.
    std::vector<llama_token> tokens;
    {
        static constexpr const char kBenchPromptHeader[] =
                "<|im_start|>system\nYou are a concise, thorough mobile systems engineer.<|im_end|>\n"
                "<|im_start|>user\nReference architecture notes:\n";
        static constexpr const char kBenchPromptBody[] =
                "- On ARM64 Android devices, persistent pinned big-core threadpools eliminate wake jitter "
                "and keep Q4_K_M matrix-vector kernels inside L2/L3 cache.\n"
                "- KleidiAI NEON i8mm and dotprod microkernels accelerate prefill and speculative draft "
                "verification batches while preserving exact lossless target-model sampling.\n"
                "- Adaptive multi-tier suffix matching drafts repeated identifiers, markdown, and structured "
                "text at zero extra RAM, and stacks cleanly with DSpark neural block-diffusion sidecars.\n";
        static constexpr const char kBenchPromptFooter[] =
                "\nTask: Write a detailed, thorough technical walkthrough with numbered sections explaining "
                "each architecture note above, including threadpool pinning, KleidiAI i8mm, and lossless "
                "speculative verification.<|im_end|>\n<|im_start|>assistant\n";

        auto tokenize_piece = [&](const char * text, std::vector<llama_token> & out) -> bool {
            const int32_t len = static_cast<int32_t>(std::strlen(text));
            int n = llama_tokenize(vocab, text, len, nullptr, 0, false, true);
            if (n < 0) n = -n;
            if (n <= 0) return false;
            out.resize(static_cast<size_t>(n));
            int got = llama_tokenize(vocab, text, len, out.data(), n, false, true);
            if (got <= 0) { out.clear(); return false; }
            out.resize(static_cast<size_t>(got));
            return true;
        };

        std::vector<llama_token> hdr_toks, body_toks, ftr_toks;
        if (tokenize_piece(kBenchPromptHeader, hdr_toks) &&
            tokenize_piece(kBenchPromptBody, body_toks) &&
            tokenize_piece(kBenchPromptFooter, ftr_toks) &&
            hdr_toks.size() + ftr_toks.size() + 4 <= static_cast<size_t>(pp_tokens)) {
            tokens.reserve(static_cast<size_t>(pp_tokens));
            if (bos != LLAMA_TOKEN_NULL) {
                tokens.push_back(bos);
            }
            tokens.insert(tokens.end(), hdr_toks.begin(), hdr_toks.end());
            const size_t target_before_footer =
                    static_cast<size_t>(pp_tokens) - ftr_toks.size();
            while (tokens.size() < target_before_footer) {
                const size_t need = target_before_footer - tokens.size();
                const size_t take = std::min(need, body_toks.size());
                tokens.insert(tokens.end(), body_toks.begin(),
                              body_toks.begin() + static_cast<std::ptrdiff_t>(take));
            }
            tokens.insert(tokens.end(), ftr_toks.begin(), ftr_toks.end());
            if (tokens.size() > static_cast<size_t>(pp_tokens)) {
                tokens.resize(static_cast<size_t>(pp_tokens));
            }
        }
        if (tokens.size() != static_cast<size_t>(pp_tokens)) {
            tokens.assign(static_cast<size_t>(pp_tokens), pad_tok);
        }
    }

    auto eval_chunked = [&](const llama_token * data, int count, int start_pos,
                            hanami::spec::NeuralDrafter * nd) -> bool {
        int position = start_pos;
        int remaining = count;
        const int chunk = static_cast<int>(choose_batch_size(context_tokens));
        while (remaining > 0 && !state->cancelled.load()) {
            int n = std::min(chunk, remaining);
            setup_batch(bench.batch, data + (position - start_pos), n, position, false);
            if (llama_process(bench.ctx, LLAMA_PROCESS_TYPE_DECODE, bench.batch) != 0) return false;
            if (nd) {
                if (!nd->on_target_decoded(data + (position - start_pos),
                                           static_cast<llama_pos>(position), n)) {
                    nd->reset_kv();
                }
            }
            position += n;
            remaining -= n;
        }
        return !state->cancelled.load();
    };

    using clock = std::chrono::steady_clock;
    const auto pp_start = clock::now();
    if (!eval_chunked(tokens.data(), pp_tokens, 0, nullptr)) {
        return make_string(env, state->cancelled.load() ? "Benchmark cancelled" : "Prompt processing failed");
    }
    const auto pp_end = clock::now();
    const double pp_ms = std::chrono::duration<double, std::milli>(pp_end - pp_start).count();
    const double pp_tps = pp_ms > 0.0 ? (pp_tokens * 1000.0 / pp_ms) : 0.0;

    std::vector<llama_token> generated;
    std::string error;
    const auto tg_start = clock::now();
    if (!hanami::generate_sequential(bench.ctx, bench.batch, vocab, false, pp_tokens, tg_tokens, context_tokens,
                                     &state->cancelled, generated, error)) {
        if (state->cancelled.load()) {
            return make_string(env, "Benchmark cancelled");
        }
    }
    const auto tg_end = clock::now();
    const int decoded = static_cast<int>(generated.size());
    const double tg_ms = std::chrono::duration<double, std::milli>(tg_end - tg_start).count();
    const double tg_tps = (tg_ms > 0.0 && decoded > 0) ? (decoded * 1000.0 / tg_ms) : 0.0;

    // Free batch, threadpools, and context before running speculative decode on a fresh context.
    bench.reset();

    if (!error.empty()) return make_string(env, error);
    if (state->cancelled.load()) return make_string(env, "Benchmark cancelled");

    llama_context_params spec_ctx_params{};
    const int bench_rs_seq = std::max(
            hanami::kNgramMaxDraft,
            hanami::spec::NeuralDrafter::recommended_rs_seq(state->draft_model));
    bench.ctx = init_context_with_cpu_fallback(
            state.get(), context_tokens, threads, bench_rs_seq, false, spec_ctx_params);
    if (!bench.ctx) {
        return make_string(env, "Unable to re-allocate benchmark context");
    }
    vocab = llama_model_get_vocab(state->model);
    attach_persistent_threadpools(
            bench.ctx, spec_ctx_params.n_threads, spec_ctx_params.n_threads_batch, bench.tp, bench.tp_batch);
    if (state->draft_model) {
        std::string draft_err;
        bench.drafter = hanami::spec::NeuralDrafter::create(
                state->draft_model,
                bench.ctx,
                spec_ctx_params.n_threads,
                spec_ctx_params.n_threads_batch,
                state->gpu_offload_active,
                bench.tp,
                bench.tp_batch,
                draft_err);
    }
    bench.batch = llama_batch_ext_init(bench.ctx);
    if (!bench.batch) {
        return make_string(env, "Cannot allocate benchmark batch");
    }
    // Prefill pp_tokens - 1 so KV already matches the prompt-minus-last-token precondition
    // of generate_ngram_mod without requiring an extra tail trim before the first draft step.
    const auto pp_spec_start = clock::now();
    if (!eval_chunked(tokens.data(), pp_tokens - 1, 0, bench.drafter.get())) {
        return make_string(env, state->cancelled.load() ? "Benchmark cancelled" : "Prompt processing failed");
    }
    const auto pp_spec_end = clock::now();
    const double pp_spec_ms = std::chrono::duration<double, std::milli>(pp_spec_end - pp_spec_start).count();
    const double pp_spec_tps = pp_spec_ms > 0.0 ? ((pp_tokens - 1) * 1000.0 / pp_spec_ms) : 0.0;

    std::vector<llama_token> spec_generated;
    hanami::SpecDecodeStats spec_stats;
    std::string spec_error;
    const auto tg_spec_start = clock::now();
    {
        ScopedVerifyThreadpool verify_tp_guard(bench.ctx, bench.tp, bench.tp_batch, bench.drafter.get());
        if (!hanami::generate_ngram_mod(bench.ctx, vocab, false, tokens, tg_tokens, context_tokens,
                                        &state->cancelled, nullptr, spec_generated, nullptr, &spec_stats,
                                        spec_error, {}, nullptr, nullptr, nullptr, bench.drafter.get())) {
            if (state->cancelled.load()) {
                return make_string(env, "Benchmark cancelled");
            }
        }
    }
    const auto tg_spec_end = clock::now();
    const int spec_decoded = static_cast<int>(spec_generated.size());
    const double tg_spec_ms = std::chrono::duration<double, std::milli>(tg_spec_end - tg_spec_start).count();
    const double tg_spec_tps = (tg_spec_ms > 0.0 && spec_decoded > 0) ? (spec_decoded * 1000.0 / tg_spec_ms) : 0.0;
    const double accept_pct = spec_stats.n_drafted > 0
            ? (100.0 * spec_stats.n_accept / spec_stats.n_drafted) : 0.0;
    const double speedup = (tg_tps > 0.0 && tg_spec_tps > 0.0) ? (tg_spec_tps / tg_tps) : 0.0;
    const std::string spec_mode = bench.drafter
            ? (std::string(bench.drafter->label()) + "+suffix")
            : std::string("adaptive-suffix");

    const bool bench_had_drafter = (bench.drafter != nullptr);
    bench.reset();

    if (state->cancelled.load()) return make_string(env, "Benchmark cancelled");

#if defined(__x86_64__)
    const std::string arch_note = "note: x86_64 emulator is not arm64; use a phone for representative tg.";
#else
    const auto & bench_backend = hanami::backend::loaded_cpu_backend_info();
#ifdef HANAMI_GGML_CPU_KLEIDIAI
    constexpr bool kBenchKleidiai = true;
#else
    constexpr bool kBenchKleidiai = false;
#endif
    const std::string bench_gpu = hanami::backend::format_gpu_offload_status(
            hanami::backend::current_vulkan_info(),
            state->gpu_offload_active,
            state->gpu_fallback);
    const std::string bench_kleidiai = hanami::backend::format_kleidiai_status(
            bench_backend, kBenchKleidiai);
    const std::string arch_note = bench_backend.dynamic_loaded
            ? ("arch: arm64-v8a " + bench_backend.variant_tag + " (" + bench_backend.isa_label
               + " | " + bench_kleidiai + " | " + bench_gpu + " | spec=" + spec_mode + ")")
            : ("arch: " + bench_backend.isa_label + " (" + bench_backend.variant_tag
               + " | " + bench_kleidiai + " | " + bench_gpu + " | spec=" + spec_mode + ")");
#endif
    char pp_draft_line[128] = "";
    if (bench_had_drafter) {
        std::snprintf(pp_draft_line, sizeof(pp_draft_line),
                "pp %d tokens (+draft): %.2f tok/s (%.0f ms)\n",
                pp_tokens - 1, pp_spec_tps, pp_spec_ms);
    }
    char line[1152];
    const int32_t bench_decode_threads = ctx_params.n_threads;
    const int32_t bench_batch_threads = ctx_params.n_threads_batch;
    if (!spec_error.empty()) {
        std::snprintf(line, sizeof(line),
                "Hanami llama-bench\n"
                "pp %d tokens: %.2f tok/s (%.0f ms)\n"
                "%s"
                "tg %d tokens (sequential): %.2f tok/s (%.0f ms)\n"
                "tg (speculative): unavailable (%s)\n"
                "context=%d threads=%d batch_threads=%d n_batch=%d\n"
                "%s",
                pp_tokens, pp_tps, pp_ms, pp_draft_line, decoded, tg_tps, tg_ms,
                spec_error.c_str(),
                context_tokens, bench_decode_threads, bench_batch_threads,
                choose_batch_size(context_tokens),
                arch_note.c_str());
        return make_string(env, line);
    }

    std::snprintf(line, sizeof(line),
            "Hanami llama-bench\n"
            "pp %d tokens: %.2f tok/s (%.0f ms)\n"
            "%s"
            "tg %d tokens (sequential): %.2f tok/s (%.0f ms)\n"
            "tg %d tokens (speculative): %.2f tok/s (%.0f ms, %.2fx)\n"
            "spec accept: %.1f%% (%d/%d drafted, %s)\n"
            "context=%d threads=%d batch_threads=%d n_batch=%d\n"
            "%s",
            pp_tokens, pp_tps, pp_ms, pp_draft_line, decoded, tg_tps, tg_ms,
            spec_decoded, tg_spec_tps, tg_spec_ms, speedup,
            accept_pct, spec_stats.n_accept, spec_stats.n_drafted, spec_mode.c_str(),
            context_tokens, bench_decode_threads, bench_batch_threads,
            choose_batch_size(context_tokens),
            arch_note.c_str());
    return make_string(env, line);
}

namespace {
std::string jstring_or_empty(JNIEnv * env, jstring value) {
    if (!value) return {};
    const char * raw = env->GetStringUTFChars(value, nullptr);
    if (!raw) return {};
    std::string out(raw);
    env->ReleaseStringUTFChars(value, raw);
    return out;
}

bool deliver_pcm(JNIEnv * env, jobject sink, jmethodID method, const int16_t * samples, size_t count) {
    if (!samples || count == 0) return true;
    const jsize bytes = static_cast<jsize>(count * sizeof(int16_t));
    jbyteArray chunk = env->NewByteArray(bytes);
    if (!chunk) return false;
    env->SetByteArrayRegion(chunk, 0, bytes, reinterpret_cast<const jbyte *>(samples));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        env->DeleteLocalRef(chunk);
        return false;
    }
    env->CallVoidMethod(sink, method, chunk);
    env->DeleteLocalRef(chunk);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return false;
    }
    return true;
}

std::vector<int16_t> float_pcm_to_i16(const float * audio, size_t n_samples) {
    std::vector<int16_t> pcm(n_samples);
    for (size_t i = 0; i < n_samples; ++i) {
        float sample = audio[i];
        if (sample > 1.0f) sample = 1.0f;
        if (sample < -1.0f) sample = -1.0f;
        pcm[i] = static_cast<int16_t>(sample * 32767.0f);
    }
    return pcm;
}
} // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_notcherry_lfm3pocket_NativeBridge_generateSpeechUtf8(
        JNIEnv * env, jclass, jlong handle, jbyteArray prompt, jstring language, jstring voice,
        jint max_frames, jint context_tokens, jint threads, jobject sink) {
    if (!handle) return make_string(env, "Model has not been loaded");
    if (!prompt || !sink) return make_string(env, "Missing prompt or audio callback");
    if (!hanami::is_valid_context_tokens(context_tokens) ||
        threads < 1 || threads > 8 || max_frames < 1 || max_frames > 4096)
        return make_string(env, "Invalid speech generation limits");
    auto state = find_model(handle);
    if (!state || !state->model) return make_string(env, "Model handle is retired or invalid");
    std::unique_lock<std::mutex> decode_lock(state->decode_mutex, std::try_to_lock);
    if (!decode_lock.owns_lock()) return make_string(env, "Model is already generating");
    if (state->cancelled.load()) return nullptr;
    if (!state->multimodal) return make_string(env, "Speech generation requires a multimodal projector");
    const mtmd_gen_audio_info audio_info = mtmd_gen_audio_get_info(state->multimodal);
    if (audio_info.type == MTMD_GEN_AUDIO_TYPE_NONE)
        return make_string(env, "Speech generation is not available on this model");

    // Speech uses an ephemeral context; drop any text KV so it is not left inconsistent.
    state->release_session();

    const jsize input_size = env->GetArrayLength(prompt);
    std::string input(static_cast<size_t>(input_size), '\0');
    if (input_size > 0) env->GetByteArrayRegion(prompt, 0, input_size,
            reinterpret_cast<jbyte *>(input.data()));
    if (env->ExceptionCheck()) return nullptr;

    jclass sink_class = env->GetObjectClass(sink);
    jmethodID on_format = sink_class ? env->GetMethodID(sink_class, "onAudioFormat", "(III)V") : nullptr;
    jmethodID on_pcm = sink_class ? env->GetMethodID(sink_class, "onAudioPcm", "([B)V") : nullptr;
    jmethodID on_complete = sink_class ? env->GetMethodID(sink_class, "onAudioComplete", "()V") : nullptr;
    if (sink_class) env->DeleteLocalRef(sink_class);
    if (env->ExceptionCheck()) env->ExceptionClear();
    if (!on_format || !on_pcm || !on_complete)
        return make_string(env, "Cannot locate Java audio callback");

    llama_context_params ctx_params{};
    llama_context * ctx = init_context_with_cpu_fallback(
            state.get(), context_tokens, threads, 0, true, ctx_params);
    if (!ctx) return make_string(env, "Unable to allocate speech context; insufficient RAM?");
    if (!state->multimodal) {
        llama_free(ctx);
        return make_string(env, "Speech generation requires a multimodal projector");
    }
    ggml_threadpool_t speech_tp = nullptr;
    ggml_threadpool_t speech_tp_batch = nullptr;
    attach_persistent_threadpools(
            ctx, ctx_params.n_threads, ctx_params.n_threads_batch, speech_tp, speech_tp_batch);

    mtmd_helper_gen_audio * gen = mtmd_helper_gen_audio_init(ctx, state->multimodal);
    if (!gen) {
        detach_and_free_threadpools(ctx, speech_tp, speech_tp_batch);
        llama_free(ctx);
        return make_string(env, "Speech generation is not available on this model");
    }

    std::string lang = jstring_or_empty(env, language);
    std::string spoken_voice = jstring_or_empty(env, voice);
    std::unique_ptr<mtmd_bitmap, decltype(&mtmd_bitmap_free)> speaker_ref(
            nullptr, mtmd_bitmap_free);
    if (!spoken_voice.empty()) {
        speaker_ref.reset(mtmd_gen_audio_get_voice(state->multimodal, spoken_voice.c_str()));
    }
    if (!speaker_ref && audio_info.n_voices > 0) {
        if (const char * default_voice = mtmd_gen_audio_voice_name(state->multimodal, 0)) {
            speaker_ref.reset(mtmd_gen_audio_get_voice(state->multimodal, default_voice));
        }
    }
    mtmd_helper_gen_audio_inp inp = mtmd_helper_gen_audio_inp_default();
    inp.seq_id = 0;
    inp.prompt = input.c_str();
    inp.prompt_len = input.size();
    inp.lang = lang.empty() ? nullptr : lang.c_str();
    inp.speaker_ref = speaker_ref.get();
    inp.out_type = MTMD_HELPER_GEN_AUDIO_OUTTYPE_PCM;
    inp.stream = true;

    std::string error;
    if (mtmd_helper_gen_audio_set_input(gen, &inp) != 0) {
        error = "Could not prepare the speech generation prompt";
    }

    while (error.empty() && !state->cancelled.load()) {
        const int32_t remaining = mtmd_helper_gen_audio_step_prompt(gen, choose_batch_size(context_tokens));
        if (remaining < 0) {
            error = "Model failed while evaluating the speech prompt";
            break;
        }
        if (remaining == 0) break;
    }

    llama_sampler * sampler = nullptr;
    if (error.empty()) {
        sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
        llama_sampler_chain_add(sampler, llama_sampler_init_top_k(50));
        llama_sampler_chain_add(sampler, llama_sampler_init_temp(0.1f));
        llama_sampler_chain_add(sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    }

    bool format_sent = false;
    int frames = 0;
    size_t total_samples = 0;
    try {
        if (error.empty() && !state->cancelled.load()) {
            llama_token sampled = LLAMA_TOKEN_NULL;
            if (mtmd_helper_gen_audio_next_is_text(gen)) {
                sampled = llama_sampler_sample(sampler, ctx, -1);
                llama_sampler_accept(sampler, sampled);
            }
            const float * h_state = llama_get_embeddings_ith(ctx, -1);
            bool stop = false;
            while (error.empty() && !state->cancelled.load() && !stop && frames < max_frames) {
                const float * h_next = nullptr;
                if (mtmd_helper_gen_audio_step_gen(gen, sampled, h_state, &h_next, &stop) != 0) {
                    error = "Model failed while generating speech audio";
                    break;
                }
                if (!h_next) break;
                ++frames;
                h_state = h_next;

                int32_t sample_rate = 0;
                const char * data = nullptr;
                size_t data_len = 0;
                int64_t n_samples = 0;
                if (mtmd_helper_gen_audio_get_output(gen, &sample_rate, &data, &data_len, &n_samples) != 0) {
                    error = "Speech audio decode failed";
                    break;
                }
                if (data_len > 0 && data) {
                    if (!format_sent) {
                        const int rate = sample_rate > 0 ? sample_rate
                                : (audio_info.sample_rate > 0 ? audio_info.sample_rate : 24000);
                        env->CallVoidMethod(sink, on_format, rate, 1, 16);
                        if (env->ExceptionCheck()) {
                            env->ExceptionClear();
                            error = "Java audio format callback failed";
                            break;
                        }
                        format_sent = true;
                    }
                    if (n_samples > 0 && data_len == static_cast<size_t>(n_samples) * sizeof(float)) {
                        auto pcm = float_pcm_to_i16(reinterpret_cast<const float *>(data),
                                static_cast<size_t>(n_samples));
                        if (!deliver_pcm(env, sink, on_pcm, pcm.data(), pcm.size())) {
                            error = "Java audio callback failed";
                            break;
                        }
                        total_samples += pcm.size();
                    } else if (data_len > 0 && (data_len % 2) == 0) {
                        if (!deliver_pcm(env, sink, on_pcm,
                                reinterpret_cast<const int16_t *>(data), data_len / 2)) {
                            error = "Java audio callback failed";
                            break;
                        }
                        total_samples += data_len / 2;
                    }
                }

                if (mtmd_helper_gen_audio_next_is_text(gen)) {
                    sampled = llama_sampler_sample(sampler, ctx, -1);
                    llama_sampler_accept(sampler, sampled);
                } else {
                    sampled = LLAMA_TOKEN_NULL;
                }
            }
        }

        if (error.empty() && !state->cancelled.load()) {
            if (mtmd_helper_gen_audio_flush(gen) == 0) {
                int32_t sample_rate = 0;
                const char * data = nullptr;
                size_t data_len = 0;
                int64_t n_samples = 0;
                if (mtmd_helper_gen_audio_get_output(gen, &sample_rate, &data, &data_len, &n_samples) == 0
                        && data_len > 0 && data) {
                    if (!format_sent) {
                        const int rate = sample_rate > 0 ? sample_rate
                                : (audio_info.sample_rate > 0 ? audio_info.sample_rate : 24000);
                        env->CallVoidMethod(sink, on_format, rate, 1, 16);
                        if (env->ExceptionCheck()) {
                            env->ExceptionClear();
                            error = "Java audio format callback failed";
                        } else {
                            format_sent = true;
                        }
                    }
                    if (error.empty()) {
                        if (n_samples > 0 && data_len == static_cast<size_t>(n_samples) * sizeof(float)) {
                            auto pcm = float_pcm_to_i16(reinterpret_cast<const float *>(data),
                                    static_cast<size_t>(n_samples));
                            if (!deliver_pcm(env, sink, on_pcm, pcm.data(), pcm.size()))
                                error = "Java audio callback failed";
                            else total_samples += pcm.size();
                        } else if ((data_len % 2) == 0) {
                            if (!deliver_pcm(env, sink, on_pcm,
                                    reinterpret_cast<const int16_t *>(data), data_len / 2))
                                error = "Java audio callback failed";
                            else total_samples += data_len / 2;
                        }
                    }
                }
            }
            if (error.empty() && total_samples == 0 && !state->cancelled.load())
                error = "Speech generation produced no audio";
            if (error.empty() && format_sent && !state->cancelled.load()) {
                env->CallVoidMethod(sink, on_complete);
                if (env->ExceptionCheck()) {
                    env->ExceptionClear();
                    error = "Java audio completion callback failed";
                }
            }
        }
    } catch (const std::bad_alloc &) {
        error = "Out of memory during speech generation";
    } catch (const std::exception & e) {
        error = std::string("Speech generation failed: ") + e.what();
    } catch (...) {
        error = "Speech generation failed with unknown native error";
    }

    if (sampler) llama_sampler_free(sampler);
    mtmd_helper_gen_audio_free(gen);
    detach_and_free_threadpools(ctx, speech_tp, speech_tp_batch);
    llama_free(ctx);
    return error.empty() || state->cancelled.load() ? nullptr : make_string(env, error);
}
