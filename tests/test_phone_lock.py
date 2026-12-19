"""Exercise lock contention in a throwaway checkout without Android tools."""

from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import wave

from tools import phone_lock


class PhoneLockTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        tools = self.root / "tools"
        tools.mkdir()
        for name in ("phone_lock", "rehearse", "deploy", "measure", "ci_install", "speech_models", "notes_models"):
            shutil.copy(phone_lock.ROOT / "tools" / (name + ".py"), tools)
        patcher = patch.object(phone_lock, "ROOT", self.root)
        patcher.start()
        self.addCleanup(patcher.stop)

    def child(self, *args):
        return subprocess.run([sys.executable, "-B", *args], cwd=self.root, timeout=5,
                              capture_output=True, text=True)

    def test_all_device_clis_decline_contention_before_parsing_or_adb(self):
        with phone_lock.exclusive():
            for name in ("deploy", "measure", "rehearse", "ci_install"):
                proc = self.child("tools/" + name + ".py", "--invalid-test-argument")
                self.assertEqual(proc.returncode, 1, proc.stderr)
                self.assertIn("another phone job", proc.stderr)
        self.assertEqual(self.child("tools/deploy.py", "--invalid-test-argument").returncode, 2)

    def test_verify_only_needs_no_device_lock(self):
        with wave.open(str(self.root / "sample.wav"), "wb") as f:
            f.setparams((1, 2, 16000, 0, "NONE", "PCM"))
            f.writeframes(bytes(320))
        with phone_lock.exclusive():
            proc = self.child("tools/rehearse.py", "--directory", ".", "--verify-only")
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertIn('"fixture": 1', proc.stdout)

    def test_exception_and_abrupt_process_exit_release_lock(self):
        with self.assertRaisesRegex(RuntimeError, "synthetic"), phone_lock.exclusive():
            raise RuntimeError("synthetic")
        proc = self.child("-c", "from tools import phone_lock\nimport os\nwith phone_lock.exclusive(): os._exit(0)")
        self.assertEqual(proc.returncode, 0, proc.stderr)
        with phone_lock.exclusive():
            self.assertTrue((self.root / ".local/phone.lock").is_file())

    def test_lock_and_directory_links_are_refused(self):
        folder = self.root / ".local"
        folder.symlink_to(self.root)
        with self.assertRaises(phone_lock.LockError), phone_lock.exclusive():
            self.fail()
        folder.unlink()
        folder.mkdir()
        (folder / "phone.lock").symlink_to(self.root / "unrelated")
        with self.assertRaises(phone_lock.LockError), phone_lock.exclusive():
            self.fail()
        self.assertFalse((self.root / "unrelated").exists())
