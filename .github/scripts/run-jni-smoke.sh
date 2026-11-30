#!/usr/bin/env bash
# Run on the hosted Android emulator. If a test fails, its nonzero exit status
# must fail the workflow; logcat and Android test XML remain available.
#
# Tier contracts (arg1 or E2E_TIER, default: deep). Connected class sets are
# sourced from .github/scripts/assert-android-test-results.py so executed tests
# and gate expectations stay explicit and aligned.
#
#   smoke - fast PR-required tier:
#           * connected: GenerationSmokeTest (real JNI load/generate/stream/
#             stop/retry emulator proof) + ComposeHostE2eTest (app boot/Compose
#             host and core chat UI flow on fake engine)
#           * scripted cross-process persistence proof: verify-settings-restart.sh
#   deep  - broad/nightly tier:
#           * connected: full explicit androidTest class contract, including
#             moved heavy/matrix/stress/native-deep coverage (e.g.
#             GenerationDeepSmokeTest, TextReadableAtScaleE2eTest,
#             DiagnosticsStressE2eTest) and all other intended test classes
#           * scripted cross-process durability proofs: settings, history-restart,
#             history-journey
set -Eeuo pipefail

MODE="${1:-${E2E_TIER:-deep}}"
case "$MODE" in
  smoke|deep) ;;
  *)
    echo "ERROR: unknown E2E tier '$MODE' (expected smoke or deep)" >&2
    exit 2
    ;;
esac

mkdir -p app/build/ci-artifacts
echo "E2E tier: $MODE" | tee app/build/ci-artifacts/e2e-tier.txt

adb_target() {
  if [ -n "${ANDROID_SERIAL:-}" ]; then
    printf '%s\n' "-s" "$ANDROID_SERIAL"
  fi
}

collect_diagnostics() {
  local exit_code="${1:-0}"
  # shellcheck disable=SC2046
  adb $(adb_target) devices -l > app/build/ci-artifacts/adb-devices.txt 2>&1 || true
  # shellcheck disable=SC2046
  adb $(adb_target) logcat -d -v threadtime > app/build/ci-artifacts/emulator-logcat.txt 2>&1 || true
  if [ "$exit_code" -ne 0 ]; then
    # Best-effort screenshot of the last emulator state for failed UI assertions.
    # shellcheck disable=SC2046
    adb $(adb_target) exec-out screencap -p > app/build/ci-artifacts/failure-screen.png 2>/dev/null || true
    # shellcheck disable=SC2046
    adb $(adb_target) shell dumpsys activity activities > app/build/ci-artifacts/activity-dump.txt 2>&1 || true
  fi
}
trap 'collect_diagnostics "$?"' EXIT

bash .github/scripts/wait-for-emulator-ready.sh

# Suppress system ANR/crash dialogs (e.g., cold-boot launcher ANRs on API 35) that can cover instrumentation UI.
# shellcheck disable=SC2046
adb $(adb_target) shell settings put global hide_error_dialogs 1 >/dev/null 2>&1 || true
# shellcheck disable=SC2046
adb $(adb_target) shell settings put global anr_show_background 0 >/dev/null 2>&1 || true
# shellcheck disable=SC2046
adb $(adb_target) shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1 || true
# shellcheck disable=SC2046
adb $(adb_target) shell wm dismiss-keyguard >/dev/null 2>&1 || true

if [ "${EMULATOR_CI_SIMULATE_INFRA_FAIL:-}" = "1" ] && [ "${EMULATOR_INFRA_ATTEMPT:-}" = "1" ]; then
  echo "ERROR: CI simulated pre-test infrastructure failure (EMULATOR_CI_SIMULATE_INFRA_FAIL=1)" >&2
  exit 10
fi

# Cached AVD /data can hold an older smoke APK with a different signing key.
SMOKE_PKG="${SMOKE_PKG:-dev.notcherry.hanami}"
SMOKE_TEST_PKG="${SMOKE_TEST_PKG:-dev.notcherry.hanami.test}"
# shellcheck disable=SC2046
adb $(adb_target) uninstall "$SMOKE_PKG" >/dev/null 2>&1 || true
adb $(adb_target) uninstall "$SMOKE_TEST_PKG" >/dev/null 2>&1 || true

adb logcat -c || true

# When APKs are already assembled (CI pre-assemble step), install them directly
# and skip redundant assemble tasks to avoid rebuild/configuration work.
SMOKE_APP_APK="app/build/outputs/apk/smoke/debug/app-smoke-debug.apk"
SMOKE_TEST_APK="app/build/outputs/apk/androidTest/smoke/debug/app-smoke-debug-androidTest.apk"
SMOKE_APKS_PREBUILT=false
if [[ -f "$SMOKE_APP_APK" && -f "$SMOKE_TEST_APK" ]]; then
  SMOKE_APKS_PREBUILT=true
  adb install -r "$SMOKE_APP_APK"
  adb install -r "$SMOKE_TEST_APK"
fi

TIER_ARGS=(--mode "$MODE" --list-classes)
SHARD_INDEX="${E2E_SHARD_INDEX:-0}"
NUM_SHARDS="${E2E_NUM_SHARDS:-1}"
if [ "$NUM_SHARDS" -gt 1 ]; then
  TIER_ARGS+=(--shard-index "$SHARD_INDEX" --num-shards "$NUM_SHARDS")
  echo "E2E shard: $((SHARD_INDEX + 1))/${NUM_SHARDS}" | tee -a app/build/ci-artifacts/e2e-tier.txt
fi

TIER_CLASSES="$(python3 .github/scripts/assert-android-test-results.py "${TIER_ARGS[@]}")"
if [ -z "$TIER_CLASSES" ]; then
  echo "ERROR: empty class list for tier '$MODE' (shard ${SHARD_INDEX}/${NUM_SHARDS})" >&2
  exit 2
fi

source scripts/lib/app-ids.sh

run_connected() {
  local timeout_s="$1"
  : > app/build/ci-artifacts/e2e-tests-started
  date -u +%Y-%m-%dT%H:%M:%SZ | tee -a app/build/ci-artifacts/e2e-tests-started
  if [ "$SMOKE_APKS_PREBUILT" = "true" ]; then
    local xml_dir="app/build/outputs/androidTest-results/connected/debug/flavors/smoke"
    mkdir -p "$xml_dir"
    local timeout_sec
    case "$timeout_s" in
      *m) timeout_sec=$(( ${timeout_s%m} * 60 )) ;;
      *s) timeout_sec=${timeout_s%s} ;;
      *) timeout_sec="$timeout_s" ;;
    esac
    python3 .github/scripts/run-instrument-to-junit.py \
      --runner "$HANAMI_TEST_RUNNER" \
      --classes "$TIER_CLASSES" \
      --xml-out "${xml_dir}/TEST-shard-${SHARD_INDEX}-of-${NUM_SHARDS}.xml" \
      --raw-out "app/build/ci-artifacts/instrument-shard-${SHARD_INDEX}.txt" \
      --suite-name "androidTest-${MODE}-shard-${SHARD_INDEX}" \
      --timeout-seconds "$timeout_sec"
  else
    timeout "${timeout_s}" gradle :app:connectedSmokeDebugAndroidTest \
      -Pandroid.testInstrumentationRunnerArguments.class="$TIER_CLASSES" \
      --no-daemon --stacktrace
  fi
}

if [ "$MODE" = "smoke" ]; then
  run_connected 30m

  # Install once for post-run durability proof; reinstall preserves local data.
  adb install -r "$SMOKE_APP_APK"
  adb install -r "$SMOKE_TEST_APK"
  export DURABILITY_SKIP_INSTALL=1

  # Cross-process persistence proof (DataStore across force-stop/new process).
  bash .github/scripts/verify-settings-restart.sh
else
  run_connected 45m

  # Install once for post-run durability proofs; reinstall preserves local data.
  adb install -r "$SMOKE_APP_APK"
  adb install -r "$SMOKE_TEST_APK"
  export DURABILITY_SKIP_INSTALL=1

  # Cross-process persistence proofs: distribute across shards in parallel CI, or run all locally.
  if [ "$NUM_SHARDS" -le 1 ]; then
    bash .github/scripts/verify-settings-restart.sh
    bash .github/scripts/verify-history-restart.sh
    bash .github/scripts/verify-history-journey.sh
  else
    case "$SHARD_INDEX" in
      0) bash .github/scripts/verify-settings-restart.sh ;;
      1) bash .github/scripts/verify-history-restart.sh ;;
      2) bash .github/scripts/verify-history-journey.sh ;;
      *) echo "No extra durability script assigned to shard ${SHARD_INDEX}." ;;
    esac
  fi
fi
