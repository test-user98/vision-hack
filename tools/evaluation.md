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
