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

    @Test public void sseParser_ignoresNotificationsAndMatchesById() throws Exception {
        String sse = ""
                + "event: message\n"
                + "data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/ping\"}\n"
                + "\n"
                + "event: message\n"
                + "data: {\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[]}}\n"
                + "\n";
        McpClient.SseParseResult parsed = McpClient.readSseUntilResponse(
                new java.io.ByteArrayInputStream(sse.getBytes(StandardCharsets.UTF_8)), 2, 64_000);
        assertNotNull(parsed.responseJson);
        assertTrue(parsed.responseJson.containsKey("result"));
    }

    @Test public void sseParser_handlesMultilineData() throws Exception {
        String sse = ""
                + "data: {\n"
                + "data:   \"jsonrpc\": \"2.0\",\n"
                + "data:   \"id\": 5,\n"
                + "data:   \"result\": {\"ok\": true}\n"
                + "data: }\n"
                + "\n";
        McpClient.SseParseResult parsed = McpClient.readSseUntilResponse(
                new java.io.ByteArrayInputStream(sse.getBytes(StandardCharsets.UTF_8)), 5, 64_000);
        assertNotNull(parsed.responseJson);
        assertTrue(parsed.responseJson.containsKey("result"));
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
                        handleMockMcpRequest(socket, seenAuth, seenSessionOnCall, protocolHeaders, MockMode.STANDARD);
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

            for (String h : protocolHeaders) {
                assertTrue("Expected MCP-Protocol-Version on post-init request: " + h,
                        h.contains("MCP-Protocol-Version: 2025-11-25"));
            }

            LfmToolCatalog.Capabilities caps = new LfmToolCatalog.Capabilities(
                    false, false, false, false, "", false, false, "", provider.discoverTools());
            LfmToolCatalog.SearchResult sr = LfmToolCatalog.searchTools("git", caps, 5);
            assertTrue(sr.formattedToolResponse.contains("\"name\":\"mcp.termux.git_status\""));

            ToolRegistry registry = new ToolRegistry(() -> 1000L, Collections.singletonList(provider));
            ToolRegistry.Parsed parsed = registry.parse(
                    "{\"tool\":\"mcp.termux.git_status\",\"arguments\":{\"repo\":\"notes\"}}");
            assertTrue(parsed.message, parsed.isValid());
            assertEquals(ToolCoordinator.Risk.CONFIRM, McpToolProvider.riskForTool(tools.get(0)));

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
        }
    }

    @Test public void mcpAnnotations_tightenConfirmationOnly() throws Exception {
        McpServerConfig.ToolDef destructive = new McpServerConfig.ToolDef(
                "wipe", "wipe", Collections.emptyList(), "{}",
                new McpServerConfig.ToolAnnotations(true, false, false, false));
        McpServerConfig.ToolDef readOnly = new McpServerConfig.ToolDef(
                "read", "read", Collections.emptyList(), "{}",
                new McpServerConfig.ToolAnnotations(false, true, false, false));
        assertEquals(ToolCoordinator.Risk.CONFIRM, McpToolProvider.riskForTool(destructive));
        assertEquals(ToolCoordinator.Risk.CONFIRM, McpToolProvider.riskForTool(readOnly));

        String[] storedJson = { "[]" };
        McpToolProvider provider = new McpToolProvider(() -> storedJson[0], json -> storedJson[0] = json);
        provider.addOrReplace(new McpServerConfig(
                "lab", "Lab", "https://example.com/mcp", "", true, false,
                Collections.singletonList(readOnly)));
        ToolRegistry registry = new ToolRegistry(() -> 1000L, Collections.singletonList(provider));
        ToolRegistry.Parsed parsed = registry.parse(
                "{\"tool\":\"mcp.lab.read\",\"arguments\":{}}");
        assertTrue(parsed.isValid());
        assertTrue(parsed.request instanceof ToolRegistry.ExternalToolRequest);
        ToolRegistry.ExternalToolRequest ext = (ToolRegistry.ExternalToolRequest) parsed.request;
        assertTrue(ext.mcpReadOnlyHint);
        assertEquals(ToolCoordinator.Risk.CONFIRM, ToolCoordinator.risk(ext));
    }

    @Test public void mcpClient_sseDisconnectResumesWithLastEventId() throws Exception {
        AtomicInteger resumeGets = new AtomicInteger(0);
        try (ServerSocket server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            int port = server.getLocalPort();
            Thread thread = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket socket = server.accept()) {
                        handleMockMcpRequest(socket, new AtomicReference<>(), new AtomicReference<>(),
                                new ConcurrentLinkedQueue<>(), MockMode.RESUME_LIST);
                        resumeGets.incrementAndGet();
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
            assertTrue("expected at least one GET resume", resumeGets.get() >= 1);
        }
    }

    @Test public void mcpClient_rejectsUnsupportedNegotiatedVersion() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            int port = server.getLocalPort();
            Thread thread = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket socket = server.accept()) {
                        handleMockMcpRequest(socket, new AtomicReference<>(), new AtomicReference<>(),
                                new ConcurrentLinkedQueue<>(), MockMode.UNSUPPORTED_VERSION);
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

    private enum MockMode { STANDARD, RESUME_LIST, UNSUPPORTED_VERSION }

    private static void handleMockMcpRequest(
            Socket socket,
            AtomicReference<String> seenAuth,
            AtomicReference<String> seenSessionOnCall,
            ConcurrentLinkedQueue<String> protocolHeaders,
            MockMode mode) throws IOException {
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        String requestLine = reader.readLine();
        if (requestLine == null) return;
        boolean isGet = requestLine.startsWith("GET");
        int contentLength = 0;
        String sessionHeader = "";
        String lastEventId = "";
        String line;
        while ((line = reader.readLine()) != null && !line.isEmpty()) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                String k = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String v = line.substring(colon + 1).trim();
                if ("content-length".equals(k)) contentLength = Integer.parseInt(v);
                else if ("authorization".equals(k)) seenAuth.set(v);
                else if ("mcp-session-id".equals(k)) sessionHeader = v;
                else if ("mcp-protocol-version".equals(k)) protocolHeaders.add("MCP-Protocol-Version: " + v);
                else if ("last-event-id".equals(k)) lastEventId = v;
            }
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
        } else if (body.contains("\"method\":\"tools/list\"")) {
            if (mode == MockMode.RESUME_LIST && lastEventId.isEmpty()) {
                contentType = "text/event-stream";
                responseBody = "id: evt-prime\n"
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
}