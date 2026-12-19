# Offline scoring

Use synthetic or licensed test material. Keep private meeting data on the phone. The scorer reads two local JSON files and prints aggregate metrics. It never connects to a service or writes a report. The bundled examples are fictional, with one incorrect word, a stale due date and an invalid citation on purpose. They do not measure any model or device.

Run from the project root with Python 3.9 or later.

```sh
python3 tools/score.py tests/fixtures/expected.json tests/fixtures/actual.json
python3 -m unittest discover -s tests -p test_score.py
```

## Input

Prepare one expected and one actual document per recording. Align turns before scoring and use the same reference ID for corresponding turns. Reserve new IDs for extra observed turns. Keep the initial prediction separate from user corrections.

| Field | Meaning |
| --- | --- |
| `turns` | Array of `{id, text, speaker}`. IDs are unique nonnegative integers. Text is a string. Speaker is an anonymous string label such as `A` or null for unknown. |
| `facts` | Array of `{type, text, owner, due, evidence, review}`. Only type and text are required. Types are `ACTION`, `DECISION` and `POINT`. |
| `owner`, `due` | Use the exact name or `Speaker A`, and the date phrase. Null or omitted means open or unspecified. Use `review: true` on uncertain predictions. |
| `evidence` | Array of supporting integer turn IDs, checked against actual turns. |
| `durationMs` | Optional recording length in each document. Delta is actual minus expected. Length alone cannot prove uninterrupted capture. |
| `firstCorrectWordMs` | Optional array in actual. Each sample is elapsed milliseconds from the end of a spoken word to its first correct display. Include slow samples. Missed words contribute to WER. |
| `notesReadyMs` | Optional elapsed milliseconds from Stop until both notes and actions are usable. |

All times are nonnegative integers. Missing measurements and rates with zero denominator produce null. Invalid input exits with status 2.

## Interpretation

- WER is the sum of word edits across aligned turns divided by reference word count. Missing and extra turns contribute deletions and insertions. Unicode NFKC, case folding, decimal digits and punctuation are normalised. Hindi vowel marks are retained. Scripts are not transliterated.
- Speaker accuracy uses one optimal one-to-one label mapping for the recording, supporting up to 12 matched speaker labels per side. Each labelled reference turn counts equally. Missing labels count as misses. This does not measure duration-based diarisation error or simultaneous speaker separation.
- Actions require the full task, mapped owner and deadline tuple. Decisions require matching text. Comparisons fold case, whitespace, Unicode forms and decimal digits. Duplicates count separately. Uncertain predictions count as attempts without credit.
- Citation validity requires at least one ID, no duplicates and every ID present in actual turns. Check semantic support separately by listening to the audio. Citation validity is independent of tuple accuracy.
- The nearest-rank p95 word latency goal is ≤1,500 ms with a ceiling of 3,000 ms. Notes aim for ≤45,000 ms and must finish in under 60,000 ms. These are project targets.

## Private WAV rehearsal on Android

Use test recordings already on the development Mac. Do not export real meeting audio from the phone. Supply a directory outside Git with uncompressed mono 16 kHz signed 16-bit PCM WAV files, each at most 30 minutes. Use an authorised device with the debug app, verified baseline packs and a matching test APK. The Mac setup compiles that APK. Finish active meetings before testing. Android instrumentation can restart the app process.

```sh
python3 tools/rehearse.py --directory "$HOME/Desktop/your-test-wavs" --verify-only
python3 tools/rehearse.py --directory "$HOME/Desktop/your-test-wavs"
python3 tools/rehearse.py --directory "$HOME/Desktop/your-test-wavs" --paced
```

The first command checks container structure, duration, clipping candidates and gaps of digital silence locally. It needs no phone. The second checks the installed app against its Mac APK before sending audio, installs the test APK and sends each sample to temporary app-private storage over USB, shortest first. It runs the real baseline recogniser, speaker labelling and notes code. The last option feeds frames at normal speed. Run these checks separately from the airplane-mode demo. The test uses no microphone and does not create meetings in the library. It filters the instrumented result on the phone and passes only numeric fields back to the development Mac. Cleanup targets both temporary files for the current UUID. If USB disconnects, verify cleanup for that UUID after reconnecting.

| Measurement | Interpretation |
| --- | --- |
| First partial | Time from the start of a paced clip to the first provisional text, including any leading silence and model load. This cannot measure word accuracy or display latency. |
| After stop | On a paced run, time from the end of file delivery to the end of the pipeline. Fast replay includes processing the entire recording. Neither includes rendering the notes screen. |
| PSS | Final, arithmetic mean and peak proportional set size of the instrumentation process in KiB. The mean uses half-second samples plus the final reading. Live capture uses an additional Android process. Sampling may miss short peaks. |
| Speakers and overlaps | Counts only. Compare against a reference before reporting speaker accuracy. |
| Missing evidence | A structural check that all cited turn IDs exist. A true statement still requires listening to those intervals. |
| Validation failures | Counts model outputs that needed rejection or review. A low count alone cannot establish quality. |

A result with no runtime failure is a smoke test. A live, unplugged, independently scored meeting is the acceptance test.


## Development benchmark on 19 December 2026

A disposable Mac CPU harness used the verified 560 ms INT8 recogniser weights with three CPU threads, an approximate standalone NeMo feature path, automatic language and endpoint resets. It processed five WAV inputs totalling 1,080 seconds in 80.26 seconds. Model load took about 0.58 seconds separately. The 300-second input took 21.99 seconds. Median per-chunk compute time was 40.73 ms and p95 was 43.20 ms. Peak process RSS was 1,022 MiB, including full-file test buffers. These figures exclude microphone capture, UI, speaker labelling and note generation. The Mac harness remains local. It provides a throughput check only.

The two-minute bilingual input produced only Devanagari text tokens in automatic mode. With an English hint the number of windows emitting text fell from 178 to 119. Use Auto for mixed speech and check task names, numbers and dates against playback. No ground-truth transcripts were supplied for these files, so there is no measured word error rate or speaker accuracy here. Test the production path on the phone before making performance claims.


The same five recordings also exercised local pyannote segmentation and TitaNet embeddings separately. The Mac used two CPU threads. Processing took 9.25 seconds plus 0.10 seconds of model startup and peaked at 460 MiB process RSS. All 369 embeddings were finite and nonzero. In a separate five-minute run the model estimated 237.7 seconds of speech, including 11.3 seconds of overlapping voices. This measures signal processing before speaker clustering. It does not verify attribution or simultaneous word recovery.

## First S25 baseline

At c070144 the handset ran five unpaced replays from app-private temporary files. All five produced a transcript. None produced a summary point. A dash means the notes stage did not complete normally. Samples include the model runtime in the instrumentation process, which differs from running the recorder and interface alongside the isolated inference process.

| Clip | Duration | ASR | Speaker pass | Notes | Labels | Facts for review | Mean / peak PSS (GiB) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 60 s | 12.67 s | 2.88 s | 10.79 s | 4 | 1 action | 0.85 / 1.37 |
| 2 | 120 s | 26.96 s | 3.91 s | — | 9 | 0 | 0.88 / 1.37 |
| 3 | 120 s | 30.17 s | 6.66 s | — | 1 | 0 | 0.79 / 1.37 |
| 4 | 300 s | 68.76 s | 14.67 s | — | 12 | 0 | 0.84 / 1.42 |
| 5 | 480 s | 102.56 s | 16.27 s | 9.68 s | 20 | 1 decision | 0.80 / 1.39 |

ASR took 241.109 seconds for 1,080 seconds of audio. The observed runtime provides headroom for streaming. Speed alone does not establish intelligibility, latency or readiness. In unpaced mode the clock starts when all samples are already present. Do not use its after_stop_ms as a live result.

### Changes being evaluated

- Constrain the local model to a structured output. If no supported summary point is available, try one shorter point-only request on the most substantial batch. Validate references, dates, assignments, corrections and withdrawals. A conservative rules pass checks explicit commitments and disputed actions. Counters reflect the combined product. Failed generation never invents a summary.
- Try 0.71 for automatic speaker matching, with no fixed speaker limit. In an approximate Mac clustering sweep, moving from 0.50 to 0.71 reduced raw clusters on the five-minute clip from 12 to 5. It also increased conflicting local overlap assignments from 14 to 34 out of 1,046 frames there and from 25 to 498 out of 7,510 frames on the eight-minute clip. More people may be merged. Compare speaker assignments against real voices. The optional count on Regenerate applies to just that retry.
- The synthetic check requires a summary, a decision, two owners with correct dates, an open action, valid citations and no stale or dropped item. It bypasses speech recognition. The audio checks require at least one point and report review status separately. Neither can verify the semantic accuracy of an arbitrary recording.
- For paced replay, partial_lag_p95_ms estimates the 95th percentile from recogniser word onset to the first callback with the stable word. A revision restarts the changed suffix. Only aligned samples with nonnegative delays count. Compare partial_samples with words. This excludes screen rendering and uses the ASR model’s own timestamps. Measure real live latency against independent audio for acceptance.

After installation, to check the synthetic meeting and only the five-minute clip in real time, use the matching debug packages and the original shortest-first order.

```sh
python3 tools/rehearse.py --directory "$HOME/Desktop/your-test-wavs" --quality --paced --fixture 4
```

## Reference-based speech and speaker checks

Use an external, private JSON file. Its keys are decimal fixture numbers from the shortest-first WAV list. Each value is a list of reference words. Each word contains start and end in milliseconds relative to that clip, a reference speaker from A to D and the word. For example, a fictional one-word reference is `{"1":[[110,430,"B","Hello"]]}`. Confirm the file order and clip offsets first. To preserve fixture IDs as recordings are added, pair reference.json with reference.sha256.json, a JSON object with those same keys and lowercase SHA-256 strings of the raw PCM payloads. Every pinned recording must match exactly once. Keep the reference file outside Git. Do not include any recording without its own verified annotation.

```sh
./gradlew :app:assembleDebugAndroidTest
python3 tools/measure.py --directory "$HOME/Desktop/your-test-wavs" --references .local/ami-check/reference.json
```

Add `--check-app` to run the synthetic storage, timing, scoring and interface tests before the recordings. Keep the handset awake and unlocked during the interface tests. This opt-in benchmark requires a matching, idle, installed debug app. It replaces only the test APK. It sends the selected audio and annotations to a private temporary UUID on the phone. The production recogniser and speaker pass run first. The scorer uses the reference only afterwards. It skips the notes model, microphone and UI. Only aggregate numbers come back. Use `--fixture 4` to measure one input or `--english` to evaluate a fixed language hint. Do not run other phone tests in parallel.

- RTFx is audio duration divided by transcription time, including recogniser start and shutdown. Use the ratio of totals across recordings. Exclude diarisation and note generation.
- Strict word error rate is substitutions plus deletions plus insertions divided by the number of reference words. Normalise case, punctuation, decimal digits and Unicode. Preserve Hindi vowel marks, contractions and script differences. Use chronological word order even during overlap. An entirely missing quiet speaker will count heavily. Different concurrent word orders can both be intelligible while still scoring differently.
- The four rows of speaker_00 through speaker_35 correspond to anonymous reference voices. The first four columns correspond to predicted voices after the best one-to-one mapping for that recording. Column 4 covers unmatched predictions. Column 5 covers gaps, ambiguous, overlapping or unlabelled predictions. Each reference word is checked at its midpoint against the labelled turn intervals, independently of whether the word was recognised correctly. Divide the first four diagonal cells by ref_words for overall agreement. Report abstentions separately. This is a word-midpoint score, distinct from time-based diarisation error rate or calibrated model confidence.

The English development references use the [AMI Meeting Corpus](https://groups.inf.ed.ac.uk/ami/download/) manual annotations v1.6.2, © University of Edinburgh and AMI Consortium, [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Word intervals were clipped to the source times declared in WAV metadata, converted to milliseconds and sorted, with punctuation removed. Independently checked the resulting activity against the [BUTSpeechFIT word-only RTTM references](https://github.com/BUTSpeechFIT/AMI-diarization-setup) described by Landini, Profant, Diez and Burget. No annotations, hypotheses or audio are included in the repository.

For a complete transcription without timestamps, use a digest-pinned object with just a text field in place of the array, such as `{"9":{"text":"File kal bhejunga."}}`. This mode measures word errors only. A zero speaker reference count with a zero matrix means speaker scoring is unavailable. The private development examples also use [Soket Labs CoSHE-Eval](https://huggingface.co/datasets/soketlabs/CoSHE-Eval) and the [Trelis CoSHE-500 subset](https://huggingface.co/datasets/Trelis/CoSHE-500), CC BY-NC 4.0. Do not publish the recordings or incorporate these samples into a commercial model.

## Revised S25 rehearsal at bd497a6

- File playback paced over five minutes reached first text at 4.012 s including any initial silence. Stable callback p95 was 1.049 s over 435 aligned words. End of audio to final notes took 23.781 s including 12.053 s for voice matching and 11.246 s for notes. The process averaged 0.82 GiB with a sampled peak of 1.45 GiB. There were five labels for four annotated speakers. Only one point survived and needed review.
- The two-minute bilingual tutorial had one detected voice, 295 words, 26.918 s of fast ASR and one summary point requiring review. Neither audio replay produced tasks. The recordings have no labelled task list, so no action recall percentage is reported.
- A separate known-answer transcript with three speakers passed all four coverage checks in 4.137 s. All five facts had valid references. This exercises generation, grounding and explicit-commitment recovery together. It excludes speech recognition and speaker attribution.
- The 24 additional device checks initially had 14 passes. The counts alone did not identify the failures. Re-run the synthetic checks before audio using `--check-app` with a matching test APK and an unlocked screen. The updated suite has six additional scorer cases.

## Galaxy S25 reference benchmark at ef6ca4b

Automatic language and the 560 ms encoder. Four English recordings have timed references. Two shorter Hinglish clips have text only. Use the language rows separately for product decisions. There is no Hindi-only reference or representative deployment mix.

| Group | Audio seconds | ASR seconds | RTFx | Reference words | Substitutions | Deletions | Insertions | WER |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| English meetings | 960 | 202.54 | 4.74 | 2,899 | 220 | 1,370 | 11 | 55.2% |
| Hinglish conversations | 77.04 | 19.30 | 3.99 | 281 | 84 | 10 | 1 | 33.8% |
| All six | 1,037.04 | 221.84 | 4.67 | 3,180 | 304 | 1,380 | 12 | 53.3% |

The five-minute meeting alone yielded 46.6% WER at 5.01×. Speaker assignment matched 342 of 727 reference word midpoints. Of 424 assigned positions, 80.7% matched. The other 303 were unassigned. Neither figure is calibrated confidence. The small set and overlapping speech limit generalisation.

The experimental Distant voices profile sets the transducer blank penalty to 1.0 on the same model. This affects all speech. In a separate approximate Mac comparison over the same six clips, WER went from 52.61% to 45.03%. Substitutions increased from 303 to 455 while deletions fell from 1,354 to 948. A 30-second digital silence control emitted zero words for all three settings. Recheck with background noise, real names and dates on the phone before promoting a setting.

Run one opt-in comparison with the handset idle and unlocked. This command also tests the known-answer notes case, which does not use speech recognition. Omit `--recall` for a new baseline. The phone echoes both speech settings. A stale or mismatching response fails validation.

```sh
python3 tools/measure.py --deploy --check-app --quality --recall --directory "$HOME/Desktop/your-test-wavs" --references .local/ami-check/reference.json
```

## What the phone learns from review

Open a meeting, then its options menu and **Diagnostics**. The app keeps the latest 256 fixed-code diagnostic events for that meeting. First text measures recording start to a UI state update, including silence. Unread audio is the pending file backlog. Neither measures word correctness or actual display time. The phone cannot compute WER on unlabelled live speech.

After recording, a rule-based evidence check directs a short question to the reviewer. Tapping Play in the editor links to the cited recording. Confirm, edit, remove or defer. Local diagnostics distinguish confirmations from changes to owner, date or text. The private feedback rows hold the before and after values separately. Deleting a meeting removes its feedback and traces.

On regeneration, only a unique match on the original claim and source contents, speakers, overlap and times can carry a correction. Turn IDs may change. Matching rejections suppress repeat claims. Changed or ambiguous matches need review. A rejected-only replacement cannot erase an existing set of notes. No cross-meeting retraining, remote telemetry or automatic model promotion is enabled.

## Repeated S25 run and the new benchmark

Use the [project benchmark](../skills/minutes-benchmark/SKILL.md) for new comparisons. It binds a stable reference ID to both PCM and annotation digests, fingerprints the scorer, verifies the installed model pack and writes numeric results under .local/benchmarks. A partial or failed run cannot serve as a verified baseline. The standalone comparator also accepts historical numeric-only logs for exploratory analysis. Check fixture identity separately for those older files.

The initial 20/30 device result was superseded by 31/31 checks twice on 6fe2362. The second run used Distant voices with Auto on the same six matched inputs. The phone reported both profile flags. The earlier run predates those flags and used the standard settings. End-of-audio handling also changed. Both ran the same speech weights.

| Sample | Words | Standard WER | Distant WER | Standard S/D/I | Distant S/D/I | Standard RTFx | Distant RTFx |
|---|---:|---:|---:|---|---|---:|---:|
| English | 2,899 | 55.2% | 45.7% | 220/1370/11 | 376/924/24 | 4.74× | 4.59× |
| Hinglish | 281 | 33.8% | 33.8% | 84/10/1 | 85/7/3 | 3.99× | 3.18× |
| All | 3,180 | 53.3% | 44.6% | 304/1380/12 | 461/931/27 | 4.67× | 4.44× |
| Five-minute English subset | 727 | 46.6% | 35.1% | 47/292/0 | 86/162/7 | 5.01× | 4.72× |

Five-minute speaker agreement across all word midpoints went from 342 to 423 out of 727. Unassigned positions fell from 303 to 201. Agreement among assigned positions changed from 80.7% to 80.4%. Neither measure includes transcription correctness. The second phone run did not include pacing or notes on the audio. Its separate known-answer transcript test passed with five valid citations, no superseded date or dropped idea and one validation failure.

A separate Mac sensitivity experiment shared encoder results across penalties 0, 0.5, 0.75 and 1.0. Pooled WER came to 52.61%, 48.55%, 46.51% and 45.03%. Each setting emitted no words on 60 seconds of digital silence. For timed English reference words, the original decoder missed 723/1,047 during overlap and 620/1,852 otherwise. Penalty 1.0 missed 572/1,047 and 370/1,852 respectively. Overlap means a different reference speaker was active at the word midpoint. Alignment order can change which word counts as deleted. These measurements motivate a separate solo/overlap breakdown on Android. The new counters require rebuilding the test APK. Untimed references give no overlap rate.

## Reading the speech scores

WER = (substitutions + deletions + insertions) / reference words. Score against the complete independent reference. Missing the end counts as deletions whether audio stopped or the recogniser missed the speech. Use the saved audio and capture-gap counters to distinguish those. Ignore case and ordinary sentence punctuation, retain internal apostrophes and decimal points, and map decimal digits across scripts. Number words and digits can still differ. Speaker assignment, punctuation quality, latency and task correctness are separate checks. Never infer live WER from a confidence score.

Use the short paired screen on one idle and unlocked phone after staging the optional packs. It uses reference IDs 4, 9 and 10, with 727 English-meeting words and 281 mixed-conversation words. Run the full six-clip comparison before promotion. These runs are unpaced. Rehearse live latency separately.

```sh
tools/speech-sweep.sh "$HOME/Desktop/vision-hack-test-recording" --verify-only
tools/speech-sweep.sh "$HOME/Desktop/vision-hack-test-recording"
```

Add --full for six inputs. Add --trelis only after verifying its separate pack. Parakeet is an English control. Compare English and mixed groups separately. These candidates never replace live speech during a recording. A passed synthetic transcript cannot establish task recall from audio. For the live meeting count missed and invented tasks, incorrect owners, incorrect final dates, omitted decisions, unsupported headlines, valid evidence and dropped proposals before editing.
