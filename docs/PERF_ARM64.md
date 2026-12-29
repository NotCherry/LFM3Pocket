# ARM64 decode performance — PocketPal / ChatterUI comparison

Owner report: the same LFM3 Q4_K_M GGUF ran at ~10+ tok/s decode in PocketPal AI
([llama.rn](https://github.com/mybigday/llama.rn)) and ChatterUI
([cui-llama.rn](https://github.com/Vali-98/cui-llama.rn)), but only ~4 tok/s in Hanami.

## What the peers do

| Setting | PocketPal (llama.rn) | ChatterUI (cui-llama.rn) | Hanami before | Hanami after |
| --- | --- | --- | --- | --- |
| CPU ISA | Runtime ladder; prefers `armv8.2-a+fp16+dotprod[+i8mm]` | Same ladder via cui-llama.rn | Baseline NEON (`GGML_NATIVE=OFF`, empty `GGML_CPU_ARM_ARCH`) | Dynamic `GGML_BACKEND_DL` ladder on `arm64-v8a` ([ADR 0048](adr/0048-dynamic-arm64-cpu-variants.md)): `android_armv8.6_1` (`+fp16+dotprod+i8mm`) → `android_armv8.2_2` (`+fp16+dotprod`) → `android_armv8.0_1` (NEON fallback); excludes regressive SVE2 `android_armv9.0_1` (`llama.cpp#29884`) |
| `-O3` | Always (`-O3 -DNDEBUG` on kernels) | Same | Debug APKs used NDK Debug/`-O0`/`-O2` | Append `-O3` for Debug/Release/RelWithDebInfo (no `CACHE FORCE`, no Debug `-DNDEBUG`) |
| OpenMP | Off for Android | Off | Off | Off (unchanged; llama.cpp android.md) |
| KleidiAI | Not required for CPU ladder | Not required | Off | Offline-vendored Arm KleidiAI `v1.32.0` on NDK r29 / `llama.cpp b12927` ([ADR 0049](adr/0049-offline-arm-kleidiai.md), [ADR 0050](adr/0050-ndk-r29-and-llamacpp-b12927-toolchain.md): `scripts/fetch-kleidiai.sh` + SHA-256 + `FETCHCONTENT_SOURCE_DIR_KLEIDIAI`; runtime-gated via `AT_HWCAP`/`AT_HWCAP2`). On Android SME/SME2 SoCs, `init_kleidiai_context()` auto-enables SME (`Q8_0`/`F32` on base SME; `Q4_K`/`Q4_0`/`Q8_0`/`F16`/`F32` on SME2) and falls back to `SME thread cap=1` when `/sys/devices/system/cpu/cpu*/regs/identification/smidr_el1` is unreadable — `GGML_KLEIDIAI_SME=0` acts as an emergency kill switch. Physical on-device ON vs OFF tok/s, peak RSS, and SME/SME2 throughput measurements pending |
| Threads default | 80% of cores if &gt;4 | `availableProcessors()` | Fixed 4, no persistent threadpool | Persistent `ggml_threadpool`s attached with performance-descending `cpumask` + `strict_cpu` (so `nth < mask` always pins Prime/Big cores first). 3-tier classifier (MIDR → EAS `cpu_capacity` → `cpuinfo_max_freq`) over `/sys/devices/system/cpu/possible` (Java↔C++ parity-tested via shared vectors). **MIXED** SoCs (confirmed little cores, e.g. RMX2170 `2+6`, SD 8 Gen 1–3, Exynos 2400) pin both decode and prefill exclusively to performance cores (keeping little cores free for OS/UI). **ALL_BIG** SoCs (zero little cores, e.g. POCO X8 Pro Max `1+3+4`, Snapdragon 8 Elite `2+6`) pin decode to top 2 clusters (≥3 clusters) or 80% (2 clusters) and pin prefill to ~80% capped at 6 (leaving 2 cores free for Android UI while honoring explicit higher user overrides). `ngram-mod` draft verification binds `threadpool_batch = decode_pool` |
| `n_batch` / `n_ubatch` | 512 | 512 | 512 | ≤512 (`kMaxUbatchTokens`) when context allows |
| Flash attn | Off on Android CPU | Default / unset | llama.cpp AUTO | Explicit AUTO |
| mmap / mlock | mmap often false on Android; mlock false | mmap+mlock true | mmap AUTO, no mlock | Unchanged (no mlock; LMK policy) |
| Context lifetime | Kept live (KV reuse) | Kept live + optional session file | Freed every `generateUtf8` | Persistent text session + prefix `seq_rm` + bounded static system-prompt checkpoint for SWA-hybrid (LFM3) |
| GPU offload (Vulkan) | Optional (user toggle) | Optional | Off (not packaged) | Opt-in experimental `libggml-vulkan.so` plugin on `arm64-v8a` ([ADR 0051](adr/0051-opt-in-vulkan-gpu-backend.md)): default OFF in Advanced Settings, strict lazy `dlopen`, auto `GGML_VK_DISABLE_COOPMAT=1` on Arm Mali/Immortalis 32 KB shmem GPUs (`llama.cpp#30006`), automatic CPU fallback on load failure. Physical device Vulkan vs CPU measurements pending |

## Expected impact

| Change | Expected impact |
| --- | --- |
| Dynamic ARM64 CPU variants (`android_armv8.6_1` / `8.2_2` / `8.0_1`) | Unlocks `i8mm` (`smmla`, `q4_K_8x8_q8_K`) prefill wins on modern ARMv8.6/ARMv9 SoCs (avoiding the ~2× slower SVE2 variant `#29884`), keeps `fp16+dotprod` (`fmla v0.8h`, `sdot`) on RMX2170/SD 720G, and restores baseline ARMv8.0-A compatibility on legacy phones. |
| Debug `-O3` (append, no `-DNDEBUG`) | CI/Obtainium Debug APKs stop shipping under-optimized kernels; asserts stay on. ~10–30% if previously `-O0`/`-O2`. |
| Persistent pinned `ggml_threadpool`s | Eliminates per-token pool spawn/join overhead and prevents Android EAS from migrating decode or verification workers onto slow little cores. |
| KV / prefix reuse + SWA system-prompt checkpoint | Multi-turn chat skips shared-prefix prefill; a single ≤8 MB static system-prompt snapshot prevents LFM3 from collapsing to `kv=0 (cold)` after `<think>` or tool calls. |
| Topology decode threads + refined `n_threads_batch` | Avoids little-core oversubscription during single-token decode and `ngram-mod` draft verification on 2-cluster and ≥3-cluster SoCs, and avoids 3:1 little-core barrier stalls during prefill on 2-cluster SoCs with ≤2 big cores (e.g. 2+6 RMX2170). 4+4 and ≥3-cluster SoCs retain ~80% capped at 6 for prefill. Explicit 1-thread mode stays single-threaded. |
| `n_batch` / `n_ubatch` ≤512 | Keeps prefill scratch inside L2/L3 cache and cuts prefill RSS spike (`-39%` ΔRSS in host LFM3 hybrid synthetic benchmark: `n_ubatch=1024` vs `512`). |
| Infer thread priority | Avoids occasional background nice; small/situational. |
| Adaptive suffix + opt-in neural drafter ([ADR 0054](adr/0054-stacked-lossless-speculative-decoding.md), [ADR 0074](adr/0074-lfm3-dflash2-drafters-and-one-tap-download.md); replaces `ngram-mod` from [ADR 0011](adr/0011-ngram-mod-prompt-lookup.md)) | Batches verified draft tokens on the pinned decode threadpool; stays active during prose even when a literal tool-grammar trigger (`<tool_call>`) is configured, handing off cleanly to the GBNF sampler on trigger match (with re-prefill recovery if hybrid KV cannot partial-trim). Optional compatible draft GGUFs (`DFlash2` / `DSpark`) stack behind the suffix drafter with cost-aware backoff. Settings speed test prints **sequential** and speculative tg tok/s. |

## Before / after tok/s

- **Before (owner, physical RMX2170, v0.23.11 diagnostics):** 1137-token cold prefill `36.4 s` (`31.2 tok/s`, `thr=2/6`, `n_ubatch=1024`, `+240 MB` prefill RSS jump with `trim=5/10`), decode `6.9 tok/s` (`ngram-mod skipped(tool-grammar)`).
- **Peer apps (owner, same RMX2170 + GGUF):** ~10+ tok/s decode.
- **After (owner, physical RMX2170, v0.23.12 `Settings → Run speed test` after #365):**
  - `pp 512 tokens`: **`34.64 tok/s`** (`14,781 ms`, `threads=2`, `batch_threads=2`, `n_batch=512`, `context=8192`, `arm64-v8a +fp16+dotprod`) — **+11%** over 6 mixed threads (`31.2 tok/s`).
  - `tg 128 tokens (sequential)`: **`9.77 tok/s`** (`13,103 ms`) — **+41.6%** over v0.23.11 (`6.9 tok/s`), closing the gap to PocketPal/ChatterUI (~10 tok/s).
  - `tg 128 tokens (ngram-mod)`: **`8.44 tok/s`** (`15,166 ms`, `0.0%` accept on synthetic BOS prompt; real chat/edits with n-gram reuse accept higher).
- **TTFT & tool-loop follow-up (stability over cold tool TTFT):**
  - Descriptive tool schemas and explicit anti-hallucination guidance in [`LfmToolCatalog`](../app/src/main/java/com/notcherry/lfm3pocket/LfmToolCatalog.kt) are retained (over-aggressive prompt slimming in #368 caused LFM3 to fire `web_search` on `[Context: local time=...]` metadata for `"hi"`). Standalone EN/PL greetings without attachments bypass tool/search mode to use the short chat prompt (estimated ~1–2 s TTFT on RMX2170; pending on-device measurement).
  - Abortable background system-prompt pre-warm runs only when RAM headroom is comfortable, no recent memory trim occurred, and web search or workspace tools are active ([ADR 0001](adr/0001-arm64-dotprod-and-kv-residency.md)). On tight-RAM 6–8 GB devices like RMX2170 (~1.9 GB free post-load), this deliberately prioritizes stability (avoiding `TRIM_MEMORY_RUNNING_CRITICAL`) over cold Turn-1 tool-mode TTFT (which remains ~18–30 s without pre-warm).
  - In-flight multi-step tool traces preserve exact raw assistant tokens within a conservative budget so hybrid LFM3 KV extends cleanly across tool steps when reasoning is off or concise; long `AUTO`/`HIGH` reasoning steps deliberately fall back to cleaned tool markup to protect the mobile context ceiling ([ADR 0035](adr/0035-local-workspace-deferred-tools-pdf.md)).

## Multi-SoC ARM64 runtime matrix (PRs #374–#379)

| Target SoC / device class | Topology tier | CPU backend variant | KleidiAI / SME dispatch | Opt-in Vulkan GPU behavior |
| --- | --- | --- | --- | --- |
| **MediaTek Dimensity 9500s (`MT6991Z`, POCO X8 Pro Max, 1+3+4)** | `ALL_BIG` (0 little) | `android_armv8.6_1` (`fp16+dotprod+i8mm`) | KleidiAI `i8mm` active; `hw_sme=none` | Immortalis-G925 MC11 (32 KB shmem): auto `GGML_VK_DISABLE_COOPMAT=1` (`llama.cpp#30006`) |
| **Qualcomm Snapdragon 8 Elite (2+6)** | `ALL_BIG` (0 little) | `android_armv8.6_1` (`fp16+dotprod+i8mm`) | KleidiAI `i8mm` active; `hw_sme=none` | Adreno 830: coopmat enabled |
| **Qualcomm Snapdragon 8 Elite Gen 5 / Arm C1-series (SME/SME2)** | `ALL_BIG` / `MIXED` | `android_armv8.6_1` (`fp16+dotprod+i8mm`) | KleidiAI `i8mm` + runtime `AT_HWCAP2` SME/SME2 (`GGML_KLEIDIAI_SME=0` kill switch) | Adreno 840 / Mali-G1: vendor/shmem auto-detected |
| **Qualcomm Snapdragon 8 Gen 1–3 / Samsung Exynos 2400** | `MIXED` | `android_armv8.6_1` (`fp16+dotprod+i8mm`) | KleidiAI `i8mm` active | Adreno 7xx / Xclipse: coopmat enabled |
| **Google Tensor G3 / G4 (Pixel 8 / 9)** | `MIXED` | `android_armv8.6_1` (`fp16+dotprod+i8mm`) | KleidiAI `i8mm` active | Mali-G715 (32 KB shmem): auto `GGML_VK_DISABLE_COOPMAT=1` |
| **Qualcomm Snapdragon 720G (`RMX2170`, 2+6) / SD 845–865** | `MIXED` | `android_armv8.2_2` (`fp16+dotprod`) | KleidiAI `dotprod` active | Adreno 6xx: Vulkan 1.1+ supported (opt-in; CPU recommended on 6–8 GB RAM) |
| **Legacy ARMv8.0-A (Cortex-A53/A57/A72/A73)** | `MIXED` / uniform | `android_armv8.0_1` (baseline NEON) | KleidiAI compiled (inactive unless `asimddp` present) | Android 8–9 / Vulkan 1.0 fails fast to CPU (`vulkan-1.1-required`) |

## Measured Stage 1 CI APK footprint (`arm64-v8a` phone debug APK)

Measured directly from Stage 1 CI `Native size summary` (`assert-cpu-variants-in-apk.py`):

| Build configuration | Phone debug APK | `lib/arm64-v8a` total | Key native components |
| --- | --- | --- | --- |
| **CPU-only + KleidiAI (after #378, NDK r29 / `b12927`)** | **48.82 MB** | **34.37 MB** | `liblfm3pocket.so` 1.62 MB, `libllama.so` 4.32 MB, `libmtmd.so` 2.18 MB, 3 CPU variants 3.37 MB combined |
| **+ Opt-in Vulkan plugin (after #379, pinned Khronos `1.4.309`)** | **73.91 MB** | **59.46 MB** | Same CPU core + `libggml-vulkan.so` **25.07 MB** (uncompressed, 16 KB aligned, lazy `dlopen` only) |

## On-device benchmark capture protocol & tracking

To validate physical throughput, memory stability, and multimodal parity after PRs #374–#379, run **Settings → Advanced → Run speed test** and copy **Settings → Crash log → Copy** on each target device, recording:

1. **Runtime line** (`nativeBuildInfo`): active `cpu_backend`, `kleidiai`, `hw_sme`, `gpu_offload`, and thread counts (`thr=decode/batch`).
2. **Speed test metrics** (same GGUF + `ctx=4096` or `8192`): `pp 512` (tok/s), `tg 128 sequential` (tok/s), `tg 128 ngram-mod` (tok/s).
3. **Memory & thermal health:** post-load free RAM, peak app RSS, any `onTrimMemory` (`trim=5/10/15`) events, and warm-run stability (3 consecutive runs).
4. **Multimodal (`mmproj`) parity check (`llama.cpp#31104`):** run one real photo prompt and one Omni audio prompt with KleidiAI active (CPU) and with opt-in Vulkan ON to confirm coherent output with zero NaN/garbled vision or audio embeddings.
5. **Vulkan fallback check:** verify disabling GPU offload in Settings returns to pure CPU on the next model reload without restarting the app.

| Device / SoC | Mode | `pp 512` (tok/s) | `tg 128 seq` (tok/s) | `tg 128 ngram` (tok/s) | Peak RSS / trim | Status |
| --- | --- | --- | --- | --- | --- | --- |
| **RMX2170 (`SD 720G`, 2+6)** | Baseline v0.23.12 (`fp16+dotprod`, CPU) | 34.64 | 9.77 | 8.44 | ~1.9 GB free post-load | Measured (#365) |
| **RMX2170 (`SD 720G`, 2+6)** | Post-#379 (`8.2_2` + KleidiAI, CPU) | _Pending_ | _Pending_ | _Pending_ | _Pending_ | Pending on-device capture |
| **POCO X8 Pro Max (`MT6991Z`, 1+3+4)** | `8.6_1` + KleidiAI i8mm, CPU, 4 decode / 6 batch threads, `LFM3-Omni-2B-Q4_K_M` | 129.4 (pp512) | 27.1 | 25.6 (adaptive suffix, 20% accept on novel prose) | _not captured_ | Measured 2026-12-03 after the CPU-device-list fix (`--device none`); persistent pinned threadpools now attach |
| **POCO X8 Pro Max (`MT6991Z`, Immortalis-G925)** | Post-#379 (Opt-in Vulkan, `coopmat=off`) | 98.7 (`Q4_0`) / 55.6 (`Q4_K_M`) | 3.17 (`Q4_0`) / 18.23 (`Q4_K_M`) | 3.96 (`Q4_0`, 1.25x DSpark+suffix) | _not captured_ | Measured 2026-12-03/06; CPU+KleidiAI i8mm is 1.5x–9.2x faster on decode than Mali-G925 Vulkan |
| **Snapdragon 8 Elite / 8 Elite Gen 5** | Post-#379 (`8.6_1` + KleidiAI / SME2 vs Vulkan) | _Pending_ | _Pending_ | _Pending_ | _Pending_ | Pending on-device capture |

## Reproducibility

Still one universal `arm64-v8a` APK, `GGML_NATIVE=OFF`, pinned NDK/CMake/llama.cpp commit, SHA-256-pinned offline KleidiAI sources, and SHA-256-pinned Khronos Vulkan/SPIR-V headers. Dynamic `GGML_BACKEND_DL` loads the highest supported CPU variant (`android_armv8.6_1` → `8.2_2` → `8.0_1`) directly from the uncompressed 16 KB-aligned APK without network fetches or per-ISA APK splits, and lazily loads the opt-in `libggml-vulkan.so` plugin only when the user enables GPU offload.

Decision records: [`docs/adr/0001-arm64-dotprod-and-kv-residency.md`](adr/0001-arm64-dotprod-and-kv-residency.md),
[`docs/adr/0048-dynamic-arm64-cpu-variants.md`](adr/0048-dynamic-arm64-cpu-variants.md),
[`docs/adr/0049-offline-arm-kleidiai.md`](adr/0049-offline-arm-kleidiai.md),
[`docs/adr/0050-ndk-r29-and-llamacpp-b12927-toolchain.md`](adr/0050-ndk-r29-and-llamacpp-b12927-toolchain.md),
[`docs/adr/0051-opt-in-vulkan-gpu-backend.md`](adr/0051-opt-in-vulkan-gpu-backend.md),
[`docs/adr/0054-stacked-lossless-speculative-decoding.md`](adr/0054-stacked-lossless-speculative-decoding.md),
[`docs/adr/0074-lfm3-dflash2-drafters-and-one-tap-download.md`](adr/0074-lfm3-dflash2-drafters-and-one-tap-download.md) (supersedes `ngram-mod` in [`docs/adr/0011-ngram-mod-prompt-lookup.md`](adr/0011-ngram-mod-prompt-lookup.md)).

## Lossless speculative decoding (POCO X8 Pro Max, measured 2026-12-03 / 2026-12-06)

Same 512-token ChatML benchmark prompt, 128 generated tokens, CPU `android_armv8.6_1` + KleidiAI `i8mm`, 4 decode / 6 batch threads (`1×X925 + 3×X4` decode; adding 2×A720 at `threads=6` regressed DSpark+suffix from 35.3 to 27.3 tok/s due to heterogeneous barrier stalls). Output is 100% lossless: the target model verifies every drafted token. Note: `pp512` below is target-only prompt prefill; when a draft model is attached, `runBenchmarkUtf8` also prints `pp (+draft)` so draft feature-injection prefill overhead is directly visible.

| Target | Draft / Backend | pp512 tok/s (target-only) | Sequential tok/s | Speculative tok/s | Speedup | Accept |
|---|---|---:|---:|---:|---:|---|
| `LFM3-1.7B-QAD-Q4_0` | Adaptive Suffix only (~2 MB reusable tables, CPU) | 156.96 | 29.09 | **40.11** | **1.38x** | 71.4% (65/91) |
| `LFM3-1.7B-QAD-Q4_0` | `LFM3-1.7B-DSpark-Q8_0` (`n_max=4`, `conf=0.50`, breaker=1.4) + Suffix (CPU) | 156.27 | 29.21 | **39.63** | **1.36x** | 75.3% (61/81) |
| `LFM3-1.7B-QAD-Q4_0` | `LFM3-1.7B-DSpark-Q8_0` (`n_max=8`, no cutoff, CPU) | 156.88 | 29.26 | 24.96 | 0.85x | 31.8% (94/296; neural 32/208, suffix 62/88) |
| `LFM3-1.7B-QAD-Q4_0` | `LFM3-1.7B-DSpark-Q8_0` + Suffix (**Vulkan** Mali-G925 `coopmat=off`) | 98.73 | 3.17 | 3.96 | 1.25x | 72.6% (69/95) |
| `LFM3-Omni-2B-Q4_K_M` | Adaptive Suffix only (~2 MB reusable tables, CPU) | 129.36 | 27.07 | 25.59 | 0.95x | 20.0% (10/50, novel prose) |
| `LFM3-Omni-2B-Q4_K_M` | `LFM3-1.7B-DSpark-Q8_0` (mismatched, CPU + breaker) | 130.97 | 26.95 | 25.47 | 0.95x | 21.7% (10/46) |

Notes (see [ADR 0054](adr/0054-stacked-lossless-speculative-decoding.md)):
- **Adaptive Suffix (~2 MB reusable tables, no extra model weights)** is the fastest lossless default on 1.7B–2B models on mobile ARM64 CPU (up to 40.11 tok/s / 1.38x when referencing prompt/code/structured text). On unpredictable novel prose, short tiers (`n <= 4`) previously dipped to 0.95x; tightened exponential backoff (2 misses below 30% EWMA → 24..96 token cooldown) limits drag on low-acceptance prose.
- **When DSpark / neural drafting pays off:** Because a 345 MB Q8_0 sidecar plus a second `n_ctx` KV cache costs ~35% of a 1.0 GB 1.7B target's CPU bandwidth (and ~350+ MB extra RSS), DSpark+Suffix (1.36x) does not beat Adaptive Suffix alone (1.38x) on a fast 1.7B KleidiAI CPU target. Neural drafting stays strictly opt-in and primarily benefits bandwidth-bound GPU targets (Vulkan `Q4_0`: 1.25x) or larger 3B–8B models where target decode is much slower than the draft model; a per-turn cost-aware breaker (`>= 1.4` accepted tokens/call after 8 calls) hands back to Adaptive Suffix whenever overhead exceeds gain, and non-speculative turns skip draft feature injection completely.
