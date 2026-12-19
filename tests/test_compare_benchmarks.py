"""Only fabricated numeric counters, without a device, recordings or a network."""

import contextlib
import io
import json
from pathlib import Path
import tempfile
import unittest

from tools import compare_benchmarks as cb


def score(**changes):
    row = dict.fromkeys(cb.SCORE | cb.PROFILE, 0)
    row.update(fixture=4, duration_ms=300_000, asr_ms=60_000, diarization_ms=2_000,
               ref_words=100, hyp_words=83, substitutions=4, deletions=20, insertions=3,
               ref_speakers=2, hyp_speakers=2, speaker_00=40, speaker_01=5, speaker_05=5,
               speaker_10=5, speaker_11=30, speaker_15=15, ok=1)
    return dict(row, **changes)


def text_only():
    return score(fixture=9, duration_ms=20_000, asr_ms=4_000, ref_speakers=0,
                 speaker_00=0, speaker_01=0, speaker_05=0, speaker_10=0, speaker_11=0, speaker_15=0,
                 ref_words=10, hyp_words=12, substitutions=0, deletions=1, insertions=3)


def paced(**changes):
    row = dict.fromkeys(cb.REPLAY, 0)
    row.update(fixture=4, ok=1, paced=1, duration_ms=300_000, elapsed_ms=313_000, after_stop_ms=13_000,
               partial_samples=3, partial_lag_p95_ms=900, first_partial_ms=3_000, turns=8, speakers=2,
               words=83, facts=2, points=2)
    return dict(row, **changes)


def quality(**changes):
    row = dict.fromkeys(cb.QUALITY, 0)
    row.update(quality=1, ok=1, quality_pass=1, points=1, decisions=1, tasks=3, facts=5,
               valid_refs=5, decision_hit=1, corrected_hit=1, second_hit=1, open_hit=1)
    return dict(row, **changes)


APP = dict(synthetic_started=31, synthetic_passed=31, synthetic_failed=0, synthetic_ok=1)
SPLIT = dict(solo_ref_words=60, overlap_ref_words=40, solo_deletions=6, overlap_deletions=14)


class ComparisonTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.left = Path(temp.name) / "PRIVATE_left"
        self.right = Path(temp.name) / "PRIVATE_right"
        self.write(self.left, score())
        self.write(self.right, score())

    def write(self, path, *rows):
        path.write_text("".join(json.dumps(row) + "\n" for row in rows))

    def rejected(self, *rows):
        self.write(self.right, *rows)
        with self.assertRaises(cb.Invalid):
            cb.compare(self.left, self.right)

    def test_weighted_groups_and_legacy_s25_input(self):
        legacy = lambda row: {k: v for k, v in row.items() if k not in cb.PROFILE}
        self.write(self.left, legacy(text_only()), legacy(score()))
        new = score(recall=1, asr_ms=100_000, substitutions=6, **SPLIT)
        other = dict(text_only(), recall=1, **dict.fromkeys(cb.SPLIT, 0))
        self.write(self.right, new, other)
        result = cb.compare(self.left, self.right, [9])
        self.assertTrue(result["human_review_required"])
        self.assertIsNone(result["baseline"]["profile"]["english"])
        self.assertEqual(result["candidate"]["profile"]["recall"], 1)
        self.assertEqual(result["candidate"]["app"]["status"], "missing")
        group = result["groups"]
        self.assertEqual(group["all"]["baseline"]["wer_pct"], round(3100 / 110, 6))
        self.assertEqual(group["all"]["candidate"]["rtfx"], round(320 / 104, 6))
        self.assertEqual(group["all"]["candidate"]["speaker_coverage_pct"], 80)
        self.assertEqual(group["all"]["candidate"]["speaker_agreement_pct"], 70)
        self.assertEqual(group["all"]["candidate"]["speaker_assigned_accuracy_pct"], 87.5)
        self.assertEqual(group["english"]["delta"]["wer_pct"], 2)
        self.assertEqual(group["five_minute"]["candidate"]["solo_deletion_pct"], 10)
        self.assertEqual(group["five_minute"]["candidate"]["overlap_deletion_pct"], 35)
        self.assertIsNone(group["five_minute"]["delta"]["solo_deletion_pct"])
        self.assertIsNone(group["hinglish"]["candidate"]["speaker_agreement_pct"])
        self.assertIsNone(group["hinglish"]["candidate"]["solo_deletion_pct"])

    def test_checks_missing_failed_and_paced_sentinels(self):
        self.write(self.left, score(), APP, quality(), paced())
        self.write(self.right, score(), dict(APP, synthetic_passed=30, synthetic_failed=1, synthetic_ok=0),
                   dict(quality=1, quality_pass=0, runner_failures=1),
                   paced(partial_samples=0, partial_lag_p95_ms=-1, first_partial_ms=-1),
                   dict(launched=1, checks_ok=0))
        report = cb.compare(self.left, self.right)
        self.assertEqual(report["baseline"]["known_answer"]["status"], "passed")
        self.assertEqual(report["baseline"]["app"]["status"], "passed")
        self.assertTrue(report["baseline"]["paced"]["within_3s"])
        self.assertEqual(report["candidate"]["known_answer"]["status"], "failed")
        self.assertEqual(report["candidate"]["app"]["status"], "failed")
        self.assertIsNone(report["candidate"]["paced"]["within_3s"])
        self.assertIsNone(report["candidate"]["paced"]["first_partial_ms"])
        self.assertEqual(report["candidate"]["launch"]["status"], "passed")
        self.assertEqual(report["candidate"]["checks"]["status"], "failed")
        self.assertEqual(report["candidate"]["paced"]["status"], "failed")
        self.write(self.right, score(), paced(paced=0))
        self.assertEqual(cb.compare(self.left, self.right)["candidate"]["paced"]["status"], "missing")

    def test_startup_counters_are_optional_and_never_fabricated(self):
        self.assertIsNone(cb.replay(paced())["stt_load_ms"])
        self.assertEqual(cb.replay(paced(stt_load_ms=440))["stt_load_ms"], 440)
        warm = paced(stt_load_ms=606, startup_backlog_ms=530, first_input_ms=0)
        self.write(self.right, score(), warm)
        details = cb.compare(self.left, self.right)["candidate"]["paced"]
        for key in cb.STARTUP:
            self.assertEqual(details[key], warm[key])
            self.assertIsNone(cb.replay(paced(**{key: -1}))[key])
            with self.assertRaises(cb.Invalid):
                cb.replay(paced(**{key: -2}))
        for bad in [dict(first_input_ms=300001), dict(startup_backlog_ms=300001), dict(paced=0, first_input_ms=1)]:
            with self.assertRaises(cb.Invalid):
                cb.replay(paced(**bad))

    def test_pooled_memory_and_empty_windows_are_not_extrapolated(self):
        current = dict(score(**SPLIT), **dict.fromkeys(cb.VARIANTS, 0), pss_samples=3,
                       pss_mean_kb=200, pss_peak_kb=240, empty_active_windows=1)
        current["turbo"] = 1
        other = dict(current, fixture=5, pss_samples=1, pss_mean_kb=100, pss_peak_kb=300,
                     empty_active_windows=2)
        self.write(self.left, score(), score(fixture=5))
        self.write(self.right, current, other)
        report = cb.compare(self.left, self.right)
        self.assertTrue(report["baseline"]["historical"])
        self.assertIsNone(report["same_device_and_inputs"])
        totals = report["groups"]["all"]
        self.assertEqual(totals["candidate"]["pss_samples"], 4)
        self.assertEqual(totals["candidate"]["pss_mean_kb"], 175)
        self.assertEqual(totals["candidate"]["pss_peak_kb"], 300)
        self.assertEqual(totals["candidate"]["empty_active_windows"], 3)
        self.assertIsNone(totals["delta"]["pss_peak_kb"])
        self.assertIsNone(totals["baseline"]["empty_active_windows"])
        self.write(self.right, current, dict(other, **dict.fromkeys(cb.measure.PSS, 0)))
        self.assertIsNone(cb.compare(self.left, self.right)["groups"]["all"]["candidate"]["pss_peak_kb"])
        self.rejected(current, dict(other, recall=1))
        self.rejected(current, dict(other, pss_mean_kb=301))
        self.rejected(current, dict(other, pss_samples=0))

    def test_pre_trelis_numeric_runs_remain_readable(self):
        previous = dict(score(**SPLIT), **dict.fromkeys(cb.VARIANTS - {"trelis"}, 0),
                        pss_samples=3, pss_mean_kb=200, pss_peak_kb=250, empty_active_windows=1)
        previous["whisper"] = 1
        self.write(self.left, previous)
        self.write(self.right, dict(previous, whisper=0, trelis=1))
        report = cb.compare(self.left, self.right)
        self.assertEqual(report["baseline"]["profile"]["preset"], "whisper")
        self.assertEqual(report["candidate"]["profile"]["preset"], "trelis")
        self.assertEqual(report["groups"]["all"]["delta"]["empty_active_windows"], 0)

    def test_five_minute_gate_boundaries_and_optional_checks(self):
        launch = dict(launched=1, checks_ok=1)
        for absent in (APP, quality(), launch):
            suite = [APP, quality(), launch]
            suite.remove(absent)
            self.write(self.right, score(), *suite)
            self.assertEqual(cb.read_run(self.right)[1]["checks"]["status"], "missing")
        self.write(self.right, score(), APP, quality(), launch)
        self.assertEqual(cb.read_run(self.right)[1]["checks"]["status"], "passed")
        valid = paced(partial_lag_p95_ms=3000, after_stop_ms=59_999, elapsed_ms=359_999,
                      notes_ms=9_000, diarization_ms=7_000, pss_mean_kb=9900, pss_peak_kb=10000)
        self.write(self.right, score(), APP, quality(), valid, launch)
        summary = cb.read_run(self.right)[1]
        self.assertEqual(summary["checks"]["status"], "passed")
        for key in ("notes_ms", "diarization_ms", "pss_mean_kb", "pss_peak_kb"):
            self.assertEqual(summary["paced"][key], valid[key])
        for bad in (dict(partial_lag_p95_ms=3001), dict(partial_samples=0),
                    dict(partial_lag_p95_ms=-1), dict(after_stop_ms=60_000), dict(after_stop_ms=-1)):
            row = dict(valid, **bad)
            self.write(self.right, score(), APP, quality(), row, launch)
            failed = cb.read_run(self.right)[1]
            self.assertEqual(failed["paced"]["status"], "failed")
            self.assertEqual(failed["checks"]["status"], "failed")
            self.assertEqual(failed["launch"]["status"], "passed")
        self.write(self.right, score(), APP, quality(), dict(launched=0, checks_ok=1))
        self.assertEqual(cb.read_run(self.right)[1]["checks"]["status"], "failed")

    def test_paced_identity_and_profile_must_match_recording(self):
        self.rejected(score(), paced(fixture=8))
        self.rejected(score(), paced(duration_ms=280_000))
        self.write(self.left, score(duration_ms=297_000))
        self.rejected(score(duration_ms=297_000), paced())
        self.write(self.left, score(), score(fixture=5), paced())
        self.rejected(score(), score(fixture=5), paced(fixture=5))
        self.write(self.right, score(recall=1), score(fixture=5, recall=1), paced(recall=1, english=0))
        self.assertEqual(cb.compare(self.left, self.right)["candidate"]["paced"]["status"], "passed")

    def test_missing_duplicate_mixed_and_inconsistent_rows(self):
        for rows in [(), (APP,), (score(), score()), (score(), quality(), quality()), (score(), APP, APP),
                     (score(), paced(), paced()), (score(), {"raw": 0}), (score(), {"quality": 1}),
                     (score(), quality(decision_hit=0)), (score(), dict(APP, synthetic_passed=1)),
                     (score(), paced(points=0)), (score(recall=1), paced()),
                     (score(), paced(recall=0, english=1)), (score(), paced(english=1))]:
            with self.subTest(size=len(rows)):
                self.rejected(*rows)
        self.write(self.left, score(), text_only())
        self.rejected(score())
        self.rejected(score(recall=1), text_only())
        self.rejected(score(english=1), text_only())
        self.rejected(score(**SPLIT), text_only())
        self.rejected(score(**SPLIT), dict(text_only(), **SPLIT))
        self.write(self.right, score(), text_only())
        for ids in ([9, 9], [20], [True]):
            with self.assertRaises(cb.Invalid):
                cb.compare(self.left, self.right, ids)

    def test_rejects_bad_numeric_types_counts_partitions_and_changed_references(self):
        for diff in (dict(fixture=0), dict(duration_ms=123), dict(ok=0), dict(ok=True), dict(english=2),
                     dict(asr_ms=0), dict(hyp_words=1), dict(substitutions=81), dict(deletions=-1),
                     dict(asr_ms=1.0), dict(asr_ms=1 << 64), dict(asr_ms=float("nan")),
                     dict(speaker_11=50), dict(speaker_00=41, speaker_11=29),
                     dict(ref_speakers=3), dict(hyp_speakers=0), dict(solo_ref_words=1),
                     dict(SPLIT, solo_deletions=7), dict(SPLIT, solo_ref_words=4, overlap_ref_words=96)):
            self.rejected(score(**diff))
        self.write(self.left, score(**SPLIT))
        self.rejected(score(**dict(SPLIT, solo_ref_words=59, overlap_ref_words=41)))

    def test_cli_reports_only_approved_aggregates(self):
        for raw in ('{"fixture":1,"fixture":2,"PRIVATE":0}', "PRIVATE", '["PRIVATE"]', '{"secret":"PRIVATE"}'):
            self.right.write_text(raw)
            output = io.StringIO()
            with contextlib.redirect_stdout(output), contextlib.redirect_stderr(output):
                self.assertEqual(cb.main([str(self.left), str(self.right)]), 2)
            self.assertNotIn("PRIVATE", output.getvalue())
        self.write(self.right, score())
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            self.assertEqual(cb.main([str(self.left), str(self.right), "--hinglish", "4"]), 0)
        self.assertNotIn("PRIVATE", output.getvalue())
        self.assertIsNone(json.loads(output.getvalue())["groups"]["english"])
