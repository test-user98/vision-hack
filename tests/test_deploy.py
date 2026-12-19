"""Hermetic deployment tests. Only tiny temporary fixtures are read."""

import hashlib
import json
from pathlib import Path
import shlex
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from tools import deploy


def sha(data):
    return hashlib.sha256(data).hexdigest()


class ServiceCheckTest(unittest.TestCase):
    def test_shell_probe_reports_only_state_and_rejects_failures(self):
        header = "ACTIVITY MANAGER SERVICES (dumpsys activity services)\n"
        shell = 'dumpsys() { printf "%s\\n" "$fixture"; }\n' + deploy.SERVICE_CHECK
        for fixture, expected in [
            (header + "  (nothing)", "idle"),
            (header + "  * ServiceRecord{1234 u0 dev.vision.meet/.MeetingService}", "active"),
            (header + "  * ServiceRecord{1234 u0 dev.vision.meet/.InferenceService}", "active"),
            ("Permission Denial", "unknown"),
            ("", "unknown"),
            ("Unrecognized status", "unknown"),
        ]:
            with self.subTest(fixture=fixture):
                result = subprocess.run(
                    ["/bin/sh", "-c", shell], env={"fixture": fixture},
                    check=True, capture_output=True, text=True,
                )
                self.assertEqual(expected, result.stdout.strip())


class DeployTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.adb = self.root / "adb"
        self.aapt = self.root / "aapt"
        self.apk = self.root / "app-debug.apk"
        self.patch(deploy, ROOT=self.root, ADB=self.adb, AAPT=self.aapt, APK=self.apk)
        aar = self.root / "runtime.aar"
        aar.write_bytes(b"test-runtime")
        self.speech = self.write("speech/test.onnx", b"\x00\x0d\x0a\xff")
        self.notes = self.write("notes/test.litertlm", b"test notes")
        self.write("speech/unrelated-file.txt", b"private")
        self.patch(
            deploy.speech_models,
            MODELS=[("test.onnx", "", sha(self.speech.read_bytes()))],
            ANDROID=(aar, "", sha(aar.read_bytes())),
        )
        self.patch(deploy.notes_models, MODEL=self.notes.name, SHA256=sha(self.notes.read_bytes()))
        self.permissions = "package: dev.vision.meet\nuses-permission: name='android.permission.RECORD_AUDIO'"
        self.abi = "arm64-v8a,armeabi-v7a"
        self.sdk = "36"
        self.services = "idle"
        self.calls = []
        self.device_files = {}
        self.corrupt = False
        self.patch(deploy.subprocess, run=self.fake)

    def patch(self, module, **values):
        p = patch.multiple(module, **values)
        p.start()
        self.addCleanup(p.stop)

    def write(self, name, content):
        path = self.root / ".models" / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(content)
        return path

    def fake(self, args, **kwargs):
        self.assertTrue(kwargs["check"])
        self.calls.append(args)
        if args[0] == "./gradlew":
            self.assertEqual(args[1:], [":app:testDebugUnitTest", ":app:assembleDebug", ":app:assembleDebugAndroidTest"])
            return subprocess.CompletedProcess(args, 0)
        if args[0] == str(self.aapt):
            self.assertEqual(args[1:], ["dump", "permissions", str(self.apk)])
            result = self.permissions
        else:
            self.assertEqual(kwargs["stderr"], subprocess.DEVNULL)
            self.assertEqual(args[:2], [str(self.adb), "-d"])
            cmd = args[2:]
            if cmd == ["get-state"]:
                result = "device"
            elif cmd == ["shell", "getprop", "ro.product.cpu.abilist"]:
                result = self.abi
            elif cmd == ["shell", "getprop", "ro.build.version.sdk"]:
                result = self.sdk
            elif cmd == ["shell", "-T", deploy.SERVICE_CHECK]:
                result = self.services
            elif cmd == ["install", "-r", str(self.apk)]:
                result = "Success"
            elif cmd == ["shell", "am", "start", "-W", "-n", "dev.vision.meet/.MainActivity"]:
                result = "Status: ok"
            else:
                self.assertEqual(cmd[:2], ["shell", "-T"])
                private = shlex.split(cmd[2])
                self.assertEqual(private[:4], ["run-as", "dev.vision.meet", "sh", "-c"])
                result = self.private(private[4], kwargs["stdin"])
        return subprocess.CompletedProcess(args, 0, result.encode())

    def private(self, script, source):
        words = script.split()
        if script.startswith("if [ -f "):
            value = self.device_files.get(words[3])
            return sha(value) if value is not None else ""
        if script.startswith("umask 077; cat > "):
            self.device_files[words[-1]] = source.read() + (b"!" if self.corrupt else b"")
        elif words[0] == "sha256sum":
            return sha(self.device_files[words[1]]) + "  " + words[1]
        elif words[0] == "mv":
            self.device_files[words[-1]] = self.device_files.pop(words[-2])
        elif words[0] == "rm":
            self.device_files.pop(words[-1], None)
        else:
            self.assertIn(script, ["umask 077; mkdir -p no_backup/models/speech no_backup/models/notes",
                                   "umask 077; mkdir -p no_backup/models/whisper",
                                   "umask 077; mkdir -p no_backup/models/turbo",
                                   "umask 077; mkdir -p no_backup/models/parakeet",
                                   "umask 077; mkdir -p no_backup/models/trelis",
                                   "umask 077; mkdir -p no_backup/models/speech-fast"])
        return ""

    def run_cli(self):
        with patch("sys.argv", ["deploy.py"]):
            deploy.main()

    def test_progress_is_an_overwritten_allowlisted_snapshot(self):
        file = self.root / ".local/deployment.json"
        snapshots = []
        save = deploy.progress

        def capture(*args):
            save(*args)
            snapshots.append(json.loads(file.read_text()))

        with patch.object(deploy, "progress", side_effect=capture):
            self.run_cli()
        self.assertEqual([r["stage"] for r in snapshots], [
            "usb_check", "verify_assets", "build", "idle_check", "install",
            "model_transfer", "model_transfer", "model_transfer", "launch", "launched",
        ])
        for row in snapshots:
            self.assertRegex(row["utc"], r"^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\+00:00$")
            self.assertTrue(set(row) <= {"stage", "utc", "verified", "total"})
        self.assertEqual([(r["verified"], r["total"]) for r in snapshots[5:]],
                         [(0, 2), (1, 2), (2, 2), (2, 2), (2, 2)])
        deploy.progress("private-device-name")
        deploy.progress("model_transfer", "private-file", 2)
        self.assertEqual(snapshots[-1], json.loads(file.read_text()))
        self.assertEqual([file], list(file.parent.iterdir()))

    def test_failed_upload_keeps_last_verified_count_without_details(self):
        self.device_files["no_backup/models/speech/test.onnx"] = self.speech.read_bytes()
        self.corrupt = True
        with self.assertRaisesRegex(RuntimeError, "SHA-256 mismatch"):
            deploy.Phone().install(deploy.checked_assets())
        status = json.loads((self.root / ".local/deployment.json").read_text())
        status.pop("utc")
        self.assertEqual(status, {"stage": "model_transfer", "verified": 1, "total": 2})

    def test_status_write_error_does_not_interrupt_deployment(self):
        with patch.object(Path, "replace", side_effect=PermissionError("private failure")):
            self.run_cli()
        self.assertIn(".MainActivity", self.calls[-1][-1])
        self.assertFalse(list((self.root / ".local").iterdir()))

    def test_install_and_rerun_preserves_unchanged_models(self):
        self.run_cli()
        commands = [" ".join(args) for args in self.calls]
        self.assertLess(next(i for i, c in enumerate(commands) if "dump permissions" in c),
                        next(i for i, c in enumerate(commands) if "install -r" in c))
        self.assertIn(".MainActivity", commands[-1])
        self.assertEqual(self.device_files, {
            "no_backup/models/speech/test.onnx": self.speech.read_bytes(),
            "no_backup/models/notes/test.litertlm": self.notes.read_bytes(),
        })
        self.calls.clear()
        self.run_cli()
        self.assertTrue(any(args[0] == "./gradlew" for args in self.calls))
        self.assertTrue(any("install" in args for args in self.calls))
        self.assertFalse(any("cat >" in args[-1] for args in self.calls))

    def test_fast_profile_is_optional_verified_and_reuses_shared_files(self):
        self.patch(deploy.speech_models, FAST_MODELS=[("test.onnx", "", sha(b"fast"))])
        with self.assertRaises(ValueError):
            deploy.checked_assets(fast=True)
        self.write("speech-fast/test.onnx", b"fast")
        self.run_cli()
        self.assertNotIn("no_backup/models/speech-fast/test.onnx", self.device_files)
        self.calls.clear()
        with patch("sys.argv", ["deploy.py", "--fast"]):
            deploy.main()
        self.assertEqual(self.device_files["no_backup/models/speech-fast/test.onnx"], b"fast")
        self.assertEqual(sum("cat >" in args[-1] for args in self.calls), 1)

    def test_optional_comparison_models_are_independent_and_never_replace_live_speech(self):
        self.patch(deploy.speech_models, WHISPER_MODELS=[("small.onnx", "", sha(b"small"))],
                   TRELIS_MODELS=[("test.onnx", "", sha(b"mixed"))],
                   PARAKEET_MODELS=[("test.onnx", "", sha(b"english"))],
                   TURBO_MODELS=[("turbo.onnx", "", sha(b"larger"))])
        self.write("whisper/small.onnx", b"small")
        self.write("turbo/turbo.onnx", b"invalid")
        self.run_cli()
        self.assertEqual(len(self.device_files), 2)
        with self.assertRaises(ValueError):
            deploy.checked_assets(turbo=True)
        deploy.main(["--whisper"])
        self.assertEqual(len(self.device_files), 3)
        self.write("turbo/turbo.onnx", b"larger")
        deploy.main(["--whisper", "--turbo"])
        self.assertEqual(self.device_files["no_backup/models/speech/test.onnx"], self.speech.read_bytes())
        self.assertEqual(self.device_files["no_backup/models/whisper/small.onnx"], b"small")
        self.assertEqual(self.device_files["no_backup/models/turbo/turbo.onnx"], b"larger")
        self.assertEqual(len(self.device_files), 4)
        self.write("parakeet/test.onnx", b"english")
        self.write("trelis/test.onnx", b"mixed")
        deploy.main(["--parakeet", "--trelis"])
        self.assertEqual(self.device_files["no_backup/models/trelis/test.onnx"], b"mixed")
        self.assertEqual(self.device_files["no_backup/models/parakeet/test.onnx"], b"english")
        self.assertEqual(self.device_files["no_backup/models/speech/test.onnx"], self.speech.read_bytes())

    def test_invalid_host_model_does_not_install(self):
        self.notes.write_bytes(b"corrupt")
        with self.assertRaises(ValueError):
            deploy.checked_assets()
        self.assertFalse(self.calls)

    def test_corrupt_transfer_never_replaces_existing_copy_or_launches(self):
        self.corrupt = True
        old = {"no_backup/models/speech/test.onnx": b"old model"}
        self.device_files.update(old)
        with self.assertRaisesRegex(RuntimeError, "SHA-256 mismatch"):
            deploy.Phone().install(deploy.checked_assets())
        self.assertEqual(old, self.device_files)
        self.assertFalse(any("am" in args for args in self.calls))

    def test_wrong_permission_dump_fails_closed(self):
        valid = self.permissions
        for permissions in [
            valid + "\nuses-permission: name='android.permission.INTERNET'",
            valid + '\nuses-permission-sdk-23: name="android.permission.INTERNET"',
            valid.replace("dev.vision.meet", "dev.vision.meet.stale"),
            valid.replace("dev.vision.meet", "dev.elsewhere") + "\nuses-permission: dev.vision.meet.OTHER",
            valid.replace("RECORD_AUDIO", "RECORD_AUDIO_EXTRA"),
            "",
        ]:
            self.permissions = permissions
            with self.assertRaises(RuntimeError):
                deploy.build()
        self.permissions = "package: name='dev.vision.meet' versionCode='1'\nuses-permission: android.permission.RECORD_AUDIO"
        deploy.build()
        self.assertFalse(any(args[0] == str(self.adb) for args in self.calls))

    def test_unsupported_devices_and_recording_are_left_alone(self):
        for self.abi, self.sdk in [("x86_64", "35"), ("arm64-v8a", "29")]:
            with self.assertRaises(RuntimeError):
                deploy.Phone().check()
        self.services = "active"
        with self.assertRaisesRegex(RuntimeError, "active meeting"):
            deploy.Phone().install([])
        for self.services in ["unknown", "Permission Denial", ""]:
            with self.assertRaisesRegex(RuntimeError, "confirm Minutes is idle"):
                deploy.Phone().install([])
        self.assertFalse(any("install" in args for args in self.calls))


if __name__ == "__main__":
    unittest.main()
