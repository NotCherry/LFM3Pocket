# ADR 0044 — MCP protocol version negotiation

- Status: Accepted
- Date: 2026-11-29
- Related: [#350](https://github.com/NotCherry/LFM3Pocket/pull/350), [ADR 0036](0036-mcp-shortcuts-and-offline-contacts.md), [ADR 0025](0025-taint-aware-tool-confirmation.md), [ADR 0032](0032-property-based-tests-for-trust-boundary-parsers.md), [`MCP_AND_WORKSPACE.md`](../MCP_AND_WORKSPACE.md)

## Context

[ADR 0036](0036-mcp-shortcuts-and-offline-contacts.md) decides that Hanami is an MCP client, not a bundled vendor SDK. Decision 3 describes the transport in general terms: Streamable HTTP JSON-RPC for initialize, list tools, and call, accepting either a JSON body or a server-sent event stream. It records no decision about which protocol releases that client will speak, how a version is negotiated, whether an interrupted stream can resume, or whether the older HTTP+SSE-only transport stays in scope.

The Model Context Protocol has already moved. A server answers initialize with a protocol version, and a client that continues on a version it does not implement will misread later messages. The `2024-11-05` release used a separate HTTP+SSE transport. Later releases replace that transport with Streamable HTTP. Tool definitions may also carry annotations. Those annotations come from the server, which sits outside the trust boundary ([ADR 0025](0025-taint-aware-tool-confirmation.md)).

[#350](https://github.com/NotCherry/LFM3Pocket/pull/350) shipped this compatibility policy. This record is that decision. The user-facing steps stay in [`MCP_AND_WORKSPACE.md`](../MCP_AND_WORKSPACE.md).

## Decision

1. **Target the current specification release.** The client requests protocol `2025-11-25` when it initializes.
2. **Negotiate inside an explicit supported set, and fail fast outside it.** The versions the client will continue with are `2025-11-25`, `2025-06-18`, and `2025-03-26`. A negotiated version outside that set is a clear error, before any later request is sent.
3. **Streamable HTTP only.** The legacy `2024-11-05` HTTP+SSE-only transport is out of scope. A server on that transport needs Streamable HTTP on `2025-03-26` or newer, or a compatibility gateway in front of it.
4. **Carry the negotiated version and the session on every later request.** After initialize, each request in that operation sends the protocol version that was agreed and the session id the server issued. A session lasts one operation. Listing tools and calling a tool each initialize again. The client does not end the session with an HTTP DELETE when the operation finishes. Reusing a session across operations, or terminating it, would be a different decision.
5. **Parse streams incrementally, and resume only when the server names events.** An event stream is read as it arrives. Notifications and server requests interleaved with the response are ignored, except `ping`, which gets a bounded number of empty replies. Other server requests, including sampling and elicitation, get no reply: the client does not declare those capabilities. A response is matched by its id. When the server attaches event ids, an interrupted stream resumes from the last id seen, with a bounded number of retries. A server that sends no event ids cannot be resumed; the interruption is a clear error.
6. **Server tool annotations are untrusted and may only tighten confirmation.** They are kept with the synced tool definition. They cannot loosen a confirmation the user would otherwise see. The confirmation rule itself stays in [ADR 0025](0025-taint-aware-tool-confirmation.md).

Event-stream extraction remains a trust-boundary parser. Its properties stay with [ADR 0032](0032-property-based-tests-for-trust-boundary-parsers.md) and change when this parsing contract changes.

## Consequences

- A server on a supported Streamable HTTP release works, including one that negotiates an older release inside the set. A server outside the set, or one that speaks only the legacy HTTP+SSE transport, fails with a clear error instead of a half-understood session.
- The supported set is part of the decision. When the specification publishes a newer release, the set has to be revisited: add that release, or keep failing it on purpose. A stale set means new servers fail closed.
- Resume depends on the server. A stream that carries event ids can continue after a drop. A stream without event ids ends in an error, and the call is not replayed from the start under a guessed cursor.
- Each tool list and each tool call starts a new session. That costs another initialize, and the server-side session stays open. Caching a session, or ending it when the operation finishes, changes this decision.
- A `ping` on the response stream gets a bounded number of empty replies. Sampling and elicitation requests are ignored, so a server that needs those capabilities cannot complete them through this client.
- Annotations can make a confirmation stricter. They cannot turn a call into an automatic action, and they cannot authorize a device action.
- A tool definition synced before this policy has no annotations. That is the same as no extra tightening.

## Alternatives considered

- **Pin a single legacy protocol version.** Rejected. The client would freeze on a release the specification has already left, and a server that negotiates any other version would still have to be refused or misread.
- **Also speak the legacy HTTP+SSE transport.** Rejected. That is a second transport, with its own session and event rules. Streamable HTTP from `2025-03-26` covers the releases in the supported set. A server that cannot move can sit behind a compatibility gateway.
- **Adopt a vendor MCP SDK.** Rejected in [ADR 0036](0036-mcp-shortcuts-and-offline-contacts.md). A bundled SDK would make offline and self-hosted servers second-class and add a dependency the app does not need. Version negotiation stays in the client this project already ships.
