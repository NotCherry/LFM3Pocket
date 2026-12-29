# Android Compatibility & Sideloading Guide (Android 12–17)

This guide documents Hanami's Android platform support matrix, runtime permission gates, and troubleshooting steps for sideloading APKs on modern Android releases—especially **Xiaomi HyperOS (Android 15–17)**.

For architectural rationale and the phased engineering roadmap, see [ADR 0026](adr/0026-android-12-to-17-compatibility-and-permission-gates.md) and [`docs/plans/android-12-to-17-compatibility-plan.md`](plans/android-12-to-17-compatibility-plan.md).

---

## 1. Platform Support Matrix

| Parameter | Baseline (`<= v0.20.4`) | Current (`main` / Next Release) |
| --- | --- | --- |
| `applicationId` | `dev.notcherry.hanami` | `dev.notcherry.hanami` |
| `minSdk` | `26` (Android 8.0) | `26` |
| `compileSdk` / `targetSdk` | `35` / `35` (Android 15) | `35` / `35` (16 KB hardened; staged `36` → `37`) |
| Phone ABI | `arm64-v8a` (`armv8.2-a+dotprod`, [ADR 0001](adr/0001-arm64-dotprod-and-kv-residency.md) §1–§2) | `arm64-v8a` (dynamic CPU variants, [ADR 0048](adr/0048-dynamic-arm64-cpu-variants.md) / [ADR 0053](adr/0053-targeted-arm64-release-apks.md)) |
| Native 16 KB page-size compliance | Gap (`v0.20.4`: 3 `.so` libs 4 KB aligned; `useLegacyPackaging true`) | **Full 16 KB ELF + ZIP alignment** (`useLegacyPackaging false`, NDK/Rust 16 KB flags, `onnxruntime-android:1.23.2`, CI-gated) |
| APK Signature Schemes | v2 only (`v3=false`) | **v2 + v3** (CI-gated on signed releases) |

---

## 2. Permission & Capability Gate Reference

Hanami is offline-first: core local chat with a user-imported GGUF model requires **no runtime permissions**. Every sensitive permission is opt-in and gated by Android API level:

| Permission / Capability | First Enforced | Used By | Behavior When Denied |
| --- | --- | --- | --- |
| `POST_NOTIFICATIONS` | Android 13 (API 33) | Persistent model-residency notification, download progress, local reminders (`set_reminder`) | Chat continues in foreground; shade controls and reminders warn that notifications are disabled. |
| `RECORD_AUDIO` | Android 6+ (API 23) / FGS mic gate API 34+ | In-app tap-to-record and hands-free voice (system assistant and shade Talk; `ModelRuntimeService` mic FGS during a listen window) | Voice capture unavailable; text chat and `SPECIAL_USE` model residency unaffected. |
| `CAMERA` (`required="false"`) | Android 6+ (API 23) | In-app photo capture (`CameraCaptureActivity`) | Photo picker / SAF image import remains available. |
| `READ_CALENDAR` / `WRITE_CALENDAR` | Android 6+ (API 23) | Calendar tools (`list_events`, `create_event`, `update_event`, `delete_event`) | Calendar tools fail closed; writes also require a Settings-picked writable calendar ([ADR 0014](adr/0014-calendar-tools-picked-calendar.md)). |
| `READ_CONTACTS` | Android 6+ (API 23) / CP2 strict SQL API 37+ | Offline `lookup_contact` tool (`AndroidContactsGateway`) | Lookup fails closed without querying `ContactsContract`. |
| `BIND_NOTIFICATION_LISTENER_SERVICE` *(omitted from default GitHub / CI APKs; overlay-only per [ADR 0029](adr/0029-play-protect-sideload-notification-listener.md))* | Special access (Play Protect fraud-protection hard-block on internet sideloads; Android 13+ **Restricted Settings**) | Opt-in `list_notifications` ([ADR 0018](adr/0018-notification-list-opt-in.md)) | Unavailable in stock GitHub APKs (`NOTIFICATION_LISTENER_NOT_IN_BUILD`); in custom overlay builds, off by default and requires master toggle + non-empty allowlist + system Notification Access. |
| `BIND_VOICE_INTERACTION` / `BIND_RECOGNITION_SERVICE` | System Assistant role | Optional default assistant entry (`AssistEntryActivity`) | App remains fully usable via launcher icon and share targets. |
| `FOREGROUND_SERVICE_*` (`specialUse`, `mediaPlayback`, `microphone`, `dataSync`) + `RUN_USER_INITIATED_JOBS` | Android 14 (API 34) / `dataSync` 6h timeout API 35+ | Background model residency (`ModelRuntimeService`) & model downloads (`ModelDownloadJobService` UIDT on API 34+) | Refused FGS promotions degrade gracefully to foreground-only operation. |
| `ACCESS_LOCAL_NETWORK` *(planned for `targetSdk 37`)* | Android 17 (API 37) | Wi-Fi Log Viewer (`LanDiagnosticsServer`), LAN MCP servers (`192.168.x.x` / `10.x.x.x` / `.local`), LAN SearXNG | `127.0.0.1` loopback (e.g., on-device Termux MCP) continues to work without this permission; LAN features prompt with rationale and degrade cleanly if denied. |

---

## 3. Troubleshooting APK Install Failures on Xiaomi HyperOS & Android 15–17

If a tester sees **"App not installed"**, **"Package conflicts"**, or **"Unsafe app blocked"** on a Xiaomi phone (HyperOS 2/3/4 on Android 15–17), check these causes in order:

### Cause A — 16 KB Memory Page Size Device (Android 15–17 Flagships)
Many Android 15–17 flagships (including recent Snapdragon 8 Elite Xiaomi devices) run a 16 KB kernel page size or enforce 16 KB native-library checks.
- **Check on device (via ADB):**
  ```bash
  adb shell getconf PAGESIZE
  ```
  - `4096` = 4 KB kernel; `16384` = 16 KB kernel.
- **Status:** Releases up to `v0.20.4` contain three 4 KB-aligned `.so` files (`liblfm3pocket.so`, `libhanami_dizione.so`, `libonnxruntime4j_jni.so`) and `useLegacyPackaging true`. Wait for the Phase 1 16 KB-aligned release (tracked by [ADR 0026](adr/0026-android-12-to-17-compatibility-and-permission-gates.md)).

### Cause B — Wrong APK Flavor or Signing Key Conflict
1. **Verify the APK asset name:** Phone installs **must** use `Hanami-v<version>-arm64-v8a.apk` from [GitHub Releases](https://github.com/NotCherry/LFM3Pocket/releases) — **not** the `x86_64` `smoke` emulator APK and **not** an unsigned build.
2. **Signature mismatch:** Android refuses to install a signed `v*` release over a previously installed debug APK (`Hanami-latest-arm64-debug.apk`) or unsigned build with the same `dev.notcherry.hanami` package ID.
   - **Fix:** Uninstall the previous `Hanami` app first (Settings → Apps → Hanami → Uninstall), then install the signed release APK.

### Cause C — Google Play Protect enhanced fraud protection (NotificationListener)
Play Protect’s **enhanced fraud protection** (select markets) **hard-blocks** APKs installed from internet-sideloading sources (browser, messaging app, file manager) when the APK declares **NotificationListener**, **Accessibility**, or **SMS** permissions/components. Prompt text is typically: *“This app can request access to sensitive data…”* / *“App blocked to protect your device.”*

- **Root cause in Hanami ≤ v0.23.1:** `aapt2 dump badging` reported `provides-component:'notification-listener'` because `HanamiNotificationListenerService` was declared in the main manifest ([ADR 0029](adr/0029-play-protect-sideload-notification-listener.md)).
- **Fix (this release line):** default GitHub / CI APKs **omit** `NotificationListenerService`. CI enforces `--forbid-sideload-fraud-triggers`.
- **Docs:** [Play Protect developer guidance](https://developers.google.com/android/play-protect/warning-dev-guidance), [fraud-protection pilot](https://security.googleblog.com/2024/02/piloting-new-ways-to-protect-Android-users-from%20financial-fraud.html).

### Cause D — Xiaomi HyperOS Security Scan / generic Play Protect warnings
Xiaomi's Package Installer (HyperOS Security Center / GetApps) and generic Play Protect “unknown app” scans can still warn on sideloaded APKs with voice / mic / contacts / calendar capabilities even after NotificationListener is removed.
- **On-device install:**
  1. Ensure **Install unknown apps** is enabled for the browser / file manager / Obtainium used to open the APK.
  2. When Play Protect shows *"App scan recommended"* or *"App not recognized"*, complete the scan; if it offers **Install anyway**, do so only after verifying the APK SHA-256 against the release `.sha256` file.
  3. On HyperOS, if the Xiaomi Security installer silently aborts, try installing via **Obtainium** or `adb install` (note: HyperOS requires enabling **USB debugging** *and* **Install via USB** in Developer Options; otherwise ADB fails with `INSTALL_FAILED_USER_RESTRICTED`).

### Cause E — Android 17 "Apps from Unverified Developers" Sideloading Gate
Starting with Android 17 (and late-2026 Developer Verification rollouts), direct sideloading of APKs whose signing key is not registered in Google's Android Developer Verification program may be blocked by default in the system installer.
- **Workarounds on Android 17:**
  - **ADB install:** `adb install Hanami-v<version>-arm64-v8a.apk` bypasses the consumer sideloading gate for development/testing.
  - **On-device advanced flow:** Settings → System → Developer options → **Apps from Unverified Developers** (requires PIN/biometric confirmation, reboot, and Android 17's 24-hour cooldown before selecting *Allow temporarily* or *Allow indefinitely*).

### Cause F — Android 13–17 "Restricted Settings" (After Install, listener builds only)
Builds that still declare `NotificationListenerService` (non-default overlay) remain blocked from enabling **Notification Access** on sideloaded installs until Restricted Settings are allowed.
- **Fix:** Open **Settings → Apps → Hanami → ⋮ (top-right menu) → Allow restricted settings**, authenticate, and then enable Notification Access for Hanami.
- Default GitHub APKs omit the listener, so this gate does not apply to stock releases.

---

## 3b. Root causes by Android version (API 33–37)

| Android | API | Install / Play Protect | Runtime notes for Hanami |
| --- | ---: | --- | --- |
| **13** | 33 | Play Protect may warn on unknown sideloads; enhanced fraud protection hard-blocks NLS/SMS/Accessibility sideloads in select markets. `targetSdk` must be ≥ 31 to avoid “built for older Android” warnings. | `POST_NOTIFICATIONS` runtime; Restricted Settings for NLS (listener builds); `RECEIVER_NOT_EXPORTED` for dynamic receivers. |
| **14** | 34 | Same fraud-protection hard-block for NLS sideloads. Platform also **rejects installs with `targetSdk < 23`** (N/A for Hanami `targetSdk 35`). | FGS must declare `foregroundServiceType` + matching `FOREGROUND_SERVICE_*` permissions (already wired for `specialUse\|mediaPlayback\|microphone` + WorkManager `dataSync`). |
| **15** | 35 | Fraud-protection hard-block for NLS sideloads; 16 KB page-size devices reject misaligned native libs; Restricted Settings expanded. | 16 KB ELF+ZIP required (`useLegacyPackaging false`); `dataSync` FGS 6h timeout; edge-to-edge. |
| **16** | 36 | Same as 15 for Play Protect fraud triggers; 16 KB compatibility dialog for non-compliant apps. | Predictive back default; JobScheduler quota hardening. Hanami stays on `targetSdk 35` (Stage A) until Stage B. |
| **17** | 37 | Same Play Protect fraud triggers + **Unverified Developers** sideload gate for consumer installers. | Future `ACCESS_LOCAL_NETWORK` when `targetSdk 37`; memory limiter (`MemoryLimiter:AnonSwap`). |

**Verified in CI / lab for this change:** APK packaging + signing + fraud-trigger absence via `aapt2`/`apksigner`/`assert-apk-android-compat.py`. **Not verifiable in CI:** live Google Play Protect cloud scan / market-specific hard-block UI (requires a physical device with Play services in an affected market).

---

## 3c. Dawid verify-on-device checklist (Play Protect)

1. Download `Hanami-v<version>-arm64-v8a.apk` **and** the matching `.sha256` from [GitHub Releases](https://github.com/NotCherry/LFM3Pocket/releases).
2. Verify: `sha256sum -c Hanami-v<version>-arm64-v8a.apk.sha256`.
3. Optional local static checks (SDK build-tools):
   ```bash
   aapt2 dump badging Hanami-v*.apk | grep -E "provides-component|notification-listener|targetSdk|package:"
   # Expect: NO provides-component:'notification-listener'
   apksigner verify --verbose Hanami-v*.apk   # Expect: v2=true, v3=true
   zipalign -c -P 16 -v 4 Hanami-v*.apk      # Expect: Verification succesful
   ```
4. Uninstall any prior `dev.notcherry.hanami` (debug/unsigned) to avoid signature mismatch.
5. Install via the same path that previously failed (browser / Files). If Play Protect still blocks after this fix:
   - Note the **exact dialog title + body**.
   - Capture `adb install -r Hanami-v*.apk` output (ADB often bypasses the consumer installer path).
   - Try **Obtainium** (session PackageInstaller API).
6. If a heuristic block remains (no NotificationListener in badging), submit a **Play Protect appeal**:
   - Open [Play Protect developer guidance → Appeals](https://developers.google.com/android/play-protect/warning-dev-guidance)
   - Use **File a Play Protect appeal**, attach the APK SHA-256, applicationId `dev.notcherry.hanami`, signing cert SHA-256, and a short description that Hanami is an offline-first open-source assistant (MIT) with no SMS/Accessibility/NotificationListener in the GitHub APK.
7. On Android 17, if the system blocks “unverified developer” installs, use ADB or Developer options → Apps from Unverified Developers (Cause E).

---

## 4. Capturing an Exact Install Failure Code for Bug Reports

Generic `"App not installed"` dialogs hide the true `PackageManager` failure code. When reporting an install failure (using the **Device / Install compatibility** GitHub issue template), capture the exact reason via ADB if a computer is available:

```bash
adb shell getprop ro.product.manufacturer
adb shell getprop ro.product.model
adb shell getprop ro.build.version.release
adb shell getprop ro.build.version.sdk
adb shell getprop ro.product.cpu.abilist
adb shell getconf PAGESIZE
adb install -r Hanami-v<version>-arm64-v8a.apk
```

Include the exact `Failure [INSTALL_...]` line (for example `INSTALL_FAILED_NO_MATCHING_ABIS`, `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, `INSTALL_FAILED_USER_RESTRICTED`, `INSTALL_PARSE_FAILED_NO_CERTIFICATES`, or `INSTALL_FAILED_INVALID_APK`) in the GitHub issue.
