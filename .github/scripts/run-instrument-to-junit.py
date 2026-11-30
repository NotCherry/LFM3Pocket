#!/usr/bin/env python3
"""Run `adb shell am instrument -w -r` and emit standard JUnit XML.

Allows CI emulator shards to execute prebuilt smoke/test APKs directly via adb
without installing Java, Gradle, NDK, CMake, or Rust on every shard runner.
"""
from __future__ import annotations

import argparse
import os
from pathlib import Path
import shlex
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET


STATUS_START = 1
STATUS_OK = 0
STATUS_IN_PROGRESS = 2
STATUS_ERROR = -1
STATUS_FAILURE = -2
STATUS_IGNORED = -3
STATUS_ASSUMPTION_FAILURE = -4


def parse_instrumentation_stream(lines: list[str]) -> tuple[list[dict], list[str]]:
    """Parse raw `am instrument -w -r` output into testcase dicts and fatal errors."""
    cases: list[dict] = []
    fatal_errors: list[str] = []

    current_fields: dict[str, str] = {}
    last_key: str | None = None
    in_result_block = False
    result_fields: dict[str, str] = {}
    start_times: dict[tuple[str, str], float] = {}

    def flush_status(code: int) -> None:
        nonlocal current_fields, last_key
        cls = current_fields.get("class", "").strip()
        test = current_fields.get("test", "").strip()
        stack = current_fields.get("stack", "")
        key = (cls, test)
        if code == STATUS_START:
            if cls and test:
                start_times[key] = time.monotonic()
        elif code in (STATUS_OK, STATUS_ERROR, STATUS_FAILURE, STATUS_IGNORED, STATUS_ASSUMPTION_FAILURE):
            if cls and test:
                elapsed = max(0.0, time.monotonic() - start_times.pop(key, time.monotonic()))
                outcome = "pass"
                if code == STATUS_ERROR:
                    outcome = "error"
                elif code == STATUS_FAILURE:
                    outcome = "failure"
                elif code in (STATUS_IGNORED, STATUS_ASSUMPTION_FAILURE):
                    outcome = "skipped"
                cases.append({
                    "classname": cls,
                    "name": test,
                    "time": elapsed,
                    "outcome": outcome,
                    "stack": stack.strip(),
                })
        current_fields = {}
        last_key = None

    for raw in lines:
        line = raw.rstrip("\r\n")
        if line.startswith("INSTRUMENTATION_STATUS_CODE:"):
            in_result_block = False
            raw_code = line.split(":", 1)[1].strip()
            try:
                code = int(raw_code)
            except ValueError:
                code = STATUS_ERROR
            flush_status(code)
            continue
        if line.startswith("INSTRUMENTATION_STATUS:"):
            in_result_block = False
            rest = line.split(":", 1)[1].lstrip()
            if "=" in rest:
                k, v = rest.split("=", 1)
                current_fields[k.strip()] = v
                last_key = k.strip()
            elif last_key is not None:
                current_fields[last_key] = current_fields.get(last_key, "") + "\n" + rest
            continue
        if line.startswith("INSTRUMENTATION_RESULT:"):
            in_result_block = True
            rest = line.split(":", 1)[1].lstrip()
            if "=" in rest:
                k, v = rest.split("=", 1)
                result_fields[k.strip()] = v
                last_key = k.strip()
            elif last_key is not None:
                result_fields[last_key] = result_fields.get(last_key, "") + "\n" + rest
            continue
        if line.startswith("INSTRUMENTATION_CODE:"):
            raw_code = line.split(":", 1)[1].strip()
            try:
                final_code = int(raw_code)
            except ValueError:
                final_code = 0
            short_msg = result_fields.get("shortMsg", "").strip()
            long_msg = result_fields.get("longMsg", "").strip()
            if short_msg or long_msg:
                fatal_errors.append(f"{short_msg}: {long_msg}".strip(": "))
            elif final_code == 0 and not cases:
                fatal_errors.append("Instrumentation exited with INSTRUMENTATION_CODE: 0 and no executed tests")
            in_result_block = False
            last_key = None
            continue
        if line.startswith("INSTRUMENTATION_FAILED:"):
            fatal_errors.append(line)
            continue

        # Multi-line stack traces continue without an INSTRUMENTATION_STATUS: prefix.
        if last_key is not None:
            if in_result_block:
                result_fields[last_key] = result_fields.get(last_key, "") + "\n" + line
            else:
                current_fields[last_key] = current_fields.get(last_key, "") + "\n" + line

    # Detect tests that started but never finished (e.g., process crash / native SIGSEGV).
    for (cls, test) in list(start_times.keys()):
        msg = "; ".join(fatal_errors) if fatal_errors else "Test started but instrumentation process terminated before completion"
        cases.append({
            "classname": cls,
            "name": test,
            "time": 0.0,
            "outcome": "error",
            "stack": msg,
        })

    if fatal_errors and not any(c["outcome"] in ("failure", "error") for c in cases):
        cases.append({
            "classname": "com.notcherry.lfm3pocket.InstrumentationProcess",
            "name": "instrumentationCrash",
            "time": 0.0,
            "outcome": "error",
            "stack": "\n".join(fatal_errors),
        })

    return cases, fatal_errors


def write_junit_xml(cases: list[dict], out_path: Path, suite_name: str) -> None:
    out_path.parent.mkdir(parents=True, exist_ok=True)
    failures = sum(1 for c in cases if c["outcome"] == "failure")
    errors = sum(1 for c in cases if c["outcome"] == "error")
    skipped = sum(1 for c in cases if c["outcome"] == "skipped")
    total_time = sum(float(c.get("time", 0.0)) for c in cases)

    suite = ET.Element(
        "testsuite",
        name=suite_name,
        tests=str(len(cases)),
        failures=str(failures),
        errors=str(errors),
        skipped=str(skipped),
        time=f"{total_time:.3f}",
    )
    for case in cases:
        tc = ET.SubElement(
            suite,
            "testcase",
            classname=case["classname"],
            name=case["name"],
            time=f"{float(case.get('time', 0.0)):.3f}",
        )
        outcome = case["outcome"]
        stack = case.get("stack", "")
        first_line = stack.splitlines()[0] if stack else outcome
        if outcome == "failure":
            el = ET.SubElement(tc, "failure", message=first_line)
            el.text = stack
        elif outcome == "error":
            el = ET.SubElement(tc, "error", message=first_line)
            el.text = stack
        elif outcome == "skipped":
            el = ET.SubElement(tc, "skipped", message=first_line)
            if stack:
                el.text = stack

    ET.ElementTree(suite).write(out_path, encoding="utf-8", xml_declaration=True)


def run_self_test() -> None:
    sample = [
        "INSTRUMENTATION_STATUS: class=com.notcherry.lfm3pocket.AlphaTest",
        "INSTRUMENTATION_STATUS: test=passesCleanly",
        "INSTRUMENTATION_STATUS_CODE: 1",
        "INSTRUMENTATION_STATUS: class=com.notcherry.lfm3pocket.AlphaTest",
        "INSTRUMENTATION_STATUS: test=passesCleanly",
        "INSTRUMENTATION_STATUS_CODE: 0",
        "INSTRUMENTATION_STATUS: class=com.notcherry.lfm3pocket.BetaTest",
        "INSTRUMENTATION_STATUS: test=failsWithStack",
        "INSTRUMENTATION_STATUS_CODE: 1",
        "INSTRUMENTATION_STATUS: class=com.notcherry.lfm3pocket.BetaTest",
        "INSTRUMENTATION_STATUS: test=failsWithStack",
        "INSTRUMENTATION_STATUS: stack=java.lang.AssertionError: boom",
        "\tat com.notcherry.lfm3pocket.BetaTest.failsWithStack(BetaTest.java:42)",
        "INSTRUMENTATION_STATUS_CODE: -2",
        "INSTRUMENTATION_STATUS: class=com.notcherry.lfm3pocket.GammaTest",
        "INSTRUMENTATION_STATUS: test=wasIgnored",
        "INSTRUMENTATION_STATUS_CODE: -3",
        "INSTRUMENTATION_CODE: -1",
    ]
    cases, fatal = parse_instrumentation_stream(sample)
    assert not fatal, fatal
    assert len(cases) == 3, cases
    assert cases[0]["outcome"] == "pass"
    assert cases[1]["outcome"] == "failure" and "BetaTest.java:42" in cases[1]["stack"]
    assert cases[2]["outcome"] == "skipped"

    with tempfile.TemporaryDirectory() as tmp:
        out = Path(tmp) / "TEST-sample.xml"
        write_junit_xml(cases, out, "sample")
        root = ET.parse(out).getroot()
        assert root.attrib["tests"] == "3"
        assert root.attrib["failures"] == "1"
        assert root.attrib["skipped"] == "1"

    crashed = [
        "INSTRUMENTATION_STATUS: class=com.notcherry.lfm3pocket.NativeTest",
        "INSTRUMENTATION_STATUS: test=sigsegv",
        "INSTRUMENTATION_STATUS_CODE: 1",
        "INSTRUMENTATION_RESULT: shortMsg=Process crashed.",
        "INSTRUMENTATION_CODE: 0",
    ]
    crash_cases, crash_fatal = parse_instrumentation_stream(crashed)
    assert crash_fatal and crash_cases[0]["outcome"] == "error"

    print("run-instrument-to-junit self-test: OK")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--self-test", action="store_true", help="Run built-in unit tests.")
    parser.add_argument("--runner", default="", help="Instrumentation runner component.")
    parser.add_argument("--classes", default="", help="Comma-separated fully-qualified test class names.")
    parser.add_argument("--xml-out", default="", help="Destination path for JUnit XML output.")
    parser.add_argument("--raw-out", default="", help="Optional path to save raw instrumentation stream.")
    parser.add_argument("--suite-name", default="androidTest", help="JUnit testsuite name.")
    parser.add_argument("--timeout-seconds", type=int, default=1800, help="Hard timeout in seconds.")
    args = parser.parse_args()

    if args.self_test:
        run_self_test()
        return 0

    if not args.runner or not args.classes or not args.xml_out:
        parser.error("--runner, --classes, and --xml-out are required")

    cmd = ["adb"]
    serial = os.environ.get("ANDROID_SERIAL", "").strip()
    if serial:
        cmd.extend(["-s", serial])
    cmd.extend([
        "shell",
        "am",
        "instrument",
        "-w",
        "-r",
        "-e",
        "class",
        args.classes,
        args.runner,
    ])
    print("Running:", " ".join(shlex.quote(part) for part in cmd), flush=True)

    raw_lines: list[str] = []
    cur_cls = ""
    cur_test = ""
    proc = subprocess.Popen(
        cmd,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        encoding="utf-8",
        errors="replace",
        bufsize=1,
    )
    deadline = time.monotonic() + args.timeout_seconds
    timed_out = False
    assert proc.stdout is not None
    try:
        for line in proc.stdout:
            raw_lines.append(line)
            stripped = line.strip()
            if stripped.startswith("INSTRUMENTATION_STATUS: class="):
                cur_cls = stripped.split("=", 1)[1].strip().rsplit(".", 1)[-1]
            elif stripped.startswith("INSTRUMENTATION_STATUS: test="):
                cur_test = stripped.split("=", 1)[1].strip()
            elif stripped.startswith("INSTRUMENTATION_STATUS_CODE:"):
                code = stripped.split(":", 1)[1].strip()
                if code == "0":
                    print(f"  PASS  {cur_cls} > {cur_test}", flush=True)
                elif code in ("-1", "-2"):
                    print(f"  FAIL  {cur_cls} > {cur_test}", flush=True)
                elif code in ("-3", "-4"):
                    print(f"  SKIP  {cur_cls} > {cur_test}", flush=True)
            elif stripped.startswith(("INSTRUMENTATION_RESULT:", "INSTRUMENTATION_FAILED:")):
                print(f"  {stripped}", flush=True)
            if time.monotonic() > deadline:
                timed_out = True
                proc.kill()
                break
        proc.wait(timeout=30)
    except subprocess.TimeoutExpired:
        timed_out = True
        proc.kill()
        proc.wait()

    if args.raw_out:
        raw_path = Path(args.raw_out)
        raw_path.parent.mkdir(parents=True, exist_ok=True)
        raw_path.write_text("".join(raw_lines), encoding="utf-8")

    cases, fatal = parse_instrumentation_stream(raw_lines)
    if timed_out:
        fatal.append(f"Instrumentation timed out after {args.timeout_seconds}s")
        cases.append({
            "classname": "com.notcherry.lfm3pocket.InstrumentationTimeout",
            "name": "suiteTimeout",
            "time": float(args.timeout_seconds),
            "outcome": "error",
            "stack": f"Instrumentation exceeded {args.timeout_seconds}s ceiling",
        })

    write_junit_xml(cases, Path(args.xml_out), args.suite_name)

    passed = sum(1 for c in cases if c["outcome"] == "pass")
    failed = sum(1 for c in cases if c["outcome"] in ("failure", "error"))
    skipped = sum(1 for c in cases if c["outcome"] == "skipped")
    print(
        f"Instrumentation summary ({args.suite_name}): "
        f"total={len(cases)} passed={passed} failed={failed} skipped={skipped}",
        flush=True,
    )
    if failed > 0 or skipped > 0 or not cases or fatal or proc.returncode != 0:
        for c in cases:
            if c["outcome"] in ("failure", "error"):
                print(f"\n--- FAILED: {c['classname']} > {c['name']} ---\n{c['stack']}\n", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
