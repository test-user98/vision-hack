#!/usr/bin/env python3
"""Compare two local measure.py numeric JSONL logs. Does not select or promote a model.

Rates are percentages, differences are candidate minus baseline (percentage points
for rates). RTFx excludes diarisation. Speaker rates use timed word midpoints only.
With --hinglish, all remaining fixtures form the English group.
"""

import argparse
import json
import os
import re
import stat
import sys

if __package__:
    from . import measure, rehearse
else:
    import measure
    import rehearse


PROFILE = {"recall", "english"}
SPLIT = measure.DELETION_SPLIT
SCORE = (measure.SCORES | {"fixture"}) - PROFILE - SPLIT
REPLAY = (rehearse.METRICS | {"fixture", "points"}) - PROFILE
QUALITY = rehearse.QUALITY_KEYS | {"quality", "quality_pass"}
APP = {"synthetic_started", "synthetic_passed", "synthetic_failed", "synthetic_ok"}
DIAGNOSTIC = {"test_class", "test_method", "status", "error_code", "test_line"}
TOTALS = ("duration_ms", "asr_ms", "diarization_ms", "ref_words", "hyp_words",
          "substitutions", "deletions", "insertions")
MISSING = {"status": "missing"}


class Invalid(ValueError):
    """Only fixed messages may be printed, never file names or content."""


def require(condition, reason="Invalid numeric counters."):
    if not condition:
        raise Invalid(reason)


def pairs(items):
    row = dict(items)
    require(len(row) == len(items), "Duplicate field.")
    return row


def rows(path):
    try:
        with os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as file:
            info = os.fstat(file.fileno())
            require(stat.S_ISREG(info.st_mode) and info.st_size <= 8 * 1024 * 1024)
            for line in file:
                if not line.strip():
                    continue
                row = json.loads(line.decode("utf-8"), object_pairs_hook=pairs)
                require(isinstance(row, dict) and all(
                    type(v) is int and -10 <= v <= 2**63 - 1 for v in row.values()))
                yield row
    except Invalid:
        raise
    except (OSError, ValueError, RecursionError, OverflowError):
        raise Invalid("Unreadable log or invalid numeric JSON.") from None


def profile(row, legacy=False):
    if not PROFILE.intersection(row):
        return (None, None) if legacy else (0, 0)
    require(PROFILE.issubset(row) and row["recall"] in (0, 1) and row["english"] in (0, 1))
    return row["recall"], row["english"]


def speaker_totals(row):
    return tuple(sum(row[f"speaker_{r}{c}"] for c in range(6)) for r in range(4))


def validate_score(row):
    require(min(row.values()) >= 0 and row["ok"] == 1, "A measurement failed or has invalid counts.")
    ref, hyp = row["ref_words"], row["hyp_words"]
    sub, deleted, inserted = (row[k] for k in ("substitutions", "deletions", "insertions"))
    require(row["fixture"] > 0 and 0 < row["duration_ms"] <= 1_800_000
            and row["asr_ms"] > 0 and row["diarization_ms"] > 0)
    require(0 < ref <= 12_000 and hyp <= 12_000 and ref * hyp <= 64_000_000
            and sub + deleted <= ref and ref - deleted == hyp - inserted
            and sub + deleted + inserted <= max(ref, hyp), "Inconsistent word counts.")
    speakers = speaker_totals(row)
    used = sum(any(row[f"speaker_{r}{c}"] for r in range(4)) for c in range(5))
    require(sum(n > 0 for n in speakers) == row["ref_speakers"]
            and sum(speakers) == (ref if row["ref_speakers"] else 0)
            and used <= row["hyp_speakers"] <= 12_000, "Inconsistent speaker counts.")
    if SPLIT.issubset(row):
        require(measure.valid_deletion_split(row, bool(row["ref_speakers"])), "Invalid overlap partition.")


def status(passed, **details):
    return dict(status="passed" if passed else "failed", **details)


def known_answer(row):
    if row == {"quality": 1, "quality_pass": 0, "runner_failures": 1}:
        return status(False, runner_failures=1)
    require(row.keys() == QUALITY and min(row.values()) >= 0 and row["quality"] == 1
            and row["ok"] in (0, 1) and row["quality_pass"] in (0, 1))
    hits = [row[k] for k in rehearse.QUALITY_HITS]
    require(max(hits) <= 1 and row["facts"] == row["points"] + row["tasks"] + row["decisions"]
            and row["valid_refs"] <= row["facts"] and sum(hits) <= row["facts"] - row["review"]
            and hits[0] <= row["decisions"] and sum(hits[1:]) <= row["tasks"])
    passed = (row["ok"] == 1 and row["points"] > 0 and all(hits)
              and row["facts"] == row["valid_refs"]
              and row["failures"] == row["stale_hits"] == row["dropped_hits"] == 0)
    require(row["quality_pass"] == int(passed), "Contradictory known-answer result.")
    return status(passed, **{key: row[key] for key in rehearse.QUALITY_HITS})


def replay(row):
    """Apply the same five-minute live thresholds to new runs and historical records."""
    require((row.keys() == REPLAY or row.keys() == REPLAY | PROFILE)
            and all(type(v) is int and v <= 2**63 - 1 for v in row.values()))
    profile(row)
    missing = {"elapsed_ms", "after_stop_ms", "first_partial_ms", "partial_lag_p95_ms",
               "asr_ms", "diarization_ms", "notes_ms"}
    require(all(v >= (-1 if k in missing else 0) for k, v in row.items()))
    require(row["ok"] in (0, 1) and row["paced"] in (0, 1) and row["fixture"] > 0
            and 0 < row["duration_ms"] <= 1_800_000 and row["review"] <= row["facts"]
            and row["facts"] == row["points"] + row["decisions"] + row["tasks"]
            and row["missing_evidence"] <= row["facts"] and row["speakers"] <= row["turns"]
            and row["overlaps"] <= row["turns"] and row["after_stop_ms"] <= row["elapsed_ms"])
    require(not row["ok"] or (not row["failures"] and not row["missing_evidence"]
                               and row["speakers"] and row["facts"]))
    lag = row["partial_lag_p95_ms"] if row["partial_samples"] else -1
    stop = row["after_stop_ms"]
    require(not row["paced"] or row["duration_ms"] == 300_000, "Expected five-minute paced replay.")
    passed = (row["ok"] == 1 and row["points"] > 0 and row["paced"] == 1
              and 0 <= lag <= 3000 and 0 <= stop < 60_000)
    details = {k: row[k] if row[k] >= 0 else None for k in (
        "fixture", "duration_ms", "partial_samples", "first_partial_ms", "notes_ms",
        "diarization_ms", "after_stop_ms", "pss_mean_kb", "pss_peak_kb")}
    return status(passed, **details, partial_lag_p95_ms=None if lag < 0 else lag,
                  within_3s=None if lag < 0 else lag <= 3000, under_60s=None if stop < 0 else stop < 60_000)


def read_run(path, baseline=False):
    scores, checks, replays, errors = {}, {}, {}, set()
    reported = None
    profiles = set()
    for row in rows(path):
        keys = row.keys()
        if keys == SCORE | PROFILE or keys == SCORE | PROFILE | SPLIT or (baseline and keys == SCORE):
            validate_score(row)
            if scores:
                require(keys == next(iter(scores.values())).keys(), "Mixed measurement schemas.")
            require(row["fixture"] not in scores, "Duplicate measurement.")
            profiles.add(profile(row, legacy=True))
            scores[row["fixture"]] = row
        elif keys == REPLAY or keys == REPLAY | PROFILE:
            summary = replay(row)
            key = (row["paced"], row["fixture"])
            require(key not in replays, "Duplicate replay.")
            replays[key] = profile(row)
            if row["paced"]:
                require("paced" not in checks, "Multiple paced runs.")
                checks["paced"] = summary
        elif keys == DIAGNOSTIC or keys == DIAGNOSTIC | {"frame_code"}:
            case = (row["test_class"], row["test_method"])
            require(case not in errors and -9 <= row["status"] < 0
                    and all(0 <= v <= 9999 for k, v in row.items() if k != "status"))
            errors.add(case)
        elif keys == APP:
            require("app" not in checks and min(row.values()) >= 0 and row["synthetic_ok"] in (0, 1))
            started, passed, failed = (row["synthetic_" + k] for k in ("started", "passed", "failed"))
            require(started == passed + failed and (not row["synthetic_ok"] or started > 0 and failed == 0),
                    "Contradictory app test result.")
            checks["app"] = status(row["synthetic_ok"], started=started, passed_count=passed, failed_count=failed)
        elif "quality" in row:
            require("known_answer" not in checks, "Duplicate known-answer check.")
            checks["known_answer"] = known_answer(row)
        elif keys == {"launched", "checks_ok"}:
            require("launch" not in checks and row["checks_ok"] in (0, 1) and row["launched"] in (0, 1))
            reported = row["checks_ok"]
            checks["launch"] = status(row["launched"])
        else:
            raise Invalid("Unexpected log schema.")
    require(scores, "Missing measurements.")
    require(len(profiles) == 1, "Mixed profiles.")
    selected = profiles.pop()
    require(all(mode == ((0, 0) if selected == (None, None) else selected) for mode in replays.values()),
            "Replay profile differs from measured profile.")
    if "paced" in checks:
        fixture = checks["paced"]["fixture"]
        require(fixture in scores and scores[fixture]["duration_ms"] == 300_000,
                "Paced replay does not match a five-minute measurement.")
    if errors:
        require(checks.get("app", {}).get("failed_count") == len(errors), "Incomplete app results.")
    if reported:
        require(all(checks[k]["status"] != "failed" for k in ("known_answer", "app") if k in checks),
                "Contradictory checks.")
    required = {"known_answer", "app", "launch"}
    summary = {name: checks.get(name, MISSING.copy()) for name in ("known_answer", "paced", "app", "launch")}
    failed = reported == 0 or any(check["status"] == "failed" for check in checks.values())
    complete = required.issubset(checks)
    summary["checks"] = dict(status="failed" if failed else "passed" if complete else "missing",
                             reported_ok=reported)
    summary.update(profile=dict(recall=selected[0], english=selected[1]), fixtures=sorted(scores))
    return scores, summary


def ratio(n, d, scale=1):
    return round(scale * n / d, 6) if d else None


def aggregate(rows):
    totals = {key: sum(row[key] for row in rows) for key in TOTALS}
    timed = [r for r in rows if r["ref_speakers"]]
    words = sum(r["ref_words"] for r in timed)
    matched = sum(r[f"speaker_{i}{i}"] for r in timed for i in range(4))
    abstained = sum(r[f"speaker_{i}5"] for r in timed for i in range(4))
    assigned = words - abstained
    edits = totals["substitutions"] + totals["deletions"] + totals["insertions"]
    for key in SPLIT:
        totals[key] = sum(r[key] for r in timed) if timed and key in timed[0] else None
    for part in ("solo", "overlap"):
        totals[part + "_deletion_pct"] = ratio(totals[part + "_deletions"], totals[part + "_ref_words"], 100)
    return dict(totals, wer_pct=ratio(edits, totals["ref_words"], 100),
                rtfx=ratio(totals["duration_ms"], totals["asr_ms"]),
                speaker_words=words, speaker_matched=matched, speaker_unassigned=abstained,
                speaker_coverage_pct=ratio(assigned, words, 100),
                speaker_agreement_pct=ratio(matched, words, 100),
                speaker_assigned_accuracy_pct=ratio(matched, assigned, 100))


def compare(baseline, candidate, hinglish=()):
    left, before = read_run(baseline, baseline=True)
    right, after = read_run(candidate)
    require(left.keys() == right.keys(), "Fixture sets differ.")
    if "fixture" in before["paced"] and "fixture" in after["paced"]:
        require(before["paced"]["fixture"] == after["paced"]["fixture"], "Paced fixtures differ.")
    for i, a in left.items():
        b = right[i]
        require(all(a[k] == b[k] for k in ("duration_ms", "ref_words", "ref_speakers"))
                and speaker_totals(a) == speaker_totals(b), "Reference or duration mismatch.")
        if SPLIT.issubset(a) and SPLIT.issubset(b):
            require(a["overlap_ref_words"] == b["overlap_ref_words"], "Overlap references differ.")
    ids = set(left)
    selected = list(hinglish)
    require(all(type(i) is int and i in ids for i in selected) and len(set(selected)) == len(selected),
            "Unknown or duplicate Hinglish fixture.")
    subsets = {"all": ids, "five_minute": {i for i in ids if left[i]["duration_ms"] == 300_000}}
    if selected:
        subsets.update(hinglish=set(selected), english=ids.difference(selected))
    groups = {}
    for name, indices in subsets.items():
        if not indices:
            groups[name] = None
            continue
        a, b = (aggregate([scores[i] for i in sorted(indices)]) for scores in (left, right))
        delta = {k: None if a[k] is None or b[k] is None else round(b[k] - a[k], 6) for k in a}
        groups[name] = dict(baseline=a, candidate=b, delta=delta)
    return dict(baseline=before, candidate=after, groups=groups, human_review_required=True)


class Parser(argparse.ArgumentParser):
    def error(self, message):
        raise Invalid("Expected baseline and candidate logs and optional --hinglish 9,10.")


def main(argv=None):
    parser = Parser(description=__doc__, allow_abbrev=False)
    parser.add_argument("baseline")
    parser.add_argument("candidate")
    parser.add_argument("--hinglish", metavar="IDS")
    try:
        args = parser.parse_args(argv)
        ids = []
        if args.hinglish is not None:
            require(re.fullmatch(r"[1-9][0-9]{0,18}(?:,[1-9][0-9]{0,18})*", args.hinglish),
                    "Invalid fixture list.")
            ids = list(map(int, args.hinglish.split(",")))
        print(json.dumps(compare(args.baseline, args.candidate, ids), sort_keys=True, allow_nan=False))
    except Invalid as exc:
        print(str(exc), file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
