# Minutes · build status

**Milestone 4 of 5 · Build and phone verification**  
Updated 19 December 2026, 13:47 IST. No scope decision is pending.

| Milestone | Result |
| --- | --- |
| Capture and recovery | Native microphone recording with private PCM and retry from retained audio |
| AI and interface | Live speech, post-stop speakers, English notes and actions, source playback, corrections and calendar suggestions implemented |
| Verification | 67 host tests and 79 JVM tests passed in the follow-up checks. The accelerated storage test preserved all 57.6 MB after a simulated partial write. |
| Android build | [Verified bd497a6 build](https://github.com/test-user98/vision-hack/actions/runs/50463105654). The APK requests microphone access and has no Internet permission |
| S25 rehearsal | Paced five-minute playback finished in 23.78 s after audio ended. The only summary point needs review. 14 of 24 additional on-device checks passed. |

## What changed

The first build gave no summaries across five recordings. In the revised build the synthetic English/Hinglish transcript passed all coverage checks, including the changed deadline, open task and rejected idea. Both real audio replays returned a summary point for review. Neither produced an action. The five-minute case showed five labels for four real voices, down from 12 labels.

Caption callback p95 was 1.05 s with 435 timed words. First text arrived at 4.01 s. Mean and peak sampled memory were 0.82 and 1.45 GiB during paced replay. Real microphone and display latency, battery and 30-minute endurance still need device checks. The next priority is accuracy. Use Auto for language switches.

The standard 560 ms speech encoder and six companion files passed integrity checks. The optional 160 ms encoder costs 658 MB extra and is off by default.

[Implementation plan](rollout.md) · [Current engineering status](STATUS.md) · [Decision history](LOG.md) · [Evaluation](tools/evaluation.md)
