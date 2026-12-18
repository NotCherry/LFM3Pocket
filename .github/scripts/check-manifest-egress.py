#!/usr/bin/env python3
"""L0/L7 static manifest + egress gate (validation stage 0).

Deterministic proof, not declaration: the main manifest may only declare the
reviewed permissions and exported components below, cleartext stays off
outside loopback, every hardcoded egress host in app sources must be on the
reviewed allowlist with a stated purpose, and no analytics/crash SDK may
enter the dependency graph silently. Adding a permission, exported
component, host or SDK therefore requires editing this file in the same PR,
which is the review point (docs/VALIDATION.md, FP-8.3).

Dynamic egress capture (mitm/PCAP + canary PII) is the nightly L7 layer and
is intentionally not claimed here.
"""
from __future__ import annotations

import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ANDROID = "{http://schemas.android.com/apk/res/android}"

ALLOWED_PERMISSIONS = {
    "android.permission.INTERNET",
    "android.permission.ACCESS_NETWORK_STATE",
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
    "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK",
    "android.permission.FOREGROUND_SERVICE_MICROPHONE",
    "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
    "android.permission.WAKE_LOCK",
    "android.permission.POST_NOTIFICATIONS",
    "android.permission.RUN_USER_INITIATED_JOBS",
    "android.permission.RECORD_AUDIO",
    "android.permission.CAMERA",
    "android.permission.MODIFY_AUDIO_SETTINGS",
    "com.android.alarm.permission.SET_ALARM",
    "android.permission.READ_CALENDAR",
    "android.permission.WRITE_CALENDAR",
    "android.permission.READ_CONTACTS",
}

# name -> required android:permission guard (None = launcher/share/assist entry)
ALLOWED_EXPORTED = {
    ".ComposeHostActivity": None,
    ".AssistEntryActivity": None,
    ".HanamiVoiceInteractionService": "android.permission.BIND_VOICE_INTERACTION",
    ".HanamiVoiceInteractionSessionService": "android.permission.BIND_VOICE_INTERACTION",
    ".HanamiRecognitionService": "android.permission.BIND_RECOGNITION_SERVICE",
}

# host -> why the app may contact it. User-configured endpoints (MCP, SearXNG,
# telemetry relay) are not hardcoded and are gated by their endpoint policies.
ALLOWED_HOSTS = {
    "huggingface.co": "pinned model/pack downloads (user-initiated)",
    "github.com": "pinned pack downloads + issue link (user-initiated)",
    "api.open-meteo.com": "weather tool (user-initiated)",
    "geocoding-api.open-meteo.com": "weather tool geocoding (user-initiated)",
    "api.search.brave.com": "web search tool (user-initiated, own key)",
    "api.tavily.com": "web search tool (user-initiated, own key)",
    "en.wikipedia.org": "web search fallback (user-initiated)",
    "dpaste.org": "diagnostics paste upload (explicit user action)",
    "paste.rs": "diagnostics paste upload fallback (explicit user action)",
    "127.0.0.1": "loopback MCP/API only",
    "localhost": "loopback MCP/API only",
}
# Documentation/placeholder hosts that must never be contacted at runtime.
PLACEHOLDER_SUFFIXES = (".example.org", ".example", ".invalid")
PLACEHOLDER_HOSTS = {"your-relay.workers.dev", "twoj-relay.workers.dev", "searx.example"}
# XML namespaces and license/comment URLs are not egress.
NON_EGRESS_HOSTS = {"schemas.android.com"}

FORBIDDEN_SDK_MARKERS = (
    "firebase", "crashlytics", "sentry", "mixpanel", "amplitude",
    "segment", "appsflyer", "adjust", "onesignal", "bugsnag",
    "google-analytics", "play-services-ads", "facebook-android-sdk",
)

URL_RE = re.compile(r"https?://([A-Za-z0-9.-]+)")


def check_manifest(path: Path) -> list[str]:
    errors: list[str] = []
    tree = ET.parse(path)
    root = tree.getroot()
    perms = {el.get(f"{ANDROID}name") for el in root.iter("uses-permission")}
    for extra in sorted(perms - ALLOWED_PERMISSIONS):
        errors.append(f"manifest: unreviewed permission {extra}")
    for missing in sorted(ALLOWED_PERMISSIONS - perms):
        errors.append(f"manifest: allowlisted permission removed {missing} (update gate)")
    app = root.find("application")
    if app is None:
        return errors + ["manifest: no <application>"]
    if app.get(f"{ANDROID}usesCleartextTraffic") != "false":
        errors.append("manifest: usesCleartextTraffic must be false")
    if app.get(f"{ANDROID}allowBackup") != "false":
        errors.append("manifest: allowBackup must be false")
    if not app.get(f"{ANDROID}networkSecurityConfig"):
        errors.append("manifest: networkSecurityConfig missing")
    exported: dict[str, str | None] = {}
    for tag in ("activity", "activity-alias", "service", "receiver", "provider"):
        for el in app.iter(tag):
            if el.get(f"{ANDROID}exported") == "true":
                exported[el.get(f"{ANDROID}name")] = el.get(f"{ANDROID}permission")
    for name, guard in sorted(exported.items()):
        if name not in ALLOWED_EXPORTED:
            errors.append(f"manifest: unreviewed exported component {name}")
        elif ALLOWED_EXPORTED[name] != guard:
            errors.append(
                f"manifest: exported {name} guard {guard!r} != reviewed {ALLOWED_EXPORTED[name]!r}")
    for name in sorted(set(ALLOWED_EXPORTED) - set(exported)):
        errors.append(f"manifest: allowlisted exported component removed {name} (update gate)")
    # ADR 0029: the notification listener lives outside the default manifest;
    # the explanatory comment is fine, a declared service is not.
    for el in app.iter("service"):
        if el.get(f"{ANDROID}permission") == \
                "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE":
            errors.append("manifest: notification listener in default manifest (ADR 0029)")
    return errors


def check_network_config(path: Path) -> list[str]:
    errors: list[str] = []
    root = ET.parse(path).getroot()
    base = root.find("base-config")
    if base is None or base.get("cleartextTrafficPermitted") != "false":
        errors.append("network_security_config: base cleartext must be false")
    for cfg in root.iter("domain-config"):
        if cfg.get("cleartextTrafficPermitted") == "true":
            for domain in cfg.iter("domain"):
                if (domain.text or "").strip() not in ("127.0.0.1", "localhost"):
                    errors.append(
                        f"network_security_config: cleartext allowed for {domain.text}")
    return errors


def scan_hosts(text: str) -> set[str]:
    return {m.group(1).lower() for m in URL_RE.finditer(text)}


def check_egress(root: Path) -> list[str]:
    errors: list[str] = []
    sources = list((root / "app/src/main/java").rglob("*.kt")) + \
        list((root / "app/src/main/java").rglob("*.java"))
    for src in sources:
        for host in sorted(scan_hosts(src.read_text(encoding="utf-8", errors="ignore"))):
            if host in ALLOWED_HOSTS or host in NON_EGRESS_HOSTS:
                continue
            if host in PLACEHOLDER_HOSTS or host.endswith(PLACEHOLDER_SUFFIXES):
                continue
            if host.endswith(".wikipedia.org"):
                continue  # language subdomain of the reviewed search fallback
            errors.append(f"egress: unreviewed host {host} in {src.relative_to(root)}")
    return errors


def check_dependencies(root: Path) -> list[str]:
    errors: list[str] = []
    for gradle in (root / "app/build.gradle", root / "build.gradle"):
        text = gradle.read_text(encoding="utf-8").lower()
        for marker in FORBIDDEN_SDK_MARKERS:
            if marker in text:
                errors.append(f"dependencies: forbidden analytics/crash SDK marker {marker!r} "
                              f"in {gradle.relative_to(root)}")
    return errors


def run(root: Path) -> list[str]:
    errors: list[str] = []
    errors += check_manifest(root / "app/src/main/AndroidManifest.xml")
    errors += check_network_config(
        root / "app/src/main/res/xml/network_security_config.xml")
    errors += check_egress(root)
    errors += check_dependencies(root)
    return errors


def self_test() -> int:
    # Negative controls: the scanner must catch a new tracker host and must
    # not flag reviewed/placeholder hosts.
    assert scan_hosts('val u = "https://tracker.evil.example.net/collect"') == \
        {"tracker.evil.example.net"}
    assert "tracker.evil.example.net" not in ALLOWED_HOSTS
    assert scan_hosts('"https://huggingface.co/x"') <= set(ALLOWED_HOSTS)
    assert any(m in "implementation 'com.google.firebase:firebase-analytics'"
               for m in FORBIDDEN_SDK_MARKERS)
    print("check-manifest-egress self-test: OK")
    return 0


def main() -> int:
    if "--self-test" in sys.argv:
        return self_test()
    errors = run(ROOT)
    if errors:
        print("MANIFEST/EGRESS GATE FAILED:")
        for error in errors:
            print(f"  - {error}")
        return 1
    print(f"manifest/egress gate: OK ({len(ALLOWED_PERMISSIONS)} permissions, "
          f"{len(ALLOWED_EXPORTED)} exported, {len(ALLOWED_HOSTS)} egress hosts reviewed)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
