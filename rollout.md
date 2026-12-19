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

## After the demo · automatic recap delivery

Jai requested delivery to confirmed attendees. This is a separate, opt-in connected release. Keep the offline application free of email, network permissions, queues and upload jobs.

1. Bind a recording started from the calendar to the provider, conference and exact occurrence. Current calendar support reads a local event title and time. A title or a recurring meeting code alone cannot establish attendance.
2. After the conference ends, reconcile its [Meet participant sessions](https://developers.google.com/workspace/meet/api/guides/participants) against the authorised account. Deduplicate reconnects and multi-device participation by stable identity. Resolve verified addresses within the permitted directory. Exclude absent invitees, equipment and bots. Hold unknown, anonymous, dial-in and ambiguous identities. Never infer an address from a name or a speaker label.
3. Compose the English highlights, decisions and actions locally. Include supported owner and final deadline, or Open and No due date. Hold disputed, incomplete or empty recaps for review. Keep transcripts, audio and correction history private. Require account authorisation and an explicit meeting sharing setting before automatic delivery.
4. Send one separate message per confirmed recipient via the [Gmail send API](https://developers.google.com/workspace/gmail/api/reference/rest/v1/users.messages/send). Persist per-recipient delivery state by conference occurrence and recap revision. Retry known transient failures with bounded backoff. Reconcile an unknown send outcome before attempting again. No automatic resends after an edit. Let the organiser cancel pending delivery.
5. Verify external and anonymous participants, calendar-only invitations, reconnects, delayed attendance, wrong-account and duplicate events, revoked access, partial sends and network loss. Exercise with test accounts before enabling this on real meetings.
