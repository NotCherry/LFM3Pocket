# ADR 0071 — Optional Cactus Mirage vision support model

- Status: Accepted
- Date: 2026-12-20
- Related: [#583](https://github.com/NotCherry/LFM3Pocket/issues/583),
  [ADR 0021](0021-optional-cactus-whistle-stt.md),
  [ADR 0001](0001-arm64-dotprod-and-kv-residency.md),
  [ADR 0022](0022-background-model-downloads.md),
  [ADR 0025](0025-taint-aware-tool-confirmation.md),
  [`CACTUS_WHISTLE_STT.md`](../CACTUS_WHISTLE_STT.md)

## Context

Streaming camera mode (#583) needs a fast, structured perception sensor in
front of LFM3-Omni: pointing the camera at a note, sign, or poster should
produce scene/objects/OCR records the chat model can reason over, fully
offline. Streaming frames into Omni vision is not viable — every media turn
cold-prefills system, history, and image — so perception must be a separate
small model whose JSON record enters the prompt as text.

Cactus Mirage is a 51.3M-parameter, 2-bit vision model (`mirage.cact`,
21,611,043 bytes, Apache-2.0) that returns one JSON record per pass: scene,
objects with 0–1000 boxes and scores, OCR text lines, relations, an optional
form with abstention, and a reasoning trace. Independent and own-spike
evidence (recorded in #583) shows a rough sensor, not a source of truth:
duplicate object ids, form values that can be confidently wrong, relations
that err, and a reasoning trace that can contradict the text section and
measurably hurts downstream answers when included.

The Cactus runtime is already linked into phone ARM64 builds for Whistle
(ADR 0021, pin 4.1.4), and its unified ABI already declares
`cactus_describe(rgb, w, h, options, language, keywords, out, cap)`. The
pinned 4.1.4 archive exports that symbol; no pin bump is needed for PR1.

## Decision

1. **Support model, not truth.** Mirage is an optional perception sensor.
   Records carry scores, Hanami assigns its own sequential ids, the
   `reasoning` section is never requested and never parsed, and anything
   presented as fact or turned into an action goes through Omni/detail
   verification and the existing Approve/Reject gate. Pixel-derived tool
   proposals stay tainted (`Source.IMAGE`, ADR 0025).
2. **Weights** — Not in the APK and not in the repository. The user obtains
   `mirage.cact` by explicit in-app download from the pinned
   `Cactus-Compute/mirage` revision
   `3d03cee88c0acbe4e71b94b567ab14e6e55f40c9`, kept only after SHA-256
   verification (`4249a0f7515272ff76b9414bec17d7e7daf84b15b66c7fb4f17fce1e66f9f237`,
   verified against the real file 2026-12-20), or by selecting a local
   `.cact` file. Storage is app-private (`files/cactus/`), downloads use the
   existing manager (metered confirmation, cancel, free-space check,
   background job), and Remove deletes the managed copy and clears the
   selection. The app never downloads the model on its own.
3. **Runtime** — The same pinned `libcactus.a` as Whistle; no new binary.
   Phone ARM64 builds link it and the APK symbol guard requires
   `cactus_describe` next to `cactus_load`/`cactus_transcribe`.
   Smoke/x86_64 and F-Droid builds keep the stub: the bridge reports a
   typed unavailable state, settings still allow managing the model file,
   and the rest of the app is unchanged. ARM64 devices without DOTPROD get
   the same unavailable state (ADR 0001 gate, shared with Whistle).
4. **One resident Cactus model.** The C API has no handle: `cactus_load`
   replaces the single resident model, so Whistle and Mirage cannot both
   stay loaded. All Cactus calls serialise on one native mutex, both Java
   bridges share one lock for the load+call sequence, and every load bumps
   a generation that invalidates the sibling bridge's cached loaded state.
   Switching between speech and vision therefore reloads weights; that cost
   is accepted and measured before any co-residency claim is made.
5. **Threads** — `cactus_set_threads` is set explicitly for a describe pass
   and restored to the previously tracked bridge value afterwards. The
   undocumented `0` value is never passed.
6. **Privacy / telemetry** — Frames and records stay on device; there is no
   cloud vision fallback. Zero-network from the native engine is a release
   requirement, verified as far as possible per pin: for 4.1.4 the archive
   has no undefined socket/connect/curl/getaddrinfo symbols and no
   http/telemetry strings (checked 2026-12-20). That is evidence about the
   linked archive, not a proof about future pins; every pin bump repeats
   the check plus an airplane-mode device pass before stable.
7. **Degradation** — Without the model, runtime, or DOTPROD, camera/chat
   behaviour is exactly as before this ADR. Mirage absence must never block
   text chat, Omni photo turns, or Whistle.
8. **Licence** — Mirage weights and the Cactus runtime are Apache-2.0; the
   existing `licenses/cactus/` NOTICE in the APK covers the runtime. The
   app stays MIT.

## Consequences

- Extra optional download (~21.6 MB) and a second consumer of the Cactus
  runtime, used only when the user installs Mirage and later slices enable
  camera perception. PR1 ships foundation only: manifest/download/settings,
  JNI bridge, record parser, tests. No camera UI yet.
- Whistle↔Mirage switches pay a model reload. If measurements on POCO show
  that hurts the voice loop, the fix is scheduling (perception only when the
  lane is idle, #583), not a second runtime copy.
- A weights or runtime revision bump updates pin, SHA-256, expected size,
  this ADR, and the zero-network check together. A hash mismatch is
  rejected and not stored.
- The Java JNI bridge mirrors `CactusWhistleBridge` deliberately (sibling
  pattern, shared lock); new logic around it is Kotlin per ADR 0070.

## Alternatives considered

- **Omni vision for awareness** — Rejected. Media turns cold-prefill the
  whole context; continuous awareness through Omni would destroy latency
  and KV reuse. Omni vision stays for detail crops on explicit ask.
- **Bundle the weights in the APK** — Rejected, same as Whistle: optional
  model, explicit download, smaller default install.
- **Unpinned or "latest" download** — Rejected. A moving upstream file
  would change bytes and behaviour without a recorded pin and checksum.
- **Cloud vision** — Rejected. Offline-first; frames never leave the
  device.
- **Trust Mirage output directly** — Rejected on evidence: scores, own ids,
  dropped reasoning, verification, and approval gates are mandatory.
