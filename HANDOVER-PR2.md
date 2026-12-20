# Mirage PR2 handover (2026-12-20 21:28 CET, g1 shutting down, move to EC2)

## PR2a - OPEN, CI pending at handover
- PR: https://github.com/NotCherry/LFM3Pocket/pull/588
- Branch: feat/mirage-camera-pr2-frame-gate-ledger @ 1b99d96
- FrameGate.kt, YuvToRgb.kt, MirageCameraSession.kt + FrameGateTest (7) + YuvToRgbTest (4)
- verify-fast.sh on g1: ALL CHECKS PASSED. JVM 640x480: gate 0.61 ms/frame, YUV->RGB 2.47 ms/frame
- CI at handover: JVM unit contracts pending (run 50675497817), scope+GitGuardian pass
- Next: wait Stage1 green, squash merge, delete branch

## PR2b - WIP commit on stacked branch (NOT built/tested yet)
- Branch: feat/mirage-camera-pr2b-scene-ledger (stacked on PR2a 1b99d96; rebase onto main after PR2a merge)
- SceneLedger.kt: SceneObservation entity (scene_observations, FK cascade, OBS seq, kind, summary<=40tok, extractedTextJson, confidence, frameHash, frameRef pin-only, pinned, expiresAt), SceneLedgerDao, SceneLedger pure rules (kind/summary/dedupe hash hamming<=4 + text Jaccard>=0.8/TTL 30min/token est), SceneLedgerRepository (synchronized append, prune expired)
- HistorySchema.kt: DB v9->v10, MIGRATION_9_10, sceneLedger() DAO, migration registered
- MiragePerceptionLoop.kt: MirageDescriber seam + bridgeDescriber, lane priority (user busy -> coalesce newest pending, onLaneIdle runs), cancellation stops ledger write, instrumentation PerceptionPass (outcome/describeMs/recordBytes/ledgerTokens/thermal/hint/coalesced/seq), options scene/objects/text no reasoning, locale language supplier
- Tests written, NOT run: SceneLedgerTest (5), MiragePerceptionLoopTest (4, fake describer: insert+instrumentation, busy coalesce, unavailable, cancel-during-describe)
- HistorySchemaTest.java updated to v10 + new migration9To10CreatesSceneObservationsWithCascade (NOT run; androidTest needs emulator/CI)
- app/proguard-rules.pro: keep SceneObservation + SceneLedgerDao added
- NOT done: build/test run, Room schema 10.json generation (KSP on first build - commit it), verify-fast, detekt/ktlint fixes likely, PR creation, CI, merge
- Env on g1: JAVA_HOME=~/.local/opt/jdk-17, gradle ~/.local/opt/gradle-8.13/bin/gradle, ANDROID_HOME via bash -lc; unit task :app:testPhoneDebugUnitTest
- Known risks: SceneObservation getObsId from Java (obsId property), Unconfined dispatcher in loop tests, @Suppress already added for detekt LongParameterList/TooGenericExceptionCaught

## Rules
- Hosted CI only (EC2 fast lane per Dawid), small PR, squash merge on green Stage1, NO stable, do not start PR3
- POCO not in ADB: device fps/gate CPU unverified, honest in PR body
- No new UI strings in PR2 (no UI); PR3 owns camera screen i18n PL+EN
