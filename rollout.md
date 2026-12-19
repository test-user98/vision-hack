# Minutes · implementation plan

One Galaxy S25. First acceptance run is a fresh five-minute meeting with three or more people in airplane mode. Thirty minutes is the next endurance target. No real meeting, calendar detail or model binary goes into Git, CI or a support report.

| Sequence | Owner | Deliverable | Acceptance |
| --- | --- | --- | --- |
| 1 | Coordinator | Android build, shared types, setup scripts | Debug package with no Internet permission, repeatable deployment |
| 2a | Capture | 16 kHz mono PCM, checkpoints, player | File replays independently of inference, partial recording survives interruption |
| 2b | Speech | Nemotron INT8, pyannote and TitaNet | Live bilingual text, stable time ranges, anonymous voices, overlap flag |
| 2c | Notes | Qwen via LiteRT-LM, validation | Indian English facts cite valid turns, changed due dates and rejected ideas handled |
| 2d | Storage | Room, audit and feedback | Atomic snapshots, edits survive reopening, cascade deletion, no content in diagnostics |
| 2e | UI | Compose product flow | Accessible recording, review, timestamp playback, correction and deletion |
| 3 | Coordinator | Integrate foreground service, private files, calendar and model profiles | Start from a local event or manually. End without losing last words. Retry a failed stage |
| 4 | Independent reviewers | Read-only review of other authors' changes | Report defects with evidence. Authors fix their own code. Reviewers verify independently |
| 5 | Coordinator | Tests, deployment and handoff | Report exactly which tests passed and which require hardware |

## Experience

Home shows upcoming local calendar events when permitted, recording, privacy and model status, recent meetings and a local processing profile. A visible recording session shows time, input level, live words, interruptions and one Stop control. Finishing saves audio first. Notes group the main points, decisions and actions. A supporting timestamp opens the original audio. A transcript retains the spoken language. Corrections and speaker names stay local. Missing owners appear as Open and ambiguous ownership needs review.

## Rehearsal

1. Verify no network access, stop the app, disconnect USB, disable Wi-Fi and turn on airplane mode before relaunch.
2. Include three people, a quiet voice, a Hindi–English switch, a number, simultaneous interruptions, two dated promises from different people, one unassigned job and one abandoned proposal. Change a deadline unannounced.
3. Check every owner, date, decision and source tap. Time first correct words from word end (p95 goal 1.5 s, ceiling 3 s), and complete notes from Stop (under 60 s). Record failures without user corrections.
4. Repeat with an interrupted recording, a missing model and local retry. Confirm edit persistence, deletion and no meeting content in logs.
5. Later, test 30 minutes with four or five voices. Compare first and last five minutes, audio gaps, CPU, heat, battery, lag, RAM (live mean 1.5 GiB, live peak 2 GiB, final peak 3 GiB budgets). Do not infer endurance from the short run.

## Deferred until measured

A second independent language model, dedicated simultaneous voice separation, automatic naming, offline profanity masking, and cross-meeting learning require their own quality checks. Start with confirmed edits and evidence references. Do not replace a confirmed fact based only on a model vote.
