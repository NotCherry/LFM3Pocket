# ADR 0055 — Confirmed Workspace `fs_write` and Bounded Direct MCP Tool Promotion

- Status: Accepted
- Date: 2026-12-06
- Related: [#388](https://github.com/NotCherry/LFM3Pocket/pull/388), [ADR 0001](0001-arm64-dotprod-and-kv-residency.md), [ADR 0025](0025-taint-aware-tool-confirmation.md), [ADR 0035](0035-local-workspace-deferred-tools-pdf.md), [ADR 0036](0036-mcp-shortcuts-and-offline-contacts.md), [`MCP_AND_WORKSPACE.md`](../MCP_AND_WORKSPACE.md)

## Context

Real-device testing of workspace file creation and live MCP Streamable HTTP servers (`2025-11-25`) surfaced two usability gaps in [ADR 0035](0035-local-workspace-deferred-tools-pdf.md) and [ADR 0036](0036-mcp-shortcuts-and-offline-contacts.md):

1. **Non-Markdown workspace files had no creation tool:** `note_create` always generates YAML-frontmatter Markdown notes (`*.md`), so asking Hanami to create a script, config, JSON, or CSV file inside the mounted workspace failed or forced an unwanted `.md` wrapper.
2. **Small on-device models (LFM3 1.7B–2B) struggled to discover a small user-configured MCP toolset in 2 turns:** Under ADR 0035 §3 and ADR 0036 §3, every MCP tool stayed deferred behind `search_tools`. When a user deliberately connected 1–4 tools from a local Termux or personal MCP server, small models frequently skipped `search_tools` or guessed tool names instead of loading the schema first.
3. **Unbounded schema promotion would break ADR 0001 KV prefix reuse:** Promoting arbitrary MCP schemas without a byte cap could inject tens of kilobytes into `<tools>`, bloating mobile prefill on every cold turn.

## Decision

1. **Add confirmed `fs_write` workspace tool (amends [ADR 0035](0035-local-workspace-deferred-tools-pdf.md) §2–§3):**
   - `fs_write(path, content)` creates a new relative file inside the mounted SAF workspace with bounded content (`<= 16,000` chars), never overwrites an existing file, and blocks hidden dot-prefixed path segments (such as `.obsidian`, `.git`, `.hanami-trash`) so untrusted prompts cannot plant hidden plugin/config files.
   - `fs_write` writes the exact normalized relative path displayed on the confirmation card (no silent root-folder stripping after approval) and shows `Size: N chars · M lines` plus a scrollable inline preview (up to 4,000 chars with explicit truncation notice above 4,000 chars), satisfying ADR 0035 §2 and [ADR 0025](0025-taint-aware-tool-confirmation.md).
   - File creation resolves MIME types via `MimeTypeMap` (with explicit Markdown/JSON/CSV/text defaults and `application/octet-stream` fallback only for unknown extensions) so SAF providers (Drive, Nextcloud, OEM files) retain accurate MIME metadata.
2. **Bounded direct promotion of small enabled MCP/shortcut toolsets (amends [ADR 0035](0035-local-workspace-deferred-tools-pdf.md) §3 & [ADR 0036](0036-mcp-shortcuts-and-offline-contacts.md) §3):**
   - When the user has **`<= 4` enabled** external/MCP tools, `LfmToolCatalog` promotes them directly into `<tools>` **subject to a strict 4,096-byte total UTF-8 serialized schema budget** (`MAX_DIRECT_EXTRA_SCHEMA_BYTES = 4096`), stripping `"defer_loading":true` from promoted definitions so the model receives consistent schemas.
   - Any enabled external/MCP tool that exceeds the 4-tool count cap or the 4,096-byte schema budget stays deferred and is advertised by name in the system prompt for `search_tools` discovery (computed by a single shared partition helper so `<tools>` and the `search_tools` hint can never disagree).
   - **KV prefix tradeoff:** Enabling or disabling a promoted MCP server changes the static `<tools>` block and invalidates the cached KV prefix once per configuration change; during normal chatting with a stable tool set, KV prefix reuse ([ADR 0001](0001-arm64-dotprod-and-kv-residency.md)) remains fully intact.
3. **Off-main-thread, lock-free tool approval & loopback-only cleartext network policy:**
   - `ToolCoordinator.approve()` removes the proposal under lock and executes `handler.execute(...)` **outside** the monitor so slow MCP HTTP calls never block UI-thread `lookup()` / `propose*()` calls (preventing ANRs). Both `ToolOutcomePresenter` and `ToolConfirmationActivity` run approvals on shared background I/O pools (never the inference worker, per `AGENTS.md` §2.1).
   - `network_security_config.xml` restricts cleartext HTTP strictly to loopback (`127.0.0.1` and `localhost`), preserving defense-in-depth against cleartext Bearer token leakage on LAN networks ([ADR 0036](0036-mcp-shortcuts-and-offline-contacts.md) §4).

## Consequences

- Users with 1–4 compact MCP tools get reliable 1-turn tool calling on small on-device models without bloating prefill beyond 4 KB.
- Larger MCP servers or verbose (>4 KB) schemas stay deferred via `search_tools` with an accurate name hint.
- `fs_write` enables general file creation (`.py`, `.json`, `.txt`, `.csv`, `.md`) inside the user's vault while preventing silent overwrites, dot-directory writes, or hidden-payload approvals.

## Alternatives considered

- **Promote all enabled MCP tools unconditionally:** Rejected. Large MCP servers (15–50 tools or 32 KB schemas) would blow up prefill latency and context budgets on phones.
- **Keep every MCP tool deferred even when only 1 tool is configured:** Rejected. Live testing on LFM3-1.7B showed frequent 1-turn misses when the model had no schema for a user's sole connected MCP tool.
- **Allow cleartext HTTP for `*.local` / `*.lan` in `network_security_config.xml`:** Rejected. Weakens app-wide transport security for Bearer tokens on shared LANs; LAN deployments should use HTTPS (Tailscale/Caddy).
