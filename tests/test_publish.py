"""Exercise publication against throwaway repositories without network access."""

import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

SCRIPT = Path(__file__).resolve().parents[1] / "tools/publish.py"


class PublishTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        root = Path(temporary.name)
        self.env = {
            key: value for key, value in os.environ.items() if not key.startswith("GIT_")
        }
        self.env.update(GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=os.devnull,
                        GIT_ALLOW_PROTOCOL="file", GIT_TERMINAL_PROMPT="0")
        self.source, self.dest = root / "source", root / "checkout"
        for folder in (self.source, self.dest):
            folder.mkdir()
            self.git(folder, "init", "-q", "-b", "main")
            self.git(folder, "config", "user.name", "Test author")
            self.git(folder, "config", "user.email", "test@example.invalid")
            (folder / "tools").mkdir()
            shutil.copy2(SCRIPT, folder / "tools/publish.py")
            (folder / ".gitignore").write_text(".local/\n*.pcm\n")
        (self.dest / ".local").mkdir()
        self.bundle = self.dest / ".local/minutes.bundle"
        self.bundle_update("first")

    def git(self, folder, *args):
        return subprocess.check_output(["git", *args], cwd=folder, env=self.env).strip()

    def bundle_update(self, text):
        for folder in (self.source, self.dest):
            (folder / "file.txt").write_text(text)
        self.git(self.source, "add", "-A")
        self.git(self.source, "commit", "-qm", text)
        self.export()

    def export(self):
        self.git(self.source, "bundle", "create", str(self.bundle), "main")
        self.bundle.with_suffix(".tip").write_bytes(self.git(self.source, "rev-parse", "main") + b"\n")

    def publish(self, *, fail=False, local=True):
        args = [sys.executable, "tools/publish.py"]
        if local:
            args.append("--local-only")
        process = subprocess.run(args, cwd=self.dest, env=self.env, capture_output=True, text=True)
        self.assertEqual(1 if fail else 0, process.returncode, process.stderr)
        return process.stderr

    def assert_unborn(self):
        self.assertEqual(b"", self.git(self.dest, "for-each-ref", "refs/heads"))
        self.assertFalse((self.dest / ".git/index").exists())

    def test_initial_import_is_idempotent_and_fast_forwards(self):
        ignored = self.dest / "private.pcm"
        ignored.write_bytes(b"fixture")
        for label in ("initial", "same", "updated"):
            if label == "updated":
                self.bundle_update("next")
            self.publish()
            self.assertEqual(self.git(self.source, "rev-parse", "main"),
                             self.git(self.dest, "rev-parse", "main"))
            self.assertEqual(b"", self.git(self.dest, "status", "--porcelain"))
            self.assertEqual(b"fixture", ignored.read_bytes())

    def test_drift_leaves_unborn_branch_and_edits_alone(self):
        path = self.dest / "file.txt"
        path.write_text("uncommitted edit")
        self.assertIn("file.txt", self.publish(fail=True))
        self.assertEqual("uncommitted edit", path.read_text())
        self.assert_unborn()

    def test_staged_file_is_preserved_even_when_it_matches_the_bundle(self):
        self.git(self.dest, "add", "file.txt")
        index = self.dest / ".git/index"
        before = index.read_bytes()
        self.assertIn("staged", self.publish(fail=True))
        self.assertEqual(before, index.read_bytes())
        self.assertEqual(b"", self.git(self.dest, "for-each-ref", "refs/heads"))

    def test_staged_edit_blocks_fast_forward(self):
        self.publish()
        self.bundle_update("next")
        self.git(self.dest, "add", "file.txt")
        original = self.git(self.dest, "rev-parse", "main")
        self.assertIn("staged", self.publish(fail=True))
        self.assertEqual(original, self.git(self.dest, "rev-parse", "main"))
        self.assertEqual(b"next", self.git(self.dest, "show", ":file.txt"))

    def test_independent_history_cannot_be_overwritten(self):
        self.git(self.dest, "add", "-A")
        self.git(self.dest, "commit", "-qm", "unrelated")
        old = self.git(self.dest, "rev-parse", "main")
        self.assertIn("non-fast-forward", self.publish(fail=True))
        self.assertEqual(old, self.git(self.dest, "rev-parse", "main"))

    def test_unexpected_untracked_file_blocks_import(self):
        path = self.dest / "untracked.txt"
        path.write_text("untracked")
        self.assertIn("untracked.txt", self.publish(fail=True))
        self.assertEqual("untracked", path.read_text())
        self.assert_unborn()

    def test_existing_lock_is_preserved(self):
        lock = self.dest / ".git/index.lock"
        lock.write_bytes(b"existing lock")
        self.assertIn("index.lock", self.publish(fail=True))
        self.assertEqual(b"existing lock", lock.read_bytes())
        self.assert_unborn()

    def test_unexpected_push_destination_blocks_default_before_import(self):
        self.git(self.dest, "remote", "add", "origin", "https://github.com/test-user98/vision-hack.git")
        self.git(self.dest, "remote", "set-url", "--push", "origin", str(self.source))
        self.assertIn("destination", self.publish(local=False, fail=True))
        self.assert_unborn()

    def test_reviewed_commit_must_match_bundle_main(self):
        self.bundle.with_suffix(".tip").write_text("f" * 40)
        self.assertIn("reviewed tip", self.publish(fail=True))
        self.assert_unborn()

    def test_wrong_checked_out_branch_is_untouched(self):
        self.git(self.dest, "symbolic-ref", "HEAD", "refs/heads/work")
        self.assertIn("main", self.publish(fail=True))
        self.assertEqual(b"refs/heads/work", self.git(self.dest, "symbolic-ref", "HEAD"))
        self.assert_unborn()

    def rejected_deleted_file(self, name):
        path = self.source / name
        path.parent.mkdir(exist_ok=True, parents=True)
        path.write_bytes(b"fictional test fixture")
        self.git(self.source, "add", "-f", "--", name)
        self.git(self.source, "commit", "-qm", "include prohibited path")
        self.git(self.source, "rm", "-q", "--", name)
        self.git(self.source, "commit", "-qm", "delete prohibited path")
        self.export()
        self.assertIn("bundle history", self.publish(fail=True))
        self.assert_unborn()

    def test_recording_removed_from_tip_still_blocks_publication(self):
        self.rejected_deleted_file("capture.PCM")

    def test_model_removed_from_tip_still_blocks_publication(self):
        self.rejected_deleted_file("artifacts/weights.onnx.data")

    def test_hidden_private_path_removed_from_tip_still_blocks_publication(self):
        self.rejected_deleted_file(".local/private/meeting.json")


if __name__ == "__main__":
    unittest.main()
