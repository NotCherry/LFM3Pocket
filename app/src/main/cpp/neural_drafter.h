#pragma once

#include "llama.h"
#include "ggml-backend.h"
#include "ggml-cpu.h"
#include "cpu_topology.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <string>
#include <vector>
#if defined(__ANDROID__)
#include <android/log.h>
#endif

namespace hanami::spec {

enum class NeuralDraftKind {
    NONE = 0,
    DSPARK = 1,
    DFLASH = 2,
    SIMPLE = 3,
    DFLASH2 = 4,
};

// Standalone pure-llama.h neural speculative drafter supporting:
//   - DSpark (Liquid AI / DeepSeek parallel block-diffusion + Markov/confidence head)
//   - DFlash (parallel block-diffusion drafter)
//   - DFlash2 (parallel block-diffusion drafter with selector lattice in embeddings_nextn)
//   - Draft-Simple (any smaller same-vocab GGUF draft model)
// Zero dependency on llama-common / cpp-httplib / jinja. 100% lossless because every
// drafted token is verified by the target model's exact sampler chain.
class NeuralDrafter {
public:
    static bool are_vocabs_compatible(const llama_model * model_tgt, const llama_model * model_dft) {
        if (!model_tgt || !model_dft) return false;
        const llama_vocab * vt = llama_model_get_vocab(model_tgt);
        const llama_vocab * vd = llama_model_get_vocab(model_dft);
        if (!vt || !vd) return false;
        if (llama_vocab_type(vt) != llama_vocab_type(vd)) return false;
        if (llama_vocab_get_add_bos(vt) != llama_vocab_get_add_bos(vd)) return false;
        if (llama_vocab_get_add_bos(vt) && llama_vocab_bos(vt) != llama_vocab_bos(vd)) return false;
        if (llama_vocab_get_add_eos(vt) != llama_vocab_get_add_eos(vd)) return false;
        if (llama_vocab_get_add_eos(vt) && llama_vocab_eos(vt) != llama_vocab_eos(vd)) return false;
        const int32_t nt = llama_vocab_n_tokens(vt);
        const int32_t nd = llama_vocab_n_tokens(vd);
        if (std::abs(nt - nd) > 256) return false;
        const int32_t check_end = std::min(std::min(nt, nd), 2048);
        for (int32_t i = 100; i < check_end; i += 37) {
            const char * st = llama_vocab_get_text(vt, i);
            const char * sd = llama_vocab_get_text(vd, i);
            if (!st || !sd || std::strcmp(st, sd) != 0) return false;
        }
        return true;
    }

    // Validates all structural requirements up-front (vocab, variant support, target_layers)
    // so loadDraftModel() rejects unsupported GGUFs before claiming "Draft model ready".
    static bool validate_draft_model(
            const llama_model * model_tgt,
            const llama_model * model_dft,
            std::string & out_error) {
        out_error.clear();
        if (!model_tgt || !model_dft) {
            out_error = "Missing target or draft model";
            return false;
        }
        const llama_dflash_variant dv = llama_model_dflash_variant(model_dft);
        if (dv == LLAMA_DFLASH_VARIANT_LILICORR) {
            out_error = "Unsupported DFlash variant (use DSpark, DFlash, DFlash2, or standard draft GGUF)";
            return false;
        }
        if (!are_vocabs_compatible(model_tgt, model_dft)) {
            out_error = "Draft model vocabulary does not match target model";
            return false;
        }
        if (dv == LLAMA_DFLASH_VARIANT_DSPARK
                || dv == LLAMA_DFLASH_VARIANT_DFLASH
                || dv == LLAMA_DFLASH_VARIANT_DFLASH2) {
            const int32_t * lids = llama_model_target_layer_ids(model_dft);
            const uint32_t n_lids = llama_model_target_layer_ids_n(model_dft);
            const int32_t n_tgt_layers = llama_model_n_layer(model_tgt);
            if (!lids || n_lids == 0) {
                out_error = "DSpark/DFlash draft model missing target_layers metadata";
                return false;
            }
            for (uint32_t i = 0; i < n_lids; ++i) {
                if (lids[i] < 0 || lids[i] >= n_tgt_layers) {
                    out_error = "Draft target_layers exceeds target model layer count";
                    return false;
                }
            }
            if (llama_model_n_embd(model_tgt) <= 0) {
                out_error = "Invalid target embedding size";
                return false;
            }
            if (dv == LLAMA_DFLASH_VARIANT_DFLASH2
                    && llama_model_dflash_selector_top_k(model_dft) <= 0) {
                out_error = "DFlash2 draft model missing selector_top_k";
                return false;
            }
        }
        return true;
    }

    static int32_t recommended_rs_seq(const llama_model * model_dft) {
        constexpr int32_t kDefaultRsSeq = 12;
        if (!model_dft) return kDefaultRsSeq;
        if (llama_model_dflash_variant(model_dft) == LLAMA_DFLASH_VARIANT_DFLASH2) {
            int32_t bs = 16;
            char buf[32] = {};
            if (llama_model_meta_val_str(model_dft, "dflash.block_size", buf, sizeof(buf)) >= 0) {
                const int parsed = std::atoi(buf);
                if (parsed >= 2 && parsed <= 32) bs = parsed;
            }
            return std::clamp<int32_t>(bs - 1, kDefaultRsSeq, 16);
        }
        return kDefaultRsSeq;
    }

    // Truncates a draft sequence before any token ID outside the target vocabulary [0, n_vocab_tgt)
    // so padded draft vocabs (|nt - nd| <= 256) can never trigger a target llama_process error.
    static void filter_valid_draft_tokens(std::vector<llama_token> & draft, int32_t n_vocab_tgt) {
        if (n_vocab_tgt <= 0) {
            draft.clear();
            return;
        }
        for (size_t i = 0; i < draft.size(); ++i) {
            if (draft[i] < 0 || draft[i] >= n_vocab_tgt) {
                draft.resize(i);
                return;
            }
        }
    }

    static std::string describe_draft_model(const llama_model * model_dft) {
        if (!model_dft) return "none";
        const llama_dflash_variant dv = llama_model_dflash_variant(model_dft);
        int32_t bs = 0;
        char buf[32] = {};
        if (llama_model_meta_val_str(model_dft, "dflash.block_size", buf, sizeof(buf)) >= 0) {
            bs = std::atoi(buf);
        }
        if (dv == LLAMA_DFLASH_VARIANT_DSPARK) {
            return bs > 0 ? ("dspark(block=" + std::to_string(bs) + ")") : "dspark";
        }
        if (dv == LLAMA_DFLASH_VARIANT_DFLASH) {
            return bs > 0 ? ("dflash(block=" + std::to_string(bs) + ")") : "dflash";
        }
        if (dv == LLAMA_DFLASH_VARIANT_DFLASH2) {
            return bs > 0 ? ("dflash2(block=" + std::to_string(bs) + ")") : "dflash2";
        }
        return "draft-simple";
    }

    static std::unique_ptr<NeuralDrafter> create(
            llama_model * model_dft,
            llama_context * ctx_tgt,
            int32_t n_threads,
            int32_t n_threads_batch,
            bool use_gpu,
            ggml_threadpool_t shared_tp,
            ggml_threadpool_t shared_tp_batch,
            std::string & out_error) {
        out_error.clear();
        if (!model_dft || !ctx_tgt) {
            out_error = "Missing draft model or target context";
            return nullptr;
        }
        const llama_model * model_tgt = llama_get_model(ctx_tgt);
        if (!model_tgt) {
            out_error = "Target context has no model";
            return nullptr;
        }

        if (!validate_draft_model(model_tgt, model_dft, out_error)) {
            return nullptr;
        }

        const llama_dflash_variant dv = llama_model_dflash_variant(model_dft);
        NeuralDraftKind kind = NeuralDraftKind::SIMPLE;
        if (dv == LLAMA_DFLASH_VARIANT_DSPARK) {
            kind = NeuralDraftKind::DSPARK;
        } else if (dv == LLAMA_DFLASH_VARIANT_DFLASH) {
            kind = NeuralDraftKind::DFLASH;
        } else if (dv == LLAMA_DFLASH_VARIANT_DFLASH2) {
            kind = NeuralDraftKind::DFLASH2;
        }

        const llama_vocab * vt = llama_model_get_vocab(model_tgt);
        const int32_t n_vocab_tgt = vt ? llama_vocab_n_tokens(vt) : 0;

        llama_context_params cp = llama_context_default_params();
        cp.n_ctx = llama_n_ctx(ctx_tgt);
        cp.n_batch = llama_n_batch(ctx_tgt);
        cp.n_ubatch = llama_n_ubatch(ctx_tgt);
        cp.n_rs_seq = 0;
        // DSpark/DFlash backend sampling outputs all block_size tokens in one decode pass;
        // llama_context_default_params() leaves n_outputs_max_per_seq = 1 which rejects rc=-1!
        cp.n_outputs_max_per_seq = 32;
        cp.offload_kqv = use_gpu;
        cp.op_offload = use_gpu;
        cp.n_threads = std::max<int32_t>(1, n_threads);
        cp.n_threads_batch = std::max<int32_t>(1, n_threads_batch);
        cp.ctx_other = ctx_tgt;

        llama_context * ctx_dft = llama_init_from_model(model_dft, cp);
        if (!ctx_dft) {
            out_error = "Unable to allocate draft model context";
            return nullptr;
        }

        if (shared_tp || shared_tp_batch) {
            llama_attach_threadpool(ctx_dft, shared_tp ? shared_tp : shared_tp_batch,
                                    shared_tp_batch ? shared_tp_batch : shared_tp);
        }

        auto drafter = std::unique_ptr<NeuralDrafter>(new NeuralDrafter());
        drafter->kind_ = kind;
        drafter->n_vocab_tgt_ = n_vocab_tgt;
        drafter->ctx_tgt_ = ctx_tgt;
        drafter->ctx_dft_ = ctx_dft;
        drafter->batch_ = llama_batch_ext_init(ctx_dft);
        drafter->batch_inject_ = llama_batch_ext_init(ctx_dft);
        drafter->greedy_ = llama_sampler_init_greedy();
        if (!drafter->batch_ || !drafter->batch_inject_ || !drafter->greedy_) {
            out_error = "Unable to allocate draft batches or sampler";
            return nullptr;
        }

        if (kind == NeuralDraftKind::DSPARK
                || kind == NeuralDraftKind::DFLASH
                || kind == NeuralDraftKind::DFLASH2) {
            drafter->target_layer_ids_ = llama_model_target_layer_ids(model_dft);
            drafter->target_layer_ids_n_ = llama_model_target_layer_ids_n(model_dft);
            drafter->n_embd_tgt_ = llama_model_n_embd(model_tgt);
            drafter->n_embd_dec_ = llama_model_n_embd(model_dft);
            const int32_t nextn_w = llama_model_n_embd_nextn(model_dft);
            drafter->n_embd_nextn_ = nextn_w > 0 ? nextn_w : drafter->n_embd_dec_;
            drafter->n_embd_enc_ = static_cast<int32_t>(drafter->target_layer_ids_n_) * drafter->n_embd_tgt_;
            drafter->mask_token_id_ = llama_vocab_mask(llama_model_get_vocab(model_dft));

            drafter->block_size_ = (kind == NeuralDraftKind::DSPARK) ? 8 : 16;
            char buf[32] = {};
            if (llama_model_meta_val_str(model_dft, "dflash.block_size", buf, sizeof(buf)) >= 0) {
                const int parsed = std::atoi(buf);
                if (parsed >= 2 && parsed <= 32) drafter->block_size_ = parsed;
            }
            if (llama_model_meta_val_str(model_dft, "dflash.attention.causal", buf, sizeof(buf)) >= 0) {
                drafter->causal_attn_ = (std::strcmp(buf, "true") == 0);
            }
            if (kind == NeuralDraftKind::DSPARK) {
                drafter->sample_from_anchor_ = true;
                if (llama_model_meta_val_str(model_dft, "dflash.sample_from_anchor", buf, sizeof(buf)) >= 0) {
                    drafter->sample_from_anchor_ = (std::strcmp(buf, "true") == 0);
                }
                if (llama_model_meta_val_str(model_dft, "dflash.has_markov_context", buf, sizeof(buf)) >= 0) {
                    drafter->has_markov_context_ = (std::strcmp(buf, "true") == 0);
                }
                // Match llama.cpp speculative.cpp — DSpark has a confidence head unless explicitly false.
                drafter->has_confidence_head_ = true;
                if (llama_model_meta_val_str(model_dft, "dflash.has_confidence_head", buf, sizeof(buf)) >= 0) {
                    drafter->has_confidence_head_ = (std::strcmp(buf, "true") == 0);
                }
                // Keep confidence-head pruning (0.40) and smaller CPU verification batches (5)
                // so mobile CPU neural draft + verify stays fast; full block stays enabled on GPU.
                drafter->conf_p_min_ = drafter->has_confidence_head_ ? 0.40f : 0.0f;
                const int32_t block_cap = drafter->sample_from_anchor_
                        ? drafter->block_size_ : (drafter->block_size_ - 1);
                drafter->max_draft_ = use_gpu
                        ? std::min<int32_t>(block_cap, 9)
                        : std::min<int32_t>(block_cap, 5);
            } else if (kind == NeuralDraftKind::DFLASH2) {
                drafter->selector_top_k_ = llama_model_dflash_selector_top_k(model_dft);
                // Mobile CPU verify cost scales steeply with block size; cap at 5 drafts with a
                // 0.45 confidence cutoff on CPU while keeping the full block on GPU backends.
                drafter->max_draft_ = use_gpu
                        ? (drafter->block_size_ - 1)
                        : std::min<int32_t>(drafter->block_size_ - 1, 5);
                drafter->conf_p_min_ = use_gpu ? 0.0f : 0.45f;
            } else {
                drafter->max_draft_ = drafter->block_size_ - 1;
            }

            // Offload greedy draft argmax to the ggml backend (avoids copying 8x128k logits = 4 MB/step).
            // DFlash2 reads its selector lattice from llama_get_embeddings_nextn and never consumes raw logits.
            if (kind != NeuralDraftKind::DFLASH2) {
                llama_sampler * chain = llama_sampler_chain_init(llama_sampler_chain_default_params());
                if (chain) {
                    llama_sampler_chain_add(chain, llama_sampler_init_greedy());
                    if (llama_set_sampler(ctx_dft, 0, chain)) {
                        drafter->backend_chain_ = chain;
                    } else {
                        llama_sampler_free(chain);
                    }
                }
            }

            if (drafter->has_markov_context_) {
                drafter->ctx_rows_ = static_cast<size_t>(drafter->block_size_) + 1u;
                drafter->ctx_embd_.assign(drafter->ctx_rows_ * static_cast<size_t>(drafter->n_embd_dec_), 0.0f);
                drafter->ctx_pos_.assign(drafter->ctx_rows_, -1);
                drafter->block_state_.reserve(static_cast<size_t>(drafter->block_size_) * static_cast<size_t>(drafter->n_embd_dec_));
            }

            // Enable target layer input extraction for all target_layer_ids.
            for (uint32_t k = 0; k < drafter->target_layer_ids_n_; ++k) {
                llama_set_embeddings_layer_inp(ctx_tgt, static_cast<uint32_t>(drafter->target_layer_ids_[k]), true);
            }
            bool ascending = true;
            for (uint32_t k = 1; k < drafter->target_layer_ids_n_; ++k) {
                if (drafter->target_layer_ids_[k] <= drafter->target_layer_ids_[k - 1]) {
                    ascending = false;
                    break;
                }
            }
            if (ascending) {
                llama_set_embeddings_layer_inp_dev(ctx_tgt, true);
                drafter->use_dev_features_ = llama_supports_embd_row(ctx_dft);
                if (!drafter->use_dev_features_) {
                    llama_set_embeddings_layer_inp_dev(ctx_tgt, false);
                }
            }

            const bool nextn_masked = (kind == NeuralDraftKind::DFLASH)
                    || (kind == NeuralDraftKind::DSPARK && !drafter->has_markov_context_);
            llama_set_embeddings_nextn(ctx_dft, true, nextn_masked);
            llama_set_causal_attn(ctx_dft, drafter->causal_attn_);
        } else {
            drafter->max_draft_ = 6;
        }

        drafter->label_ = describe_draft_model(model_dft);
        return drafter;
    }

    ~NeuralDrafter() {
        if (backend_chain_) {
            if (ctx_dft_) llama_set_sampler(ctx_dft_, 0, nullptr);
            llama_sampler_free(backend_chain_);
        }
        if (greedy_) llama_sampler_free(greedy_);
        if (batch_) llama_batch_ext_free(batch_);
        if (batch_inject_) llama_batch_ext_free(batch_inject_);
        if (ctx_dft_) {
            llama_detach_threadpool(ctx_dft_);
            llama_free(ctx_dft_);
        }
    }

    void reset_turn_stats() {
        turn_drafted_ = 0;
        turn_accepted_ = 0;
        turn_calls_ = 0;
        turn_non_empty_calls_ = 0;
        turn_consecutive_empty_ = 0;
        turn_backoff_active_ = false;
    }

    // Do not penalize confidence-head 0-draft skips against the acceptance ratio (only back off
    // after 16 consecutive empties). For non-empty rounds, pause neural drafting and hand off to
    // zero-RAM Adaptive Suffix if average accepted tokens/call falls below 1.8 after 10 rounds.
    void on_draft_call(size_t n_drafted, size_t n_accepted) {
        ++turn_calls_;
        if (n_drafted == 0) {
            ++turn_consecutive_empty_;
            if (turn_consecutive_empty_ >= 16) {
                turn_backoff_active_ = true;
            }
            return;
        }
        turn_consecutive_empty_ = 0;
        ++turn_non_empty_calls_;
        turn_drafted_ += n_drafted;
        turn_accepted_ += n_accepted;
        if (turn_non_empty_calls_ >= 10 && turn_accepted_ * 10 < turn_non_empty_calls_ * 18) {
            turn_backoff_active_ = true;
        }
    }


    bool is_backed_off() const { return turn_backoff_active_; }

    NeuralDraftKind kind() const { return kind_; }
    const std::string & label() const { return label_; }
    int32_t max_draft() const { return max_draft_; }
    bool is_dflash_family() const {
        return kind_ == NeuralDraftKind::DSPARK
                || kind_ == NeuralDraftKind::DFLASH
                || kind_ == NeuralDraftKind::DFLASH2;
    }

    llama_pos synced_kv_pos() const { return synced_kv_pos_; }

    void attach_threadpools(ggml_threadpool_t tp, ggml_threadpool_t tp_batch) {
        if (ctx_dft_) {
            llama_attach_threadpool(ctx_dft_, tp, tp_batch);
        }
    }

    void reset_kv() {
        synced_kv_pos_ = 0;
        if (!ctx_dft_) return;
        llama_memory_t mem = llama_get_memory(ctx_dft_);
        if (mem) llama_memory_clear(mem, true);
        if (!ctx_pos_.empty()) std::fill(ctx_pos_.begin(), ctx_pos_.end(), -1);
        simple_tokens_.clear();
    }

    void trim_kv(llama_pos from_pos) {
        const llama_pos clamped_pos = std::max<llama_pos>(0, from_pos);
        if (clamped_pos < synced_kv_pos_) {
            synced_kv_pos_ = clamped_pos;
        }
        if (!ctx_dft_) return;
        llama_memory_t mem = llama_get_memory(ctx_dft_);
        if (mem) {
            const llama_pos mx = llama_memory_seq_pos_max(mem, 0);
            if (mx >= clamped_pos) {
                if (!llama_memory_seq_rm(mem, 0, clamped_pos, -1)) {
                    // Hybrid LFM memory may reject partial sequence trims; clear KV completely
                    // so stale cells are never reused on subsequent draft passes.
                    reset_kv();
                    return;
                }
            }
        }
        if (static_cast<size_t>(clamped_pos) < simple_tokens_.size()) {
            simple_tokens_.resize(static_cast<size_t>(clamped_pos));
        }
    }

    // Must be called immediately after a target llama_process() that decoded contiguous rows
    // [0..n_rows-1] at positions [start_pos .. start_pos + n_rows - 1].
    // For DSpark/DFlash/DFlash2, injects target hidden states into ctx_dft KV cache.
    // For Draft-Simple, records the committed tokens so ctx_dft can sync lazily.
    bool on_target_decoded(const llama_token * tokens, llama_pos start_pos, int32_t n_rows) {
        if (!ctx_dft_ || n_rows <= 0) return true;
        if (kind_ == NeuralDraftKind::SIMPLE) {
            if (tokens) {
                if (start_pos >= 0 && static_cast<size_t>(start_pos) <= simple_tokens_.size()) {
                    simple_tokens_.resize(static_cast<size_t>(start_pos));
                    simple_tokens_.insert(simple_tokens_.end(), tokens, tokens + n_rows);
                    synced_kv_pos_ = static_cast<llama_pos>(simple_tokens_.size());
                }
            }
            return true;
        }
        const bool contiguous = (start_pos >= 0 && start_pos <= synced_kv_pos_);
        // Drop any stale draft/noise K/V at >= start_pos before injecting real target features.
        trim_kv(start_pos);
        // DSpark / DFlash / DFlash2: inject target hidden states into ctx_dft at [start_pos .. start_pos + n_rows - 1].
        const int32_t n_ubatch = std::max<int32_t>(1, static_cast<int32_t>(llama_n_ubatch(ctx_dft_)));
        for (int32_t offset = 0; offset < n_rows; offset += n_ubatch) {
            const int32_t n_chunk = std::min(n_ubatch, n_rows - offset);
            if (use_dev_features_) {
                llama_batch_ext_clear(batch_inject_);
                for (int32_t i = 0; i < n_chunk; ++i) {
                    const int32_t row = offset + i;
                    const llama_pos p = start_pos + row;
                    const llama_pos pos_arr[4] = { p, p, p, 0 };
                    const int32_t idx = llama_batch_ext_add_embd_row(batch_inject_, 0, row);
                    llama_batch_ext_set_pos(batch_inject_, idx, pos_arr);
                    llama_batch_ext_set_output_logits(batch_inject_, idx, false);
                }
                if (llama_process(ctx_dft_, LLAMA_PROCESS_TYPE_DECODE, batch_inject_) != 0) {
                    return false;
                }
                store_markov_features(start_pos + offset, n_chunk);
            } else {
                features_buf_.resize(static_cast<size_t>(n_chunk) * static_cast<size_t>(n_embd_enc_));
                for (uint32_t k = 0; k < target_layer_ids_n_; ++k) {
                    const float * layer = llama_get_embeddings_layer_inp(
                            ctx_tgt_, static_cast<uint32_t>(target_layer_ids_[k]));
                    if (!layer) return false;
                    for (int32_t i = 0; i < n_chunk; ++i) {
                        float * dst = features_buf_.data()
                                + static_cast<size_t>(i) * static_cast<size_t>(n_embd_enc_)
                                + static_cast<size_t>(k) * static_cast<size_t>(n_embd_tgt_);
                        const float * src = layer
                                + static_cast<size_t>(offset + i) * static_cast<size_t>(n_embd_tgt_);
                        std::memcpy(dst, src, static_cast<size_t>(n_embd_tgt_) * sizeof(float));
                    }
                }
                llama_batch_ext_clear(batch_inject_);
                for (int32_t i = 0; i < n_chunk; ++i) {
                    const llama_pos p = start_pos + offset + i;
                    const llama_pos pos_arr[4] = { p, p, p, 0 };
                    llama_embd embd{};
                    embd.data = features_buf_.data()
                            + static_cast<size_t>(i) * static_cast<size_t>(n_embd_enc_);
                    embd.n_rows = 1;
                    embd.n_embd = static_cast<size_t>(n_embd_enc_);
                    const int32_t idx = llama_batch_ext_add_embd(batch_inject_, 0, embd);
                    llama_batch_ext_set_pos(batch_inject_, idx, pos_arr);
                    llama_batch_ext_set_output_logits(batch_inject_, idx, false);
                }
                if (llama_process(ctx_dft_, LLAMA_PROCESS_TYPE_DECODE, batch_inject_) != 0) {
                    return false;
                }
                store_markov_features(start_pos + offset, n_chunk);
            }
        }
        if (contiguous) {
            synced_kv_pos_ = start_pos + n_rows;
        }
        return true;
    }

    // Proposes up to max_draft tokens starting after id_last (which sits at pos0).
    void draft(llama_token id_last,
               llama_pos pos0,
               int32_t max_draft,
               std::vector<llama_token> & out_draft) {
        out_draft.clear();
        if (!ctx_dft_ || max_draft <= 0 || turn_backoff_active_) return;

        if (kind_ == NeuralDraftKind::DSPARK) {
            draft_dspark(id_last, pos0, max_draft, out_draft);
        } else if (kind_ == NeuralDraftKind::DFLASH) {
            draft_dflash(id_last, pos0, max_draft, out_draft);
        } else if (kind_ == NeuralDraftKind::DFLASH2) {
            draft_dflash2(id_last, pos0, max_draft, out_draft);
        } else if (kind_ == NeuralDraftKind::SIMPLE) {
            draft_simple(id_last, pos0, max_draft, out_draft);
        }
        filter_valid_draft_tokens(out_draft, n_vocab_tgt_);
    }

private:
    NeuralDrafter() = default;

    void store_markov_features(llama_pos chunk_start_pos, int32_t n_chunk) {
        if (!has_markov_context_ || ctx_rows_ == 0 || n_embd_nextn_ <= 0) return;
        const float * state = llama_get_embeddings_nextn(ctx_dft_);
        if (!state) return;
        const size_t copy_elems = static_cast<size_t>(std::min(n_embd_dec_, n_embd_nextn_));
        const llama_pos last_pos = chunk_start_pos + n_chunk - 1;
        const llama_pos pos_min = std::max<llama_pos>(0, last_pos - block_size_);
        for (int32_t i = 0; i < n_chunk; ++i) {
            const llama_pos p = chunk_start_pos + i;
            if (p < pos_min) continue;
            const size_t slot = static_cast<size_t>(p) % ctx_rows_;
            std::memcpy(ctx_embd_.data() + slot * static_cast<size_t>(n_embd_dec_),
                        state + static_cast<size_t>(i) * static_cast<size_t>(n_embd_nextn_),
                        copy_elems * sizeof(float));
            ctx_pos_[slot] = p;
        }
    }

    const float * get_markov_state(llama_pos pos) const {
        if (!has_markov_context_ || pos < 0 || ctx_rows_ == 0) return nullptr;
        const size_t slot = static_cast<size_t>(pos) % ctx_rows_;
        return ctx_pos_[slot] == pos
                ? (ctx_embd_.data() + slot * static_cast<size_t>(n_embd_dec_)) : nullptr;
    }

    void draft_dspark(llama_token id_last, llama_pos pos0, int32_t max_draft,
                      std::vector<llama_token> & out_draft) {
        const float * state = has_markov_context_ ? get_markov_state(pos0 - 1) : nullptr;
        if (has_markov_context_ && !state) return;

        const int32_t n_draft = std::min(max_draft, max_draft_);
        const int32_t n_block_tokens = n_draft + (sample_from_anchor_ ? 0 : 1);
        if (n_block_tokens <= 0) return;
        if (static_cast<uint64_t>(pos0) + static_cast<uint64_t>(n_block_tokens) > llama_n_ctx_seq(ctx_dft_)) {
            return;
        }

        llama_batch_ext_clear(batch_);
        if (state) {
            block_state_.assign(
                    static_cast<size_t>(n_block_tokens) * static_cast<size_t>(n_embd_dec_), 0.0f);
            std::memcpy(block_state_.data(), state,
                        static_cast<size_t>(n_embd_dec_) * sizeof(float));
        }
        for (int32_t i = 0; i < n_block_tokens; ++i) {
            const llama_token tok = (i == 0) ? id_last : mask_token_id_;
            const int32_t idx = llama_batch_ext_add_token(batch_, 0, tok);
            const llama_pos pos_arr[4] = { pos0 + i, 0, 0, 0 };
            llama_batch_ext_set_pos(batch_, idx, pos_arr);
            llama_batch_ext_set_output_logits(batch_, idx, true);
            if (state) {
                llama_embd embd{};
                embd.data = block_state_.data()
                        + static_cast<size_t>(i) * static_cast<size_t>(n_embd_dec_);
                embd.n_rows = 1;
                embd.n_embd = static_cast<size_t>(n_embd_dec_);
                llama_batch_ext_set_embd_state(batch_, idx, embd);
            }
        }

        const int32_t rc = llama_process(ctx_dft_, LLAMA_PROCESS_TYPE_DECODE, batch_);
        if (rc != 0) {
#if defined(__ANDROID__)
            __android_log_print(ANDROID_LOG_WARN, "HanamiSpec",
                    "draft_dspark llama_process failed rc=%d pos0=%d n_block=%d",
                    rc, static_cast<int>(pos0), n_block_tokens);
#endif
            trim_kv(pos0);
            return;
        }

        const int32_t i_beg = sample_from_anchor_ ? 0 : 1;
        // Upstream llama.cpp stores DSpark per-slot confidence p in element 0 of each
        // n_embd_nextn-strided embeddings_nextn row.
        const float * conf = (has_confidence_head_ && conf_p_min_ > 0.0f && n_embd_nextn_ > 0)
                ? llama_get_embeddings_nextn(ctx_dft_) : nullptr;
        try {
            for (int32_t i = i_beg; i < n_block_tokens; ++i) {
                if (conf && conf[static_cast<size_t>(i) * static_cast<size_t>(n_embd_nextn_)] < conf_p_min_) {
                    break;
                }
                llama_token tok = backend_chain_
                        ? llama_get_sampled_token_ith(ctx_dft_, i)
                        : LLAMA_TOKEN_NULL;
                if (tok == LLAMA_TOKEN_NULL) {
                    tok = llama_sampler_sample(greedy_, ctx_dft_, i);
                }
                if (tok == LLAMA_TOKEN_NULL) break;
                out_draft.push_back(tok);
            }
        } catch (...) {
            out_draft.clear();
        }
        // CRITICAL (matches llama.cpp server-context.cpp:3933): remove temporary noise-block K/V
        // cells written at pos0..pos0+n_block_tokens-1 so ctx_dft_ retains only clean target features.
        trim_kv(pos0);
    }

    void draft_dflash(llama_token id_last, llama_pos pos0, int32_t max_draft,
                      std::vector<llama_token> & out_draft) {
        const int32_t n_draft = std::min(max_draft, max_draft_);
        const int32_t n_block_tokens = n_draft + 1;
        if (static_cast<uint64_t>(pos0) + static_cast<uint64_t>(n_block_tokens) > llama_n_ctx_seq(ctx_dft_)) {
            return;
        }
        llama_batch_ext_clear(batch_);
        for (int32_t i = 0; i < n_block_tokens; ++i) {
            const llama_token tok = (i == 0) ? id_last : mask_token_id_;
            const int32_t idx = llama_batch_ext_add_token(batch_, 0, tok);
            const llama_pos pos_arr[4] = { pos0 + i, 0, 0, 0 };
            llama_batch_ext_set_pos(batch_, idx, pos_arr);
            llama_batch_ext_set_output_logits(batch_, idx, i > 0);
        }
        const int32_t rc = llama_process(ctx_dft_, LLAMA_PROCESS_TYPE_DECODE, batch_);
        if (rc != 0) {
#if defined(__ANDROID__)
            __android_log_print(ANDROID_LOG_WARN, "HanamiSpec",
                    "draft_dflash llama_process failed rc=%d pos0=%d n_block=%d",
                    rc, static_cast<int>(pos0), n_block_tokens);
#endif
            trim_kv(pos0);
            return;
        }
        try {
            for (int32_t i = 1; i < n_block_tokens; ++i) {
                llama_token tok = backend_chain_
                        ? llama_get_sampled_token_ith(ctx_dft_, i)
                        : LLAMA_TOKEN_NULL;
                if (tok == LLAMA_TOKEN_NULL) {
                    tok = llama_sampler_sample(greedy_, ctx_dft_, i);
                }
                if (tok == LLAMA_TOKEN_NULL) break;
                out_draft.push_back(tok);
            }
        } catch (...) {
            out_draft.clear();
        }
        trim_kv(pos0);
    }

    void draft_dflash2(llama_token id_last, llama_pos pos0, int32_t max_draft,
                       std::vector<llama_token> & out_draft) {
        const int32_t n_draft = std::min(max_draft, max_draft_);
        const int32_t top_k = selector_top_k_;
        if (n_draft <= 0 || top_k <= 0 || n_embd_nextn_ <= 0) return;
        if (static_cast<int64_t>(top_k) * (static_cast<int64_t>(top_k) + 1) > n_embd_nextn_) {
            return;
        }
        const int32_t n_block_tokens = n_draft + 1;
        if (static_cast<uint64_t>(pos0) + static_cast<uint64_t>(n_block_tokens) > llama_n_ctx_seq(ctx_dft_)) {
            return;
        }
        llama_batch_ext_clear(batch_);
        for (int32_t i = 0; i < n_block_tokens; ++i) {
            const llama_token tok = (i == 0) ? id_last : mask_token_id_;
            const int32_t idx = llama_batch_ext_add_token(batch_, 0, tok);
            const llama_pos pos_arr[4] = { pos0 + i, 0, 0, 0 };
            llama_batch_ext_set_pos(batch_, idx, pos_arr);
            llama_batch_ext_set_output_logits(batch_, idx, false);
        }
        const int32_t rc = llama_process(ctx_dft_, LLAMA_PROCESS_TYPE_DECODE, batch_);
        if (rc != 0) {
#if defined(__ANDROID__)
            __android_log_print(ANDROID_LOG_WARN, "HanamiSpec",
                    "draft_dflash2 llama_process failed rc=%d pos0=%d n_block=%d",
                    rc, static_cast<int>(pos0), n_block_tokens);
#endif
            trim_kv(pos0);
            return;
        }
        const float * lattice = llama_get_embeddings_nextn(ctx_dft_);
        if (!lattice) {
            trim_kv(pos0);
            return;
        }
        try {
            int32_t predecessor = 0;
            for (int32_t i = 1; i < n_block_tokens; ++i) {
                const float * row = lattice + static_cast<size_t>(i) * static_cast<size_t>(n_embd_nextn_);
                const float * scores = row + top_k + static_cast<size_t>(predecessor) * static_cast<size_t>(top_k);
                predecessor = static_cast<int32_t>(std::distance(
                        scores, std::max_element(scores, scores + top_k)));
                if (conf_p_min_ > 0.0f) {
                    const float s_max = scores[predecessor];
                    float sum = 0.0f;
                    for (int32_t k = 0; k < top_k; ++k) {
                        sum += std::exp(scores[k] - s_max);
                    }
                    if (!(sum > 0.0f) || (1.0f / sum) < conf_p_min_) {
                        break;
                    }
                }
                out_draft.push_back(static_cast<llama_token>(row[predecessor]));
            }
        } catch (...) {
            out_draft.clear();
        }
        trim_kv(pos0);
    }

    void draft_simple(llama_token id_last, llama_pos pos0, int32_t max_draft,
                      std::vector<llama_token> & out_draft) {
        const int32_t n_draft = std::min(max_draft, max_draft_);
        if (n_draft <= 0 || pos0 < 0) return;
        llama_memory_t mem = llama_get_memory(ctx_dft_);
        if (!mem) return;

        // Trim any stale speculative tokens beyond pos0 - 1.
        const llama_pos cur_max = llama_memory_seq_pos_max(mem, 0);
        if (cur_max >= pos0) {
            llama_memory_seq_rm(mem, 0, pos0, -1);
        }

        // Sync missing committed tokens [cur_kv .. pos0 - 1] into ctx_dft.
        const llama_pos synced_max = llama_memory_seq_pos_max(mem, 0);
        llama_pos next_pos = (synced_max < 0) ? 0 : (synced_max + 1);
        const int32_t n_ubatch = std::max<int32_t>(1, static_cast<int32_t>(llama_n_ubatch(ctx_dft_)));
        while (next_pos < pos0 && static_cast<size_t>(next_pos) < simple_tokens_.size()) {
            const int32_t remaining = static_cast<int32_t>(
                    std::min<size_t>(static_cast<size_t>(pos0 - next_pos),
                                     simple_tokens_.size() - static_cast<size_t>(next_pos)));
            const int32_t chunk = std::min(remaining, n_ubatch);
            llama_batch_ext_clear(batch_);
            for (int32_t i = 0; i < chunk; ++i) {
                const int32_t idx = llama_batch_ext_add_token(
                        batch_, 0, simple_tokens_[static_cast<size_t>(next_pos + i)]);
                const llama_pos pos_arr[4] = { next_pos + i, 0, 0, 0 };
                llama_batch_ext_set_pos(batch_, idx, pos_arr);
                llama_batch_ext_set_output_logits(batch_, idx, false);
            }
            if (llama_process(ctx_dft_, LLAMA_PROCESS_TYPE_DECODE, batch_) != 0) {
                return;
            }
            next_pos += chunk;
        }

        // Now autoregressively sample n_draft tokens starting from id_last at pos0.
        const llama_vocab * vocab_dft = llama_model_get_vocab(llama_get_model(ctx_dft_));
        llama_token cur_tok = id_last;
        llama_pos cur_pos = pos0;
        for (int32_t i = 0; i < n_draft; ++i) {
            if (static_cast<uint64_t>(cur_pos) + 1u >= llama_n_ctx_seq(ctx_dft_)) break;
            llama_batch_ext_clear(batch_);
            const int32_t idx = llama_batch_ext_add_token(batch_, 0, cur_tok);
            const llama_pos pos_arr[4] = { cur_pos, 0, 0, 0 };
            llama_batch_ext_set_pos(batch_, idx, pos_arr);
            llama_batch_ext_set_output_logits(batch_, idx, true);
            if (llama_process(ctx_dft_, LLAMA_PROCESS_TYPE_DECODE, batch_) != 0) break;
            llama_token next_tok = LLAMA_TOKEN_NULL;
            try {
                next_tok = llama_sampler_sample(greedy_, ctx_dft_, 0);
            } catch (...) {
                break;
            }
            if (next_tok == LLAMA_TOKEN_NULL || (vocab_dft && llama_vocab_is_eog(vocab_dft, next_tok))) {
                break;
            }
            out_draft.push_back(next_tok);
            cur_tok = next_tok;
            cur_pos += 1;
        }
    }

    NeuralDraftKind kind_ = NeuralDraftKind::NONE;
    int32_t n_vocab_tgt_ = 0;
    std::string label_ = "none";
    llama_context * ctx_tgt_ = nullptr;
    llama_context * ctx_dft_ = nullptr;
    llama_batch_ext * batch_ = nullptr;
    llama_batch_ext * batch_inject_ = nullptr;
    llama_sampler * greedy_ = nullptr;
    llama_sampler * backend_chain_ = nullptr;
    size_t turn_drafted_ = 0;
    size_t turn_accepted_ = 0;
    size_t turn_calls_ = 0;
    size_t turn_non_empty_calls_ = 0;
    size_t turn_consecutive_empty_ = 0;
    bool turn_backoff_active_ = false;

    // DSpark / DFlash / DFlash2 metadata & buffers
    const int32_t * target_layer_ids_ = nullptr;
    uint32_t target_layer_ids_n_ = 0;
    int32_t n_embd_tgt_ = 0;
    int32_t n_embd_dec_ = 0;
    int32_t n_embd_nextn_ = 0;
    int32_t n_embd_enc_ = 0;
    int32_t selector_top_k_ = 0;
    int32_t block_size_ = 8;
    int32_t max_draft_ = 8;
    llama_pos synced_kv_pos_ = 0;
    llama_token mask_token_id_ = 0;
    bool causal_attn_ = false;
    bool sample_from_anchor_ = true;
    bool has_markov_context_ = false;
    bool has_confidence_head_ = false;
    bool use_dev_features_ = false;
    float conf_p_min_ = 0.0f;

    std::vector<float> features_buf_;
    size_t ctx_rows_ = 0;
    std::vector<float> ctx_embd_;
    std::vector<llama_pos> ctx_pos_;
    std::vector<float> block_state_;

    // Draft-Simple committed token mirror
    std::vector<llama_token> simple_tokens_;
};

} // namespace hanami::spec
