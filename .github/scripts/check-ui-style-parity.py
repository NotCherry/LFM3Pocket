#!/usr/bin/env python3
"""Static UI style-parity & regression guard for Hanami (LFM3Pocket).

Extends check-ui-tokens.py with full 3-way token sync (AtlasColors.kt <->
StillwaterUi.kt <-> res/values/colors.xml), disabled color parity (single-line
and multiline), corner-radius scale, unstyled dialogs/menus (AlertDialog,
PopupMenu, BottomSheetDialog in both Java & Kotlin), button/input chrome,
touch-target floor (including .heightIn(min=<48.dp) and missing
minimumInteractiveComponentSize()), typography drift (including
SettingsUiFactory implementations), dead/no-op click handlers, and ARGB hex
literals. (Python 3 stdlib only.)
"""
from __future__ import annotations

import argparse
from dataclasses import dataclass
import hashlib
import json
from pathlib import Path
import re
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
PKG_REL = Path("app/src/main/java/com/notcherry/lfm3pocket")
COLORS_XML_REL = Path("app/src/main/res/values/colors.xml")
ATLAS_COLORS_REL = PKG_REL / "ui/theme/AtlasColors.kt"
STILLWATER_UI_REL = PKG_REL / "StillwaterUi.kt"
STILLWATER_FONTS_REL = PKG_REL / "ui/theme/StillwaterFonts.kt"
ATLAS_TYPOGRAPHY_REL = PKG_REL / "ui/theme/AtlasTypography.kt"
STILLWATER_READABLE_REL = PKG_REL / "StillwaterReadable.kt"
RUNTIME_NOTIFICATIONS_REL = PKG_REL / "RuntimeNotifications.java"

HEX_ALLOWLIST_RELS = {
    ATLAS_COLORS_REL,
    STILLWATER_UI_REL,
    RUNTIME_NOTIFICATIONS_REL,
}

ALLOWED_RADII_DP = {0.0, 6.0, 8.0, 12.0, 16.0, 20.0}

# (canonical_name, atlas_name, stillwater_name, xml_name_or_none)
TOKEN_MAP: list[tuple[str, str, str, str | None]] = [
    ("surface", "surface", "SURFACE", "still_surface"),
    ("surfaceRaised", "surfaceRaised", "RAISED", "still_raised"),
    ("surfaceOverlay", "surfaceOverlay", "OVERLAY", "still_overlay"),
    ("ink", "ink", "INK", "still_ink"),
    ("inkSoft", "inkSoft", "SOFT", "still_soft"),
    ("inkMuted", "inkMuted", "MUTED", "still_muted"),
    ("inkDisabled", "inkDisabled", "DISABLED", "still_disabled"),
    ("accent", "accent", "CANDLE", "still_candle"),
    ("candleInk", "candleInk", "CANDLE_INK", "still_candle_ink"),
    ("codeBg", "codeBg", "CODE_BG", None),
    ("border", "border", "LINE", None),
    ("borderSubtle", "borderSubtle", "BORDER_SUBTLE", None),
    ("borderStrong", "borderStrong", "BORDER_STRONG", None),
    ("danger", "danger", "DANGER", None),
    ("warn", "warn", "WARN", None),
    ("ok", "ok", "OK", None),
    ("cursor", "cursor", "CANDLE", None),
]

ATLAS_TOKEN_RE = re.compile(r"\bval\s+([A-Za-z0-9_]+)\s*:\s*Color\s*=\s*Color\(\s*0x([0-9A-Fa-f]{8})\s*\)")
STILLWATER_TOKEN_RE = re.compile(
    r"(?:@JvmField\s+val\s+([A-Z0-9_]+)\s*=\s*0x([0-9A-Fa-f]{8})\.toInt\(\)"
    r"|\bstatic\s+final\s+int\s+([A-Z0-9_]+)\s*=\s*0x([0-9A-Fa-f]{8})\s*;)"
)
XML_TOKEN_RE = re.compile(r'<color\s+name="([^"]+)">#([0-9A-Fa-f]{6,8})</color>')

HEX_ARGB_RE = re.compile(r"\b0x[0-9A-Fa-f]{8}\b", re.I)
COMPOSE_COLOR_RE = re.compile(r"Color\(\s*0x[0-9A-Fa-f]{8}\s*\)", re.I)
ALLOW_MARK_RE = re.compile(r"ui-tokens:\s*allow", re.I)

ROUNDED_CORNER_RE = re.compile(r"\bRoundedCornerShape\s*\(([^)]*)\)")
DP_NUM_RE = re.compile(r"(?<![A-Za-z0-9_.])(\d+(?:\.\d+)?)\.dp\b")
STILLWATER_BOX_RE = re.compile(r"\bbox\s*\([^)]*,\s*(\d+(?:\.\d+)?)f?\s*\)")
SET_CORNER_RADIUS_RE = re.compile(r"(?:\.setCornerRadius\s*\(|\.cornerRadius\s*=)")
DP_CALL_NUM_RE = re.compile(r"\bdp(?:Px)?\s*\((?:[^,)]*,\s*)?(\d+(?:\.\d+)?)f?\s*\)")
RAW_RADIUS_MULT_RE = re.compile(r"^\s*(\d+(?:\.\d+)?)f?\s*(?:\*|$)")

RAW_TYPEFACE_RE = re.compile(r"\bTypeface\.(?:DEFAULT|SANS_SERIF|SERIF|MONOSPACE)\b")
RAW_FONT_FAMILY_RE = re.compile(r"\bFontFamily\.(?:SansSerif|Serif|Monospace|Default)\b")
COMPOSE_FONT_SIZE_RE = re.compile(r"\bfontSize\s*=\s*(\d+(?:\.\d+)?)\.sp\b")
VIEW_TEXT_SIZE_RE = re.compile(
    r"(?:\.setTextSize\s*\(\s*(?:TypedValue\.COMPLEX_UNIT_SP\s*,\s*)?(\d+(?:\.\d+)?)f?\s*\)"
    r"|\.textSize\s*=\s*(\d+(?:\.\d+)?)f?\b)"
)

ENABLED_TEXT_COLORS_MUTED_RE = re.compile(r"\benabledTextColors\s*\(\s*[^,)]+,\s*(?:StillwaterUi\.)?MUTED\s*\)", re.S)
COMPOSE_DISABLED_MUTED_RE = re.compile(r"\bdisabledContentColor\s*=\s*[^,\n)]*\binkMuted\b", re.S)
DEAD_JAVA_LISTENER_RE = re.compile(r"\.setOnClickListener\s*\(\s*(?:\(?\s*[A-Za-z0-9_]*\s*\)?\s*->\s*\{\s*\})")
DEAD_KT_LISTENER_RE = re.compile(r"\.setOnClickListener\s*\{\s*\}")
DEAD_COMPOSE_ONCLICK_RE = re.compile(r"\bonClick\s*=\s*\{\s*\}")

DIALOG_BUILDER_RE = re.compile(r"\b(?:android\.app\.)?(?:AlertDialog\.Builder|MaterialAlertDialogBuilder)\s*\(")
POPUP_MENU_RE = re.compile(r"\bPopupMenu\s*\(")
BOTTOM_SHEET_DIALOG_RE = re.compile(r"\bBottomSheetDialog\s*\(")
COMPOSE_ALERT_DIALOG_RE = re.compile(r"\bAlertDialog\s*\(")
COMPOSE_BUTTON_RE = re.compile(r"(?<![A-Za-z0-9_])(OutlinedButton|TextButton|Button)\s*\(")
NEW_VIEW_RE = re.compile(r"\b(?:new\s+)?(Button|EditText)\s*\(")
NEW_IMAGE_BUTTON_RE = re.compile(r"\b(?:new\s+)?ImageButton\s*\(")
SMALL_COMPOSE_SIZE_RE = re.compile(r"\.(?:size|height)\s*\(\s*(\d+(?:\.\d+)?)\.dp\s*\)")
HEIGHT_IN_MIN_RE = re.compile(r"\.heightIn\s*\(\s*min\s*=\s*(\d+(?:\.\d+)?)\.dp")
CLICKABLE_COMPOSE_RE = re.compile(
    r"\b(?:IconButton|Button|OutlinedButton|TextButton|FilterChip)\s*\(|\.(?:clickable|selectable|combinedClickable)\s*[({]"
)


@dataclass
class StyleFinding:
    severity: str
    rule: str
    file: str
    line: int
    detail: str
    key: str

    def fingerprint(self) -> str:
        digest = hashlib.sha1(f"{self.rule}|{self.file}|{self.key}".encode("utf-8")).hexdigest()[:16]
        return f"{self.rule}:{digest}"


def strip_comments_preserve_lines(text: str) -> list[str]:
    out: list[str] = []
    in_block = False
    for raw in text.splitlines():
        buf: list[str] = []
        i = 0
        n = len(raw)
        in_str: str | None = None
        while i < n:
            ch = raw[i]
            nxt = raw[i + 1] if i + 1 < n else ""
            if in_block:
                if ch == "*" and nxt == "/":
                    in_block = False
                    buf.append("  ")
                    i += 2
                else:
                    buf.append(" ")
                    i += 1
                continue
            if in_str:
                buf.append(ch)
                if ch == "\\" and i + 1 < n:
                    buf.append(nxt)
                    i += 2
                    continue
                if ch == in_str:
                    in_str = None
                i += 1
                continue
            if ch == "/" and nxt == "*":
                in_block = True
                buf.append("  ")
                i += 2
                continue
            if ch == "/" and nxt == "/":
                break
            if ch in ('"', "'"):
                in_str = ch
            buf.append(ch)
            i += 1
        out.append("".join(buf))
    return out


def extract_paren_block(lines: list[str], start_idx: int, start_col: int = 0) -> str:
    """Extract balanced (...) call text starting at the first '(' from (start_idx, start_col)."""
    depth = 0
    started = False
    chunks: list[str] = []
    for li in range(start_idx, min(len(lines), start_idx + 80)):
        seg = lines[li][start_col:] if li == start_idx else lines[li]
        for ch in seg:
            if ch == "(":
                depth += 1
                started = True
            if started:
                chunks.append(ch)
            if ch == ")" and started:
                depth -= 1
                if depth == 0:
                    return "".join(chunks)
        if started:
            chunks.append("\n")
    return "".join(chunks)


def _find_stillwater_file(repo_root: Path) -> Path | None:
    kt = repo_root / STILLWATER_UI_REL
    if kt.is_file():
        return kt
    java = repo_root / PKG_REL / "StillwaterUi.java"
    if java.is_file():
        return java
    return None


def check_token_sync(repo_root: Path) -> list[StyleFinding]:
    findings: list[StyleFinding] = []
    atlas_path = repo_root / ATLAS_COLORS_REL
    still_path = _find_stillwater_file(repo_root)
    xml_path = repo_root / COLORS_XML_REL
    if not (atlas_path.is_file() and still_path is not None and xml_path.is_file()):
        return findings

    still_rel = still_path.relative_to(repo_root).as_posix()
    atlas_tokens = {m.group(1): m.group(2).upper() for m in ATLAS_TOKEN_RE.finditer(atlas_path.read_text(encoding="utf-8"))}
    still_tokens: dict[str, str] = {}
    for m in STILLWATER_TOKEN_RE.finditer(still_path.read_text(encoding="utf-8")):
        key = m.group(1) or m.group(3)
        val = (m.group(2) or m.group(4)).upper()
        still_tokens[key] = val
    xml_tokens: dict[str, str] = {}
    for m in XML_TOKEN_RE.finditer(xml_path.read_text(encoding="utf-8")):
        raw = m.group(2).upper()
        xml_tokens[m.group(1)] = ("FF" + raw) if len(raw) == 6 else raw

    for canon, a_key, s_key, x_key in TOKEN_MAP:
        vals: dict[str, str] = {}
        if a_key in atlas_tokens:
            vals[f"AtlasColors.{a_key}"] = atlas_tokens[a_key]
        else:
            findings.append(StyleFinding(
                "P1", "token_sync", ATLAS_COLORS_REL.as_posix(), 1,
                f"Missing token AtlasColors.{a_key} (mapped to StillwaterUi.{s_key})",
                f"missing:{canon}:atlas",
            ))
        if s_key in still_tokens:
            vals[f"StillwaterUi.{s_key}"] = still_tokens[s_key]
        else:
            findings.append(StyleFinding(
                "P1", "token_sync", still_rel, 1,
                f"Missing token StillwaterUi.{s_key} (mapped to AtlasColors.{a_key})",
                f"missing:{canon}:stillwater",
            ))
        if x_key is not None:
            if x_key in xml_tokens:
                vals[f"colors.xml:{x_key}"] = xml_tokens[x_key]
            else:
                findings.append(StyleFinding(
                    "P1", "token_sync", COLORS_XML_REL.as_posix(), 1,
                    f"Missing color resource {x_key} (mapped to AtlasColors.{a_key})",
                    f"missing:{canon}:xml",
                ))
        if len(set(vals.values())) > 1:
            findings.append(StyleFinding(
                "P1", "token_sync", still_rel, 1,
                f"Color token '{canon}' out of sync: {vals}",
                f"mismatch:{canon}",
            ))
    return findings


def _check_dialog_builder(
    clean_lines: list[str],
    idx: int,
    line: str,
    emit,
) -> None:
    line_no = idx + 1
    if "StillwaterUi.showDialog" in line:
        return
    m_var = re.search(r"(?:AlertDialog\.Builder|val|var)\s+([A-Za-z0-9_]+)\s*=\s*(?:new\s+)?(?:android\.app\.)?(?:AlertDialog\.Builder|MaterialAlertDialogBuilder)\s*\(", line)
    if m_var:
        var = m_var.group(1)
        tail = "\n".join(clean_lines[idx:min(len(clean_lines), idx + 60)])
        if re.search(rf"\bStillwaterUi\.showDialog\s*\(\s*{re.escape(var)}\b", tail):
            return
        if re.search(rf"\b{re.escape(var)}\s*\.show\s*\(\s*\)", tail) or re.search(r"\.show\s*\(\s*\)", tail):
            emit(
                "P1", "unstyled_dialog", line_no,
                f"AlertDialog.Builder '{var}' shown directly instead of StillwaterUi.showDialog(...)",
                f"builder_show:{var}",
            )
        return
    # Check enclosing StillwaterUi.showDialog(...) on preceding lines
    lead = "\n".join(clean_lines[max(0, idx - 3):idx + 1])
    if "StillwaterUi.showDialog(" in lead:
        return
    stmt = "\n".join(clean_lines[idx:min(len(clean_lines), idx + 25)])
    stmt = stmt.split(";", 1)[0]
    if re.search(r"\.show\s*\(\s*\)", stmt):
        emit(
            "P1", "unstyled_dialog", line_no,
            "AlertDialog.Builder shown directly via .show() instead of StillwaterUi.showDialog(...)",
            "inline_builder_show",
        )


def scan_style_parity(repo_root: Path = ROOT) -> list[StyleFinding]:
    findings: list[StyleFinding] = []
    findings.extend(check_token_sync(repo_root))

    pkg_dir = repo_root / PKG_REL
    if not pkg_dir.is_dir():
        return findings

    allow_hex = {(repo_root / r).resolve() for r in HEX_ALLOWLIST_RELS}
    # Also allow StillwaterUi.java in synthetic tests.
    allow_hex.add((repo_root / PKG_REL / "StillwaterUi.java").resolve())
    fonts_file = (repo_root / STILLWATER_FONTS_REL).resolve()
    typo_file = (repo_root / ATLAS_TYPOGRAPHY_REL).resolve()
    still_file = _find_stillwater_file(repo_root)
    still_resolved = still_file.resolve() if still_file else None
    readable_file = (repo_root / STILLWATER_READABLE_REL).resolve()

    for path in sorted(pkg_dir.rglob("*")):
        if not path.is_file() or path.suffix not in {".kt", ".java"}:
            continue
        raw_text = path.read_text(encoding="utf-8", errors="replace")
        raw_lines = raw_text.splitlines()
        clean_lines = strip_comments_preserve_lines(raw_text)
        clean_joined = "\n".join(clean_lines)
        rel = path.relative_to(repo_root).as_posix()
        is_kt = path.suffix == ".kt"
        is_java = path.suffix == ".java"
        resolved = path.resolve()
        occ: dict[str, int] = {}

        def emit(severity: str, rule: str, line_no: int, detail: str, base_key: str) -> None:
            n = occ.get(f"{rule}:{base_key}", 0) + 1
            occ[f"{rule}:{base_key}"] = n
            findings.append(StyleFinding(severity, rule, rel, line_no, detail, f"{base_key}#{n}"))

        # Whole-file multiline checks:
        # 1. Empty anonymous View.OnClickListener no-op (Java)
        if is_java:
            for m in re.finditer(
                r"\.setOnClickListener\s*\(\s*new\s+(?:View\.)?OnClickListener\s*\(\s*\)\s*\{\s*(?:@Override\s+)?public\s+void\s+onClick\s*\([^)]*\)\s*\{\s*\}\s*\}\s*\)",
                clean_joined,
            ):
                line_no = clean_joined.count("\n", 0, m.start()) + 1
                emit("P0", "dead_handler", line_no, "Empty anonymous View.OnClickListener no-op", "anon_empty_onclick")

        # 2. Multiline disabled colors (enabledTextColors(..., MUTED) and disabledContentColor = ...inkMuted)
        for m in ENABLED_TEXT_COLORS_MUTED_RE.finditer(clean_joined):
            line_no = clean_joined.count("\n", 0, m.start()) + 1
            snippet = " ".join(m.group(0).split())[:120]
            emit(
                "P1", "disabled_color", line_no,
                f"enabledTextColors uses MUTED instead of DISABLED (diverges from StillwaterControls.inkDisabled): {snippet}",
                snippet[:80],
            )
        if is_kt:
            for m in COMPOSE_DISABLED_MUTED_RE.finditer(clean_joined):
                line_no = clean_joined.count("\n", 0, m.start()) + 1
                snippet = " ".join(m.group(0).split())[:120]
                emit(
                    "P1", "disabled_color", line_no,
                    f"disabledContentColor uses inkMuted instead of inkDisabled: {snippet}",
                    snippet[:80],
                )

        for idx, line in enumerate(clean_lines):
            raw_line = raw_lines[idx]
            stripped = line.strip()
            if not stripped or stripped.startswith("import ") or stripped.startswith("package "):
                continue
            line_no = idx + 1
            allowed_line = bool(ALLOW_MARK_RE.search(raw_line))

            # 1. Forbidden ARGB hex literals
            if resolved not in allow_hex and not allowed_line:
                if COMPOSE_COLOR_RE.search(line) or HEX_ARGB_RE.search(line):
                    emit(
                        "P0", "hex_literal", line_no,
                        f"Forbidden ARGB hex literal outside token allowlist: {stripped[:120]}",
                        stripped[:80],
                    )

            # 2. Dead / no-op click handlers
            if is_java and DEAD_JAVA_LISTENER_RE.search(line):
                emit("P0", "dead_handler", line_no, f"No-op click handler: {stripped[:120]}", stripped[:80])
            if is_kt and DEAD_KT_LISTENER_RE.search(line):
                emit("P0", "dead_handler", line_no, f"Empty Kotlin setOnClickListener {{}} handler: {stripped[:120]}", stripped[:80])
            if is_kt and DEAD_COMPOSE_ONCLICK_RE.search(line):
                ctx_before = "\n".join(clean_lines[max(0, idx - 2):idx + 1])
                ctx_after = "\n".join(clean_lines[idx:min(len(clean_lines), idx + 6)])
                block = ctx_after
                m_open = re.search(r"\b(?:OutlinedButton|TextButton|Button|IconButton)\s*\(", ctx_before)
                if m_open:
                    b_line = max(0, idx - 2) + ctx_before.count("\n", 0, m_open.start())
                    block = extract_paren_block(clean_lines, b_line, 0)
                if not re.search(r"\benabled\s*=\s*false\b", block):
                    emit(
                        "P0", "dead_handler", line_no,
                        f"Empty Compose onClick = {{}} handler: {stripped[:120]}",
                        stripped[:80],
                    )

            # 3. Corner radius scale {0, 6, 8, 12, 16, 20} dp
            if is_kt:
                for m in ROUNDED_CORNER_RE.finditer(line):
                    args = m.group(1)
                    if "%" in args or "percent" in args.lower():
                        continue
                    for dm in DP_NUM_RE.finditer(args):
                        val = float(dm.group(1))
                        if val not in ALLOWED_RADII_DP:
                            emit(
                                "P2", "radius_scale", line_no,
                                f"RoundedCornerShape({dm.group(1)}.dp) is outside Stillwater scale {sorted(int(x) for x in ALLOWED_RADII_DP)}dp",
                                f"rounded:{dm.group(1)}",
                            )
            for m in STILLWATER_BOX_RE.finditer(line):
                if "float radiusDp" in line or "radiusDp: Float" in line:
                    continue
                val = float(m.group(1))
                if val not in ALLOWED_RADII_DP:
                    emit(
                        "P2", "radius_scale", line_no,
                        f"StillwaterUi.box radius {m.group(1)}dp is outside Stillwater scale {sorted(int(x) for x in ALLOWED_RADII_DP)}dp",
                        f"box:{m.group(1)}",
                    )
            for m in SET_CORNER_RADIUS_RE.finditer(line):
                if ".setCornerRadius" in m.group(0):
                    paren_arg = extract_paren_block(clean_lines, idx, m.end() - 1)
                    arg = paren_arg[1:-1].strip() if paren_arg.startswith("(") and paren_arg.endswith(")") else paren_arg.strip()
                else:
                    arg = line[m.end():].split(";", 1)[0].strip()
                dm = DP_CALL_NUM_RE.search(arg) or RAW_RADIUS_MULT_RE.search(arg)
                if dm:
                    val = float(dm.group(1))
                    if val not in ALLOWED_RADII_DP:
                        emit(
                            "P2", "radius_scale", line_no,
                            f"cornerRadius ({arg[:40]}) uses {dm.group(1)}dp outside Stillwater scale {sorted(int(x) for x in ALLOWED_RADII_DP)}dp",
                            f"cornerRadius:{dm.group(1)}",
                        )

            # 4. Unstyled dialogs & menus (both Java and Kotlin!)
            if resolved != still_resolved:
                if DIALOG_BUILDER_RE.search(line):
                    _check_dialog_builder(clean_lines, idx, line, emit)
                if POPUP_MENU_RE.search(line):
                    ctx = "\n".join(clean_lines[max(0, idx - 3):idx + 3])
                    if "R.style.Theme_Stillwater" not in ctx and "ContextThemeWrapper" not in ctx:
                        emit(
                            "P1", "unstyled_dialog", line_no,
                            "PopupMenu created without ContextThemeWrapper(..., R.style.Theme_Stillwater)",
                            "unstyled_popup_menu",
                        )
                if BOTTOM_SHEET_DIALOG_RE.search(line):
                    ctx = "\n".join(clean_lines[max(0, idx - 2):idx + 6])
                    if "R.style.Theme_Stillwater" not in ctx and "StillwaterUi." not in ctx:
                        emit(
                            "P1", "unstyled_dialog", line_no,
                            "BottomSheetDialog created without Stillwater theme/styling",
                            "unstyled_bottom_sheet",
                        )
            if is_kt and COMPOSE_ALERT_DIALOG_RE.search(line):
                m_dlg = COMPOSE_ALERT_DIALOG_RE.search(line)
                block = extract_paren_block(clean_lines, idx, m_dlg.start() if m_dlg else 0)
                missing = [
                    k for k in ("containerColor", "titleContentColor", "textContentColor")
                    if k not in block
                ]
                if missing:
                    emit(
                        "P1", "unstyled_dialog", line_no,
                        f"Compose AlertDialog missing Stillwater colors: {', '.join(missing)}",
                        f"compose_dialog:{','.join(missing)}",
                    )

            # 5. Button & input chrome
            if is_kt:
                m_btn = COMPOSE_BUTTON_RE.search(line)
                if m_btn:
                    btn_name = m_btn.group(1)
                    block = extract_paren_block(clean_lines, idx, m_btn.start())
                    if "StillwaterControls." not in block:
                        emit(
                            "P2", "button_chrome", line_no,
                            f"Compose {btn_name} missing StillwaterControls.* colors",
                            f"compose_btn:{btn_name}",
                        )
            if resolved != still_resolved and path.stem != "SettingsUiFactory":
                m_new = NEW_VIEW_RE.search(line)
                if m_new and not re.search(rf":\s*{m_new.group(1)}\b|fun\s+{m_new.group(1)}\b", line):
                    vtype = m_new.group(1)
                    m_assign = re.search(r"([A-Za-z0-9_]+)\s*=\s*(?:new\s+)?(?:Button|EditText)\s*\(", line)
                    if m_assign:
                        vname = m_assign.group(1)
                        tail = "\n".join(clean_lines[idx:min(len(clean_lines), idx + 35)])
                        styled = bool(re.search(
                            rf"(?:StillwaterUi|SettingsUiFactory|ui|host)\.[A-Za-z0-9_]+\s*\(\s*{re.escape(vname)}\b",
                            tail,
                        ))
                        if not styled:
                            emit(
                                "P2", "button_chrome", line_no,
                                f"View `{vtype}` ({vname}) not styled via StillwaterUi.* or SettingsUiFactory.*",
                                f"new_{vtype}:{vname}",
                            )

            # 6. Touch target floor (including .heightIn(min=<48.dp) and missing minimumInteractiveComponentSize())
            if is_kt:
                hm = HEIGHT_IN_MIN_RE.search(line)
                if hm and float(hm.group(1)) < 48.0:
                    ctx = "\n".join(clean_lines[max(0, idx - 6):min(len(clean_lines), idx + 6)])
                    if ".minimumInteractiveComponentSize()" not in ctx:
                        emit(
                            "P1", "touch_target", line_no,
                            f"heightIn(min = {hm.group(1)}.dp) is below 48dp without .minimumInteractiveComponentSize()",
                            f"heightIn_min:{hm.group(1)}",
                        )
                if CLICKABLE_COMPOSE_RE.search(line):
                    ctx = extract_paren_block(clean_lines, idx, 0) if "(" in line else "\n".join(clean_lines[idx:min(len(clean_lines), idx + 6)])
                    if ".minimumInteractiveComponentSize()" not in ctx:
                        for sm in SMALL_COMPOSE_SIZE_RE.finditer(ctx):
                            val = float(sm.group(1))
                            if 0 < val < 48.0:
                                if ".clickable" in line or ".selectable" in line or re.search(
                                    r"modifier\s*=\s*Modifier[^,\n]*\.(?:size|height)\s*\(\s*" + re.escape(sm.group(1)) + r"\.dp",
                                    ctx,
                                ):
                                    emit(
                                        "P1", "touch_target", line_no,
                                        f"Clickable Compose control has explicit {sm.group(1)}.dp (<48dp) without .minimumInteractiveComponentSize()",
                                        f"compose_touch:{sm.group(1)}",
                                    )
            if NEW_IMAGE_BUTTON_RE.search(line):
                tail = "\n".join(clean_lines[idx:min(len(clean_lines), idx + 25)])
                has_min_w = bool(re.search(r"(?:setMin(?:imum)?Width\s*\(|min(?:imum)?Width\s*=)", tail))
                has_min_h = bool(re.search(r"(?:setMin(?:imum)?Height\s*\(|min(?:imum)?Height\s*=)", tail))
                if not (has_min_w and has_min_h):
                    emit(
                        "P1", "touch_target", line_no,
                        "View ImageButton missing explicit >=48dp minimumWidth and minimumHeight",
                        "imagebutton_touch",
                    )

            # 7. Typography drift (check both Java and Kotlin, including SettingsUiFactory impls)
            if resolved != still_resolved and RAW_TYPEFACE_RE.search(line):
                emit(
                    "P2", "typography", line_no,
                    f"Raw Android Typeface constant bypassing StillwaterUi.serif/sans/sansMedium/mono: {stripped[:120]}",
                    stripped[:80],
                )
            if is_kt and resolved != fonts_file and RAW_FONT_FAMILY_RE.search(line):
                emit(
                    "P2", "typography", line_no,
                    f"Raw Compose FontFamily constant bypassing StillwaterFonts/AtlasTypography: {stripped[:120]}",
                    stripped[:80],
                )
            if is_kt and resolved != typo_file and COMPOSE_FONT_SIZE_RE.search(line):
                emit(
                    "P2", "typography", line_no,
                    f"Ad-hoc fontSize in sp bypassing AtlasTypography roles: {stripped[:120]}",
                    stripped[:80],
                )
            if resolved != readable_file and resolved != still_resolved:
                if VIEW_TEXT_SIZE_RE.search(line) and "StillwaterReadable.setTextSizeSp" not in line:
                    emit(
                        "P2", "typography", line_no,
                        f"Raw setTextSize/textSize bypassing StillwaterReadable.setTextSizeSp: {stripped[:120]}",
                        stripped[:80],
                    )

    return findings


def build_report(findings: list[StyleFinding]) -> dict:
    ordered = sorted(findings, key=lambda f: ({"P0": 0, "P1": 1, "P2": 2}.get(f.severity, 9), f.rule, f.file, f.line, f.detail))
    items = []
    counts = {"p0": 0, "p1": 0, "p2": 0}
    for i, f in enumerate(ordered, 1):
        sev_key = f.severity.lower()
        if sev_key in counts:
            counts[sev_key] += 1
        items.append({
            "id": f"STY-{i:03d}",
            "severity": f.severity,
            "rule": f.rule,
            "file": f.file,
            "line": f.line,
            "detail": f.detail,
            "fingerprint": f.fingerprint(),
        })
    return {
        "summary": {
            "p0": counts["p0"],
            "p1": counts["p1"],
            "p2": counts["p2"],
            "total": len(items),
        },
        "findings": items,
    }


def self_test() -> None:
    """Run all 4 mandatory negative-control mutations plus blind-spot checks."""
    with tempfile.TemporaryDirectory() as tmp:
        tmp_root = Path(tmp)
        pkg = tmp_root / PKG_REL
        (pkg / "ui/theme").mkdir(parents=True)
        (tmp_root / COLORS_XML_REL).parent.mkdir(parents=True)

        # Clean baseline token files using Kotlin StillwaterUi.kt
        (pkg / "ui/theme/AtlasColors.kt").write_text(
            "package com.notcherry.lfm3pocket.ui.theme\n"
            "data class AtlasColors(\n"
            + "\n".join(f"    val {a}: Color = Color(0xFF111111)," for _, a, _, _ in TOKEN_MAP)
            + "\n)\n",
            encoding="utf-8",
        )
        seen_s: set[str] = set()
        still_lines = ["package com.notcherry.lfm3pocket", "internal object StillwaterUi {"]
        for _, _, s, _ in TOKEN_MAP:
            if s not in seen_s:
                seen_s.add(s)
                still_lines.append(f"    @JvmField val {s} = 0xFF111111.toInt()")
        still_lines.append("}")
        (pkg / "StillwaterUi.kt").write_text("\n".join(still_lines) + "\n", encoding="utf-8")

        (tmp_root / COLORS_XML_REL).write_text(
            '<?xml version="1.0" encoding="utf-8"?><resources>\n'
            + "\n".join(f'    <color name="{x}">#111111</color>' for _, _, _, x in TOKEN_MAP if x)
            + "\n</resources>\n",
            encoding="utf-8",
        )

        # Mutation 1: broken / no-op button handlers (Java + Compose + Kotlin listener)
        (pkg / "MutDeadHandler.java").write_text(
            "class MutDeadHandler { void b() { btn.setOnClickListener(v -> {}); } }\n",
            encoding="utf-8",
        )
        (pkg / "MutDeadHandler.kt").write_text(
            "@Composable fun M() { Button(onClick = {}, colors = StillwaterControls.buttonColors()) {} }\n"
            "fun k(v: View) { v.setOnClickListener {} }\n",
            encoding="utf-8",
        )

        # Mutation 2: unstyled AlertDialog.Builder.show() (Java + Kotlin) + PopupMenu + BottomSheetDialog
        (pkg / "MutDialog.java").write_text(
            'class MutDialog { void d(Context ctx) { new AlertDialog.Builder(ctx).setTitle("x").show(); } }\n',
            encoding="utf-8",
        )
        (pkg / "MutDialogKt.kt").write_text(
            'fun d(ctx: Context, anchor: View) {\n'
            '  AlertDialog.Builder(ctx).setTitle("x").show()\n'
            '  PopupMenu(ctx, anchor).show()\n'
            '  BottomSheetDialog(ctx).show()\n'
            '}\n',
            encoding="utf-8",
        )

        # Mutation 3: off-scale corner radius (RoundedCornerShape(10.dp) + box(..., 10f))
        (pkg / "MutRadius.kt").write_text("val s = RoundedCornerShape(10.dp)\n", encoding="utf-8")
        (pkg / "MutRadius.java").write_text("class MutRadius { Object o = box(ctx, RAISED, LINE, 10f); }\n", encoding="utf-8")

        # Mutation 4: off-token color + mismatched token + raw font + SettingsUiFactory textSize + blind spots
        (pkg / "MutStyle.kt").write_text(
            "val bad = Color(0xFF123456)\n"
            "val ff = FontFamily.SansSerif\n"
            "@Composable fun Tiny() {\n"
            "  OutlinedButton(\n"
            "    onClick = { go() },\n"
            "    modifier = Modifier.heightIn(min = 40.dp),\n"
            "    colors = ButtonDefaults.outlinedButtonColors(\n"
            "      disabledContentColor = MaterialTheme.atlasColors.inkMuted,\n"
            "    ),\n"
            "  ) {}\n"
            "}\n",
            encoding="utf-8",
        )
        (pkg / "MutFont.java").write_text(
            "class MutFont { void f(TextView tv) { tv.setTypeface(Typeface.DEFAULT); } }\n",
            encoding="utf-8",
        )
        (pkg / "SettingsUiFactory.kt").write_text(
            "fun makeLabel(tv: TextView) { tv.textSize = 15f }\n",
            encoding="utf-8",
        )
        # Mismatch StillwaterUi.kt token vs AtlasColors.kt
        sw_txt = (pkg / "StillwaterUi.kt").read_text(encoding="utf-8")
        (pkg / "StillwaterUi.kt").write_text(
            sw_txt.replace("@JvmField val SOFT = 0xFF111111.toInt()", "@JvmField val SOFT = 0xFF222222.toInt()"),
            encoding="utf-8",
        )

        found = scan_style_parity(tmp_root)
        rules = {(f.rule, Path(f.file).name) for f in found}

        assert ("dead_handler", "MutDeadHandler.java") in rules, f"mutation 1 Java: {found}"
        assert ("dead_handler", "MutDeadHandler.kt") in rules, f"mutation 1 Compose/Kt: {found}"
        assert ("unstyled_dialog", "MutDialog.java") in rules, f"mutation 2 Java dialog: {found}"
        assert sum(1 for f in found if f.rule == "unstyled_dialog" and Path(f.file).name == "MutDialogKt.kt") == 3, (
            f"mutation 2 Kt dialog/PopupMenu/BottomSheetDialog: {found}"
        )
        assert ("radius_scale", "MutRadius.kt") in rules, f"mutation 3 Compose radius: {found}"
        assert ("radius_scale", "MutRadius.java") in rules, f"mutation 3 View box: {found}"
        assert ("hex_literal", "MutStyle.kt") in rules, f"mutation 4 hex: {found}"
        assert ("typography", "MutStyle.kt") in rules, f"mutation 4 FontFamily: {found}"
        assert ("typography", "MutFont.java") in rules, f"mutation 4 Typeface: {found}"
        assert ("typography", "SettingsUiFactory.kt") in rules, f"blind spot SettingsUiFactory typography: {found}"
        assert ("touch_target", "MutStyle.kt") in rules, f"blind spot heightIn(min=40.dp): {found}"
        assert ("disabled_color", "MutStyle.kt") in rules, f"blind spot multiline disabledContentColor: {found}"
        assert any(f.rule == "token_sync" and "inkSoft" in f.detail for f in found), f"mutation 4 token sync: {found}"

        # Negative control: --fail-on-p1 must reject a P1 even if its fingerprint is baselined.
        p1_findings = [f for f in found if f.severity in {"P0", "P1"}]
        assert p1_findings, f"expected at least one P0/P1 in self-test fixtures: {found}"
        bl_path = tmp_root / "baseline.json"
        bl_path.write_text(
            json.dumps({"fingerprints": sorted({f.fingerprint() for f in found})}),
            encoding="utf-8",
        )
        blocked = check_baseline_gate(build_report(found), bl_path, fail_on_p1=True)
        assert blocked == 1, f"expected --fail-on-p1 to reject baselined P0/P1, got rc={blocked}"
        allowed = check_baseline_gate(build_report(found), bl_path, fail_on_p1=False)
        assert allowed == 0, f"expected plain --baseline to allow baselined P1, got rc={allowed}"

    print("check-ui-style-parity self-test OK (all 4 negative-control mutations + blind spots + --fail-on-p1 caught)")


def check_baseline_gate(report: dict, baseline_path: Path, fail_on_p1: bool = False) -> int:
    if not baseline_path.is_file():
        print(f"ERROR: baseline file not found: {baseline_path}", file=sys.stderr)
        return 1
    baseline = json.loads(baseline_path.read_text(encoding="utf-8"))
    known = set(baseline.get("fingerprints", []))
    regressions = [f for f in report["findings"] if f["fingerprint"] not in known]
    s = report["summary"]
    if regressions:
        print(f"UI style parity check FAILED: {len(regressions)} new regression(s) not in baseline:", file=sys.stderr)
        for r in regressions:
            print(f"  - [{r['severity']}] {r['rule']} {r['file']}:{r['line']}: {r['detail']} ({r['fingerprint']})", file=sys.stderr)
        return 1
    if fail_on_p1 and (s["p0"] > 0 or s["p1"] > 0):
        print(
            f"UI style parity check FAILED (--fail-on-p1): P0={s['p0']} P1={s['p1']} must be 0 even when baselined:",
            file=sys.stderr,
        )
        for r in report["findings"]:
            if r["severity"] in {"P0", "P1"}:
                print(f"  - [{r['severity']}] {r['rule']} {r['file']}:{r['line']}: {r['detail']}", file=sys.stderr)
        return 1
    print(
        f"UI style parity check OK (0 new regressions vs baseline; "
        f"baselined total={s['total']} [P0={s['p0']}, P1={s['p1']}, P2={s['p2']}])"
    )
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="Check Stillwater UI style parity and regression baseline.")
    parser.add_argument("--report", help="Write full JSON report to this path")
    parser.add_argument("--write-baseline", help="Write baseline JSON snapshot of current findings")
    parser.add_argument("--baseline", help="Fail only on new regressions not present in baseline JSON")
    parser.add_argument("--fail-on-p1", action="store_true", help="Fail on any P0 or P1 finding even when baselined")
    parser.add_argument("--strict", action="store_true", help="Fail on any finding")
    parser.add_argument("--self-test", action="store_true", help="Run negative-control mutation self-tests")
    args = parser.parse_args()

    if args.self_test:
        self_test()
        if not (args.report or args.write_baseline or args.baseline or args.strict or args.fail_on_p1):
            return 0

    report = build_report(scan_style_parity(ROOT))

    if args.report:
        rp = Path(args.report)
        rp.parent.mkdir(parents=True, exist_ok=True)
        rp.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")

    if args.write_baseline:
        bp = Path(args.write_baseline)
        bp.parent.mkdir(parents=True, exist_ok=True)
        baseline_payload = {
            "summary": report["summary"],
            "fingerprints": sorted({f["fingerprint"] for f in report["findings"]}),
        }
        bp.write_text(json.dumps(baseline_payload, indent=2) + "\n", encoding="utf-8")
        print(f"Wrote style parity baseline to {bp} ({len(baseline_payload['fingerprints'])} fingerprints)")
        if not (args.baseline or args.strict):
            return 0

    if args.baseline:
        return check_baseline_gate(report, Path(args.baseline), fail_on_p1=args.fail_on_p1)

    if args.fail_on_p1 and (report["summary"]["p0"] > 0 or report["summary"]["p1"] > 0):
        print(
            f"UI style parity check FAILED (--fail-on-p1): "
            f"P0={report['summary']['p0']} P1={report['summary']['p1']}",
            file=sys.stderr,
        )
        return 1

    if args.strict and report["findings"]:
        print(f"UI style parity check FAILED (--strict): {report['summary']['total']} finding(s):", file=sys.stderr)
        for r in report["findings"]:
            print(f"  - [{r['severity']}] {r['rule']} {r['file']}:{r['line']}: {r['detail']}", file=sys.stderr)
        return 1

    s = report["summary"]
    print(f"UI style parity scan complete: total={s['total']} (P0={s['p0']}, P1={s['p1']}, P2={s['p2']})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
