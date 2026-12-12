#!/usr/bin/env python3
"""Zero-ADB cloud-session & CI telemetry reader for Hanami's ntfy.sh channel (ADR 0067).

Usage:
  python3 scripts/ntfy-pull.py --topic <private-topic> --since 2h
  python3 scripts/ntfy-pull.py --topic <private-topic> --watch
  python3 scripts/ntfy-pull.py --topic <private-topic> --since 24h --dump-dir /tmp/hanami-diag
  python3 scripts/ntfy-pull.py --self-test
"""

from __future__ import annotations

import argparse
import datetime
import json
import os
import re
import sys
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any

TOPIC_RE = re.compile(r"^[A-Za-z0-9_-]{8,64}$")
NTFY_BASE = "https://ntfy.sh"


def normalize_topic(raw: str) -> str:
    candidate = (raw or "").strip()
    for prefix in ("https://ntfy.sh/", "http://ntfy.sh/", "ntfy.sh/"):
        if candidate.lower().startswith(prefix):
            candidate = candidate[len(prefix) :]
            break
    candidate = candidate.split("?", 1)[0].strip("/")
    if not TOPIC_RE.match(candidate):
        raise ValueError(f"Invalid ntfy.sh topic: {raw!r} (expected 8-64 [A-Za-z0-9_-])")
    return candidate


def parse_ntfy_jsonl_line(line: str) -> dict[str, Any] | None:
    text = line.strip()
    if not text:
        return None
    try:
        obj = json.loads(text)
    except json.JSONDecodeError:
        return None
    if not isinstance(obj, dict) or obj.get("event") != "message":
        return None
    return obj


def format_event_summary(msg: dict[str, Any]) -> str:
    ts = msg.get("time", 0)
    iso = (
        datetime.datetime.fromtimestamp(ts, tz=datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
        if isinstance(ts, (int, float)) and ts > 0
        else "unknown-time"
    )
    prio = msg.get("priority", 3)
    tags = ",".join(msg.get("tags", []) or [])
    title = msg.get("title") or "(no title)"
    body = (msg.get("message") or "").strip()
    attachment = msg.get("attachment") or {}
    att_url = attachment.get("url") if isinstance(attachment, dict) else None
    lines = [f"[{iso}] P{prio} ({tags}) {title}"]
    if body:
        lines.append(body)
    if att_url:
        lines.append(f"Attachment: {att_url}")
    return "\n".join(lines)


def dump_message(msg: dict[str, Any], dump_dir: Path) -> Path:
    dump_dir.mkdir(parents=True, exist_ok=True)
    msg_id = re.sub(r"[^A-Za-z0-9_-]", "", str(msg.get("id", "msg")))[:24] or "msg"
    ts = int(msg.get("time", 0) or 0)
    out_path = dump_dir / f"{ts}_{msg_id}.md"
    content = format_event_summary(msg) + "\n"
    out_path.write_text(content, encoding="utf-8")
    return out_path


def fetch_events(topic: str, since: str, watch: bool, dump_dir: Path | None) -> int:
    clean = normalize_topic(topic)
    query = {"since": since}
    if not watch:
        query["poll"] = "1"
    url = f"{NTFY_BASE}/{clean}/json?{urllib.parse.urlencode(query)}"
    req = urllib.request.Request(url, headers={"User-Agent": "Hanami-ntfy-pull/1.0"})
    count = 0
    try:
        with urllib.request.urlopen(req, timeout=None if watch else 20) as resp:
            for raw_line in resp:
                line = raw_line.decode("utf-8", errors="replace")
                msg = parse_ntfy_jsonl_line(line)
                if msg is None:
                    continue
                count += 1
                print(format_event_summary(msg))
                print("-" * 72)
                sys.stdout.flush()
                if dump_dir is not None:
                    dump_message(msg, dump_dir)
    except KeyboardInterrupt:
        return count
    except urllib.error.URLError as exc:
        print(f"ERROR: failed to fetch {url}: {exc}", file=sys.stderr)
        sys.exit(2)
    return count


def run_self_test() -> None:
    assert normalize_topic("hanami-dev-7f3a9c2e8b41d605") == "hanami-dev-7f3a9c2e8b41d605"
    assert normalize_topic("https://ntfy.sh/hanami-dev-7f3a9c2e8b41d605?since=1h") == "hanami-dev-7f3a9c2e8b41d605"
    try:
        normalize_topic("bad")
        raise AssertionError("Expected short topic to fail")
    except ValueError:
        pass

    assert parse_ntfy_jsonl_line('{"event":"open","topic":"x"}') is None
    assert parse_ntfy_jsonl_line("not json") is None
    sample = json.dumps(
        {
            "id": "abc12345",
            "time": 1765459200,
            "event": "message",
            "priority": 5,
            "tags": ["rotating_light", "shield"],
            "title": "[Hanami SECURITY_ANOMALY] Security anomaly: WORKSPACE_PATH / PATH_TRAVERSAL",
            "message": "Blocked/observed anomalous action in WORKSPACE_PATH (PATH_TRAVERSAL, count=1).",
        }
    )
    parsed = parse_ntfy_jsonl_line(sample)
    assert parsed is not None
    rendered = format_event_summary(parsed)
    assert "P5 (rotating_light,shield)" in rendered
    assert "WORKSPACE_PATH" in rendered

    import tempfile

    with tempfile.TemporaryDirectory() as td:
        dumped = dump_message(parsed, Path(td))
        assert dumped.is_file()
        assert "PATH_TRAVERSAL" in dumped.read_text(encoding="utf-8")
    print("ntfy-pull.py --self-test: OK")


def main() -> None:
    parser = argparse.ArgumentParser(description="Pull Hanami zero-PII diagnostics from ntfy.sh without ADB.")
    parser.add_argument("--topic", default=os.environ.get("HANAMI_NTFY_TOPIC", ""), help="Private ntfy.sh topic or URL")
    parser.add_argument("--since", default="2h", help="ntfy since window (e.g. 30m, 2h, 24h, all)")
    parser.add_argument("--watch", action="store_true", help="Stream live events continuously")
    parser.add_argument("--dump-dir", default="", help="Optional directory to save each event as Markdown")
    parser.add_argument("--self-test", action="store_true", help="Run deterministic offline self-test")
    args = parser.parse_args()

    if args.self_test:
        run_self_test()
        return

    if not args.topic:
        print("ERROR: provide --topic <private-topic> or set HANAMI_NTFY_TOPIC", file=sys.stderr)
        sys.exit(2)

    dump_dir = Path(args.dump_dir) if args.dump_dir else None
    count = fetch_events(args.topic, args.since, args.watch, dump_dir)
    if count == 0 and not args.watch:
        print(f"No telemetry events found in last {args.since}.")


if __name__ == "__main__":
    main()
