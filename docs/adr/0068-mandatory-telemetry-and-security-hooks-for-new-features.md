# ADR 0068 — Mandatory telemetry, health, and security hooks for new features (Observability-by-Default)

- Status: Accepted
- Date: 2026-12-11
- Related: [ADR 0067](0067-always-on-ntfy-telemetry-and-security-monitoring.md), [ADR 0042](0042-agent-invariants-live-in-agents-md.md), [ADR 0057](0057-deterministic-invariant-audit-no-ai-pr-review.md), [`AGENTS.md`](../../AGENTS.md)

## Context

[ADR 0067](0067-always-on-ntfy-telemetry-and-security-monitoring.md) introduced Hanami's always-on, zero-PII `ntfy.sh` telemetry pipeline, 14-subsystem `FeatureHealthRegistry`, crash-surviving `BreadcrumbStore`, and `SecurityAnomalyDetector`.

Without an explicit architectural rule for future work, new features and subsystems inevitably ship "dark": when a newly added ASR model, importer, tool executor, background service, or native backend fails on a physical device, developers only discover it after manual reproduction instead of seeing it immediately in `ntfy.sh` and the Feature Health Matrix.

## Decision

Adopt **Observability-by-Default** as a mandatory engineering contract for all new features, subsystems, runtime coordinators, importers, tool executors, and native/JNI bridges in Hanami.

### 1. Required Monitoring Checklist for Every New Feature
Before a PR introducing a new feature or major subsystem is considered complete, it MUST satisfy all four requirements:

1. **Feature Health Registration (`FeatureHealthRegistry`)**:
   - Map the feature to an existing [`SubsystemId`](../../app/src/main/java/com/notcherry/lfm3pocket/telemetry/TelemetryModels.kt) or add a new enum entry when introducing a distinct subsystem.
   - Call `TelemetryHub.recordHealthOk(subsystem, latencyMs, backend)` on successful initialization/execution and `TelemetryHub.recordHealthFail(subsystem, errorCode, detail, latencyMs, backend)` on failures.
2. **Structured Zero-PII Breadcrumbs (`BreadcrumbStore`)**:
   - Emit `TelemetryHub.recordBreadcrumb(category, action, detail, durationMs)` at major lifecycle transitions (start, completion, fallback, cancellation, error) so hard native kills (`SIGSEGV` / LMK) preserve exact pre-crash context.
   - **Strict Privacy Rule**: never pass user prompts, assistant replies, document/attachment text, contacts, calendar titles, tool argument values, raw file paths, or credentials into any telemetry call. Use enum codes, counts, sizes, latencies, and basenames only.
3. **Trust-Boundary Security Hooks (`SecurityAnomalyDetector`)**:
   - Any new trust boundary — file/SAF path parsing, archive/binary/model importers, exported Android intents/activities/services, local servers/endpoints, or permission/taint gates — MUST reject unsafe inputs **and** invoke `TelemetryHub.recordSecurityAnomaly(source, reasonCode, metricDetail)` so abuse or probing surfaces immediately with `Priority: 5` in `ntfy.sh`.
   - Follow the **observe-and-alert + reject-unsafe-inputs** policy (do not brick rooted or developer phones).
4. **Fault Isolation & Test Coverage**:
   - Telemetry calls MUST remain `Throwable`-safe and NEVER execute blocking I/O on `runtime.worker()` (`hanami-infer`).
   - Add at least one JVM unit test verifying that failure/security paths update health or security signals and never leak secrets, PII, or absolute paths.

### 2. Enforcement & Discoverability
- **Authoritative Contract (`AGENTS.md`)**: Invariant #9 in [`AGENTS.md`](../../AGENTS.md) codifies this requirement so all human contributors and AI agents (Antigravity, Cursor, Claude Code, Codex) apply it during planning and implementation.
- **Automated PR Review Advisory**: [`.github/scripts/antigravity-pr-review.py`](../../.github/scripts/antigravity-pr-review.py) emits a `telemetry-hooks-review-needed` advisory whenever a PR modifies or adds runtime coordinators, executors, importers, providers, services, or download tasks without wiring `TelemetryHub`.

## Consequences

- **Positive:**
  - New features are observable on day one in `ntfy.sh` and `scripts/ntfy-pull.py` without needing USB/ADB.
  - Both humans and AI coding agents have an unambiguous, enforceable checklist in `AGENTS.md` and CI PR review output.
  - Zero-PII privacy stays uniform across the entire app as new features are added.
- **Negative / Risks:**
  - Adds a few lines of instrumentation and a unit assertion per new feature; mitigated by `TelemetryHub`'s 1-line `@JvmStatic` API and automatic redaction via `TelemetryPrivacyGuard`.
