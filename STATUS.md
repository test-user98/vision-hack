# Minutes · current state

## Resume

Continue the Vision Hack build in the vision-hack checkout, branch main. Read the last decisions in [LOG.md](LOG.md). Verify original HEAD, remote and working files independently. The coordinator maintains snapshot history under ignored .local/changes.git while the sandbox restricts .git. A reviewed .local/minutes.bundle and .local/minutes.tip enable a guarded handoff through tools/publish.py.

## Running now

19 Dec 2026, 13:47 IST. [CI 50463105654](https://github.com/test-user98/vision-hack/actions/runs/50463105654) passed at bd497a6. The revised build is installed on the S25. Numeric results are in the private .local/phone-check.log. The five-minute paced test gave 1.049 s callback p95, 4.012 s to first text, and 23.781 s from end of input to notes. Only one summary point, flagged for review. Five speaker labels for four annotated voices. See [evaluation](tools/evaluation.md). The device ran 24 additional checks, 14 passed. The earlier .local/rehearsal.log has since been overwritten by a test APK mismatch. The first results are preserved in tools/evaluation.md.

## Queued

1. Identify the failed device checks with safe diagnostics. Score WER and speaker attribution on four matched, annotated English recordings. The opt-in benchmark compiles with the Android test package only. Keep inputs and references outside Git.
2. Improve omitted words, speaker fragmentation and unsupported notes before prioritising speed. Verify real speech with 70–80% English, some Hindi and abrupt language switches. A tutorial is not a representative bilingual meeting.
3. Rehearse cold restart, microphone, speaker overlap, review, replay and deletion unplugged in airplane mode. Follow [acceptance criteria](rollout.md). Verify publication and CI after each handoff.

## Evidence

79 JVM tests and 67 host tests passed. Both APKs lack Internet permission. All seven model files were verified on the handset. The synthetic transcript quality test passed in 4.137 s. This verifies one controlled case. The 30-minute durability check covers PCM writing only. The optional 160 ms speech encoder remains uninstalled.

## Blockers

The shell denies the ADB socket, external network downloads and writes to the original Git metadata. The connected GitHub integration has read-only access. The Mac terminal has completed the initial installation.

## Standing rules

No outbound application network access. Keep raw recording, traces and edits on the phone. Evidence before acceptance. Preserve existing notes if processing fails. Keep scope, privacy and publication decisions with Jai.
