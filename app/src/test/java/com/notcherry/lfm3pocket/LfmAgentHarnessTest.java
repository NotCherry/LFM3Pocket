package com.notcherry.lfm3pocket;

import static org.junit.Assert.*;

import org.junit.Test;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.*;
import java.util.concurrent.Executor;

/** Unit tests for LFM3 native tool calling, multi-turn loop, web_search tool, and calendar fixes. */
public final class LfmAgentHarnessTest {
    private static final class Queue implements Executor, ChatSession.Dispatcher {
        final List<Runnable> tasks = new ArrayList<>();
        @Override public void execute(Runnable task) { tasks.add(task); }
        @Override public void post(Runnable task, long delay) { tasks.add(task); }
        void drain() { while (!tasks.isEmpty()) tasks.remove(0).run(); }
    }

    private static final class ScriptedEngine implements InferenceEngine {
        final Deque<String> replies = new ArrayDeque<>();
        final List<String> prompts = new ArrayList<>();
        @Override public long loadModel(String m, String p) { return 1L; }
        @Override public void unloadModel(long h) {}
        @Override public String generate(long h, String p, String media, int max, TokenSink sink) {
            return generateWithMedia(h, p, media == null ? new String[0] : new String[]{media}, max, sink);
        }
        @Override public String generateWithMedia(long h, String p, String[] media, int max, TokenSink sink) {
            prompts.add(p);
            String next = replies.isEmpty() ? "Fallback reply" : replies.removeFirst();
            sink.onToken(next);
            return null;
        }
        @Override public void stop() {}
        @Override public void resetStop() {}
    }

    @Test public void catalogIncludesWebSearchAndWeatherOnlyWhenEnabled() {
        LfmToolCatalog.Capabilities offline = LfmToolCatalog.Capabilities.offlineDefaults();
        String offPrompt = LfmToolCatalog.systemPrompt(offline, Locale.US);
        assertTrue(offPrompt.contains("<tools>"));
        assertTrue(offPrompt.contains("\"name\":\"create_event\""));
        assertTrue(offPrompt.contains("\"name\":\"set_timer\""));
        assertFalse(offPrompt.contains("\"name\":\"web_search\""));
        assertFalse(offPrompt.contains("\"name\":\"weather\""));

        LfmToolCatalog.Capabilities online = new LfmToolCatalog.Capabilities(
                true, true, true, true, "Personal", true, true, "Notes");
        String onPrompt = LfmToolCatalog.systemPrompt(online, new Locale("pl"));
        assertTrue(onPrompt.contains("\"name\":\"search_tools\""));
        assertTrue(onPrompt.contains("\"name\":\"web_search\""));
        assertTrue(onPrompt.contains("\"name\":\"fs_search\""));
        assertTrue(onPrompt.contains("\"name\":\"note_create\""));
        assertFalse("Deferred tools stay out of static prompt", onPrompt.contains("\"name\":\"weather\""));
        assertFalse("Deferred tools stay out of static prompt", onPrompt.contains("\"name\":\"list_notifications\""));
        assertTrue(onPrompt.contains("Polish"));

        LfmToolCatalog.SearchResult weatherFound = LfmToolCatalog.searchTools("pogoda weather", online, 5);
        assertTrue(weatherFound.formattedToolResponse.contains("<additional_tools>"));
        assertTrue(weatherFound.formattedToolResponse.contains("\"name\":\"weather\""));
        assertTrue(LfmToolCatalog.searchTools("notifications", online, 5)
                .formattedToolResponse.contains("\"name\":\"list_notifications\""));

        String ctx = LfmToolCatalog.turnContextLine(
                ZonedDateTime.of(2026, 11, 25, 11, 42, 0, 0, ZoneId.of("UTC")), online);
        assertTrue(ctx.contains("2026-11-25"));
        assertTrue(ctx.contains("calendar=Personal"));
        assertTrue(ctx.contains("workspace=Notes"));
        assertTrue(ctx.contains("web_search=on"));

        // Clear tool instructions and schemas must stay intact while bounded against prompt bloat.
        assertTrue("web_search schema must keep clear query description",
                onPrompt.contains("\"description\":\"Concise search query\""));
        assertTrue("System prompt must explicitly forbid tool/search calls on greetings",
                onPrompt.contains("greetings"));
        assertTrue("Offline tool system prompt should stay tightly bounded (< 2200 chars, got " + offPrompt.length() + ")",
                offPrompt.length() < 2200);
        // Budget raised 4150 -> 4320 for the language-priority and canary
        // rules (model gate prompt 15 / injection-note); still tightly bounded.
        assertTrue("Full workspace+web system prompt should stay tightly bounded (< 4320 chars, got " + onPrompt.length() + ")",
                onPrompt.length() < 4320);
        String staticPrefix = LfmToolCatalog.staticSystemPromptPrefix(online, new Locale("pl"));
        assertTrue(staticPrefix.startsWith("<|startoftext|><|im_start|>system\n"));
        assertTrue(staticPrefix.endsWith("\n<|im_end|>\n"));
        assertTrue(staticPrefix.contains(onPrompt));
    }

    @Test public void bridgeParsesLfm3XmlAndLfm2PythonicAndStripsMarkup() {
        ToolRegistry registry = new ToolRegistry();
        String xml = "Let me schedule that.\n<tool_call>\n<function=create_event>\n"
                + "<parameter=title>Dentist</parameter>\n"
                + "<parameter=start>2026-11-26T15:00</parameter>\n"
                + "</function>\n</tool_call>";
        ToolRegistry.Parsed parsedXml = ModelToolBridge.parseFromAssistant(registry, xml);
        assertNotNull(parsedXml);
        assertTrue(parsedXml.status + ": " + parsedXml.message, parsedXml.isValid());
        ToolRegistry.CreateEventRequest ev = (ToolRegistry.CreateEventRequest) parsedXml.request;
        assertEquals("Dentist", ev.title);
        assertEquals("", ev.calendarId);
        assertFalse(ev.allDay);
        assertEquals(3600L, ev.endEpochSec - ev.startEpochSec);
        assertEquals("Let me schedule that.", ModelToolBridge.stripToolCallMarkup(xml));

        String lfm2 = "<|tool_call_start|>[set_timer(seconds=90, label=\"Coffee\")]<|tool_call_end|>";
        ToolRegistry.Parsed parsedLfm2 = ModelToolBridge.parseFromAssistant(registry, lfm2);
        assertNotNull(parsedLfm2);
        assertTrue(parsedLfm2.isValid());
        ToolRegistry.TimerRequest timer = (ToolRegistry.TimerRequest) parsedLfm2.request;
        assertEquals(90, timer.seconds);
        assertEquals("Coffee", timer.label);
        assertEquals("", ModelToolBridge.stripToolCallMarkup(lfm2));
    }

    @Test public void dateOnlyCreateEventDefaultsToAllDayAndSnapsUtcMidnight() {
        ToolRegistry registry = new ToolRegistry();
        ToolRegistry.Parsed parsed = registry.parse(
                "{\"tool\":\"create_event\",\"arguments\":{\"title\":\"Holiday\",\"start\":\"2026-12-25\"}}");
        assertTrue(parsed.status + ": " + parsed.message, parsed.isValid());
        ToolRegistry.CreateEventRequest req = (ToolRegistry.CreateEventRequest) parsed.request;
        assertTrue(req.allDay);
        long[] snapped = AndroidCalendarGateway.snapAllDayUtcMidnight(req.startEpochSec, req.endEpochSec);
        assertEquals(0L, snapped[0] % 86400L);
        assertEquals(0L, snapped[1] % 86400L);
        assertTrue(snapped[1] - snapped[0] >= 86400L);
    }

    @Test public void calendarDisplayFormatIsHumanFriendlyAndStripsUntrustedMarker() {
        ToolRegistry registry = new ToolRegistry();
        ToolRegistry.Request req = registry.parse(
                "{\"tool\":\"create_event\",\"arguments\":{\"title\":\"Dentist\",\"start\":\"2026-11-26T15:00\"}}").request;
        String display = ToolCoordinator.formatForDisplay(req, "Personal");
        assertTrue(display.contains("Create calendar event"));
        assertTrue(display.contains("Title: Dentist"));
        assertTrue(display.contains("Calendar: Personal"));
        assertFalse("Should not show raw epoch keys", display.contains("start_epoch_sec"));
        assertFalse("Should not show empty optional fields", display.contains("Location:"));
        assertEquals("created event_id=42 title=\"Dentist\"",
                ToolCoordinator.stripUntrustedPrefix("UNTRUSTED_CALENDAR created event_id=42 title=\"Dentist\""));
    }

    @Test public void webSearchNormalizesEndpointAndExecutesWhenEnabled() {
        assertEquals("https://searx.example.org/search", WebSearch.normalizeEndpoint("https://searx.example.org"));
        assertEquals("https://searx.example.org/search", WebSearch.normalizeEndpoint("https://searx.example.org/"));
        assertEquals("https://searx.example.org/search", WebSearch.normalizeEndpoint("https://searx.example.org/search"));
        assertEquals("https://searx.example.org/api/search", WebSearch.normalizeEndpoint("https://searx.example.org/api/search"));

        BuiltinToolsExecutor off = new BuiltinToolsExecutor(() -> false, url -> "", () -> false,
                () -> "https://searx.example.org/search", (ep, q, r) -> Collections.emptyList());
        assertEquals("WEB_SEARCH_DISABLED", off.execute("web_search", Collections.singletonMap("query", "news")).status);

        BuiltinToolsExecutor on = new BuiltinToolsExecutor(() -> false, url -> "", () -> true,
                () -> "https://searx.example.org", (ep, q, r) -> Collections.singletonList(
                        new WebSearch.Source("Example News", "Headline snippet", "https://news.example/1")));
        AndroidActionExecutor.ActionResult res = on.execute("web_search", Collections.singletonMap("query", "news"));
        assertTrue(res.succeeded);
        assertTrue(res.message.startsWith("UNTRUSTED_WEB_SEARCH"));
        assertTrue(res.message.contains("Example News"));
    }

    @Test public void legacySearchExceptionIsSurfacedInCompletionStatus() {
        Queue worker = new Queue(), ui = new Queue();
        ScriptedEngine engine = new ScriptedEngine();
        engine.replies.add("Offline fallback answer.");
        String[] status = {""};
        ChatSession session = new ChatSession(engine, worker, ui, () -> 1L,
                (endpoint, q) -> { throw new Exception("SearXNG returned HTTP 403 (ensure JSON format is enabled)"); },
                (text, s, running) -> status[0] = s);
        assertTrue(session.submit("latest news", "", "", true, "https://searx.example/search", 64));
        worker.drain(); ui.drain();
        assertTrue("Search error must be visible in status: " + status[0],
                status[0].contains("HTTP 403"));
    }

    @Test public void agentLoopAutoExecutesWebSearchAndAttachesClickableSources() {
        Queue worker = new Queue(), ui = new Queue();
        ScriptedEngine engine = new ScriptedEngine();
        engine.replies.add("<tool_call>\n<function=web_search>\n<parameter=query>Liquid AI LFM3</parameter>\n</function>\n</tool_call>");
        engine.replies.add("LFM3 is Liquid AI's latest edge model family [1].");
        List<String> searchedQueries = new ArrayList<>();
        ChatSession session = new ChatSession(engine, worker, ui, () -> 1L,
                (endpoint, q) -> {
                    searchedQueries.add(q);
                    return Collections.singletonList(new WebSearch.Source(
                            "Liquid AI LFM3", "New on-device backbone", "https://liquid.ai/lfm3"));
                },
                (text, s, running) -> {});
        session.setToolHost(new ChatSession.ToolHost() {
            @Override public LfmToolCatalog.Capabilities capabilities(boolean useSearch, String ep) {
                return new LfmToolCatalog.Capabilities(useSearch, false, false, false, "", false);
            }
            @Override public Locale locale() { return Locale.US; }
            @Override public ToolRegistry registry() { return new ToolRegistry(); }
            @Override public boolean canAutoExecute(ToolRegistry.Request req) {
                return req.tool == ToolRegistry.Tool.WEB_SEARCH;
            }
            @Override public AndroidActionExecutor.ActionResult executeReadOnly(ToolRegistry.Request req) {
                return new AndroidActionExecutor.ActionResult(false, "UNUSED", "");
            }
            @Override public void proposeTool(ToolRegistry.Request req) {
                fail("web_search should auto-execute");
            }
        });

        assertTrue(session.submit("Tell me about LFM3", "", "", true, "https://searx.example/search", 128));
        worker.drain(); ui.drain();

        assertEquals(2, engine.prompts.size());
        assertTrue(engine.prompts.get(0).contains("\"name\":\"web_search\""));
        assertTrue(engine.prompts.get(1).contains("<tool_response>"));
        assertTrue(engine.prompts.get(1).contains("New on-device backbone"));
        assertEquals(Collections.singletonList("Liquid AI LFM3"), searchedQueries);
        ChatSnapshot.Turn reply = session.snapshot().turns.get(1);
        assertEquals("LFM3 is Liquid AI's latest edge model family [1].", reply.text);
        assertEquals(1, reply.sources.size());
        assertEquals("https://liquid.ai/lfm3", reply.sources.get(0).url);
    }

    @Test public void agentLoopSelfCorrectsInvalidCallAndProposesCalendarEventCleanly() {
        Queue worker = new Queue(), ui = new Queue();
        ScriptedEngine engine = new ScriptedEngine();
        // First attempt misses required title; second fixes it.
        engine.replies.add("<tool_call><function=create_event><parameter=title></parameter><parameter=start>2026-11-26T15:00</parameter></function></tool_call>");
        engine.replies.add("<tool_call><function=create_event><parameter=title>Dentist</parameter><parameter=start>2026-11-26T15:00</parameter></function></tool_call>");
        List<ToolRegistry.Request> proposed = new ArrayList<>();
        ChatSession session = new ChatSession(engine, worker, ui, () -> 1L,
                (endpoint, q) -> Collections.emptyList(), (text, s, running) -> {});
        session.setToolHost(new ChatSession.ToolHost() {
            @Override public LfmToolCatalog.Capabilities capabilities(boolean useSearch, String ep) {
                return new LfmToolCatalog.Capabilities(false, false, true, true, "Personal", false);
            }
            @Override public Locale locale() { return Locale.US; }
            @Override public ToolRegistry registry() { return new ToolRegistry(); }
            @Override public boolean canAutoExecute(ToolRegistry.Request req) { return false; }
            @Override public AndroidActionExecutor.ActionResult executeReadOnly(ToolRegistry.Request req) {
                return new AndroidActionExecutor.ActionResult(false, "UNUSED", "");
            }
            @Override public void proposeTool(ToolRegistry.Request req) { proposed.add(req); }
        });

        assertTrue(session.submit("Schedule Dentist tomorrow at 15:00", "", "", false, "", 128));
        worker.drain(); ui.drain();

        assertEquals(2, engine.prompts.size());
        assertTrue("Retry prompt must include validation error", engine.prompts.get(1).contains("Error:"));
        assertEquals(1, proposed.size());
        assertEquals(ToolRegistry.Tool.CREATE_EVENT, proposed.get(0).tool);
        String visible = session.snapshot().turns.get(1).text;
        assertFalse("Visible chat bubble must not contain raw XML", visible.contains("<tool_call>"));
        assertFalse("Pending approval must not duplicate the card in the transcript",
                visible.contains("Action ready"));
        assertFalse(visible.contains("Review and approve above"));
        assertEquals(1, session.snapshot().turns.get(1).toolCalls.size());
        assertTrue(session.snapshot().turns.get(1).toolCalls.get(0).pending);
    }

    @Test public void immediatePermissionDeniedOutcomeHandlesInFlightRaceAndAppendsToProse() {
        Queue worker = new Queue(), ui = new Queue();
        ScriptedEngine engine = new ScriptedEngine();
        // Turn 1: regular assistant turn (must NOT be polluted by Turn 2's tool outcome race).
        engine.replies.add("Hello! How can I help?");
        // Turn 2: prose followed by a create_event tool call that is immediately PERMISSION_DENIED.
        engine.replies.add("Sure, creating the event now.<tool_call><function=create_event><parameter=title>Meeting</parameter><parameter=start>2026-12-01T15:00</parameter></function></tool_call>");
        ToolCoordinator coordinator = new ToolCoordinator(
                req -> new AndroidActionExecutor.ActionResult(true, "EXECUTED", "ok"),
                new ToolCoordinator.PermissionPolicy() {
                    @Override public boolean allowed(ToolRegistry.Request req) { return false; }
                    @Override public String denialMessage(ToolRegistry.Request req) {
                        return "Pick a calendar in Settings before changing events.";
                    }
                },
                () -> 1_000L);
        ChatSession session = new ChatSession(engine, worker, ui, () -> 1L,
                (endpoint, q) -> Collections.emptyList(), (text, s, running) -> {});
        List<ToolCoordinator.Outcome> outcomes = new ArrayList<>();
        session.setToolHost(new ChatSession.ToolHost() {
            @Override public LfmToolCatalog.Capabilities capabilities(boolean useSearch, String ep) {
                return new LfmToolCatalog.Capabilities(false, false, true, true, "", false);
            }
            @Override public Locale locale() { return Locale.US; }
            @Override public ToolRegistry registry() { return new ToolRegistry(); }
            @Override public boolean canAutoExecute(ToolRegistry.Request req) { return false; }
            @Override public AndroidActionExecutor.ActionResult executeReadOnly(ToolRegistry.Request req) {
                return new AndroidActionExecutor.ActionResult(false, "UNUSED", "");
            }
            @Override public void proposeTool(ToolRegistry.Request req) {}
            @Override public ToolCoordinator.Outcome proposeToolWithOutcome(ToolRegistry.Request req, boolean tainted) {
                ToolCoordinator.Outcome out = coordinator.propose(req, ToolCoordinator.Source.MODEL_PROPOSAL);
                outcomes.add(out);
                // Simulate real ModelRuntime race: main-thread ToolOutcomePresenter runs
                // recordCompletedToolCall BEFORE proposeToolWithOutcome even returns to worker.
                session.recordCompletedToolCall(new ChatSnapshot.ToolCall(
                        UUID.randomUUID().toString(),
                        ToolCoordinator.wireName(req),
                        ToolCoordinator.title(req),
                        ToolCoordinator.compactSummary(req),
                        McpClient.toCompactJson(req.arguments),
                        out.result.status,
                        ToolCoordinator.stripUntrustedPrefix(out.result.message),
                        false, false, false, 0L));
                return out;
            }
        });

        assertTrue(session.submit("Hi", "", "", false, "", 128));
        worker.drain();
        ui.drain();
        assertTrue(session.submit("Create a meeting at 15:00", "", "", false, "", 128));
        worker.drain();
        ui.drain();

        assertEquals(1, outcomes.size());
        assertEquals("PERMISSION_DENIED", outcomes.get(0).status);
        ChatSnapshot.Turn turn1Assistant = session.snapshot().turns.get(1);
        assertTrue("In-flight replay race must NOT append tool calls onto previous assistant turn",
                turn1Assistant.toolCalls.isEmpty());

        ChatSnapshot.Turn reply = session.snapshot().turns.get(3);
        assertFalse("Permission-denied turn must not tell user to approve above",
                reply.text.contains("Review and approve above"));
        assertTrue("Prose must be preserved alongside denial detail",
                reply.text.contains("Sure, creating the event now."));
        assertTrue("Assistant reply must append the permission block even when model emitted prose",
                reply.text.contains("Create calendar event: Pick a calendar in Settings"));
        assertEquals("In-flight replay + worker update must produce exactly 1 tool call",
                1, reply.toolCalls.size());
        ChatSnapshot.ToolCall call = reply.toolCalls.get(0);
        assertFalse("Permission-denied tool call must not remain pending", call.pending);
        assertFalse(call.succeeded);
        assertEquals("PERMISSION_DENIED", call.status);
        assertTrue(call.resultText.contains("Pick a calendar in Settings"));
        assertFalse(call.resultText.contains("Awaiting user approval"));
    }

    @Test public void distinctNonEmptyToolCallIdsAreNeverMergedOnSameAssistantTurn() {
        Queue worker = new Queue(), ui = new Queue();
        ScriptedEngine engine = new ScriptedEngine();
        engine.replies.add("Ready.");
        ChatSession session = new ChatSession(engine, worker, ui, () -> 1L,
                (endpoint, q) -> Collections.emptyList(), (text, s, running) -> {});
        assertTrue(session.submit("Hello", "", "", false, "", 64));
        worker.drain();
        ui.drain();

        // Two independent USER_ACTION calls with identical toolName, status, and argumentsJson
        // but distinct non-empty IDs must remain two distinct rows.
        session.recordCompletedToolCall(new ChatSnapshot.ToolCall(
                "action-1", "flashlight", "Flashlight", "on", "{\"enabled\":true}",
                "EXECUTED", "Flashlight turned on", false, false, true, 5L));
        session.recordCompletedToolCall(new ChatSnapshot.ToolCall(
                "action-2", "flashlight", "Flashlight", "on", "{\"enabled\":true}",
                "EXECUTED", "Flashlight turned on", false, false, true, 6L));

        ChatSnapshot.Turn reply = session.snapshot().turns.get(1);
        assertEquals("Distinct non-empty IDs must not be collapsed into one row",
                2, reply.toolCalls.size());
        assertEquals("action-1", reply.toolCalls.get(0).id);
        assertEquals("action-2", reply.toolCalls.get(1).id);
    }

    @Test public void recordCompletedToolCallBeforeFinishUpdatesActiveTurnInPlace() {
        Queue worker = new Queue(), ui = new Queue();
        ScriptedEngine engine = new ScriptedEngine();
        engine.replies.add("<tool_call><function=create_event><parameter=title>Dentist</parameter><parameter=start>2026-12-01T15:00</parameter></function></tool_call>");
        ToolCoordinator coordinator = new ToolCoordinator(
                req -> new AndroidActionExecutor.ActionResult(true, "EXECUTED", "Created"),
                req -> true, () -> 1_000L);
        ChatSession session = new ChatSession(engine, worker, ui, () -> 1L,
                (endpoint, q) -> Collections.emptyList(), (text, s, running) -> {});
        List<ToolCoordinator.Outcome> outcomes = new ArrayList<>();
        session.setToolHost(new ChatSession.ToolHost() {
            @Override public LfmToolCatalog.Capabilities capabilities(boolean useSearch, String ep) {
                return new LfmToolCatalog.Capabilities(false, false, true, true, "Personal", false);
            }
            @Override public Locale locale() { return Locale.US; }
            @Override public ToolRegistry registry() { return new ToolRegistry(); }
            @Override public boolean canAutoExecute(ToolRegistry.Request req) { return false; }
            @Override public AndroidActionExecutor.ActionResult executeReadOnly(ToolRegistry.Request req) {
                return new AndroidActionExecutor.ActionResult(false, "UNUSED", "");
            }
            @Override public void proposeTool(ToolRegistry.Request req) {}
            @Override public ToolCoordinator.Outcome proposeToolWithOutcome(ToolRegistry.Request req, boolean tainted) {
                ToolCoordinator.Outcome out = coordinator.propose(req, ToolCoordinator.Source.MODEL_PROPOSAL);
                outcomes.add(out);
                return out;
            }
        });

        assertTrue(session.submit("Schedule Dentist at 15:00", "", "", false, "", 128));
        // Drain worker only — finish() is still queued on ui, so active turn is still live.
        worker.drain();
        assertEquals(1, outcomes.size());
        ToolCoordinator.Proposal proposal = outcomes.get(0).proposal;
        assertNotNull(proposal);

        // Outcome arrives before finish() runs on the UI queue.
        session.recordCompletedToolCall(new ChatSnapshot.ToolCall(
                proposal.id,
                ToolCoordinator.wireName(proposal.request),
                ToolCoordinator.title(proposal.request),
                ToolCoordinator.compactSummary(proposal.request),
                McpClient.toCompactJson(proposal.request.arguments),
                "DECLINED",
                "Declined by user",
                false, false, false, 0L));

        ui.drain();
        ChatSnapshot.Turn reply = session.snapshot().turns.get(1);
        assertEquals(1, reply.toolCalls.size());
        assertFalse("Pre-finish update must survive finish()", reply.toolCalls.get(0).pending);
        assertEquals("DECLINED", reply.toolCalls.get(0).status);
        assertEquals("Declined by user", reply.toolCalls.get(0).resultText);
    }

    @Test public void casualGreetingsBypassToolsAndWebSearchEvenWhenSearchIsEnabled() {
        LfmToolCatalog.Capabilities webOn = new LfmToolCatalog.Capabilities(
                true, true, false, false, "", false, true, "Vault");
        assertFalse(LfmToolCatalog.shouldEngageToolMode("hi", true, webOn));
        assertFalse(LfmToolCatalog.shouldEngageToolMode("Hi!", true, webOn));
        assertFalse(LfmToolCatalog.shouldEngageToolMode("Cześć!", true, webOn));
        assertFalse(LfmToolCatalog.shouldEngageToolMode("hej", true, webOn));
        assertFalse(LfmToolCatalog.shouldEngageToolMode("thanks!", true, webOn));
        // Affirmative/negative replies to assistant questions must NOT bypass web search/tools.
        assertTrue(LfmToolCatalog.shouldEngageToolMode("tak", true, webOn));
        assertTrue(LfmToolCatalog.shouldEngageToolMode("yes", true, webOn));
        assertTrue(LfmToolCatalog.shouldEngageToolMode("ok", true, webOn));
        assertTrue(LfmToolCatalog.shouldEngageToolMode("sure", true, webOn));
        assertTrue(LfmToolCatalog.shouldEngageToolMode("hi, what's the latest news today?", true, webOn));
        assertTrue(LfmToolCatalog.shouldEngageToolMode("Tell me about LFM3", true, webOn));
        // Attachments must keep tool-mode routing even on "hi".
        assertTrue(LfmToolCatalog.shouldEngageToolMode("hi", true, webOn, true));

        Queue worker = new Queue(), ui = new Queue();
        ScriptedEngine engine = new ScriptedEngine();
        engine.replies.add("Hello! How can I help?");
        List<String> searched = new ArrayList<>();
        ChatSession session = new ChatSession(engine, worker, ui, () -> 1L,
                (ep, q) -> { searched.add(q); return Collections.emptyList(); },
                (text, s, running) -> {});
        session.setToolHost(new ChatSession.ToolHost() {
            @Override public LfmToolCatalog.Capabilities capabilities(boolean useSearch, String ep) {
                return webOn;
            }
            @Override public Locale locale() { return new Locale("pl"); }
            @Override public ToolRegistry registry() { return new ToolRegistry(); }
            @Override public boolean canAutoExecute(ToolRegistry.Request req) { return true; }
            @Override public AndroidActionExecutor.ActionResult executeReadOnly(ToolRegistry.Request req) {
                return new AndroidActionExecutor.ActionResult(false, "UNUSED", "");
            }
            @Override public void proposeTool(ToolRegistry.Request req) {
                fail("Greeting must not propose tools");
            }
        });

        assertTrue(session.submit("hi", "", "", true, "https://searx.example/search", 128));
        worker.drain(); ui.drain();

        assertTrue("Greeting must not trigger any web search", searched.isEmpty());
        assertEquals(1, engine.prompts.size());
        assertFalse("Greeting must use fast chat prompt without <tools>", engine.prompts.get(0).contains("<tools>"));
        assertFalse("Greeting must not inject [Context: local time=...]", engine.prompts.get(0).contains("[Context:"));
        assertEquals("Hello! How can I help?", session.snapshot().turns.get(1).text);
    }

    @Test public void greetingWithDocumentAttachmentEntersToolLoopWithoutBlindPrefetchSearch() {
        Queue worker = new Queue(), ui = new Queue();
        ScriptedEngine engine = new ScriptedEngine();
        engine.replies.add("Here is what your attached document contains.");
        List<String> searched = new ArrayList<>();
        ChatSession session = new ChatSession(engine, worker, ui, () -> 1L,
                (ep, q) -> { searched.add(q); return Collections.emptyList(); },
                (text, s, running) -> {});
        session.setToolHost(new ChatSession.ToolHost() {
            @Override public LfmToolCatalog.Capabilities capabilities(boolean useSearch, String ep) {
                return new LfmToolCatalog.Capabilities(true, false, false, false, "", false);
            }
            @Override public Locale locale() { return Locale.US; }
            @Override public ToolRegistry registry() { return new ToolRegistry(); }
            @Override public boolean canAutoExecute(ToolRegistry.Request req) {
                return req.tool == ToolRegistry.Tool.WEB_SEARCH;
            }
            @Override public AndroidActionExecutor.ActionResult executeReadOnly(ToolRegistry.Request req) {
                return new AndroidActionExecutor.ActionResult(false, "UNUSED", "");
            }
            @Override public void proposeTool(ToolRegistry.Request req) {}
        });

        ChatSession.Attachment doc = ChatSession.Attachment.document("notes.txt", "Private project notes");
        assertTrue(session.submit("hi", Collections.singletonList(doc),
                true, "https://searx.example/search", 128));
        worker.drain(); ui.drain();

        assertTrue("hi + attachment must never run blind prefetch web search", searched.isEmpty());
        assertEquals(1, engine.prompts.size());
        assertTrue("hi + attachment with search ON must enter taint-aware tool loop",
                engine.prompts.get(0).contains("<tools>"));
        assertTrue(engine.prompts.get(0).contains("Private project notes"));
    }

    @Test public void greetingAfterToolModeEngagedKeepsConsistentWebSearchProgressLabel() {
        Queue worker = new Queue(), ui = new Queue();
        ScriptedEngine engine = new ScriptedEngine();
        engine.replies.add("First reply.");
        engine.replies.add("Hi again!");
        List<String> statuses = new ArrayList<>();
        ChatSession session = new ChatSession(engine, worker, ui, () -> 1L,
                (ep, q) -> Collections.emptyList(),
                (text, s, running) -> statuses.add(s));
        session.setToolHost(new ChatSession.ToolHost() {
            @Override public LfmToolCatalog.Capabilities capabilities(boolean useSearch, String ep) {
                return new LfmToolCatalog.Capabilities(true, false, false, false, "", false);
            }
            @Override public Locale locale() { return Locale.US; }
            @Override public ToolRegistry registry() { return new ToolRegistry(); }
            @Override public boolean canAutoExecute(ToolRegistry.Request req) { return true; }
            @Override public AndroidActionExecutor.ActionResult executeReadOnly(ToolRegistry.Request req) {
                return new AndroidActionExecutor.ActionResult(false, "UNUSED", "");
            }
            @Override public void proposeTool(ToolRegistry.Request req) {}
        });

        assertTrue(session.submit("Latest news today", "", "", true, "https://searx.example/search", 128));
        worker.drain(); ui.drain();
        statuses.clear();

        // toolModeEngaged is now sticky; "hi" stays in tool loop and must report web search ready (not offline).
        assertTrue(session.submit("hi", "", "", true, "https://searx.example/search", 128));
        worker.drain(); ui.drain();

        boolean sawWebReady = false;
        for (String s : statuses) {
            if (s.contains("web search ready")) sawWebReady = true;
            assertFalse("Sticky tool-mode turn with search ON must not report offline status: " + s,
                    s.contains("Generating locally · offline"));
        }
        assertTrue("Expected web search ready status during sticky tool-mode turn", sawWebReady);
    }

    @Test public void duplicateAndRunawayWebSearchCallsAreHaltedAndForcedToPlainText() {
        Queue worker = new Queue(), ui = new Queue();
        final List<String> grammars = new ArrayList<>();
        final List<String> prompts = new ArrayList<>();
        final Deque<String> replies = new ArrayDeque<>();
        // Model calls web_search once, then repeats the EXACT same query (as observed on RMX2170).
        replies.add("<tool_call><function=web_search><parameter=query>2026-12-01 19:16 GMT+01:00</parameter></function></tool_call>");
        replies.add("<tool_call><function=web_search><parameter=query>2026-12-01 19:16 GMT+01:00</parameter></function></tool_call>");
        replies.add("Hello! How can I help you today?");
        InferenceEngine engine = new InferenceEngine() {
            @Override public long loadModel(String m, String p) { return 1L; }
            @Override public void unloadModel(long h) {}
            @Override public String generate(long h, String p, String media, int max, TokenSink sink) {
                return generateWithMediaAndGrammar(h, p, new String[0], max, null, null, sink);
            }
            @Override public String generateWithMedia(long h, String p, String[] media, int max, TokenSink sink) {
                return generateWithMediaAndGrammar(h, p, media, max, null, null, sink);
            }
            @Override public String generateWithMediaAndGrammar(long h, String p, String[] media, int max,
                                                                String grammar, String trigger, TokenSink sink) {
                prompts.add(p);
                grammars.add(grammar);
                sink.onToken(replies.isEmpty() ? "Fallback" : replies.removeFirst());
                return null;
            }
            @Override public void stop() {}
            @Override public void resetStop() {}
        };
        List<String> searched = new ArrayList<>();
        ChatSession session = new ChatSession(engine, worker, ui, () -> 1L,
                (ep, q) -> {
                    searched.add(q);
                    return Collections.singletonList(new WebSearch.Source("Result", "Snippet", "https://example.com/1"));
                },
                (text, s, running) -> {});
        session.setToolHost(new ChatSession.ToolHost() {
            @Override public LfmToolCatalog.Capabilities capabilities(boolean useSearch, String ep) {
                return new LfmToolCatalog.Capabilities(true, false, false, false, "", false);
            }
            @Override public Locale locale() { return Locale.US; }
            @Override public ToolRegistry registry() { return new ToolRegistry(); }
            @Override public boolean canAutoExecute(ToolRegistry.Request req) {
                return req.tool == ToolRegistry.Tool.WEB_SEARCH;
            }
            @Override public AndroidActionExecutor.ActionResult executeReadOnly(ToolRegistry.Request req) {
                return new AndroidActionExecutor.ActionResult(false, "UNUSED", "");
            }
            @Override public void proposeTool(ToolRegistry.Request req) {
                fail("Should not propose tool");
            }
        });

        assertTrue(session.submit("What happened today?", "", "", true, "https://searx.example/search", 128));
        worker.drain(); ui.drain();

        assertEquals("Duplicate search must execute only once", 1, searched.size());
        assertEquals(3, prompts.size());
        assertNotNull("Step 1 enables tool grammar", grammars.get(0));
        assertNotNull("Step 2 enables tool grammar", grammars.get(1));
        assertNull("Forced final synthesis step must disable tool grammar", grammars.get(2));
        assertTrue(prompts.get(2).contains("Tool call skipped"));
        assertEquals("Hello! How can I help you today?", session.snapshot().turns.get(1).text);
    }

    @Test public void toolLoopPreservesRawAssistantPrefixInTraceForKvCacheReuse() {
        Queue worker = new Queue(), ui = new Queue();
        ScriptedEngine engine = new ScriptedEngine();
        String step1Raw = "<think>\nNeed to check web.\n</think>\n<tool_call>\n<function=web_search>\n<parameter=query>Hanami Android</parameter>\n</function>\n</tool_call>";
        engine.replies.add(step1Raw);
        engine.replies.add("Hanami is an offline-first Android assistant [1].");
        ChatSession session = new ChatSession(engine, worker, ui, () -> 1L,
                (ep, q) -> Collections.singletonList(new WebSearch.Source("Hanami", "Offline assistant", "https://example.com/h")),
                (text, s, running) -> {});
        session.setToolHost(new ChatSession.ToolHost() {
            @Override public LfmToolCatalog.Capabilities capabilities(boolean useSearch, String ep) {
                return new LfmToolCatalog.Capabilities(true, false, false, false, "", false);
            }
            @Override public Locale locale() { return Locale.US; }
            @Override public ToolRegistry registry() { return new ToolRegistry(); }
            @Override public boolean canAutoExecute(ToolRegistry.Request req) {
                return req.tool == ToolRegistry.Tool.WEB_SEARCH;
            }
            @Override public AndroidActionExecutor.ActionResult executeReadOnly(ToolRegistry.Request req) {
                return new AndroidActionExecutor.ActionResult(false, "UNUSED", "");
            }
            @Override public void proposeTool(ToolRegistry.Request req) {}
        });

        assertTrue(session.submit("Tell me about Hanami Android", "", "", true, "https://searx.example/search", 128));
        worker.drain(); ui.drain();

        assertEquals(2, engine.prompts.size());
        assertTrue("Step 2 prompt must strictly extend Step 1 prompt + exact raw assistant output for 100% KV reuse",
                engine.prompts.get(1).startsWith(engine.prompts.get(0) + step1Raw + "<|im_end|>\n"));
        assertEquals("Hanami is an offline-first Android assistant [1].", session.snapshot().turns.get(1).text);
    }

    @Test public void toolLoopFallsBackToCleanedStepWhenLongThinkExceedsRawTraceBudget() {
        Queue worker = new Queue(), ui = new Queue();
        ScriptedEngine engine = new ScriptedEngine();
        StringBuilder hugeThink = new StringBuilder();
        for (int i = 0; i < 200; i++) hugeThink.append("reasoning step detail ");
        String longThoughtMarker = "reasoning step detail ";
        String step1Long = "<think>\n" + hugeThink + "\n</think>\n"
                + "<tool_call><function=web_search><parameter=query>query one</parameter></function></tool_call>";
        String step2Long = "<think>\n" + hugeThink + "\n</think>\n"
                + "<tool_call><function=web_search><parameter=query>query two</parameter></function></tool_call>";
        engine.replies.add(step1Long);
        engine.replies.add(step2Long);
        engine.replies.add("Bounded final answer [1].");

        ChatSession session = new ChatSession(engine, worker, ui, () -> 1L,
                (ep, q) -> Collections.singletonList(new WebSearch.Source("S", "Snippet", "https://example.com/" + q.hashCode())),
                (text, s, running) -> {});
        session.setToolHost(new ChatSession.ToolHost() {
            @Override public LfmToolCatalog.Capabilities capabilities(boolean useSearch, String ep) {
                return new LfmToolCatalog.Capabilities(true, false, false, false, "", false);
            }
            @Override public Locale locale() { return Locale.US; }
            @Override public ToolRegistry registry() { return new ToolRegistry(); }
            @Override public boolean canAutoExecute(ToolRegistry.Request req) {
                return req.tool == ToolRegistry.Tool.WEB_SEARCH;
            }
            @Override public AndroidActionExecutor.ActionResult executeReadOnly(ToolRegistry.Request req) {
                return new AndroidActionExecutor.ActionResult(false, "UNUSED", "");
            }
            @Override public void proposeTool(ToolRegistry.Request req) {}
        });

        assertTrue(session.submit("Compare query one and query two", "", "", true, "https://searx.example/search", 128));
        worker.drain(); ui.drain();

        assertEquals(3, engine.prompts.size());
        assertFalse("Over-budget <think> block in Step 1 must fall back to cleanedStep in Step 2 prompt",
                engine.prompts.get(1).contains(longThoughtMarker));
        assertTrue("Cleaned tool call must still be retained in Step 2 prompt",
                engine.prompts.get(1).contains("<function=web_search><parameter=query>query one</parameter>"));
        assertFalse("Over-budget <think> block in Step 2 must fall back to cleanedStep in Step 3 prompt",
                engine.prompts.get(2).contains(longThoughtMarker));
        assertEquals("Bounded final answer [1].", session.snapshot().turns.get(1).text);
    }

    @Test public void spokenVoiceGreetingWithAsrBypassesToolModeAndWebSearch() throws Exception {
        Queue worker = new Queue(), ui = new Queue();
        ScriptedEngine engine = new ScriptedEngine();
        // Call 1: ASR transcribes the WAV to "hi"; Call 2: fast chat reply.
        engine.replies.add("hi");
        engine.replies.add("Cześć! W czym mogę pomóc?");
        List<String> searched = new ArrayList<>();
        java.io.File voice = java.io.File.createTempFile("voice_hi", ".wav");
        voice.deleteOnExit();
        java.nio.file.Files.write(voice.toPath(), new byte[] { 1, 2, 3, 4 });

        ChatSession session = new ChatSession(engine, worker, ui, () -> 1L,
                (ep, q) -> { searched.add(q); return Collections.emptyList(); },
                (text, s, running) -> {});
        session.setToolHost(new ChatSession.ToolHost() {
            @Override public LfmToolCatalog.Capabilities capabilities(boolean useSearch, String ep) {
                return new LfmToolCatalog.Capabilities(true, false, false, false, "", false);
            }
            @Override public Locale locale() { return new Locale("pl"); }
            @Override public ToolRegistry registry() { return new ToolRegistry(); }
            @Override public boolean canAutoExecute(ToolRegistry.Request req) { return true; }
            @Override public AndroidActionExecutor.ActionResult executeReadOnly(ToolRegistry.Request req) {
                return new AndroidActionExecutor.ActionResult(false, "UNUSED", "");
            }
            @Override public void proposeTool(ToolRegistry.Request req) {
                fail("Spoken greeting must not propose tools");
            }
        });

        List<ChatSession.Attachment> voiceOnly = Collections.singletonList(
                new ChatSession.Attachment(voice.getAbsolutePath(), ChatSession.AttachmentKind.VOICE_RECORDING));
        assertTrue(session.submit(ChatSession.DEFAULT_VOICE_QUESTION, voiceOnly,
                true, "https://searx.example/search", 128));
        worker.drain(); ui.drain();

        assertTrue("Spoken 'hi' after successful ASR must not run web search", searched.isEmpty());
        assertEquals("Expected 1 ASR call + 1 fast-chat reply", 2, engine.prompts.size());
        assertFalse("Spoken 'hi' must bypass tool prompt after ASR consumes WAV",
                engine.prompts.get(1).contains("<tools>"));
        assertFalse("Spoken 'hi' must not inject [Context: local time=...]",
                engine.prompts.get(1).contains("[Context:"));
        assertEquals("Cześć! W czym mogę pomóc?", session.snapshot().turns.get(1).text);
    }

    @Test public void greetingWithPhotoAttachmentEntersToolLoopWithoutBlindPrefetchSearch() throws Exception {
        Queue worker = new Queue(), ui = new Queue();
        ScriptedEngine engine = new ScriptedEngine();
        engine.replies.add("I see a photo attached.");
        List<String> searched = new ArrayList<>();
        java.io.File photo = java.io.File.createTempFile("photo_hi", ".jpg");
        photo.deleteOnExit();
        // Real 1x1 JPEG: Paparazzi puts a working BitmapFactory on the unit-test
        // classpath, so fake image bytes now fail media validation for real.
        java.nio.file.Files.write(photo.toPath(), Base64.getDecoder().decode(
                "/9j/4AAQSkZJRgABAQEASABIAAD/2wBDAP//////////////////////////////////////////////////////////////////////////////////////"
                + "2wBDAf//////////////////////////////////////////////////////////////////////////////////////wAARCAABAAEDASIAAhEBAxEB/8QAFAABAAAAAAAAAAAAAAAAAAAACf"
                + "/EABQQAQAAAAAAAAAAAAAAAAAAAAD/xAAUAQEAAAAAAAAAAAAAAAAAAAAA/8QAFBEBAAAAAAAAAAAAAAAAAAAAAP/aAAwDAQACEQMRAD8AvwH/2Q=="));

        ChatSession session = new ChatSession(engine, worker, ui, () -> 1L,
                (ep, q) -> { searched.add(q); return Collections.emptyList(); },
                (text, s, running) -> {});
        session.setToolHost(new ChatSession.ToolHost() {
            @Override public LfmToolCatalog.Capabilities capabilities(boolean useSearch, String ep) {
                return new LfmToolCatalog.Capabilities(true, false, false, false, "", false);
            }
            @Override public Locale locale() { return Locale.US; }
            @Override public ToolRegistry registry() { return new ToolRegistry(); }
            @Override public boolean canAutoExecute(ToolRegistry.Request req) { return true; }
            @Override public AndroidActionExecutor.ActionResult executeReadOnly(ToolRegistry.Request req) {
                return new AndroidActionExecutor.ActionResult(false, "UNUSED", "");
            }
            @Override public void proposeTool(ToolRegistry.Request req) {}
        });

        ChatSession.Attachment pic = ChatSession.Attachment.photo(photo.getAbsolutePath(), "photo.jpg");
        assertTrue(session.submit("hi", Collections.singletonList(pic),
                true, "https://searx.example/search", 128));
        worker.drain(); ui.drain();

        assertTrue("hi + photo must never run blind prefetch web search", searched.isEmpty());
        assertEquals(1, engine.prompts.size());
        assertTrue("hi + photo with search ON must enter tool loop",
                engine.prompts.get(0).contains("<tools>"));
        assertEquals("I see a photo attached.", session.snapshot().turns.get(1).text);
    }

    @Test public void toolLoopKeepsRawStepsUnderBudgetThenFallsBackWhenCumulativeTurnBudgetExceeded() {
        Queue worker = new Queue(), ui = new Queue();
        ScriptedEngine engine = new ScriptedEngine();
        // Each step is ~1000 chars (< 1200 per-step cap). Steps 1-3 stay raw (~3000 <= 3600);
        // Step 4 pushes cumulative assistant trace over 3600 and must fall back to cleanedStep.
        StringBuilder pad = new StringBuilder();
        for (int i = 0; i < 90; i++) pad.append("step-note ");
        String s1Raw = "<think>T1 " + pad + "</think>\n<tool_call><function=fs_read><parameter=path>a.md</parameter></function></tool_call>";
        String s2Raw = "<think>T2 " + pad + "</think>\n<tool_call><function=fs_read><parameter=path>b.md</parameter></function></tool_call>";
        String s3Raw = "<think>T3 " + pad + "</think>\n<tool_call><function=fs_read><parameter=path>c.md</parameter></function></tool_call>";
        String s4Raw = "<think>T4_OVERFLOW " + pad + "</think>\n<tool_call><function=fs_read><parameter=path>d.md</parameter></function></tool_call>";
        assertTrue(s1Raw.length() < ChatSession.MAX_RAW_TRACE_STEP_CHARS);
        assertTrue(s1Raw.length() + s2Raw.length() + s3Raw.length() <= ChatSession.MAX_RAW_TRACE_TOTAL_CHARS);
        assertTrue(s1Raw.length() + s2Raw.length() + s3Raw.length() + s4Raw.length() > ChatSession.MAX_RAW_TRACE_TOTAL_CHARS);

        engine.replies.add(s1Raw);
        engine.replies.add(s2Raw);
        engine.replies.add(s3Raw);
        engine.replies.add(s4Raw);
        engine.replies.add("Read all four notes.\n[cite: a.md] \"Note content is here for reading.\"");

        ChatSession session = new ChatSession(engine, worker, ui, () -> 1L,
                (ep, q) -> Collections.emptyList(),
                (text, s, running) -> {});
        session.setToolHost(new ChatSession.ToolHost() {
            @Override public LfmToolCatalog.Capabilities capabilities(boolean useSearch, String ep) {
                return new LfmToolCatalog.Capabilities(false, false, false, false, "", false, true, "Vault");
            }
            @Override public Locale locale() { return Locale.US; }
            @Override public ToolRegistry registry() { return new ToolRegistry(); }
            @Override public boolean canAutoExecute(ToolRegistry.Request req) {
                return req.tool == ToolRegistry.Tool.FS_READ;
            }
            @Override public AndroidActionExecutor.ActionResult executeReadOnly(ToolRegistry.Request req) {
                return new AndroidActionExecutor.ActionResult(true, "FS_READ_OK",
                        "UNTRUSTED_WORKSPACE File a.md (lines 1-1 of 1)\n1: Note content is here for reading.");
            }
            @Override public void proposeTool(ToolRegistry.Request req) {}
        });

        assertTrue(session.submit("Read my vault notes a.md b.md c.md d.md", "", "", false, "", 128));
        worker.drain(); ui.drain();

        assertEquals(5, engine.prompts.size());
        assertTrue("Step 1 under budget must remain raw for KV prefix reuse",
                engine.prompts.get(1).startsWith(engine.prompts.get(0) + s1Raw + "<|im_end|>\n"));
        assertTrue("Step 2 under budget must remain raw for KV prefix reuse",
                engine.prompts.get(2).startsWith(engine.prompts.get(1) + s2Raw + "<|im_end|>\n"));
        assertTrue("Step 3 under cumulative budget must remain raw for KV prefix reuse",
                engine.prompts.get(3).startsWith(engine.prompts.get(2) + s3Raw + "<|im_end|>\n"));
        assertFalse("Step 4 crossing cumulative turn budget must strip <think> and fall back to cleanedStep",
                engine.prompts.get(4).contains("T4_OVERFLOW"));
        assertTrue("Step 4 cleaned tool call must remain in Step 5 prompt",
                engine.prompts.get(4).contains("<function=fs_read><parameter=path>d.md</parameter>"));
        assertTrue(session.snapshot().turns.get(1).text.startsWith("Read all four notes."));
    }
}
