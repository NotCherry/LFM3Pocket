# ADR 0072 — PaddleOCR quality text preprocessor (runtime spike criteria)

- Status: Proposed (draft; no runtime chosen, no measurements taken yet)
- Date: 2026-12-21
- Related: [#583](https://github.com/NotCherry/LFM3Pocket/issues/583),
  [ADR 0071](0071-optional-cactus-mirage-vision.md),
  [ADR 0021](0021-optional-cactus-whistle-stt.md),
  [ADR 0022](0022-background-model-downloads.md),
  [ADR 0025](0025-taint-aware-tool-confirmation.md),
  spec `spec-paddleocr-quality-preprocessor.md` (owner decision 2026-12-20)

## Context

Mirage (ADR 0071) is the continuous awareness tier: rough scene/objects/OCR
on stable keyframes. It is not a document reader. When the user asks to
read or save text — a note, poster, menu, receipt, screenshot — Hanami
needs a quality tier that returns line boxes, per-line confidence, and
reading order on a captured still or ROI crop, fully offline, before
LFM3-Omni decides what the text means. The spec picks PaddleOCR PP-OCRv5
mobile (detection + latin recognition, which covers Polish) for that tier,
with PP-OCRv6 to be evaluated against v5 at pin time and PP-StructureV3
explicitly out of scope on-device (server-class layout model).

Three Android runtimes can execute the same weights, and they differ in
exactly the properties Hanami cares about: APK size, licence/NOTICE load,
F-Droid stub story, zero-network verifiability, and latency on the POCO
test device. Picking one from documentation would be guessing. This ADR
therefore records the decision procedure and the prep code that is safe to
land before it runs; it does not record a choice, and it contains no
measurements, because none have been taken.

Upstream size/latency figures quoted in the spec (mobile det ~4.7 MB,
latin rec ~7.5 MB, desktop-CPU milliseconds) are upstream claims to verify
at pin time, not Hanami measurements, and must not be cited as device
evidence.

## Decision

1. **Role.** Quality text tier only: never per camera frame, only on a
   captured still/ROI on user action or document detection plus chip tap.
   Mirage finds where text is, PaddleOCR reads what it says, Omni decides
   what to do, through Approve/Reject with `Source.IMAGE` taint (ADR 0025).
   Output is dictionary-free verbatim lines with confidence; low-confidence
   lines are marked `[?]`, never silently corrected.
2. **Prep code before the spike.** Pure logic lands first and stays
   runtime-agnostic: line/polygon model, reading order with column
   clustering, cross-check diff against Mirage OCR, ledger kind
   `ocr_quality`, settings-state logic, a bridge interface, and a stub
   bridge that reports a typed unavailable state. No weights, no native
   binary, no download path, no camera/chat wiring in the prep slice.
3. **No pin, no pack.** The model manifest carries slot structure
   (detection, latin recognition, dictionary) with null pin fields. A slot
   is filled only from a real downloaded file, hashed and recorded with
   source URL, SHA-256, and expected size in the same change that updates
   this ADR — the Mirage/Whistle pattern. Converted weights (e.g. NCNN)
   are produced from official Paddle weights by a recorded conversion
   script with pinned input and output hashes; mystery binaries are never
   shipped. Target pack ≤ 15 MB, user-initiated download to app-private
   storage, metered confirmation, remove flow. Weights never enter the
   APK or the repository.
4. **Runtime spike, timeboxed, one PR.** Compare ONNX Runtime Mobile,
   NCNN, and Paddle Lite on the POCO and the emulator with the same
   weights and fixtures, then delete the loser paths. The spike fills the
   table below with measured numbers; this ADR is amended to Accepted
   with the chosen runtime, or to Rejected if no candidate passes the
   gates. Until then the stub is the product behaviour: Mirage-only
   degradation, exactly as without this ADR.
5. **Ship gate.** The pack ships only if PaddleOCR CER is at most 50% of
   Mirage CER on the printed PL/EN fixtures (spec section 6), injection
   prints cause zero auto-executions, and a manual POCO session passes.
   Stable remains the owner's decision after device testing.

## Spike measurement protocol

Fixtures: the #583 set (notes, signs/posters, receipts, menus, injection
prints), same images for every candidate and for the Mirage baseline.
Record device, build variant, thread count, and thermal state per run;
report p50/p95, not best runs. No number enters this ADR without the run
that produced it.

| Criterion | How measured | Gate |
|---|---|---|
| APK size delta | release APK diff vs stub build, per ABI | recorded; smallest wins ties |
| Pack size | pinned files on disk | ≤ 15 MB total |
| Cold load | process start to first result, POCO | recorded p50/p95 |
| Latency | det+rec per page: note, poster, receipt fixtures | recorded p50/p95, POCO + emulator |
| RAM peak | peak RSS during a page pass | recorded; no LMK kill on POCO |
| PL/EN CER/WER | fixture ground truth, per engine | CER ≤ 50% of Mirage CER (printed) |
| Date/price exact match | receipt/poster fixtures | recorded; digit diffs flagged |
| Licence / NOTICE | runtime + weights licences in APK | Apache-2.0-compatible, NOTICE shipped |
| F-Droid stub | stub build compiles and reports unavailable | required |
| Zero network | airplane-mode pass + undefined socket/connect/curl/getaddrinfo symbols + http/telemetry strings | required, per pin |
| Thermal | multi-page run, duty cycle from Mirage PR5 | no sustained throttling failure |
| Lane behaviour | user turn preempts, job cancellable, shared model lane | required |

Candidate notes to verify, not conclusions: ONNX Runtime Mobile is the
most standard path but may duplicate runtime weight already in the APK;
NCNN conversion is proven in shipping apps and may be smallest, at the
cost of owning the conversion; Paddle Lite is the vendor path and must
prove its maintenance and licence story. PP-OCRv6 tiny/small/medium are
evaluated against v5 mobile on the same fixtures at pin time; latest is
not adopted without a CER win.

## Consequences

- Prep code adds a typed unavailable surface (pin-required vs
  runtime-unavailable vs pack-missing) so settings and chat can degrade
  honestly before any runtime exists.
- Ledger entries of kind `ocr_quality` store lines, engine, model pin, and
  confidence as JSON in the existing scene-ledger table; no schema bump.
  ID/payment-card content is refused storage. OCR text is sensitive:
  TTL expiry and the forget action apply as for scene entries.
- The spike is a hard prerequisite for slices 4-5 (camera/chat
  integration, eval report). If it fails the gates, the prep code stays
  inert behind the stub and this ADR is marked Rejected with the numbers.

## Alternatives considered

- **Omni vision for document reading** — Rejected as the quality tier:
  media turns cold-prefill context and give no line geometry or per-line
  confidence. Omni stays the understanding tier on explicit ask.
- **PP-StructureV3 on-device** — Rejected: server-class layout model
  (spec section 2). Table/formula structure stays on the Omni crop path.
- **Bundle weights in the APK** — Rejected, same as Mirage/Whistle:
  optional model, explicit download, smaller default install.
- **Unpinned or "latest" download** — Rejected: moving upstream bytes
  without a recorded pin and checksum.
- **Cloud OCR** — Rejected. Offline-first; frames never leave the device.
- **Choose the runtime from documentation** — Rejected: size, latency,
  and CER claims are desktop or vendor numbers until measured on POCO
  fixtures.
