---
name: minutes-benchmark
description: Compare offline Minutes Android speech or notes models, language hints and decoder settings on a fixed Galaxy S25 meeting suite. Use for transcription errors, speaker coverage, latency, RAM, note quality and release readiness in vision-hack.
---

# Minutes benchmark

Work from the vision-hack checkout. Read AGENTS.md and tools/evaluation.md. A new model needs an adapter and a pinned pack in this project before measurement. A profile change alone tests the current model. Keep the recorded evidence, references, generated text, hashes and USB logs private. Use only authorised test audio. Never export meeting content from the phone.

## Choose the test

For existing results, compare complete numeric logs locally. For a new candidate, record the intended change, keep Auto for mixed speech, and hold the device, scorer, fixtures and environment constant. Change one variable per comparison. Labels in this suite are reference IDs, independent of WAV order. The private JSON and adjacent PCM digest map must exist. If absent, obtain the matching annotations before reporting WER.

Run this preflight without a phone. The current suite has four English meeting excerpts, two short Hinglish clips and no Hindi-only reference. Adjust the directory and explicit language IDs for another labelled suite. Omit the Hinglish switches if the other IDs do not all represent English.

```sh
AUDIO="$HOME/Desktop/vision-hack-test-recording"
python3 tools/benchmark.py --verify-only --directory "$AUDIO" --hinglish 9 --hinglish 10 --paced-fixture 4
```

For authorised USB work, use one connected, idle, unlocked test phone and one job at a time. A deployment updates the debug app in place. Instrumentation restarts the app. Keep USB connected through relaunch. If interrupted, stop and resolve the exact test UUID in the cleanup message before retrying. Never clear app data. Choose fresh run IDs. These examples compare the same recogniser at two sensitivities.

```sh
python3 tools/benchmark.py --run base1 --deploy --profile balanced --directory "$AUDIO" --paced-fixture 4 --hinglish 9 --hinglish 10 &&
python3 tools/benchmark.py --run trial1 --against base1 --profile recall --directory "$AUDIO" --paced-fixture 4 --hinglish 9 --hinglish 10
```

Use --deploy again when the candidate APK, test or weights changed. For a different model, use its actual adapter, same decoder settings where meaningful and a new run ID. Verify the expected pack and build fingerprints in .local/benchmarks/RUN/run.json. A changed scorer requires re-running both versions. Omitting --paced-fixture from **both** commands gives an accuracy-only comparison with no live timing claim. The suite always tests the notes model separately on a known transcript. The five-minute replay additionally exercises speech through notes.

## Make the decision

Read the candidate comparison.json and numeric metrics.log. The signed difference is candidate minus baseline. Inspect checks.status for both runs. The comparison command exits successfully when the data is comparable, even if quality gates failed. For older numeric-only logs, use the command below after independently verifying source identity. Equal word counts alone do not establish identical recordings.

```sh
python3 tools/compare_benchmarks.py BASELINE.log CANDIDATE.log --hinglish 9,10
```

- Report the build and model versions, device, profiles, fixture coverage and missing evidence. Treat incomplete runs as incomplete. Never average only successes. Keep Mac probes separate from phone results.
- Compare pooled and per-language WER, substitutions, deletions and insertions. Split deletions by solo and overlapping reference words when available. Compare speaker agreement on **all** timed words and coverage alongside accuracy on assigned words. These are midpoint scores. Flag lost names, dates, amounts and changed owners manually. Human corrections are biased towards uncertain clips and cannot establish meeting-wide WER.
- Report unpaced RTFx, first callback, stable callback p95 and sample count, post-stop time, stage timings and sampled PSS. The callback uses model timestamps, excludes missed words and precedes rendering. The five-minute replay target is p95 at most 3 seconds and under 60 seconds after Stop. Flag unavailable fields. Measure actual on-screen delay and battery separately.
- Check the app tests, synthetic known-answer hits, evidence validity, skipped owners, superseded deadlines and dropped proposals. Compare real notes to human-labelled decisions and actions, including evidence playback. Missing labels mean unknown quality even with valid citations. For aligned annotations use tools/score.py as described in tools/evaluation.md.
- Before a release recommendation, verify a new three-person bilingual meeting unplugged in airplane mode, interruptions, saved audio recovery and a 30-minute endurance session. Check thermal behaviour, storage, permissions and incorrect claims. Keep human confirmation for changes to defaults, training, cloud sync and publication. Passing automation alone never promotes a model.
