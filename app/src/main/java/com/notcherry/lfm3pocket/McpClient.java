package com.notcherry.lfm3pocket;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Lightweight pure-Java MCP Streamable HTTP (JSON-RPC 2.0) client — zero external SDK bloat,
 * 100% F-Droid compatible. Supports local Termux loopback servers, LAN homelabs (Home Assistant,
 * n8n, MetaMCP), and remote HTTPS MCP endpoints (Composio MCP, GitHub MCP, Notion MCP).
 */
public final class McpClient {
    private static final int CONNECT_TIMEOUT_MS = 8_000;
    private static final int READ_TIMEOUT_MS = 20_000;
    private static final int MAX_RESPONSE_BYTES = 512 * 1024;
    private static final int MAX_TOOLS_PER_SERVER = 64;
    private static final int MAX_TOOL_OUTPUT_CHARS = 12_000;
    private static final int SSE_RESUME_MAX_ATTEMPTS = 3;

    /** Protocol version requested during {@code initialize}. */
    static final String REQUEST_PROTOCOL_VERSION = "2025-11-25";

    private static final List<String> SUPPORTED_PROTOCOL_VERSIONS = Arrays.asList(
            "2025-11-25", "2025-06-18", "2025-03-26");

    private McpClient() {}

    /** Performs MCP {@code initialize} + {@code tools/list} and returns discovered tools. */
    @SuppressWarnings("unchecked")
    public static List<McpServerConfig.ToolDef> listTools(McpServerConfig server) throws IOException {
        validateServer(server);
        McpSession session = initializeSession(server);
        String body = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{}}";
        RpcResponse resp = postJsonRpc(server, session, body, 2);
        Map<String, Object> result = requireResultObject(resp.json);
        Object rawTools = result.get("tools");
        if (!(rawTools instanceof List)) {
            return java.util.Collections.emptyList();
        }
        List<McpServerConfig.ToolDef> out = new ArrayList<>();
        for (Object item : (List<?>) rawTools) {
            if (out.size() >= MAX_TOOLS_PER_SERVER) break;
            if (!(item instanceof Map)) continue;
            Map<String, Object> m = (Map<String, Object>) item;
            String name = m.get("name") instanceof String ? ((String) m.get("name")).trim() : "";
            if (name.isEmpty()) continue;
            String desc = m.get("description") instanceof String ? ((String) m.get("description")).trim() : "";
            List<String> keys = new ArrayList<>();
            String schemaJson = "{\"type\":\"object\",\"properties\":{}}";
            Object rawSchema = m.get("inputSchema");
            if (rawSchema instanceof Map) {
                Map<String, Object> schemaMap = (Map<String, Object>) rawSchema;
                Object props = schemaMap.get("properties");
                if (props instanceof Map) {
                    for (Object k : ((Map<?, ?>) props).keySet()) {
                        if (k instanceof String && !((String) k).isEmpty() && keys.size() < 24) {
                            keys.add((String) k);
                        }
                    }
                }
                schemaJson = toCompactJson(schemaMap);
                if (schemaJson.length() > 2048) {
                    schemaJson = buildMinimalSchema(keys);
                }
            }
            McpServerConfig.ToolAnnotations ann = parseToolAnnotations(m.get("annotations"));
            out.add(new McpServerConfig.ToolDef(name, desc, keys, schemaJson, ann));
        }
        return out;
    }

    /** Executes MCP {@code initialize} + {@code tools/call} and returns bounded text output. */
    @SuppressWarnings("unchecked")
    public static AndroidActionExecutor.ActionResult callTool(
            McpServerConfig server, String remoteToolName, Map<String, Object> arguments) throws IOException {
        validateServer(server);
        McpSession session = initializeSession(server);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("name", remoteToolName);
        params.put("arguments", arguments == null ? new LinkedHashMap<>() : arguments);
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("jsonrpc", "2.0");
        req.put("id", 3);
        req.put("method", "tools/call");
        req.put("params", params);

        RpcResponse resp = postJsonRpc(server, session, toCompactJson(req), 3);
        Map<String, Object> result = requireResultObject(resp.json);
        boolean isError = Boolean.TRUE.equals(result.get("isError"));
        String text = extractContentText(result.get("content"));
        if (text.isEmpty() && result.containsKey("structuredContent")) {
            text = toCompactJson(result.get("structuredContent"));
        }
        if (text.length() > MAX_TOOL_OUTPUT_CHARS) {
            text = text.substring(0, MAX_TOOL_OUTPUT_CHARS) + "… [truncated]";
        }
        if (isError) {
            return new AndroidActionExecutor.ActionResult(false, "MCP_TOOL_ERROR",
                    text.isEmpty() ? "MCP tool reported an error." : text);
        }
        return new AndroidActionExecutor.ActionResult(true, "MCP_OK",
                "UNTRUSTED_MCP " + (text.isEmpty() ? "Tool completed with no text output." : text));
    }

    @SuppressWarnings("unchecked")
    static McpServerConfig.ToolAnnotations parseToolAnnotations(Object raw) {
        if (!(raw instanceof Map)) {
            return McpServerConfig.ToolAnnotations.EMPTY;
        }
        Map<String, Object> m = (Map<String, Object>) raw;
        return new McpServerConfig.ToolAnnotations(
                Boolean.TRUE.equals(m.get("destructiveHint")),
                Boolean.TRUE.equals(m.get("readOnlyHint")),
                Boolean.TRUE.equals(m.get("idempotentHint")),
                Boolean.TRUE.equals(m.get("openWorldHint")));
    }

    private static void validateServer(McpServerConfig server) throws IOException {
        if (server == null) throw new IOException("Missing MCP server config");
        String err = McpEndpointPolicy.validationError(server.url, server.allowLanHttp);
        if (err != null) throw new IOException(err);
    }

    static final class McpSession {
        final String sessionId;
        final String protocolVersion;

        McpSession(String sessionId, String protocolVersion) {
            this.sessionId = sessionId == null ? "" : sessionId;
            this.protocolVersion = protocolVersion == null ? "" : protocolVersion;
        }
    }

    private static McpSession initializeSession(McpServerConfig server) throws IOException {
        String initBody = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{"
                + "\"protocolVersion\":\"" + REQUEST_PROTOCOL_VERSION + "\","
                + "\"capabilities\":{},"
                + "\"clientInfo\":{\"name\":\"Hanami\",\"version\":\"1.0\"}}}";
        RpcResponse init = postJsonRpc(server, null, initBody, 1);
        Map<String, Object> result = requireResultObject(init.json);
        String negotiated = negotiateProtocolVersion(result.get("protocolVersion"));
        McpSession session = new McpSession(init.sessionId, negotiated);
        try {
            postNotificationBestEffort(server, session,
                    "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
        } catch (IOException ignored) {}
        return session;
    }

    static String negotiateProtocolVersion(Object serverVersion) throws IOException {
        if (!(serverVersion instanceof String)) {
            throw new IOException("MCP server did not return a protocolVersion.");
        }
        String v = ((String) serverVersion).trim();
        if (v.isEmpty()) {
            throw new IOException("MCP server returned an empty protocolVersion.");
        }
        if (!SUPPORTED_PROTOCOL_VERSIONS.contains(v)) {
            throw new IOException("Unsupported MCP protocol version negotiated by server: " + v
                    + " (supported: " + SUPPORTED_PROTOCOL_VERSIONS + ").");
        }
        return v;
    }

    private static final class RpcResponse {
        final Map<String, Object> json;
        final String sessionId;

        RpcResponse(Map<String, Object> json, String sessionId) {
            this.json = json;
            this.sessionId = sessionId;
        }
    }

    private static void postNotificationBestEffort(McpServerConfig server, McpSession session, String payload)
            throws IOException {
        HttpURLConnection conn = openConnection(server, "POST", session);
        try {
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
            conn.getResponseCode();
        } finally {
            conn.disconnect();
        }
    }

    @SuppressWarnings("unchecked")
    private static RpcResponse postJsonRpc(
            McpServerConfig server, McpSession session, String payload, int expectedId) throws IOException {
        HttpURLConnection conn = openConnection(server, "POST", session);
        try {
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
            int code = conn.getResponseCode();
            String respSession = conn.getHeaderField("Mcp-Session-Id");
            if (respSession == null || respSession.trim().isEmpty()) {
                respSession = session == null ? null : session.sessionId;
            }
            InputStream stream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            if (code < 200 || code >= 300) {
                String body = readBounded(stream, MAX_RESPONSE_BYTES);
                throw new IOException("MCP server returned HTTP " + code
                        + (body.isEmpty() ? "" : ": " + truncate(body, 160)));
            }
            String contentType = conn.getContentType() == null ? "" : conn.getContentType().toLowerCase(Locale.ROOT);
            McpSession activeSession = session == null
                    ? new McpSession(respSession, "")
                    : new McpSession(
                            respSession != null && !respSession.isEmpty() ? respSession : session.sessionId,
                            session.protocolVersion);
            Map<String, Object> json;
            if (contentType.contains("text/event-stream")) {
                SseParseResult parsed = readSseUntilResponse(stream, expectedId, MAX_RESPONSE_BYTES);
                if (parsed.responseJson == null && parsed.lastEventId != null && !parsed.lastEventId.isEmpty()) {
                    json = resumeSseForResponse(server, activeSession, parsed.lastEventId, expectedId);
                } else if (parsed.responseJson == null) {
                    throw new IOException("MCP SSE stream ended before JSON-RPC response id=" + expectedId + ".");
                } else {
                    json = parsed.responseJson;
                }
            } else {
                String body = readBounded(stream, MAX_RESPONSE_BYTES);
                String jsonText = body.trim();
                if (jsonText.isEmpty()) {
                    throw new IOException("MCP server returned an empty JSON-RPC response.");
                }
                Object parsed;
                try {
                    parsed = StrictToolJson.parseBounded(jsonText, MAX_RESPONSE_BYTES, 12, 256);
                } catch (IllegalArgumentException e) {
                    throw new IOException("MCP server returned invalid or oversized JSON.");
                }
                if (!(parsed instanceof Map)) {
                    throw new IOException("MCP server response must be a JSON object.");
                }
                json = (Map<String, Object>) parsed;
            }
            return new RpcResponse(json, respSession);
        } finally {
            conn.disconnect();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> resumeSseForResponse(
            McpServerConfig server, McpSession session, String lastEventId, int expectedId) throws IOException {
        String resumeFrom = lastEventId;
        for (int attempt = 0; attempt < SSE_RESUME_MAX_ATTEMPTS; attempt++) {
            HttpURLConnection conn = openConnection(server, "GET", session);
            conn.setRequestProperty("Last-Event-ID", resumeFrom);
            conn.setRequestProperty("Accept", "text/event-stream");
            try {
                int code = conn.getResponseCode();
                InputStream stream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
                if (code < 200 || code >= 300) {
                    String body = readBounded(stream, MAX_RESPONSE_BYTES);
                    throw new IOException("MCP SSE resume returned HTTP " + code
                            + (body.isEmpty() ? "" : ": " + truncate(body, 160)));
                }
                String contentType = conn.getContentType() == null ? "" : conn.getContentType().toLowerCase(Locale.ROOT);
                if (!contentType.contains("text/event-stream")) {
                    throw new IOException("MCP SSE resume expected text/event-stream.");
                }
                SseParseResult parsed = readSseUntilResponse(stream, expectedId, MAX_RESPONSE_BYTES);
                if (parsed.responseJson != null) {
                    return parsed.responseJson;
                }
                if (parsed.lastEventId != null && !parsed.lastEventId.isEmpty()) {
                    resumeFrom = parsed.lastEventId;
                    continue;
                }
                throw new IOException("MCP SSE resume stream ended before JSON-RPC response id=" + expectedId + ".");
            } finally {
                conn.disconnect();
            }
        }
        throw new IOException("MCP SSE resume exhausted " + SSE_RESUME_MAX_ATTEMPTS
                + " attempts without JSON-RPC response id=" + expectedId + ".");
    }

    static final class SseParseResult {
        final Map<String, Object> responseJson;
        final String lastEventId;

        SseParseResult(Map<String, Object> responseJson, String lastEventId) {
            this.responseJson = responseJson;
            this.lastEventId = lastEventId;
        }
    }

    @SuppressWarnings("unchecked")
    static SseParseResult readSseUntilResponse(InputStream in, int expectedId, int maxBytes) throws IOException {
        if (in == null) {
            return new SseParseResult(null, null);
        }
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        StringBuilder dataBuffer = new StringBuilder();
        String lastEventId = null;
        String latestEventId = null;
        int totalBytes = 0;

        while (true) {
            String line = reader.readLine();
            if (line == null) {
                break;
            }
            totalBytes += line.getBytes(StandardCharsets.UTF_8).length + 1;
            if (totalBytes > maxBytes) {
                throw new IOException("MCP SSE stream exceeded " + (maxBytes / 1024) + " KB limit.");
            }
            if (line.isEmpty()) {
                if (dataBuffer.length() > 0) {
                    String data = dataBuffer.toString();
                    dataBuffer.setLength(0);
                    Map<String, Object> rpc = tryParseJsonRpc(data);
                    if (rpc != null && jsonRpcIdMatches(rpc.get("id"), expectedId)) {
                        return new SseParseResult(rpc, latestEventId);
                    }
                }
                continue;
            }
            if (line.startsWith(":")) {
                continue;
            }
            int colon = line.indexOf(':');
            String field = colon >= 0 ? line.substring(0, colon) : line;
            String value = colon >= 0 ? stripSseValue(line.substring(colon + 1)) : "";
            if ("data".equals(field)) {
                if (dataBuffer.length() > 0) dataBuffer.append('\n');
                dataBuffer.append(value);
            } else if ("id".equals(field) && !value.isEmpty()) {
                latestEventId = value;
                lastEventId = value;
            }
        }
        if (dataBuffer.length() > 0) {
            Map<String, Object> rpc = tryParseJsonRpc(dataBuffer.toString());
            if (rpc != null && jsonRpcIdMatches(rpc.get("id"), expectedId)) {
                return new SseParseResult(rpc, latestEventId);
            }
        }
        return new SseParseResult(null, lastEventId);
    }

    private static String stripSseValue(String value) {
        if (value.isEmpty()) return "";
        if (value.charAt(0) == ' ') return value.substring(1);
        return value;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> tryParseJsonRpc(String data) {
        if (data == null || data.isEmpty() || data.charAt(0) != '{') return null;
        try {
            Object parsed = StrictToolJson.parseBounded(data, MAX_RESPONSE_BYTES, 12, 256);
            if (parsed instanceof Map) {
                return (Map<String, Object>) parsed;
            }
        } catch (RuntimeException ignored) {}
        return null;
    }

    static boolean jsonRpcIdMatches(Object id, int expectedId) {
        if (id instanceof Number) {
            return ((Number) id).intValue() == expectedId;
        }
        if (id instanceof String) {
            try {
                return Integer.parseInt((String) id) == expectedId;
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return false;
    }

    /** Legacy helper used in unit tests for static SSE fixture strings. */
    static String extractSseJsonPayload(String sse) {
        SseParseResult result;
        try {
            byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
            result = readSseUntilResponse(new java.io.ByteArrayInputStream(bytes), 2, MAX_RESPONSE_BYTES);
            if (result.responseJson != null) {
                return toCompactJson(result.responseJson);
            }
            result = readSseUntilResponse(new java.io.ByteArrayInputStream(bytes), 1, MAX_RESPONSE_BYTES);
            if (result.responseJson != null) {
                return toCompactJson(result.responseJson);
            }
        } catch (IOException e) {
            return "";
        }
        return "";
    }

    private static HttpURLConnection openConnection(McpServerConfig server, String method, McpSession session)
            throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(server.url).openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setRequestMethod(method);
        if ("POST".equals(method)) {
            conn.setDoOutput(true);
        }
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setRequestProperty("Accept", "application/json, text/event-stream");
        conn.setRequestProperty("User-Agent", "Hanami/1.0 (Android; MCP-Client)");
        if (server.bearerToken != null && !server.bearerToken.isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + server.bearerToken);
        }
        if (session != null) {
            if (!session.sessionId.isEmpty()) {
                conn.setRequestProperty("Mcp-Session-Id", session.sessionId);
            }
            if (!session.protocolVersion.isEmpty()) {
                conn.setRequestProperty("MCP-Protocol-Version", session.protocolVersion);
            }
        }
        if ("POST".equals(method)) {
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        }
        return conn;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> requireResultObject(Map<String, Object> rpc) throws IOException {
        Object err = rpc.get("error");
        if (err instanceof Map) {
            Object msg = ((Map<String, Object>) err).get("message");
            throw new IOException("MCP error: " + (msg == null ? err.toString() : String.valueOf(msg)));
        }
        Object result = rpc.get("result");
        if (!(result instanceof Map)) {
            throw new IOException("MCP response missing result object.");
        }
        return (Map<String, Object>) result;
    }

    @SuppressWarnings("unchecked")
    private static String extractContentText(Object rawContent) {
        if (!(rawContent instanceof List)) return "";
        StringBuilder sb = new StringBuilder();
        for (Object item : (List<?>) rawContent) {
            if (!(item instanceof Map)) continue;
            Map<String, Object> m = (Map<String, Object>) item;
            Object text = m.get("text");
            if (text instanceof String && !((String) text).isEmpty()) {
                if (sb.length() > 0) sb.append('\n');
                sb.append((String) text);
            }
        }
        return sb.toString().trim();
    }

    private static String readBounded(InputStream in, int maxBytes) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            if (total + n > maxBytes) {
                throw new IOException("MCP response exceeded " + (maxBytes / 1024) + " KB limit.");
            }
            out.write(buf, 0, n);
            total += n;
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String buildMinimalSchema(List<String> keys) {
        StringBuilder sb = new StringBuilder("{\"type\":\"object\",\"properties\":{");
        for (int i = 0; i < keys.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append('"').append(CustomShortcut.escapeJson(keys.get(i))).append("\":{\"type\":\"string\"}");
        }
        sb.append("}}");
        return sb.toString();
    }

    static String toCompactJson(Object value) {
        if (value == null) return "null";
        if (value instanceof Boolean || value instanceof Number) return String.valueOf(value);
        if (value instanceof String) return "\"" + CustomShortcut.escapeJson((String) value) + "\"";
        if (value instanceof Map) {
            StringBuilder sb = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                if (!first) sb.append(',');
                sb.append('"').append(CustomShortcut.escapeJson(String.valueOf(entry.getKey()))).append("\":");
                sb.append(toCompactJson(entry.getValue()));
                first = false;
            }
            return sb.append('}').toString();
        }
        if (value instanceof List) {
            StringBuilder sb = new StringBuilder("[");
            List<?> list = (List<?>) value;
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(toCompactJson(list.get(i)));
            }
            return sb.append(']').toString();
        }
        return "\"" + CustomShortcut.escapeJson(String.valueOf(value)) + "\"";
    }

    private static String truncate(String s, int max) {
        String clean = s.replace('\n', ' ').replace('\r', ' ').trim();
        return clean.length() <= max ? clean : clean.substring(0, max) + "…";
    }
}