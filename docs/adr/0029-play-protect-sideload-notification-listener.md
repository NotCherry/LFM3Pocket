# ADR 0029 — Omit NotificationListenerService from GitHub sideload APKs

- Status: Accepted
- Date: 2026-11-29
- Related: [ADR 0018](0018-notification-list-opt-in.md), [ADR 0026](0026-android-12-to-17-compatibility-and-permission-gates.md), [`ANDROID_COMPATIBILITY.md`](../ANDROID_COMPATIBILITY.md)

## Context

Dawid reported that Google Play Protect blocks installing the signed `Hanami-v*-arm64-v8a.apk` from GitHub Releases after the install-time scan.

Forensic inspection of `Hanami-v0.23.1-arm64-v8a.apk` showed:

| Check | Result |
| --- | --- |
| `minSdk` / `targetSdk` / `compileSdk` | 26 / 35 / 35 (not a low-targetSdk Play Protect warning) |
| APK Signature Scheme | v2 + v3, not debuggable / not `testOnly` |
| 16 KB ELF `PT_LOAD` + ZIP STORED alignment | Pass (`assert-apk-android-compat.py`) |
| `extractNativeLibs` | `false` |
| FGS types + `FOREGROUND_SERVICE_*` | Present and matched |
| `aapt2 dump badging` | **`provides-component:'notification-listener'`** |

Google documents that Play Protect **enhanced fraud protection** (active in select markets) **automatically hard-blocks** apps installed from internet-sideloading sources (browsers, messaging apps, file managers) when the APK declares any of:

- `NOTIFICATION_LISTENER` / `NotificationListenerService`
- Accessibility service
- `READ_SMS` / `RECEIVE_SMS`

References:

- [Developer Guidance for Google Play Protect Warnings](https://developers.google.com/android/play-protect/warning-dev-guidance) — “App blocked to protect your device”
- [Google Online Security Blog — enhanced fraud protection pilot](https://security.googleblog.com/2024/02/piloting-new-ways-to-protect-Android-users-from%20financial-fraud.html)

Separately, Android 13–15 **Restricted Settings** greys out Notification Access for sideloaded APKs until the user enables “Allow restricted settings” — so even when install succeeds, the listener is hard to enable for GitHub sideload users.

ADR 0026 previously rejected “remove sensitive permissions to appease OEM scanners” for voice/calendar/contacts as a blanket rule. Notification listener is different: it is the **only** declared component that matches Play Protect’s automatic internet-sideload hard-block list, and ADR 0018 already treats it as a non-default, opt-in capability.

## Decision

1. **Omit** `HanamiNotificationListenerService` from `app/src/main/AndroidManifest.xml` in all default CI and GitHub release builds.
2. Keep the Java implementation, unit tests, `list_notifications` tool (fails closed), and a **reference overlay** at `app/src/notificationListener/AndroidManifest.xml` for future store / verified-developer distributions that can tolerate the declaration.
3. Settings shows an unavailable message when the component is not declared (`AndroidPermissionGate.isNotificationListenerComponentDeclared`).
4. CI runs `assert-apk-android-compat.py --forbid-sideload-fraud-triggers` so a regression that re-adds NotificationListener / Accessibility / SMS fails the build.
5. Document per-API install failure modes and a Dawid verify-on-device + Play Protect appeal checklist in [`ANDROID_COMPATIBILITY.md`](../ANDROID_COMPATIBILITY.md).

## Consequences

- GitHub sideload installs no longer declare a Play Protect fraud-trigger component.
- `list_notifications` cannot obtain a live system snapshot in default builds (tool already fails closed without system binding).
- Re-enabling the listener requires merging the reference overlay and accepting Play Protect sideload friction + Restricted Settings unlock (or distributing via Play / a session-based store installer + developer verification).

## Alternatives considered

- **Keep the listener and tell users to tap Install anyway.** Rejected for markets where enhanced fraud protection is a hard block with no Install-anyway path.
- **Ship two APKs (safe + full).** Deferred; doubles release surface and Obtainium filter complexity. Revisit if store distribution needs the listener.
- **Remove VoiceInteraction / RecognitionService too.** Rejected; they are not on Play Protect’s automatic fraud-trigger list and are required for the optional assistant role.
