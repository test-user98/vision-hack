"""Exercise repeatable comparison on fake clips and a simulated USB phone."""
from contextlib import ExitStack, redirect_stderr, redirect_stdout
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import MagicMock, patch

from tools import benchmark as bm


class BenchmarkTest(unittest.TestCase):
    def setUp(self):
        stack = ExitStack()
        self.addCleanup(stack.close)
        self.root = Path(stack.enter_context(tempfile.TemporaryDirectory()))
        self.output = io.StringIO()
        stack.enter_context(redirect_stdout(self.output))
        stack.enter_context(redirect_stderr(self.output))
        self.refs = self.root / "PRIVATE.json"
        self.refs.with_suffix(".sha256.json").write_text("{}")
        self.clip = bm.rehearse.Fixture(self.root / "PRIVATE.wav", 44, bytes(32), {"duration_ms": 300000})
        self.job = (4, self.clip, b"PRIVATE words")
        self.phone = MagicMock()
        self.phone.private.return_value = "match"
        self.phone.adb.return_value = "PRIVATE_SERIAL"
        self.lag = 900
        self.bind = lambda owner, key, **kw: stack.enter_context(patch.object(owner, key, **kw))
        self.bind(bm, "ROOT", new=self.root)
        self.bind(bm.phone_lock, "ROOT", new=self.root)
        self.selected = self.bind(bm.measure, "selected", return_value=[self.job])
        self.usb = self.bind(bm.deploy, "Phone", return_value=self.phone)
        self.install = self.bind(bm.deploy, "main")
        self.assets = self.bind(bm.deploy, "checked_assets", return_value=[("speech/encoder.int8.onnx", "a"*64)])
        self.prepare = self.bind(bm.measure, "prepare", return_value=(self.phone, ("b"*64, "c"*64)))
        self.build = self.bind(bm, "local_build", return_value=("b"*64, "c"*64))
        self.bind(bm.measure, "check_pair")
        self.bind(bm.measure, "relaunch", return_value=True)
        self.bind(bm.device_checks, "check", side_effect=self.check)
        self.bind(bm.rehearse, "quality", side_effect=self.quality)
        self.score = self.bind(bm.measure, "measure", side_effect=self.measure)
        self.pacer = self.bind(bm.rehearse, "replay", side_effect=self.paced)

    def invoke(self, *args):
        return bm.main(["--directory", str(self.root), "--references", str(self.refs), *args])

    def check(self, phone):
        with self.assertRaises(bm.phone_lock.LockError), bm.phone_lock.exclusive():
            self.fail("Lost phone lock")
        print(json.dumps(dict(synthetic_started=31, synthetic_passed=31, synthetic_failed=0, synthetic_ok=1)))
        return True

    def quality(self, *args):
        row = dict.fromkeys(bm.rehearse.QUALITY_KEYS, 0)
        row.update(quality=1, quality_pass=1, ok=1, facts=5, points=1, decisions=1, tasks=3,
                   valid_refs=5, decision_hit=1, second_hit=1, corrected_hit=1, open_hit=1)
        print(json.dumps(row))
        return True

    def measure(self, phone, clip, payload, *, digests, preset, english):
        recall = preset == "recall"
        row = dict.fromkeys(bm.measure.SCORES, 0)
        if preset != "balanced":
            row[preset] = 1
        row.update(ok=1, duration_ms=300000, asr_ms=50000, diarization_ms=5000, ref_words=10,
                   hyp_words=8+int(recall), deletions=2-int(recall), speaker_00=10,
                   ref_speakers=1, hyp_speakers=1, recall=int(recall), english=int(english),
                   solo_ref_words=10, solo_deletions=2-int(recall), pss_samples=2,
                   pss_peak_kb=500, pss_mean_kb=400)
        return row

    def paced(self, phone, clip, paced, digest, *, recall, english):
        row = dict.fromkeys(bm.rehearse.METRICS, 0)
        row.update(ok=1, paced=1, duration_ms=300000, elapsed_ms=320000, after_stop_ms=20000,
                   facts=1, points=1, turns=2, speakers=2, partial_samples=5, partial_lag_p95_ms=self.lag,
                   recall=int(recall), english=int(english))
        return row

    def test_usb_failure_is_actionable_before_build_or_install(self):
        self.phone.adb.side_effect = bm.subprocess.CalledProcessError(1, "PRIVATE_SERIAL")
        self.assertEqual(self.invoke("--deploy", "--run", "disconnected"), 2)
        self.assertIn("USB target unavailable", self.output.getvalue())
        self.assertNotIn("PRIVATE_SERIAL", self.output.getvalue())
        self.install.assert_not_called()
        self.prepare.assert_not_called()

    def test_identity_matched_comparison_and_resource_selection(self):
        self.assertEqual(self.invoke("--run", "base", "--paced-fixture", "4"), 0)
        self.assertEqual(self.invoke("--run", "trial", "--against", "base", "--profile", "recall",
                                     "--paced-fixture", "4"), 0)
        self.assertTrue(self.pacer.call_args.kwargs["recall"])
        path = bm.folder("trial")
        report = json.loads((path / "comparison.json").read_text())
        self.assertTrue(report["same_device_and_inputs"])
        self.assertTrue(report["same_build"])
        self.assertTrue(report["same_model_pack"])
        self.assertEqual(report["groups"]["all"]["delta"]["wer_pct"], -10.0)
        self.assertEqual(report["candidate"]["checks"]["status"], "passed")
        self.assertTrue(report["human_review_required"])
        for file in path.iterdir():
            self.assertNotIn("PRIVATE", file.read_text())
        self.assertNotIn("PRIVATE", self.output.getvalue())
        self.assertEqual(self.invoke("--run", "base"), 2)

    def test_new_profiles_require_unpaced_matching_phone_and_verified_pack(self):
        for preset in bm.measure.EXPERIMENTAL:
            self.assertEqual(self.invoke("--run", preset, "--profile", preset, "--paced-fixture", "4"), 2)
        self.usb.assert_not_called()
        self.assertEqual(self.invoke("--run", "base", "--profile", "recall"), 0)
        for preset in ("beam", "recall125", "whisper", "turbo", "parakeet", "trelis"):
            with self.subTest(preset=preset):
                self.assertEqual(self.invoke("--run", preset, "--profile", preset, "--against", "base",
                                             "--deploy"), 0)
                extra = [] if preset in ("beam", "recall125") else ["--" + preset]
                self.install.assert_called_with(["--serial", "PRIVATE_SERIAL", *extra])
                self.assets.assert_called_with(**({preset: True} if extra else {}))
                report = json.loads((bm.folder(preset) / "comparison.json").read_text())
                self.assertTrue(report["same_device_and_inputs"])
                self.assertEqual(report["baseline"]["profile"]["preset"], "recall")
                self.assertEqual(report["candidate"]["profile"]["preset"], preset)
                self.assertEqual(report["candidate"]["profile"]["english_only_control"], preset == "parakeet")
                self.assertFalse(report["candidate"]["historical"])
                self.assertEqual(report["groups"]["all"]["candidate"]["pss_samples"], 2)
                self.assertIsNone(report["groups"]["all"]["delta"]["empty_active_windows"])
                self.assertEqual(report["groups"]["all"]["candidate"]["empty_active_windows"],
                                 None if preset in ("beam", "recall125") else 0)
        self.pacer.assert_not_called()
        self.assertNotIn("PRIVATE", self.output.getvalue())

    def test_trelis_controlled_english_hint_and_auto_are_distinct_unpaced_runs(self):
        self.assertEqual(self.invoke("--run", "mixed", "--profile", "trelis"), 0)
        self.assertEqual(self.invoke("--run", "en-only", "--profile", "trelis", "--english",
                                     "--against", "mixed"), 0)
        report = json.loads((bm.folder("en-only") / "comparison.json").read_text())
        self.assertEqual(report["baseline"]["profile"]["english"], 0)
        self.assertEqual(report["candidate"]["profile"]["english"], 1)
        for side in ("baseline", "candidate"):
            self.assertEqual(report[side]["profile"]["trelis"], 1)
            self.assertFalse(report[side]["profile"]["english_only_control"])
        self.pacer.assert_not_called()

    def test_different_phone_is_refused_before_deploy_and_offline_preflight_uses_no_serial(self):
        self.assertEqual(self.invoke("--run", "base"), 0)
        self.usb.reset_mock()
        self.prepare.reset_mock()
        self.assertEqual(self.invoke("--verify-only", "--against", "base"), 0)
        self.usb.assert_not_called()
        for serial in ("PRIVATE_2", "", "unknown", "PRIVATE data", "--help"):
            self.phone.adb.return_value = serial
            self.assertEqual(self.invoke("--run", "other", "--against", "base", "--deploy"), 2)
        self.assertNotIn("PRIVATE", self.output.getvalue())
        self.prepare.assert_not_called()
        self.install.assert_not_called()

    def test_historical_runs_are_labelled_and_mismatches_block_verified_baselines(self):
        self.assertEqual(self.invoke("--run", "base"), 0)
        self.assertEqual(self.invoke("--run", "new"), 0)
        log, other = (bm.folder(label) / "metrics.log" for label in ("base", "new"))
        meta = log.with_name("run.json")
        original = json.loads(meta.read_text())
        for change in (dict(profile="beam"), dict(english=True), dict(device_sha256=None),
                       dict(paced_fixture=4), dict(test_sha256="bad"), dict(assets={})):
            meta.write_text(json.dumps(dict(original, **change)))
            self.assertEqual(self.invoke("--verify-only", "--against", "base"), 2)
        meta.write_text(json.dumps(dict(original, device_sha256="d"*64)))
        with self.assertRaises(bm.comparison.Invalid):
            bm.comparison.compare(log, other)
        meta.write_text(json.dumps(dict(original, test_sha256="e"*64)))
        self.assertFalse(bm.comparison.compare(log, other)["same_build"])
        original.pop("device_sha256")
        meta.write_text(json.dumps(dict(original, version=1)))
        report = bm.comparison.compare(log, other)
        self.assertTrue(report["baseline"]["historical"])
        self.assertIsNone(report["same_device_and_inputs"])
        self.assertEqual(self.invoke("--verify-only", "--against", "base"), 2)

    def test_different_reference_audio_or_protocol_stops_before_usb(self):
        self.assertEqual(self.invoke("--run", "base"), 0)
        self.prepare.reset_mock()
        self.selected.return_value = [(4, self.clip, b"other words")]
        self.assertEqual(self.invoke("--run", "new", "--against", "base"), 2)
        other = bm.rehearse.Fixture(self.clip.path, 44, b"c"*32, self.clip.stats)
        self.selected.return_value = [(4, other, self.job[2])]
        self.assertEqual(self.invoke("--run", "new", "--against", "base"), 2)
        self.selected.return_value = [self.job]
        with patch.object(bm, "scoring_protocol", return_value="changed"):
            self.assertEqual(self.invoke("--run", "new", "--against", "base"), 2)
        self.assertEqual(self.invoke("--run", "new", "--against", "base", "--paced-fixture", "4"), 2)
        self.assertEqual(self.invoke("--verify-only", "--against", "base"), 0)
        (bm.folder("base")/"metrics.log").write_text("{}")
        self.assertEqual(self.invoke("--verify-only", "--against", "base"), 2)
        self.prepare.assert_not_called()

    def test_failed_timing_gate_cannot_become_a_verified_baseline(self):
        self.lag = 3001
        self.assertEqual(self.invoke("--run", "slow", "--paced-fixture", "4"), 1)
        self.assertEqual(self.invoke("--against", "slow", "--paced-fixture", "4", "--verify-only"), 2)

    def test_stale_model_or_unpinned_suite_is_refused(self):
        self.assertEqual(self.invoke("--run", "../bad"), 2)
        self.assertEqual(self.invoke("--verify-only", "--paced-fixture", "9"), 2)
        self.prepare.assert_not_called()
        self.phone.private.return_value = ""
        self.assertEqual(self.invoke("--run", "stale"), 2)
        self.pacer.assert_not_called()
        self.assertFalse(bm.folder("stale").exists())
        self.refs.with_suffix(".sha256.json").unlink()
        self.assertEqual(self.invoke("--verify-only"), 2)

    def test_selected_fixtures_are_validated_and_bound_to_the_pair(self):
        for invalid in (["--fixture", "-1"], ["--fixture", "0"],
                        ["--fixture", "4", "--fixture", "4"]):
            self.assertEqual(self.invoke("--run", "invalid", "--deploy", *invalid), 2)
        self.selected.assert_not_called()
        # A helper returning an incomplete subset must also fail before deployment.
        self.assertEqual(self.invoke("--run", "missing", "--deploy", "--fixture", "4",
                                     "--fixture", "9"), 2)
        self.assertEqual(self.invoke("--run", "invalid", "--fixture", "4", "--hinglish", "9"), 2)
        self.install.assert_not_called()
        self.usb.assert_not_called()
        self.assertEqual(self.invoke("--run", "base", "--fixture", "4"), 0)
        self.selected.assert_called_with(self.root, self.refs, [4])
        self.selected.return_value = [self.job, (9, self.clip, b"other")]
        self.usb.reset_mock()
        self.assertEqual(self.invoke("--against", "base", "--run", "different",
                                     "--fixture", "4", "--fixture", "9"), 2)
        self.usb.assert_not_called()

    def sweep(self, *args):
        references = self.root / ".local/ami-check/reference.json"
        references.parent.mkdir(parents=True, exist_ok=True)
        references.with_suffix(".sha256.json").write_text("{}")
        self.selected.side_effect = lambda directory, refs, fixtures: [
            (i, self.clip, self.job[2]) for i in sorted(fixtures or [1, 2, 4, 5, 9, 10])
        ]
        return bm.main(["sweep", str(self.root), *args])

    def test_sweep_verify_only_validates_models_and_never_touches_usb(self):
        for extra, expected in (([], [4, 9, 10]), (["--full"], None)):
            self.assertEqual(self.sweep(*extra, "--verify-only"), 0)
            self.assertEqual(self.selected.call_args.args[2], expected)
            self.assets.assert_called_with(whisper=True, turbo=True, parakeet=True)
        self.assertEqual(self.sweep("--trelis", "--verify-only"), 0)
        self.assets.assert_called_with(whisper=True, turbo=True, parakeet=True, trelis=True)
        self.assertFalse((self.root / ".local/phone.lock").exists())
        self.assets.side_effect = RuntimeError("PRIVATE missing pack")
        self.assertEqual(self.sweep(), 2)
        self.assertIn("pinned local model", self.output.getvalue())
        self.assertNotIn("PRIVATE", self.output.getvalue())
        self.usb.assert_not_called()
        self.install.assert_not_called()

    def test_sweep_rejects_extra_arguments_before_any_work(self):
        for bad in (["--verify-only", "other"], ["--ver"], ["--paced-fixture", "4"]):
            with self.assertRaises(SystemExit) as error:
                self.sweep(*bad)
            self.assertEqual(error.exception.code, 2)
        self.selected.assert_not_called()
        self.assets.assert_not_called()
        self.usb.assert_not_called()

    def test_sweep_deploys_once_and_pairs_all_profiles_with_one_unpaced_control(self):
        self.assertEqual(self.sweep(), 0)
        self.install.assert_called_once_with(["--serial", "PRIVATE_SERIAL", "--whisper", "--turbo", "--parakeet"])
        self.assertEqual([call.kwargs["preset"] for call in self.score.call_args_list],
                         [p for p in ("recall", "parakeet", "recall125", "turbo", "beam", "whisper")
                          for _ in range(3)])
        self.pacer.assert_not_called()
        reports = list((self.root / ".local/benchmarks").glob("*/comparison.json"))
        self.assertEqual(len(reports), 5)
        for report in reports:
            data = json.loads(report.read_text())
            self.assertTrue(data["same_build"])
            self.assertTrue(data["same_device_and_inputs"])
            self.assertEqual(data["baseline"]["profile"]["preset"], "recall")
            self.assertEqual(data["candidate"]["fixtures"], [4, 9, 10])
            self.assertEqual(data["groups"]["hinglish"]["candidate"]["ref_words"], 20)
        self.assertNotIn("PRIVATE", self.output.getvalue())

    def test_explicit_full_sweep_adds_trelis_and_uses_all_fixtures(self):
        self.assertEqual(self.sweep("--full", "--trelis"), 0)
        self.install.assert_called_once_with(["--serial", "PRIVATE_SERIAL", "--whisper", "--turbo",
                                              "--parakeet", "--trelis"])
        self.assertEqual(self.score.call_count, 7 * 6)
        self.assertEqual(self.score.call_args.kwargs["preset"], "trelis")
        self.pacer.assert_not_called()

    def test_sweep_refuses_changed_apk_before_installing_tests(self):
        self.build.return_value = ("d"*64, "c"*64)
        self.assertEqual(self.sweep(), 2)
        self.prepare.assert_called_once()
        self.assertEqual(self.score.call_count, 3)

    def test_sweep_stops_before_scoring_changed_build(self):
        self.prepare.side_effect = [(self.phone, ("b"*64, "c"*64)), (self.phone, ("b"*64, "d"*64))]
        self.assertEqual(self.sweep(), 2)
        self.assertEqual(self.score.call_count, 3)
        self.assertIn("APK changed", self.output.getvalue())
        self.assertEqual(len(list((self.root / ".local/benchmarks").iterdir())), 1)
