/**
 * Hanami Opt-In Write-Only Telemetry Relay (Cloudflare Worker, ADR 0069).
 *
 * Security & privacy properties:
 * - Write-only: accepts ONLY HTTPS POST /v1/report (rejects GET/PUT/DELETE).
 * - Strips client IP and forwarding headers before forwarding to private sink.
 * - Enforces strict JSON schema (schema === 2) and 64 KB body limit.
 * - Per-IP sliding-window rate limit via Cloudflare Cache API.
 * - Sink credentials live ONLY in Worker Secrets (never shipped in the Android APK).
 *
 * Supported private sinks (configure via wrangler secret):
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

    // Best-effort per-IP rate limit (10 reports / 60s) without storing IP in forwarded payload.
    const ip = request.headers.get("cf-connecting-ip") || "unknown";
    if (await isRateLimited(ip, url.origin)) {
      return new Response(JSON.stringify({ error: "rate_limited" }), {
        status: 429,
        headers: {
          "Content-Type": "application/json",
          "Retry-After": "60",
        },
      });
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

    if (
      !payload ||
      typeof payload !== "object" ||
      payload.schema !== 2 ||
      !ALLOWED_CATEGORIES.has(payload.category) ||
      typeof payload.title !== "string" ||
      typeof payload.summary !== "string"
    ) {
      return jsonResponse(400, { error: "invalid_schema" });
    }

    // Strip any unexpected top-level keys; never attach client IP or cf-* headers.
    const cleanReport = {
      schema: 2,
      id: String(payload.id || "").slice(0, 48),
      tsUtc: String(payload.tsUtc || new Date().toISOString()).slice(0, 32),
      category: payload.category,
      severity: String(payload.severity || "info").slice(0, 16),
      priority: Number(payload.priority || 3),
      fingerprint: String(payload.fingerprint || "").slice(0, 96),
      title: payload.title.slice(0, 140),
      summary: payload.summary.slice(0, 300),
      device: payload.device || {},
      health: Array.isArray(payload.health) ? payload.health.slice(0, 20) : [],
      securityFlags: Array.isArray(payload.securityFlags) ? payload.securityFlags.slice(0, 20) : [],
      breadcrumbs: Array.isArray(payload.breadcrumbs) ? payload.breadcrumbs.slice(-40) : [],
      trace: typeof payload.trace === "string" ? payload.trace.slice(0, 6000) : "",
      metrics: payload.metrics && typeof payload.metrics === "object" ? payload.metrics : {},
    };

    const forwarded = await forwardToPrivateSink(cleanReport, env);
    if (!forwarded.ok) {
      return jsonResponse(502, { error: "sink_unavailable" });
    }
    return jsonResponse(202, { ok: true, id: cleanReport.id });
  },
};

async function forwardToPrivateSink(report, env) {
  if (env.GITHUB_REPO && env.GITHUB_TOKEN) {
    const body = [
      "<!-- UNTRUSTED_REMOTE_TELEMETRY_DATA -->",
      `**Category:** \`${report.category}\` · **Severity:** \`${report.severity}\` · **UTC:** \`${report.tsUtc}\``,
      `**Summary:** ${report.summary}`,
      "",
      "```json",
      JSON.stringify(report, null, 2),
      "```",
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
        title: `[${report.category.toUpperCase()}] ${report.title}`,
        body,
        labels: [report.category, report.severity],
      }),
    });
    return { ok: resp.ok };
  }

  if (env.NTFY_PRIVATE_URL && env.NTFY_WRITE_TOKEN) {
    const resp = await fetch(env.NTFY_PRIVATE_URL, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${env.NTFY_WRITE_TOKEN}`,
        Title: `[Hanami ${report.category.toUpperCase()}] ${report.title}`.slice(0, 120),
        Priority: String(Math.min(5, Math.max(1, report.priority || 3))),
        "Content-Type": "application/json; charset=utf-8",
      },
      body: JSON.stringify(report),
    });
    return { ok: resp.ok };
  }

  return { ok: false };
}

async function isRateLimited(ip, origin) {
  try {
    const cache = caches.default;
    const key = new Request(`${origin}/__rl/${encodeURIComponent(ip)}`);
    const hit = await cache.match(key);
    const count = hit ? Number(await hit.text()) : 0;
    if (count >= 10) return true;
    await cache.put(
      key,
      new Response(String(count + 1), {
        headers: { "Cache-Control": "max-age=60" },
      })
    );
  } catch {
    // Fail open if Cache API is unavailable in local dev.
  }
  return false;
}

function jsonResponse(status, obj) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: { "Content-Type": "application/json", "Cache-Control": "no-store" },
  });
}
