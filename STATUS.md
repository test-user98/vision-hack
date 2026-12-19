# Minutes · current state

## Resume

Continue the Vision Hack build in the vision-hack checkout, branch main. Read the last decisions in [LOG.md](LOG.md). Verify original HEAD, remote and working files independently. The coordinator maintains snapshot history under ignored .local/changes.git while the sandbox restricts .git. A reviewed .local/minutes.bundle and .local/minutes.tip enable a guarded handoff through tools/publish.py.

## Running now

19 December 2026, 17:11 IST. The next test build passed 251 JVM tests and 120 Python tests. Android instrumentation compiled. The last verified installation and its failed summary tests are below. Confirm the new phone checks, the five fixed transcript scenarios and the three-voice audio test separately. An opt-in local audit compares raw captions with previously stored counts. No meeting data belongs in this log.

The updated pipeline seals speaker labels before notes, validates citations individually and can backfill explicit tasks before the results screen opens. Speaker timing accepts only equivalent whitespace and canonical Unicode. A topic retry can ask the local model to rank condensed, source-checked findings. No count or synthetic example establishes live accuracy.

## Previous S25 candidate

19 December 2026, 17:00 IST. The first revision after 2aec4b2 is installed on the S25. Seven models verified. 56/56 UI, storage, scoring and timing checks passed, along with 216 Kotlin tests and 115 host tests. **Summary quality failed.** Both video controls recovered the task, time, open owner and decision, but neither produced a verified discussion point. The transcript-only request also returned zero points. The two obligation controls returned two tasks apiece and recaps from outcomes. These are fixed transcripts. Live task recall remains unresolved.

The previously submitted GitLab main af211051 and GitHub 2aec4b2 have identical trees. The public HTML, PDF and six-slide PowerPoint open. Only the synthetic demonstration is public.

## Previous device results

19 December 2026, 16:27 IST. Installed build fbf9e9d passed [CI](https://github.com/test-user98/vision-hack/actions/runs/50477561759), 47 S25 checks and both fixed-text controls. The two-speaker control produced two grounded tasks and a recap from those outcomes in 11.943 s. The three-speaker control produced a point, a decision and three tasks in 7.935 s. A one-minute English audio replay had 100 errors over 226 words. Of 74 deletions, 56 were during overlap. These figures do not establish live accuracy.

Build 40e85ec reads short same-speaker continuations together when recovering commitments. It keeps the original caption IDs and times. Speaker changes, overlap markers and gaps over 1.2 seconds block joins. An incomplete action needs review. A missing or failed model can still surface review-only actions. If no supported notes remain, Highlights to check offers relevant source clips when available.

Open an actionless completed meeting normally to check safe recovery without running recognition again. Prior rejections and disputed source words prevent automatic backfill. A fresh unplugged microphone session remains the acceptance test. The offline app has no mail or outbound data transfer.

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

The shell denies the ADB socket, external network downloads and writes to the original Git metadata. The connected GitHub integration has read-only access. The Mac terminal completed the installation. Check the destination URL before any publication. The event GitLab project is verified. Later publications need a separate verification against each new commit. Cloud access stays outside the app.

## Standing rules

No outbound application network access. Keep raw recording, traces and edits on the phone. Evidence before acceptance. Preserve existing notes if processing fails. Keep scope, privacy and publication decisions with Jai.
