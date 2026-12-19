# Minutes · current state

## Resume

Continue the Vision Hack build in the vision-hack checkout, branch main. Read the last decisions in [LOG.md](LOG.md). Verify original HEAD, remote and working files independently. The coordinator maintains snapshot history under ignored .local/changes.git while the sandbox restricts .git. A reviewed .local/minutes.bundle and .local/minutes.tip enable a guarded handoff through tools/publish.py.

## Running now

19 Dec 2026, 13:33 IST. GitHub main and the initial S25 install were verified at c070144. [CI 50461749644](https://github.com/test-user98/vision-hack/actions/runs/50461749644) passed. All five real unpaced replays produced transcripts. None produced a summary. Review the [baseline and limitations](tools/evaluation.md#first-s25-baseline) before claiming the demo works. The next build adds structured decoding, a brief summary retry, explicit commitment checks, speaker count retry and stricter phone measurements.

## Queued

1. Run the new synthetic notes check, bilingual replay and paced five-minute replay. Inspect the numeric-only results in .local/phone-check.log. Keep the old .local/rehearsal.log separate.
2. If summary, citation, ownership or speaker checks fail, investigate diagnostic counters before judging accuracy. Investigate on the handset without exporting private data.
3. Rehearse cold restart, microphone, speaker overlap, review, replay and deletion unplugged in airplane mode. Follow [acceptance criteria](rollout.md). Verify publication and CI after each handoff.

## Evidence

The Mac installer checked seven files on the phone before launch. The original local Gradle build passed 53 JVM tests. Both APKs lack Internet permission. The latest direct Kotlin compile, using cached dependencies and already generated Room code, passed 79 JVM tests. 57 Python tests passed. Hardware acceptance remains open. Private recordings and weights are excluded from Git and CI. The optional 160 ms speech encoder remains uninstalled.

## Blockers

The shell denies the ADB socket, external network downloads and writes to the original Git metadata. The connected GitHub integration has read-only access. The Mac terminal has completed the initial installation.

## Standing rules

No outbound application network access. Keep raw recording, traces and edits on the phone. Evidence before acceptance. Preserve existing notes if processing fails. Keep scope, privacy and publication decisions with Jai.
