/**
 * Hanami Opt-In Write-Only Telemetry Relay (Cloudflare Worker, ADR 0069).
 *
 * Security & privacy properties:
 * - Write-only: accepts ONLY HTTPS POST /v1/report (rejects GET/PUT/DELETE).
 * - Strips client IP and forwarding headers before forwarding to private sink.
 * - Enforces whitelisted schema v2 (<= 64 KB) on top-level and nested objects.
 * - Overwrites tsUtc with server UTC timestamp (never trusts client timestamp in Markdown).
 * - Escapes Markdown & @mentions in untrusted summaries, neutralizes @ in issue titles,
 *   computes a dynamic backtick fence, and sanitizes ntfy HTTP headers to printable ASCII.
 * - Uses Cloudflare's native Rate Limiting binding (env.RATE_LIMITER) when bound.
 *
 * Supported private sinks (configure via wrangler secret — never in APK):
 *   1. Private GitHub repository Issues API:
 *      GITHUB_REPO="owner/hanami-telemetry-private"
 *      GITHUB_TOKEN="github_pat_..." (issues:write on that private repo only)
 *   2. Private authenticated ntfy server:
 *      NTFY_PRIVATE_URL="https://ntfy.example.com/hanami-private-inbox"
 *      NTFY_WRITE_TOKEN="tk_..."
 */

const MAX_BODY_BYTES = 64 * 1024;
const ALLOWED_CATEGORIES = new Set([
  "crash",
  "native_exit",
  "soft_anr",
  "runtime_error",
  "health_snapshot",
  "security_anomaly",
  "self_check",
]);
const ALLOWED_SEVERITIES = new Set(["info", "warn", "error", "critical"]);

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname !== "/v1/report") {
      return jsonResponse(404, { error: "not_found" });
    }
    if (request.method !== "POST") {
      return jsonResponse(405, { error: "method_not_allowed" });
    }

    const contentLength = Number(request.headers.get("content-length") || "0");
    if (contentLength > MAX_BODY_BYTES) {
      return jsonResponse(413, { error: "payload_too_large" });
    }

    if (env.RATE_LIMITER && typeof env.RATE_LIMITER.limit === "function") {
      const ip = request.headers.get("cf-connecting-ip") || "unknown";
      const { success } = await env.RATE_LIMITER.limit({ key: ip });
      if (!success) {
        return new Response(JSON.stringify({ error: "rate_limited" }), {
          status: 429,
          headers: { "Content-Type": "application/json", "Retry-After": "60" },
        });
      }
    }

    const rawText = await request.text();
    if (new TextEncoder().encode(rawText).byteLength > MAX_BODY_BYTES) {
      return jsonResponse(413, { error: "payload_too_large" });
    }

    let payload;
    try {
      payload = JSON.parse(rawText);
    } catch {
      return jsonResponse(400, { error: "invalid_json" });
    }

    const cleanReport = sanitizeAndValidateReport(payload);
    if (!cleanReport) {
      return jsonResponse(400, { error: "invalid_schema" });
    }

    let forwarded = { ok: false };
    try {
      forwarded = await forwardToPrivateSink(cleanReport, env);
    } catch {
      forwarded = { ok: false };
    }
    if (!forwarded.ok) {
      return jsonResponse(502, { error: "sink_unavailable" });
    }
    return jsonResponse(202, { ok: true, id: cleanReport.id });
  },
};

function sanitizeAndValidateReport(payload) {
  if (!payload || typeof payload !== "object" || Array.isArray(payload)) return null;
  if (payload.schema !== 2) return null;
  if (!ALLOWED_CATEGORIES.has(payload.category)) return null;
  if (typeof payload.title !== "string" || typeof payload.summary !== "string") return null;

  const severity = ALLOWED_SEVERITIES.has(payload.severity) ? payload.severity : "info";
  const dev = payload.device && typeof payload.device === "object" && !Array.isArray(payload.device)
    ? payload.device
    : {};

  const cleanDevice = {
    appVersion: str(dev.appVersion, 48),
    sessionId: str(dev.sessionId, 24),
    device: str(dev.device, 80),
    sdk: int(dev.sdk, 0, 99),
    android: str(dev.android, 24),
    abis: str(dev.abis, 64),
    totalRamMb: int(dev.totalRamMb, 0, 1048576),
    availRamMb: int(dev.availRamMb, 0, 1048576),
    appRssMb: int(dev.appRssMb, 0, 1048576),
    lowMemory: Boolean(dev.lowMemory),
    thermal: str(dev.thermal, 24),
    freeStorageMb: int(dev.freeStorageMb, 0, 10485760),
    modelKind: str(dev.modelKind, 16),
    projectorLoaded: Boolean(dev.projectorLoaded),
    inference: str(dev.inference, 240),
  };

  const cleanHealth = Array.isArray(payload.health)
    ? payload.health.slice(0, 16).filter((h) => h && typeof h === "object").map((h) => ({
        subsystem: str(h.subsystem, 32),
        status: str(h.status, 16),
        okCount: int(h.okCount, 0, 1000000),
        failCount: int(h.failCount, 0, 1000000),
        lastLatencyMs: int(h.lastLatencyMs, 0, 3600000),
        backend: str(h.backend, 64),
        errorCode: str(h.errorCode, 64),
      }))
    : [];

  const cleanBreadcrumbs = Array.isArray(payload.breadcrumbs)
    ? payload.breadcrumbs.slice(-40).filter((b) => b && typeof b === "object").map((b) => ({
        ts: int(b.ts, 0, Number.MAX_SAFE_INTEGER),
        cat: str(b.cat, 32),
        act: str(b.act, 48),
        ms: int(b.ms, 0, 3600000),
        d: str(b.d, 180),
      }))
    : [];

  const cleanMetrics = {};
  if (payload.metrics && typeof payload.metrics === "object" && !Array.isArray(payload.metrics)) {
    for (const [k, v] of Object.entries(payload.metrics).slice(0, 20)) {
      cleanMetrics[str(k, 48)] = str(v, 180);
    }
  }

  return {
    schema: 2,
    id: str(payload.id, 48),
    // Always use server UTC time so untrusted client timestamps cannot inject Markdown.
    tsUtc: new Date().toISOString(),
    category: payload.category,
    severity,
    priority: int(payload.priority, 1, 5),
    fingerprint: str(payload.fingerprint, 96),
    title: str(payload.title, 140),
    summary: str(payload.summary, 300),
    device: cleanDevice,
    health: cleanHealth,
    securityFlags: Array.isArray(payload.securityFlags)
      ? payload.securityFlags.slice(0, 20).map((f) => str(f, 96))
      : [],
    breadcrumbs: cleanBreadcrumbs,
    trace: str(payload.trace, 6000),
    metrics: cleanMetrics,
  };
}

async function forwardToPrivateSink(report, env) {
  if (env.GITHUB_REPO && env.GITHUB_TOKEN) {
    const jsonText = JSON.stringify(report, null, 2);
    const fence = safeBacktickFence(jsonText);
    const safeSummary = escapeMarkdownAndMentions(report.summary);
    // GitHub issue titles are plain text (not Markdown), so neutralize @ mentions only.
    const safeTitle = neutralizeMentions(report.title).slice(0, 120);
    const body = [
      "<!-- UNTRUSTED_REMOTE_TELEMETRY_DATA -->",
      `**Category:** \`${report.category}\` · **Severity:** \`${report.severity}\` · **UTC:** \`${report.tsUtc}\``,
      `**Summary:** ${safeSummary}`,
      "",
      `${fence}json`,
      jsonText,
      fence,
    ].join("\n");
    const resp = await fetch(`https://api.github.com/repos/${env.GITHUB_REPO}/issues`, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${env.GITHUB_TOKEN}`,
        Accept: "application/vnd.github+json",
        "User-Agent": "Hanami-Telemetry-Relay/1.0",
        "Content-Type": "application/json",
      },
      body: JSON.stringify({
        title: `[${report.category.toUpperCase()}] ${safeTitle}`,
        body,
        labels: [report.category, report.severity],
      }),
    });
    return { ok: resp.ok };
  }

  if (env.NTFY_PRIVATE_URL && env.NTFY_WRITE_TOKEN) {
    const asciiTitle = sanitizeAsciiHeader(`[Hanami ${report.category.toUpperCase()}] ${report.title}`, 120);
    const resp = await fetch(env.NTFY_PRIVATE_URL, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${env.NTFY_WRITE_TOKEN}`,
        Title: asciiTitle,
        Priority: String(report.priority),
        "Content-Type": "application/json; charset=utf-8",
      },
      body: JSON.stringify(report),
    });
    return { ok: resp.ok };
  }

  return { ok: false };
}

function neutralizeMentions(text) {
  return String(text || "").replace(/@/g, "@\u200B").replace(/[\r\n]+/g, " ").trim();
}

function escapeMarkdownAndMentions(text) {
  return String(text || "")
    .replace(/@/g, "@\u200B")
    .replace(/([\\`*_{}[\]()#+\-.!<>|])/g, "\\$1");
}

function sanitizeAsciiHeader(text, maxLen) {
  const cleaned = String(text || "")
    .replace(/[\r\n]+/g, " ")
    .replace(/[^\x20-\x7e]/g, " ")
    .trim();
  return (cleaned || "Hanami Telemetry").slice(0, maxLen);
}

function safeBacktickFence(text) {
  const matches = String(text || "").match(/`+/g) || [];
  const maxRun = matches.reduce((max, run) => Math.max(max, run.length), 2);
  return "`".repeat(maxRun + 1);
}

function str(val, maxLen) {
  return typeof val === "string" ? val.slice(0, maxLen) : "";
}

function int(val, min, max) {
  const n = Number(val);
  if (!Number.isFinite(n)) return min;
  return Math.max(min, Math.min(max, Math.trunc(n)));
}

function jsonResponse(status, obj) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: { "Content-Type": "application/json", "Cache-Control": "no-store" },
  });
}
