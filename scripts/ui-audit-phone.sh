#!/usr/bin/env bash
# Capture physical-phone UI audit screenshots, hierarchy dumps, and logcat
# against the R8-minified phoneRelease build (dev.notcherry.hanami).
#
# UT-01..UT-08 tags match docs/UI_ACCEPTANCE_MATRIX.md verbatim.
set -Eeuo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PKG="dev.notcherry.hanami"
SERIAL=""
BUILD_RELEASE=false
ALLOW_DEBUG_SIGNED_RELEASE=false
APK_PATH=""
OUT_DIR=""
SELF_TEST=false
DRY_RUN=false

usage() {
  cat <<'EOF'
Usage: scripts/ui-audit-phone.sh [options]
  --serial <id>                 Target a specific adb device serial (adb -s <id>)
  --build-release               Build locally signed phoneRelease APK (requires HANAMI_KEYSTORE_FILE,
                                HANAMI_STORE_PASSWORD, HANAMI_KEY_ALIAS, HANAMI_KEY_PASSWORD)
  --allow-debug-signed-release  If HANAMI_KEYSTORE_* env is unset, sign the unsigned phoneRelease
                                APK with ~/.android/debug.keystore via apksigner (wipe-safe test phones only)
  --apk <path>                  Path to phoneRelease APK to install with adb install -r
  --out <dir>                   Audit output root directory (default: ./ui_audit_out)
  --dry-run                     Print planned commands without talking to a phone
  --self-test                   Validate syntax, flags, emulator guard, and dry-run without a phone
  -h, --help                    Show this help text
EOF
}

while [ $# -gt 0 ]; do
  case "$1" in
    --serial)
      SERIAL="${2:-}"
      shift 2
      ;;
    --build-release)
      BUILD_RELEASE=true
      shift
      ;;
    --allow-debug-signed-release)
      ALLOW_DEBUG_SIGNED_RELEASE=true
      shift
      ;;
    --apk)
      APK_PATH="${2:-}"
      shift 2
      ;;
    --out)
      OUT_DIR="${2:-}"
      shift 2
      ;;
    --dry-run)
      DRY_RUN=true
      shift
      ;;
    --self-test)
      SELF_TEST=true
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "ERROR: unknown option '$1'" >&2
      usage >&2
      exit 2
      ;;
  esac
done

ADB_CMD=(adb)
if [ -n "$SERIAL" ]; then
  ADB_CMD=(adb -s "$SERIAL")
fi

is_emulator_qemu_prop() {
  local val="${1:-}"
  val="$(printf '%s' "$val" | tr -d '\r\n ')"
  [ "$val" = "1" ]
}

has_release_signing_env() {
  for var in HANAMI_KEYSTORE_FILE HANAMI_STORE_PASSWORD HANAMI_KEY_ALIAS HANAMI_KEY_PASSWORD; do
    if [ -z "${!var:-}" ]; then
      return 1
    fi
  done
  return 0
}

find_gradle() {
  local cmd="${GRADLE_BIN:-gradle}"
  if command -v "$cmd" >/dev/null 2>&1; then
    printf '%s\n' "$cmd"
    return 0
  fi
  for candidate in \
    "$HOME/.local/opt/gradle-8.13/bin/gradle" \
    "$HOME/.local/gradle/gradle-8.13/bin/gradle"; do
    if [ -x "$candidate" ]; then
      printf '%s\n' "$candidate"
      return 0
    fi
  done
  return 1
}

find_apksigner() {
  if command -v apksigner >/dev/null 2>&1; then
    command -v apksigner
    return 0
  fi
  local sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
  local found
  found="$(find "$sdk/build-tools" -maxdepth 2 -type f -name apksigner 2>/dev/null | sort -V | tail -n 1 || true)"
  if [ -n "$found" ] && [ -x "$found" ]; then
    printf '%s\n' "$found"
    return 0
  fi
  return 1
}

print_human_checklist() {
  cat <<'EOF'

=== Physical-Device Human Verification Checklist ===
[ ] Flashlight LED actually toggles on/off from tool/action
[ ] Microphone capture & TTS playback audio sound clean and distortion-free
[ ] Camera lens preview, focus, and still capture match real-world scene
[ ] Tactile Stillwater look: dark #0E0E0C surface, warm candle accent, crisp Vendored fonts
[ ] Safe-stop check: verify SMS send, calendar mutation, and public paste upload were cancelled before committing
EOF
}

if [ "$SELF_TEST" = true ]; then
  bash -n "$0"
  if ! is_emulator_qemu_prop "1"; then
    echo "ERROR: self-test failed to reject ro.kernel.qemu=1" >&2
    exit 1
  fi
  if is_emulator_qemu_prop "0"; then
    echo "ERROR: self-test wrongly rejected ro.kernel.qemu=0" >&2
    exit 1
  fi
  if is_emulator_qemu_prop ""; then
    echo "ERROR: self-test wrongly rejected empty ro.kernel.qemu" >&2
    exit 1
  fi
  DRY_OUT="$(mktemp -d)"
  trap 'rm -rf "$DRY_OUT"' EXIT
  bash "$0" --serial TEST123 --build-release --allow-debug-signed-release --out "$DRY_OUT" --dry-run >/dev/null
  print_human_checklist >/dev/null
  echo "ui-audit-phone.sh --self-test PASSED: syntax, flags, emulator guard, and dry-run OK."
  exit 0
fi

OUT_DIR="${OUT_DIR:-$ROOT/ui_audit_out}"
PHONE_DIR="$OUT_DIR/phone"
SHOT_DIR="$PHONE_DIR/screenshots/phone_en_default_1.0"
DUMP_DIR="$PHONE_DIR/dumps/phone_en_default_1.0"

if [ "$DRY_RUN" = true ]; then
  echo "[dry-run] ADB_CMD=${ADB_CMD[*]}"
  echo "[dry-run] BUILD_RELEASE=$BUILD_RELEASE ALLOW_DEBUG_SIGNED_RELEASE=$ALLOW_DEBUG_SIGNED_RELEASE"
  echo "[dry-run] OUT_DIR=$OUT_DIR APK_PATH=${APK_PATH:-<none>}"
  echo "[dry-run] Steps: Home(UT-01), Chat(UT-02,UT-08), Settings(UT-05), History(UT-06)"
  exit 0
fi

mkdir -p "$SHOT_DIR" "$DUMP_DIR"

if [ "$BUILD_RELEASE" = true ]; then
  GRADLE_CMD="$(find_gradle)" || { echo "ERROR: gradle not found (set GRADLE_BIN)" >&2; exit 1; }
  if has_release_signing_env; then
    (cd "$ROOT" && "$GRADLE_CMD" :app:assemblePhoneRelease --no-daemon --stacktrace)
    APK_PATH="${APK_PATH:-$ROOT/app/build/outputs/apk/phone/release/app-phone-release.apk}"
  elif [ "$ALLOW_DEBUG_SIGNED_RELEASE" = true ]; then
    DEBUG_KS="$HOME/.android/debug.keystore"
    test -f "$DEBUG_KS" || { echo "ERROR: debug keystore not found at $DEBUG_KS" >&2; exit 2; }
    APKSIGNER="$(find_apksigner)" || { echo "ERROR: apksigner not found in PATH or ANDROID_HOME/build-tools" >&2; exit 2; }
    echo "WARN: HANAMI_KEYSTORE_* unset; building unsigned phoneRelease and debug-signing for wipe-safe test phone."
    (cd "$ROOT" && "$GRADLE_CMD" :app:assemblePhoneRelease --no-daemon --stacktrace)
    UNSIGNED_APK="$ROOT/app/build/outputs/apk/phone/release/app-phone-release-unsigned.apk"
    test -s "$UNSIGNED_APK" || UNSIGNED_APK="$ROOT/app/build/outputs/apk/phone/release/app-phone-release.apk"
    test -s "$UNSIGNED_APK" || { echo "ERROR: built phoneRelease APK not found" >&2; exit 2; }
    SIGNED_APK="$ROOT/app/build/outputs/apk/phone/release/app-phone-release-debugsigned.apk"
    "$APKSIGNER" sign \
      --ks "$DEBUG_KS" \
      --ks-pass pass:android \
      --ks-key-alias androiddebugkey \
      --key-pass pass:android \
      --out "$SIGNED_APK" \
      "$UNSIGNED_APK"
    APK_PATH="${APK_PATH:-$SIGNED_APK}"
  else
    echo "ERROR: --build-release requires HANAMI_KEYSTORE_* env (or pass --allow-debug-signed-release for test phones)" >&2
    exit 2
  fi
fi

# Verify attached physical device (not an emulator)
command -v adb >/dev/null 2>&1 || { echo "ERROR: adb not found on PATH" >&2; exit 1; }
QEMU_PROP="$("${ADB_CMD[@]}" shell getprop ro.kernel.qemu 2>/dev/null | tr -d '\r' || true)"
if is_emulator_qemu_prop "$QEMU_PROP"; then
  echo "ERROR: attached device is an emulator (ro.kernel.qemu=1). Attach a physical phone." >&2
  exit 3
fi
MODEL_INFO="$("${ADB_CMD[@]}" shell getprop ro.product.model 2>/dev/null | tr -d '\r' || echo 'unknown')"
API_LEVEL="$("${ADB_CMD[@]}" shell getprop ro.build.version.sdk 2>/dev/null | tr -d '\r' || echo 'unknown')"
echo "Connected physical device: $MODEL_INFO (API $API_LEVEL, ro.kernel.qemu=${QEMU_PROP:-0}, cmd='${ADB_CMD[*]}')"

if [ -n "$APK_PATH" ]; then
  test -s "$APK_PATH" || { echo "ERROR: APK not found or empty: $APK_PATH" >&2; exit 2; }
  echo "Installing $APK_PATH (-r)..."
  "${ADB_CMD[@]}" install -r "$APK_PATH"
fi

"${ADB_CMD[@]}" logcat -c || true

LEDGER="$PHONE_DIR/click_ledger.jsonl"
: > "$LEDGER"

record_step() {
  local control_id="$1"
  local screen="$2"
  local name="$3"
  local status="$4"
  local observed="$5"
  local ut_ids_csv="$6"

  "${ADB_CMD[@]}" exec-out screencap -p > "$SHOT_DIR/${name}.png"
  "${ADB_CMD[@]}" shell uiautomator dump /sdcard/ui_audit_dump.xml >/dev/null 2>&1 || true
  "${ADB_CMD[@]}" pull /sdcard/ui_audit_dump.xml "$DUMP_DIR/${name}.xml" >/dev/null 2>&1 || true
  "${ADB_CMD[@]}" shell rm -f /sdcard/ui_audit_dump.xml >/dev/null 2>&1 || true

  python3 - "$LEDGER" "$control_id" "$screen" "$name" "$status" "$observed" "$ut_ids_csv" <<'PY'
import json, sys
ledger, cid, screen, name, status, observed, ut_csv = sys.argv[1:]
ut_ids = [u.strip() for u in ut_csv.split(",") if u.strip()]
row = {
    "control_id": cid,
    "screen": screen,
    "config": "phone_en_default_1.0",
    "source": "phone",
    "pre_state": "physical_phone",
    "action": "capture",
    "expected_effect": f"{screen} visible and unclipped on physical device",
    "observed_effect": observed,
    "status": status,
    "screenshot": f"screenshots/phone_en_default_1.0/{name}.png",
    "hierarchy_dump": f"dumps/phone_en_default_1.0/{name}.xml",
    "ut_ids": ut_ids,
}
with open(ledger, "a", encoding="utf-8") as f:
    f.write(json.dumps(row, ensure_ascii=False) + "\n")
PY
}

# Launch Home (ComposeHostActivity) — UT-01
"${ADB_CMD[@]}" shell am start -W -n "${PKG}/com.notcherry.lfm3pocket.ComposeHostActivity" >/dev/null
sleep 2
record_step "home_shell" "Home" "home_loaded" "NEEDS_DEVICE" "Captured Home on $MODEL_INFO (API $API_LEVEL); human visual review pending" "UT-01"

# Launch Chat (MainActivity) — UT-01, UT-02, UT-08
"${ADB_CMD[@]}" shell am start -W -n "${PKG}/com.notcherry.lfm3pocket.MainActivity" >/dev/null
sleep 2
record_step "chat_shell" "Chat" "chat_loaded" "NEEDS_DEVICE" "Captured Chat on $MODEL_INFO (API $API_LEVEL); safe-stop before SMS/calendar/paste" "UT-01,UT-02,UT-08"

# Launch Settings via EXTRA_OPEN_SETTINGS — UT-01, UT-05
"${ADB_CMD[@]}" shell am start -W -n "${PKG}/com.notcherry.lfm3pocket.MainActivity" --ez open_settings true >/dev/null
sleep 2
record_step "settings_list" "Settings" "settings_list" "NEEDS_DEVICE" "Captured Settings list on $MODEL_INFO (API $API_LEVEL)" "UT-01,UT-05"

# Launch History — UT-01, UT-06
"${ADB_CMD[@]}" shell am start -W -n "${PKG}/com.notcherry.lfm3pocket.HistoryActivity" >/dev/null
sleep 2
record_step "history_list" "History" "history_list" "NEEDS_DEVICE" "Captured History on $MODEL_INFO (API $API_LEVEL)" "UT-01,UT-06"

# Pull any in-app ui_audit files if present from previous run, plus logcat
"${ADB_CMD[@]}" pull "/sdcard/Android/data/${PKG}/files/ui_audit/." "$PHONE_DIR/app_audit/" >/dev/null 2>&1 || true
"${ADB_CMD[@]}" logcat -d -v threadtime > "$PHONE_DIR/logcat.txt" 2>&1 || true

# Rebuild gallery combining available artifacts
GALLERY_ARGS=(--out "$OUT_DIR/gallery" --phone "$PHONE_DIR")
[ -f "$OUT_DIR/ui_inventory.json" ] && GALLERY_ARGS+=(--inventory "$OUT_DIR/ui_inventory.json")
[ -f "$OUT_DIR/style_parity_report.json" ] && GALLERY_ARGS+=(--parity "$OUT_DIR/style_parity_report.json")
[ -d "$OUT_DIR/emulator_api35" ] && GALLERY_ARGS+=(--api35 "$OUT_DIR/emulator_api35")
[ -d "$OUT_DIR/emulator_api30" ] && GALLERY_ARGS+=(--api30 "$OUT_DIR/emulator_api30")
python3 "$ROOT/scripts/ui-audit-gallery.py" "${GALLERY_ARGS[@]}"

print_human_checklist
echo ""
echo "Phone audit artifacts saved to: $PHONE_DIR"
