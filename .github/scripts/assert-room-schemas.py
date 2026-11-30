#!/usr/bin/env python3
"""Dynamically verify Room database schema exports and migration coverage.

Parses `@Database(version = N, exportSchema = true)` from `HistorySchema.kt`
and verifies:
1. Every schema file `1.json`..`N.json` exists under
   `app/schemas/com.notcherry.lfm3pocket.HistoryDatabase/`, is valid JSON,
   declares `database.version == v`, and has a non-empty `identityHash`.
2. No orphaned schema files with version > N exist.
3. Every consecutive migration `MIGRATION_1_2`..`MIGRATION_{N-1}_{N}` is
   defined in `HistorySchema.kt`, registered in `.addMigrations(...)`, and
   validated up to version `N` in `HistorySchemaTest.java`.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import re
import shutil
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
SCHEMA_KT_REL = Path("app/src/main/java/com/notcherry/lfm3pocket/HistorySchema.kt")
SCHEMA_DIR_REL = Path("app/schemas/com.notcherry.lfm3pocket.HistoryDatabase")
SCHEMA_TEST_REL = Path("app/src/androidTest/java/com/notcherry/lfm3pocket/HistorySchemaTest.java")


def verify_room_schemas(repo_root: Path = ROOT) -> tuple[int, list[str]]:
    errors: list[str] = []
    schema_kt = repo_root / SCHEMA_KT_REL
    schema_dir = repo_root / SCHEMA_DIR_REL
    schema_test = repo_root / SCHEMA_TEST_REL

    if not schema_kt.is_file():
        return 0, [f"Missing {SCHEMA_KT_REL}"]
    kt_src = schema_kt.read_text(encoding="utf-8")

    m_db = re.search(r"@Database\s*\(([\s\S]*?)\)\s*abstract\s+class\s+HistoryDatabase\b", kt_src)
    if not m_db:
        return 0, [f"Could not locate @Database annotation on HistoryDatabase in {SCHEMA_KT_REL}"]
    db_body = m_db.group(1)

    m_ver = re.search(r"\bversion\s*=\s*(\d+)", db_body)
    if not m_ver:
        return 0, [f"Could not parse @Database version in {SCHEMA_KT_REL}"]
    version = int(m_ver.group(1))
    if version < 1:
        errors.append(f"Invalid Room database version: {version}")
    if not re.search(r"\bexportSchema\s*=\s*true\b", db_body):
        errors.append("@Database on HistoryDatabase must set exportSchema = true")

    if not schema_dir.is_dir():
        errors.append(f"Missing Room schema export directory: {SCHEMA_DIR_REL}")
        return version, errors

    for v in range(1, version + 1):
        path = schema_dir / f"{v}.json"
        if not path.is_file() or path.stat().st_size == 0:
            errors.append(f"Missing or empty exported Room schema: {SCHEMA_DIR_REL}/{v}.json")
            continue
        try:
            payload = json.loads(path.read_text(encoding="utf-8"))
        except json.JSONDecodeError as exc:
            errors.append(f"Invalid JSON in {SCHEMA_DIR_REL}/{v}.json: {exc}")
            continue
        db_obj = payload.get("database") if isinstance(payload, dict) else None
        if not isinstance(db_obj, dict):
            errors.append(f"{SCHEMA_DIR_REL}/{v}.json missing top-level `database` object")
            continue
        if db_obj.get("version") != v:
            errors.append(
                f"{SCHEMA_DIR_REL}/{v}.json declares database.version={db_obj.get('version')!r}, expected {v}"
            )
        if not str(db_obj.get("identityHash") or "").strip():
            errors.append(f"{SCHEMA_DIR_REL}/{v}.json has empty database.identityHash")

    for existing in sorted(schema_dir.glob("*.json")):
        if existing.stem.isdigit() and int(existing.stem) > version:
            errors.append(
                f"Orphaned schema {SCHEMA_DIR_REL}/{existing.name} exceeds @Database(version = {version})"
            )

    # Verify consecutive migrations are declared and registered in HistoryDatabase.get(...)
    m_add = re.search(r"\.addMigrations\s*\(([\s\S]*?)\)", kt_src)
    registered_block = m_add.group(1) if m_add else ""
    for v in range(1, version):
        mig = f"MIGRATION_{v}_{v + 1}"
        if not re.search(rf"\bval\s+{mig}\s*:", kt_src):
            errors.append(f"Missing `{mig}` declaration in {SCHEMA_KT_REL}")
        if not re.search(rf"\b{mig}\b", registered_block):
            errors.append(f"`{mig}` is not registered in HistoryDatabase.get() `.addMigrations(...)`")

    if not schema_test.is_file():
        errors.append(f"Missing Room migration test: {SCHEMA_TEST_REL}")
    else:
        test_src = schema_test.read_text(encoding="utf-8")
        for v in range(1, version):
            mig = f"MIGRATION_{v}_{v + 1}"
            if mig not in test_src:
                errors.append(f"`{mig}` is not exercised in {SCHEMA_TEST_REL}")
        if not re.search(rf"runMigrationsAndValidate\s*\([^,]+,\s*{version}\s*,", test_src):
            errors.append(
                f"{SCHEMA_TEST_REL} does not call `runMigrationsAndValidate(..., {version}, ...)` for latest version {version}"
            )

    return version, errors


def run_self_test() -> None:
    version, live_errors = verify_room_schemas(ROOT)
    assert version >= 8, f"Expected HistoryDatabase version >= 8, got {version}"
    assert not live_errors, f"Live Room schema check failed: {live_errors}"

    def make_copy(tmp: Path) -> Path:
        for rel in (SCHEMA_KT_REL, SCHEMA_TEST_REL):
            dst = tmp / rel
            dst.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(ROOT / rel, dst)
        shutil.copytree(ROOT / SCHEMA_DIR_REL, tmp / SCHEMA_DIR_REL)
        return tmp

    # 1. Missing newest schema JSON after version bump must fail.
    with tempfile.TemporaryDirectory() as tmpdir:
        tmp = make_copy(Path(tmpdir))
        kt = tmp / SCHEMA_KT_REL
        kt.write_text(kt.read_text(encoding="utf-8").replace(f"version={version}", f"version={version + 1}"), encoding="utf-8")
        _, errs = verify_room_schemas(tmp)
        assert any(f"{version + 1}.json" in e for e in errs), errs

    # 2. Missing migration in addMigrations must fail.
    with tempfile.TemporaryDirectory() as tmpdir:
        tmp = make_copy(Path(tmpdir))
        kt = tmp / SCHEMA_KT_REL
        mig = f"MIGRATION_{version - 1}_{version}"
        kt.write_text(kt.read_text(encoding="utf-8").replace(f",{mig},", ",").replace(f",{mig}", ""), encoding="utf-8")
        _, errs = verify_room_schemas(tmp)
        assert any(mig in e and "addMigrations" in e for e in errs), errs

    # 3. Stale HistorySchemaTest validating older version must fail.
    with tempfile.TemporaryDirectory() as tmpdir:
        tmp = make_copy(Path(tmpdir))
        test = tmp / SCHEMA_TEST_REL
        test.write_text(
            test.read_text(encoding="utf-8").replace(f"runMigrationsAndValidate(DB,{version},", f"runMigrationsAndValidate(DB,{version - 1},"),
            encoding="utf-8",
        )
        _, errs = verify_room_schemas(tmp)
        assert any("runMigrationsAndValidate" in e for e in errs), errs

    # 4. Corrupted schema JSON version mismatch must fail.
    with tempfile.TemporaryDirectory() as tmpdir:
        tmp = make_copy(Path(tmpdir))
        latest = tmp / SCHEMA_DIR_REL / f"{version}.json"
        data = json.loads(latest.read_text(encoding="utf-8"))
        data["database"]["version"] = version - 1
        latest.write_text(json.dumps(data), encoding="utf-8")
        _, errs = verify_room_schemas(tmp)
        assert any("declares database.version=" in e for e in errs), errs

    print(f"assert-room-schemas.py: self-test passed (HistoryDatabase v1..v{version} + 4 negative controls)")


def main() -> int:
    parser = argparse.ArgumentParser(description="Verify Room database schema exports and migration coverage.")
    parser.add_argument("--self-test", action="store_true", help="Run built-in positive and negative self-tests.")
    args = parser.parse_args()

    if args.self_test:
        run_self_test()
        return 0

    version, errors = verify_room_schemas(ROOT)
    if errors:
        print("Room schema check FAILED:", file=sys.stderr)
        for err in errors:
            print(f"  - {err}", file=sys.stderr)
        return 1

    print(f"Room schema check OK: HistoryDatabase v1..v{version} exported, registered, and migration-tested.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
