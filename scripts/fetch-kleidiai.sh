#!/usr/bin/env bash
# Pinned offline Arm KleidiAI source archive for arm64-v8a llama.cpp builds.
# Downloads kleidiai-<tag>-src.tar.gz, verifies SHA-256, and extracts into
# third_party/kleidiai/ so CMake FetchContent uses FETCHCONTENT_SOURCE_DIR_KLEIDIAI
# with zero network access during configure (F-Droid / reproducible build safe).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TAG_FILE="$ROOT/vendor/KLEIDIAI_TAG"
SUMS_FILE="$ROOT/vendor/KLEIDIAI_SHA256"
DEST="$ROOT/third_party/kleidiai"
MARKER="$DEST/.hanami-kleidiai-sha256"

TAG="$(tr -d '[:space:]' < "$TAG_FILE")"
if [[ -z "$TAG" ]]; then
  echo "missing KleidiAI release tag in $TAG_FILE" >&2
  exit 1
fi
if [[ ! -f "$SUMS_FILE" ]]; then
  echo "missing KleidiAI SHA-256 file at $SUMS_FILE" >&2
  exit 1
fi

ARCHIVE_NAME="kleidiai-${TAG}-src.tar.gz"
EXPECTED_SUM="$(awk '{print $1}' "$SUMS_FILE" | head -n 1)"
if [[ -z "$EXPECTED_SUM" ]]; then
  echo "empty KleidiAI SHA-256 in $SUMS_FILE" >&2
  exit 1
fi

if [[ -f "$DEST/CMakeLists.txt" && -f "$MARKER" ]] && [[ "$(tr -d '[:space:]' < "$MARKER")" == "$EXPECTED_SUM" ]]; then
  echo "KleidiAI ${TAG} ready at $DEST (cached SHA-256 ${EXPECTED_SUM:0:12}...)"
  exit 0
fi

URL="https://github.com/ARM-software/kleidiai/releases/download/${TAG}/${ARCHIVE_NAME}"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

echo "Fetching Arm KleidiAI ${TAG} from ${URL}"
curl -fsSL -o "$tmp/$ARCHIVE_NAME" "$URL"
(cd "$tmp" && sha256sum -c "$SUMS_FILE")

mkdir -p "$tmp/extracted"
tar -xzf "$tmp/$ARCHIVE_NAME" -C "$tmp/extracted" --strip-components=1
if [[ ! -f "$tmp/extracted/CMakeLists.txt" ]]; then
  echo "ERROR: extracted KleidiAI archive missing CMakeLists.txt" >&2
  exit 1
fi

rm -rf "$DEST"
mkdir -p "$(dirname "$DEST")"
mv "$tmp/extracted" "$DEST"
printf '%s\n' "$EXPECTED_SUM" > "$MARKER"
echo "KleidiAI ${TAG} verified and unpacked at $DEST"
