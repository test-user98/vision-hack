# Minutes

**[Try the interactive demo](https://minutes-visionhack.vercel.app/)** · **[View the six-slide PDF](https://minutes-visionhack.vercel.app/Minutes-Demo.pdf)** · **[PowerPoint](https://minutes-visionhack.vercel.app/Minutes-Demo.pptx)**

Minutes turns an in-person meeting into a speaker-labelled transcript, a summary and dated tasks, all on an Android phone in airplane mode. Tap a timestamp to hear the original agreement.

In the demo, change the deadline from 6 PM to 7 PM, then tap **Submit the project** to see both source lines. The examples are fictional. Your recordings stay on your phone.

## From a Mac to a phone

Requirements include an ARM64 Android 12+ phone, a USB data cable, Python 3.9+, curl, tar and unzip. Reserve several GB for the development toolchain and at least 2 GB on the phone. The first setup needs Internet on the **Mac**. Nothing from the meeting goes to a server.

1. Enable Developer options and USB debugging, unlock the phone and connect USB. Keep the phone awake for the authorisation prompt.
2. From this checkout run `./tools/setup-mac.sh && python3 tools/deploy.py`. Review the Android SDK licences. The setup reuses a compatible JDK or verifies and extracts Amazon Corretto 21 into .tools. It uses a project-local Android SDK, Gradle 8.13, and hash-checked Android and model files. For an existing compatible JDK, set JAVA_HOME. See .local/speech-setup.log and .local/notes-setup.log if downloads fail.
3. The deploy step runs the JVM tests, builds the debug APK, checks package permissions and installs on one USB device. It checks model hashes on both ends. Changes reuse matching models. For multiple phones use `python3 tools/deploy.py --serial SERIAL`. An active Minutes service blocks replacement. The debug installer needs Android's run-as facility.
4. Open the on-device model panel and verify that all three components are installed. Allow microphone access. Calendar and notifications are optional. Keep app notifications enabled for the lock-screen Stop control.
5. Disconnect USB, turn off Wi-Fi and enable airplane mode. Force-stop, reopen and hold a fresh meeting. Use fictional details and obtain consent. Disable USB debugging after development.

For a repeat build run `python3 tools/deploy.py`. Do not uninstall to update. Uninstalling or clearing storage destroys recordings and model packs. The GitHub debug APK alone does not contain weights. Installing a differently signed APK over an existing build is intentionally unsupported.

### If the local Gradle build is slow

After Java, the Android SDK and standard packs are installed, the successful push workflow for the exact current main commit can supply both APKs. Use this option separately from a local install. It requires the GitHub CLI with access to this repository. Run `python3 tools/ci_install.py --run-id NUMBER` with the completed GitHub Actions run ID from the URL. The installer checks the workflow, commit, digest, packages and permissions. It signs both packages with the usual Mac Android debug certificate, creating a debug key only when none exists. It never replaces an existing key or removes the app. Follow with `python3 tools/rehearse.py --kit --directory "$HOME/Desktop/your-test-wavs"` to use that matching test package. Keep keys, inputs and outputs out of Git.

## Language and model settings

Tap the tuning icon on Home. Leave the language on **Auto** for Hinglish. For a single-language meeting, choose **English** or **Hindi**. A hint can change the script and cause omissions in the other language. It applies only to future recordings and retries. The raw recording stays unchanged. To fix a wrong hint, return to Home, change it, reopen the meeting, then choose **Regenerate notes** in the meeting menu. Check the language used for a saved result under **Diagnostics**.

If the same person appears under several labels, tap **Regenerate notes** and choose the number of people who actually spoke, from two to six. Leave it on **Auto** when unsure. This choice only affects that retry. It can merge voices and change labels. A failed retry preserves earlier results.

In Auto, common English words and phrases written phonetically in Devanagari can appear in Latin script. For example, “हाय देयर, और क्या बात हो रही है?” appears as “Hi there, और क्या बात हो रही है?”. Common explicitly spoken clocks such as “six thirty PM” and “दस पी एम” appear as 6:30 PM and 10 PM. This formatter can miss words and cannot correct a number already misheard by speech recognition. Use **Transcript → Meeting options → Show original text** to see what the recogniser returned. Timings and recorded speech stay intact.

## Finding a recap

After Stop, **Notes & tasks** shows Summary, Decisions when present and Action items. Tap **To-dos** to jump to tasks. If no topic was generated, a labelled recap uses supported decisions and tasks. Reopening a completed older meeting with no actions checks for explicit commitments in the saved transcript without replaying the audio. This leaves disputed speech and rejected notes alone.

If no topic was saved, choose **Summarise transcript** in the Summary section. This runs the on-device language model on saved, undisputed lines, including transcript corrections. It skips overlapping speech and keeps existing actions intact. Summary sentences link to their source intervals. A failed or unverified attempt leaves the meeting intact.

A direct task such as “Post two demo videos by 6:30 PM” can remain open until someone takes responsibility. If the recogniser writes “post to demo videos”, listen to confirm the quantity before accepting it.

Use **Transcript** for the original wording and **Voices overlap · listen** to hear intervals where two or more speakers were detected but no text was recognised. A marker requires at least 200 ms of uncovered overlap. It does not count as a word or become a source for model claims. Human-added actions can point to the recording. A recording with no recognised words at all still uses the recovery screen.

When the model cannot support a free-form summary, it can select up to three concise findings from independently checked speech. Each retains its source. A failed model response cannot add a claim. Complete speaker labels survive a notes timeout and explicit commitments recovered after interruption require review. Unknown or overlapping voices cannot establish an individual owner.

## Reviewing a clip

Home may offer one short excerpt from the newest meeting. Overlapping voices, an uncertain note or an unidentified speaker can trigger it. Choose **Review clip** or **Skip**. Opening the prompt does not start playback. Skip dismisses this excerpt. You can always return to the transcript manually.

On **Transcript**, tap a time to listen. Thumbs up marks the line accurate. For missing or incorrect words, tap thumbs down and **Edit transcript**. Use **Replay line** or **Play through end** on the last line to hear words beyond the recognised text. Add the words and tap **Save correction**. A correction appears alongside the original in storage. A downvote or correction flags linked, unconfirmed notes for review. Check their wording against the audio. Ratings and corrections can follow the same evidence on a retry. Feedback stays with that meeting and never trains a model automatically. Use an offline keyboard for private edits.

## Optional speech comparison

The default streaming encoder uses a 560 ms window. To compare the 160 ms encoder on the same recording, run `python3 tools/speech_models.py --models-only --fast`, then `python3 tools/deploy.py --fast`. This requires another 658 MB on each device. Choose the 160 ms option under **On this phone**, then retry a saved meeting or start a new one. The processing profile stays fixed during capture. The window size is not the measured end-to-end caption latency.

## Product flow

- Home lists recent meetings and locally available calendar occurrences. The next hour and current meetings are shown if calendar permission is granted. An invite helps with the title only. Minutes does not join calls, scrape attendees or write calendar entries.
- Speak after the microphone starts. The meter reflects the actual input. Provisional words may change before a turn is saved. A pause or end of a calendar event does not stop recording. Tap Stop, including from the notification. A visible warning precedes the 30-minute capture cap.
- After Stop, the worker finishes speech, matches speaker intervals and generates notes in Indian English. Task and decision timestamps open their original transcript line and play surrounding audio. Speaker names are optional. Edit or reject suggestions, reopen a meeting, or regenerate from saved audio. Unassigned work is Open. Items needing review require confirmation.
- Deleting a meeting removes audio and its related database rows, including corrections. Loss of microphone access or a process interruption may leave a gap. After a restart Minutes offers the last saved audio. No software can recover speech the microphone never captured.

## Compare models

For a repeatable comparison, follow [minutes-benchmark](skills/minutes-benchmark/SKILL.md). It pins the recordings and reference words, verifies installed weights, and measures omissions, wrong words, speaker coverage and speed. Full runs include a five-minute real-time replay. Compare human-labelled commitments separately.

On six S25 test clips, **Distant voices · beta** reduced overall word error from 53.3% to 44.6%. Hinglish stayed at 33.8%. The sensitive profile missed fewer words and substituted more wrong ones. Use Auto for mixed speech. Check names, dates, numbers and commitments against the recording. See [measurement limits](tools/evaluation.md).

## Check the work

| Command | Check |
| --- | --- |
| `python3 tools/recap_check.py` | With matching app and test APKs installed and the phone idle, check two dated obligations and a summary with the real notes engine on fictional text. Add `--videos` for the timed task with clear and ambiguous quantities, a discussion summary and a transcript-only pass |
| `python3 -m unittest discover -s tests -v` | Host-side scoring and safe deployment tooling |
| `python3 tools/score.py tests/fixtures/expected.json tests/fixtures/actual.json` | Demonstrate the scoring method on fictional examples |
| `python3 tools/speech_models.py --verify-only` | Check the speech runtime and all speech assets locally |
| `python3 tools/notes_models.py --output .models --verify-only` | Check the notes weights locally |
| `./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest` | Run JVM tests and compile the app and instrumentation suite |
| `./gradlew :app:connectedDebugAndroidTest` | Run Room and Compose checks on a dedicated, authorised test device |

For a local audio check on a Mac, run \`python3 tools/meeting_path.py\` after installing matching app and test APKs. This uses the installed Aman, Tara and Karen system voices and ffmpeg to create a fictional three-minute WAV-equivalent PCM stream. The third voice joins at 94 seconds. The script checks the phone's recognition, speaker matches, corrected deadline, decisions, missing actions, playable source intervals and reopening. It uses a temporary private database and removes its synthetic files. The input replaces the microphone. It does not exercise the live Android audio route, separate inference process or touch interaction. Add \`--verify-only\` to check the Mac voices, or \`--accelerated\` to skip pacing and live latency checks.

**Optional private diagnostic** · Only the device owner should run \`python3 tools/local_audit.py --latest-two\` on their own idle S25. It reruns notes on the raw saved captions of the two newest completed entries among the last two meetings. It opens the meeting database read-only. No meeting audio, transcript text, names, dates or identifiers return to the host. Only numeric counters are compared. User edits and rejections are excluded from generation. Treat counts as a diagnostic only. This is separate from the default tests and CI.

With the idle test phone unlocked, use `./tools/phone-check.sh --checks-only` for the 58 interface, storage, timing and scoring checks. It builds and installs only the test APK against a matching installed app. It skips recordings. Use `./tools/phone-check.sh "$HOME/Desktop/your-test-wavs"` for deployment, the same checks, synthetic notes and two replays. It expects one 120-second WAV starting with `hinglish_` and one 300-second WAV starting with `english_05m00s_`. It checks durations before deployment and refuses ambiguous matches. For different files, see [offline scoring](tools/evaluation.md).

The Python device commands and phone-check script hold a shared lock in this checkout. Finish any meeting before testing. Android instrumentation restarts Minutes. Run one device job at a time, including direct Gradle device tasks. A locked-out second job exits immediately. Use distinct output logs to preserve earlier results.

For local WAV inputs, use the [private replay test](tools/evaluation.md#private-wav-rehearsal-on-android). Use a clean test device for the full instrumentation suite. Never run device tests over a private collection or an active meeting. Performance results require a real phone. [The rehearsal](rollout.md) and [scoring details](tools/evaluation.md) distinguish source tests from measured quality.

## Engineering

See [architecture](architecture.md), [implementation plan](rollout.md) and [status](STATUS.md). All app code is in app/src. The Python utilities run on the development host. For CI or a non-Mac build supply a JDK and SDK platform 36, build tools 35.0.0, then run `python3 tools/speech_models.py --aar-only` and the Gradle test command above. The CI workflow never receives meeting data.

## Model and runtime sources

| Component | Source |
| --- | --- |
| Speech and speaker runtime | [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx/releases/tag/v2.0.4) |
| Streaming multilingual speech | [NVIDIA Nemotron 3.5 ASR](https://huggingface.co/nvidia/nemotron-3.5-asr-streaming-0.6b) and [INT8 export](https://huggingface.co/csukuangfj2/sherpa-onnx-nemotron-3.5-asr-streaming-0.6b-560ms-int8-2026-06-11) |
| Speaker segmentation and embeddings | [pyannote](https://huggingface.co/pyannote/segmentation-3.0), [ONNX conversion](https://huggingface.co/csukuangfj/sherpa-onnx-pyannote-segmentation-3-0), [TitaNet](https://huggingface.co/csukuangfj/speaker-embedding-models) |
| Language model and runtime | [Qwen3.5 0.8B](https://huggingface.co/litert-community/Qwen3.5-0.8B) and [LiteRT-LM](https://github.com/google-ai-edge/LiteRT-LM) |

Model files and native libraries are fetched separately under their upstream terms. The repository includes no meeting data or credentials. This is a development build. Shipping to other people needs signed release distribution, protected model provisioning, a permissions and licence review, and device validation.
