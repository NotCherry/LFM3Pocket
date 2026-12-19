# Validation system — stage 0 (deterministic gates)

Principle: the agent finds, a deterministic test/measurement/eval proves,
the human resolves only low confidence. Stable is pinned by Dawid after a
device test; these gates produce evidence, not a release decision.

## Layers landed in stage 0

| Layer | Gate | Runs | Blocks |
|---|---|---|---|
| L0/L7 static | `.github/scripts/check-manifest-egress.py` — reviewed permissions, exported components, cleartext off outside loopback, hardcoded egress host allowlist, no analytics/crash SDK | every PR (`verify-fast.sh`) | PR merge |
| L4 model | `.github/workflows/model-gate.yml` — pinned GGUF under pinned llama.cpp on `ubuntu-24.04-arm`: language gates ES/PT-BR/DE/HI (18 prompts each, ≥90% in-language), citation grounding, refusal, tool-use and prompt-injection cases with zero-tolerance checks, plus recall-all probe cases (#572: N=2/N=10 EN window-only vs request-ledger, N=10 PL ledger; raw recall reported with denominators, deterministic repair completeness gated at N/N) | nightly schedule + manual dispatch | stable recommendation |
| L1 visual/a11y | Paparazzi snapshots for critical screens × languages × font scale 2.0, plus Compose accessibility assertions | every PR (unit job) | PR merge on unapproved diffs |

## Honesty rules

- 18 prompts per language is a smoke gate, not statistics: the model-gate
  report prints the Wilson interval and the denominator with every verdict.
- The model gate runs the same GGUF file (SHA-256 pinned in
  `RecommendedModelManifest`) under the pinned llama.cpp commit on a host.
  It proves model/prompt behaviour, not Android inference, tok/s or thermals.
- The egress gate is static. Dynamic capture (PCAP/mitm + canary PII in
  chat/note/PDF searched in payloads and logs, relay off = zero content
  egress) is the nightly L7 layer and is not claimed by stage 0.
- Paparazzi renders on the JVM. It catches layout truncation and missing
  labels; it does not prove TalkBack behaviour or on-device fonts. The
  TalkBack task test stays a pre-stable device check.
- A finding without deterministic reproduction is `inconclusive`, never a
  silent green and never an issue by itself.

## Changing a gate

Adding a permission, exported component, egress host or SDK means editing
the allowlist in the same PR — that diff is the review point. Golden
snapshots are never regenerated in the same PR without visual review of
the diff.
