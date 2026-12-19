"""Phone orchestration and diagnostics with synthetic payloads only."""

import contextlib
import io
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from tools import device_checks, measure, phone_check, phone_lock, rehearse


def clip(name, seconds):
    return rehearse.Fixture(Path(name + ".wav"), 44, b"0" * 32,
                            dict(pcm_bytes=seconds * 32000, duration_ms=seconds * 1000))


class PhoneCheckTest(unittest.TestCase):
    def test_inserting_or_appending_unrelated_files_preserves_clips(self):
        short = clip("hinglish_ASR_02m00s", 120)
        full = clip("english_05m00s_example", 300)
        clips = [clip("mixed", 20), clip("english", 120), short, full, clip("english_noisy", 300)]
        with patch.object(rehearse, "fixtures", return_value=clips):
            self.assertEqual(phone_check.select(Path(".")), ((3, short), (4, full)))
            clips.insert(0, clip("other", 16))
            self.assertEqual(phone_check.select(Path(".")), ((4, short), (5, full)))
            clips.append(clip("english_05m00s_duplicate", 300))
            with self.assertRaises(rehearse.Refused):
                phone_check.select(Path("."))
            clips[:] = [short, clip("english_05m00s_wrong", 120)]
            with self.assertRaises(rehearse.Refused):
                phone_check.select(Path("."))

    def test_checks_only_skips_audio_and_production_install_and_relaunches_after_failure(self):
        with contextlib.ExitStack() as stack:
            stack.enter_context(patch.object(sys, "argv", ["phone_check", "--checks-only"]))
            stack.enter_context(contextlib.redirect_stdout(io.StringIO()))
            build = stack.enter_context(patch.object(subprocess, "run"))
            deploy = stack.enter_context(patch.object(phone_check.deploy, "main"))
            clips = stack.enter_context(patch.object(phone_check, "select"))
            replay = stack.enter_context(patch.object(rehearse, "replay"))
            stack.enter_context(patch.object(measure, "prepare", return_value=("phone", (1, 2))))
            stack.enter_context(patch.object(device_checks, "check", return_value=False))
            launch = stack.enter_context(patch.object(measure, "relaunch", return_value=True))
            self.assertEqual(phone_check.main(), 1)
            self.assertEqual(build.call_args.args[0], ["./gradlew", ":app:assembleDebugAndroidTest"])
            deploy.assert_not_called()
            clips.assert_not_called()
            replay.assert_not_called()
            launch.assert_called_once_with("phone", (1, 2))

    def test_full_workflow_holds_lock_across_direct_calls(self):
        with contextlib.ExitStack() as stack:
            root = Path(stack.enter_context(tempfile.TemporaryDirectory()))
            stack.enter_context(patch.object(phone_lock, "ROOT", root))
            stack.enter_context(patch.object(sys, "argv", ["phone_check", "."]))
            stack.enter_context(contextlib.redirect_stdout(io.StringIO()))
            stack.enter_context(patch.object(rehearse, "fixtures", return_value=[
                clip("hinglish_ASR_02m00s", 120), clip("english_05m00s_example", 300)]))
            deployment = stack.enter_context(patch.object(phone_check.deploy, "main"))
            phone = stack.enter_context(patch.object(phone_check.deploy, "Phone")).return_value
            stack.enter_context(patch.object(measure, "prepare", return_value=(phone, (1, 2))))
            stack.enter_context(patch.object(measure, "check_pair"))
            steps = []
            def guarded(step):
                with self.assertRaises(phone_lock.LockError), phone_lock.exclusive():
                    self.fail("Missing lock")
                steps.append(step)
                return True
            deployment.side_effect = lambda argv: guarded("install")
            stack.enter_context(patch.object(device_checks, "check", side_effect=lambda p: guarded("checks")))
            stack.enter_context(patch.object(rehearse, "quality", side_effect=lambda *a: guarded("notes")))
            def replay(p, clip, paced, digest):
                guarded((clip.stats["duration_ms"], paced))
                return dict(ok=1, failures=0, points=1)
            stack.enter_context(patch.object(rehearse, "replay", side_effect=replay))
            stack.enter_context(patch.object(measure, "relaunch", side_effect=lambda *a: guarded("launch")))
            with phone_lock.exclusive():
                self.assertEqual(phone_check.main(), 0)
            self.assertEqual(steps, ["install", "checks", "notes", (120000, False), (300000, True), "launch"])

    def test_device_stack_filter_returns_only_known_codes(self):
        raw = """INSTRUMENTATION_STATUS: class=dev.vision.meet.ui.MinutesAppTest
INSTRUMENTATION_STATUS: test=evidenceTapOpensTranscriptAndPlaysExactTurn
INSTRUMENTATION_STATUS_CODE: 1
INSTRUMENTATION_STATUS: stack=java.lang.RuntimeException: PRIVATE
    at androidx.test.espresso.Espresso.onIdle(Espresso.java:44)
Caused by: java.lang.NoSuchMethodException: PRIVATE
    at dev.vision.meet.ui.MinutesAppTest.run(MinutesAppTest.kt:123)
INSTRUMENTATION_STATUS_CODE: -2
INSTRUMENTATION_CODE: -1
"""
        command, expected = device_checks.command()
        self.assertEqual(len(expected), 58)
        rows = subprocess.check_output(
            ["/bin/sh", "-c", 'am(){ printf "%s" "$FIXTURE"; }\n' + command],
            text=True, env={"FIXTURE": raw})
        self.assertNotIn("PRIVATE", rows)
        with patch.object(rehearse, "idle"), patch.object(rehearse, "run_test", return_value=rows):
            out = io.StringIO()
            with contextlib.redirect_stdout(out):
                self.assertFalse(device_checks.check(None))
            failed, summary = map(json.loads, out.getvalue().splitlines())
            self.assertEqual((failed["test_class"], failed["test_method"], failed["status"]), (3, 4, -2))
            self.assertEqual((failed["error_code"], failed["frame_code"], failed["test_line"]), (22, 12, 123))
            self.assertEqual(summary["synthetic_failed"], 1)

    def test_complete_suite_required(self):
        _, expected = device_checks.command()
        output = "".join(f"C{c}\nM{m}\nS1\nS0\n" for c, m in sorted(expected))
        with patch.object(rehearse, "idle"), patch.object(rehearse, "run_test") as mock:
            with contextlib.redirect_stdout(io.StringIO()):
                for transcript, ok in [(output+"R-1\n", True), (output, False),
                                       (output+"C1\nM1\nS1\nS0\nR-1\n", False)]:
                    mock.return_value = transcript
                    self.assertEqual(device_checks.check(None), ok)
                mock.return_value = "PRIVATE"
                with self.assertRaises(rehearse.Refused):
                    device_checks.check(None)
