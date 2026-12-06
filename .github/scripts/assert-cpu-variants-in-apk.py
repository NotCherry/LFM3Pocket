#!/usr/bin/env python3
"""Verify arm64-v8a phone APK packages the curated ggml-cpu dynamic variants (ADR 0048).

Enforces:
1. Required shared core libraries and curated CPU variants are present and non-empty:
   - liblfm3pocket.so, libllama.so, libmtmd.so, libggml.so, libggml-base.so
   - libggml-cpu-android_armv8.0_1.so (baseline NEON fallback for legacy ARMv8.0 devices)
   - libggml-cpu-android_armv8.2_2.so (fp16 + dotprod for RMX2170 / SD 845-865)
   - libggml-cpu-android_armv8.6_1.so (fp16 + dotprod + i8mm for POCO X8 Pro Max / SD 8xx / Dimensity)
2. Regressive / excluded CPU variants are ABSENT:
   - libggml-cpu-android_armv9.0_1.so (SVE2 prefill regression, ggml-org/llama.cpp#29884)
   - libggml-cpu-android_armv9.2_1.so, libggml-cpu-android_armv9.2_2.so (zero native ggml-cpu SME kernels outside KleidiAI; compile +sve — hypothesized 128-bit SVE overhead)
   - libggml-cpu-android_armv8.2_1.so (redundant dotprod-only)
3. No versioned shared-library filenames (*.so.*) leak into lib/arm64-v8a/, and (when readelf
   is available) liblfm3pocket.so has no versioned DT_NEEDED entries (e.g. libllama.so.0).
"""
from __future__ import annotations

import argparse
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

ABI_PREFIX = "lib/arm64-v8a/"

CORE_REQUIRED_LIBS = (
    "liblfm3pocket.so",
    "libllama.so",
    "libmtmd.so",
    "libggml.so",
    "libggml-base.so",
)

ALL_CURATED_VARIANTS = (
    "android_armv8.0_1",
    "android_armv8.2_2",
    "android_armv8.6_1",
)

REQUIRED_LIBS = CORE_REQUIRED_LIBS + tuple(
    f"libggml-cpu-{v}.so" for v in ALL_CURATED_VARIANTS
)

FORBIDDEN_LIBS = (
    "libggml-cpu-android_armv8.2_1.so",
    "libggml-cpu-android_armv9.0_1.so",
    "libggml-cpu-android_armv9.2_1.so",
    "libggml-cpu-android_armv9.2_2.so",
)

VERSIONED_SO_RE = re.compile(r"\.so\.[0-9]")


def parse_versioned_dt_needed(readelf_output: str) -> list[str]:
    bad: list[str] = []
    for line in readelf_output.splitlines():
        if "(NEEDED)" not in line:
            continue
        match = re.search(r"Shared library:\s*\[([^\]]+)\]", line)
        if not match:
            continue
        soname = match.group(1)
        if VERSIONED_SO_RE.search(soname):
            bad.append(soname)
    return bad


KLEIDIAI_REQUIRED_VARIANTS = (
    "libggml-cpu-android_armv8.2_2.so",
    "libggml-cpu-android_armv8.6_1.so",
)
KLEIDIAI_MARKER = b"CPU_KLEIDIAI"
VULKAN_BACKEND_LIB = "libggml-vulkan.so"
OPENCL_BACKEND_LIB = "libggml-opencl.so"
# Kept in sync with app/src/main/cpp/backend_loader.h (ADR 0053): these strings are only
# compiled into liblfm3pocket.so when HANAMI_ENABLE_VULKAN_OFFLOAD / HANAMI_ENABLE_OPENCL_OFFLOAD
# are active, so checking them catches stale CMakeCache leaks in CPU-only builds.
VULKAN_COMPILED_MARKER = b"Vulkan opt-in backend:"
OPENCL_COMPILED_MARKER = b"Adreno OpenCL opt-in backend:"
FORBIDDEN_VENDOR_STUB_LIBS = (
    "libOpenCL.so",
)
FORBIDDEN_EAGER_DT_NEEDED = (
    "libvulkan.so",
    VULKAN_BACKEND_LIB,
    "libOpenCL.so",
    OPENCL_BACKEND_LIB,
)


def parse_forbidden_eager_dt_needed(readelf_output: str) -> list[str]:
    bad: list[str] = []
    for line in readelf_output.splitlines():
        if "(NEEDED)" not in line:
            continue
        match = re.search(r"Shared library:\s*\[([^\]]+)\]", line)
        if not match:
            continue
        soname = match.group(1)
        if soname in FORBIDDEN_EAGER_DT_NEEDED:
            bad.append(soname)
    return bad


def parse_opencl_symbol_versions(readelf_v_output: str) -> list[str]:
    """Return any versioned ELF symbol requirements (e.g. OPENCL_1.0) bound to libOpenCL.so."""
    bad: list[str] = []
    in_verneed = False
    in_opencl_file = False
    for line in readelf_v_output.splitlines():
        stripped = line.strip()
        if "Version needs section" in line:
            in_verneed = True
            in_opencl_file = False
            continue
        if in_verneed and line.startswith("Version ") and "Version needs" not in line:
            in_verneed = False
            in_opencl_file = False
            continue
        if not in_verneed:
            continue
        file_match = re.search(r"File:\s*(\S+)", stripped)
        if file_match:
            in_opencl_file = file_match.group(1).startswith("libOpenCL.so")
            continue
        if in_opencl_file:
            name_match = re.search(r"Name:\s*(\S+)", stripped)
            if name_match:
                bad.append(name_match.group(1))
    return bad


def parse_expected_variants(raw: str | None) -> tuple[str, ...]:
    if not raw or raw.strip().lower() == "all":
        return ALL_CURATED_VARIANTS
    parsed: list[str] = []
    for item in raw.split(","):
        token = item.strip()
        if not token:
            continue
        if token not in ALL_CURATED_VARIANTS:
            raise ValueError(
                f"Unsupported expected CPU variant '{token}' "
                f"(allowed: {', '.join(ALL_CURATED_VARIANTS)})"
            )
        if token not in parsed:
            parsed.append(token)
    if not parsed:
        raise ValueError("expected-variants must not be empty")
    return tuple(parsed)


def verify_apk(
    apk_path: Path,
    *,
    check_readelf: bool = True,
    require_kleidiai: bool = False,
    require_vulkan: bool = False,
    forbid_vulkan: bool = False,
    require_opencl: bool = False,
    forbid_opencl: bool = False,
    expected_variants: tuple[str, ...] = ALL_CURATED_VARIANTS,
) -> list[str]:
    if require_vulkan and forbid_vulkan:
        raise ValueError("Cannot pass both --require-vulkan and --forbid-vulkan")
    if require_opencl and forbid_opencl:
        raise ValueError("Cannot pass both --require-opencl and --forbid-opencl")
    if not apk_path.is_file() or apk_path.stat().st_size <= 0:
        raise ValueError(f"APK missing or empty: {apk_path}")
    try:
        archive = zipfile.ZipFile(apk_path)
    except zipfile.BadZipFile as exc:
        raise ValueError(f"Not a valid APK/ZIP: {apk_path}") from exc

    expected_variant_libs = tuple(f"libggml-cpu-{v}.so" for v in expected_variants)
    required_libs = CORE_REQUIRED_LIBS + expected_variant_libs
    unselected_variant_libs = tuple(
        f"libggml-cpu-{v}.so" for v in ALL_CURATED_VARIANTS if v not in expected_variants
    )

    with archive:
        entries = {
            info.filename[len(ABI_PREFIX):]: info.file_size
            for info in archive.infolist()
            if info.filename.startswith(ABI_PREFIX)
        }
        missing = [lib for lib in required_libs if entries.get(lib, 0) <= 0]
        if missing:
            raise ValueError(
                f"APK lacks required arm64-v8a libraries: {', '.join(missing)}"
            )
        present_forbidden = [lib for lib in FORBIDDEN_LIBS if lib in entries]
        if present_forbidden:
            raise ValueError(
                "APK contains forbidden ggml-cpu variant(s) (see ADR 0048 / llama.cpp#29884): "
                + ", ".join(present_forbidden)
            )
        present_vendor_stubs = [lib for lib in FORBIDDEN_VENDOR_STUB_LIBS if lib in entries]
        if present_vendor_stubs:
            raise ValueError(
                "APK must NEVER package vendor GPU stub library(ies) "
                "(would shadow /vendor/lib64/ at runtime, ADR 0052): "
                + ", ".join(present_vendor_stubs)
            )
        present_unselected = [lib for lib in unselected_variant_libs if lib in entries]
        if present_unselected:
            raise ValueError(
                "APK contains unexpected/unselected ggml-cpu variant(s) for this target build: "
                + ", ".join(present_unselected)
            )
        versioned_entries = sorted(name for name in entries if VERSIONED_SO_RE.search(name))
        if versioned_entries:
            raise ValueError(
                "APK contains versioned .so.* entries in lib/arm64-v8a/: "
                + ", ".join(versioned_entries)
            )

        if require_kleidiai:
            kleidiai_targets = [
                lib for lib in expected_variant_libs if lib in KLEIDIAI_REQUIRED_VARIANTS
            ]
            missing_kleidiai = [
                lib for lib in kleidiai_targets
                if KLEIDIAI_MARKER not in archive.read(ABI_PREFIX + lib)
            ]
            if missing_kleidiai:
                raise ValueError(
                    "Arm KleidiAI (CPU_KLEIDIAI) not linked into required CPU variant(s): "
                    + ", ".join(missing_kleidiai)
                    + ". Run scripts/fetch-kleidiai.sh and rebuild with HANAMI_REQUIRE_KLEIDIAI=ON."
                )

        if require_vulkan:
            if entries.get(VULKAN_BACKEND_LIB, 0) <= 0:
                raise ValueError(
                    f"APK lacks required opt-in Vulkan backend {VULKAN_BACKEND_LIB} (ADR 0051). "
                    "Rebuild with HANAMI_GGML_VULKAN=ON."
                )
        if forbid_vulkan:
            if VULKAN_BACKEND_LIB in entries:
                raise ValueError(
                    f"CPU-only APK unexpectedly packages {VULKAN_BACKEND_LIB}. "
                    "Rebuild with HANAMI_GGML_VULKAN=OFF."
                )
            if VULKAN_COMPILED_MARKER in archive.read(ABI_PREFIX + "liblfm3pocket.so"):
                raise ValueError(
                    "CPU-only APK has HANAMI_ENABLE_VULKAN_OFFLOAD compiled into liblfm3pocket.so "
                    "(stale CMakeCache GGML_VULKAN=ON). Rebuild with HANAMI_GGML_VULKAN=OFF."
                )

        if require_opencl:
            if entries.get(OPENCL_BACKEND_LIB, 0) <= 0:
                raise ValueError(
                    f"APK lacks required opt-in Adreno OpenCL backend {OPENCL_BACKEND_LIB} (ADR 0052). "
                    "Rebuild with HANAMI_GGML_OPENCL=ON."
                )
        if forbid_opencl:
            if OPENCL_BACKEND_LIB in entries:
                raise ValueError(
                    f"CPU-only APK unexpectedly packages {OPENCL_BACKEND_LIB}. "
                    "Rebuild with HANAMI_GGML_OPENCL=OFF."
                )
            if OPENCL_COMPILED_MARKER in archive.read(ABI_PREFIX + "liblfm3pocket.so"):
                raise ValueError(
                    "CPU-only APK has HANAMI_ENABLE_OPENCL_OFFLOAD compiled into liblfm3pocket.so "
                    "(stale CMakeCache GGML_OPENCL=ON). Rebuild with HANAMI_GGML_OPENCL=OFF."
                )

        if check_readelf:
            readelf = shutil.which("readelf") or shutil.which("llvm-readelf")
            if readelf:
                with tempfile.TemporaryDirectory() as tmp:
                    so_path = Path(tmp) / "liblfm3pocket.so"
                    so_path.write_bytes(archive.read(ABI_PREFIX + "liblfm3pocket.so"))
                    proc = subprocess.run(
                        [readelf, "-d", str(so_path)],
                        capture_output=True,
                        text=True,
                        check=False,
                    )
                    if proc.returncode == 0:
                        bad_needed = parse_versioned_dt_needed(proc.stdout)
                        if bad_needed:
                            raise ValueError(
                                "liblfm3pocket.so has versioned DT_NEEDED entries "
                                "(will fail dlopen on Android): " + ", ".join(bad_needed)
                            )
                        eager_gpu = parse_forbidden_eager_dt_needed(proc.stdout)
                        if eager_gpu:
                            raise ValueError(
                                "liblfm3pocket.so eagerly links GPU library(ies) "
                                "(must be lazy dlopen only, ADR 0051/0052): " + ", ".join(eager_gpu)
                            )
                    if OPENCL_BACKEND_LIB in entries:
                        ocl_path = Path(tmp) / OPENCL_BACKEND_LIB
                        ocl_path.write_bytes(archive.read(ABI_PREFIX + OPENCL_BACKEND_LIB))
                        ocl_proc = subprocess.run(
                            [readelf, "-d", str(ocl_path)],
                            capture_output=True,
                            text=True,
                            check=False,
                        )
                        if ocl_proc.returncode == 0:
                            ocl_bad = parse_versioned_dt_needed(ocl_proc.stdout)
                            if ocl_bad:
                                raise ValueError(
                                    f"{OPENCL_BACKEND_LIB} has versioned DT_NEEDED entries "
                                    "(must link unversioned libOpenCL.so, ADR 0052): "
                                    + ", ".join(ocl_bad)
                                )
                        ocl_ver_proc = subprocess.run(
                            [readelf, "-V", str(ocl_path)],
                            capture_output=True,
                            text=True,
                            check=False,
                        )
                        if ocl_ver_proc.returncode == 0:
                            ocl_sym_vers = parse_opencl_symbol_versions(ocl_ver_proc.stdout)
                            if ocl_sym_vers:
                                raise ValueError(
                                    f"{OPENCL_BACKEND_LIB} requires versioned OpenCL ELF symbols "
                                    "(strip ICD loader version script so bionic resolves vendor symbols, ADR 0052): "
                                    + ", ".join(ocl_sym_vers)
                                )

        return sorted(expected_variant_libs)


def summarize_sizes(apk_path: Path) -> str:
    apk_mb = apk_path.stat().st_size / (1024 * 1024)
    with zipfile.ZipFile(apk_path) as archive:
        arm64_entries = {
            info.filename[len(ABI_PREFIX):]: info.file_size
            for info in archive.infolist()
            if info.filename.startswith(ABI_PREFIX)
        }
    total_arm64_mb = sum(arm64_entries.values()) / (1024 * 1024)
    display_libs = list(REQUIRED_LIBS)
    if VULKAN_BACKEND_LIB in arm64_entries:
        display_libs.append(VULKAN_BACKEND_LIB)
    if OPENCL_BACKEND_LIB in arm64_entries:
        display_libs.append(OPENCL_BACKEND_LIB)
    parts = [
        f"{lib}={arm64_entries[lib] / (1024 * 1024):.2f}MB"
        for lib in display_libs
        if lib in arm64_entries
    ]
    return f"APK={apk_mb:.2f}MB, lib/arm64-v8a total={total_arm64_mb:.2f}MB ({', '.join(parts)})"


def self_test() -> None:
    assert parse_versioned_dt_needed(" 0x01 (NEEDED) Shared library: [libllama.so]\n") == []
    assert parse_versioned_dt_needed(" 0x01 (NEEDED) Shared library: [libllama.so.0]\n") == ["libllama.so.0"]
    assert parse_versioned_dt_needed(" 0x01 (NEEDED) Shared library: [libOpenCL.so.1]\n") == ["libOpenCL.so.1"]
    assert parse_forbidden_eager_dt_needed(" 0x01 (NEEDED) Shared library: [libllama.so]\n") == []
    assert parse_forbidden_eager_dt_needed(" 0x01 (NEEDED) Shared library: [libvulkan.so]\n") == ["libvulkan.so"]
    assert parse_forbidden_eager_dt_needed(" 0x01 (NEEDED) Shared library: [libggml-vulkan.so]\n") == ["libggml-vulkan.so"]
    assert parse_forbidden_eager_dt_needed(" 0x01 (NEEDED) Shared library: [libOpenCL.so]\n") == ["libOpenCL.so"]
    assert parse_forbidden_eager_dt_needed(" 0x01 (NEEDED) Shared library: [libggml-opencl.so]\n") == ["libggml-opencl.so"]
    assert parse_opencl_symbol_versions(
        "Version needs section '.gnu.version_r' contains 1 entry:\n"
        "  000000: Version: 1  File: libc.so  Cnt: 1\n"
        "  0x0010:   Name: LIBC  Flags: none  Version: 2\n"
    ) == []
    assert parse_opencl_symbol_versions(
        "Version needs section '.gnu.version_r' contains 2 entries:\n"
        "  000000: Version: 1  File: libc.so  Cnt: 1\n"
        "  0x0010:   Name: LIBC  Flags: none  Version: 2\n"
        "  0x0020: Version: 1  File: libOpenCL.so  Cnt: 2\n"
        "  0x0030:   Name: OPENCL_1.0  Flags: none  Version: 3\n"
        "  0x0040:   Name: OPENCL_2.0  Flags: none  Version: 4\n"
    ) == ["OPENCL_1.0", "OPENCL_2.0"]

    with tempfile.TemporaryDirectory() as tmp:
        tmp_path = Path(tmp)

        # Positive: all required shared libs + 3 curated CPU variants + KleidiAI + Vulkan + OpenCL plugins.
        good = tmp_path / "good.apk"
        with zipfile.ZipFile(good, "w") as zf:
            for lib in REQUIRED_LIBS:
                payload = b"\x7fELF" + b"\x00" * 32 + (KLEIDIAI_MARKER if lib in KLEIDIAI_REQUIRED_VARIANTS else b"")
                zf.writestr(ABI_PREFIX + lib, payload)
            zf.writestr(ABI_PREFIX + VULKAN_BACKEND_LIB, b"\x7fELF" + b"\x00" * 64)
            zf.writestr(ABI_PREFIX + OPENCL_BACKEND_LIB, b"\x7fELF" + b"\x00" * 64)
        found = verify_apk(
            good,
            check_readelf=False,
            require_kleidiai=True,
            require_vulkan=True,
            require_opencl=True,
        )
        assert len(found) == 3
        summary = summarize_sizes(good)
        assert "lib/arm64-v8a total=" in summary
        assert "libggml-vulkan.so=" in summary
        assert "libggml-opencl.so=" in summary

        # Negative 0a: missing KleidiAI marker when --require-kleidiai is set must fail.
        no_kleidiai = tmp_path / "no_kleidiai.apk"
        with zipfile.ZipFile(no_kleidiai, "w") as zf:
            for lib in REQUIRED_LIBS:
                zf.writestr(ABI_PREFIX + lib, b"\x7fELF" + b"\x00" * 60)
        try:
            verify_apk(no_kleidiai, check_readelf=False, require_kleidiai=True)
        except ValueError as exc:
            assert "CPU_KLEIDIAI" in str(exc)
        else:
            raise AssertionError("Accepted APK without KleidiAI when --require-kleidiai was set")

        # Negative 0b: missing libggml-vulkan.so when --require-vulkan is set must fail.
        try:
            verify_apk(no_kleidiai, check_readelf=False, require_vulkan=True)
        except ValueError as exc:
            assert VULKAN_BACKEND_LIB in str(exc)
        else:
            raise AssertionError("Accepted APK without libggml-vulkan.so when --require-vulkan was set")

        # Negative 0c: missing libggml-opencl.so when --require-opencl is set must fail.
        try:
            verify_apk(no_kleidiai, check_readelf=False, require_opencl=True)
        except ValueError as exc:
            assert OPENCL_BACKEND_LIB in str(exc)
        else:
            raise AssertionError("Accepted APK without libggml-opencl.so when --require-opencl was set")

        # Negative 0d: build-time libOpenCL.so stub leaked into APK must fail.
        with_opencl_stub = tmp_path / "with_opencl_stub.apk"
        with zipfile.ZipFile(with_opencl_stub, "w") as zf:
            for lib in REQUIRED_LIBS:
                zf.writestr(ABI_PREFIX + lib, b"\x7fELF" + b"\x00" * 60)
            zf.writestr(ABI_PREFIX + "libOpenCL.so", b"\x7fELF" + b"\x00" * 60)
        try:
            verify_apk(with_opencl_stub, check_readelf=False)
        except ValueError as exc:
            assert "libOpenCL.so" in str(exc)
        else:
            raise AssertionError("Accepted APK containing forbidden vendor stub libOpenCL.so")

        # Negative 1: missing i8mm variant must fail.
        missing_i8mm = tmp_path / "missing_i8mm.apk"
        with zipfile.ZipFile(missing_i8mm, "w") as zf:
            for lib in REQUIRED_LIBS:
                if lib != "libggml-cpu-android_armv8.6_1.so":
                    zf.writestr(ABI_PREFIX + lib, b"\x7fELF" + b"\x00" * 60)
        try:
            verify_apk(missing_i8mm, check_readelf=False)
        except ValueError as exc:
            assert "android_armv8.6_1" in str(exc)
        else:
            raise AssertionError("Accepted APK missing android_armv8.6_1")

        # Negative 2: SVE2 variant android_armv9.0_1 must be rejected.
        with_sve2 = tmp_path / "with_sve2.apk"
        with zipfile.ZipFile(with_sve2, "w") as zf:
            for lib in REQUIRED_LIBS:
                zf.writestr(ABI_PREFIX + lib, b"\x7fELF" + b"\x00" * 60)
            zf.writestr(ABI_PREFIX + "libggml-cpu-android_armv9.0_1.so", b"\x7fELF" + b"\x00" * 60)
        try:
            verify_apk(with_sve2, check_readelf=False)
        except ValueError as exc:
            assert "android_armv9.0_1" in str(exc)
        else:
            raise AssertionError("Accepted APK containing forbidden SVE2 variant android_armv9.0_1")

        # Negative 3: versioned .so.0 file must be rejected.
        versioned = tmp_path / "versioned.apk"
        with zipfile.ZipFile(versioned, "w") as zf:
            for lib in REQUIRED_LIBS:
                zf.writestr(ABI_PREFIX + lib, b"\x7fELF" + b"\x00" * 60)
            zf.writestr(ABI_PREFIX + "libllama.so.0", b"\x7fELF" + b"\x00" * 60)
        try:
            verify_apk(versioned, check_readelf=False)
        except ValueError as exc:
            assert "libllama.so.0" in str(exc)
        else:
            raise AssertionError("Accepted APK containing versioned libllama.so.0")

        # Negative 4: targeted flagship APK (8.6_1 + 8.0_1 safety fallback) rejects unselected 8.2_2 and passes when exact.
        flagship = tmp_path / "flagship.apk"
        with zipfile.ZipFile(flagship, "w") as zf:
            for lib in CORE_REQUIRED_LIBS:
                zf.writestr(ABI_PREFIX + lib, b"\x7fELF" + b"\x00" * 32)
            zf.writestr(ABI_PREFIX + "libggml-cpu-android_armv8.6_1.so", b"\x7fELF" + KLEIDIAI_MARKER)
            zf.writestr(ABI_PREFIX + "libggml-cpu-android_armv8.0_1.so", b"\x7fELF" + b"\x00" * 32)
            zf.writestr(ABI_PREFIX + VULKAN_BACKEND_LIB, b"\x7fELF" + b"\x00" * 64)
            zf.writestr(ABI_PREFIX + OPENCL_BACKEND_LIB, b"\x7fELF" + b"\x00" * 64)
        found_flagship = verify_apk(
            flagship,
            check_readelf=False,
            require_kleidiai=True,
            require_vulkan=True,
            require_opencl=True,
            expected_variants=("android_armv8.6_1", "android_armv8.0_1"),
        )
        assert found_flagship == [
            "libggml-cpu-android_armv8.0_1.so",
            "libggml-cpu-android_armv8.6_1.so",
        ]
        try:
            verify_apk(
                good,
                check_readelf=False,
                require_kleidiai=True,
                require_vulkan=True,
                require_opencl=True,
                expected_variants=("android_armv8.6_1", "android_armv8.0_1"),
            )
        except ValueError as exc:
            assert "unselected" in str(exc)
        else:
            raise AssertionError("Accepted universal APK when expecting flagship+fallback variants")

        # Negative 5: CPU-only APK rejects leaked GPU plugins AND stale CMakeCache markers in liblfm3pocket.so.
        midrange = tmp_path / "midrange.apk"
        with zipfile.ZipFile(midrange, "w") as zf:
            for lib in CORE_REQUIRED_LIBS:
                zf.writestr(ABI_PREFIX + lib, b"\x7fELF" + b"\x00" * 32)
            zf.writestr(ABI_PREFIX + "libggml-cpu-android_armv8.2_2.so", b"\x7fELF" + KLEIDIAI_MARKER)
            zf.writestr(ABI_PREFIX + "libggml-cpu-android_armv8.0_1.so", b"\x7fELF" + b"\x00" * 32)
        found_midrange = verify_apk(
            midrange,
            check_readelf=False,
            require_kleidiai=True,
            forbid_vulkan=True,
            forbid_opencl=True,
            expected_variants=("android_armv8.2_2", "android_armv8.0_1"),
        )
        assert found_midrange == [
            "libggml-cpu-android_armv8.0_1.so",
            "libggml-cpu-android_armv8.2_2.so",
        ]
        try:
            verify_apk(good, check_readelf=False, forbid_vulkan=True)
        except ValueError as exc:
            assert VULKAN_BACKEND_LIB in str(exc)
        else:
            raise AssertionError("Accepted APK with libggml-vulkan.so when --forbid-vulkan was set")
        try:
            verify_apk(good, check_readelf=False, forbid_opencl=True)
        except ValueError as exc:
            assert OPENCL_BACKEND_LIB in str(exc)
        else:
            raise AssertionError("Accepted APK with libggml-opencl.so when --forbid-opencl was set")

        stale_vk = tmp_path / "stale_vk_marker.apk"
        with zipfile.ZipFile(stale_vk, "w") as zf:
            for lib in REQUIRED_LIBS:
                extra = VULKAN_COMPILED_MARKER if lib == "liblfm3pocket.so" else b""
                zf.writestr(ABI_PREFIX + lib, b"\x7fELF" + b"\x00" * 32 + extra)
        try:
            verify_apk(stale_vk, check_readelf=False, forbid_vulkan=True)
        except ValueError as exc:
            assert "HANAMI_ENABLE_VULKAN_OFFLOAD" in str(exc)
        else:
            raise AssertionError("Accepted CPU-only APK with Vulkan compiled marker in liblfm3pocket.so")

        stale_ocl = tmp_path / "stale_ocl_marker.apk"
        with zipfile.ZipFile(stale_ocl, "w") as zf:
            for lib in REQUIRED_LIBS:
                extra = OPENCL_COMPILED_MARKER if lib == "liblfm3pocket.so" else b""
                zf.writestr(ABI_PREFIX + lib, b"\x7fELF" + b"\x00" * 32 + extra)
        try:
            verify_apk(stale_ocl, check_readelf=False, forbid_opencl=True)
        except ValueError as exc:
            assert "HANAMI_ENABLE_OPENCL_OFFLOAD" in str(exc)
        else:
            raise AssertionError("Accepted CPU-only APK with OpenCL compiled marker in liblfm3pocket.so")

    print("CPU variant + KleidiAI + Vulkan + OpenCL APK positive/negative controls passed")


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", nargs="?", help="Path to phone ARM64 APK")
    parser.add_argument("--require-kleidiai", action="store_true",
                        help="Fail if Arm KleidiAI (CPU_KLEIDIAI) is not linked into expected 8.2_2/8.6_1 variants")
    parser.add_argument("--require-vulkan", action="store_true",
                        help="Fail if opt-in Vulkan backend (libggml-vulkan.so) is absent or empty")
    parser.add_argument("--forbid-vulkan", action="store_true",
                        help="Fail if libggml-vulkan.so is present in a CPU-only APK")
    parser.add_argument("--require-opencl", action="store_true",
                        help="Fail if opt-in Adreno OpenCL backend (libggml-opencl.so) is absent or empty")
    parser.add_argument("--forbid-opencl", action="store_true",
                        help="Fail if libggml-opencl.so is present in a CPU-only APK")
    parser.add_argument("--expected-variants", default="all",
                        help="Comma-separated curated variants expected (default: all)")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args(argv)
    if args.self_test:
        self_test()
        return 0
    if not args.apk:
        parser.error("apk path is required unless --self-test is set")
    apk_path = Path(args.apk)
    expected_variants = parse_expected_variants(args.expected_variants)
    variants = verify_apk(
        apk_path,
        require_kleidiai=args.require_kleidiai,
        require_vulkan=args.require_vulkan,
        forbid_vulkan=args.forbid_vulkan,
        require_opencl=args.require_opencl,
        forbid_opencl=args.forbid_opencl,
        expected_variants=expected_variants,
    )
    notes: list[str] = []
    if args.require_kleidiai:
        notes.append("KleidiAI")
    if args.require_vulkan:
        notes.append("Vulkan")
    if args.require_opencl:
        notes.append("OpenCL")
    if args.forbid_vulkan and args.forbid_opencl:
        notes.append("CPU-only")
    elif args.forbid_vulkan:
        notes.append("no-Vulkan")
    elif args.forbid_opencl:
        notes.append("no-OpenCL")
    verified_note = f" ({' + '.join(notes)} verified)" if notes else ""
    print(f"Curated ARM64 CPU backend variants verified{verified_note}: {', '.join(variants)}")
    print(f"Native size summary: {summarize_sizes(apk_path)}")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main(sys.argv[1:]))
    except ValueError as failure:
        print(f"ERROR: {failure}", file=sys.stderr)
        raise SystemExit(1)
