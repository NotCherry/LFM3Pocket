# ADR 0060 — Optional tstt C99 offline speech-to-text

- Status: Accepted
- Date: 2026-12-08
- Related: [#401](https://github.com/NotCherry/LFM3Pocket/pull/401), [ADR 0006](0006-voice-actions-loop.md), [ADR 0021](0021-optional-cactus-whistle-stt.md), [ADR 0022](0022-background-model-downloads.md), [ADR 0043](0043-release-parity-static-gates.md), [ADR 0053](0053-targeted-arm64-release-apks.md), [ADR 0056](0056-model-library-projector-pool-and-startup-default.md), [spelabs-ai/tstt](https://github.com/spelabs-ai/tstt)

## Context

Hands-free commands default to one LFM3-Omni audio pass on the loaded model ([ADR 0006](0006-voice-actions-loop.md)). That pass stays the product default. It spends a multimodal decode on the main weights for every utterance.

[Cactus Whistle](0021-optional-cactus-whistle-stt.md) is already an optional on-device speech-to-text backend. On arm64 its runtime executes only when the CPU advertises DOTPROD, so an ARMv8.0 phone cannot use it. Whistle also stays a separate native stack with its own weights.

[tstt](https://github.com/spelabs-ai/tstt) is a plain C99 speech-to-text engine (MIT) with runtime SIMD dispatch and memory-mapped `.tstt` weights. The pinned models are NVIDIA's, English-only, and CC-BY-4.0. The voice loop already authorizes tools and confirms them before they run. Turning speech into text must not bypass either rule.

The app needs a third speech-input choice that does not require DOTPROD, does not ship weights in the install, and does not replace Omni or Whistle.

## Decision

1. **Backend** — tstt is an optional, opt-in speech-to-text input. LFM3-Omni audio stays the default. Cactus Whistle stays an optional backend ([ADR 0021](0021-optional-cactus-whistle-stt.md)). When tstt is selected, the transcript enters the existing text pipeline. Tool authorization and confirmation stay as in [ADR 0006](0006-voice-actions-loop.md).
2. **Weights** — Not in the APK and not in the repository. The user obtains a `.tstt` file in one of two ways, both stored in app-private storage:
   - an explicit, user-initiated in-app download of a pinned Tiny or Accurate tier from the pinned upstream release, kept only after SHA-256 verification;
   - a file the user selects, copied into that private storage and kept apart from the managed download files.

   The app never downloads a model on its own. Scheduling, metered confirmation, cancel, and free-space checks are the shared download path in [ADR 0022](0022-background-model-downloads.md). **Remove** clears the selection and deletes both the managed downloads and the selected imported copy. That matches removal of an app-private model copy ([ADR 0056](0056-model-library-projector-pool-and-startup-default.md)). A selected import must not share a name or path with a managed download: an unverified file must not replace a checksum-verified tier, and a completion marker must not treat it as that download. A failed import must not delete a file that was already stored. Completing one managed tier removes the other managed tier so a switch does not leave both downloads on disk.
3. **Runtime** — Engine sources are not committed to git. The pin is a release tag plus SHA-256 (`vendor/TSTT_TAG`, `vendor/TSTT_SHA256`), fetched by `scripts/fetch-tstt.sh` before configure. Phone ARM64 release and CI builds require that source and statically link it into the existing native library. A packaging check fails those APKs when the runtime is absent ([ADR 0053](0053-targeted-arm64-release-apks.md)). A build without the fetched source still compiles and reports the backend unavailable. On arm64 the linked engine includes a baseline kernel that does not require DOTPROD, and selects DOTPROD or FP16 kernels at load when the CPU has them. The weight file is memory-mapped from app-private storage and validated at load.
4. **Privacy** — No audio or transcript is uploaded. There is no cloud speech-to-text fallback. After the weights are on device, transcription needs no network.
5. **Scope and Settings** — The pinned Tiny and Accurate tiers are English-only. A wider set waits on upstream models and updated copy. This does not change Whistle's English-only product scope ([ADR 0021](0021-optional-cactus-whistle-stt.md)). Settings labels, status, and help ship in English and Polish. The three speech-input choices are one in-page row with the same large-font stacking and minimum touch target as other Settings rows. The Settings help text is the attribution for the NVIDIA weights.

This extends the pinned-download pattern in [ADR 0021](0021-optional-cactus-whistle-stt.md) and [ADR 0022](0022-background-model-downloads.md): optional weights, a pinned upstream revision, SHA-256 before the file is kept, and app-private storage. The engine pin uses the same fetch-and-checksum approach as the other native dependencies.

## Consequences

- A third optional speech-input backend. Omni remains the default, so a fresh install does not depend on an extra download. Whistle remains available on DOTPROD arm64 devices.
- Phone ARM64 release APKs, including each targeted asset in [ADR 0053](0053-targeted-arm64-release-apks.md), grow by the compiled engine. Weights stay out of the APK. Builds that skip the fetch stay smaller and report tstt unavailable.
- The new native bridge is on the release keep surface ([ADR 0043](0043-release-parity-static-gates.md)).
- License: the engine is MIT. Redistributed engine LICENSE text lives under `licenses/tstt/` and ships in APK assets when the engine is linked, on the same pattern as the Cactus notice ([ADR 0021](0021-optional-cactus-whistle-stt.md)). The pinned weights are NVIDIA's and CC-BY-4.0. They are not in the APK. Attribution for those weights is the Settings help text, in English and Polish. The app stays MIT. [#401](https://github.com/NotCherry/LFM3Pocket/pull/401) linked the engine without adding `licenses/tstt/` or an assets entry; only the Cactus and KleidiAI notices are packaged today. Adding the MIT notice is required follow-up.
- A revision bump updates the recorded tag and checksum together. A mismatch is rejected and is not stored. Model checksums travel with the pinned download manifest the same way.
- The pinned tiers are English-only. Whistle remains available on DOTPROD arm64 devices. Neither backend changes the English-only scope in [ADR 0021](0021-optional-cactus-whistle-stt.md).
- [#401](https://github.com/NotCherry/LFM3Pocket/pull/401) does not yet match the storage rule above. It stores a selected file under its display name beside the managed downloads, and **Remove** deletes only those managed names. A differently named import therefore stays until app data is cleared, and an import that reuses a managed name can overwrite a verified download while the completion marker remains. A failed import can also delete a file that was already stored under that name. Separating the import from the managed files, and deleting the selected import on **Remove**, is follow-up to this decision.
- Settings copy for the choice, the two tiers, download, remove, and unavailable states exists in English and Polish, and the choice wraps instead of clipping at large font.

## Alternatives considered

- **Bundle the weights in the APK** — Rejected. The default install stays smaller, and each tier stays an explicit optional download.
- **Unpinned or "latest" download** — Rejected. A moving upstream file would change bytes and behavior without a recorded pin and checksum.
- **Cloud speech-to-text** — Rejected. The product is offline-first; audio and transcripts stay on device.
- **Replace Cactus Whistle** — Rejected. Whistle remains the optional backend that already ships. tstt adds a path for CPUs without DOTPROD. Neither becomes the default, and neither changes the English-only scope in [ADR 0021](0021-optional-cactus-whistle-stt.md).
- **Make tstt the default** — Rejected. Omni audio stays the default so speech input works from the loaded multimodal model with no extra download.
- **Commit the engine source** — Rejected. A pinned tag and checksum, fetched before configure, matches the other native dependencies and keeps the archive out of git.
- **DOTPROD-only, like Whistle** — Rejected. The reason to add this engine is a baseline kernel plus faster kernels chosen at runtime, so ARMv8.0 phones can transcribe on device.
