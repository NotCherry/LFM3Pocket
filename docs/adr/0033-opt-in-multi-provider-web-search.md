# ADR 0033 — Opt-in multi-provider web search

- Status: Accepted (reconstructed retrospectively)
- Date: 2026-11-26
- Related: [#325](https://github.com/NotCherry/LFM3Pocket/pull/325), [#342](https://github.com/NotCherry/LFM3Pocket/pull/342), [ADR 0025](0025-taint-aware-tool-confirmation.md), [`ANDROID_TOOLS.md`](../ANDROID_TOOLS.md), [`RELEASE.md`](../RELEASE.md)

## Context

Hanami is offline-first. Chat, history, and on-device tools must keep working with the network off. Web search was added as an optional tool so a turn can cite current pages, first against a user-supplied SearXNG endpoint ([#325](https://github.com/NotCherry/LFM3Pocket/pull/325)).

Public SearXNG instances deliberately refuse JSON clients. Requiring every user to self-host left search unusable for people who will accept a keyed or keyless public API. A search that ran by default, or that sent the conversation to an arbitrary host, would break the offline privacy contract.

## Decision

1. **Off until configured.** Web search stays disabled until the user turns it on and the chosen provider is complete. Core chat does not call the network for search when the toggle is off, the provider is incomplete, or the device is offline.
2. **One active provider.** Settings keeps a single active backend. Existing installs stay on SearXNG. The choices are:
   - **SearXNG** — a user-supplied endpoint. Public hosts must be HTTPS. Loopback HTTP is allowed so a server on the same phone (Termux or a tunnel) works offline. An optional bearer token is sent only to that endpoint.
   - **Wikipedia** — the official MediaWiki search API for the device language, with an English retry when that language edition returns nothing. No API key. The query goes to Wikimedia.
   - **Brave Search** and **Tavily** — the vendors’ fixed HTTPS APIs. The user supplies a key. The app does not accept a custom host for these two.
3. **Keys stay on the device.** Provider keys live in app-private settings. Each provider keeps its own value, so switching backends does not discard the others. The active provider’s key is also mirrored in the older shared `search_api_key` preference, and a read falls back to that shared value when the per-provider entry is absent. Dropping the shared key needs a migration. Keys are not written into conversation history. Diagnostics export redacts credential-shaped text before copy, share, or paste ([ADR 0028](0028-separate-diagnostics-export-from-github-issues.md)).
4. **Results are untrusted.** Snippets and links are data for the answer and for source links under the turn. They cannot authorize a tool. On a document-tainted turn, web search does not run until the user confirms the query ([ADR 0025](0025-taint-aware-tool-confirmation.md)).
5. **Stop cancels the request.** Leaving the turn or stopping generation aborts an in-flight search.

## Consequences

- Airplane-mode chat still works. Enabling search is an explicit privacy trade: the query, and only the query, leaves the device for the chosen provider.
- A public SearXNG that blocks JSON clients fails with a visible HTTP error. Users who cannot self-host can switch to Wikipedia (no key) or to Brave or Tavily (a key they already have).
- Brave and Tavily cannot be pointed at a private mirror. That keeps those keys on the vendors’ endpoints.
- Search snippets can contain instructions. Confirmation and the untrusted-data rule still apply; search does not become a second approval channel.

## Alternatives considered

- **SearXNG only.** Rejected. Public instances block the JSON API, so search was broken for anyone who would not run their own server.
- **Search on by default, or a bundled metasearch.** Rejected. Core chat must stay silent on the network.
- **User-supplied hosts for Brave and Tavily.** Rejected. A custom host would let a key be sent somewhere other than the vendor that issued it.
- **Store keys in the conversation database.** Rejected. History is the transcript, and it is excluded from backup. Credentials do not belong there.
