# Releasing Hanami

Hanami is the app name. It runs Liquid AI LFM3 models. The GitHub repository is still `NotCherry/LFM3Pocket`. This document covers signed GitHub releases, Obtainium, IzzyOnDroid, and a main F-Droid submission. It does not create or store a signing key.

## Version from the tag

Stable releases are published **only** by the manual `release-stable.yml` workflow (inputs `version`, `ref`, `tested_on_device`); pushes to `main` and tag pushes no longer publish anything. Untested builds come from `nightly.yml` (see README, "Release channels"). `ReleaseVersion` sets:

- `versionName` = `MAJOR.MINOR.PATCH` (the leading `v` is dropped)
- `versionCode` = `MAJOR * 1000000 + MINOR * 1000 + PATCH`

Examples: `v0.1.0` → `0.1.0` / `1000`, `v1.2.3` → `1.2.3` / `1002003`. A later semver tag always has a higher `versionCode`. Tags such as `v1.2.3-rc.1` fail the build on purpose.

### Nightly versioning

Nightly uses `applicationId` `dev.notcherry.hanami.nightly` (Gradle `-Phanami.nightly=true`), label "Hanami Nightly", `versionName` `<latest stable>-nightly.<YYYYMMDD>.<sha7>` and `versionCode` = `(days since 2024-01-01 UTC) * 1440 + minute-of-day`, which strictly rises per run (same-day re-runs included) and cannot collide with stable because the application ids differ. Same signing keystore as stable (`HANAMI_*` secrets); the build fails if they are missing.

### Former automatic bump on `main` (historical; no longer triggered)

`.github/scripts/next-hanami-version.py` looks at commits since the latest `v*` tag:

| Signal | Bump |
| --- | --- |
| No `v*` tag yet | Always `v0.1.0` |
| Default | patch (`v0.1.0` → `v0.1.1`) |
| `feat:` / `feat(scope):` | minor |
| `type!:` or a `BREAKING CHANGE:` footer | major |
| `[release patch\|minor\|major]` in a subject | that bump (overrides conventional commits in the same range) |
| `release-as: vX.Y.Z` on its own line | that exact tag |

Docs-only merges (`docs/**` and `*.md`) do not start the release workflow. The tag is created with `GITHUB_TOKEN` inside the same workflow that builds the APK, so the tag push does not start a second run.

Untagged builds, including local debug builds, use `0.1.0` / `1000`. The Java/Kotlin package stays `com.notcherry.lfm3pocket`. The install id is `dev.notcherry.hanami`.

### Existing installs

Android will not upgrade `com.notcherry.lfm3pocket` to `dev.notcherry.hanami`. They are different apps. The old app keeps its private models and history until it is uninstalled. Data does not move. Users who want only Hanami install the new APK and remove the old app themselves.

## GitHub Actions signing secrets

The workflow `.github/workflows/release.yml` signs the tag build. Create these repository secrets (Settings → Secrets and variables → Actions). Do not commit a keystore, a password, or a base64 key.

| Secret | Contents |
| --- | --- |
| `HANAMI_KEYSTORE_BASE64` | Base64 of the release keystore (JKS or PKCS12). `base64 -w0 hanami-release.keystore` |
| `HANAMI_STORE_PASSWORD` | Keystore password |
| `HANAMI_KEY_ALIAS` | Key alias inside that keystore |
| `HANAMI_KEY_PASSWORD` | Password for that alias |

Generate the key on a machine you control, for example:

```bash
keytool -genkeypair -v -keystore hanami-release.keystore -alias hanami \
  -keyalg RSA -keysize 4096 -validity 10000
```

Keep a backup of the keystore outside the repository. Losing it means every later GitHub APK is a different signer, and Android will refuse to upgrade. The workflow decodes the secret into a temp file and passes it as `HANAMI_KEYSTORE_FILE`.

If any of the four secrets is missing, the auto-release (and a versioned tag build) still publishes. The APK is **unsigned**, the release body says so, and the Actions job stays green so `main` is not red for missing keys. Do not create signing keys in this repository. F-Droid's buildserver also builds unsigned and signs with its own key.

## What the release workflow publishes

On each non-docs push to `main` (and on a manual `v*` tag):

1. Runs JVM unit tests (`:app:testSmokeDebugUnitTest`) and release helper self-tests before creating any version tag.
2. Checks out the pinned llama.cpp revision from `vendor/LLAMA_CPP_COMMIT`, voca, and Cactus Whistle runtime, and builds the `phone` release flavor (`arm64-v8a` only), native code included.
3. Sets `versionName` / `versionCode` from the tag.
4. Signs the APK when the four secrets are present and checks the signature with `apksigner`, plus verifies dizione JNI and Cactus runtime packaging. Otherwise attaches an unsigned APK and notes that in the release body.
5. Pushes the annotated `v*` tag (after all 4 target APK builds and verification gates pass; see [ADR 0053](adr/0053-targeted-arm64-release-apks.md)), writes a changelog from commit subjects since the previous `vMAJOR.MINOR.PATCH` tag (or the latest 30 subjects if there is no previous tag), and publishes a GitHub Release with **4 target ARM64 APKs** (plus `.sha256` for each):
   - `Hanami-v<versionName>-arm64-v8a.apk` — **Universal** (all 3 curated CPU variants `armv8.6_1` + `8.2_2` + `8.0_1` + KleidiAI + opt-in lazy Vulkan & Adreno OpenCL; recommended / Obtainium default)
   - `Hanami-v<versionName>-arm64-v8.6-i8mm-gpu.apk` — **Flagship + GPU** (`armv8.6_1` i8mm + `8.0_1` safety fallback + KleidiAI + opt-in lazy Vulkan & Adreno OpenCL for POCO X8 Pro Max, Snapdragon 8 Gen 1–3 / 8 Elite, Dimensity 8xxx/9xxx)
   - `Hanami-v<versionName>-arm64-v8a-cpu.apk` — **Lean Universal CPU-only** (all 3 curated CPU variants + KleidiAI, without GPU plugins)
   - `Hanami-v<versionName>-arm64-v8.2-dotprod.apk` — **Midrange CPU-only** (`armv8.2_2` fp16+dotprod + `8.0_1` safety fallback + KleidiAI, without GPU plugins; smallest APK for RMX2170 / SD 720G / SD 845–865)
   - **Choosing the right build:** Open **Settings → Diagnostics** to inspect your device's active `cpu_backend=...` and `hasI8mm`. Targeted APKs (`arm64-v8.6-i8mm-gpu` and `arm64-v8.2-dotprod`) omit unselected fast CPU variants (`8.2_2` or `8.6_1`) so installing the flagship build on a non-`i8mm` device will fall back to slower baseline `android_armv8.0_1` NEON instead of `8.2_2`. When unsure, use the universal `arm64-v8a` APK.
6. Prunes older published GitHub Releases via `.github/scripts/prune-old-releases.py` so only the newest 5 remain. Drafts are never deleted. The rolling `latest` pre-release counts toward those five unless that dispatch protects it. All git tags are kept so version numbering stays monotonic.

`workflow_dispatch` without a tag still rebuilds the rolling `latest` debug APK. That path is manual so a normal `main` merge does not build twice.

Obtainium matches these names stably (the only changing piece is the version). Ignore pre-releases and choose one APK filter regex:

```text
Hanami-v.*-arm64-v8a\.apk
```

Or for target-specific builds:
- Lean CPU-only: `Hanami-v.*-arm64-v8a-cpu\.apk`
- Flagship ARMv8.6+i8mm+GPU: `Hanami-v.*-arm64-v8\.6-i8mm-gpu\.apk`
- Midrange ARMv8.2+dotprod CPU-only: `Hanami-v.*-arm64-v8\.2-dotprod\.apk`

The rolling `latest` pre-release is still a debug APK named `Hanami-latest-arm64-debug.apk`. It does not match that filter.

```bash
git tag v0.1.0
git push origin v0.1.0
```

Fastlane changelog files live at `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`. Add the next file in the commit you tag (`1000.txt` is `v0.1.0`). The GitHub Release notes are generated from git history and are separate from that file.

## Obtainium

1. Install [Obtainium](https://github.com/ImranR98/Obtainium).
2. Add app → GitHub → `NotCherry/LFM3Pocket`.
3. Turn off "Include prereleases" if you only want signed tags.
4. Set the APK filter regex to `Hanami-v.*-arm64-v8a\.apk`.
5. The package shown after install is `dev.notcherry.hanami`.

If the GitHub repository is renamed, edit the Obtainium source URL. GitHub redirects old release URLs, but Obtainium stores the owner/name you entered.

## IzzyOnDroid

IzzyOnDroid redistributes the signed GitHub Release APK. It does not rebuild from source, so the signature matches Obtainium and GitHub.

1. Publish at least one signed `v*` release first.
2. Confirm the app is MIT-licensed, has no tracking, and the APK does not embed model weights.
3. Open an inclusion request at the [IzzyOnDroid repo](https://gitlab.com/IzzyOnDroid/repo) (issue or merge request). Point at `https://github.com/NotCherry/LFM3Pocket/releases` and the asset pattern `Hanami-v<version>-arm64-v8a.apk`.
4. Give them `dev.notcherry.hanami`, the MIT license, and a note that LFM3 names the models, not the app.
5. Keep the same signing key. A new key looks like a different app to their updater.

## F-Droid

Main F-Droid rebuilds from source and signs with its own key. A phone that has the GitHub-signed Hanami cannot upgrade to the F-Droid build, or the reverse, without uninstalling. That is separate from the applicationId change above.

Draft metadata: [`docs/fdroid/dev.notcherry.hanami.yml`](fdroid/dev.notcherry.hanami.yml). Localized text and changelogs: `fastlane/metadata/android/en-US/`.

1. Tag the commit you want built. Replace `PLACEHOLDER_FIRST_HANAMI_TAG` in the draft with that tag. Set `versionName` / `versionCode` with the formula above. The placeholder is not a real commit.
2. Fork [fdroiddata](https://gitlab.com/fdroid/fdroiddata) and add `metadata/dev.notcherry.hanami.yml` from the draft.
3. Fastlane files in this repo are picked up from the tagged source. `fastlane/metadata/android/en-US/images/phoneScreenshots/` has two Stillwater frames (home and about) drawn with the app's fonts and colors. They are placeholders: on this machine the API 30 emulator ran the app (UI Automator read "Hanami" and "About offline mode") but every framebuffer capture was black, including guest-GPU and windowed runs. Replace those PNGs with phone captures before an F-Droid submission.
4. Open a merge request. The inclusion policy is [f-droid.org/docs/Inclusion_Policy](https://f-droid.org/docs/Inclusion_Policy/). Expect a reviewer to adjust `prebuild` / `sudo` to the current buildserver image. The first native build can take a long time (`timeout` in the draft is 3 hours).
5. `AutoUpdateMode` and `UpdateCheckMode` are `None` because `versionCode` is not a literal in `build.gradle`. A tag scanner that only greps the file would publish the untagged fallback. After the recipe is green, a maintainer can add builds by hand, or teach the check to apply `major*1000000+minor*1000+patch`.

The `phone` flavor is the one F-Droid should build. It is `arm64-v8a` only. `smoke` is the x86_64 emulator flavor and `deviceCheck` is a side-by-side probe id (`dev.notcherry.hanami.devicecheck`).

### License

`LICENSE` is MIT. The copyright line still says "LFM3 Pocket contributors". That is the existing license, not a new one. Bundled Inter, JetBrains Mono, and Noto Serif Display are SIL OFL 1.1 (`licenses/fonts/`). llama.cpp `b12927` is MIT. Phone ARM64 builds statically link pinned Arm KleidiAI micro-kernels under Apache-2.0 (`licenses/kleidiai/`) and GitHub builds also redistribute the pinned Cactus runtime under Apache-2.0 (`licenses/cactus/`). Model weights are not shipped and stay under Liquid AI's model license (Whistle weights, when the user downloads them, are Apache-2.0).

### Dependency audit

Runtime libraries are AndroidX (CameraX, Room, DataStore, Compose, Navigation, Activity), Kotlin, and kotlinx-serialization. JUnit and UI Automator are test-only. There is no Firebase, no Google Play Services client, and no Play Billing. The `google()` Maven repository is used to resolve AndroidX. The CI emulator image `google_apis` is a test runner image, not an app dependency.

Native code is llama.cpp, built with `GGML_NATIVE=OFF`, `GGML_OPENMP=OFF`, `LLAMA_CURL=OFF`, and (on `arm64-v8a`) `GGML_BACKEND_DL=ON` with three curated dynamic CPU backend variants (`android_armv8.6_1` `i8mm`, `android_armv8.2_2` `fp16+dotprod`, and `android_armv8.0_1` NEON baseline; `android_armv9.0_1` and `android_armv9.2_1`/`9.2_2` excluded per [ADR 0048](adr/0048-dynamic-arm64-cpu-variants.md)) plus offline-vendored Arm KleidiAI `v1.32.0` (`GGML_CPU_KLEIDIAI=ON` via `FETCHCONTENT_SOURCE_DIR_KLEIDIAI`, zero CMake network access; dispatches `DOTPROD`/`I8MM`/`SME`/`SME2` at runtime; see [ADR 0049](adr/0049-offline-arm-kleidiai.md)). GitHub phone ARM64 builds also package the opt-in `libggml-vulkan.so` dynamic GPU backend plugin (`HANAMI_GGML_VULKAN=ON`, default OFF at runtime with lazy `dlopen` and automatic CPU fallback; see [ADR 0051](adr/0051-opt-in-vulkan-gpu-backend.md)). CMake appends `-O3` for Debug APKs without wiping NDK flags or forcing `-DNDEBUG` (see [ADR 0001](adr/0001-arm64-dotprod-and-kv-residency.md)). The only prebuilt binary in the pinned llama.cpp tree is `examples/llama.android/gradle/wrapper/gradle-wrapper.jar` (not built; deleted in the fdroiddata draft), and `scripts/fetch-kleidiai.sh` strips KleidiAI's unused `third_party/*.zip` test archives before unpacking.

### Reproducible native build

These are the reasons a GitHub APK and an F-Droid APK will not be byte-for-byte identical, even before the different signature:

- llama.cpp is not vendored. The build fetches the commit pinned in `vendor/LLAMA_CPP_COMMIT` (currently `76500211950d5337bc5750df4dd98e8584ed1384`, from `b12927`) via `scripts/fetch-llama.sh`. A moved tag cannot change the binary. F-Droid should keep that checkout.
- Arm KleidiAI is built from source via `scripts/fetch-kleidiai.sh` (tag pin `vendor/KLEIDIAI_TAG`, SHA-256 `vendor/KLEIDIAI_SHA256`), stripping unused `third_party/*.zip` test archives before unpacking into `third_party/kleidiai/`. Release and phone ARM64 CI pass `HANAMI_REQUIRE_KLEIDIAI=ON` and verify `CPU_KLEIDIAI` in `libggml-cpu-android_armv8.2_2.so` / `8.6_1.so` via `.github/scripts/assert-cpu-variants-in-apk.py --require-kleidiai`. Apache-2.0 `KLEIDIAI-NOTICE.md` and `KLEIDIAI-Apache-2.0.txt` ship from `licenses/kleidiai/` (Gradle assets srcDir). The F-Droid draft `docs/fdroid/dev.notcherry.hanami.yml` also runs `bash ../scripts/fetch-kleidiai.sh` in `prebuild` so F-Droid builds get KleidiAI from audited source. Note: if `fetch-kleidiai.sh` is run after an earlier Gradle CMake configure, clean `app/.cxx` (`gradle :app:clean`) so CMake picks up `third_party/kleidiai`.
- Opt-in Vulkan backend (`libggml-vulkan.so`, [ADR 0051](adr/0051-opt-in-vulkan-gpu-backend.md)): Release and phone ARM64 CI fetch SHA-256-pinned Khronos `Vulkan-Headers`, `Vulkan-Hpp`, and `SPIRV-Headers` (`vendor/VULKAN_HEADERS_TAG`, `vendor/SPIRV_HEADERS_TAG`, `vendor/VULKAN_HEADERS_SHA256`) via `scripts/fetch-vulkan-headers.sh`, install host `glslc`, set `HANAMI_GGML_VULKAN=ON` and `HANAMI_REQUIRE_PINNED_VULKAN_HEADERS=ON`, and verify the plugin via `.github/scripts/assert-cpu-variants-in-apk.py --require-vulkan` (which also enforces zero eager `DT_NEEDED` on `libvulkan.so` or `libggml-vulkan.so` in `liblfm3pocket.so`). F-Droid builds leave `HANAMI_GGML_VULKAN=OFF` by default so the draft recipe stays minimal on Debian buildservers, and Settings automatically hides unavailable GPU backend options in CPU-only builds.
- Opt-in Qualcomm Adreno OpenCL backend (`libggml-opencl.so`, [ADR 0052](adr/0052-opt-in-adreno-opencl-backend.md)): Release and phone ARM64 CI fetch SHA-256-pinned Khronos `OpenCL-Headers` and `OpenCL-ICD-Loader` (`vendor/OPENCL_TAG`, `vendor/OPENCL_SHA256`) via `scripts/fetch-opencl.sh`, build `OpenCL-ICD-Loader` strictly as an unpackaged build-time link stub, set `HANAMI_GGML_OPENCL=ON`, `HANAMI_REQUIRE_PINNED_OPENCL=ON`, and `GGML_OPENCL_USE_ADRENO_BIN_KERNELS=OFF` (no proprietary Qualcomm binary kernels), and verify via `.github/scripts/assert-cpu-variants-in-apk.py --require-opencl` that `libggml-opencl.so` is present with unversioned `DT_NEEDED`, `libOpenCL.so` is never packaged into the APK, and `liblfm3pocket.so` has zero eager OpenCL linkage. F-Droid builds leave `HANAMI_GGML_OPENCL=OFF` by default.
- Cactus Whistle STT runtime is not vendored. Release and phone ARM64 CI run `scripts/fetch-cactus.sh` (release pin `vendor/CACTUS_RELEASE`, HF commit `vendor/CACTUS_HF_REVISION`, checksums `vendor/CACTUS_ANDROID_ARM64.sha256`) and set `HANAMI_REQUIRE_CACTUS=ON`. The packaged APK is checked for linked `cactus_load` / `cactus_transcribe` symbols via `.github/scripts/assert-cactus-runtime-in-apk.py` (`nm -D --defined-only`). Apache-2.0 `NOTICE.md` and `Apache-2.0.txt` ship in the APK from `licenses/cactus/` (Gradle assets srcDir).
- F-Droid main will not accept a prebuilt `libcactus.a`. The draft recipe `docs/fdroid/dev.notcherry.hanami.yml` does not run `fetch-cactus.sh` and leaves `HANAMI_REQUIRE_CACTUS` off, so an F-Droid build ships the Whistle JNI stub (Settings reports runtime unavailable). A future srclib that builds Cactus from source would be needed for a non-stub F-Droid package.
- NDK `29.0.14206865` (r29) and CMake `3.22.1` are pinned. A different NDK produces different codegen.
- `GGML_NATIVE=OFF` is required. Leaving it on enables `-march=native` and the APK only runs on the builder's CPU.
- Release `.so` files still embed a GNU build-id and the builder's absolute paths in debug info unless `-Wl,--build-id=none` and `-ffile-prefix-map` are added. This project does not add those flags yet, so native objects are not reproducible across machines.
- `useLegacyPackaging false` stores JNI libraries uncompressed and 16 KB ZIP-aligned (`extractNativeLibs="false"`), with 16 KB ELF `PT_LOAD` alignment (`-Wl,-z,max-page-size=16384`, `onnxruntime-android:1.23.2`) and dual v2+v3 signing enforced by `.github/scripts/assert-apk-android-compat.py` ([ADR 0026](adr/0026-android-12-to-17-compatibility-and-permission-gates.md)). Release gates also pass `--forbid-sideload-fraud-triggers` so NotificationListener / Accessibility / SMS cannot regress into GitHub sideload APKs ([ADR 0029](adr/0029-play-protect-sideload-notification-listener.md)). AGP's ZIP alignment and `SOURCE_DATE_EPOCH` still have to match for bit-identical builds. For Xiaomi HyperOS, Play Protect, and Android 15–17 sideloading troubleshooting, see [`ANDROID_COMPATIBILITY.md`](ANDROID_COMPATIBILITY.md).
- F-Droid signs with its key. Signature blocks alone make the APK bytes differ from the GitHub artifact. Compare unsigned APKs if you chase reproducibility.

No custom launcher icon is checked in. The system default icon is used until one is added.
