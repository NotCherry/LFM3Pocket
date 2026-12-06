package com.notcherry.lfm3pocket;

import static org.junit.Assert.*;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Unit tests for Sprint 3 Open MCP Streamable HTTP Client, Endpoint Policy, and Tool Provider. */
public final class McpClientTest {
    @Test public void endpointPolicyAllowsLoopbackOfflineAndRequiresHttpsForPublicHosts() {
        assertTrue(McpEndpointPolicy.isAllowed("http://127.0.0.1:3000/mcp", false));
        assertTrue(McpEndpointPolicy.isAllowed("http://localhost:8080/mcp", false));
        assertFalse("LAN HTTP requires explicit opt-in",
                McpEndpointPolicy.isAllowed("http://192.168.1.50:3000/mcp", false));
        assertTrue("LAN HTTP works when opted-in",
                McpEndpointPolicy.isAllowed("http://192.168.1.50:3000/mcp", true));
        assertTrue(McpEndpointPolicy.isAllowed("http://10.0.0.5:3000/mcp", true));
        assertTrue(McpEndpointPolicy.isAllowed("http://homelab.local:3000/mcp", true));
        assertFalse("Public HTTP must ALWAYS be rejected",
                McpEndpointPolicy.isAllowed("http://mcp.composio.dev/mcp", true));
        assertTrue("Public HTTPS (Composio, GitHub, etc.) is allowed",
                McpEndpointPolicy.isAllowed("https://mcp.composio.dev/mcp", false));
    }

    @Test public void negotiateProtocolVersion_acceptsSupportedVersions() throws Exception {
        assertEquals("2025-11-25", McpClient.negotiateProtocolVersion("2025-11-25"));
        assertEquals("2025-06-18", McpClient.negotiateProtocolVersion("2025-06-18"));
        assertEquals("2025-03-26", McpClient.negotiateProtocolVersion("2025-03-26"));
    }

    @Test public void negotiateProtocolVersion_rejectsUnknown() {
        try {
            McpClient.negotiateProtocolVersion("2099-01-01");
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage().contains("Unsupported MCP protocol version"));
        }
    }

    @Test public void jsonRpcIdMatching_rejectsStringIdForNumericClientRequest() {
        assertTrue(McpClient.jsonRpcIdMatchesClientRequest(2L, 2L));
        assertTrue(McpClient.jsonRpcIdMatchesClientRequest(2.0d, 2L));
        assertFalse(McpClient.jsonRpcIdMatchesClientRequest("2", 2L));
        assertFalse(McpClient.jsonRpcIdMatchesClientRequest(2.5d, 2L));
        assertFalse(McpClient.jsonRpcIdMatchesClientRequest(4294967298L, 2L));
        assertFalse(McpClient.jsonRpcIdMatchesClientRequest(Double.NaN, 2L));
        assertFalse(McpClient.jsonRpcIdMatchesClientRequest(Double.POSITIVE_INFINITY, 2L));
        assertFalse(McpClient.jsonRpcIdMatchesClientRequest(null, 2L));
    }

    @Test public void sseParser_ignoresNotificationsAndMatchesById() throws Exception {
        String sse = ""
                + "event: message\n"
                + "data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/ping\"}\n"
                + "\n"
                + "event: message\n"
                + "data: {\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[]}}\n"
                + "\n";
        McpClient.SseParseResult parsed = parseSseFixture(sse, 2);
        assertNotNull(parsed.responseJson);
        assertTrue(parsed.responseJson.containsKey("result"));
    }

    @Test public void sseParser_rejectsServerRequestWithSameNumericId() throws Exception {
        String sse = ""
                + "data: {\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ping\"}\n"
                + "\n"
                + "data: {\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"ok\":true}}\n"
                + "\n";
        McpClient.SseParseResult parsed = parseSseFixture(sse, 2);
        assertNotNull(parsed.responseJson);
        assertTrue(parsed.responseJson.containsKey("result"));
        assertFalse(parsed.responseJson.containsKey("method"));
    }

    @Test public void sseParser_handlesMultilineData() throws Exception {
        String sse = ""
                + "data: {\n"
                + "data:   \"jsonrpc\": \"2.0\",\n"
                + "data:   \"id\": 5,\n"
                + "data:   \"result\": {\"ok\": true}\n"
                + "data: }\n"
                + "\n";
        McpClient.SseParseResult parsed = parseSseFixture(sse, 5);
        assertNotNull(parsed.responseJson);
        assertTrue(parsed.responseJson.containsKey("result"));
    }

    @Test public void sseParser_trailingNonJsonDataAtEofDoesNotThrow() throws Exception {
        String sse = "id: evt-1\ndata: not-json-at-eof";
        McpClient.SseParseResult parsed = parseSseFixture(sse, 2);
        assertNull(parsed.responseJson);
        assertEquals("evt-1", parsed.lastEventId);
    }

    @Test public void sseParser_handlesCrlfAndIgnoresControlCharEventId() throws Exception {
        String sse = ""
                + "id: evt-good\r\n"
                + "id: bad\0id\r\n"
                + "data:   {\"jsonrpc\":\"2.0\",\"id\":7,\"result\":{\"ok\":true}}\r\n"
                + "\r\n";
        McpClient.SseParseResult parsed = parseSseFixture(sse, 7);
        assertNotNull(parsed.responseJson);
        assertEquals("evt-good", parsed.lastEventId);
    }

    @Test public void sseParser_rejectsOversizedLine() throws Exception {
        StringBuilder huge = new StringBuilder("data: ");
        for (int i = 0; i < 70 * 1024; i++) huge.append('x');
        huge.append("\n\n");
        try {
            parseSseFixture(huge.toString(), 1);
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage().contains("SSE line exceeded"));
        }
    }

    @Test public void mcpServerConfig_roundTripsAnnotationsAndReadsLegacyJson() {
        McpServerConfig.ToolDef annotated = new McpServerConfig.ToolDef(
                "rm_file", "Delete file", Collections.singletonList("path"), "{}",
                new McpServerConfig.ToolAnnotations(true, false, true, false));
        McpServerConfig cfg = new McpServerConfig(
                "s1", "Srv", "https://example.com/mcp", "", true, false,
                Collections.singletonList(annotated));
        String serialized = McpServerConfig.serializeList(Collections.singletonList(cfg));
        List<McpServerConfig> roundTrip = McpServerConfig.deserializeList(serialized);
        assertEquals(1, roundTrip.size());
        McpServerConfig.ToolAnnotations ann = roundTrip.get(0).cachedTools.get(0).annotations;
        assertTrue(ann.destructiveHint);
        assertFalse(ann.readOnlyHint);
        assertTrue(ann.idempotentHint);
        assertFalse(ann.openWorldHint);

        // Legacy JSON without annotation fields defaults safely to all-false.
        String legacy = "[{\"id\":\"s1\",\"label\":\"Srv\",\"url\":\"https://example.com/mcp\","
                + "\"token\":\"\",\"enabled\":true,\"allowLanHttp\":false,"
                + "\"tools\":[{\"name\":\"status\",\"description\":\"Status\",\"schema\":\"{}\",\"keys\":[]}]}]";
        List<McpServerConfig> fromLegacy = McpServerConfig.deserializeList(legacy);
        assertEquals(1, fromLegacy.size());
        McpServerConfig.ToolAnnotations legacyAnn = fromLegacy.get(0).cachedTools.get(0).annotations;
        assertFalse(legacyAnn.destructiveHint);
        assertFalse(legacyAnn.readOnlyHint);
        assertFalse(legacyAnn.idempotentHint);
        assertFalse(legacyAnn.openWorldHint);
    }

    @Test public void mcpClientEndToEndInitializeListAndCallOverLoopbackHttpAndSse() throws Exception {
        AtomicReference<String> seenAuth = new AtomicReference<>("");
        AtomicReference<String> seenSessionOnCall = new AtomicReference<>("");
        ConcurrentLinkedQueue<String> protocolHeaders = new ConcurrentLinkedQueue<>();

        try (ServerSocket server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            int port = server.getLocalPort();
            Thread thread = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket socket = server.accept()) {
                        handleMockMcpRequest(socket, seenAuth, seenSessionOnCall, protocolHeaders,
                                null, new AtomicReference<>(), null, null, MockMode.STANDARD);
                    } catch (IOException ignored) {
                        break;
                    }
                }
            }, "mock-mcp-server");
            thread.setDaemon(true);
            thread.start();

            String[] storedJson = { "[]" };
            McpToolProvider provider = new McpToolProvider(
                    () -> storedJson[0],
                    json -> storedJson[0] = json);
            provider.addOrReplace(new McpServerConfig(
                    "termux", "Termux Local",
                    "http://127.0.0.1:" + port + "/mcp",
                    "secret-token-123", true, false, null));

            List<McpServerConfig.ToolDef> tools = provider.syncServer("termux");
            assertEquals(1, tools.size());
            assertEquals("git_status", tools.get(0).name);
            assertEquals(Collections.singletonList("repo"), tools.get(0).parameterKeys);
            assertEquals("Bearer secret-token-123", seenAuth.get());

            assertFalse("Expected at least one post-init MCP-Protocol-Version header",
                    protocolHeaders.isEmpty());
            for (String h : protocolHeaders) {
                assertTrue("Expected MCP-Protocol-Version on post-init request: " + h,
                        h.contains("MCP-Protocol-Version: 2025-11-25"));
            }

            LfmToolCatalog.Capabilities caps = new LfmToolCatalog.Capabilities(
                    false, false, false, false, "", false, false, "", provider.discoverTools());
            LfmToolCatalog.SearchResult sr = LfmToolCatalog.searchTools("git", caps, 5);
            assertTrue(sr.formattedToolResponse.contains("\"name\":\"mcp.termux.git_status\""));
            assertTrue(LfmToolGrammar.build(sr.matched).contains("<function=mcp.termux.git_status>"));
            assertTrue(LfmToolGrammar.build(sr.matched).contains("<parameter=repo>"));

            ToolRegistry registry = new ToolRegistry(() -> 1000L, Collections.singletonList(provider));
            ToolRegistry.Parsed parsed = registry.parse(
                    "{\"tool\":\"mcp.termux.git_status\",\"arguments\":{\"repo\":\"notes\"}}");
            assertTrue(parsed.message, parsed.isValid());
            String preview = ToolCoordinator.formatForDisplay(parsed.request, "");
            assertTrue(preview.contains("MCP tool: git_status"));
            assertTrue(preview.contains("Server: Termux Local"));
            assertTrue(preview.contains("repo: notes"));

            ToolCoordinator coordinator = new ToolCoordinator(
                    req -> {
                        ToolRegistry.ExternalToolRequest ext = (ToolRegistry.ExternalToolRequest) req;
                        return provider.execute(ext.externalWireName, ext.arguments);
                    },
                    req -> true, () -> 1000L);
            ToolCoordinator.Outcome pending = coordinator.propose(parsed.request, ToolCoordinator.Source.MODEL_PROPOSAL);
            assertEquals("PENDING_CONFIRMATION", pending.status);
            ToolCoordinator.Outcome done = coordinator.approve(pending.proposal.id);
            assertTrue(done.result.message, done.result.succeeded);
            assertEquals("sess-42", seenSessionOnCall.get());
            assertTrue(done.result.message.startsWith("UNTRUSTED_MCP"));
            assertTrue(done.result.message.contains("On branch main (repo=notes)"));
        }
    }

    @Test public void mcpAnnotations_destructiveHintForcesTaintWarningPath() throws Exception {
        McpServerConfig.ToolDef destructive = new McpServerConfig.ToolDef(
                "wipe", "wipe", Collections.emptyList(), "{}",
                new McpServerConfig.ToolAnnotations(true, false, false, false));
        McpServerConfig.ToolDef readOnly = new McpServerConfig.ToolDef(
                "read", "read", Collections.emptyList(), "{}",
                new McpServerConfig.ToolAnnotations(false, true, false, false));

        String[] storedJson = { "[]" };
        McpToolProvider provider = new McpToolProvider(() -> storedJson[0], json -> storedJson[0] = json);
        provider.addOrReplace(new McpServerConfig(
                "lab", "Lab", "https://example.com/mcp", "", true, false,
                Arrays.asList(destructive, readOnly)));
        assertTrue(provider.destructiveHintRequiresTaintWarning("mcp.lab.wipe"));
        assertFalse(provider.destructiveHintRequiresTaintWarning("mcp.lab.read"));

        ToolRegistry registry = new ToolRegistry(() -> 1000L, Collections.singletonList(provider));
        ToolRegistry.Parsed wipe = registry.parse("{\"tool\":\"mcp.lab.wipe\",\"arguments\":{}}");
        assertTrue(wipe.isValid());
        ToolRegistry.ExternalToolRequest wipeExt = (ToolRegistry.ExternalToolRequest) wipe.request;
        assertTrue(wipeExt.mcpDestructiveHint);

        ToolRegistry.Parsed read = registry.parse("{\"tool\":\"mcp.lab.read\",\"arguments\":{}}");
        assertTrue(read.isValid());
        assertTrue(((ToolRegistry.ExternalToolRequest) read.request).mcpReadOnlyHint);
        assertEquals(ToolCoordinator.Risk.CONFIRM, ToolCoordinator.risk(read.request));
    }

    @Test public void mcpClient_sseDisconnectResumesWithLastEventId() throws Exception {
        AtomicInteger resumeGets = new AtomicInteger(0);
        AtomicReference<String> resumeLastEventId = new AtomicReference<>("");
        AtomicReference<String> resumeProtocol = new AtomicReference<>("");
        AtomicReference<String> resumeSession = new AtomicReference<>("");
        ConcurrentLinkedQueue<String> resumeHeaders = new ConcurrentLinkedQueue<>();
        try (ServerSocket server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            int port = server.getLocalPort();
            Thread thread = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket socket = server.accept()) {
                        handleMockMcpRequest(socket, new AtomicReference<>(), new AtomicReference<>(),
                                resumeHeaders, resumeGets, resumeLastEventId, resumeProtocol, resumeSession,
                                MockMode.RESUME_LIST);
                    } catch (IOException ignored) {
                        break;
                    }
                }
            }, "mock-mcp-resume");
            thread.setDaemon(true);
            thread.start();

            McpServerConfig serverCfg = new McpServerConfig(
                    "resume", "Resume", "http://127.0.0.1:" + port + "/mcp", "", true, false, null);
            List<McpServerConfig.ToolDef> tools = McpClient.listTools(serverCfg);
            assertEquals(1, tools.size());
            assertEquals("ping", tools.get(0).name);
            assertEquals("expected exactly one GET resume", 1, resumeGets.get());
            assertEquals("evt-prime", resumeLastEventId.get());
            assertEquals("2025-11-25", resumeProtocol.get());
            assertEquals("sess-42", resumeSession.get());
        }
    }

    @Test public void mcpClient_rejectsUnsupportedNegotiatedVersion() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            int port = server.getLocalPort();
            Thread thread = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket socket = server.accept()) {
                        handleMockMcpRequest(socket, new AtomicReference<>(), new AtomicReference<>(),
                                new ConcurrentLinkedQueue<>(), null, new AtomicReference<>(),
                                null, null, MockMode.UNSUPPORTED_VERSION);
                    } catch (IOException ignored) {
                        break;
                    }
                }
            }, "mock-mcp-bad-version");
            thread.setDaemon(true);
            thread.start();

            McpServerConfig serverCfg = new McpServerConfig(
                    "bad", "Bad", "http://127.0.0.1:" + port + "/mcp", "", true, false, null);
            try {
                McpClient.listTools(serverCfg);
                fail("expected unsupported version failure");
            } catch (IOException e) {
                assertTrue(e.getMessage().contains("Unsupported MCP protocol version"));
            }
        }
    }

    private static McpClient.SseParseResult parseSseFixture(String sse, long expectedId) throws IOException {
        return McpClient.readSseUntilResponse(
                new java.io.ByteArrayInputStream(sse.getBytes(StandardCharsets.UTF_8)),
                expectedId,
                512 * 1024,
                System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(20),
                null);
    }

    private enum MockMode { STANDARD, RESUME_LIST, UNSUPPORTED_VERSION }

    private static void handleMockMcpRequest(
            Socket socket,
            AtomicReference<String> seenAuth,
            AtomicReference<String> seenSessionOnCall,
            ConcurrentLinkedQueue<String> protocolHeaders,
            AtomicInteger resumeGets,
            AtomicReference<String> resumeLastEventId,
            AtomicReference<String> resumeProtocol,
            AtomicReference<String> resumeSession,
            MockMode mode) throws IOException {
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        String requestLine = reader.readLine();
        if (requestLine == null) return;
        boolean isGet = requestLine.startsWith("GET");
        int contentLength = 0;
        String sessionHeader = "";
        String lastEventId = "";
        String protocolVersionHeader = "";
        String line;
        while ((line = reader.readLine()) != null && !line.isEmpty()) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                String k = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String v = line.substring(colon + 1).trim();
                if ("content-length".equals(k)) contentLength = Integer.parseInt(v);
                else if ("authorization".equals(k)) seenAuth.set(v);
                else if ("mcp-session-id".equals(k)) sessionHeader = v;
                else if ("mcp-protocol-version".equals(k)) {
                    protocolVersionHeader = v;
                    if (!isGet) protocolHeaders.add("MCP-Protocol-Version: " + v);
                } else if ("last-event-id".equals(k)) lastEventId = v;
            }
        }
        if (isGet) {
            if (resumeGets != null) resumeGets.incrementAndGet();
            if (resumeLastEventId != null) resumeLastEventId.set(lastEventId);
            if (resumeProtocol != null) resumeProtocol.set(protocolVersionHeader);
            if (resumeSession != null) resumeSession.set(sessionHeader);
        }
        String body = "";
        if (!isGet && contentLength > 0) {
            char[] bodyChars = new char[contentLength];
            int read = 0;
            while (read < contentLength) {
                int n = reader.read(bodyChars, read, contentLength - read);
                if (n < 0) break;
                read += n;
            }
            body = new String(bodyChars, 0, read);
        }

        String contentType = "application/json";
        String responseBody;
        if (isGet) {
            contentType = "text/event-stream";
            responseBody = "id: evt-resume\n"
                    + "data: {\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":["
                    + "{\"name\":\"ping\",\"description\":\"pong\",\"inputSchema\":{\"type\":\"object\",\"properties\":{}}}"
                    + "]}}\n\n";
        } else if (body.contains("\"method\":\"initialize\"")) {
            String negotiated = mode == MockMode.UNSUPPORTED_VERSION ? "2099-01-01" : "2025-11-25";
            responseBody = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"" + negotiated
                    + "\",\"capabilities\":{\"tools\":{}},\"serverInfo\":{\"name\":\"mock\"}}}";
        } else if (body.contains("\"method\":\"notifications/initialized\"")) {
            responseBody = "";
        } else if (body.contains("\"method\":\"ping\"") || body.contains("\"result\":{}") && body.contains("\"id\"")) {
            responseBody = "";
        } else if (body.contains("\"method\":\"tools/list\"")) {
            if (mode == MockMode.RESUME_LIST && lastEventId.isEmpty()) {
                contentType = "text/event-stream";
                responseBody = "id: evt-prime\n"
                        + "retry: 10\n"
                        + "data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/ping\"}\n"
                        + "\n";
            } else {
                contentType = "text/event-stream";
                responseBody = "event: message\n"
                        + "data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\n"
                        + "\n"
                        + "event: message\n"
                        + "data: {\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":["
                        + "{\"name\":\"git_status\",\"description\":\"Check local git repository status\","
                        + "\"inputSchema\":{\"type\":\"object\",\"properties\":{\"repo\":{\"type\":\"string\"}},\"required\":[\"repo\"]}}"
                        + "]}}\n\n";
            }
        } else if (body.contains("\"method\":\"tools/call\"")) {
            seenSessionOnCall.set(sessionHeader);
            responseBody = "{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"On branch main (repo=notes)\"}],\"isError\":false}}";
        } else {
            responseBody = "{\"jsonrpc\":\"2.0\",\"id\":0,\"error\":{\"code\":-32601,\"message\":\"Method not found\"}}";
        }

        byte[] payload = responseBody.getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Mcp-Session-Id: sess-42\r\n"
                + "Content-Length: " + payload.length + "\r\n"
                + "Connection: close\r\n\r\n";
        OutputStream out = socket.getOutputStream();
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        out.write(payload);
        out.flush();
    }

    @Test public void mcpProviderCoercesXmlStringArgsAgainstInputSchema() {
        String schema = "{\"type\":\"object\",\"properties\":{"
                + "\"limit\":{\"type\":\"integer\"},"
                + "\"ratio\":{\"type\":\"number\"},"
                + "\"dry_run\":{\"type\":\"boolean\"},"
                + "\"tags\":{\"type\":\"array\"},"
                + "\"meta\":{\"type\":\"object\"},"
                + "\"optional_count\":{\"type\":[\"integer\",\"null\"]},"
                + "\"pydantic_opt_int\":{\"anyOf\":[{\"type\":\"integer\"},{\"type\":\"null\"}]},"
                + "\"oneof_opt_bool\":{\"oneOf\":[{\"type\":\"null\"},{\"type\":\"boolean\"}]},"
                + "\"fractional_int\":{\"type\":\"integer\"},"
                + "\"title\":{\"type\":\"string\"}"
                + "}}";
        Map<String, Object> raw = new java.util.LinkedHashMap<>();
        raw.put("limit", "5");
        raw.put("ratio", "0.75");
        raw.put("dry_run", "true");
        raw.put("tags", "[\"a\", \"b\"]");
        raw.put("meta", "{\"k\": 1}");
        raw.put("optional_count", "42");
        raw.put("pydantic_opt_int", "17");
        raw.put("oneof_opt_bool", "false");
        raw.put("fractional_int", "5.0");
        raw.put("title", "123");

        Map<String, Object> coerced = McpToolProvider.coerceArgumentsForSchema(schema, raw);
        assertEquals(Long.valueOf(5L), coerced.get("limit"));
        assertEquals(Double.valueOf(0.75), coerced.get("ratio"));
        assertEquals(Boolean.TRUE, coerced.get("dry_run"));
        assertEquals(java.util.Arrays.asList("a", "b"), coerced.get("tags"));
        assertTrue(coerced.get("meta") instanceof Map);
        assertEquals(Long.valueOf(42L), coerced.get("optional_count"));
        assertEquals(Long.valueOf(17L), coerced.get("pydantic_opt_int"));
        assertEquals(Boolean.FALSE, coerced.get("oneof_opt_bool"));
        assertEquals("5.0", coerced.get("fractional_int"));
        assertEquals("123", coerced.get("title"));
    }

    @Test public void smallMcpToolSetIsPromotedDirectlyToCoreCatalogAndLargeSetIsHinted() {
        List<LfmToolCatalog.ToolSpec> twoTools = Arrays.asList(
                new LfmToolCatalog.ToolSpec("mcp_poco_create_report",
                        "{\"name\":\"mcp_poco_create_report\",\"defer_loading\":true,\"description\":\"Create report\",\"parameters\":{\"type\":\"object\"}}",
                        Collections.singletonList("title"), "mcp poco create report", true, c -> true),
                new LfmToolCatalog.ToolSpec("mcp_poco_ping",
                        "{\"name\":\"mcp_poco_ping\",\"defer_loading\":true,\"description\":\"Ping\",\"parameters\":{\"type\":\"object\"}}",
                        Collections.emptyList(), "mcp poco ping", true, c -> true));
        LfmToolCatalog.Capabilities smallCaps = new LfmToolCatalog.Capabilities(
                false, false, false, false, "", false, false, "", twoTools);
        String smallPrompt = LfmToolCatalog.systemPrompt(smallCaps, java.util.Locale.US);
        assertTrue("Small MCP tool set (<=4) must be promoted directly into <tools>",
                smallPrompt.contains("\"name\":\"mcp_poco_create_report\""));
        assertFalse("Promoted schemas must strip defer_loading:true so model gets consistent metadata",
                smallPrompt.contains("\"name\":\"mcp_poco_create_report\",\"defer_loading\":true"));
        assertFalse("Promoted tools must not also emit a deferred search_tools hint",
                smallPrompt.contains("Connected external/MCP tools"));

        // Six configured tools, but only 3 enabled -> all 3 enabled must be promoted with NO deferred hint!
        List<LfmToolCatalog.ToolSpec> sixWithThreeEnabled = new java.util.ArrayList<>();
        for (int i = 0; i < 6; i++) {
            final boolean enabled = i < 3;
            String n = "mcp_mix_" + i;
            sixWithThreeEnabled.add(new LfmToolCatalog.ToolSpec(n,
                    "{\"name\":\"" + n + "\",\"defer_loading\":true,\"description\":\"Tool " + i + "\",\"parameters\":{\"type\":\"object\"}}",
                    Collections.emptyList(), "mcp mix", true, c -> enabled));
        }
        LfmToolCatalog.Capabilities mixedCaps = new LfmToolCatalog.Capabilities(
                false, false, false, false, "", false, false, "", sixWithThreeEnabled);
        String mixedPrompt = LfmToolCatalog.systemPrompt(mixedCaps, java.util.Locale.US);
        assertTrue(mixedPrompt.contains("\"name\":\"mcp_mix_0\""));
        assertTrue(mixedPrompt.contains("\"name\":\"mcp_mix_2\""));
        assertFalse(mixedPrompt.contains("mcp_mix_3"));
        assertFalse("3 enabled out of 6 configured must not emit deferred search_tools hint",
                mixedPrompt.contains("Connected external/MCP tools"));

        // Oversized schema (> 4096 bytes) must NOT be promoted into core <tools>, staying deferred with hint.
        StringBuilder hugeDesc = new StringBuilder();
        for (int i = 0; i < 4500; i++) hugeDesc.append('x');
        LfmToolCatalog.ToolSpec hugeTool = new LfmToolCatalog.ToolSpec("mcp_huge_schema",
                "{\"name\":\"mcp_huge_schema\",\"defer_loading\":true,\"description\":\"" + hugeDesc + "\",\"parameters\":{\"type\":\"object\"}}",
                Collections.emptyList(), "mcp huge", true, c -> true);
        LfmToolCatalog.Capabilities hugeCaps = new LfmToolCatalog.Capabilities(
                false, false, false, false, "", false, false, "", Collections.singletonList(hugeTool));
        String hugePrompt = LfmToolCatalog.systemPrompt(hugeCaps, java.util.Locale.US);
        assertFalse("Oversized MCP schema (>4 KB) must stay out of core <tools>",
                hugePrompt.contains("\"name\":\"mcp_huge_schema\""));
        assertTrue("Oversized MCP schema must be advertised in deferred hint",
                hugePrompt.contains("Connected external/MCP tools") && hugePrompt.contains("mcp_huge_schema"));

        List<LfmToolCatalog.ToolSpec> sixTools = new java.util.ArrayList<>();
        for (int i = 0; i < 6; i++) {
            String n = "mcp_hub_tool_" + i;
            sixTools.add(new LfmToolCatalog.ToolSpec(n,
                    "{\"name\":\"" + n + "\",\"defer_loading\":true,\"description\":\"Tool " + i + "\",\"parameters\":{\"type\":\"object\"}}",
                    Collections.emptyList(), "mcp hub tool", true, c -> true));
        }
        LfmToolCatalog.Capabilities largeCaps = new LfmToolCatalog.Capabilities(
                false, false, false, false, "", false, false, "", sixTools);
        String largePrompt = LfmToolCatalog.systemPrompt(largeCaps, java.util.Locale.US);
        assertTrue("Large MCP tool set (>4) must advertise tool names for search_tools",
                largePrompt.contains("Connected external/MCP tools") && largePrompt.contains("mcp_hub_tool_0"));
        assertFalse("Large MCP tool set (>4) should stay deferred out of <tools> schemas",
                largePrompt.contains("\"name\":\"mcp_hub_tool_0\""));
    }
}
