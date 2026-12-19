"""Synthetic references, local WAVs and mocked USB only."""

import contextlib
import hashlib
import io
import json
from pathlib import Path
import shlex
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import uuid
import wave

from tools import deploy, measure, rehearse


def response(**changes):
    row = dict.fromkeys(measure.SCORES, 0)
    row.update(ok=1, duration_ms=100, asr_ms=25, diarization_ms=10, ref_words=1, hyp_words=1,
               ref_speakers=1, hyp_speakers=1, speaker_00=1, solo_ref_words=1)
    row.update(changes)
    return (f"INSTRUMENTATION_STATUS: scores={json.dumps(row)}\n"
            "INSTRUMENTATION_STATUS_CODE: 0\nINSTRUMENTATION_CODE: -1\n")


class MeasureTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.samples = b"\x01\x00" * 1600
        for index in range(1, 6):
            with wave.open(str(self.root / f"PRIVATE-{index}.wav"), "wb") as out:
                out.setparams((1, 2, 16000, 0, "NONE", "PCM"))
                out.writeframes(self.samples * index)
        self.refs = self.root / "PRIVATE.json"
        self.words = {str(i): [[0, 100*i, "A", f"PRIVATE_WORD_{i}"]] for i in (1, 2, 4, 5)}
        self.refs.write_text(json.dumps(self.words))
        self.uploads, self.removed, self.commands = [], [], []
        self.issue = ""
        self.english = False
        self.preset = "balanced"
        stack = contextlib.ExitStack()
        self.addCleanup(stack.close)
        self.phone_type = stack.enter_context(patch.object(deploy, "Phone"))
        self.phone = self.phone_type.return_value
        self.phone.adb.side_effect = self.adb
        self.phone.private.side_effect = self.private
        stack.enter_context(patch.object(deploy.speech_models, "digest", side_effect=["a"*64, "b"*64]))
        stack.enter_context(patch.object(rehearse, "verify_apk"))
        stack.enter_context(patch.object(rehearse, "run_test", side_effect=self.instrument))

    def adb(self, *args):
        if args == ("install", "-r", "-t", str(rehearse.TEST_APK)):
            return "Success"
        self.assertEqual(args[:2], ("shell", "-T"))
        if args[2] == deploy.SERVICE_CHECK:
            return "unknown" if self.issue == "busy" else "idle"
        test = "pm path dev.vision.meet.test" in args[2]
        self.assertIn(("b" if test else "a") * 64, args[2])
        return "mismatch" if self.issue == ("test" if test else "app") else "match"

    def private(self, cmd, source=None):
        if cmd in ("test -d .", "umask 077; mkdir -p no_backup/rehearsal"):
            return ""
        if cmd.startswith("test ! -e "):
            self.stem = cmd.split()[3][:-4]
            self.token = str(uuid.UUID(Path(self.stem).name))
            self.assertEqual(self.stem, "no_backup/rehearsal/" + self.token)
            if self.issue == "collision":
                raise subprocess.CalledProcessError(1, "PRIVATE")
        elif source:
            self.uploads.append(source.read())
            if self.issue == "transfer" and cmd.endswith(".json"):
                raise OSError("PRIVATE")
        elif "sha256sum" in cmd:
            self.assertIn(hashlib.sha256(self.uploads[-1]).hexdigest(), cmd)
            self.assertIn("-eq " + str(len(self.uploads[-1])), cmd)
            return "mismatch" if self.issue == "size" else "match"
        elif cmd == f"rm -f {self.stem}.pcm {self.stem}.json":
            self.removed.append(self.stem)
        else:
            self.fail("Unexpected private command")

    def instrument(self, phone, cmd, timeout):
        self.commands.append(cmd)
        extra = ["-e", "preset", self.preset] if self.preset != "balanced" else []
        self.assertEqual(shlex.split(cmd)[:14 + len(extra)], [
            "am", "instrument", "-w", "-r", "-e", "class", measure.TEST,
            "-e", "fixture", self.token, "-e", "hint", "en" if self.english else "auto",
            *extra, rehearse.RUNNER,
        ])
        if self.issue == "timeout":
            raise subprocess.TimeoutExpired("PRIVATE", timeout)
        if self.issue == "schema":
            return response(unknown="PRIVATE")
        modes = dict(english=int(self.english))
        if self.preset != "balanced":
            modes[self.preset] = 1
        if isinstance(json.loads(self.uploads[-1]), dict):
            return response(duration_ms=len(self.uploads[-2]) // 32, ref_speakers=0,
                            speaker_00=0, solo_ref_words=0, **modes)
        return response(duration_ms=len(self.uploads[-2]) // 32, ok=int(self.issue != "failed"), **modes)

    def call(self, *args, expected=0):
        out, err = io.StringIO(), io.StringIO()
        argv = ["measure", "--directory", str(self.root), "--references", str(self.refs), *args]
        with patch("sys.argv", argv), contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            rc = measure.main()
        self.assertEqual(rc, expected, err.getvalue())
        self.assertNotIn("PRIVATE", out.getvalue() + err.getvalue())
        return [json.loads(line) for line in out.getvalue().splitlines()]

    def test_pinned_audio_keeps_original_ids_when_shorter_files_arrive(self):
        pins = {i: hashlib.sha256(self.samples * int(i)).hexdigest() for i in self.words}
        self.refs.with_suffix(".sha256.json").write_text(json.dumps(pins))
        with wave.open(str(self.root / "new.wav"), "wb") as out:
            out.setparams((1, 2, 16000, 0, "NONE", "PCM"))
            out.writeframes(self.samples[:1600])
        result = self.call("--fixture", "4")
        self.assertEqual(result[0]["fixture"], 4)
        self.assertEqual(self.uploads[0], self.samples * 4)

    def test_ambiguous_pinned_recording_stops_before_usb(self):
        pins = {i: hashlib.sha256(self.samples * int(i)).hexdigest() for i in self.words}
        self.refs.with_suffix(".sha256.json").write_text(json.dumps(pins))
        (self.root / "duplicate.wav").write_bytes((self.root / "PRIVATE-4.wav").read_bytes())
        self.assertEqual(self.call(expected=1), [])
        self.phone_type.assert_not_called()

    def test_untimed_text_requires_pin_and_keeps_matrix_empty(self):
        text = {"text": "PRIVATE सोमवार को review करेंगे"}
        self.refs.write_text(json.dumps({"1": text}))
        self.call(expected=1)
        self.phone_type.assert_not_called()
        self.refs.write_text(json.dumps({"7": text}))
        pins = {"7": hashlib.sha256(self.samples * 2).hexdigest()}
        self.refs.with_suffix(".sha256.json").write_text(json.dumps(pins))
        row, = self.call("--fixture", "7")
        self.assertEqual(json.loads(self.uploads[1]), text)
        self.assertEqual(self.uploads[0], self.samples * 2)
        self.assertEqual((row["fixture"], row["ref_speakers"], row["hyp_speakers"]), (7, 0, 1))
        self.assertEqual(sum(row[k] for k in measure.MATRIX), 0)
        self.assertEqual(sum(row[k] for k in measure.DELETION_SPLIT), 0)
        self.assertEqual(len(self.removed), 1)

    def test_reference_mode_must_match_scores_and_text_schema(self):
        clip = rehearse.fixtures(self.root)[0]
        for timed, raw in [(True, response(ref_speakers=0, speaker_00=0)), (False, response()),
                           (False, response(ref_speakers=0)), (False, response(speaker_00=0))]:
            with self.assertRaises(rehearse.Refused):
                measure.scores(raw, clip, timed=timed)
        pins = {"1": hashlib.sha256(self.samples).hexdigest()}
        self.refs.with_suffix(".sha256.json").write_text(json.dumps(pins))
        for bad in ({"text": " "}, {"text": 1}, {"text": "PRIVATE", "start": 1}, {"text": "x"*524289}):
            self.refs.write_text(json.dumps({"1": bad}))
            self.call(expected=1)
        self.phone_type.assert_not_called()

    def test_only_matched_inputs_upload_and_no_other_reference_words(self):
        rows = self.call()
        selected = [1, 2, 4, 5]
        self.assertEqual([r["fixture"] for r in rows], selected)
        self.assertEqual(self.uploads[::2], [self.samples * i for i in selected])
        self.assertEqual([json.loads(data) for data in self.uploads[1::2]], [self.words[str(i)] for i in selected])
        self.assertEqual(len(set(self.removed)), 4)
        self.assertEqual(set(rows[0]), measure.SCORES.union({"fixture"}))

    def test_recall_trial_holds_preset_constant_and_checks_before_scoring(self):
        self.preset = "recall"
        with contextlib.ExitStack() as stack:
            jobs = []
            stack.enter_context(patch.object(deploy, "main", side_effect=lambda argv: jobs.append("deploy")))
            stack.enter_context(patch("tools.device_checks.check", side_effect=lambda p: not jobs.append("app")))
            stack.enter_context(patch.object(rehearse, "quality", side_effect=lambda *a: not jobs.append("notes")))
            stack.enter_context(patch.object(measure, "relaunch", side_effect=lambda *a: not jobs.append("launch")))
            rows = self.call("--deploy", "--check-app", "--quality", "--recall", "--fixture", "1")
            self.assertEqual([r.get("recall") for r in rows], [1, None])
            self.assertEqual(rows[-1], {"launched": 1, "checks_ok": 1})
            self.assertEqual(jobs, ["deploy", "app", "notes", "launch"])
            self.assertEqual(len(self.removed), 1)

    def test_experimental_presets_are_pinned_to_phone_and_pack(self):
        for profile in ("beam", "recall125", "whisper", "turbo", "parakeet", "trelis"):
            self.preset = profile
            deploy.speech_models.digest.side_effect = ["a"*64, "b"*64]
            with self.subTest(profile=profile), patch.object(deploy, "main") as install, \
                    patch.object(measure, "relaunch", return_value=True):
                row = self.call("--deploy", "--profile", profile, "--fixture", "1")[0]
                install.assert_called_once_with([] if profile in ("beam", "recall125") else ["--" + profile])
                self.assertEqual(row[profile], 1)
                self.assertEqual(row["recall"], 0)
                self.assertEqual(row["english"], 0)

    def test_trelis_english_hint_timeout_and_missing_profile_echo(self):
        self.preset, self.english = "trelis", True
        row = self.call("--profile", "trelis", "--english", "--fixture", "4")[0]
        self.assertEqual((row["english"], row["trelis"]), (1, 1))
        self.assertAlmostEqual(rehearse.run_test.call_args.args[2], 3 * 0.4 + 240)
        clip = rehearse.fixtures(self.root)[0]
        for output in (response(trelis=1), response(trelis=1, english=1, turbo=1), response(english=1)):
            with self.assertRaises(rehearse.Refused):
                measure.scores(output, clip, preset="trelis", english=True)

    def test_profile_and_memory_require_consistent_phone_evidence(self):
        clip = rehearse.fixtures(self.root)[0]
        for diff in [dict(recall=1), dict(beam=1, recall=1), dict(beam=1, whisper=1),
                     dict(beam=1, pss_samples=1), dict(beam=1, pss_samples=1, pss_mean_kb=5, pss_peak_kb=4),
                     dict(beam=1, pss_peak_kb=42)]:
            with self.assertRaises(rehearse.Refused):
                measure.scores(response(**diff), clip, preset="beam")
        for preset in measure.EXPERIMENTAL:
            with self.assertRaises(rehearse.Refused):
                measure.scores(response(), clip, preset=preset)
            values = dict(pss_samples=5, pss_mean_kb=1234, pss_peak_kb=2222)
            values[preset] = 1
            self.assertEqual(measure.scores(response(**values), clip, preset=preset)["pss_samples"], 5)

    def test_older_apk_or_mismatched_mode_never_counts_as_an_experiment(self):
        clip = rehearse.fixtures(self.root)[0]
        previous = response()
        values = json.loads(previous.split("scores=")[1].splitlines()[0])
        legacy = {k: v for k, v in values.items() if k not in measure.DELETION_SPLIT}
        with self.assertRaisesRegex(rehearse.Refused, "Rebuild"):
            measure.scores(previous.replace(json.dumps(values), json.dumps(legacy)), clip)
        old = response().replace(', "recall": 0', '').replace('"recall": 0, ', '')
        self.assertNotIn('"recall"', old)
        for raw in (old, response(recall=1), response(english=1), response(recall=2)):
            with self.assertRaises(rehearse.Refused):
                measure.scores(raw, clip)
        with self.assertRaises(rehearse.Refused):
            measure.scores(response(), clip, preset="recall")
        with self.assertRaises(rehearse.Refused):
            measure.scores(response(), clip, english=True)

    def test_english_and_repeated_selection(self):
        self.english = True
        rows = self.call("--english", "--fixture", "4", "--fixture", "4")
        self.assertEqual([r["fixture"] for r in rows], [4])
        self.assertEqual(len(self.uploads), 2)

    def test_unmatched_or_malformed_stops_before_phone(self):
        self.call("--fixture", "3", expected=1)
        for invalid in ({"1": [[0, 101, "A", "word"]]}, {"1": []}, {"1": [[True, 10, "A", "test"]]},
                        {"1": [[0, 99, "PRIVATE_NAME", "word"]]}, {"1": [[0, 99, "A", "🌊"*81]]},
                        {"1": [[0, 99, "A", "word"]]*12001}, {"1": [[0, 99, "C", "x"*160]]*3300},
                        {"1": [[0, 99, "D", "\x01"*160]]*2500}):
            self.refs.write_text(json.dumps(invalid))
            self.call(expected=1)
        self.phone_type.assert_not_called()

    def test_unsafe_device_or_collision_blocks_upload(self):
        for issue in ("busy", "test", "app", "collision"):
            self.issue = issue
            deploy.speech_models.digest.side_effect = ["a"*64, "b"*64]
            self.call(expected=1)
        self.assertFalse(self.uploads or self.removed)

    def test_transfer_timeout_wrong_schema_failure_always_cleanup_both(self):
        for issue in ("transfer", "size", "timeout", "schema", "failed"):
            self.issue = issue
            self.removed.clear()
            deploy.speech_models.digest.side_effect = ["a"*64, "b"*64]
            self.call("--fixture", "1", expected=1)
            self.assertEqual(self.removed, [self.stem])

    def test_device_filter_and_numeric_validation(self):
        raw = response(unknown=1) + response(ref_words="PRIVATE") + response()
        cmd = 'am() { printf "%s" "$FIXTURE"; }\n' + measure.command(str(uuid.uuid4()), False)
        out = subprocess.check_output(["/bin/sh", "-c", cmd], env={"FIXTURE": raw}, text=True)
        self.assertNotIn("PRIVATE", out)
        clip = rehearse.fixtures(self.root)[0]
        self.assertEqual(measure.scores(out, clip)["ref_words"], 1)
        valid = dict(ref_words=4, hyp_words=2, deletions=2, ref_speakers=2, hyp_speakers=2, speaker_00=2, speaker_11=2,
                     solo_ref_words=1, overlap_ref_words=3, solo_deletions=0, overlap_deletions=2)
        self.assertEqual(measure.scores(response(**valid), clip)["overlap_deletions"], 2)
        for change in (dict(solo_deletions=2, overlap_deletions=0), dict(solo_ref_words=0),
                       dict(overlap_deletions=1), dict(overlap_ref_words=-1), dict(solo_ref_words="PRIVATE")):
            with self.assertRaises(rehearse.Refused):
                measure.scores(response(**{**valid, **change}), clip)
        with self.assertRaises(rehearse.Refused):
            measure.scores(response(ref_speakers=0, speaker_00=0, solo_ref_words=1), clip, timed=False)
        with self.assertRaises(rehearse.Refused):
            measure.scores(response(solo_ref_words=0, overlap_ref_words=1), clip)
        for invalid in (dict(speaker_00=0), dict(hyp_words=5), dict(asr_ms=-1),
                        dict(ref_speakers=2), dict(duration_ms=3), dict(ref_words=True), dict(speaker_36=1)):
            with self.assertRaises(rehearse.Refused):
                measure.scores(response(**invalid), clip)
