package com.notcherry.lfm3pocket;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Manages configured MCP servers, caches discovered tools for offline prompt/grammar loading,
 * and implements {@link ExternalToolProvider} so MCP tools work seamlessly via {@code search_tools}
 * and {@link ToolCoordinator} user confirmation.
 */
public final class McpToolProvider implements ExternalToolProvider {
    public interface Caller {
        List<McpServerConfig.ToolDef> listTools(McpServerConfig server) throws IOException;
        AndroidActionExecutor.ActionResult callTool(
                McpServerConfig server, String remoteToolName, Map<String, Object> arguments) throws IOException;
    }

    public static final Caller DEFAULT_CALLER = new Caller() {
        @Override public List<McpServerConfig.ToolDef> listTools(McpServerConfig server) throws IOException {
            return McpClient.listTools(server);
        }
        @Override public AndroidActionExecutor.ActionResult callTool(
                McpServerConfig server, String remoteToolName, Map<String, Object> arguments) throws IOException {
            return McpClient.callTool(server, remoteToolName, arguments);
        }
    };

    private static final class Resolved {
        final McpServerConfig server;
        final McpServerConfig.ToolDef tool;

        Resolved(McpServerConfig server, McpServerConfig.ToolDef tool) {
            this.server = server;
            this.tool = tool;
        }
    }

    private final Supplier<String> readJson;
    private final Consumer<String> writeJson;
    private final Caller caller;

    public McpToolProvider(Supplier<String> readJson, Consumer<String> writeJson) {
        this(readJson, writeJson, DEFAULT_CALLER);
    }

    public McpToolProvider(Supplier<String> readJson, Consumer<String> writeJson, Caller caller) {
        if (readJson == null || writeJson == null || caller == null) {
            throw new IllegalArgumentException("Missing MCP provider dependencies");
        }
        this.readJson = readJson;
        this.writeJson = writeJson;
        this.caller = caller;
    }

    public List<McpServerConfig> listServers() {
        return McpServerConfig.deserializeList(readJson.get());
    }

    public void addOrReplace(McpServerConfig config) {
        if (config == null) throw new IllegalArgumentException("config is required");
        List<McpServerConfig> current = new ArrayList<>(listServers());
        current.removeIf(s -> s.id.equals(config.id));
        if (current.size() >= 16) {
            throw new IllegalStateException("Maximum of 16 MCP servers reached");
        }
        current.add(config);
        writeJson.accept(McpServerConfig.serializeList(current));
    }

    public boolean remove(String serverId) {
        List<McpServerConfig> current = new ArrayList<>(listServers());
        boolean removed = current.removeIf(s -> s.id.equals(serverId));
        if (removed) writeJson.accept(McpServerConfig.serializeList(current));
        return removed;
    }

    /** Queries {@code tools/list} on one configured server and persists the discovered tools. */
    public List<McpServerConfig.ToolDef> syncServer(String serverId) throws IOException {
        List<McpServerConfig> current = new ArrayList<>(listServers());
        for (int i = 0; i < current.size(); i++) {
            McpServerConfig s = current.get(i);
            if (s.id.equals(serverId)) {
                List<McpServerConfig.ToolDef> discovered = caller.listTools(s);
                current.set(i, s.withCachedTools(discovered));
                writeJson.accept(McpServerConfig.serializeList(current));
                return discovered;
            }
        }
        throw new IOException("MCP server not found: " + serverId);
    }

    /**
     * Untrusted {@code destructiveHint} escalates to the taint-aware confirmation card (ADR 0025).
     * {@code readOnlyHint} never relaxes Hanami's required MCP confirmation.
     */
    public boolean destructiveHintRequiresTaintWarning(String wireName) {
        Resolved resolved = resolve(wireName);
        return resolved != null && resolved.tool.annotations.destructiveHint;
    }

    public McpServerConfig.ToolDef toolDefForWire(String wireName) {
        Resolved resolved = resolve(wireName);
        return resolved == null ? null : resolved.tool;
    }

    private Resolved resolve(String wireName) {
        if (wireName == null || !wireName.startsWith("mcp.")) return null;
        for (McpServerConfig s : listServers()) {
            if (!s.enabled) continue;
            for (McpServerConfig.ToolDef def : s.cachedTools) {
                if (wireName.equals(s.wireNameFor(def.name))) {
                    return new Resolved(s, def);
                }
            }
        }
        return null;
    }

    @Override public String providerId() { return "mcp"; }

    @Override public List<LfmToolCatalog.ToolSpec> discoverTools() {
        List<LfmToolCatalog.ToolSpec> out = new ArrayList<>();
        for (McpServerConfig s : listServers()) {
            if (!s.enabled) continue;
            for (McpServerConfig.ToolDef def : s.cachedTools) {
                out.add(s.toToolSpec(def));
            }
        }
        return out;
    }

    @Override public boolean supportsTool(String toolWireName) {
        return resolve(toolWireName) != null;
    }

    @Override public String formatForDisplay(String toolWireName, Map<String, Object> arguments) {
        Resolved resolved = resolve(toolWireName);
        StringBuilder out = new StringBuilder();
        if (resolved == null) {
            out.append("MCP tool\nName: ").append(toolWireName);
        } else {
            out.append("MCP tool: ").append(resolved.tool.name);
            out.append("\nServer: ").append(resolved.server.label);
            out.append("\nEndpoint: ").append(resolved.server.url);
        }
        if (arguments != null && !arguments.isEmpty()) {
            for (Map.Entry<String, Object> e : arguments.entrySet()) {
                String val = String.valueOf(e.getValue());
                if (val.length() > 160) val = val.substring(0, 157) + "…";
                out.append('\n').append(e.getKey()).append(": ").append(val);
            }
        }
        return out.toString();
    }

    @Override public AndroidActionExecutor.ActionResult execute(String toolWireName, Map<String, Object> arguments) {
        Resolved resolved = resolve(toolWireName);
        if (resolved == null) {
            return new AndroidActionExecutor.ActionResult(false, "MCP_TOOL_UNAVAILABLE",
                    "That MCP server or tool is disabled or no longer synced.");
        }
        try {
            Map<String, Object> coerced = coerceArgumentsForSchema(resolved.tool.inputSchemaJson, arguments);
            return caller.callTool(resolved.server, resolved.tool.name, coerced);
        } catch (IOException e) {
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return new AndroidActionExecutor.ActionResult(false, "MCP_CALL_FAILED",
                    "MCP call failed (" + resolved.server.label + "): " + msg);
        }
    }

    /**
     * Coerces string values produced by LFM3 XML tool calls ({@code <parameter=n>5</parameter>})
     * into the JSON types declared by the MCP tool's {@code inputSchema} ({@code integer},
     * {@code number}, {@code boolean}, {@code array}, {@code object}) so strict MCP servers
     * (FastMCP/Pydantic/Zod) accept typed arguments. Unparseable values are kept as-is.
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> coerceArgumentsForSchema(
            String inputSchemaJson, Map<String, Object> arguments) {
        if (arguments == null || arguments.isEmpty()) return Collections.emptyMap();
        Map<String, Object> props = extractSchemaProperties(inputSchemaJson);
        if (props.isEmpty()) return arguments;
        Map<String, Object> out = new java.util.LinkedHashMap<>(arguments.size());
        for (Map.Entry<String, Object> entry : arguments.entrySet()) {
            String key = entry.getKey();
            Object val = entry.getValue();
            if (val instanceof String) {
                Object propSpec = props.get(key);
                if (propSpec instanceof Map) {
                    val = coerceStringForProperty((String) val, (Map<String, Object>) propSpec);
                }
            }
            out.put(key, val);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> extractSchemaProperties(String inputSchemaJson) {
        if (inputSchemaJson == null || inputSchemaJson.trim().isEmpty()) return Collections.emptyMap();
        try {
            Object parsed = StrictToolJson.parseBounded(inputSchemaJson, 32_768, 8, 256);
            if (!(parsed instanceof Map)) return Collections.emptyMap();
            Object props = ((Map<String, Object>) parsed).get("properties");
            if (props instanceof Map) return (Map<String, Object>) props;
        } catch (IllegalArgumentException ignored) {
            // Malformed cached schema — leave raw arguments untouched.
        }
        return Collections.emptyMap();
    }

    private static Object coerceStringForProperty(String raw, Map<String, Object> propSpec) {
        String type = primarySchemaType(propSpec);
        if (type == null || "string".equals(type)) return raw;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return raw;
        if ("boolean".equals(type)) {
            if ("true".equalsIgnoreCase(trimmed)) return Boolean.TRUE;
            if ("false".equalsIgnoreCase(trimmed)) return Boolean.FALSE;
            return raw;
        }
        if ("integer".equals(type)) {
            // Intentionally rejects fractional strings (e.g. "5.0") rather than silently truncating.
            try {
                return Long.parseLong(trimmed);
            } catch (NumberFormatException ignored) {
                return raw;
            }
        }
        if ("number".equals(type)) {
            try {
                if (trimmed.indexOf('.') >= 0 || trimmed.indexOf('e') >= 0 || trimmed.indexOf('E') >= 0) {
                    double d = Double.parseDouble(trimmed);
                    return Double.isFinite(d) ? d : raw;
                }
                return Long.parseLong(trimmed);
            } catch (NumberFormatException ignored) {
                return raw;
            }
        }
        if ("array".equals(type) && trimmed.startsWith("[") && trimmed.endsWith("]")) {
            try {
                Object parsed = StrictToolJson.parseBounded(trimmed, 65_536, 8, 128);
                if (parsed instanceof List) return parsed;
            } catch (IllegalArgumentException ignored) {
                return raw;
            }
        }
        if ("object".equals(type) && trimmed.startsWith("{") && trimmed.endsWith("}")) {
            try {
                Object parsed = StrictToolJson.parseBounded(trimmed, 65_536, 8, 128);
                if (parsed instanceof Map) return parsed;
            } catch (IllegalArgumentException ignored) {
                return raw;
            }
        }
        return raw;
    }

    @SuppressWarnings("unchecked")
    private static String primarySchemaType(Map<String, Object> propSpec) {
        if (propSpec == null) return null;
        String direct = primaryTypeValue(propSpec.get("type"));
        if (direct != null) return direct;
        // Pydantic v2 / FastMCP emits Optional[T] as {"anyOf":[{"type":"integer"},{"type":"null"}]}
        // (or "oneOf") without a top-level "type"; pick the first non-null branch type.
        for (String unionKey : new String[] { "anyOf", "oneOf" }) {
            Object unionObj = propSpec.get(unionKey);
            if (!(unionObj instanceof List)) continue;
            for (Object branch : (List<?>) unionObj) {
                if (branch instanceof Map) {
                    String branchType = primaryTypeValue(((Map<String, Object>) branch).get("type"));
                    if (branchType != null) return branchType;
                }
            }
        }
        return null;
    }

    private static String primaryTypeValue(Object typeObj) {
        if (typeObj instanceof String) {
            String s = ((String) typeObj).trim().toLowerCase(java.util.Locale.ROOT);
            return s.isEmpty() || "null".equals(s) ? null : s;
        }
        if (typeObj instanceof List) {
            for (Object item : (List<?>) typeObj) {
                if (item instanceof String) {
                    String s = ((String) item).trim().toLowerCase(java.util.Locale.ROOT);
                    if (!s.isEmpty() && !"null".equals(s)) return s;
                }
            }
        }
        return null;
    }
}
