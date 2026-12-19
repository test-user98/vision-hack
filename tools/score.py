#!/usr/bin/env python3
"""Compare pre-aligned meeting fixtures locally. Emit aggregate metrics only."""
import argparse
from collections import Counter
from functools import lru_cache
import json
from math import ceil
from pathlib import Path
import sys
import unicodedata


def require(condition):
    if not condition:
        raise ValueError("Invalid evaluation input")


def integer(value):
    return type(value) is int and value >= 0


def canonical(value):
    """Case, whitespace, Unicode compatibility forms and decimal digits only."""
    require(isinstance(value, str) and value.strip())
    value = unicodedata.normalize("NFKC", value).casefold()
    return " ".join("".join(str(unicodedata.decimal(c, c)) for c in value).split())


def words(text):
    # Mark characters are essential for Devanagari vowels and conjuncts.
    if not text.strip():
        return []
    text = canonical(text).replace("’", "'")
    tokens = []
    for i, char in enumerate(text):
        if unicodedata.category(char)[0] in "LMN":
            tokens.append(char)
        elif char in ("'", ".") and 0 < i < len(text) - 1 and (
            (char == "'" and text[i - 1].isalpha() and text[i + 1].isalpha())
            or (char == "." and text[i - 1].isdecimal() and text[i + 1].isdecimal())
        ):
            tokens.append(char)
        elif char not in ("\u200c", "\u200d"):
            tokens.append(" ")
    return "".join(tokens).split()


def edits(ref, hyp):
    """Word-level Levenshtein distance with one running row."""
    if len(hyp) > len(ref):
        ref, hyp = hyp, ref
    row = list(range(len(hyp) + 1))
    for i, left in enumerate(ref, 1):
        previous, row = row, [i]
        for j, right in enumerate(hyp, 1):
            row.append(min(row[-1] + 1, previous[j] + 1, previous[j - 1] + (left != right)))
    return row[-1]


def turn_index(document):
    require(isinstance(document, dict) and isinstance(document["turns"], list))
    index = {}
    for turn in document["turns"]:
        require(isinstance(turn, dict) and integer(turn["id"]) and turn["id"] not in index)
        require(isinstance(turn["text"], str))
        label = turn.get("speaker")
        index[turn["id"]] = (words(turn["text"]),
                             canonical(label).removeprefix("speaker ") if label is not None else None)
    return index


def align_speakers(ref, hyp):
    """Maximum number of matching labelled turns under one global injective mapping."""
    pairs = Counter((hyp[i][1], ref[i][1]) for i in ref.keys() & hyp.keys()
                    if ref[i][1] is not None and hyp[i][1] is not None)
    actual = sorted({a for a, _ in pairs})
    expected = sorted({b for _, b in pairs})
    # Bounded subset DP for a small-room benchmark. Do not time-weight turns like DER.
    require(max(len(actual), len(expected)) <= 12)

    @lru_cache(None)
    def best(i, used):
        if i == len(actual):
            return 0, ()
        optimum = best(i + 1, used)
        for j, label in enumerate(expected):
            n = pairs[actual[i], label]
            if not n or used & (1 << j):
                continue
            score, mapping = best(i + 1, used | (1 << j))
            if score + n > optimum[0]:
                optimum = score + n, ((actual[i], label),) + mapping
        return optimum

    correct, assignment = best(0, 0)
    return correct, dict(assignment)


def ratio(n, d):
    return round(n / d, 6) if d else None


def fact_keys(facts, labels=None):
    require(isinstance(facts, list))
    keys = {"ACTION": Counter(), "DECISION": Counter()}
    for f in facts:
        require(isinstance(f, dict) and f["type"] in ("ACTION", "POINT", "DECISION"))
        require(type(f.get("review", False)) is bool)
        text = canonical(f["text"])
        if f["type"] == "POINT":
            continue
        key = (text,)
        if f["type"] == "ACTION":
            owner = canonical(f["owner"]) if f.get("owner") is not None else None
            if labels is not None and owner and owner.startswith("speaker "):
                label = labels.get(owner[len("speaker "):])
                owner = ("speaker " + label) if label is not None else ("unmapped",)
            due = canonical(f["due"]) if f.get("due") is not None else None
            key = text, owner, due
        if f.get("review", False):
            require(labels is not None)
            key = ("unresolved", key)  # Never equate uncertainty with an explicitly open task.
        keys[f["type"]][key] += 1
    return keys


def pr(expected, actual):
    hits = sum((expected & actual).values())
    n, m = sum(expected.values()), sum(actual.values())
    return {"expected": n, "predicted": m, "correct": hits,
            "precision": ratio(hits, m), "recall": ratio(hits, n)}


def timings(expected, actual):
    reference, recorded = expected.get("durationMs"), actual.get("durationMs")
    ready, samples = actual.get("notesReadyMs"), actual.get("firstCorrectWordMs", [])
    require(all(x is None or integer(x) for x in (reference, recorded, ready)))
    require(isinstance(samples, list) and all(integer(x) for x in samples))
    p95 = sorted(samples)[ceil(len(samples) * .95) - 1] if samples else None
    return {
        "expectedDurationMs": reference, "recordedDurationMs": recorded,
        "durationDeltaMs": None if None in (reference, recorded) else recorded - reference,
        "wordLatencySamples": len(samples), "wordLatencyP95Ms": p95,
        "wordGoalMet": None if p95 is None else p95 <= 1500,
        "wordCeilingMet": None if p95 is None else p95 <= 3000,
        "notesReadyMs": ready, "notesGoalMet": None if ready is None else ready <= 45000,
        "notesDeadlineMet": None if ready is None else ready < 60000,
    }


def score(expected, actual):
    ref, hyp = turn_index(expected), turn_index(actual)
    n = sum(len(tokens) for tokens, _ in ref.values())
    errors = sum(edits(ref.get(i, ([],))[0], hyp.get(i, ([],))[0]) for i in ref.keys() | hyp.keys())
    correct, labels = align_speakers(ref, hyp)
    labelled = sum(label is not None for _, label in ref.values())
    targets, results = fact_keys(expected["facts"]), fact_keys(actual["facts"], labels)
    valid = 0
    for fact in actual["facts"]:
        ids = fact.get("evidence")
        if (isinstance(ids, list) and ids and all(integer(i) and i in hyp for i in ids)
                and len(set(ids)) == len(ids)):
            valid += 1
    return {
        "transcript": {"referenceWords": n, "wordEdits": errors, "wer": ratio(errors, n),
                       "missingTurns": len(ref.keys() - hyp.keys()), "extraTurns": len(hyp.keys() - ref.keys())},
        "speakers": {"labelledTurns": labelled, "correctTurns": correct, "accuracy": ratio(correct, labelled)},
        "actions": pr(targets["ACTION"], results["ACTION"]),
        "decisions": pr(targets["DECISION"], results["DECISION"]),
        "citations": {"facts": len(actual["facts"]), "valid": valid, "invalid": len(actual["facts"]) - valid},
        "timing": timings(expected, actual),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("expected", type=Path)
    parser.add_argument("actual", type=Path)
    args = parser.parse_args()
    try:
        result = score(*(json.loads(p.read_text(encoding="utf-8")) for p in (args.expected, args.actual)))
    except (ValueError, TypeError, KeyError, OSError, RecursionError):
        print("Cannot score input. Check the JSON schema in tools/evaluation.md.", file=sys.stderr)
        return 2
    print(json.dumps(result, indent=2, allow_nan=False))
    return 0


if __name__ == "__main__":
    sys.exit(main())
