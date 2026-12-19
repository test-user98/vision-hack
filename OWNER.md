# Minutes · build status

**Milestone 4 of 5 · Build and phone verification**  
Updated 19 December 2026, 13:18 IST. No scope decision is pending.

| Milestone | Result |
| --- | --- |
| Capture and recovery | Native microphone recording with private PCM and retry from retained audio |
| AI and interface | Live speech, post-stop speakers, English notes and actions, source playback, corrections and calendar suggestions implemented |
| Verification | 50 host tests and 53 JVM tests passed. The accelerated storage test preserved all 57.6 MB after a simulated partial write. |
| Android build | [First successful GitHub build](https://github.com/test-user98/vision-hack/actions/runs/50460124312). The APK requests microphone access and has no Internet permission |
| S25 rehearsal | Launch confirmed on the phone, seven model files verified. Real voice testing and offline acceptance remain open. |

## What changed

The automatic speech model wrote the bilingual sample in Devanagari. Keep **Auto** for Hinglish. English and Hindi hints are available for a new recording or retry. In a five-minute sample the Mac took 22 seconds for transcription and about 2.8 seconds for the speaker models, excluding clustering. These runs do not measure handset latency, quality or RAM.

The standard 560 ms speech encoder and six companion files passed integrity checks. The optional 160 ms encoder costs 658 MB extra and is off by default.

[Implementation plan](rollout.md) · [Current engineering status](STATUS.md) · [Decision history](LOG.md) · [Evaluation](tools/evaluation.md)
