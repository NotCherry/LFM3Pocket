# Emulator gate (nightly, cherry-g1)

Productionized from the 2026-12-20 emulator spike. Boots the seeded AVD
headless from userdata only (RAM snapshots are forbidden: they grew to
16 GB in the spike), builds and installs the smoke x86_64 APK with
`install -r` so the seeded app state and linked GGUF model survive, then
drives scripted flows over adb + uiautomator dumps.

## Run

```sh
python3 scripts/emulator-gate/emulator_gate.py            # full nightly
python3 scripts/emulator-gate/emulator_gate.py --fast     # per-PR: no real-model turns
python3 scripts/emulator-gate/emulator_gate.py --dry-run  # preflight only
```

Exit codes: `0` pass (WARN allowed), `1` app/assertion failure,
`2` named infra failure, `3` deferred — another gate run, Gradle build,
or emulator is busy (the gate never queues behind or kills other work;
it defers and the next nightly retries).

## What it asserts

Launch, all five tabs foreground, settings search result state
(`ledger` no-match is a documented known gap, reported as WARN, not a
failure), composer in portrait with keyboard, default-assistant role
qualification (add-role-holder accepted + secure assistant set + system
picker resolves, previous holder restored), New chat clears the
composer, airplane-mode toggle + restore, Approve/Reject card
(Reject = declined, no side effect; polled fast because the card
expires in 60 s), EN 10-request recall (each turn exactly `OK`, final
list complete, no ledger echo, no repair duplicate, no `REQ-` ids),
and a logcat `FATAL EXCEPTION` scan. `--fast` skips Approve/Reject and
recall; real-model recall takes ~12 min on x86, so it is nightly-only.

Preflight fails by name (exit 2): no KVM, <15 GB disk, <6 GB RAM
available, missing JDK/adb/emulator/AVD, or `third_party/llama.cpp`
absent with no pin-matching local copy to symlink (pin:
`vendor/LLAMA_CPP_COMMIT`; run `scripts/fetch-llama.sh` to create one).

## Artifacts

Each run writes `~/.local/state/hanami-emu-gate/<timestamp>/` with
`result.json` (verdict, per-stage status/timings), `gate.log`,
`logcat.txt`, and a dump + screenshot for any failed stage. Only the
newest 7 bundles are kept. The emulator is always torn down, airplane
mode always restored, and an overall watchdog (`--timeout-min`,
default 45) bounds the run.

## Nightly timer (systemd user units)

```sh
scripts/emulator-gate/install-nightly.sh   # installs + enables the timer
systemctl --user list-timers hanami-emu-gate.timer
journalctl --user -u hanami-emu-gate.service
```

Runs daily at 03:17 local time from ~/hanami-emu-gate; the service first git-pull --ff-onlys that checkout (branch tracking origin/main) so the gate always tests current main, and fails loudly if it cannot. Persistent=true` catches up after the
machine was off; if the host is busy the run defers (exit 3) instead
of colliding with other builds. Requires user linger
(`loginctl enable-linger`) so the timer fires without a login session.

## Seed

The AVD (`hanami-emu-spike`, API 35 x86_64, 8 GB RAM) carries seeded
userdata: Hanami installed with the LFM3 GGUF linked as the pinned
default model. `install -r` preserves it across gate runs. If the seed
is lost, re-import the model once via Settings > Model > Open model
from storage, then cold-boot once to settle userdata. Never save RAM
snapshots.
