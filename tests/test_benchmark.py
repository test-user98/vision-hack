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
        self.lag = 900
        self.bind = lambda owner, key, **kw: stack.enter_context(patch.object(owner, key, **kw))
        self.bind(bm, "ROOT", new=self.root)
        self.bind(bm.phone_lock, "ROOT", new=self.root)
        self.selected = self.bind(bm.measure, "selected", return_value=[self.job])
        self.bind(bm.deploy, "checked_assets", return_value=[("speech/encoder.int8.onnx", "a"*64)])
        self.prepare = self.bind(bm.measure, "prepare", return_value=(self.phone, ("b"*64, "c"*64)))
        self.bind(bm.measure, "check_pair")
        self.bind(bm.measure, "relaunch", return_value=True)
        self.bind(bm.device_checks, "check", side_effect=self.check)
        self.bind(bm.rehearse, "quality", side_effect=self.quality)
        self.bind(bm.measure, "measure", side_effect=self.measure)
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

    def measure(self, phone, clip, payload, *, digests, recall, english):
        row = dict.fromkeys(bm.measure.SCORES, 0)
        row.update(ok=1, duration_ms=300000, asr_ms=50000, diarization_ms=5000, ref_words=10,
                   hyp_words=8+int(recall), deletions=2-int(recall), speaker_00=10,
                   ref_speakers=1, hyp_speakers=1, recall=int(recall), english=int(english),
                   solo_ref_words=10, solo_deletions=2-int(recall))
        return row

    def paced(self, phone, clip, paced, digest, *, recall, english):
        row = dict.fromkeys(bm.rehearse.METRICS, 0)
        row.update(ok=1, paced=1, duration_ms=300000, elapsed_ms=320000, after_stop_ms=20000,
                   facts=1, points=1, turns=2, speakers=2, partial_samples=5, partial_lag_p95_ms=self.lag,
                   recall=int(recall), english=int(english))
        return row

    def test_identity_matched_comparison_and_resource_selection(self):
        self.assertEqual(self.invoke("--run", "base", "--paced-fixture", "4"), 0)
        self.assertEqual(self.invoke("--run", "trial", "--against", "base", "--profile", "recall",
                                     "--paced-fixture", "4"), 0)
        self.assertTrue(self.pacer.call_args.kwargs["recall"])
        path = bm.folder("trial")
        report = json.loads((path / "comparison.json").read_text())
        self.assertEqual(report["groups"]["all"]["delta"]["wer_pct"], -10.0)
        self.assertEqual(report["candidate"]["checks"]["status"], "passed")
        self.assertTrue(report["human_review_required"])
        for file in path.iterdir():
            self.assertNotIn("PRIVATE", file.read_text())
        self.assertNotIn("PRIVATE", self.output.getvalue())
        self.assertEqual(self.invoke("--run", "base"), 2)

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
