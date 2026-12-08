#!/usr/bin/env bash
# Pinned offline spelabs-ai/tstt C99 speech-to-text source archive.
# Downloads <tag>.tar.gz, verifies SHA-256, and extracts into third_party/tstt/
# so CMake compiles tstt natively with zero network access during configure.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TAG_FILE="$ROOT/vendor/TSTT_TAG"
SUMS_FILE="$ROOT/vendor/TSTT_SHA256"
DEST="$ROOT/third_party/tstt"
MARKER="$DEST/.hanami-tstt-sha256"

TAG="$(tr -d '[:space:]' < "$TAG_FILE")"
if [[ -z "$TAG" ]]; then
  echo "missing tstt release tag in $TAG_FILE" >&2
  exit 1
fi
if [[ ! -f "$SUMS_FILE" ]]; then
  echo "missing tstt SHA-256 file at $SUMS_FILE" >&2
  exit 1
fi

ARCHIVE_NAME="${TAG}.tar.gz"
EXPECTED_SUM="$(awk '{print $1}' "$SUMS_FILE" | head -n 1)"
if [[ -z "$EXPECTED_SUM" ]]; then
  echo "empty tstt SHA-256 in $SUMS_FILE" >&2
  exit 1
fi

if [[ -f "$DEST/src/tstt.h" && -f "$MARKER" ]] && [[ "$(tr -d '[:space:]' < "$MARKER")" == "$EXPECTED_SUM" ]]; then
  echo "tstt ${TAG} ready at $DEST (cached SHA-256 ${EXPECTED_SUM:0:12}...)"
  exit 0
fi

URL="https://github.com/spelabs-ai/tstt/archive/refs/tags/${ARCHIVE_NAME}"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

echo "Fetching tstt ${TAG} from ${URL}"
curl -fsSL --retry 3 --retry-delay 2 -o "$tmp/$ARCHIVE_NAME" "$URL"
(cd "$tmp" && sha256sum -c "$SUMS_FILE")

mkdir -p "$tmp/extracted"
tar -xzf "$tmp/$ARCHIVE_NAME" -C "$tmp/extracted" --strip-components=1
if [[ ! -f "$tmp/extracted/src/tstt.h" ]]; then
  echo "ERROR: extracted tstt archive missing src/tstt.h" >&2
  exit 1
fi

rm -rf "$DEST"
mkdir -p "$(dirname "$DEST")"
mv "$tmp/extracted" "$DEST"
printf '%s\n' "$EXPECTED_SUM" > "$MARKER"
echo "tstt ${TAG} verified and unpacked at $DEST"
