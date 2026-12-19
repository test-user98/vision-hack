# Minutes · build status

**Milestone 4 of 5 · Build and phone verification**  
Updated 19 December 2026, 15:51 IST. The new S25 build is ready for an airplane-mode rehearsal. Production clearance is pending.

A follow-up for Hindi to English transitions passed 157 JVM tests. The S25 baseline passed twice. On a known transcript it produced a summary point, a decision and three automatic tasks in 6.89–8.22 seconds. The new 42-check run will also exercise the calendar button and an automatic action from a mixed-script example.

**Next phone check** · Verify the saved meeting opens without a retry warning for filtered drafts, play a source and remove a wrong summary. Check a missing task through Transcript → tap a line → Add action. Leave its owner blank, reopen, then confirm it is Open and the source plays. Do not delete existing recordings. The test code changes recognition profiles only for benchmark sessions.

| Milestone | Result |
| --- | --- |
| Capture and recovery | Native microphone recording with private PCM and retry from retained audio |
| AI and interface | Live speech, post-stop speakers, English notes and actions, source playback, corrections and calendar suggestions implemented |
| Verification | 152 Gradle JVM tests, 112 host tests and 40 phone checks passed. The accelerated storage test preserved all 57.6 MB after a simulated partial write. |
| Android build | Installed the fea6b7f app code with all seven model files verified. The APK requests microphone and calendar access and has no Internet permission |
| S25 rehearsal | Paced five-minute playback finished in 23.78 s after audio ended. The only summary point needs review. This timing predates the new build. The latest synthetic notes test took 8.223 seconds and recovered three tasks with the correct final deadlines and a genuinely open owner. A test event appeared on the phone after calendar sync. |

## Quality and review

The S25 five-minute English reference replay with Auto and Distant voices took 63.286 s for speech (4.74×) and 10.988 s for speaker labelling. WER was 35.08% (86 substitutions, 162 deletions, 7 insertions across 727 words). It missed 53/113 words in overlap and 109/614 in solo speech. Correct speaker on 423/727 words, 201 unassigned, 103 incorrect. Sampled process PSS averaged 0.78 GiB and peaked at 0.91 GiB during this speech and speaker test. The phone relaunched. This accelerated test skipped notes and microphone capture.

Four English meetings gave 55.2% word error and two short Hinglish conversations gave 33.8%. The five-minute recording had 292 deletions out of 339 word errors. Distant voices dropped five-minute WER from 46.6% to 35.1% but increased substitutions from 47 to 86. Check names and deadlines. The two Hinglish clips showed no WER improvement.

Minutes asks for confirmation after the meeting and keeps the source excerpt accessible during edits. Personal corrections and rejections stay in the meeting. A later pass can reuse them when the evidence matches. The app never updates a model from a correction. Home offers one short uncertain clip to review or skip. Tap a time on Transcript to play, rate or correct a line. Use Meeting options to see the original wording. The latest S25 checks covered ratings and edits. Thumbs up completes the review. Thumbs down reveals **Edit transcript**. Select **Play through end** on the final line to check for missing speech. No learning across meetings or cloud backup is enabled. The new build includes separate counts for missed overlapping speech and a longer timeout for retrying long meetings.

## Current candidate

Summary supports up to three distinct topics with evidence. Decisions and action items are separate. A dropped idea should stay out of decisions. Empty action items now point to Add action. Review, confirm, edit or remove a single note. A home prompt may surface one uncertain note or short clip. This is a local rules-based check. No retraining occurs. The next priority is validation on live speech. Automatic recap email is planned only for a future connected version after the demo.

## Earlier results

The first build gave no summaries across five recordings. In the revised build the synthetic English/Hinglish transcript passed all coverage checks, including the changed deadline, open task and rejected idea. Both real audio replays returned a summary point for review. Neither produced an action. The five-minute case showed five labels for four real voices, down from 12 labels.

Caption callback p95 was 1.05 s with 435 timed words. First text arrived at 4.01 s. Mean and peak sampled memory were 0.82 and 1.45 GiB during paced replay. Real microphone and display latency, battery and 30-minute endurance still need device checks. The next priority is accuracy. Use Auto for language switches.

The standard 560 ms speech encoder and six companion files passed integrity checks. The optional 160 ms encoder costs 658 MB extra and is off by default.

[Implementation plan](rollout.md) · [Current engineering status](STATUS.md) · [Decision history](LOG.md) · [Evaluation](tools/evaluation.md)
