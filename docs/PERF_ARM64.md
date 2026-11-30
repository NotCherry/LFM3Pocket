# ARM64 decode performance — PocketPal / ChatterUI comparison

Owner report: the same LFM3 Q4_K_M GGUF ran at ~10+ tok/s decode in PocketPal AI
([llama.rn](https://github.com/mybigday/llama.rn)) and ChatterUI
([cui-llama.rn](https://github.com/Vali-98/cui-llama.rn)), but only ~4 tok/s in Hanami.

## What the peers do

| Setting | PocketPal (llama.rn) | ChatterUI (cui-llama.rn) | Hanami before | Hanami after |
| --- | --- | --- | --- | --- |
| CPU ISA | Runtime ladder; prefers `armv8.2-a+dotprod[+i8mm]` | Same ladder via cui-llama.rn | Baseline NEON (`GGML_NATIVE=OFF`, empty `GGML_CPU_ARM_ARCH`) | Single `arm64-v8a` `.so` with `GGML_CPU_ARM_ARCH=armv8.2-a+dotprod` |
| `-O3` | Always (`-O3 -DNDEBUG` on kernels) | Same | Debug APKs used NDK Debug/`-O0`/`-O2` | Append `-O3` for Debug/Release/RelWithDebInfo (no `CACHE FORCE`, no Debug `-DNDEBUG`) |
| OpenMP | Off for Android | Off | Off | Off (unchanged; llama.cpp android.md) |
| KleidiAI | Not required for CPU ladder | Not required | Off | Off (FetchContent breaks offline/F-Droid) |
| Threads default | 80% of cores if &gt;4 | `availableProcessors()` | Fixed 4 | Decode (`n_threads`): highest cluster only when 2 clusters (e.g. RMX2170 2+6→2); big+mid when ≥3 clusters; else PocketPal 80%. Batched prefill (`n_threads_batch`), when `n_threads >= 2`: every logical core if there are 4 or fewer, otherwise about 80% capped at 6, and never below the decode count. `ngram-mod` draft verification temporarily pins batch threads back to `n_threads` to avoid little-core barrier stalls |
| `n_batch` | 512 | 512 | 512 | ≤1024 when context allows |
| Flash attn | Off on Android CPU | Default / unset | llama.cpp AUTO | Explicit AUTO |
| mmap / mlock | mmap often false on Android; mlock false | mmap+mlock true | mmap AUTO, no mlock | Unchanged (no mlock; LMK policy) |
| Context lifetime | Kept live (KV reuse) | Kept live + optional session file | Freed every `generateUtf8` | Persistent text session + prefix `seq_rm` |

## Expected impact

| Change | Expected impact |
| --- | --- |
| `armv8.2-a+dotprod` | Primary decode win for Q4_K_M (DOTPROD GEMM). Reasoned: ~1.5–2.5× tg vs baseline NEON on modern phones — closes most of 4→10+ tok/s. |
| Debug `-O3` (append, no `-DNDEBUG`) | CI/Obtainium Debug APKs stop shipping under-optimized kernels; asserts stay on. ~10–30% if previously `-O0`/`-O2`. |
| KV / prefix reuse | Multi-turn chat stops re-prefilling the shared history each send. Large pp saving after turn 1; tg unchanged. |
| Topology decode threads + decoupled `n_threads_batch` | Avoid little-core oversubscription during single-token decode and `ngram-mod` draft verification on 2-cluster SoCs. Prompt prefill uses every core on a phone with 4 or fewer logical cores, otherwise about 80% capped at 6, and never fewer threads than decode. Explicit 1-thread mode stays single-threaded. |
| `n_batch` ≤1024 | Faster prompt processing; little effect on single-token decode. |
| Infer thread priority | Avoids occasional background nice; small/situational. |
| `ngram-mod` prompt lookup (ADR 0011) | Batches verified draft tokens (pinned to decode threads so little cores stay idle during verification); gain when chat repeats prompt/history n-grams. No second GGUF. Phone params: `n_match=16`, `n_max=12`. If hybrid memory cannot trim the prompt tail, that turn decodes sequentially. Settings speed test prints **sequential** and **ngram-mod** tg tok/s. |

## Before / after tok/s

- **Before (owner, physical arm64):** ~4 tok/s decode for LFM3 Q4_K_M.
- **Peer apps (owner):** 10+ tok/s decode, same weights.
- **After (reasoned):** ~8–12 tok/s decode on the same class of phone once DOTPROD + `-O3` land; multi-turn pp much lower wall time via KV reuse. Emulator x86_64 is not representative of arm64 DOTPROD — use Settings → **Run speed test** on device and copy the pp/tg report. **RMX2170 measured tok/s still pending** (owner device follow-up).

## Reproducibility

Still one `arm64-v8a` ABI, `GGML_NATIVE=OFF`, pinned NDK/CMake/llama.cpp commit. i8mm is intentionally omitted from the single binary so Snapdragon 720G-class SoCs (dotprod yes, i8mm no) keep working without a PocketPal-style multi-`.so` ladder.

Decision records: [`docs/adr/0001-arm64-dotprod-and-kv-residency.md`](adr/0001-arm64-dotprod-and-kv-residency.md),
[`docs/adr/0011-ngram-mod-prompt-lookup.md`](adr/0011-ngram-mod-prompt-lookup.md).
