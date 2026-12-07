# ADR 0036 — Open MCP client, local shortcuts, and offline contacts

- Status: Accepted (reconstructed retrospectively)
- Date: 2026-11-25
- Related: [#327](https://github.com/NotCherry/LFM3Pocket/pull/327), [ADR 0015](0015-loopback-api-local-only.md), [ADR 0017](0017-message-tools-open-composer.md), [ADR 0025](0025-taint-aware-tool-confirmation.md), [ADR 0035](0035-local-workspace-deferred-tools-pdf.md), [`MCP_AND_WORKSPACE.md`](../MCP_AND_WORKSPACE.md)
- Amended by: [ADR 0044](0044-mcp-protocol-version-negotiation.md) (2026-11-29, [#350](https://github.com/NotCherry/LFM3Pocket/pull/350) — protocol version negotiation and Streamable HTTP only); [ADR 0055](0055-workspace-fs-write-and-mcp-tool-promotion.md) (2026-12-06, [#388](https://github.com/NotCherry/LFM3Pocket/pull/388) — bounded direct promotion of `<= 4` enabled MCP/shortcut tools within a 4,096-byte schema budget, typed schema coercion including `anyOf`/`oneOf`, and loopback-only cleartext network security config)
- Amended: 2026-12-07 ([#396](https://github.com/NotCherry/LFM3Pocket/pull/396): §3 strikes the original deferred-discovery clause; §4 keeps the private-LAN HTTP opt-in struck as superseded by ADR 0055)

## Context

The on-device tool list cannot name every app a user runs. People already have local deep links (notes, maps, automation) and, on the same phone or home network, Model Context Protocol servers. Message drafts also need a real phone number, which means reading contacts.

Each of those reaches outside the model process. A remote tool result, a contact record, or a shortcut the model fills in can carry instructions. Treating any of them as authority would let outside text act on the phone. Hanami also refuses a proprietary cloud SDK as the only way to call tools.

## Decision

1. **Contacts are an opt-in offline lookup.** The user grants read access. The model can search name, number, or email, within a small result cap, so a message draft can be addressed. Results are untrusted data. Hanami still does not send the message; the composer opens for the user ([ADR 0017](0017-message-tools-open-composer.md)).
2. **Shortcuts are user-defined URI templates.** The user writes the template and its placeholders (for example a notes app or a map search). The model supplies the placeholder values. Schemes that can read files, inject script, or retarget an arbitrary intent are rejected: `file`, `content`, `javascript`, `intent`, `data`, and `blob`. Every launch shows the rendered URI and waits for confirmation. Shortcuts are discovered as deferred tools ([ADR 0035](0035-local-workspace-deferred-tools-pdf.md)), except the small direct set in [ADR 0055](0055-workspace-fs-write-and-mcp-tool-promotion.md).
3. **MCP is a client, not a bundled vendor SDK.** The user adds a server URL and an optional bearer token. The client speaks Streamable HTTP JSON-RPC: initialize, list tools, and call a tool, accepting either a JSON body or a server-sent event stream. Synced tool definitions are cached on the device ~~and discovered the same way as other deferred tools~~, so a later turn can list them with the network off. A few enabled tools, within a small count and schema budget, are offered directly; a larger set stays discoverable ([ADR 0055](0055-workspace-fs-write-and-mcp-tool-promotion.md)).
4. **MCP endpoints follow the offline-first network rule.** Loopback HTTP is allowed, including in airplane mode, for a server on the same phone. ~~Private-LAN HTTP is allowed only after the user opts in.~~ Superseded by [ADR 0055](0055-workspace-fs-write-and-mcp-tool-promotion.md): cleartext HTTP is allowed only to loopback, and a private-LAN host uses HTTPS. Every public host must be HTTPS. The bearer token is stored in app-private settings and sent only to that server.
5. **MCP calls are confirmed, and replies are untrusted.** The confirmation shows the server, the tool, and the arguments. Responses cannot authorize a device action ([ADR 0025](0025-taint-aware-tool-confirmation.md)). This is separate from the loopback prompt API, which accepts prompts and cannot approve tools ([ADR 0015](0015-loopback-api-local-only.md)).

## Consequences

- Contacts, local deep links, and a loopback MCP server work without internet. A remote MCP server is optional and obvious in Settings.
- A malicious note, contact, or MCP payload can ask for an action. It cannot perform one. The user still confirms writes, launches, and MCP calls.
- Cached MCP definitions can go stale until the user syncs again. That is the cost of keeping discovery offline.
- Blocked shortcut schemes mean some automation apps need an `https` or app-specific link rather than a raw intent URI.

## Alternatives considered

- **A single vendor MCP SDK or a hosted tool broker.** Rejected. It would make offline and self-hosted servers second-class and add a dependency the app does not need.
- **Allow any URI scheme the model produces.** Rejected. `file`, `content`, `javascript`, `intent`, `data`, and `blob` can escape the “open a link” meaning of a shortcut.
- **Auto-run MCP tools the server marks as safe.** Rejected. The server is outside the trust boundary, so a call still waits for confirmation.
- **Read contacts by default.** Rejected. The permission is opt-in, and the records are untrusted context for drafting, not a directory the model may change.
