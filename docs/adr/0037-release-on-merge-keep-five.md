# ADR 0037 — Release on every non-docs merge, and keep five GitHub Releases

- Status: Accepted (reconstructed retrospectively)
- Date: 2026-11-25
- Related: [#324](https://github.com/NotCherry/LFM3Pocket/pull/324), [ADR 0053](0053-targeted-arm64-release-apks.md), [`RELEASE.md`](../RELEASE.md), [`RELEASING.md`](../RELEASING.md)
- Amended: 2026-12-06 ([#386](https://github.com/NotCherry/LFM3Pocket/pull/386) / [ADR 0053](0053-targeted-arm64-release-apks.md): publishes 4 targeted ARM64 APKs per versioned release fail-closed before tagging)

## Context

Sideload installers (Obtainium and a direct GitHub download) track GitHub Releases, not CI artifacts. Those artifacts also expire. A release that waited on the deep emulator suite did not publish when that suite failed, so `main` could move for days with no installable APK.

Publishing every merge without a retention cap fills the project’s release list and makes “latest” ambiguous. Deleting git tags to save space would rewind or reuse version numbers, which Android upgrades cannot do.

## Decision

1. **A non-docs push to `main` publishes a versioned GitHub Release.** The workflow runs the JVM unit suite and builds the arm64 release APK first. The `v*` tag is created only after that build and its packaging checks succeed, so a failed run does not consume a version number.
2. **Docs-only pushes do not publish.** Changes under `docs/` and standalone Markdown files are outside the release workflow.
3. **The deep emulator suite is not a release gate.** It still runs as its own check. A red deep run must not suppress the APK for a commit whose unit tests and release build passed.
4. **Keep the newest five published GitHub Releases.** Drafts are never pruned. The rolling `latest` pre-release counts toward those five unless a manual dispatch protects that tag. Older published release records and their assets are deleted. All git tags stay, so the next version number remains monotonic. A manual `v*` tag still publishes that commit. A manual dispatch can still rebuild the rolling debug pre-release; a normal merge does not.
5. **Signing secrets are optional for the GitHub artifact.** When they are present the APK is signed and verified. When they are absent the same workflow still publishes, the notes say the APK is unsigned, and the job stays green. F-Droid continues to sign its own build ([`RELEASING.md`](../RELEASING.md)).

The version formula, Obtainium asset filter, and keystore handling stay in [`RELEASING.md`](../RELEASING.md). This record is the policy those steps implement.

## Consequences

- Every product merge has a downloadable APK without a separate tag step. Docs-only changes do not bump the version.
- Obtainium users who ignore pre-releases see at most five versioned APKs. Older tags still exist for changelog and support, but their release assets do not.
- A broken deep end-to-end run no longer hides a good unit-tested build. It also means a release can ship with an emulator failure still open.
- An unsigned APK will not upgrade over a signed install. The release notes are the signal; the workflow does not invent a key.

## Alternatives considered

- **Keep waiting for the deep emulator suite.** Rejected. That gate was why merges produced no release.
- **Tag by hand only.** Rejected. The downloadable APK lagged `main`.
- **Delete git tags with the old releases.** Rejected. Version codes must keep increasing for upgrades.
- **Fail the workflow when signing secrets are missing.** Rejected. Missing keys would turn `main` red for a project that also ships unsigned builds to F-Droid. The notes state the signature instead.
