"""Generate synthetic WAVs and intercept all phone commands. No device or SDK needed."""

import contextlib
import io
import json
from pathlib import Path
import shlex
import struct
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import uuid
import wave

from tools import deploy, rehearse


def runner_output(duration=10, paced=0, ok=1, **override):
    metrics = dict.fromkeys(rehearse.METRICS, 0)
    metrics.update(ok=ok, paced=paced, duration_ms=duration, first_partial_ms=-1,
                   stt_load_ms=17, startup_backlog_ms=0 if paced else -1,
                   first_input_ms=duration if paced else -1,
                   facts=5, decisions=1, tasks=2)
    metrics.update(override)
    return "\n".join((
        "INSTRUMENTATION_STATUS: class=dev.vision.meet.FixtureReplayTest",
        "INSTRUMENTATION_STATUS: test=replay",
        "INSTRUMENTATION_STATUS_CODE: 1",
        "INSTRUMENTATION_STATUS: metrics=" + json.dumps(metrics),
        "INSTRUMENTATION_STATUS_CODE: 0",
        "INSTRUMENTATION_STATUS: stream=.",
        "INSTRUMENTATION_STATUS_CODE: 0",
        "INSTRUMENTATION_RESULT: stream=",
        "Time: 1.2", "OK (1 test)", "INSTRUMENTATION_CODE: -1", "",
    ))


def quality_output(**override):
    values = dict(ok=1, elapsed_ms=1000, facts=5, points=1, decisions=1, tasks=3,
                  review=0, valid_refs=5, decision_hit=1, corrected_hit=1, second_hit=1,
                  open_hit=1, stale_hits=0, dropped_hits=0, validation_failures=0,
                  gpu_fallbacks=0, failures=0)
    values.update(override)
    return (f"INSTRUMENTATION_STATUS: quality={json.dumps(values)}\n"
            "INSTRUMENTATION_STATUS_CODE: 0\nINSTRUMENTATION_CODE: -1\n")


class RehearseTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        installed = self.root / "app-debug.apk"
        installed.write_bytes(b"synthetic application")
        for module, name, value in (
            (deploy, "APK", installed),
            (rehearse, "KIT_APK", self.root / "app-debug-androidTest.apk"),
        ):
            patcher = patch.object(module, name, value)
            patcher.start()
            self.addCleanup(patcher.stop)
        self.file = self.root / "private-fixture.wav"
        self.samples = b"\x0a\x00\x0d\xff" * 80
        self.wav(self.file, self.samples)
        self.manifest = "package: name='dev.vision.meet.test'\n"
        self.states = ["idle"]
        self.commands = []
        self.uploads = []
        self.deleted = []
        self.serial = ["-d"]
        self.paced = False
        self.recall = False
        self.english = False
        self.problem = None
        self.probes = 0
        self.device = None
        self.quality_response = quality_output()

    def wav(self, path, samples, rate=16_000):
        with wave.open(str(path), "wb") as out:
            out.setparams((1, 2, rate, 0, "NONE", "PCM"))
            out.writeframes(samples)

    def fake(self, args, **kwargs):
        self.commands.append(args)
        if args[0] == str(deploy.AAPT):
            self.assertEqual(args[1:], ["dump", "permissions", str(getattr(self, "package", rehearse.TEST_APK))])
            return subprocess.CompletedProcess(args, 0, self.manifest.encode())
        prefix = [str(deploy.ADB), *self.serial]
        self.assertEqual(args[:len(prefix)], prefix)
        cmd = args[len(prefix):]
        if cmd == ["get-state"]:
            out = "device"
        elif cmd == ["shell", "getprop", "ro.product.cpu.abilist"]:
            out = "arm64-v8a"
        elif cmd == ["shell", "getprop", "ro.build.version.sdk"]:
            out = "36"
        elif cmd[:2] == ["shell", "-T"] and "pm path " in cmd[2]:
            self.assertIn("pm path dev.vision.meet", cmd[2])
            self.assertIn(deploy.speech_models.digest(deploy.APK), cmd[2])
            self.probes += 1
            mismatch = self.problem == "wrong APK" or (self.problem == "swap" and self.probes >= 2)
            out = "mismatch" if mismatch else "match"
        elif cmd == ["shell", "-T", deploy.SERVICE_CHECK]:
            out = self.states.pop(0) if len(self.states) > 1 else self.states[0]
        elif cmd == ["install", "-r", "-t", str(getattr(self, "package", rehearse.TEST_APK))]:
            out = "Success"
        else:
            self.assertEqual(cmd[:2], ["shell", "-T"])
            words = shlex.split(cmd[2])
            if words[0] == "am" and words[6] == "dev.vision.meet.NotesQualityTest":
                self.assertEqual(words[:11], [
                    "am", "instrument", "-w", "-r", "-e", "class", "dev.vision.meet.NotesQualityTest",
                    "-e", "quality", "true", rehearse.RUNNER,
                ])
                self.assertEqual(kwargs["stderr"], subprocess.DEVNULL)
                self.assertEqual(kwargs["timeout"], 180)
                self.assertFalse(self.uploads)
                out = self.quality_response
            elif words[0] == "am":
                speech_args = ["-e", "hint", "en" if self.english else "auto"] if self.recall or self.english else []
                if self.recall:
                    speech_args.extend(["-e", "preset", "recall"])
                self.assertEqual(words[:14 + len(speech_args)], [
                    "am", "instrument", "-w", "-r", "-e", "class", rehearse.TEST_CLASS,
                    "-e", "fixture", self.token, "-e", "paced", str(self.paced).lower(),
                    *speech_args, "dev.vision.meet.test/androidx.test.runner.AndroidJUnitRunner",
                ])
                self.assertEqual(kwargs["stderr"], subprocess.DEVNULL)
                self.assertGreaterEqual(kwargs["timeout"], 240)
                if self.problem == "timeout":
                    raise subprocess.TimeoutExpired("PRIVATE_COMMAND", 240)
                out = runner_output(len(self.uploads[-1]) // 32, int(self.paced),
                                    recall=int(self.recall) ^ int(self.problem == "wrong preset"),
                                    english=int(self.english) ^ int(self.problem == "wrong hint"))
                if self.problem == "wrong duration":
                    out = runner_output(duration=11)
                if self.problem == "test failed":
                    out = runner_output(ok=0)
                if self.problem == "no points":
                    out = runner_output(facts=3)
                if self.problem == "invalid response":
                    out = "PRIVATE_TRANSCRIPT"
            else:
                self.assertEqual(words[:4], ["run-as", "dev.vision.meet", "sh", "-c"])
                out = self.private(words[4], kwargs["stdin"])
        return subprocess.CompletedProcess(args, 0, out.encode())

    def private(self, script, source):
        if script in ("test -d .", "umask 077; mkdir -p no_backup/rehearsal"):
            return ""
        if script.startswith("test ! -e "):
            self.device = script.split()[3]
            self.token = str(uuid.UUID(Path(self.device).stem))
            self.assertEqual(self.device, "no_backup/rehearsal/" + self.token + ".pcm")
            if self.problem == "collision":
                raise subprocess.CalledProcessError(1, "PRIVATE_COMMAND")
        elif script == f"umask 077; set -C; cat > {self.device}":
            self.uploads.append(source.read())
            if self.problem == "transfer":
                raise subprocess.CalledProcessError(1, "PRIVATE_COMMAND")
        elif script == f"wc -c < {self.device}":
            return str(len(self.uploads[-1]) + int(self.problem == "size"))
        elif script == f"rm -f {self.device} no_backup/rehearsal/{self.token}.paced.pcm":
            self.deleted.append(self.device)
            if self.problem == "cleanup":
                raise subprocess.TimeoutExpired("PRIVATE_COMMAND", 60)
        else:
            self.fail(f"Unexpected private command {script}")
        return ""

    def run_cli(self, *args, expect=0):
        stdout, stderr = io.StringIO(), io.StringIO()
        argv = ["rehearse.py", "--directory", str(self.root), *args]
        with patch("sys.argv", argv), patch.object(subprocess, "run", side_effect=self.fake):
            with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
                status = rehearse.main()
        logs = stdout.getvalue() + stderr.getvalue()
        self.assertEqual(status, expect, logs)
        for forbidden in ("PRIVATE_", self.file.name, str(self.root)):
            self.assertNotIn(forbidden, logs)
        return [json.loads(line) for line in stdout.getvalue().splitlines()]

    def test_offline_verification_measures_zero_runs_across_blocks_and_clipping(self):
        data = b"\x01\x00" * 32_000 + b"\x00\x00" * 3_200 + b"\xff\x7f\x00\x80"
        self.wav(self.file, data)
        report, = self.run_cli("--verify-only")
        self.assertEqual(report, dict(
            fixture=1, pcm_bytes=len(data), wav_bytes=len(data) + 44, duration_ms=2200,
            full_scale_samples=2, zero_runs_100ms=1, longest_zero_ms=200,
        ))
        self.assertFalse(self.commands)

    def test_bad_rate_torn_empty_short_and_odd_files_fail_before_device_access(self):
        for samples, rate in ((self.samples, 8_000), (b"", 16_000), (b"\0" * 30, 16_000),
                              (b"\0" * 33, 16_000)):
            self.wav(self.file, samples, rate)
            self.run_cli(expect=1)
        self.wav(self.file, self.samples)
        self.file.write_bytes(self.file.read_bytes()[:-4])
        self.run_cli(expect=1)
        self.assertFalse(self.commands)

    def test_rejects_links_and_missing_wavs(self):
        self.file.rename(self.root / "data")
        self.run_cli(expect=1)
        self.file.symlink_to(self.root / "data")
        self.run_cli(expect=1)
        self.assertFalse(self.commands)

    def test_files_are_stripped_sorted_and_cleaned_up(self):
        original = self.file.read_bytes() + b"LIST\x04\0\0\0test"
        self.file.write_bytes(original[:4] + struct.pack("<I", len(original)-8) + original[8:])
        self.wav(self.root / "z.WAV", self.samples[:64])
        self.serial = ["-s", "TEST123"]
        self.paced = True
        reports = self.run_cli("--serial", "TEST123", "--paced")
        self.assertEqual([r["duration_ms"] for r in reports], [2, 10])
        self.assertEqual(self.uploads, [self.samples[:64], self.samples])
        self.assertEqual(len(set(self.deleted)), 2)
        self.assertEqual(sum("install" in c for c in self.commands), 1)

    def test_active_unknown_or_racing_session_blocks_instrumentation(self):
        for states in (["active"], ["unknown"], ["idle", "idle", "active"]):
            self.states = states[:]
            self.commands.clear()
            self.run_cli(expect=1)
            if len(states) == 1:
                self.assertFalse(any("install" in c for c in self.commands))
            self.assertFalse(any("am instrument" in c[-1] for c in self.commands))
        self.assertEqual(len(self.deleted), 1)

    def test_device_kit_uses_its_matching_instrumentation_package(self):
        self.package = rehearse.KIT_APK
        records = self.run_cli("--kit")
        self.assertEqual(records[0]["ok"], 1)
        self.assertEqual((records[0]["recall"], records[0]["english"]), (0, 0))
        self.assertEqual(len(self.uploads), 1)

    def test_replay_profiles_are_explicit_and_handset_confirmed_in_both_modes(self):
        for self.paced in (False, True):
            for self.recall, self.english in ((False, False), (True, False), (False, True), (True, True)):
                flags = [name for name, active in (("--paced", self.paced), ("--recall", self.recall),
                                                    ("--english", self.english)) if active]
                with self.subTest(flags=flags):
                    row, = self.run_cli(*flags)
                    self.assertEqual((row["paced"], row["recall"], row["english"]),
                                     tuple(map(int, (self.paced, self.recall, self.english))))
        self.assertEqual(len(set(self.deleted)), 8)

    def test_wrong_handset_profile_rejects_kit_results_and_cleans_up(self):
        self.package = rehearse.KIT_APK
        self.recall = self.english = True
        for self.problem in ("wrong hint", "wrong preset"):
            self.assertEqual(self.run_cli("--kit", "--recall", "--english", expect=1), [])
        self.assertEqual(len(set(self.deleted)), 2)

    def test_startup_positions_use_the_audio_clock_in_paced_mode_only(self):
        clip = rehearse.inspect(self.file)
        paced = rehearse.result(runner_output(paced=1), clip, True)
        self.assertEqual((paced["stt_load_ms"], paced["startup_backlog_ms"], paced["first_input_ms"]),
                         (17, 0, 10))
        for mode, fields in ((0, {"startup_backlog_ms": 0}), (0, {"first_input_ms": 0}),
                             (1, {"first_input_ms": 11}), (1, {"startup_backlog_ms": -2}),
                             (1, {"startup_backlog_ms": 11}), (1, {"stt_load_ms": -2}),
                             (1, {"first_input_ms": -2}), (1, {"stt_load_ms": True})):
            with self.subTest(fields=fields), self.assertRaises(rehearse.Refused):
                rehearse.result(runner_output(paced=mode, **fields), clip, bool(mode))

    def test_stale_or_nonbinary_profile_fields_never_count_as_baseline(self):
        clip = rehearse.inspect(self.file)
        for raw in (runner_output(english=2), runner_output(recall=-1), runner_output(english=True),
                    runner_output().replace('"recall": 0', '"unknown": 0')):
            with self.assertRaises(rehearse.Refused):
                rehearse.result(raw, clip, False)

    def test_installed_app_mismatch_stops_before_audio_and_instrumentation(self):
        self.problem = "wrong APK"
        for args in [(), ("--kit",)]:
            self.package = rehearse.KIT_APK if args else rehearse.TEST_APK
            self.run_cli(*args, expect=1)
        self.assertFalse(self.uploads)
        self.assertFalse(any("install" in c for c in self.commands))

    def test_app_replaced_during_test_install_receives_no_audio(self):
        self.problem = "swap"
        self.run_cli(expect=1)
        self.assertFalse(self.uploads)
        self.assertEqual(self.probes, 2)

    def test_wrong_apk_or_internet_permission_blocks_installation(self):
        for manifest in ("package: dev.vision.meet", "",
                         "package: dev.vision.meet.test\nuses-permission-sdk-23: name='android.permission.INTERNET'"):
            self.manifest = manifest
            self.run_cli(expect=1)
        self.assertTrue(all(c[0] == str(deploy.AAPT) for c in self.commands))

    def test_cleanup_after_failures_and_no_raw_details(self):
        for failure in ("transfer", "size", "timeout", "test failed", "invalid response", "wrong duration", "cleanup"):
            with self.subTest(failure=failure):
                self.problem = failure
                self.deleted.clear()
                self.run_cli(expect=1)
                self.assertEqual(self.deleted, [self.device])

    def test_collision_keeps_other_data(self):
        self.problem = "collision"
        self.run_cli(expect=1)
        self.assertFalse(self.uploads)
        self.assertFalse(self.deleted)

    def test_real_shell_filter_rejects_strings_and_unknown_fields_before_usb(self):
        raw = runner_output().replace(
            "INSTRUMENTATION_STATUS_CODE: 1",
            'INSTRUMENTATION_STATUS_CODE: 1\n'
            'INSTRUMENTATION_STATUS: metrics={"turns":"PRIVATE_TRANSCRIPT"}\n'
            'INSTRUMENTATION_STATUS: metrics={"PRIVATE_UNKNOWN":42}\n'
            'INSTRUMENTATION_STATUS: stream=PRIVATE_TRANSCRIPT',
        )
        command = 'am() { printf "%s" "$FIXTURE"; }\n' + rehearse.test_command(str(uuid.uuid4()), False)
        out = subprocess.check_output(["/bin/sh", "-c", command], env={"FIXTURE": raw}, text=True)
        self.assertNotIn("PRIVATE", out)
        self.assertNotIn("class=", out)
        self.assertEqual(rehearse.result(out, rehearse.inspect(self.file), False)["ok"], 1)

    def test_selection_uses_original_shortest_first_ids_and_quality_once(self):
        for n in (1, 2, 3, 5):
            self.wav(self.root / f"{n}.wav", self.samples * 2 if n == 5 else self.samples[:32*n])
        self.paced = True
        results = self.run_cli("--quality", "--paced", "--fixture", "4")
        self.assertEqual(len(results), 2)
        self.assertEqual(results[0]["quality_pass"], 1)
        self.assertEqual((results[1]["fixture"], results[1]["duration_ms"]), (4, 10))
        self.assertEqual(results[1]["points"], 2)
        self.assertEqual(self.uploads, [self.samples])
        self.assertEqual(self.probes, 3)
        self.assertEqual(sum(rehearse.QUALITY_CLASS in c[-1] for c in self.commands), 1)

    def test_selection_is_deduplicated_and_no_device_needed_for_verify_only(self):
        self.wav(self.root / "short.wav", self.samples[:32])
        self.wav(self.root / "long.wav", self.samples * 2)
        rows = self.run_cli("--fixture", "3", "--fixture", "1", "--fixture", "3",
                            "--quality", "--verify-only")
        self.assertEqual([row["fixture"] for row in rows], [1, 3])
        self.run_cli("--fixture", "0", expect=1)
        self.run_cli("--fixture", "4", expect=1)
        self.assertFalse(self.commands)

    def test_failed_quality_check_still_runs_replay(self):
        for raw in [quality_output(ok=0, failures=1), quality_output(open_hit=0),
                    quality_output(stale_hits=1), quality_output(valid_refs=3),
                    quality_output(facts=4, valid_refs=4, points=0),
                    quality_output(points=2), quality_output(review=6), quality_output(review=5),
                    quality_output(points=2, decisions=0), quality_output(points=2, tasks=2),
                    quality_output(tasks="PRIVATE_TRANSCRIPT"), quality_output(bad_key=1)]:
            self.uploads.clear()
            self.quality_response = raw
            checked, replayed = self.run_cli("--quality", expect=1)
            self.assertEqual(checked["quality_pass"], 0)
            self.assertEqual(replayed["fixture"], 1)
            self.assertEqual(self.uploads, [self.samples])

    def test_replay_requires_summary_even_if_generation_succeeded(self):
        self.problem = "no points"
        report, = self.run_cli(expect=1)
        self.assertEqual((report["ok"], report["points"]), (1, 0))
        self.assertEqual(self.deleted, [self.device])

    def test_replay_rejects_inconsistent_fact_counts(self):
        for override in (dict(facts=2), dict(tasks=-1), dict(decisions=-1), dict(review=6), dict(facts=5.0)):
            with self.subTest(override=override), self.assertRaises(rehearse.Refused):
                rehearse.result(runner_output(**override), rehearse.inspect(self.file), False)

    def test_busy_and_changed_build_block_quality_and_transfer(self):
        self.states = ["idle", "active"]
        self.run_cli("--quality", expect=1)
        self.states = ["idle"]
        self.problem = "swap"
        self.probes = 0
        self.run_cli("--quality", expect=1)
        self.assertFalse(self.uploads)
        self.assertFalse(any("am instrument" in c[-1] for c in self.commands))

    def test_shell_filter_limits_quality_to_exact_numeric_keys(self):
        raw = (quality_output(ok="PRIVATE_PROMPT") + quality_output(PRIVATE_EXTRA=1)
               + quality_output())
        command = rehearse.filtered_command(rehearse.QUALITY_CLASS, ["-e", "quality", "true"],
                                            "quality", rehearse.QUALITY_KEYS)
        out = subprocess.check_output(
            ["/bin/sh", "-c", 'am() { printf "%s" "$FIXTURE"; }\n' + command],
            env={"FIXTURE": raw}, text=True,
        )
        self.assertNotIn("PRIVATE", out)
        self.assertEqual(rehearse.read_metrics(out, "quality", rehearse.QUALITY_KEYS)["tasks"], 3)


if __name__ == "__main__":
    unittest.main()
