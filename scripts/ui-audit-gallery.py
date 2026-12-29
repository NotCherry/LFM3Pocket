#!/usr/bin/env python3
"""Generate a self-contained HTML gallery for Hanami's UI audit artifacts.

Combines:
- Optional static ui_inventory.json (production controls; unmatched stay UNVERIFIED)
- Optional style_parity_report.json (P0/P1/P2 findings)
- Emulator API 35 click_ledger.jsonl + screenshots/dumps
- Emulator API 30 click_ledger.jsonl + screenshots/dumps
- Optional physical phone click_ledger.jsonl + screenshots/dumps

UT-01..UT-08 definitions match docs/UI_ACCEPTANCE_MATRIX.md verbatim.
Uses Python 3 standard library only. Never upgrades unmatched inventory rows to PASS.
"""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import html
import json
import os
from pathlib import Path
import re
import sys
import tempfile
from typing import Any

# Verbatim requirements from docs/UI_ACCEPTANCE_MATRIX.md
UT_DEFINITIONS: tuple[tuple[str, str], ...] = (
    ("UT-01", "Atlas theme tokens applied app-wide (Home / Chat / History / Settings)"),
    ("UT-02", "Structured turns; no raw thinking / XML tags in answer body"),
    ("UT-03", "Markdown + sources + media chips readable"),
    ("UT-04", "Reasoning rail collapse/expand; stream cursor preserved"),
    ("UT-05", "Chat hero: model / search / settings out of primary viewport"),
    ("UT-06", "History list/reader parity with live chat rendering"),
    ("UT-07", "Tool card + consent chrome Atlas; Approve/Reject IDs stable"),
    ("UT-08", "Existing Stage 1 chat E2E green (IDs + flat transcript contract)"),
)

VALID_STATUSES = {"PASS", "FAIL", "NEEDS_DEVICE", "UNVERIFIED"}


def _load_json(path: Path | None) -> dict[str, Any] | None:
    if path is None or not path.is_file():
        return None
    return json.loads(path.read_text(encoding="utf-8"))


def _load_ledger(source_dir: Path | None, default_source: str) -> list[dict[str, Any]]:
    if source_dir is None:
        return []
    ledger_path = source_dir / "click_ledger.jsonl"
    if not ledger_path.is_file():
        return []
    rows: list[dict[str, Any]] = []
    for raw_line in ledger_path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line:
            continue
        item = json.loads(line)
        if not isinstance(item, dict):
            continue
        item.setdefault("source", default_source)
        status = str(item.get("status", "UNVERIFIED")).upper()
        if status not in VALID_STATUSES:
            status = "UNVERIFIED"
        item["status"] = status
        ut_ids = item.get("ut_ids")
        if not isinstance(ut_ids, list):
            item["ut_ids"] = []
        rows.append(item)
    return rows


def _rel_or_none(target: Path, base: Path) -> str | None:
    if not target.is_file():
        return None
    try:
        return Path(os.path.relpath(target.resolve(), base.resolve())).as_posix()
    except ValueError:
        return target.resolve().as_uri()


def _resolve_artifact_link(source_dir: Path | None, rel_path: Any, out_dir: Path) -> str | None:
    if source_dir is None or not rel_path:
        return None
    candidate = source_dir / str(rel_path)
    return _rel_or_none(candidate, out_dir)


def _match_key(control_id: str) -> str:
    cid = str(control_id or "").strip()
    if ":id/" in cid:
        cid = cid.split(":id/", 1)[1]
    return cid.lower()


def _combine_inventory_and_ledgers(
    inventory: dict[str, Any] | None,
    ledgers: list[dict[str, Any]],
) -> tuple[list[dict[str, Any]], dict[str, int]]:
    """Return merged rows and summary counts.

    Every executed ledger row is preserved. Every inventory control that has no
    matching ledger entry is emitted as UNVERIFIED and NEVER upgraded to PASS.
    """
    matched_keys: set[str] = set()
    merged: list[dict[str, Any]] = []
    for row in ledgers:
        cid = str(row.get("control_id", ""))
        key = _match_key(cid)
        if key:
            matched_keys.add(key)
        merged.append(row)

    inv_controls = (inventory or {}).get("production_controls") or []
    if isinstance(inv_controls, list):
        for ctrl in inv_controls:
            if not isinstance(ctrl, dict):
                continue
            rid = str(ctrl.get("resource_id_or_tag") or "").strip()
            raw_id = str(ctrl.get("raw_id") or "").strip()
            cid = str(ctrl.get("id") or rid or "unknown")
            rid_key = _match_key(rid)
            raw_key = _match_key(raw_id)
            cid_key = _match_key(cid)
            if (
                (rid_key and rid_key in matched_keys)
                or (raw_key and raw_key in matched_keys)
                or (cid_key and cid_key in matched_keys)
            ):
                continue
            merged.append({
                "control_id": rid or cid,
                "inventory_id": cid,
                "screen": str(ctrl.get("screen", "Unknown")),
                "config": "unexecuted",
                "source": "inventory",
                "pre_state": str(ctrl.get("widget", "")),
                "action": f"static:{ctrl.get('handler_kind', 'unknown')}",
                "expected_effect": str(ctrl.get("snippet", ""))[:160],
                "observed_effect": "No runtime ledger match — stays UNVERIFIED",
                "status": "UNVERIFIED",
                "screenshot": None,
                "hierarchy_dump": None,
                "screenshot_href": None,
                "dump_href": None,
                "ut_ids": list(ctrl.get("ut_ids") or []),
                "file": ctrl.get("file", ""),
                "line": ctrl.get("line", 0),
            })

    counts = {"PASS": 0, "FAIL": 0, "NEEDS_DEVICE": 0, "UNVERIFIED": 0}
    for row in merged:
        st = str(row.get("status", "UNVERIFIED")).upper()
        if st not in counts:
            st = "UNVERIFIED"
        counts[st] += 1
    return merged, counts


def _compute_ut_summary(merged: list[dict[str, Any]]) -> list[dict[str, Any]]:
    result: list[dict[str, Any]] = []
    for ut_id, title in UT_DEFINITIONS:
        bucket = [r for r in merged if ut_id in (r.get("ut_ids") or [])]
        counts = {"PASS": 0, "FAIL": 0, "NEEDS_DEVICE": 0, "UNVERIFIED": 0}
        for r in bucket:
            st = str(r.get("status", "UNVERIFIED")).upper()
            counts[st if st in counts else "UNVERIFIED"] += 1
        if not bucket:
            overall = "UNVERIFIED"
        elif counts["FAIL"] > 0:
            overall = "FAIL"
        elif counts["PASS"] > 0 and counts["UNVERIFIED"] == 0 and counts["NEEDS_DEVICE"] == 0:
            overall = "PASS"
        elif counts["NEEDS_DEVICE"] > 0 and counts["PASS"] == 0:
            overall = "NEEDS_DEVICE"
        elif counts["UNVERIFIED"] > 0:
            overall = "UNVERIFIED"
        else:
            overall = "PARTIAL"
        result.append({
            "ut_id": ut_id,
            "title": title,
            "total": len(bucket),
            "overall": overall,
            **counts,
        })
    return result


def _collect_screenshots(source_dir: Path | None, source_label: str, out_dir: Path) -> list[dict[str, str]]:
    if source_dir is None or not source_dir.is_dir():
        return []
    shot_root = source_dir / "screenshots"
    if not shot_root.is_dir():
        return []
    items: list[dict[str, str]] = []
    for png in sorted(shot_root.rglob("*.png")):
        rel_in_source = png.relative_to(shot_root).as_posix()
        parts = rel_in_source.split("/")
        config = parts[0] if len(parts) > 1 else "default"
        name = parts[-1]
        href = _rel_or_none(png, out_dir)
        if not href:
            continue
        items.append({
            "source": source_label,
            "config": config,
            "name": name,
            "stem": Path(name).stem,
            "href": href,
        })
    return items


def _pair_card(title: str, left_label: str, left_href: str | None, right_label: str, right_href: str | None) -> str:
    def _pane(label: str, href: str | None) -> str:
        safe_label = html.escape(label)
        if href:
            safe_href = html.escape(href, quote=True)
            return (
                f'<figure class="pane">'
                f'<figcaption>{safe_label}</figcaption>'
                f'<a href="{safe_href}" target="_blank" rel="noopener">'
                f'<img src="{safe_href}" loading="lazy" alt="{safe_label}"/>'
                f'</a></figure>'
            )
        return (
            f'<figure class="pane empty">'
            f'<figcaption>{safe_label}</figcaption>'
            f'<div class="placeholder">Missing / not captured</div>'
            f'</figure>'
        )

    return (
        f'<section class="pair-card">'
        f'<h3>{html.escape(title)}</h3>'
        f'<div class="pair-grid">{_pane(left_label, left_href)}{_pane(right_label, right_href)}</div>'
        f'</section>'
    )


def _triple_card(title: str, panes: list[tuple[str, str | None]]) -> str:
    inner = []
    for label, href in panes:
        safe_label = html.escape(label)
        if href:
            safe_href = html.escape(href, quote=True)
            inner.append(
                f'<figure class="pane">'
                f'<figcaption>{safe_label}</figcaption>'
                f'<a href="{safe_href}" target="_blank" rel="noopener">'
                f'<img src="{safe_href}" loading="lazy" alt="{safe_label}"/>'
                f'</a></figure>'
            )
        else:
            inner.append(
                f'<figure class="pane empty">'
                f'<figcaption>{safe_label}</figcaption>'
                f'<div class="placeholder">Missing / not captured</div>'
                f'</figure>'
            )
    return (
        f'<section class="pair-card">'
        f'<h3>{html.escape(title)}</h3>'
        f'<div class="triple-grid">{"".join(inner)}</div>'
        f'</section>'
    )


def _find_shot(shots: list[dict[str, str]], config_substr: str, name_substr: str) -> str | None:
    cfg_l = config_substr.lower()
    nm_l = name_substr.lower()
    for s in shots:
        if cfg_l in s["config"].lower() and nm_l in s["name"].lower():
            return s["href"]
    return None


def _build_html(
    *,
    out_dir: Path,
    inventory: dict[str, Any] | None,
    parity: dict[str, Any] | None,
    merged: list[dict[str, Any]],
    counts: dict[str, int],
    ut_summary: list[dict[str, Any]],
    api35_shots: list[dict[str, str]],
    api30_shots: list[dict[str, str]],
    phone_shots: list[dict[str, str]],
) -> str:
    generated_at = datetime.now(timezone.utc).strftime("%Y-%m-%d %H:%M UTC")
    parity_summary = (parity or {}).get("summary") or {}
    parity_p0 = int(parity_summary.get("p0", 0))
    parity_p1 = int(parity_summary.get("p1", 0))
    parity_p2 = int(parity_summary.get("p2", 0))
    parity_total = int(parity_summary.get("total", parity_p0 + parity_p1 + parity_p2))
    drift_count = len((inventory or {}).get("structural_drift_non_production") or [])

    tab1_cards = [
        _pair_card(
            "Home (Compose) vs Settings List (View)",
            "Compose: Home",
            _find_shot(api35_shots, "default_1.0", "home_loaded") or _find_shot(api35_shots, "default_1.0", "home_"),
            "View: Settings List",
            _find_shot(api35_shots, "default_1.0", "settings_list") or _find_shot(api35_shots, "default_1.0", "settings_normal"),
        ),
        _pair_card(
            "Chat (Hybrid Compose+View) vs Settings Advanced (View)",
            "Hybrid: Chat",
            _find_shot(api35_shots, "default_1.0", "chat_after_send") or _find_shot(api35_shots, "default_1.0", "chat_loaded"),
            "View: Settings Advanced",
            _find_shot(api35_shots, "default_1.0", "settings_advanced"),
        ),
        _pair_card(
            "History Delete Dialog (Compose AlertDialog) vs External Tool Dialog (View StillwaterUi)",
            "Compose: History Delete Dialog",
            _find_shot(api35_shots, "default_1.0", "history_delete_all_dialog") or _find_shot(api35_shots, "default_1.0", "history_delete_dialog"),
            "View: Add Shortcut / MCP Dialog",
            _find_shot(api35_shots, "default_1.0", "dialog_shortcut") or _find_shot(api35_shots, "default_1.0", "dialog_mcp"),
        ),
        _pair_card(
            "Tool Confirmation (View) vs Camera Capture (View)",
            "View: Tool Confirmation",
            _find_shot(api35_shots, "default_1.0", "tool_confirm"),
            "View: Camera Capture",
            _find_shot(api35_shots, "default_1.0", "camera"),
        ),
    ]

    tab2_cards = [
        _triple_card("Home", [
            ("Baseline EN Default 1.0x", _find_shot(api35_shots, "en_default_1.0", "home")),
            ("PL + Large + 2.0x", _find_shot(api35_shots, "pl_large_2.0", "home")),
            ("EN Compact 85%", _find_shot(api35_shots, "en_compact_1.0", "home")),
        ]),
        _triple_card("Chat", [
            ("Baseline EN Default 1.0x", _find_shot(api35_shots, "en_default_1.0", "chat_after_send") or _find_shot(api35_shots, "en_default_1.0", "chat_loaded")),
            ("PL + Large + 2.0x", _find_shot(api35_shots, "pl_large_2.0", "chat")),
            ("EN Compact 85%", _find_shot(api35_shots, "en_compact_1.0", "chat")),
        ]),
        _triple_card("Settings", [
            ("Baseline EN Default 1.0x", _find_shot(api35_shots, "en_default_1.0", "settings_list") or _find_shot(api35_shots, "en_default_1.0", "settings_normal")),
            ("PL + Large + 2.0x", _find_shot(api35_shots, "pl_large_2.0", "settings")),
            ("EN Compact 85%", _find_shot(api35_shots, "en_compact_1.0", "settings")),
        ]),
        _triple_card("History", [
            ("Baseline EN Default 1.0x", _find_shot(api35_shots, "en_default_1.0", "history_list") or _find_shot(api35_shots, "en_default_1.0", "history")),
            ("PL + Large + 2.0x", _find_shot(api35_shots, "pl_large_2.0", "history")),
            ("EN Compact 85%", _find_shot(api35_shots, "en_compact_1.0", "history")),
        ]),
    ]

    ime_shots = [s for s in (api35_shots + api30_shots) if "ime" in s["config"].lower()]
    land_shots = [s for s in (api35_shots + api30_shots) if "landscape" in s["config"].lower()]
    tab3_cards = []
    if ime_shots or land_shots:
        for i in range(max(len(ime_shots), len(land_shots))):
            left = ime_shots[i] if i < len(ime_shots) else None
            right = land_shots[i] if i < len(land_shots) else None
            tab3_cards.append(_pair_card(
                f"Layout Check #{i + 1}",
                f"IME Open ({left['config']} / {left['name']})" if left else "IME Open",
                left["href"] if left else None,
                f"Landscape ({right['config']} / {right['name']})" if right else "Landscape",
                right["href"] if right else None,
            ))
    else:
        tab3_cards.append('<p class="empty-note">No IME-open or landscape screenshots captured yet.</p>')

    all_stems = sorted({s["name"] for s in api35_shots if "en_default_1.0" in s["config"].lower()}
                       | {s["name"] for s in api30_shots if "en_default_1.0" in s["config"].lower()})
    tab4_cards = []
    for name in all_stems:
        tab4_cards.append(_pair_card(
            name,
            "API 35 (Edge-to-Edge targetSdk 35)",
            _find_shot(api35_shots, "en_default_1.0", name),
            "API 30 (Legacy System Bars)",
            _find_shot(api30_shots, "en_default_1.0", name),
        ))
    if not tab4_cards:
        tab4_cards.append('<p class="empty-note">No API 35 / API 30 baseline screenshots available yet.</p>')

    phone_names = sorted({s["name"] for s in phone_shots})
    tab5_cards = []
    if phone_names:
        for name in phone_names:
            tab5_cards.append(_pair_card(
                name,
                "Emulator (API 35 smokeDebug)",
                _find_shot(api35_shots, "en_default_1.0", name) or _find_shot(api30_shots, "en_default_1.0", name),
                "Physical Phone (phoneRelease)",
                next((s["href"] for s in phone_shots if s["name"] == name), None),
            ))
    else:
        tab5_cards.append(
            '<p class="empty-note">No physical phone capture found. '
            'Run <code>bash scripts/ui-audit-phone.sh --apk &lt;phoneRelease.apk&gt;</code> on a connected device.</p>'
        )

    ut_rows_html = []
    for u in ut_summary:
        cls = u["overall"].lower()
        ut_rows_html.append(
            f'<tr><td><code>{html.escape(u["ut_id"])}</code></td>'
            f'<td>{html.escape(u["title"])}</td>'
            f'<td><span class="badge {cls}">{html.escape(u["overall"])}</span></td>'
            f'<td>{u["PASS"]}</td><td>{u["FAIL"]}</td><td>{u["NEEDS_DEVICE"]}</td><td>{u["UNVERIFIED"]}</td></tr>'
        )

    parity_rows_html = []
    for f in ((parity or {}).get("findings") or [])[:200]:
        if not isinstance(f, dict):
            continue
        sev = str(f.get("severity", "P2")).lower()
        parity_rows_html.append(
            f'<tr><td><code>{html.escape(str(f.get("id", "")))}</code></td>'
            f'<td><span class="badge {sev}">{html.escape(str(f.get("severity", "")))}</span></td>'
            f'<td>{html.escape(str(f.get("rule", "")))}</td>'
            f'<td><code>{html.escape(str(f.get("file", "")))}:{html.escape(str(f.get("line", "")))}</code></td>'
            f'<td>{html.escape(str(f.get("detail", "")))}</td></tr>'
        )
    parity_section = ""
    if parity_rows_html:
        parity_section = (
            '<details class="parity-details"><summary>'
            f'Style Parity Findings ({parity_total}: P0={parity_p0}, P1={parity_p1}, P2={parity_p2})'
            '</summary><div class="table-wrap"><table><thead><tr>'
            '<th>ID</th><th>Severity</th><th>Rule</th><th>Location</th><th>Detail</th>'
            f'</tr></thead><tbody>{"".join(parity_rows_html)}</tbody></table></div></details>'
        )

    ledger_json = json.dumps(merged, ensure_ascii=False).replace("</", "<\\/")

    return f"""<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width, initial-scale=1"/>
<title>Hanami UI Audit Gallery</title>
<style>
:root {{
  --bg: #0E0E0C; --raised: #161614; --overlay: #1C1C18;
  --ink: #F3EFE6; --soft: #C9C2B4; --muted: #8F897C;
  --accent: #E6C27A; --ok: #9DBEA4; --warn: #C4A35A; --danger: #E08A78;
  --line: #2C2B28; --line-strong: #4A473F;
}}
* {{ box-sizing: border-box; }}
body {{
  margin: 0; font-family: system-ui, -apple-system, sans-serif;
  background: var(--bg); color: var(--ink); line-height: 1.45;
}}
header {{
  padding: 20px 24px; border-bottom: 1px solid var(--line);
  background: var(--raised);
}}
header h1 {{ margin: 0 0 6px; font-size: 22px; font-weight: 600; color: var(--ink); }}
header .meta {{ color: var(--muted); font-size: 13px; }}
.summary-bar {{ display: flex; flex-wrap: wrap; gap: 10px; margin-top: 14px; }}
.stat {{ background: var(--bg); border: 1px solid var(--line); border-radius: 8px; padding: 8px 12px; font-size: 13px; }}
.stat strong {{ font-family: ui-monospace, monospace; margin-left: 6px; }}
.stat.pass strong {{ color: var(--ok); }}
.stat.fail strong {{ color: var(--danger); }}
.stat.needs_device strong {{ color: var(--warn); }}
.stat.unverified strong {{ color: var(--muted); }}
nav.tabs {{
  display: flex; flex-wrap: wrap; gap: 6px; padding: 12px 24px;
  border-bottom: 1px solid var(--line); background: var(--bg);
  position: sticky; top: 0; z-index: 10;
}}
nav.tabs button {{
  background: var(--raised); color: var(--soft); border: 1px solid var(--line);
  border-radius: 8px; padding: 8px 14px; font-size: 13px; cursor: pointer;
}}
nav.tabs button.active {{ background: var(--accent); color: #1C1508; border-color: var(--accent); font-weight: 600; }}
main {{ padding: 20px 24px 60px; max-width: 1500px; margin: 0 auto; }}
.tab-panel {{ display: none; }}
.tab-panel.active {{ display: block; }}
.pair-card {{ border: 1px solid var(--line); border-radius: 12px; background: var(--raised); padding: 14px; margin-bottom: 18px; }}
.pair-card h3 {{ margin: 0 0 12px; font-size: 15px; color: var(--accent); }}
.pair-grid {{ display: grid; grid-template-columns: repeat(auto-fit, minmax(280px, 1fr)); gap: 12px; }}
.triple-grid {{ display: grid; grid-template-columns: repeat(auto-fit, minmax(220px, 1fr)); gap: 12px; }}
figure.pane {{ margin: 0; background: var(--bg); border: 1px solid var(--line); border-radius: 8px; overflow: hidden; }}
figure.pane figcaption {{ padding: 6px 10px; font-size: 12px; color: var(--soft); border-bottom: 1px solid var(--line); background: var(--overlay); }}
figure.pane img {{ display: block; width: 100%; height: auto; max-height: 760px; object-fit: contain; background: #000; }}
.placeholder {{ padding: 48px 12px; text-align: center; color: var(--muted); font-size: 13px; }}
.empty-note {{ color: var(--muted); font-size: 14px; }}
.controls-bar {{ display: flex; flex-wrap: wrap; gap: 10px; margin-bottom: 14px; align-items: center; }}
.controls-bar input, .controls-bar select {{
  background: var(--raised); color: var(--ink); border: 1px solid var(--line-strong);
  border-radius: 8px; padding: 8px 10px; font-size: 13px;
}}
.controls-bar input {{ min-width: 260px; flex: 1; }}
.table-wrap {{ overflow-x: auto; border: 1px solid var(--line); border-radius: 10px; margin-bottom: 20px; }}
table {{ width: 100%; border-collapse: collapse; font-size: 12.5px; }}
th, td {{ padding: 8px 10px; text-align: left; border-bottom: 1px solid var(--line); vertical-align: top; }}
th {{ background: var(--overlay); color: var(--accent); position: sticky; top: 0; }}
tr:hover td {{ background: rgba(230,194,122,0.05); }}
code {{ font-family: ui-monospace, monospace; font-size: 12px; color: var(--ink); }}
.badge {{
  display: inline-block; padding: 2px 7px; border-radius: 6px; font-size: 11px;
  font-weight: 600; font-family: ui-monospace, monospace; border: 1px solid transparent;
}}
.badge.pass {{ color: var(--ok); border-color: var(--ok); }}
.badge.fail, .badge.p0 {{ color: var(--danger); border-color: var(--danger); }}
.badge.needs_device, .badge.p1, .badge.partial {{ color: var(--warn); border-color: var(--warn); }}
.badge.unverified, .badge.p2 {{ color: var(--muted); border-color: var(--line-strong); }}
a {{ color: var(--accent); text-decoration: none; }}
a:hover {{ text-decoration: underline; }}
details.parity-details {{ margin-top: 18px; border: 1px solid var(--line); border-radius: 10px; padding: 10px 14px; background: var(--raised); }}
details.parity-details summary {{ cursor: pointer; font-weight: 600; color: var(--accent); margin-bottom: 10px; }}
</style>
</head>
<body>
<header>
  <h1>Hanami UI Audit Gallery</h1>
  <div class="meta">Generated {html.escape(generated_at)} &middot; API 35 shots: {len(api35_shots)} &middot; API 30 shots: {len(api30_shots)} &middot; Phone shots: {len(phone_shots)} &middot; Structural drift excluded: {drift_count}</div>
  <div class="summary-bar">
    <div class="stat pass">PASS<strong>{counts["PASS"]}</strong></div>
    <div class="stat fail">FAIL<strong>{counts["FAIL"]}</strong></div>
    <div class="stat needs_device">NEEDS_DEVICE<strong>{counts["NEEDS_DEVICE"]}</strong></div>
    <div class="stat unverified">UNVERIFIED<strong>{counts["UNVERIFIED"]}</strong></div>
    <div class="stat">Style P0/P1/P2<strong>{parity_p0}/{parity_p1}/{parity_p2}</strong></div>
  </div>
</header>
<nav class="tabs" role="tablist">
  <button class="active" data-tab="tab1">1. Compose vs View</button>
  <button data-tab="tab2">2. Scale &amp; Locale</button>
  <button data-tab="tab3">3. IME &amp; Landscape</button>
  <button data-tab="tab4">4. API 35 vs API 30</button>
  <button data-tab="tab5">5. Emulator vs Phone</button>
  <button data-tab="tab6">6. Interactive Ledger &amp; UT</button>
</nav>
<main>
  <section id="tab1" class="tab-panel active">{"".join(tab1_cards)}</section>
  <section id="tab2" class="tab-panel">{"".join(tab2_cards)}</section>
  <section id="tab3" class="tab-panel">{"".join(tab3_cards)}</section>
  <section id="tab4" class="tab-panel">{"".join(tab4_cards)}</section>
  <section id="tab5" class="tab-panel">{"".join(tab5_cards)}</section>
  <section id="tab6" class="tab-panel">
    <h2>UT-01..UT-08 Progress (docs/UI_ACCEPTANCE_MATRIX.md)</h2>
    <div class="table-wrap">
      <table>
        <thead><tr><th>UT</th><th>Requirement</th><th>Status</th><th>PASS</th><th>FAIL</th><th>NEEDS_DEVICE</th><th>UNVERIFIED</th></tr></thead>
        <tbody>{"".join(ut_rows_html)}</tbody>
      </table>
    </div>
    <h2>Interactive Click Ledger (<span id="ledger-count">{len(merged)}</span> rows)</h2>
    <div class="controls-bar">
      <input id="ledger-search" type="search" placeholder="Search control_id, screen, observed effect, config..."/>
      <select id="ledger-status">
        <option value="ALL">All statuses</option>
        <option value="PASS">PASS</option>
        <option value="FAIL">FAIL</option>
        <option value="NEEDS_DEVICE">NEEDS_DEVICE</option>
        <option value="UNVERIFIED">UNVERIFIED</option>
      </select>
      <select id="ledger-source">
        <option value="ALL">All sources</option>
        <option value="emulator">emulator</option>
        <option value="phone">phone</option>
        <option value="inventory">inventory (unmatched)</option>
      </select>
    </div>
    <div class="table-wrap">
      <table>
        <thead><tr><th>Status</th><th>Control</th><th>Screen</th><th>Config</th><th>Source</th><th>Action</th><th>Observed</th><th>Evidence</th></tr></thead>
        <tbody id="ledger-body"></tbody>
      </table>
    </div>
    {parity_section}
  </section>
</main>
<script>
const LEDGER = {ledger_json};
const tabs = document.querySelectorAll('nav.tabs button');
tabs.forEach(btn => {{
  btn.addEventListener('click', () => {{
    tabs.forEach(b => b.classList.remove('active'));
    document.querySelectorAll('.tab-panel').forEach(p => p.classList.remove('active'));
    btn.classList.add('active');
    document.getElementById(btn.dataset.tab).classList.add('active');
  }});
}});
function esc(s) {{
  return String(s ?? '').replace(/[&<>"']/g, c => ({{'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}}[c]));
}}
function renderLedger() {{
  const q = document.getElementById('ledger-search').value.trim().toLowerCase();
  const st = document.getElementById('ledger-status').value;
  const src = document.getElementById('ledger-source').value;
  const filtered = LEDGER.filter(r => {{
    if (st !== 'ALL' && String(r.status).toUpperCase() !== st) return false;
    if (src !== 'ALL' && String(r.source).toLowerCase() !== src) return false;
    if (!q) return true;
    const hay = [r.control_id, r.screen, r.config, r.source, r.pre_state, r.action, r.expected_effect, r.observed_effect, (r.ut_ids||[]).join(' ')].join(' ').toLowerCase();
    return hay.includes(q);
  }});
  document.getElementById('ledger-count').textContent = String(filtered.length);
  const tbody = document.getElementById('ledger-body');
  tbody.innerHTML = filtered.map(r => {{
    const badgeCls = esc(String(r.status || 'UNVERIFIED').toLowerCase());
    const links = [];
    if (r.screenshot_href) links.push(`<a href="${{esc(r.screenshot_href)}}" target="_blank">PNG</a>`);
    if (r.dump_href) links.push(`<a href="${{esc(r.dump_href)}}" target="_blank">XML</a>`);
    return `<tr>
      <td><span class="badge ${{badgeCls}}">${{esc(r.status)}}</span></td>
      <td><code>${{esc(r.control_id)}}</code></td>
      <td>${{esc(r.screen)}}</td>
      <td><code>${{esc(r.config)}}</code></td>
      <td>${{esc(r.source)}}</td>
      <td>${{esc(r.action)}}</td>
      <td>${{esc(r.observed_effect)}}</td>
      <td>${{links.join(' · ') || '—'}}</td>
    </tr>`;
  }}).join('');
}}
document.getElementById('ledger-search').addEventListener('input', renderLedger);
document.getElementById('ledger-status').addEventListener('change', renderLedger);
document.getElementById('ledger-source').addEventListener('change', renderLedger);
renderLedger();
</script>
</body>
</html>
"""


def generate_gallery(
    *,
    out_dir: Path,
    inventory_path: Path | None = None,
    parity_path: Path | None = None,
    api35_dir: Path | None = None,
    api30_dir: Path | None = None,
    phone_dir: Path | None = None,
) -> tuple[Path, dict[str, int]]:
    out_dir.mkdir(parents=True, exist_ok=True)
    inventory = _load_json(inventory_path)
    parity = _load_json(parity_path)

    ledgers: list[dict[str, Any]] = []
    for src_dir, default_src in (
        (api35_dir, "emulator"),
        (api30_dir, "emulator"),
        (phone_dir, "phone"),
    ):
        for row in _load_ledger(src_dir, default_src):
            row["screenshot_href"] = _resolve_artifact_link(src_dir, row.get("screenshot"), out_dir)
            row["dump_href"] = _resolve_artifact_link(src_dir, row.get("hierarchy_dump"), out_dir)
            ledgers.append(row)

    merged, counts = _combine_inventory_and_ledgers(inventory, ledgers)
    ut_summary = _compute_ut_summary(merged)
    api35_shots = _collect_screenshots(api35_dir, "emulator_api35", out_dir)
    api30_shots = _collect_screenshots(api30_dir, "emulator_api30", out_dir)
    phone_shots = _collect_screenshots(phone_dir, "phone", out_dir)

    index_path = out_dir / "index.html"
    doc = _build_html(
        out_dir=out_dir,
        inventory=inventory,
        parity=parity,
        merged=merged,
        counts=counts,
        ut_summary=ut_summary,
        api35_shots=api35_shots,
        api30_shots=api30_shots,
        phone_shots=phone_shots,
    )
    index_path.write_text(doc, encoding="utf-8")
    return index_path, counts


def _verify_links_exist(index_path: Path) -> list[str]:
    text = index_path.read_text(encoding="utf-8")
    broken: list[str] = []
    ledger_match = re.search(r"const LEDGER = (\[.*?\]);\n", text, flags=re.S)
    if ledger_match:
        rows = json.loads(ledger_match.group(1).replace("<\\/", "</"))
        for row in rows:
            for key in ("screenshot_href", "dump_href"):
                ref = row.get(key)
                if not ref:
                    continue
                target = (index_path.parent / ref).resolve()
                if not target.exists():
                    broken.append(ref)
    html_only = re.sub(r"<script\b[^>]*>.*?</script>", "", text, flags=re.S | re.I)
    for m in re.finditer(r'(?:src|href)="([^"]+)"', html_only):
        ref = m.group(1)
        if ref.startswith(("http://", "https://", "file://", "#", "data:")):
            continue
        target = (index_path.parent / ref).resolve()
        if not target.exists():
            broken.append(ref)
    return broken


def self_test() -> None:
    # Verify UT_DEFINITIONS match docs/UI_ACCEPTANCE_MATRIX.md verbatim
    matrix_path = Path(__file__).resolve().parents[1] / "docs" / "UI_ACCEPTANCE_MATRIX.md"
    if matrix_path.is_file():
        matrix_txt = matrix_path.read_text(encoding="utf-8")
        for ut_id, title in UT_DEFINITIONS:
            assert f"| {ut_id} | {title} |" in matrix_txt, (
                f"UT definition mismatch vs docs/UI_ACCEPTANCE_MATRIX.md: {ut_id} -> {title}"
            )

    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        inv_path = root / "ui_inventory.json"
        inv_path.write_text(json.dumps({
            "production_screens": [{"id": "chat", "name": "Chat", "stack": "view", "file": "MainActivity.java", "line": 1}],
            "production_controls": [
                {
                    "id": "ctrl_matched",
                    "screen": "Chat",
                    "stack": "view",
                    "widget": "Button",
                    "raw_id": "chat_send",
                    "resource_id_or_tag": "chat_send@ChatComposer:232",
                    "handler_kind": "in_app",
                    "file": "ChatComposer.kt",
                    "line": 232,
                    "snippet": "send()",
                    "default_status": "UNVERIFIED",
                    "ut_ids": ["UT-08"],
                },
                {
                    "id": "ctrl_unmatched",
                    "screen": "Settings",
                    "stack": "view",
                    "widget": "Button",
                    "raw_id": "settings_ghost_btn",
                    "resource_id_or_tag": "settings_ghost_btn",
                    "handler_kind": "in_app",
                    "file": "Settings.java",
                    "line": 99,
                    "snippet": "ghost()",
                    "default_status": "UNVERIFIED",
                    "ut_ids": ["UT-05"],
                },
            ],
            "structural_drift_non_production": [],
        }), encoding="utf-8")

        api35 = root / "emulator_api35"
        shots = api35 / "screenshots" / "api35_en_default_1.0"
        shots.mkdir(parents=True)
        png_bytes = (
            b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR\x00\x00\x00\x01\x00\x00\x00\x01"
            b"\x08\x02\x00\x00\x00\x90wS\xde\x00\x00\x00\x0cIDATx\x9cc\xf8\x0f\x00"
            b"\x00\x01\x01\x00\x05\x18\xd8N\x00\x00\x00\x00IEND\xaeB`\x82"
        )
        (shots / "home_loaded.png").write_bytes(png_bytes)
        dumps = api35 / "dumps" / "api35_en_default_1.0"
        dumps.mkdir(parents=True)
        (dumps / "home_loaded.xml").write_text("<hierarchy/>", encoding="utf-8")
        (api35 / "click_ledger.jsonl").write_text(json.dumps({
            "control_id": "chat_send",
            "screen": "Chat",
            "config": "api35_en_default_1.0",
            "source": "emulator",
            "pre_state": "loaded",
            "action": "tap",
            "expected_effect": "streams",
            "observed_effect": "FAKE_STREAM_BEGIN",
            "status": "PASS",
            "screenshot": "screenshots/api35_en_default_1.0/home_loaded.png",
            "hierarchy_dump": "dumps/api35_en_default_1.0/home_loaded.xml",
            "ut_ids": ["UT-08"],
        }) + "\n", encoding="utf-8")

        out_dir = root / "gallery"
        index_path, counts = generate_gallery(
            out_dir=out_dir,
            inventory_path=inv_path,
            api35_dir=api35,
        )
        assert index_path.is_file(), "index.html must be generated"
        assert counts["PASS"] == 1, f"Expected 1 PASS, got {counts}"
        assert counts["UNVERIFIED"] == 1, f"Unmatched inventory row MUST stay UNVERIFIED, got {counts}"
        content = index_path.read_text(encoding="utf-8")
        assert "settings_ghost_btn" in content, "Unmatched control must appear in ledger"
        assert "No runtime ledger match — stays UNVERIFIED" in content
        broken = _verify_links_exist(index_path)
        assert not broken, f"Broken links in generated HTML: {broken}"

        empty_out = root / "gallery_empty"
        empty_idx, empty_counts = generate_gallery(out_dir=empty_out)
        assert empty_idx.is_file()
        assert empty_counts["PASS"] == 0

    print("ui-audit-gallery.py --self-test PASSED: UT matrix matches docs, unmatched stay UNVERIFIED, links valid.")


def main() -> int:
    parser = argparse.ArgumentParser(description="Build Hanami UI audit HTML gallery.")
    parser.add_argument("--out", default="ui_audit_out/gallery", help="Output gallery directory")
    parser.add_argument("--inventory", help="Path to ui_inventory.json")
    parser.add_argument("--parity", help="Path to style_parity_report.json")
    parser.add_argument("--api35", help="Path to emulator API 35 audit dir")
    parser.add_argument("--api30", help="Path to emulator API 30 audit dir")
    parser.add_argument("--phone", help="Path to physical phone audit dir")
    parser.add_argument("--self-test", action="store_true", help="Run gallery self-test")
    args = parser.parse_args()

    if args.self_test:
        self_test()
        return 0

    index_path, counts = generate_gallery(
        out_dir=Path(args.out),
        inventory_path=Path(args.inventory) if args.inventory else None,
        parity_path=Path(args.parity) if args.parity else None,
        api35_dir=Path(args.api35) if args.api35 else None,
        api30_dir=Path(args.api30) if args.api30 else None,
        phone_dir=Path(args.phone) if args.phone else None,
    )
    print(f"Generated UI audit gallery: {index_path} ({counts})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
