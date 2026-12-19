# Minutes · current state

## Resume

Continue the Vision Hack build in the vision-hack checkout, branch main. Read the last decisions in [LOG.md](LOG.md). Verify original HEAD, remote and working files independently. The coordinator maintains snapshot history under ignored .local/changes.git while the sandbox restricts .git. A reviewed .local/minutes.bundle and .local/minutes.tip enable a guarded handoff through tools/publish.py.

## Running now

19 December 2026, 14:38 IST. [GitHub CI 50467045729](https://github.com/test-user98/vision-hack/actions/runs/50467045729) passed for 6fe2362. The Mac built both APKs. The S25 verified all seven standard model files and passed 31/31 checks twice. The interrupted test pair was cleaned up before the second run. Minutes relaunched after all six scores and the known-answer check.

Auto with Distant voices produced 44.6% pooled WER versus 53.3% previously. English improved from 55.2% to 45.7%. Hinglish remained at 33.8%. See [evaluation](tools/evaluation.md) and the private .local/S25-results.md. Keep model promotion under human control.

Thumbs up completes a review. Thumbs down reveals **Edit transcript**. The last line has **Play through end** to check for missing words in the saved audio. This is an explicit editor action. Normal evidence playback stays bounded. The original transcript and recording remain intact.

## Queued

1. Rebuild matching packages before using [minutes-benchmark](skills/minutes-benchmark/SKILL.md). New test code binds paced and unpaced scoring to the same profile and separates overlapping from solo speech. Score both profiles on the same build. Compare incorrect names, dates, amounts and owners on held-out examples.
2. Verify a fresh three-person five-minute meeting with the microphone in airplane mode, including interruptions and a change of deadline. Check what appears on screen and play evidence before correcting it.
3. Test cold restart, lock screen and deletion. Measure battery, heat and a full 30-minute microphone session. See [acceptance criteria](rollout.md).

## Evidence

92 host tests and 104 JVM tests passed for the tooling, retry timeout and transcript editing. The six fixed inputs passed preflight. Android instrumentation compiled against cached classes. Rebuild before using the new protocol. The earlier paced replay took 23.781 s after audio ended and gave a 1.049 s stable callback p95. It produced one point for review. No new profile timing or microphone results are implied. The endurance simulation tested PCM writing only.

## Blockers

The shell denies the ADB socket, external network downloads and writes to the original Git metadata. The connected GitHub integration has read-only access. The Mac terminal has completed the initial installation. Use the local-only import option for the phone update. GitLab setup is deferred by request. Cloud access stays outside the app.

## Standing rules

No outbound application network access. Keep raw recording, traces and edits on the phone. Evidence before acceptance. Preserve existing notes if processing fails. Keep scope, privacy and publication decisions with Jai.
