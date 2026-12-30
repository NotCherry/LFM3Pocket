#!/usr/bin/env bash
# Fast (<90s) local pre-PR verification gate for developers and AI agents.
# Mirrors the deterministic checks in `JVM unit contracts` (`Android Stage 1 CI`).
set -Eeuo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

GRADLE_CMD="${GRADLE_BIN:-}"
if [ -z "$GRADLE_CMD" ]; then
  if [ -x "$HOME/.local/gradle/gradle-8.13/bin/gradle" ]; then
    GRADLE_CMD="$HOME/.local/gradle/gradle-8.13/bin/gradle"
  elif command -v gradle >/dev/null 2>&1; then
    GRADLE_CMD="$(command -v gradle)"
  else
    echo "ERROR: gradle not found on PATH (set GRADLE_BIN=/path/to/gradle-8.13/bin/gradle)" >&2
    exit 1
  fi
fi

echo "==> 1/6 CI script negative-control self-tests & inventory"
python3 .github/scripts/assert-android-test-results.py --self-test
python3 .github/scripts/assert-android-test-results.py --check-inventory
python3 .github/scripts/assert-instrumentation-result.py --self-test
python3 .github/scripts/run-instrument-to-junit.py --self-test
python3 .github/scripts/next-hanami-version.py --self-test
python3 .github/scripts/prune-old-releases.py --self-test
python3 .github/scripts/assert-release-ci-gate.py --self-test
python3 .github/scripts/assert-dizione-jni-in-apk.py --self-test
python3 .github/scripts/assert-cactus-runtime-in-apk.py --self-test
python3 .github/scripts/assert-tstt-runtime-in-apk.py --self-test
python3 .github/scripts/assert-cpu-variants-in-apk.py --self-test
python3 .github/scripts/assert-apk-android-compat.py --self-test
python3 .github/scripts/assert-r8-jni-keeps.py --self-test --check-rules
python3 .github/scripts/assert-room-schemas.py --self-test
python3 .github/scripts/antigravity-pr-review.py --self-test
python3 .github/scripts/ui-audit-inventory.py --self-test
python3 .github/scripts/check-ui-style-parity.py --self-test
python3 scripts/ui-audit-gallery.py --self-test
python3 scripts/telemetry-pull.py --self-test

echo "==> 2/6 Shell syntax checks"
bash -n scripts/fetch-cactus.sh
bash -n scripts/fetch-tstt.sh
bash -n scripts/fetch-kleidiai.sh
bash -n scripts/build-dizione-jni.sh
bash -n .github/scripts/run-jni-smoke.sh
bash -n .github/scripts/collect-arm64-omni-evidence.sh
bash .github/scripts/collect-arm64-omni-evidence.sh --self-test
bash -n scripts/ui-audit-phone.sh
bash scripts/ui-audit-phone.sh --self-test

echo "==> 3/6 Acceptance matrix, Room schemas, UI tokens & C++ native host tests"
python3 .github/scripts/check-acceptance-matrix.py
python3 .github/scripts/check-ui-tokens.py
python3 .github/scripts/check-ui-style-parity.py --baseline .github/ui-audit-baseline.json --fail-on-p1
python3 .github/scripts/check-manifest-egress.py --self-test
python3 .github/scripts/check-manifest-egress.py
python3 .github/scripts/assert-room-schemas.py
if command -v g++ >/dev/null 2>&1; then
  (
    TOPO_BIN="$(mktemp)"
    LOADER_BIN="$(mktemp)"
    SUFFIX_BIN="$(mktemp)"
    FDLOAD_BIN="$(mktemp)"
    REASON_BIN="$(mktemp)"
    trap 'rm -f "$TOPO_BIN" "$LOADER_BIN" "$SUFFIX_BIN" "$FDLOAD_BIN" "$REASON_BIN"' EXIT
    g++ -std=c++17 -Wall -Wextra -Werror -Iapp/src/main/cpp \
      app/src/test/cpp/cpu_topology_test.cpp -o "$TOPO_BIN"
    "$TOPO_BIN" app/src/test/resources/cpu_topology_parity_vectors.tsv
    g++ -std=c++17 -Wall -Wextra -Werror -Iapp/src/main/cpp \
      app/src/test/cpp/backend_loader_test.cpp -o "$LOADER_BIN"
    "$LOADER_BIN"
    g++ -std=c++17 -Wall -Wextra -Werror -Iapp/src/main/cpp \
      app/src/test/cpp/suffix_drafter_test.cpp -o "$SUFFIX_BIN"
    "$SUFFIX_BIN"
    g++ -std=c++17 -Wall -Wextra -Werror -Iapp/src/main/cpp \
      app/src/test/cpp/fd_model_loader_test.cpp -o "$FDLOAD_BIN"
    "$FDLOAD_BIN"
    g++ -std=c++17 -Wall -Wextra -Werror -Iapp/src/main/cpp \
      app/src/test/cpp/reasoning_budget_test.cpp -o "$REASON_BIN"
    "$REASON_BIN"
  )
elif [ "${CI:-false}" = "true" ]; then
  echo "ERROR: g++ is required in CI to run C++ host tests" >&2
  exit 1
else
  echo "WARN: g++ missing, skipping C++ native host tests" >&2
fi

echo "==> 4/6 Antigravity deterministic PR invariant audit"
if git rev-parse --verify origin/main >/dev/null 2>&1; then
  python3 .github/scripts/antigravity-pr-review.py --base origin/main --head HEAD --fail-on-error
else
  python3 .github/scripts/antigravity-pr-review.py --fail-on-error
fi

echo "==> 5/6 Android Lint & Kotlin static analysis (:app:lintPhoneDebug :app:detekt :app:ktlintCheck)"
"$GRADLE_CMD" :app:lintPhoneDebug :app:detekt :app:ktlintCheck -Phanami.skipNative=true --no-daemon --stacktrace

echo "==> 6/6 JVM unit + property tests (:app:testSmokeDebugUnitTest)"
"$GRADLE_CMD" :app:testSmokeDebugUnitTest -Phanami.skipNative=true --no-daemon --stacktrace

echo "verify-fast.sh: ALL CHECKS PASSED"
