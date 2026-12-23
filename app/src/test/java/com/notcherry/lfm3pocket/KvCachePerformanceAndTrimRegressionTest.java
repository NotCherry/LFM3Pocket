package com.notcherry.lfm3pocket;

import static org.junit.Assert.*;

import android.content.ComponentCallbacks2;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Regression guards for multi-turn KV prefix reuse, hybrid LFM2/LFM3 kv_token_count/benchmark,
 * zero-overhead deferred literal grammar, and keep-loaded memory trim resilience.
 */
public final class KvCachePerformanceAndTrimRegressionTest {
    private static final class Queue implements Executor, ChatSession.Dispatcher {
        final List<Runnable> tasks = new ArrayList<>();
        @Override public void execute(Runnable task) { tasks.add(task); }
        @Override public void post(Runnable task, long delay) { tasks.add(task); }
        void drain() { while (!tasks.isEmpty()) tasks.remove(0).run(); }
    }

    private static final class CapturingEngine implements InferenceEngine {
        final Deque<String> replies = new ArrayDeque<>();
        final List<String> prompts = new ArrayList<>();
        final List<String> grammars = new ArrayList<>();
        @Override public long loadModel(String m, String p) { return 1L; }
        @Override public void unloadModel(long h) {}
        @Override public String generate(long h, String p, String media, int max, TokenSink sink) {
            return generateWithMediaAndGrammar(h, p, new String[0], max, null, null, sink);
        }
        @Override public String generateWithMediaAndGrammar(long h, String p, String[] media, int max,
                                                            String grammar, String trigger, TokenSink sink) {
            prompts.add(p);
            grammars.add(grammar);
            sink.onProgress("tokenize", 100, 4096);
            sink.onProgress("prefill", 100, 100);
            sink.onProgress("decode", 0, max);
            String reply = replies.isEmpty() ? "OK" : replies.removeFirst();
            for (int i = 0; i < reply.length(); i++) {
                sink.onToken(String.valueOf(reply.charAt(i)));
            }
            return null;
        }
        @Override public void stop() {}
        @Override public void resetStop() {}
    }

    private static ChatSession.ToolHost offlineToolHost() {
        return new ChatSession.ToolHost() {
            @Override public LfmToolCatalog.Capabilities capabilities(boolean useSearch, String ep) {
                return LfmToolCatalog.Capabilities.offlineDefaults();
            }
            @Override public Locale locale() { return Locale.US; }
            @Override public ToolRegistry registry() { return new ToolRegistry(); }
            @Override public boolean canAutoExecute(ToolRegistry.Request request) { return false; }
            @Override public AndroidActionExecutor.ActionResult executeReadOnly(ToolRegistry.Request request) {
                return new AndroidActionExecutor.ActionResult(false, "NOOP", "");
            }
            @Override public void proposeTool(ToolRegistry.Request request) {}
        };
    }

    @Test public void multiTurnToolPromptsStrictlyExtendPreviousPromptAndRawReply() {
        Queue worker = new Queue(), ui = new Queue();
        CapturingEngine engine = new CapturingEngine();
        // Leading space & trailing newline would break KV match if ThinkingSanitizer.trim() leaked into prompt.
        String rawReply1 = " Sure! I can help with that.\n";
        String rawReply2 = "Here is the second answer.";
        engine.replies.add(rawReply1);
        engine.replies.add(rawReply2);
        engine.replies.add("Third answer.");

        ChatSession session = new ChatSession(engine, worker, ui, () -> 1L,
                (ep, q) -> Collections.emptyList(), (t, s, g) -> {});
        session.setToolHost(offlineToolHost());

        assertTrue(session.submit("Set a timer for 5 minutes", "", "", false, "", 128));
        worker.drain(); ui.drain();
        assertTrue(session.submit("Follow up question", "", "", false, "", 128));
        worker.drain(); ui.drain();
        assertTrue(session.submit("Third question", "", "", false, "", 128));
        worker.drain(); ui.drain();

        assertEquals(3, engine.prompts.size());
        String p1 = engine.prompts.get(0);
        String p2 = engine.prompts.get(1);
        String p3 = engine.prompts.get(2);

        assertTrue("Tool request must engage tool catalog", p1.contains("<tools>"));
        assertFalse("Offline tool context must not emit web_search=off refusal cue",
                p1.contains("web_search=off"));
        assertNotNull("Tool turn should pass lazy grammar", engine.grammars.get(0));

        // Turn 2 must strictly extend Turn 1's prompt + exact raw reply so native KV reuse matches 100%.
        // (Turn 1 renders no ledger; the ledger suffix starts at Turn 2, #571.)
        assertTrue("Turn 2 prompt must preserve Turn 1's frozen [Context: ...] and raw reply.\nP1:\n"
                        + p1 + "\nP2:\n" + p2,
                p2.startsWith(p1 + rawReply1 + "<|im_end|>\n"));
        // From Turn 2 the request-ledger suffix (#571) is the documented
        // divergence point: everything before it (system, frozen context,
        // history incl. exact raw replies) stays a strict prefix for KV
        // reuse; the ledger block itself is re-prefilled each turn.
        int ledgerAt = p2.indexOf("<|im_start|>user\n[Internal memory");
        assertTrue("Turn 2 must render the ledger suffix", ledgerAt > 0);
        assertTrue("Turn 3 prompt must preserve Turn 2's prefix up to the ledger suffix.\nP2:\n"
                        + p2 + "\nP3:\n" + p3,
                p3.startsWith(p2.substring(0, ledgerAt)));
        assertTrue("Turn 3 history must keep Turn 2's exact raw reply",
                p3.contains(rawReply2 + "<|im_end|>"));

        // Visible UI snapshot must still show the clean trimmed reply.
        assertEquals("Sure! I can help with that.", session.snapshot().turns.get(1).text);
    }

    @Test public void casualOfflineChatSkipsToolPromptAndGrammarToEnableSpeculativeDecoding() {
        Queue worker = new Queue(), ui = new Queue();
        CapturingEngine engine = new CapturingEngine();
        String raw1 = "Hi! Nice to meet you too.";
        String raw2 = "Crispy fried chicken is great! Here is a simple recipe.";
        String raw3 = "To bake an apple pie, start with sliced apples and pastry dough.";
        engine.replies.add(raw1);
        engine.replies.add(raw2);
        engine.replies.add(raw3);

        ChatSession session = new ChatSession(engine, worker, ui, () -> 1L,
                (ep, q) -> Collections.emptyList(), (t, s, g) -> {});
        session.setToolHost(offlineToolHost());

        assertTrue(session.submit("ok hi nice to meet you", "", "", false, "", 128));
        worker.drain(); ui.drain();
        assertTrue(session.submit("so how about fired cholixken", "", "", false, "", 128));
        worker.drain(); ui.drain();
        assertTrue(session.submit("ok how to bake an apple pie", "", "", false, "", 128));
        worker.drain(); ui.drain();

        assertEquals(3, engine.prompts.size());
        for (int i = 0; i < 3; i++) {
            String p = engine.prompts.get(i);
            assertFalse("Casual turn " + i + " must not inject 500-token <tools> catalog",
                    p.contains("<tools>"));
            assertFalse("Casual turn " + i + " must not inject [Context:] metadata",
                    p.contains("[Context:"));
            assertNull("Casual turn " + i + " must pass null grammar so ngram-mod speculative decoding stays active",
                    engine.grammars.get(i));
        }
        assertTrue("Turn 2 must strictly extend Turn 1 for 100% KV reuse",
                engine.prompts.get(1).startsWith(engine.prompts.get(0) + raw1 + "<|im_end|>\n"));
        // Ledger suffix (#571) is the documented KV divergence point from
        // Turn 2 on; the prefix before it must stay strict.
        String p2 = engine.prompts.get(1);
        int ledgerAt = p2.indexOf("<|im_start|>user\n[Internal memory");
        assertTrue("Turn 2 must render the ledger suffix", ledgerAt > 0);
        assertTrue("Turn 3 must extend Turn 2 up to the ledger suffix",
                engine.prompts.get(2).startsWith(p2.substring(0, ledgerAt)));
        assertTrue("Turn 3 history must keep Turn 2's exact raw reply",
                engine.prompts.get(2).contains(raw2 + "<|im_end|>"));
    }

    @Test public void toolModeIntentGateAndTurnContextLineBehaveCleanly() {
        LfmToolCatalog.Capabilities offline = LfmToolCatalog.Capabilities.offlineDefaults();
        LfmToolCatalog.Capabilities workspace = new LfmToolCatalog.Capabilities(
                false, false, false, false, "", false, true, "Vault");
        LfmToolCatalog.Capabilities webOn = new LfmToolCatalog.Capabilities(
                true, false, false, false, "", false);

        assertFalse(LfmToolCatalog.shouldEngageToolMode("ok hi nice to meet you", false, offline));
        assertFalse(LfmToolCatalog.shouldEngageToolMode("so how about fired cholixken", false, offline));
        assertFalse(LfmToolCatalog.shouldEngageToolMode("how to make one", false, offline));
        assertFalse(LfmToolCatalog.shouldEngageToolMode("ok how to bake an apple pie", false, offline));
        assertFalse(LfmToolCatalog.shouldEngageToolMode("jak upiec szarlotkę", false, offline));
        assertFalse(LfmToolCatalog.shouldEngageToolMode("explain how speculative decoding works", false, offline));

        assertTrue(LfmToolCatalog.shouldEngageToolMode("Set a timer for 5 minutes", false, offline));
        assertTrue(LfmToolCatalog.shouldEngageToolMode("Ustaw minutnik na 5 minut", false, offline));
        assertTrue(LfmToolCatalog.shouldEngageToolMode("Schedule Dentist tomorrow at 15:00", false, offline));
        assertTrue(LfmToolCatalog.shouldEngageToolMode("What time is it?", false, offline));
        assertTrue(LfmToolCatalog.shouldEngageToolMode("Read my todo.md", false, workspace));
        assertTrue(LfmToolCatalog.shouldEngageToolMode("Latest news today", true, offline));
        assertTrue(LfmToolCatalog.shouldEngageToolMode("Latest news today", false, webOn));

        String offlineCtx = LfmToolCatalog.turnContextLine(java.time.ZonedDateTime.now(), offline);
        assertFalse("Offline context line must omit web_search=off", offlineCtx.contains("web_search=off"));
        String onlineCtx = LfmToolCatalog.turnContextLine(java.time.ZonedDateTime.now(), webOn);
        assertTrue("Online context line must include web_search=on", onlineCtx.contains("web_search=on"));
    }

    @Test public void modelRuntimeNeverPersistsTransientFdPath() {
        assertFalse(ModelRuntime.shouldPersistModelPath(null));
        assertFalse(ModelRuntime.shouldPersistModelPath(""));
        assertFalse(ModelRuntime.shouldPersistModelPath("/proc/self/fd/74"));
        assertTrue(ModelRuntime.shouldPersistModelPath(
                "/data/user/0/com.notcherry.lfm3pocket/files/models/lfm3.gguf"));
        assertTrue(ModelRuntime.shouldPersistModelPath(
                "content://com.android.externalstorage.documents/document/primary:lfm3.gguf"));
    }

    @Test public void thinkingBlocksStayExcludedFromSubsequentTurnPrompts() {
        Queue worker = new Queue(), ui = new Queue();
        CapturingEngine engine = new CapturingEngine();
        String longReasoning = "r".repeat(ChatSession.MAX_RAW_TRACE_STEP_CHARS + 32);
        engine.replies.add("<think>" + longReasoning + "</think>Clean visible answer");
        engine.replies.add("Second answer");

        ChatSession session = new ChatSession(engine, worker, ui, () -> 1L,
                (ep, q) -> Collections.emptyList(), (t, s, g) -> {});
        session.setToolHost(offlineToolHost());

        assertTrue(session.submit("First", "", "", false, "", 128));
        worker.drain(); ui.drain();
        assertTrue(session.submit("Second", "", "", false, "", 128));
        worker.drain(); ui.drain();

        String p2 = engine.prompts.get(1);
        assertFalse("Turn 2 prompt must exclude oversized <think> tags to protect n_ctx", p2.contains("<think>"));
        assertFalse("Turn 2 prompt must exclude oversized private reasoning", p2.contains(longReasoning));
        assertTrue("Turn 2 prompt must include cleaned answer", p2.contains("Clean visible answer"));
    }

    @Test public void progressSinkThrottlesResourceSamplingDuringTokenStreaming() {
        Queue worker = new Queue(), ui = new Queue();
        CapturingEngine engine = new CapturingEngine();
        // 60 single-char tokens streamed in one turn.
        StringBuilder longReply = new StringBuilder();
        for (int i = 0; i < 60; i++) longReply.append('a');
        engine.replies.add(longReply.toString());

        AtomicInteger sampleCalls = new AtomicInteger();
        ChatSession session = new ChatSession(engine, worker, ui, () -> 1L,
                (ep, q) -> Collections.emptyList(), (t, s, g) -> {});
        session.setTelemetry(new ProcessingTelemetry(), () -> {
            sampleCalls.incrementAndGet();
            return "RAM 3.0 GB free";
        });

        assertTrue(session.submit("Stream test", "", "", false, "", 128));
        worker.drain(); ui.drain();

        // Only stage transitions (tokenize, prefill start, decode start, finishSummary) should sample,
        // NOT every 12 tokens during tight decode.
        assertTrue("Expected <= 5 resource samples for 60-token turn, got " + sampleCalls.get(),
                sampleCalls.get() <= 5);
    }

    @Test public void routineAppSwitchesDoNotWipeKvAndKeepLoadedUsesTwoStageTrim() {
        // Routine app switch / lock screen / background LRU levels must NEVER wipe KV cache.
        assertFalse("TRIM_MEMORY_UI_HIDDEN must not wipe KV",
                ModelRuntime.shouldReleaseKvForTrim(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN));
        assertFalse("TRIM_MEMORY_BACKGROUND must not wipe KV",
                ModelRuntime.shouldReleaseKvForTrim(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND));
        assertFalse("TRIM_MEMORY_RUNNING_LOW must not wipe KV",
                ModelRuntime.shouldReleaseKvForTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW));

        // Real memory pressure releases KV.
        assertTrue(ModelRuntime.shouldReleaseKvForTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL));
        assertTrue(ModelRuntime.shouldReleaseKvForTrim(ComponentCallbacks2.TRIM_MEMORY_MODERATE));
        assertTrue(ModelRuntime.shouldReleaseKvForTrim(ComponentCallbacks2.TRIM_MEMORY_COMPLETE));

        // keepLoaded=true: first RUNNING_CRITICAL sheds KV without immediately unloading weights.
        assertFalse("First RUNNING_CRITICAL with keepLoaded=true should shed KV first",
                ModelRuntime.shouldEscalateTrimToUnload(
                        ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
                        true, true, false, 1024L, 100_000L, 0L));
        // OEM duplicate RUNNING_CRITICAL burst (<3s apart) with ample RAM does not immediately thrash-unload.
        assertFalse("Duplicate RUNNING_CRITICAL burst within 3s with ample RAM should be debounced",
                ModelRuntime.shouldEscalateTrimToUnload(
                        ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
                        true, true, false, 1182L, 100_950L, 100_000L));
        // Second RUNNING_CRITICAL after debounce window (within 60s) escalates to unload.
        assertTrue("Repeated RUNNING_CRITICAL within 60s should escalate to unload",
                ModelRuntime.shouldEscalateTrimToUnload(
                        ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
                        true, true, false, 1024L, 120_000L, 100_000L));
        // Kernel lowMemory always escalates.
        assertTrue("Kernel lowMemory must escalate to unload",
                ModelRuntime.shouldEscalateTrimToUnload(
                        ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
                        true, true, true, 200L, 100_000L, 0L));
        // OEM background TRIM_MEMORY_COMPLETE while FGS active with ample free RAM keeps weights.
        assertFalse("OEM TRIM_MEMORY_COMPLETE with active FGS and >=512MB free should keep weights",
                ModelRuntime.shouldEscalateTrimToUnload(
                        ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
                        true, true, false, 1200L, 100_000L, 0L));
        // TRIM_MEMORY_COMPLETE without FGS or with low free RAM unloads.
        assertTrue("TRIM_MEMORY_COMPLETE without FGS must unload",
                ModelRuntime.shouldEscalateTrimToUnload(
                        ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
                        true, false, false, 1200L, 100_000L, 0L));
        assertTrue("TRIM_MEMORY_COMPLETE with <512MB free must unload",
                ModelRuntime.shouldEscalateTrimToUnload(
                        ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
                        true, true, false, 300L, 100_000L, 0L));
        // keepLoaded=false always escalates on critical/complete.
        assertTrue(ModelRuntime.shouldEscalateTrimToUnload(
                ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
                false, true, false, 2000L, 100_000L, 0L));
    }

    @Test public void nativeHybridKvCountCheckpointsDeferredGrammarAndBenchmarkContractsHold() throws Exception {
        Path root = repoRoot();
        String spec = new String(Files.readAllBytes(root.resolve("app/src/main/cpp/speculative_decode.cpp")),
                StandardCharsets.UTF_8);
        String nat = new String(Files.readAllBytes(root.resolve("app/src/main/cpp/native.cpp")),
                StandardCharsets.UTF_8);

        int kvFnStart = spec.indexOf("size_t kv_token_count(");
        assertTrue("kv_token_count missing", kvFnStart >= 0);
        int kvFnEnd = spec.indexOf("\n}\n", kvFnStart);
        String kvBody = spec.substring(kvFnStart, kvFnEnd);
        assertTrue("kv_token_count must use mx + 1 for hybrid LFM2/LFM3 models",
                kvBody.contains("mx + 1"));
        assertFalse("kv_token_count must not use mx - mn + 1 (returns 1 on hybrid/recurrent models)",
                kvBody.contains("mx - mn + 1"));

        assertTrue("native.cpp must keep full physical ubatch size for fast prefill",
                nat.contains("ctx_params.n_ubatch = batch;"));
        assertTrue("native.cpp must cap ubatch via kMaxUbatchTokens = 512 to avoid mobile prefill RAM spikes",
                java.util.regex.Pattern.compile("kMaxUbatchTokens\\s*=\\s*512").matcher(nat).find());
        assertTrue("native.cpp must attach persistent ggml threadpools with big-core cpumask",
                nat.contains("llama_attach_threadpool") && nat.contains("tpp.cpumask") && nat.contains("tpp.strict_cpu"));
        int cpuDevStart = nat.indexOf("cpu_only_device_list()");
        assertTrue("cpu_only_device_list() missing from native.cpp", cpuDevStart >= 0);
        int cpuDevEnd = nat.indexOf("\n}\n", cpuDevStart);
        String cpuDevBody = nat.substring(cpuDevStart, cpuDevEnd);
        assertTrue("cpu_only_device_list must return { nullptr } (--device none) so persistent threadpools attach",
                cpuDevBody.contains("return { nullptr }")
                        && !cpuDevBody.contains("GGML_BACKEND_DEVICE_TYPE_CPU"));
        assertTrue("speculative_decode.cpp must stack AdaptiveSuffixDrafter with optional NeuralDrafter",
                spec.contains("AdaptiveSuffixDrafter") && spec.contains("NeuralDrafter"));
        assertTrue("native.cpp must bind pinned decode threadpool during ngram-mod draft verification",
                nat.contains("ScopedVerifyThreadpool"));
        assertTrue("native.cpp must guard partial checkpoints against SWA models like LFM3 and log skips",
                nat.contains("llama_model_n_swa") && nat.contains("kMaxSwaSystemCheckpointBytes")
                        && nat.contains("sys_ckpt_skip"));
        assertTrue("native.cpp must snapshot hybrid partial checkpoints",
                nat.contains("LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY"));
        assertTrue("native.cpp must defer literal lazy grammar until trigger appears",
                nat.contains("extract_literal_trigger"));
        assertTrue("native.cpp must run ngram-mod with deferred literal tool trigger handoff and recovery diagnostics",
                nat.contains("ngram_hit_tool_trigger") && spec.contains("hit_stop_trigger")
                        && spec.contains("handoff_needs_reprefill")
                        && nat.contains("spec_handoff_reprefill")
                        && nat.contains("spec_handoff_fail"));
        assertTrue("runBenchmarkUtf8 must enable recurrent rollback snapshots for ngram-mod",
                nat.contains("hanami::kNgramMaxDraft"));
        assertTrue("runBenchmarkUtf8 must keep pp/tg sequential output when speculative decode is unavailable",
                nat.contains("tg (speculative): unavailable"));
        assertTrue("native.cpp must expose abortable prewarmPrefixUtf8 matching run_generate_utf8 tokenization",
                nat.contains("NativeBridge_prewarmPrefixUtf8")
                        && nat.contains("state->cached_tokens.empty()")
                        && nat.contains("save_partial_checkpoint(state.get(), tokens.size(), /*is_system_boundary=*/true)"));

        String cmake = new String(Files.readAllBytes(root.resolve("app/src/main/cpp/CMakeLists.txt")),
                StandardCharsets.UTF_8);
        assertTrue("CMakeLists.txt must enable GGML_BACKEND_DL + curated ARM64 variants (ADR 0048)",
                cmake.contains("set(GGML_BACKEND_DL ON")
                        && cmake.contains("ggml-cpu-android_armv8.6_1")
                        && cmake.contains("ggml-cpu-android_armv8.2_2")
                        && cmake.contains("ggml-cpu-android_armv8.0_1"));
        String loader = new String(Files.readAllBytes(root.resolve("app/src/main/cpp/backend_loader.h")),
                StandardCharsets.UTF_8);
        assertTrue("backend_loader.h must probe i8mm -> dotprod+fp16 -> v8.0 in priority order",
                loader.contains("libggml-cpu-android_armv8.6_1.so")
                        && loader.contains("libggml-cpu-android_armv8.2_2.so")
                        && loader.contains("libggml-cpu-android_armv8.0_1.so"));
        assertFalse("backend_loader.h must never load regressive SVE2 android_armv9.0_1 (llama.cpp#29884)",
                loader.contains("libggml-cpu-android_armv9.0_1.so"));
    }

    @Test public void unconstrainedToolCallOutputAfterGrammarHandoffFallbackStillParsesCleanly() {
        // If grammar sampler replay throws during ngram-mod -> grammar handoff (spec_handoff_fail),
        // generation continues unconstrained. ModelToolBridge must still extract valid tool calls.
        String raw = "Checking your calendar.\n"
                + "<tool_call><function=create_event>"
                + "<parameter=title>Dentist</parameter>"
                + "<parameter=start>2026-12-02T14:00</parameter>"
                + "</function></tool_call>";
        ToolRegistry registry = new ToolRegistry();
        ToolRegistry.Parsed parsed = ModelToolBridge.parseFromAssistant(registry, raw);
        assertNotNull("Expected parsed tool call after unconstrained fallback", parsed);
        assertNotNull(parsed.request);
        assertEquals(ToolRegistry.Tool.CREATE_EVENT, parsed.request.tool);
    }

    @Test public void promptLookupToggleHandlesRapidDoubleToggleFailureRevertAndBusyGuard() {
        final InferenceSettings[] current = { new InferenceSettings(4096, 2, 512, false, ReasoningLevel.LOW, true) };
        final InferenceSettings[] configured = { current[0] };
        final boolean[] busy = { false };
        final boolean[] loaded = { true };
        final boolean[] checkboxState = { false };
        final String[] lastError = { "" };
        final List<String> statuses = new ArrayList<>();
        final List<InferenceSettings> queuedSaves = new ArrayList<>();
        final List<Runnable> queuedSuccess = new ArrayList<>();
        final List<java.util.function.Consumer<String>> queuedFailure = new ArrayList<>();

        InferenceSettingsSection.PromptLookupToggle toggle = new InferenceSettingsSection.PromptLookupToggle(
                () -> current[0],
                () -> busy[0],
                () -> loaded[0],
                () -> false,
                (settings, onSuccess, onFailure) -> {
                    queuedSaves.add(settings);
                    queuedSuccess.add(onSuccess);
                    queuedFailure.add(onFailure);
                },
                checked -> checkboxState[0] = checked,
                saved -> current[0] = saved,
                saved -> configured[0] = saved,
                () -> {},
                status -> statuses.add(status.toString()),
                err -> lastError[0] = err,
                failure -> "Settings were not saved: " + failure);

        // 1. Rapid off -> on -> off while first save is still in flight must NOT drop the second save.
        checkboxState[0] = true;
        toggle.onUserToggled(true);
        checkboxState[0] = false;
        toggle.onUserToggled(false);
        assertEquals("Both rapid toggles must be enqueued to DataStore", 2, queuedSaves.size());
        assertTrue(queuedSaves.get(0).promptLookup);
        assertFalse(queuedSaves.get(1).promptLookup);
        // Only promptLookup changed; other validated fields (including gpuOffload) stay intact.
        assertEquals(4096, queuedSaves.get(0).contextTokens);
        assertEquals(2, queuedSaves.get(0).threads);
        assertEquals(512, queuedSaves.get(0).maxTokens);
        assertEquals(ReasoningLevel.LOW, queuedSaves.get(0).reasoningLevel);
        assertTrue("PromptLookupToggle must preserve gpuOffload", queuedSaves.get(0).gpuOffload);
        assertTrue("PromptLookupToggle must preserve gpuOffload", queuedSaves.get(1).gpuOffload);

        // First save completes (stale seq) -> updates state in order without flashing stale status.
        queuedSuccess.get(0).run();
        assertTrue(current[0].promptLookup);
        assertTrue("Stale callback must not emit outdated status", statuses.isEmpty());
        // Second save completes -> final persisted & engine state matches checkbox (false).
        queuedSuccess.get(1).run();
        assertFalse(current[0].promptLookup);
        assertFalse(configured[0].promptLookup);
        assertTrue(configured[0].gpuOffload);
        assertFalse(checkboxState[0]);
        assertEquals(1, statuses.size());
        assertTrue(statuses.get(0).contains("Prompt lookup off"));
        assertTrue(statuses.get(0).contains("GPU offload on"));

        // 2. Save failure reverts checkbox to persisted state and shows error.
        queuedSaves.clear();
        queuedSuccess.clear();
        queuedFailure.clear();
        checkboxState[0] = true;
        toggle.onUserToggled(true);
        assertEquals(1, queuedFailure.size());
        queuedFailure.get(0).accept("disk full");
        assertFalse("Failed save must revert checkbox to persisted value", checkboxState[0]);
        assertFalse(current[0].promptLookup);
        assertTrue("Failed save must surface inline error", lastError[0].contains("disk full"));

        // 3. Busy or unloaded state reverts checkbox without calling store.
        queuedSaves.clear();
        busy[0] = true;
        checkboxState[0] = true;
        toggle.onUserToggled(true);
        assertTrue("Busy toggle must not save", queuedSaves.isEmpty());
        assertFalse("Busy toggle must revert checkbox", checkboxState[0]);

        busy[0] = false;
        loaded[0] = false;
        checkboxState[0] = true;
        toggle.onUserToggled(true);
        assertTrue("Unloaded toggle must not save", queuedSaves.isEmpty());
        assertFalse("Unloaded toggle must revert checkbox", checkboxState[0]);
    }

    @Test public void gpuOffloadTogglePreservesFieldsAndNativeEngineRoutesModelLoad() {
        final InferenceSettings[] current = { new InferenceSettings(8192, 4, 1024, true, ReasoningLevel.MEDIUM, false) };
        final InferenceSettings[] configured = { current[0] };
        final boolean[] busy = { false };
        final boolean[] loaded = { true };
        final boolean[] checkboxState = { false };
        final String[] lastError = { "" };
        final List<String> statuses = new ArrayList<>();
        final List<InferenceSettings> queuedSaves = new ArrayList<>();
        final List<Runnable> queuedSuccess = new ArrayList<>();
        final List<java.util.function.Consumer<String>> queuedFailure = new ArrayList<>();

        InferenceSettingsSection.BooleanSettingToggle gpuToggle = new InferenceSettingsSection.BooleanSettingToggle(
                () -> current[0],
                s -> s.gpuOffload,
                (cur, enabled) -> new InferenceSettings(
                        cur.contextTokens, cur.threads, cur.maxTokens,
                        cur.promptLookup, cur.reasoningLevel, enabled),
                () -> busy[0],
                () -> loaded[0],
                () -> false,
                (settings, onSuccess, onFailure) -> {
                    queuedSaves.add(settings);
                    queuedSuccess.add(onSuccess);
                    queuedFailure.add(onFailure);
                },
                checked -> checkboxState[0] = checked,
                saved -> current[0] = saved,
                saved -> configured[0] = saved,
                () -> {},
                status -> statuses.add(status.toString()),
                err -> lastError[0] = err,
                failure -> "Settings were not saved: " + failure);

        checkboxState[0] = true;
        gpuToggle.onUserToggled(true);
        assertEquals(1, queuedSaves.size());
        InferenceSettings saved = queuedSaves.get(0);
        assertTrue(saved.gpuOffload);
        assertEquals(8192, saved.contextTokens);
        assertEquals(4, saved.threads);
        assertEquals(1024, saved.maxTokens);
        assertTrue(saved.promptLookup);
        assertEquals(ReasoningLevel.MEDIUM, saved.reasoningLevel);

        queuedSuccess.get(0).run();
        assertTrue(current[0].gpuOffload);
        assertTrue(configured[0].gpuOffload);
        assertEquals(1, statuses.size());
        assertTrue(statuses.get(0).contains("GPU offload on"));

        // Failure reverts checkbox cleanly without clobbering persisted true state.
        queuedSaves.clear();
        queuedFailure.clear();
        checkboxState[0] = false;
        gpuToggle.onUserToggled(false);
        queuedFailure.get(0).accept("io error");
        assertTrue("Failed disable must revert checkbox back to true", checkboxState[0]);
        assertTrue(lastError[0].contains("io error"));

        // Verify NativeInferenceEngine routes loadModel -> loadCpu vs loadWithOptions(Vulkan) vs loadWithBackend(OpenCL).
        final List<String> calls = new ArrayList<>();
        java.io.File tempCache = new java.io.File(System.getProperty("java.io.tmpdir"),
                "hanami-opencl-cache-test-" + System.nanoTime());
        NativeInferenceEngine engine = new NativeInferenceEngine(new NativeInferenceEngine.ModelLoader() {
            @Override public boolean kernelsSupported() { return true; }
            @Override public long loadCpu(String modelPath, String projectorPath) {
                calls.add("cpu:" + modelPath);
                return 11L;
            }
            @Override public long loadWithOptions(String modelPath, String projectorPath, boolean gpuOffload) {
                calls.add("opts:" + gpuOffload + ":" + modelPath);
                return 22L;
            }
            @Override public long loadWithBackend(String modelPath, String projectorPath,
                                                  GpuBackend backend, String openClCacheDir) {
                calls.add("backend:" + backend.wireName() + ":" + modelPath + ":" + (openClCacheDir != null && !openClCacheDir.isEmpty()));
                return 33L;
            }
            @Override public long loadWithBackendAndFd(String modelPath, int modelFd, String projectorPath,
                                                       GpuBackend backend, String openClCacheDir) {
                calls.add("fd:" + modelFd + ":" + backend.wireName() + ":" + modelPath + ":"
                        + projectorPath + ":" + (openClCacheDir != null && !openClCacheDir.isEmpty()));
                return 44L;
            }
        }, tempCache);
        try {
            engine.configure(new InferenceSettings(4096, 4, 512, false, ReasoningLevel.AUTO, GpuBackend.OFF));
            assertEquals(11L, engine.loadModel("/models/a.gguf", ""));
            assertEquals(11L, engine.loadModel("/models/a.gguf", -1, ""));
            engine.configure(new InferenceSettings(4096, 4, 512, false, ReasoningLevel.AUTO, GpuBackend.VULKAN));
            assertEquals(22L, engine.loadModel("/models/a.gguf", ""));
            engine.configure(new InferenceSettings(4096, 4, 512, false, ReasoningLevel.AUTO, GpuBackend.OPENCL));
            assertEquals(33L, engine.loadModel("/models/a.gguf", ""));
            assertTrue("OpenCL load should create cache dir lazily", tempCache.isDirectory());

            engine.configure(new InferenceSettings(4096, 4, 512, false, ReasoningLevel.AUTO, GpuBackend.OFF));
            assertEquals(44L, engine.loadModel("/proc/self/fd/42", 42, "/tmp/proj.gguf"));
            engine.configure(new InferenceSettings(4096, 4, 512, false, ReasoningLevel.AUTO, GpuBackend.VULKAN));
            assertEquals(44L, engine.loadModel("/proc/self/fd/42", 42, ""));
            engine.configure(new InferenceSettings(4096, 4, 512, false, ReasoningLevel.AUTO, GpuBackend.OPENCL));
            assertEquals(44L, engine.loadModel("/proc/self/fd/42", 42, ""));

            assertEquals(7, calls.size());
            assertEquals("cpu:/models/a.gguf", calls.get(0));
            assertEquals("cpu:/models/a.gguf", calls.get(1));
            assertEquals("opts:true:/models/a.gguf", calls.get(2));
            assertEquals("backend:opencl:/models/a.gguf:true", calls.get(3));
            assertEquals("fd:42:off:/proc/self/fd/42:/tmp/proj.gguf:false", calls.get(4));
            assertEquals("fd:42:vulkan:/proc/self/fd/42::false", calls.get(5));
            assertEquals("fd:42:opencl:/proc/self/fd/42::true", calls.get(6));
        } finally {
            tempCache.delete();
        }

        // Verify GpuBackendSelector preserves validated fields, handles rapid switches, and rolls back on failure.
        final InferenceSettings[] selCurrent = {
                new InferenceSettings(8192, 4, 1024, true, ReasoningLevel.MEDIUM, GpuBackend.OFF)
        };
        final InferenceSettings[] selConfigured = { selCurrent[0] };
        final GpuBackend[] uiSelection = { GpuBackend.OFF };
        final String[] selError = { "" };
        final List<String> selStatuses = new ArrayList<>();
        final List<InferenceSettings> selSaves = new ArrayList<>();
        final List<Runnable> selSuccess = new ArrayList<>();
        final List<java.util.function.Consumer<String>> selFailure = new ArrayList<>();

        InferenceSettingsSection.GpuBackendSelector selector = new InferenceSettingsSection.GpuBackendSelector(
                () -> selCurrent[0],
                () -> false,
                () -> true,
                () -> false,
                (settings, onSuccess, onFailure) -> {
                    selSaves.add(settings);
                    selSuccess.add(onSuccess);
                    selFailure.add(onFailure);
                },
                selected -> uiSelection[0] = selected,
                nextSaved -> selCurrent[0] = nextSaved,
                nextSaved -> selConfigured[0] = nextSaved,
                () -> {},
                status -> selStatuses.add(status.toString()),
                err -> selError[0] = err,
                failure -> "Settings were not saved: " + failure);

        selector.onUserSelected(GpuBackend.OPENCL);
        assertEquals(GpuBackend.OPENCL, uiSelection[0]);
        assertEquals(1, selSaves.size());
        assertEquals(GpuBackend.OPENCL, selSaves.get(0).gpuBackend);
        assertTrue(selSaves.get(0).gpuOffload);
        assertEquals(8192, selSaves.get(0).contextTokens);
        assertEquals(ReasoningLevel.MEDIUM, selSaves.get(0).reasoningLevel);
        selSuccess.get(0).run();
        assertEquals(GpuBackend.OPENCL, selCurrent[0].gpuBackend);
        assertEquals(GpuBackend.OPENCL, selConfigured[0].gpuBackend);
        assertEquals(1, selStatuses.size());
        assertTrue(selStatuses.get(0).contains("GPU offload (Adreno OpenCL)"));

        // Failure reverts UI selection back to persisted OPENCL without corrupting state.
        selector.onUserSelected(GpuBackend.VULKAN);
        assertEquals(GpuBackend.VULKAN, uiSelection[0]);
        selFailure.get(1).accept("store error");
        assertEquals(GpuBackend.OPENCL, uiSelection[0]);
        assertTrue(selError[0].contains("store error"));

        // Persisted backend unavailable in the current build (e.g. OpenCL in F-Droid / Vulkan-only build)
        // must normalize to OFF in UI so a valid segmented button stays highlighted.
        assertEquals(GpuBackend.OFF,
                InferenceSettingsSection.normalizeDisplayGpuBackend(GpuBackend.OPENCL, true, false));
        assertEquals(GpuBackend.OFF,
                InferenceSettingsSection.normalizeDisplayGpuBackend(GpuBackend.VULKAN, false, false));
        assertEquals(GpuBackend.OPENCL,
                InferenceSettingsSection.normalizeDisplayGpuBackend(GpuBackend.OPENCL, true, true));
        assertEquals(GpuBackend.VULKAN,
                InferenceSettingsSection.normalizeDisplayGpuBackend(GpuBackend.VULKAN, true, false));
    }

    @Test public void backgroundPrewarmRespectsRamHeadroomTrimCooldownAndToolLikelihood() {
        // RMX2170 post-load (~1936 MB free) must skip speculative background KV prewarm so it does
        // not trigger TRIM_MEMORY_RUNNING_CRITICAL (trim=15) right after model load.
        assertFalse(ModelRuntime.shouldPrewarmSystemPrompt(false, 1936L, true, 50_000L, 0L));
        assertFalse(ModelRuntime.shouldPrewarmSystemPrompt(true, 4096L, true, 50_000L, 0L));
        assertFalse("Casual offline mode should not prewarm tool system prompt",
                ModelRuntime.shouldPrewarmSystemPrompt(false, 4096L, false, 50_000L, 0L));
        assertFalse("Recent trim within 60s must suppress prewarm",
                ModelRuntime.shouldPrewarmSystemPrompt(false, 4096L, true, 50_000L, 20_000L));
        assertTrue("High-RAM device with web/workspace tools and no recent trim may prewarm",
                ModelRuntime.shouldPrewarmSystemPrompt(false, 3200L, true, 90_000L, 20_000L));
    }

    @Test public void rawReplyForKvCachePreservesPromptPrefixAndBoundsThinking() {
        assertNull(ChatSession.rawReplyForKvCache("", ReasoningLevel.OFF));
        assertNull(ChatSession.rawReplyForKvCache(null, ReasoningLevel.AUTO));

        assertEquals("<think></think>Hello world.",
                ChatSession.rawReplyForKvCache("Hello world.", ReasoningLevel.OFF));
        assertEquals("Plain answer",
                ChatSession.rawReplyForKvCache("Plain answer", ReasoningLevel.AUTO));
        assertEquals("<think>plan</think>\nFinal answer",
                ChatSession.rawReplyForKvCache("<think>plan</think>\nFinal answer", ReasoningLevel.AUTO));
        assertEquals("<think>\nstep 1</think>\nDone.",
                ChatSession.rawReplyForKvCache("step 1</think>\nDone.", ReasoningLevel.LOW));
        assertEquals("<think>\nstep 1</think>\nDone.",
                ChatSession.rawReplyForKvCache("step 1</think>\nDone.", ReasoningLevel.MEDIUM));
        assertEquals("<think>\nstep 1</think>\nDone.",
                ChatSession.rawReplyForKvCache("step 1</think>\nDone.", ReasoningLevel.HIGH));

        // Reject control and tool-markup sequences that must never enter raw prompt history.
        assertNull(ChatSession.rawReplyForKvCache("bad <|im_end|> text", ReasoningLevel.AUTO));
        assertNull(ChatSession.rawReplyForKvCache("bad <__media__> text", ReasoningLevel.AUTO));
        assertNull(ChatSession.rawReplyForKvCache("<tool_call><function=x></function></tool_call>", ReasoningLevel.AUTO));
        assertNull(ChatSession.rawReplyForKvCache("bad <tool_response>x</tool_response>", ReasoningLevel.AUTO));

        // Oversized thinking traces drop raw KV retention to protect n_ctx.
        String longThink = "x".repeat(ChatSession.MAX_RAW_TRACE_STEP_CHARS + 10) + "</think>\nOk";
        assertNull(ChatSession.rawReplyForKvCache(longThink, ReasoningLevel.LOW));
        assertNull(ChatSession.rawReplyForKvCache("<think>" + longThink, ReasoningLevel.AUTO));
    }

    @Test public void multiTurnPromptsStrictlyExtendTurnOneKvPrefixAcrossReasoningLevels() {
        verifyMultiTurnKvPrefix(ReasoningLevel.OFF, "  Hello!  ");
        verifyMultiTurnKvPrefix(ReasoningLevel.AUTO, "<think>brief check</think>\nHello!");
        verifyMultiTurnKvPrefix(ReasoningLevel.LOW, "brief check</think>\nHello!");
    }

    private static void verifyMultiTurnKvPrefix(ReasoningLevel level, String rawReply) {
        List<Runnable> workerTasks = new ArrayList<>();
        List<Runnable> uiTasks = new ArrayList<>();
        List<String> prompts = new ArrayList<>();
        InferenceEngine engine = new InferenceEngine() {
            @Override public long loadModel(String p, String m) { return 1L; }
            @Override public void unloadModel(long h) {}
            @Override public void stop() {}
            @Override public void resetStop() {}
            @Override public String generate(long h, String prompt, String mediaPath, int maxTokens, TokenSink sink) {
                prompts.add(prompt);
                sink.onToken(prompts.size() == 1 ? rawReply : "Second reply.");
                return null;
            }
        };
        ChatSession session = new ChatSession(engine, workerTasks::add, (work, delayMs) -> uiTasks.add(work), () -> 1L,
                (endpoint, q) -> Collections.emptyList(), turn -> {}, path -> {}, (t, s, g) -> {}, snap -> {});
        session.setReasoningLevel(level);

        assertTrue(session.submit("Turn one", Collections.emptyList(), false, "", 128));
        while (!workerTasks.isEmpty()) workerTasks.remove(0).run();
        while (!uiTasks.isEmpty()) uiTasks.remove(0).run();

        assertTrue(session.submit("Turn two", Collections.emptyList(), false, "", 128));
        while (!workerTasks.isEmpty()) workerTasks.remove(0).run();
        while (!uiTasks.isEmpty()) uiTasks.remove(0).run();

        assertEquals(2, prompts.size());
        String expectedPrefix = prompts.get(0) + rawReply + "<|im_end|>\n";
        assertTrue("Turn 2 prompt for " + level + " must strictly extend Turn 1 KV prefix",
                prompts.get(1).startsWith(expectedPrefix));
    }

    @Test public void nativeRecoveryPathsRebuildSystemPromptCheckpoint() throws Exception {
        Path root = repoRoot();
        String nat = new String(Files.readAllBytes(root.resolve("app/src/main/cpp/native.cpp")),
                StandardCharsets.UTF_8);
        assertTrue("native.cpp should checkpoint system prompts >= 32 tokens",
                nat.contains("sys_end >= 32 && sys_end < seq.size()"));
        assertTrue("use_ngram fallback must rebuild system checkpoint",
                nat.contains("eval_with_sys_checkpoint(tokens, 0, /*feed_drafter=*/true, /*save_turn_ckpt=*/false)"));
        assertTrue("ngram_handoff_needs_reprefill must rebuild system checkpoint",
                nat.contains("eval_with_sys_checkpoint(full, 0, /*feed_drafter=*/false, /*save_turn_ckpt=*/false)"));
    }

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("settings.gradle"))) dir = dir.getParent();
        assertNotNull("settings.gradle", dir);
        return dir;
    }
}
