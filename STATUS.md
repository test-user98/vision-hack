# Minutes · current state

## Resume

Continue the Vision Hack build in the vision-hack checkout, branch main. Read the last decisions in [LOG.md](LOG.md). Verify original HEAD, remote and working files independently. The coordinator maintains snapshot history under ignored .local/changes.git while the sandbox restricts .git. A reviewed .local/minutes.bundle and .local/minutes.tip enable a guarded handoff through tools/publish.py.

## Running now

19 December 2026, 16:08 IST. The last installed version f1dfffb passed [CI](https://github.com/test-user98/vision-hack/actions/runs/50475908018), 42 S25 checks and the fixed three-speaker text check. Two short Hinglish reference clips had 33.81% raw WER. No new speech model is promoted.

The next build opens Notes & tasks after Stop and on normal reopen. When a usable highlight is absent and no point exists, it can show the verified outcomes as a labelled recap. Dated obligations, multiple tasks in a caption, object-first wording and spoken amendments have targeted tests. Opening a completed actionless meeting can recover clear tasks from the existing words. Rejections and disputes block that backfill. Automatic notes exclude audio-only markers. The transcript retains the marker and can play it or accept a manual action.

Current verification includes independent code review, 171 JVM tests, 113 Python tests, compilation of Android tests and two synthetic pipeline probes. The overlap probe checked 73 PCM seeks across 10 cases. The two-person probe exercised 13 caption variations with controlled drafts. Still to verify on this build are 47 on-device checks, the 3-speaker control, an English recording and the two-speaker installed-model check. Results under ignored .local stay separate from meeting content. The offline app has no mail or outbound data transfer.

## S25 verified baseline

19 December 2026, 15:42 IST. The S25 installed the updated Android code at fea6b7f (tooling 2382b8f). All seven model files verified, 40/40 phone checks and 152/152 Gradle JVM tests passed. Both generated APKs lack Internet permission. The known-answer test produced one point, one decision and three tasks with five valid references in 8.223 seconds. One validation event was recorded. No stale deadline or dropped idea was accepted. This test used a supplied transcript. The host suite passed 112 tests including a later USB error message change. Keep the original database and recordings in place. Do not downgrade after upgrading to schema 2.

The S25 five-minute English reference replay with Auto and Distant voices took 63.286 s for speech (4.74×) and 10.988 s for speaker labelling. WER was 35.08% (86 substitutions, 162 deletions, 7 insertions across 727 words). It missed 53/113 words in overlap and 109/614 in solo speech. Correct speaker on 423/727 words, 201 unassigned, 103 incorrect. Sampled process PSS averaged 0.78 GiB and peaked at 0.91 GiB during this speech and speaker test. The phone relaunched. This accelerated test skipped notes and microphone capture.

The evidence check finishes the meeting when only unsupported claims were filtered. Genuine recorder, decoder and runtime failures still offer recovery. Original clips stay on the phone. Saved unsupported topics are marked for review unless a human resolved them. Transcript → tap a line → Add action recovers a missed task without a full rerun. The source time, optional owner and deadline persist. Conflicting manual evidence rolls back the replacement. A named overlap marks voices sharing a span, with one recognised text stream.

## Earlier phone build

19 December 2026, 14:49 IST. [GitHub CI 50467045729](https://github.com/test-user98/vision-hack/actions/runs/50467045729) passed for 6fe2362. The Mac built and installed be208f4. All seven models and all 31 phone checks passed. The installed APK has no Internet permission. The operator also confirmed a Google Calendar test event appeared in Minutes on the S25. The phone reads its local calendar after sync. Starting a recording from this event is a separate check.

Auto with Distant voices produced 44.6% pooled WER versus 53.3% previously. English improved from 55.2% to 45.7%. Hinglish remained at 33.8%. See [evaluation](tools/evaluation.md) and the private .local/S25-results.md. Keep model promotion under human control.

Thumbs up completes a review. Thumbs down reveals **Edit transcript**. The last line has **Play through end** to check for missing words in the saved audio. This is an explicit editor action. Normal evidence playback stays bounded. The original transcript and recording remain intact.

## Queued

1. Use the installed matching packages with [minutes-benchmark](skills/minutes-benchmark/SKILL.md). New test code binds paced and unpaced scoring to the same profile and separates overlapping from solo speech. Score both profiles on the same build. Compare incorrect names, dates, amounts and owners on held-out examples.
2. Verify a fresh three-person five-minute meeting with the microphone in airplane mode, including interruptions and a change of deadline. Check what appears on screen and play evidence before correcting it.
3. Test cold restart, lock screen and deletion. Measure battery, heat and a full 30-minute microphone session. See [acceptance criteria](rollout.md).

## Evidence

92 host tests and 104 JVM tests passed for the tooling, retry timeout and transcript editing. The six fixed inputs passed preflight. The updated phone tests include suffix entry, rating behaviour, playback and recovery. A second run on 6fe2362 reproduced all six word error counts. It processed speech at 4.76×. The earlier paced replay took 23.781 s after audio ended and gave a 1.049 s stable callback p95. It produced one point for review. No new profile timing or microphone results are implied. The endurance simulation tested PCM writing only.

## Blockers

The shell denies the ADB socket, external network downloads and writes to the original Git metadata. The connected GitHub integration has read-only access. The Mac terminal completed the installation. Check the destination URL before any publication. An account home page does not identify a GitLab project. Cloud access stays outside the app.

## Standing rules

No outbound application network access. Keep raw recording, traces and edits on the phone. Evidence before acceptance. Preserve existing notes if processing fails. Keep scope, privacy and publication decisions with Jai.
