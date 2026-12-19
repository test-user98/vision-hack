# Minutes · build status

**Milestone 4 of 5 · Build and phone verification**  
Updated 19 December 2026, 14:49 IST. No scope decision is pending.

| Milestone | Result |
| --- | --- |
| Capture and recovery | Native microphone recording with private PCM and retry from retained audio |
| AI and interface | Live speech, post-stop speakers, English notes and actions, source playback, corrections and calendar suggestions implemented |
| Verification | 92 host tests and 104 JVM tests passed in the follow-up checks. The accelerated storage test preserved all 57.6 MB after a simulated partial write. |
| Android build | Installed be208f4 with all seven model files verified. The APK requests microphone and calendar access and has no Internet permission |
| S25 rehearsal | Paced five-minute playback finished in 23.78 s after audio ended. The only summary point needs review. All 31 device checks passed on be208f4. A test event appeared on the phone after calendar sync. |

## Quality and review

Four English meetings gave 55.2% word error and two short Hinglish conversations gave 33.8%. The five-minute recording had 292 deletions out of 339 word errors. Distant voices dropped five-minute WER from 46.6% to 35.1% but increased substitutions from 47 to 86. Check names and deadlines. The two Hinglish clips showed no WER improvement.

Minutes asks for confirmation after the meeting and keeps the source excerpt accessible during edits. Personal corrections and rejections stay in the meeting. A later pass can reuse them when the evidence matches. The app never updates a model from a correction. Home offers one short uncertain clip to review or skip. Tap a time on Transcript to play, rate or correct a line. Use Meeting options to see the original wording. The latest S25 checks covered ratings and edits. Thumbs up completes the review. Thumbs down reveals **Edit transcript**. Select **Play through end** on the final line to check for missing speech. No learning across meetings or cloud backup is enabled. The new build includes separate counts for missed overlapping speech and a longer timeout for retrying long meetings.

## What changed

The first build gave no summaries across five recordings. In the revised build the synthetic English/Hinglish transcript passed all coverage checks, including the changed deadline, open task and rejected idea. Both real audio replays returned a summary point for review. Neither produced an action. The five-minute case showed five labels for four real voices, down from 12 labels.

Caption callback p95 was 1.05 s with 435 timed words. First text arrived at 4.01 s. Mean and peak sampled memory were 0.82 and 1.45 GiB during paced replay. Real microphone and display latency, battery and 30-minute endurance still need device checks. The next priority is accuracy. Use Auto for language switches.

The standard 560 ms speech encoder and six companion files passed integrity checks. The optional 160 ms encoder costs 658 MB extra and is off by default.

[Implementation plan](rollout.md) · [Current engineering status](STATUS.md) · [Decision history](LOG.md) · [Evaluation](tools/evaluation.md)
