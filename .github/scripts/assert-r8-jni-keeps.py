#!/usr/bin/env python3
"""Verify JNI, Room, and WorkManager reflection targets survive R8 minification.

Two verification layers:
1. `--check-rules` (fast static check in unit / verify-fast):
   Parses native JNI exports & reflection calls (`GetMethodID`, `GetStaticMethodID`,
   `GetFieldID`, `GetStaticFieldID`, `FindClass`) in C++ and Rust, plus Room
   `@Database`/`@Dao`/`@Entity` classes and WorkManager `Worker` subclasses in
   Java/Kotlin, and verifies explicit `-keep` coverage in `app/proguard-rules.pro`.
2. `--dex-dir <dir>` or `--apk <apk>` (bytecode release-parity check after R8):
   Runs `dexdump` on the R8-minified `classes*.dex` and asserts every JNI bridge,
   exact JNI callback method + JVM descriptor (e.g. `onProgress:(Ljava/lang/String;II)V`),
   WorkManager worker constructor, and Room `HistoryDatabase_Impl` actually survived
   minification un-obfuscated and un-stripped.
"""
from __future__ import annotations

import argparse
from dataclasses import dataclass, field
import glob
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[2]
PKG_PREFIX = "com.notcherry.lfm3pocket."
PKG_SLASH_PREFIX = "com/notcherry/lfm3pocket/"

RE_JAVA_EXPORT = re.compile(
    r"\bJava_com_notcherry_lfm3pocket_([A-Za-z0-9_]+?)_([A-Za-z0-9]+)\s*\("
)
RE_JNI_MEMBER = re.compile(
    r'\b(GetMethodID|GetStaticMethodID|GetFieldID|GetStaticFieldID)\s*\(\s*[^,]+,\s*"([^"]+)"\s*,\s*"([^"]+)"\s*\)'
)
RE_FIND_CLASS = re.compile(
    r'\b(?:FindClass|find_class)\s*\(\s*"(com/notcherry/lfm3pocket/[^"]+)"\s*\)'
)
RE_JAVA_NATIVE_CLASS = re.compile(r"\bnative\s+[A-Za-z0-9_<>\[\].]+\s+([A-Za-z0-9_]+)\s*\(")
RE_WORKER_JAVA = re.compile(
    r"\bclass\s+([A-Za-z0-9_]+)\s+extends\s+(?:androidx\.work\.)?(?:Worker|CoroutineWorker|ListenableWorker)\b"
)
RE_WORKER_KT = re.compile(
    r"\bclass\s+([A-Za-z0-9_]+)\b[^{]*:\s*(?:androidx\.work\.)?(?:Worker|CoroutineWorker|ListenableWorker)\b"
)
RE_ROOM_DB = re.compile(r"@Database\b[\s\S]*?\bclass\s+([A-Za-z0-9_]+)\b")
RE_ROOM_DAO = re.compile(r"@Dao\b[\s\S]{0,120}?\binterface\s+([A-Za-z0-9_]+)\b")
RE_ROOM_ENTITY = re.compile(r"@Entity\b[\s\S]{0,180}?\bclass\s+([A-Za-z0-9_]+)\b")


@dataclass
class Requirements:
    jni_bridges: dict[str, set[str]] = field(default_factory=dict)
    jni_callbacks: list[tuple[str, str, str, str]] = field(default_factory=list)  # (kind, name, desc, src)
    jni_find_classes: set[str] = field(default_factory=set)
    workers: set[str] = field(default_factory=set)
    room_classes: set[str] = field(default_factory=set)


def _iter_source_files(base: Path, suffixes: tuple[str, ...]) -> list[Path]:
    if not base.is_dir():
        return []
    out: list[Path] = []
    for path in sorted(base.rglob("*")):
        if path.is_file() and path.suffix in suffixes:
            out.append(path)
    return out


def _strip_comments(text: str) -> str:
    # Strip /* ... */ block comments and // ... line comments (preserving string literals on code lines).
    text = re.sub(r"/\*[\s\S]*?\*/", "", text)
    return re.sub(r"(?m)(^|[^:])//[^\n]*$", r"\1", text)


def discover_requirements(repo_root: Path = ROOT) -> Requirements:
    req = Requirements()
    cpp_dir = repo_root / "app" / "src" / "main" / "cpp"
    rust_dir = repo_root / "app" / "src" / "main" / "rust"
    java_dir = repo_root / "app" / "src" / "main" / "java" / "com" / "notcherry" / "lfm3pocket"

    native_sources = (
        _iter_source_files(cpp_dir, (".cpp", ".cc", ".c", ".h", ".hpp"))
        + _iter_source_files(rust_dir, (".rs",))
    )
    for src_path in native_sources:
        # Ignore build output under rust target/
        if "target" in src_path.parts:
            continue
        text = _strip_comments(src_path.read_text(encoding="utf-8", errors="replace"))
        rel = str(src_path.relative_to(repo_root))
        for m in RE_JAVA_EXPORT.finditer(text):
            cls_raw = m.group(1)
            cls_name = cls_raw.replace("_1", "_")
            fqcn = PKG_PREFIX + cls_name
            req.jni_bridges.setdefault(fqcn, set())
        for m in RE_JNI_MEMBER.finditer(text):
            api, name, desc = m.group(1), m.group(2), m.group(3)
            kind = "field" if "Field" in api else "method"
            req.jni_callbacks.append((kind, name, desc, rel))
        for m in RE_FIND_CLASS.finditer(text):
            req.jni_find_classes.add(m.group(1).replace("/", "."))

    for src_path in _iter_source_files(java_dir, (".java", ".kt")):
        text = _strip_comments(src_path.read_text(encoding="utf-8", errors="replace"))
        pkg_match = re.search(r"^\s*package\s+([A-Za-z0-9_.]+)", text, re.MULTILINE)
        file_pkg = (pkg_match.group(1) + ".") if pkg_match else PKG_PREFIX
        stem = src_path.stem
        if src_path.suffix == ".java":
            native_methods = RE_JAVA_NATIVE_CLASS.findall(text)
            if native_methods:
                fqcn = file_pkg + stem
                req.jni_bridges.setdefault(fqcn, set()).update(native_methods)
            for m in RE_WORKER_JAVA.finditer(text):
                req.workers.add(file_pkg + m.group(1))
        else:
            for m in RE_WORKER_KT.finditer(text):
                req.workers.add(file_pkg + m.group(1))

        for m in RE_ROOM_DB.finditer(text):
            db_cls = m.group(1)
            req.room_classes.add(file_pkg + db_cls)
            req.room_classes.add(file_pkg + db_cls + "_Impl")
        for m in RE_ROOM_DAO.finditer(text):
            req.room_classes.add(file_pkg + m.group(1))
        for m in RE_ROOM_ENTITY.finditer(text):
            req.room_classes.add(file_pkg + m.group(1))

    return req


def strip_proguard_comments(rules_text: str) -> str:
    return "\n".join(line.split("#", 1)[0] for line in rules_text.splitlines())


def verify_proguard_rules(req: Requirements, rules_path: Path) -> list[str]:
    if not rules_path.is_file():
        return [f"Missing ProGuard rules file: {rules_path}"]
    rules = strip_proguard_comments(rules_path.read_text(encoding="utf-8", errors="replace"))
    errors: list[str] = []

    for fqcn in sorted(req.jni_bridges):
        if not re.search(rf"-keep[a-z]*\s+[^\n]*\b{re.escape(fqcn)}\b", rules):
            errors.append(f"JNI bridge class `{fqcn}` has no `-keep` rule in {rules_path.name}")

    seen_callbacks: set[tuple[str, str]] = set()
    for kind, name, desc, src in req.jni_callbacks:
        if (kind, name) in seen_callbacks:
            continue
        seen_callbacks.add((kind, name))
        if not re.search(rf"\b{re.escape(name)}\b", rules):
            errors.append(
                f"JNI {kind} callback `{name}` (`{desc}` in {src}) is not explicitly kept in {rules_path.name}"
            )

    for fqcn in sorted(req.jni_find_classes):
        if not re.search(rf"-keep[a-z]*\s+[^\n]*\b{re.escape(fqcn)}\b", rules):
            errors.append(f"JNI FindClass target `{fqcn}` has no `-keep` rule in {rules_path.name}")

    for fqcn in sorted(req.workers):
        if not re.search(rf"-keep[a-z]*\s+[^\n]*\b{re.escape(fqcn)}\b", rules):
            errors.append(f"WorkManager worker `{fqcn}` has no `-keep` rule in {rules_path.name}")

    for fqcn in sorted(req.room_classes):
        if not re.search(rf"-keep[a-z]*\s+[^\n]*\b{re.escape(fqcn)}\b", rules):
            errors.append(f"Room class `{fqcn}` has no `-keep` rule in {rules_path.name}")

    return errors


def find_dexdump(explicit: str = "") -> str | None:
    if explicit and os.path.isfile(explicit):
        return explicit
    from_path = shutil.which("dexdump")
    if from_path:
        return from_path
    candidates: list[str] = []
    for env_var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        sdk = os.environ.get(env_var, "").strip()
        if sdk:
            candidates.extend(glob.glob(os.path.join(sdk, "build-tools", "*", "dexdump")))
    candidates.extend(glob.glob("/opt/android-sdk/build-tools/*/dexdump"))
    candidates = [c for c in candidates if os.path.isfile(c)]
    return sorted(candidates)[-1] if candidates else None


@dataclass
class DexIndex:
    classes: set[str] = field(default_factory=set)
    methods_by_class: dict[str, set[tuple[str, str]]] = field(default_factory=dict)
    fields_by_class: dict[str, set[tuple[str, str]]] = field(default_factory=dict)


def parse_dexdump_text(text: str) -> DexIndex:
    index = DexIndex()
    current_class: str | None = None
    section: str | None = None
    pending_name: str | None = None

    for raw in text.splitlines():
        line = raw.strip()
        if line.startswith("Class descriptor"):
            m = re.search(r"'L([^;]+);'", line)
            if m:
                current_class = m.group(1).replace("/", ".")
                index.classes.add(current_class)
                index.methods_by_class.setdefault(current_class, set())
                index.fields_by_class.setdefault(current_class, set())
            section = None
            pending_name = None
        elif line in ("Static fields     -", "Instance fields   -"):
            section = "field"
            pending_name = None
        elif line in ("Direct methods    -", "Virtual methods   -"):
            section = "method"
            pending_name = None
        elif line.startswith("name") and "'" in line:
            m = re.search(r"'([^']+)'", line)
            pending_name = m.group(1) if m else None
        elif line.startswith("type") and "'" in line and current_class and pending_name:
            m = re.search(r"'([^']+)'", line)
            if m:
                desc = m.group(1)
                if section == "method":
                    index.methods_by_class[current_class].add((pending_name, desc))
                elif section == "field":
                    index.fields_by_class[current_class].add((pending_name, desc))
            pending_name = None
    return index


def verify_dex_index(req: Requirements, index: DexIndex) -> list[str]:
    errors: list[str] = []

    for fqcn, methods in sorted(req.jni_bridges.items()):
        if fqcn not in index.classes:
            errors.append(f"Minified DEX missing JNI bridge class `{fqcn}`")
            continue
        present_names = {name for name, _ in index.methods_by_class.get(fqcn, set())}
        for method in sorted(methods):
            if method not in present_names:
                errors.append(f"Minified DEX missing JNI native method `{fqcn}.{method}`")

    app_methods: set[tuple[str, str]] = set()
    app_fields: set[tuple[str, str]] = set()
    for cls, members in index.methods_by_class.items():
        if cls.startswith(PKG_PREFIX):
            app_methods.update(members)
    for cls, members in index.fields_by_class.items():
        if cls.startswith(PKG_PREFIX):
            app_fields.update(members)

    for kind, name, desc, src in req.jni_callbacks:
        if kind == "method":
            if (name, desc) not in app_methods:
                errors.append(
                    f"Minified DEX missing JNI callback method `{name}:{desc}` (referenced by {src})"
                )
        else:
            if (name, desc) not in app_fields:
                errors.append(
                    f"Minified DEX missing JNI field `{name}:{desc}` (referenced by {src})"
                )

    for fqcn in sorted(req.jni_find_classes):
        if fqcn not in index.classes:
            errors.append(f"Minified DEX missing JNI FindClass target `{fqcn}`")

    worker_ctor = ("<init>", "(Landroid/content/Context;Landroidx/work/WorkerParameters;)V")
    for fqcn in sorted(req.workers):
        if fqcn not in index.classes:
            errors.append(f"Minified DEX missing WorkManager worker `{fqcn}`")
        elif worker_ctor not in index.methods_by_class.get(fqcn, set()):
            errors.append(
                f"Minified DEX missing WorkManager reflective constructor `{fqcn}.<init>(Context, WorkerParameters)`"
            )

    for fqcn in sorted(req.room_classes):
        if fqcn not in index.classes:
            errors.append(f"Minified DEX missing Room class `{fqcn}`")

    return errors


def inspect_dex_files(dex_paths: list[Path], dexdump_bin: str) -> DexIndex:
    if not dex_paths:
        raise RuntimeError("No classes*.dex files found to inspect")
    merged = DexIndex()
    for dex in sorted(dex_paths):
        proc = subprocess.run(
            [dexdump_bin, "-f", str(dex)],
            capture_output=True,
            text=True,
            check=False,
        )
        if proc.returncode != 0:
            raise RuntimeError(f"dexdump failed on {dex}: {proc.stderr.strip()}")
        # `-f` prints only header; run full class dump without disassembly (`-d` omitted).
        proc = subprocess.run(
            [dexdump_bin, str(dex)],
            capture_output=True,
            text=True,
            check=False,
        )
        if proc.returncode != 0:
            raise RuntimeError(f"dexdump failed on {dex}: {proc.stderr.strip()}")
        part = parse_dexdump_text(proc.stdout)
        merged.classes.update(part.classes)
        for cls, members in part.methods_by_class.items():
            merged.methods_by_class.setdefault(cls, set()).update(members)
        for cls, members in part.fields_by_class.items():
            merged.fields_by_class.setdefault(cls, set()).update(members)
    return merged


def run_self_test() -> None:
    req = discover_requirements(ROOT)
    assert "com.notcherry.lfm3pocket.NativeBridge" in req.jni_bridges, req.jni_bridges
    assert "loadModel" in req.jni_bridges["com.notcherry.lfm3pocket.NativeBridge"]
    assert "com.notcherry.lfm3pocket.CactusWhistleBridge" in req.jni_bridges, req.jni_bridges
    assert "nativeProbe" in req.jni_bridges["com.notcherry.lfm3pocket.CactusWhistleBridge"]
    assert "guard" not in req.jni_bridges["com.notcherry.lfm3pocket.CactusWhistleBridge"]
    assert "com.notcherry.lfm3pocket.CactusMirageBridge" in req.jni_bridges, req.jni_bridges
    assert "nativeDescribe" in req.jni_bridges["com.notcherry.lfm3pocket.CactusMirageBridge"]
    assert "com.notcherry.lfm3pocket.TinyVocaPhonemizerBridge" in req.jni_bridges, req.jni_bridges
    assert "nativePhonemize" in req.jni_bridges["com.notcherry.lfm3pocket.TinyVocaPhonemizerBridge"]
    cb_pairs = {(name, desc) for _, name, desc, _ in req.jni_callbacks}
    assert ("onToken", "(Ljava/lang/String;)V") in cb_pairs, cb_pairs
    assert ("onProgress", "(Ljava/lang/String;II)V") in cb_pairs, cb_pairs
    assert ("onAudioFormat", "(III)V") in cb_pairs, cb_pairs
    assert ("onAudioPcm", "([B)V") in cb_pairs, cb_pairs
    assert ("onAudioComplete", "()V") in cb_pairs, cb_pairs
    assert "com.notcherry.lfm3pocket.ReminderWorker" in req.workers, req.workers
    assert "com.notcherry.lfm3pocket.ModelDownloadWorker" in req.workers, req.workers
    assert "com.notcherry.lfm3pocket.HistoryDatabase_Impl" in req.room_classes, req.room_classes

    # 1. Live repo proguard rules pass.
    live_errors = verify_proguard_rules(req, ROOT / "app" / "proguard-rules.pro")
    assert not live_errors, f"Live proguard-rules.pro failed: {live_errors}"

    # 2. Negative control: dropping `onProgress` (PR #344 regression) must fail.
    with tempfile.TemporaryDirectory() as tmpdir:
        tmp = Path(tmpdir)
        rules_text = (ROOT / "app" / "proguard-rules.pro").read_text(encoding="utf-8")
        missing_progress = tmp / "no-progress.pro"
        missing_progress.write_text(rules_text.replace("onProgress", "onRemoved"), encoding="utf-8")
        errs = verify_proguard_rules(req, missing_progress)
        assert any("onProgress" in e for e in errs), f"Expected onProgress failure, got: {errs}"

        missing_worker = tmp / "no-worker.pro"
        missing_worker.write_text(rules_text.replace("ReminderWorker", "RemovedWorker"), encoding="utf-8")
        errs = verify_proguard_rules(req, missing_worker)
        assert any("ReminderWorker" in e for e in errs), f"Expected ReminderWorker failure, got: {errs}"

        # 3. Synthetic dexdump parser positive + negative controls.
        lines: list[str] = []
        for fqcn, methods in sorted(req.jni_bridges.items()):
            desc = "L" + fqcn.replace(".", "/") + ";"
            lines.append(f"  Class descriptor  : '{desc}'")
            lines.append("  Direct methods    -")
            for m in sorted(methods):
                lines.append(f"      name          : '{m}'")
                lines.append("      type          : '()V'")
        lines.append("  Class descriptor  : 'Lcom/notcherry/lfm3pocket/NativeBridge$TokenSink;'")
        lines.append("  Virtual methods   -")
        for _, name, mdesc, _ in req.jni_callbacks:
            lines.append(f"      name          : '{name}'")
            lines.append(f"      type          : '{mdesc}'")
        for fqcn in sorted(req.workers):
            desc = "L" + fqcn.replace(".", "/") + ";"
            lines.append(f"  Class descriptor  : '{desc}'")
            lines.append("  Direct methods    -")
            lines.append("      name          : '<init>'")
            lines.append("      type          : '(Landroid/content/Context;Landroidx/work/WorkerParameters;)V'")
        for fqcn in sorted(req.room_classes):
            desc = "L" + fqcn.replace(".", "/") + ";"
            lines.append(f"  Class descriptor  : '{desc}'")
        good_dump = "\n".join(lines)
        good_idx = parse_dexdump_text(good_dump)
        dex_errs = verify_dex_index(req, good_idx)
        assert not dex_errs, f"Synthetic good dexdump failed: {dex_errs}"

        bad_dump = good_dump.replace("'onProgress'", "'a'")
        bad_idx = parse_dexdump_text(bad_dump)
        bad_errs = verify_dex_index(req, bad_idx)
        assert any("onProgress" in e for e in bad_errs), f"Expected obfuscated onProgress failure, got: {bad_errs}"

    print(
        f"assert-r8-jni-keeps.py: self-test passed "
        f"({len(req.jni_bridges)} JNI bridges, {len(cb_pairs)} JNI callbacks, "
        f"{len(req.workers)} workers, {len(req.room_classes)} Room classes)"
    )


def main() -> int:
    parser = argparse.ArgumentParser(description="Verify JNI/Room/WorkManager R8 keeps and minified DEX.")
    parser.add_argument("--self-test", action="store_true", help="Run positive and negative self-tests.")
    parser.add_argument("--check-rules", action="store_true", help="Verify app/proguard-rules.pro covers discovered targets.")
    parser.add_argument("--dex-dir", default="", help="Directory containing R8-minified classes*.dex files.")
    parser.add_argument("--apk", default="", help="R8-minified release APK to inspect via dexdump.")
    parser.add_argument("--dexdump", default="", help="Optional explicit path to Android build-tools dexdump.")
    args = parser.parse_args()

    if args.self_test:
        run_self_test()
        if not args.check_rules and not args.dex_dir and not args.apk:
            return 0

    req = discover_requirements(ROOT)
    errors: list[str] = []

    if args.check_rules or (not args.dex_dir and not args.apk):
        errors.extend(verify_proguard_rules(req, ROOT / "app" / "proguard-rules.pro"))

    if args.dex_dir or args.apk:
        dexdump_bin = find_dexdump(args.dexdump)
        if not dexdump_bin:
            print("ERROR: Could not locate Android SDK `dexdump` binary.", file=sys.stderr)
            return 1
        if args.dex_dir:
            dex_paths = sorted(Path(args.dex_dir).rglob("classes*.dex"))
            idx = inspect_dex_files(dex_paths, dexdump_bin)
            errors.extend(verify_dex_index(req, idx))
        if args.apk:
            with tempfile.TemporaryDirectory() as tmpdir:
                tmp = Path(tmpdir)
                with zipfile.ZipFile(args.apk, "r") as zf:
                    dex_names = [n for n in zf.namelist() if re.fullmatch(r"classes\d*\.dex", n)]
                    dex_paths = []
                    for name in sorted(dex_names):
                        out = tmp / name
                        out.write_bytes(zf.read(name))
                        dex_paths.append(out)
                idx = inspect_dex_files(dex_paths, dexdump_bin)
                errors.extend(verify_dex_index(req, idx))

    if errors:
        print("R8/JNI keep verification FAILED:", file=sys.stderr)
        for err in errors:
            print(f"  - {err}", file=sys.stderr)
        return 1

    cb_count = len({(n, d) for _, n, d, _ in req.jni_callbacks})
    print(
        f"R8/JNI keep verification OK: {len(req.jni_bridges)} JNI bridges, "
        f"{cb_count} JNI callbacks, {len(req.workers)} WorkManager workers, "
        f"{len(req.room_classes)} Room classes verified."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
