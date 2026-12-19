# Minutes · build status

**Milestone 4 of 5 · Build and phone verification**  
Updated 19 December 2026, 17:11 IST. The [interactive demo](https://minutes-visionhack.vercel.app/), [PDF](https://minutes-visionhack.vercel.app/Minutes-Demo.pdf) and [PowerPoint](https://minutes-visionhack.vercel.app/Minutes-Demo.pptx) use fictional examples. GitLab af211051 contains the same files as GitHub 2aec4b2. The current test build is newer.

**Show this first** · After Stop, open **Notes & tasks**. Read Summary, then use **To-dos** for the owners and deadlines. Tap a timestamp to hear the recording. A missing highlight can fall back to the decisions and tasks shown below it. On normal reopen an actionless meeting is checked for explicit tasks without re-running speech recognition. Human rejections and disputed words are respected.

**Check an interruption** · In Transcript, **Voices overlap · listen** marks gaps without recognised speech. Play the clip and use Add action if needed. Two labels describe the voices active in the interval. The microphone still captures one mixed track. The recorder cannot promise two complete transcripts of simultaneous voices.

**Next phone check** · The latest candidate passed 251 JVM and 120 host tests. Test 58 device cases, five transcript controls and the three-voice audio path including a late arrival. Listen to the sources for incomplete tasks in To-dos. If no topic qualifies for Summary, try Summarise transcript. It preserves tasks and recordings. Highlights to check are source excerpts. Test a fresh, unplugged, bilingual three-person meeting before claiming readiness. The offline app never sends email or backs up recordings.

| Milestone | Result |
| --- | --- |
| Capture and recovery | Native microphone recording with private PCM and retry from retained audio |
| AI and interface | Live speech, post-stop speakers, English notes and actions, source playback, corrections and calendar suggestions implemented |
| Verification | 216 Kotlin, 115 host and 56 phone checks passed. Both video variants recovered the task and deadline. Zero of three video checks produced a verified summary. |
| Android build | Installed the first post-submission test build with all seven model files verified. The APK requests microphone and calendar access and has no Internet permission |
| S25 rehearsal | Paced five-minute playback finished in 23.78 s after audio ended. The only summary point needs review. This timing predates the new build. The earlier synthetic notes test took 8.223 seconds and recovered three tasks with the correct final deadlines and a genuinely open owner. A test event appeared on the phone after calendar sync. |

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
