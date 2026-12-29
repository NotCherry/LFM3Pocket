#!/usr/bin/env python3
"""Deterministic static inventory of Hanami production screens and interactive UI controls.

Scans app/src/main/AndroidManifest.xml and app/src/main/java/com/notcherry/lfm3pocket/
(including subpackages such as dictation/ and ui/, Python 3 stdlib only). Classifies
unreachable/test-only UI composables and classes (such as SettingsScreen.kt) under
structural_drift_non_production so they never inflate production verification counts.
Every production control receives a unique, non-empty resource_id_or_tag (real id/tag
when unique, or a stable synthetic key otherwise).

UT-01..UT-08 mapping follows docs/UI_ACCEPTANCE_MATRIX.md verbatim.
"""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import sys
import tempfile
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
PKG_REL = Path("app/src/main/java/com/notcherry/lfm3pocket")
MANIFEST_REL = Path("app/src/main/AndroidManifest.xml")

ANDROID_NS = "{http://schemas.android.com/apk/res/android}"

# Verbatim scope from docs/UI_ACCEPTANCE_MATRIX.md
UT_MATRIX_LABELS: dict[str, str] = {
    "UT-01": "Atlas theme tokens applied app-wide (Home / Chat / History / Settings)",
    "UT-02": "Structured turns; no raw thinking / XML tags in answer body",
    "UT-03": "Markdown + sources + media chips readable",
    "UT-04": "Reasoning rail collapse/expand; stream cursor preserved",
    "UT-05": "Chat hero: model / search / settings out of primary viewport",
    "UT-06": "History list/reader parity with live chat rendering",
    "UT-07": "Tool card + consent chrome Atlas; Approve/Reject IDs stable",
    "UT-08": "Existing Stage 1 chat E2E green (IDs + flat transcript contract)",
}

COMPOSE_PATTERNS: list[tuple[str, re.Pattern[str], str]] = [
    ("OutlinedButton", re.compile(r"\bOutlinedButton\s*\("), "compose"),
    ("TextButton", re.compile(r"\bTextButton\s*\("), "compose"),
    ("IconButton", re.compile(r"\bIconButton\s*\("), "compose"),
    ("FloatingActionButton", re.compile(r"\bFloatingActionButton\s*\("), "compose"),
    ("DropdownMenuItem", re.compile(r"\bDropdownMenuItem\s*\("), "compose"),
    ("FilterChip", re.compile(r"\bFilterChip\s*\("), "compose"),
    ("Checkbox", re.compile(r"\bCheckbox\s*\("), "compose"),
    ("Switch", re.compile(r"\bSwitch\s*\("), "compose"),
    ("Slider", re.compile(r"\bSlider\s*\("), "compose"),
    ("AlertDialog", re.compile(r"\bAlertDialog\s*\("), "dialog"),
    ("Button", re.compile(r"(?<![A-Za-z0-9_])Button\s*\("), "compose"),
    ("Tab", re.compile(r"(?<![A-Za-z0-9_])Tab\s*\("), "compose"),
    ("selectable", re.compile(r"\.selectable\s*\("), "compose"),
    ("combinedClickable", re.compile(r"\.combinedClickable\s*\("), "compose"),
    ("clickable", re.compile(r"\.clickable\s*[({]"), "compose"),
]

VIEW_PATTERNS: list[tuple[str, re.Pattern[str], str]] = [
    ("setOnClickListener", re.compile(r"\.setOnClickListener\s*[({]"), "view"),
    ("setOnLongClickListener", re.compile(r"\.setOnLongClickListener\s*[({]"), "view"),
    ("setOnCheckedChangeListener", re.compile(r"\.setOnCheckedChangeListener\s*[({]"), "view"),
    ("setOnSeekBarChangeListener", re.compile(r"\.setOnSeekBarChangeListener\s*\("), "view"),
    ("setOnMenuItemClickListener", re.compile(r"\.setOnMenuItemClickListener\s*[({]"), "view"),
    ("SeekBar", re.compile(r"\b(?:new\s+)?SeekBar\s*\("), "view"),
    ("EditText", re.compile(r"\b(?:new\s+)?EditText\s*\("), "view"),
    ("PopupMenu", re.compile(r"\bPopupMenu\s*\("), "dialog"),
    ("BottomSheetDialog", re.compile(r"\bBottomSheetDialog\s*\("), "dialog"),
    ("StillwaterUi.showDialog", re.compile(r"\bStillwaterUi\.showDialog\s*\("), "dialog"),
    ("AlertDialog.Builder", re.compile(r"\b(?:android\.app\.)?(?:AlertDialog\.Builder|MaterialAlertDialogBuilder)\s*\("), "dialog"),
    ("setPositiveButton", re.compile(r"\.setPositiveButton\s*\("), "dialog"),
    ("setNegativeButton", re.compile(r"\.setNegativeButton\s*\("), "dialog"),
    ("setNeutralButton", re.compile(r"\.setNeutralButton\s*\("), "dialog"),
    ("setSingleChoiceItems", re.compile(r"\.setSingleChoiceItems\s*\("), "dialog"),
    ("setItems", re.compile(r"\.setItems\s*\("), "dialog"),
]

TAG_RE = re.compile(
    r'(?:testTag\s*(?:=\s*|\(\s*)(?:'
    r'tag\s*\(\s*"([^"]+)"'
    r'|"\$\{?(?:context\.)?packageName\}?:id/([^"]+)"'
    r'|(?:context\.)?packageName\s*\+\s*":id/([^"]+)"'
    r'|"([^"]+)"'
    r'))'
)
RID_RE = re.compile(r"\bR\.id\.([A-Za-z0-9_]+)")
SET_ID_RE = re.compile(r"([A-Za-z0-9_]+)\s*(?:\.setId\s*\(\s*R\.id\.([A-Za-z0-9_]+)\s*\)|\.id\s*=\s*R\.id\.([A-Za-z0-9_]+))")
RECEIVER_RE = re.compile(r"([A-Za-z0-9_]+)\s*\.\s*setOn(?:Long)?ClickListener\s*[({]")
CHECKED_RECEIVER_RE = re.compile(r"([A-Za-z0-9_]+)\s*\.\s*setOnCheckedChangeListener\s*[({]")
SEEKBAR_RECEIVER_RE = re.compile(r"([A-Za-z0-9_]+)\s*\.\s*setOnSeekBarChangeListener\s*\(")
MENU_RECEIVER_RE = re.compile(r"([A-Za-z0-9_]+)\s*\.\s*setOnMenuItemClickListener\s*[({]")
COMPOSABLE_FUN_RE = re.compile(r"@Composable\s+(?:(?:internal|private|public)\s+)?fun\s+([A-Za-z0-9_]+)\s*\(")
ABSTRACT_COMPOSE_VIEW_RE = re.compile(r"\bclass\s+([A-Za-z0-9_]+)\b[^{]*:\s*AbstractComposeView\b")
SCREEN_NAME_RE = re.compile(r"(Screen|Home|About|Panel|Navigation|Content|List|Status|Sheet|Dialog|Mode)$")

STATIC_SCREEN_MAP = {
    "ComposeHostActivity": "Home",
    "ComposeHostScreens": "Home",
    "BottomNavigation": "Navigation",
    "StarterTaskList": "Tasks",
    "ReflexHomeCard": "Home",
    "ChatPanel": "Chat",
    "ChatPanelStrips": "Chat",
    "ChatComposer": "Chat",
    "ChatTurnList": "Chat",
    "ChatLiveStatus": "Chat",
    "ChatToolCard": "Chat/Tools",
    "ChatToolTimeline": "Chat/Tools",
    "MarkdownBody": "Chat",
    "ChatShellSection": "Chat",
    "HistoryActivity": "History",
    "HistoryScreen": "History",
    "HistoryDeleteDialogs": "History/Dialogs",
    "ToolConfirmationActivity": "ToolConfirmation",
    "CameraCaptureActivity": "CameraCapture",
    "CameraChatActivity": "CameraChat",
    "MainActivity": "MainActivity",
    "ModelManagerPanel": "Models",
    "ModelQuickSwitcherDialog": "Models/QuickSwitcher",
    "ModelDownloadDialogs": "Models/Downloads",
    "RecommendedModelCard": "Models/Recommended",
    "AttachmentImportCoordinator": "Chat/Attachments",
    "VoiceInputCoordinator": "Chat/Voice",
    "VoiceCaptureDialog": "Chat/VoiceCapture",
    "VoiceToolPromptCard": "Chat/Voice",
    "CalendarPickerHelper": "Settings/Calendar",
    "SettingStepperHelper": "Settings/Stepper",
    "SettingsModeController": "Settings",
    "SettingsNavigationController": "Settings",
    "InferenceSettingsRows": "Settings/Inference",
}


def strip_comments_preserve_lines(text: str) -> list[str]:
    """Return lines with // and /* */ comments blanked out, preserving line count."""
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


def parse_manifest_activities(manifest_path: Path) -> list[str]:
    if not manifest_path.is_file():
        return []
    tree = ET.parse(manifest_path)
    root = tree.getroot()
    app = root.find("application")
    if app is None:
        return []
    names: list[str] = []
    for act in app.findall("activity"):
        raw = act.attrib.get(f"{ANDROID_NS}name", "")
        if not raw:
            continue
        simple = raw.rsplit(".", 1)[-1]
        if simple not in names:
            names.append(simple)
    return names


def classify_screen(rel_path: str, manifest_activities: set[str]) -> str:
    norm = rel_path.replace("\\", "/")
    stem = Path(norm).stem
    if "/dictation/" in norm:
        if stem == "DictationAsrSheet":
            return "Dictation/AsrSheet"
        if stem == "DictationDiarizationDetailsDialog":
            return "Dictation/Dialogs"
        if stem == "DictationSheets":
            return "Dictation/Dialogs"
        return "Dictation"
    if stem in STATIC_SCREEN_MAP:
        return STATIC_SCREEN_MAP[stem]
    if stem.endswith("SettingsSection"):
        return f"Settings/{stem[:-len('SettingsSection')]}"
    if stem in manifest_activities:
        return stem
    return stem


EXTERNAL_OS_RE = re.compile(
    r"\b(?:action_view|action_send|action_open_document|action_get_content|"
    r"openbrowser|openbrowserurl|githubissueurlbuilder|settings_diag_github|"
    r"settings\.action_|clipboard|copytoclipboard|role_assistant|"
    r"defaultassistant|notificationlistener|calendarpicker|open_document|"
    r"pick_model|import_file|launch_app)\b",
    re.I,
)
NETWORK_RE = re.compile(
    r"\b(?:download|upload|diagnosticspasteuploader|httpurlconnection|"
    r"websearch|search_test|probe|mcp|paste|tinyvocapackdownload|"
    r"modeldownload|search_endpoint|api_key)\b|download|upload|paste",
    re.I,
)
HARDWARE_RE = re.compile(
    r"(?:cameraButton|speakButton|recordButton|captureButton|takePhoto|captureStill|"
    r"camera_capture|camera_chat_torch|camera_chat_flip|record_audio|toggleSpeak|"
    r"startListening|dictat|flashlight|shutter|microphone|VoiceInputCoordinator|voiceCoordinator)",
    re.I,
)


def infer_handler_kind(widget: str, res_id: str, snippet: str, context: str, file_name: str) -> str:
    local = f"{res_id} {snippet}"
    hay = f"{file_name} {local} {context}"
    if EXTERNAL_OS_RE.search(f"{file_name} {local}") or re.search(
        r"\b(?:action_view|openbrowserurl|githubissueurlbuilder|settings\.action_|action_open_document|copytoclipboard|role_assistant)\b",
        context,
        re.I,
    ):
        return "external_os"
    if NETWORK_RE.search(f"{file_name} {local}") or re.search(
        r"\b(?:diagnosticspasteuploader|httpurlconnection|websearch|modeldownload|tinyvocapackdownload)\b",
        context,
        re.I,
    ):
        return "network"
    if HARDWARE_RE.search(local) or (
        "camera_cancel" not in res_id.lower()
        and re.search(r"(?:captureStill|takePhoto|record_audio|startListening|toggleSpeak)", local, re.I)
    ):
        return "hardware"
    if "startactivity" in hay.lower() and not re.search(
        r"\b(?:historyactivity|mainactivity|composehostactivity|toolconfirmationactivity|cameracaptureactivity|camerachatactivity)\b",
        context,
        re.I,
    ):
        return "external_os"
    return "in_app"


def infer_ut_ids(screen: str, file_name: str, res_id: str, snippet: str) -> list[str]:
    """Map control to UT-01..UT-08 verbatim per docs/UI_ACCEPTANCE_MATRIX.md."""
    hay = f"{screen} {file_name} {res_id} {snippet}".lower()
    uts: list[str] = []

    def add(u: str) -> None:
        if u not in uts:
            uts.append(u)

    if screen in {"Home", "Navigation", "Tasks"} or "appearance" in hay or "interface_size" in hay or "theme" in hay:
        add("UT-01")
    if screen.startswith("Settings") or any(k in hay for k in ("settings_open", "model_import", "search_", "inference", "models")):
        add("UT-05")
    if "chatturnlist" in hay or "think" in hay or "transcript" in hay:
        add("UT-02")
    if any(k in hay for k in ("markdown", "source", "attach", "media", "pdf", "image", "citation", "turn_attachment")):
        add("UT-03")
    if any(k in hay for k in ("reasoning", "live_status", "livestatus", "cursor", "stream")):
        add("UT-04")
    if screen.startswith("History") or "history" in hay:
        add("UT-06")
    if screen == "ToolConfirmation" or screen == "Chat/Tools" or any(
        k in hay for k in ("tool_", "toolconfirm", "consent", "approve", "reject", "externaltool", "integration", "mcp", "calendar")
    ):
        add("UT-07")
    if screen in {"Chat", "MainActivity", "Chat/Voice", "Chat/VoiceCapture", "Chat/Attachments"} or screen.startswith("Dictation") or any(
        k in hay for k in ("send", "stop", "composer", "prompt", "chat_")
    ):
        add("UT-08")
    if not uts:
        add("UT-01")
    return uts


def _first_group(match: re.Match[str] | None) -> str:
    if not match:
        return ""
    for g in match.groups():
        if g:
            return g
    return ""


def extract_resource_id(lines: list[str], idx: int, widget: str, set_ids: dict[str, str]) -> str:
    line = lines[idx]
    window_start = max(0, idx - 4)
    window_end = min(len(lines), idx + 14)
    snippet_window = "\n".join(lines[idx:window_end])
    full_window = "\n".join(lines[window_start:window_end])

    if widget in {
        "setOnClickListener",
        "setOnLongClickListener",
        "setOnCheckedChangeListener",
        "setOnSeekBarChangeListener",
        "setOnMenuItemClickListener",
    }:
        m = (
            RECEIVER_RE.search(line)
            or CHECKED_RECEIVER_RE.search(line)
            or SEEKBAR_RECEIVER_RE.search(line)
            or MENU_RECEIVER_RE.search(line)
        )
        if m:
            recv = m.group(1)
            if recv in set_ids:
                return set_ids[recv]
            m_find = re.search(r"findViewById\s*\(\s*R\.id\.([A-Za-z0-9_]+)\s*\)", line)
            if m_find:
                return m_find.group(1)
            return recv

    m_tag = TAG_RE.search(snippet_window)
    if m_tag:
        return _first_group(m_tag)

    m_rid = RID_RE.search(line)
    if m_rid:
        return m_rid.group(1)

    m_tag_prev = TAG_RE.search(full_window)
    if m_tag_prev:
        return _first_group(m_tag_prev)

    m_rid_near = RID_RE.search(snippet_window)
    if m_rid_near:
        return m_rid_near.group(1)

    return ""


def make_unique_key(raw_id: str, stem: str, widget: str, line_no: int, used: set[str]) -> str:
    """Return a unique, non-empty resource_id_or_tag or stable synthetic key."""
    base = raw_id.strip() if raw_id else f"synth:{stem}:{widget}:{line_no}"
    if base not in used:
        used.add(base)
        return base
    # Disambiguate collisions stably by file stem + line number (+ counter if same line).
    candidate = f"{base}@{stem}:{line_no}"
    if candidate not in used:
        used.add(candidate)
        return candidate
    n = 2
    while f"{candidate}#{n}" in used:
        n += 1
    unique = f"{candidate}#{n}"
    used.add(unique)
    return unique


def count_controls_in_file(path: Path, lines: list[str]) -> int:
    is_kt = path.suffix == ".kt"
    total = 0
    for raw in lines:
        s = raw.strip()
        if not s or s.startswith("import ") or s.startswith("package "):
            continue
        if re.match(r"^(?:static|public|private|protected|final)\s+[\w<>.,\s]+\s+showDialog\s*\(", s):
            continue
        matched_line = False
        if is_kt:
            for name, pat, _ in COMPOSE_PATTERNS:
                if pat.search(raw):
                    total += 1
                    matched_line = True
                    if name not in {"clickable", "combinedClickable", "selectable"}:
                        break
        if not matched_line:
            for name, pat, _ in VIEW_PATTERNS:
                if pat.search(raw):
                    total += 1
                    if name == "StillwaterUi.showDialog":
                        break
    return total


def _is_ui_source(p: Path, txt: str) -> bool:
    if p.suffix == ".kt" and ("@Composable" in txt or "AbstractComposeView" in txt):
        return True
    return False


def _collect_drift_files(
    source_files: list[Path],
    raw_texts: dict[Path, str],
    clean_lines: dict[Path, list[str]],
    repo_root: Path,
    manifest_set: set[str],
) -> tuple[set[Path], list[dict]]:
    drift_files: set[Path] = set()
    structural_drift: list[dict] = []

    for p in source_files:
        rel = p.relative_to(repo_root).as_posix()
        stem = p.stem
        if stem in manifest_set or "/ui/theme/" in rel:
            continue
        txt = raw_texts[p]
        if _is_ui_source(p, txt):
            fns = COMPOSABLE_FUN_RE.findall(txt)
            views = ABSTRACT_COMPOSE_VIEW_RE.findall(txt)
            symbols = [stem] + fns + views
            sym_res = [re.compile(rf"\b{re.escape(s)}\b") for s in symbols if s]
            referenced = any(
                any(r.search(otxt) for r in sym_res)
                for other, otxt in raw_texts.items()
                if other != p
            )
            if not referenced:
                ctrl_count = count_controls_in_file(p, clean_lines[p])
                drift_files.add(p)
                structural_drift.append({
                    "file": rel,
                    "reason": "Unreferenced @Composable/AbstractComposeView file in app/src/main/ (test/recipe-only; not wired into production hosts)",
                    "control_count": ctrl_count,
                })
        elif p.suffix == ".java":
            ctrl_count = count_controls_in_file(p, clean_lines[p])
            if ctrl_count == 0 or stem in {"StillwaterUi", "SettingsUiFactory", "StillwaterReadable"}:
                continue
            stem_re = re.compile(rf"\b{re.escape(stem)}\b")
            referenced = any(stem_re.search(otxt) for other, otxt in raw_texts.items() if other != p)
            if not referenced:
                drift_files.add(p)
                structural_drift.append({
                    "file": rel,
                    "reason": "Unreferenced Java UI class in app/src/main// (not referenced by any production file or manifest)",
                    "control_count": ctrl_count,
                })
    return drift_files, structural_drift


def scan_repository(repo_root: Path = ROOT) -> dict:
    java_dir = repo_root / PKG_REL
    manifest_path = repo_root / MANIFEST_REL
    manifest_activities = parse_manifest_activities(manifest_path)
    manifest_set = set(manifest_activities)

    source_files = sorted(
        p for p in java_dir.rglob("*")
        if p.is_file() and p.suffix in {".kt", ".java"}
    )
    raw_texts: dict[Path, str] = {
        p: p.read_text(encoding="utf-8", errors="replace") for p in source_files
    }
    clean_lines: dict[Path, list[str]] = {
        p: strip_comments_preserve_lines(txt) for p, txt in raw_texts.items()
    }

    drift_files, structural_drift = _collect_drift_files(
        source_files, raw_texts, clean_lines, repo_root, manifest_set
    )

    production_screens: list[dict] = []
    seen_screens: set[str] = set()
    for p in source_files:
        if p in drift_files:
            continue
        stem = p.stem
        rel = p.relative_to(repo_root).as_posix()
        txt = raw_texts[p]
        lines = clean_lines[p]
        if stem in manifest_set:
            stack = "compose" if (p.suffix == ".kt" and ("setContent" in txt or "@Composable" in txt)) else "view"
            line_no = next(
                (i + 1 for i, l in enumerate(lines) if re.search(rf"\b(?:class|interface)\s+{re.escape(stem)}\b", l)),
                1,
            )
            sid = f"screen_{stem.lower()}"
            if sid not in seen_screens:
                seen_screens.add(sid)
                production_screens.append({
                    "id": sid,
                    "name": stem,
                    "stack": stack,
                    "file": rel,
                    "line": line_no,
                })
        elif p.suffix == ".kt" and "/ui/theme/" not in rel:
            for m in ABSTRACT_COMPOSE_VIEW_RE.finditer(txt):
                cls = m.group(1)
                line_no = txt.count("\n", 0, m.start()) + 1
                sid = f"screen_{cls.lower()}"
                if sid not in seen_screens:
                    seen_screens.add(sid)
                    production_screens.append({
                        "id": sid,
                        "name": cls,
                        "stack": "hybrid_compose_view",
                        "file": rel,
                        "line": line_no,
                    })
            if "@Composable" in txt:
                for m in COMPOSABLE_FUN_RE.finditer(txt):
                    fn = m.group(1)
                    if not SCREEN_NAME_RE.search(fn):
                        continue
                    if re.search(rf"\bprivate\s+fun\s+{re.escape(fn)}\b", txt):
                        continue
                    line_no = txt.count("\n", 0, m.start()) + 1
                    sid = f"screen_{fn.lower()}"
                    if sid not in seen_screens:
                        seen_screens.add(sid)
                        production_screens.append({
                            "id": sid,
                            "name": fn,
                            "stack": "compose",
                            "file": rel,
                            "line": line_no,
                        })

    # Capture public Compose screens declared inside Activity files
    for p in source_files:
        if p in drift_files or p.stem not in manifest_set or p.suffix != ".kt":
            continue
        rel = p.relative_to(repo_root).as_posix()
        txt = raw_texts[p]
        for m in COMPOSABLE_FUN_RE.finditer(txt):
            fn = m.group(1)
            if not SCREEN_NAME_RE.search(fn):
                continue
            line_no = txt.count("\n", 0, m.start()) + 1
            sid = f"screen_{fn.lower()}"
            if sid not in seen_screens:
                seen_screens.add(sid)
                production_screens.append({
                    "id": sid,
                    "name": fn,
                    "stack": "compose",
                    "file": rel,
                    "line": line_no,
                })

    production_controls: list[dict] = []
    used_keys: set[str] = set()
    ctrl_idx = 0
    for p in source_files:
        if p in drift_files:
            continue
        rel = p.relative_to(repo_root).as_posix()
        lines = clean_lines[p]
        is_kt = p.suffix == ".kt"
        screen = classify_screen(rel, manifest_set)
        set_ids: dict[str, str] = {}
        for m in SET_ID_RE.finditer("\n".join(lines)):
            set_ids[m.group(1)] = m.group(2) or m.group(3)

        for idx, line in enumerate(lines):
            stripped = line.strip()
            if not stripped or stripped.startswith("import ") or stripped.startswith("package "):
                continue
            if re.match(r"^(?:static|public|private|protected|final|internal)\s+(?:fun\s+)?[\w<>.,\s]+\s+showDialog\s*\(", stripped):
                continue
            if p.stem == "StillwaterUi" and ("AlertDialog.Builder builder" in stripped or "fun showDialog(" in stripped):
                continue
            matched_entries: list[tuple[str, str]] = []
            if is_kt:
                for wname, pat, stack in COMPOSE_PATTERNS:
                    if pat.search(line):
                        matched_entries.append((wname, stack))
                        if wname not in {"clickable", "combinedClickable", "selectable"}:
                            break
            skip_builder = False
            for wname, pat, stack in VIEW_PATTERNS:
                if wname == "AlertDialog.Builder" and skip_builder:
                    continue
                if pat.search(line):
                    if wname == "StillwaterUi.showDialog":
                        skip_builder = True
                    if is_kt and wname == "AlertDialog.Builder" and "AlertDialog.Builder" not in line:
                        continue
                    # Avoid matching Kotlin class declarations/imports or type annotations for EditText/SeekBar
                    if wname in {"EditText", "SeekBar"} and re.search(rf":\s*{wname}\b|ArrayList<{wname}>|List<{wname}>", line):
                        continue
                    matched_entries.append((wname, stack))

            for wname, stack in matched_entries:
                ctrl_idx += 1
                raw_id = extract_resource_id(lines, idx, wname, set_ids)
                unique_key = make_unique_key(raw_id, p.stem, wname, idx + 1, used_keys)
                ctx_slice = "\n".join(lines[max(0, idx - 2):min(len(lines), idx + 8)])
                snippet = stripped[:160]
                production_controls.append({
                    "id": f"ctrl_{ctrl_idx:03d}",
                    "screen": screen,
                    "stack": stack,
                    "widget": wname,
                    "raw_id": raw_id,
                    "resource_id_or_tag": unique_key,
                    "handler_kind": infer_handler_kind(wname, raw_id or unique_key, snippet, ctx_slice, p.name),
                    "file": rel,
                    "line": idx + 1,
                    "snippet": snippet,
                    "default_status": "UNVERIFIED",
                    "ut_ids": infer_ut_ids(screen, p.name, raw_id or unique_key, snippet),
                })

    return {
        "generated_at": datetime.now(timezone.utc).replace(microsecond=0).isoformat(),
        "ut_matrix": UT_MATRIX_LABELS,
        "production_screens": production_screens,
        "production_controls": production_controls,
        "structural_drift_non_production": structural_drift,
    }


def render_markdown(inv: dict) -> str:
    screens = inv["production_screens"]
    controls = inv["production_controls"]
    drift = inv["structural_drift_non_production"]

    by_screen: dict[str, int] = {}
    by_stack: dict[str, int] = {}
    by_handler: dict[str, int] = {}
    for c in controls:
        by_screen[c["screen"]] = by_screen.get(c["screen"], 0) + 1
        by_stack[c["stack"]] = by_stack.get(c["stack"], 0) + 1
        by_handler[c["handler_kind"]] = by_handler.get(c["handler_kind"], 0) + 1

    lines = [
        "# Hanami Production UI Inventory",
        "",
        f"Generated: `{inv['generated_at']}`",
        "",
        f"- **Production screens / surfaces:** {len(screens)}",
        f"- **Production interactive controls:** {len(controls)} (all default to `UNVERIFIED`)",
        f"- **Non-production structural drift files:** {len(drift)}",
        "- **By stack:** " + ", ".join(f"`{k}`: {v}" for k, v in sorted(by_stack.items())),
        "- **By handler kind:** " + ", ".join(f"`{k}`: {v}" for k, v in sorted(by_handler.items())),
        "",
        "## Production Screens",
        "",
        "| ID | Name | Stack | File | Line |",
        "|---|---|---|---|---|",
    ]
    for s in screens:
        lines.append(f"| `{s['id']}` | `{s['name']}` | {s['stack']} | `{s['file']}` | {s['line']} |")

    lines += [
        "",
        "## Control Counts by Screen",
        "",
        "| Screen | Controls |",
        "|---|---|",
    ]
    for screen, count in sorted(by_screen.items(), key=lambda kv: (-kv[1], kv[0])):
        lines.append(f"| {screen} | {count} |")

    lines += [
        "",
        "## Structural Drift (Non-Production)",
        "",
        "| File | Controls | Reason |",
        "|---|---|---|",
    ]
    for d in drift:
        lines.append(f"| `{d['file']}` | {d['control_count']} | {d['reason']} |")

    lines += [
        "",
        "## Production Controls",
        "",
        "| ID | Screen | Stack | Widget | Resource ID / Tag | Handler | UT IDs | Location |",
        "|---|---|---|---|---|---|---|---|",
    ]
    for c in controls:
        res = f"`{c['resource_id_or_tag']}`"
        uts = ", ".join(c["ut_ids"])
        lines.append(
            f"| `{c['id']}` | {c['screen']} | {c['stack']} | `{c['widget']}` | {res} | `{c['handler_kind']}` | {uts} | `{c['file']}:{c['line']}` |"
        )
    return "\n".join(lines) + "\n"


def self_test() -> None:
    with tempfile.TemporaryDirectory() as tmp:
        tmp_root = Path(tmp)
        pkg = tmp_root / PKG_REL
        (pkg / "dictation").mkdir(parents=True)
        manifest = tmp_root / MANIFEST_REL
        manifest.parent.mkdir(parents=True, exist_ok=True)
        manifest.write_text(
            '<?xml version="1.0" encoding="utf-8"?>\n'
            '<manifest xmlns:android="http://schemas.android.com/apk/res/android">\n'
            '  <application>\n'
            '    <activity android:name=".SyntheticViewActivity" android:exported="false"/>\n'
            '    <activity android:name=".SyntheticComposeActivity" android:exported="false"/>\n'
            '  </application>\n'
            '</manifest>\n',
            encoding="utf-8",
        )
        (pkg / "SyntheticViewActivity.java").write_text(
            "package com.notcherry.lfm3pocket;\n"
            "class SyntheticViewActivity extends Activity {\n"
            "  void bind() {\n"
            "    btn.setId(R.id.synthetic_btn);\n"
            "    btn.setOnClickListener(v -> doThing());\n"
            "    SeekBar bar = new SeekBar(this);\n"
            "    EditText edit = new EditText(this);\n"
            "  }\n"
            "}\n",
            encoding="utf-8",
        )
        (pkg / "SyntheticComposeActivity.kt").write_text(
            "package com.notcherry.lfm3pocket\n"
            "@Composable\n"
            "fun SyntheticScreen() {\n"
            '  Button(onClick = { doThing() }, modifier = Modifier.testTag("synth_compose_btn")) {}\n'
            "  val k = Button(this)\n"
            "  k.id = R.id.synth_kt_id\n"
            "  k.setOnClickListener { doThing() }\n"
            "  SynthPanel(this)\n"
            "  DictationListMode()\n"
            "}\n",
            encoding="utf-8",
        )
        (pkg / "SynthPanel.kt").write_text(
            "package com.notcherry.lfm3pocket\n"
            "class SynthPanel(c: Context) : AbstractComposeView(c) {\n"
            "  @Composable override fun Content() { Button(onClick = { go() }) {} }\n"
            "}\n",
            encoding="utf-8",
        )
        (pkg / "dictation" / "DictationListMode.kt").write_text(
            "package com.notcherry.lfm3pocket.dictation\n"
            "@Composable fun DictationListMode() {\n"
            '  Button(onClick = { rec() }, modifier = Modifier.testTag("${context.packageName}:id/dictation_new_record")) {}\n'
            "}\n",
            encoding="utf-8",
        )
        (pkg / "OrphanRecipeScreen.kt").write_text(
            "package com.notcherry.lfm3pocket\n"
            "@Composable\n"
            "fun OrphanRecipeScreen() {\n"
            "  Button(onClick = { noop() }) {}\n"
            "}\n",
            encoding="utf-8",
        )

        inv = scan_repository(tmp_root)
        ctrls = inv["production_controls"]
        assert any(c["widget"] == "setOnClickListener" and c["resource_id_or_tag"] == "synthetic_btn" for c in ctrls), ctrls
        assert any(c["widget"] == "setOnClickListener" and c["resource_id_or_tag"] == "synth_kt_id" for c in ctrls), ctrls
        assert any(c["widget"] == "Button" and c["resource_id_or_tag"] == "synth_compose_btn" for c in ctrls), ctrls
        assert any(c["widget"] == "SeekBar" for c in ctrls), ctrls
        assert any(c["widget"] == "EditText" for c in ctrls), ctrls
        assert any(c["screen"] == "Dictation" and c["resource_id_or_tag"] == "dictation_new_record" for c in ctrls), ctrls
        keys = [c["resource_id_or_tag"] for c in ctrls]
        assert all(k for k in keys), f"Empty resource_id_or_tag found: {keys}"
        assert len(keys) == len(set(keys)), f"Duplicate resource_id_or_tag found: {keys}"
        assert all(c["default_status"] == "UNVERIFIED" for c in ctrls)
        assert any(s["name"] == "SynthPanel" and s["stack"] == "hybrid_compose_view" for s in inv["production_screens"])
        drift = inv["structural_drift_non_production"]
        assert any("OrphanRecipeScreen.kt" in d["file"] and d["control_count"] == 1 for d in drift), drift
        assert not any("OrphanRecipeScreen.kt" in c["file"] for c in ctrls)

    real_inv = scan_repository(ROOT)
    real_keys = [c["resource_id_or_tag"] for c in real_inv["production_controls"]]
    assert all(k for k in real_keys), "Real repo inventory has empty resource_id_or_tag"
    assert len(real_keys) == len(set(real_keys)), "Real repo inventory has duplicate resource_id_or_tag"
    assert any("SettingsScreen.kt" in d["file"] for d in real_inv["structural_drift_non_production"]), (
        "self-test: SettingsScreen.kt must be classified under structural_drift_non_production"
    )
    assert not any("SettingsScreen.kt" in c["file"] for c in real_inv["production_controls"]), (
        "self-test: SettingsScreen.kt must not appear in production_controls"
    )
    assert any(c["screen"].startswith("Dictation") for c in real_inv["production_controls"]), (
        "self-test: dictation/* controls must be inventoried"
    )
    assert any(c["screen"] == "Models" for c in real_inv["production_controls"]), (
        "self-test: ModelManagerPanel controls must be inventoried"
    )
    assert any(c["screen"] == "Navigation" for c in real_inv["production_controls"]), (
        "self-test: BottomNavigation controls must be inventoried"
    )
    print(
        f"ui-audit-inventory self-test OK "
        f"(screens={len(real_inv['production_screens'])}, "
        f"controls={len(real_inv['production_controls'])}, "
        f"drift={len(real_inv['structural_drift_non_production'])})"
    )


def main() -> int:
    parser = argparse.ArgumentParser(description="Inventory Hanami production UI screens and controls.")
    parser.add_argument("--out", help="Write inventory JSON to this path")
    parser.add_argument("--markdown", help="Write inventory Markdown report to this path")
    parser.add_argument("--self-test", action="store_true", help="Run synthetic discovery self-test")
    args = parser.parse_args()

    if args.self_test:
        self_test()
        if not args.out and not args.markdown:
            return 0

    inv = scan_repository(ROOT)
    if args.out:
        out_path = Path(args.out)
        out_path.parent.mkdir(parents=True, exist_ok=True)
        out_path.write_text(json.dumps(inv, indent=2) + "\n", encoding="utf-8")
    if args.markdown:
        md_path = Path(args.markdown)
        md_path.parent.mkdir(parents=True, exist_ok=True)
        md_path.write_text(render_markdown(inv), encoding="utf-8")
    if not args.out and not args.markdown:
        print(json.dumps(inv, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
