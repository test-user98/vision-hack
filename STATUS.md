# Minutes · current state

## Resume

Continue the Vision Hack build in the vision-hack checkout, branch main. Read the last decisions in [LOG.md](LOG.md). Verify original HEAD, remote and working files independently. The coordinator maintains snapshot history under ignored .local/changes.git while the sandbox restricts .git. A reviewed .local/minutes.bundle and .local/minutes.tip enable a guarded handoff through tools/publish.py.

## Running now

19 Dec 2026, 14:16 IST. GitHub [CI 50464423870](https://github.com/test-user98/vision-hack/actions/runs/50464423870) passed at ef6ca4b. All six reference recordings were scored on the S25. See [evaluation](tools/evaluation.md) and the private .local/S25-results.md. Aggregate WER is 55.2% English and 33.8% Hinglish. Missing words dominate. The test suite identified a missing method in Espresso during all ten UI tests. The other 20 tests passed.

## Queued

1. Deploy the new package with the test library update and run the 31 checks in isolation before audio. Compare the opt-in Distant voices profile to the measured baseline. Use a separate log and confirm the phone reports the intended profile.
2. Verify a real three-person five-minute meeting with the microphone, 70–80% English and mid-sentence language switches. Check decisions, tasks, owners and changed deadlines against the original audio. Confirm that corrections survive a matching replay and that rejected claims stay suppressed.
3. Check cold restart, lock screen and deletion unplugged in airplane mode. Perform the separate 30-minute endurance test later. See [acceptance criteria](rollout.md).

## Evidence

78 host tests and 101 JVM tests pass locally. The new Android tests compile against cached classes with a stub for one generated DAO method. A real Gradle build must regenerate Room. The pending update adds an optional clip review on Home, per-turn feedback, compact transcript lines and reversible formatting in Auto. The summary pass now checks for incomplete points and can retry once for uncovered topics. An installed build on the handset is still needed to verify the new UI test dependency and behaviour. The earlier paced run took 23.781 s after stop and gave stable word callback p95 of 1.049 s. It produced only one point for review. The controlled transcript succeeded. The 30-minute simulation covers PCM writing only.

## Blockers

The shell denies the ADB socket, external network downloads and writes to the original Git metadata. The connected GitHub integration has read-only access. The Mac terminal has completed the initial installation.

## Standing rules

No outbound application network access. Keep raw recording, traces and edits on the phone. Evidence before acceptance. Preserve existing notes if processing fails. Keep scope, privacy and publication decisions with Jai.
