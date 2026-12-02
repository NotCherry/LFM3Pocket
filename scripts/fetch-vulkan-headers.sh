#!/usr/bin/env bash
# Pinned offline Khronos Vulkan-Headers, Vulkan-Hpp, and SPIRV-Headers for arm64-v8a
# ggml-vulkan builds (ADR 0051). Downloads tagged source tarballs, verifies SHA-256
# checksums, and unpacks only the header directories (vulkan/, vk_video/, spirv/)
# into third_party/vulkan-headers/include and third_party/spirv-headers/include so
# Android NDK cross-compilation never depends on unpinned host /usr/include headers.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
VK_TAG_FILE="$ROOT/vendor/VULKAN_HEADERS_TAG"
SPIRV_TAG_FILE="$ROOT/vendor/SPIRV_HEADERS_TAG"
SUMS_FILE="$ROOT/vendor/VULKAN_HEADERS_SHA256"

VK_DEST="$ROOT/third_party/vulkan-headers"
SPIRV_DEST="$ROOT/third_party/spirv-headers"
MARKER="$VK_DEST/.hanami-vulkan-headers-sha256"

VK_TAG="$(tr -d '[:space:]' < "$VK_TAG_FILE")"
SPIRV_TAG="$(tr -d '[:space:]' < "$SPIRV_TAG_FILE")"
if [[ -z "$VK_TAG" || -z "$SPIRV_TAG" ]]; then
  echo "missing Vulkan/SPIRV header tags in vendor/" >&2
  exit 1
fi
if [[ ! -f "$SUMS_FILE" ]]; then
  echo "missing Vulkan header SHA-256 file at $SUMS_FILE" >&2
  exit 1
fi

EXPECTED_STAMP="$(sha256sum "$SUMS_FILE" | awk '{print $1}')"
if [[ -f "$VK_DEST/include/vulkan/vulkan.hpp" \
   && -f "$VK_DEST/include/vulkan/vulkan.h" \
   && -f "$SPIRV_DEST/include/spirv/unified1/spirv.hpp" \
   && -f "$MARKER" ]] \
   && [[ "$(tr -d '[:space:]' < "$MARKER")" == "$EXPECTED_STAMP" ]]; then
  echo "Pinned Vulkan (${VK_TAG}) + SPIRV (${SPIRV_TAG}) headers ready (cached)"
  exit 0
fi

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

echo "Fetching pinned Khronos Vulkan-Headers ${VK_TAG}, Vulkan-Hpp ${VK_TAG}, SPIRV-Headers ${SPIRV_TAG}"
curl -fsSL --retry 3 --retry-delay 2 \
  -o "$tmp/vulkan-headers.tar.gz" \
  "https://github.com/KhronosGroup/Vulkan-Headers/archive/refs/tags/${VK_TAG}.tar.gz"
curl -fsSL --retry 3 --retry-delay 2 \
  -o "$tmp/vulkan-hpp.tar.gz" \
  "https://github.com/KhronosGroup/Vulkan-Hpp/archive/refs/tags/${VK_TAG}.tar.gz"
curl -fsSL --retry 3 --retry-delay 2 \
  -o "$tmp/spirv-headers.tar.gz" \
  "https://github.com/KhronosGroup/SPIRV-Headers/archive/refs/tags/${SPIRV_TAG}.tar.gz"

(cd "$tmp" && sha256sum -c "$SUMS_FILE")

mkdir -p "$tmp/vk-stage/include/vulkan" "$tmp/spirv-stage/include"
mkdir -p "$tmp/vk-c" "$tmp/vk-hpp" "$tmp/spirv"

tar -xzf "$tmp/vulkan-headers.tar.gz" -C "$tmp/vk-c" --strip-components=1
tar -xzf "$tmp/vulkan-hpp.tar.gz" -C "$tmp/vk-hpp" --strip-components=1
tar -xzf "$tmp/spirv-headers.tar.gz" -C "$tmp/spirv" --strip-components=1

cp -R "$tmp/vk-c/include/vulkan" "$tmp/vk-stage/include/"
if [[ -d "$tmp/vk-c/include/vk_video" ]]; then
  cp -R "$tmp/vk-c/include/vk_video" "$tmp/vk-stage/include/"
fi
cp "$tmp/vk-hpp"/vulkan/*.hpp "$tmp/vk-stage/include/vulkan/"
cp -R "$tmp/spirv/include/spirv" "$tmp/spirv-stage/include/"

if [[ ! -f "$tmp/vk-stage/include/vulkan/vulkan.hpp" \
   || ! -f "$tmp/vk-stage/include/vulkan/vulkan.h" \
   || ! -f "$tmp/spirv-stage/include/spirv/unified1/spirv.hpp" ]]; then
  echo "ERROR: extracted Vulkan/SPIRV header trees are incomplete" >&2
  exit 1
fi

rm -rf "$VK_DEST" "$SPIRV_DEST"
mkdir -p "$(dirname "$VK_DEST")"
mv "$tmp/vk-stage" "$VK_DEST"
mv "$tmp/spirv-stage" "$SPIRV_DEST"
printf '%s\n' "$EXPECTED_STAMP" > "$MARKER"
echo "Pinned Vulkan (${VK_TAG}) + SPIRV (${SPIRV_TAG}) headers verified and unpacked"
