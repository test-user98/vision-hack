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
