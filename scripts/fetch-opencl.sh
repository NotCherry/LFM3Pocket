#!/usr/bin/env bash
# Pinned offline Khronos OpenCL-Headers and OpenCL-ICD-Loader (build-time link stub only;
# libOpenCL.so is NOT packaged in the APK) for opt-in arm64-v8a Adreno OpenCL builds (ADR 0052).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TAG_FILE="$ROOT/vendor/OPENCL_TAG"
SUMS_FILE="$ROOT/vendor/OPENCL_SHA256"

HDR_DEST="$ROOT/third_party/opencl-headers"
ICD_DEST="$ROOT/third_party/opencl-icd-loader"
MARKER="$HDR_DEST/.hanami-opencl-sha256"

TAG="$(tr -d '[:space:]' < "$TAG_FILE")"
if [[ -z "$TAG" ]]; then
  echo "missing OpenCL release tag in $TAG_FILE" >&2
  exit 1
fi
if [[ ! -f "$SUMS_FILE" ]]; then
  echo "missing OpenCL SHA-256 file at $SUMS_FILE" >&2
  exit 1
fi

EXPECTED_STAMP="$(sha256sum "$SUMS_FILE" | awk '{print $1}')"
if [[ -f "$HDR_DEST/CL/cl.h" \
   && -f "$ICD_DEST/CMakeLists.txt" \
   && -f "$MARKER" ]] \
   && [[ "$(tr -d '[:space:]' < "$MARKER")" == "$EXPECTED_STAMP" ]]; then
  echo "Pinned OpenCL (${TAG}) headers + ICD-loader sources ready (cached)"
  exit 0
fi

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

echo "Fetching pinned Khronos OpenCL-Headers + OpenCL-ICD-Loader ${TAG}"
curl -fsSL --retry 3 --retry-delay 2 \
  -o "$tmp/opencl-headers.tar.gz" \
  "https://github.com/KhronosGroup/OpenCL-Headers/archive/refs/tags/${TAG}.tar.gz"
curl -fsSL --retry 3 --retry-delay 2 \
  -o "$tmp/opencl-icd-loader.tar.gz" \
  "https://github.com/KhronosGroup/OpenCL-ICD-Loader/archive/refs/tags/${TAG}.tar.gz"

(cd "$tmp" && sha256sum -c "$SUMS_FILE")

mkdir -p "$tmp/hdr-raw" "$tmp/hdr-stage" "$tmp/icd-stage"
tar -xzf "$tmp/opencl-headers.tar.gz" -C "$tmp/hdr-raw" --strip-components=1
tar -xzf "$tmp/opencl-icd-loader.tar.gz" -C "$tmp/icd-stage" --strip-components=1 --exclude='*/test/*'

cp -R "$tmp/hdr-raw/CL" "$tmp/hdr-stage/"
if [[ ! -f "$tmp/hdr-stage/CL/cl.h" || ! -f "$tmp/icd-stage/CMakeLists.txt" ]]; then
  echo "ERROR: extracted OpenCL sources are incomplete" >&2
  exit 1
fi

rm -rf "$HDR_DEST" "$ICD_DEST"
mkdir -p "$(dirname "$HDR_DEST")"
mv "$tmp/hdr-stage" "$HDR_DEST"
mv "$tmp/icd-stage" "$ICD_DEST"
printf '%s\n' "$EXPECTED_STAMP" > "$MARKER"
echo "Pinned OpenCL (${TAG}) headers + ICD-loader sources verified and unpacked"
