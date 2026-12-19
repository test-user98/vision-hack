"""Disposable GitHub, SDK, key and device fixtures only."""

import hashlib
import io
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

from tools import ci_install as ci


class CiInstallTest(unittest.TestCase):
    def mock(self, target, name, **kwargs):
        item = patch.object(target, name, **kwargs)
        self.addCleanup(item.stop)
        return item.start()

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.mock(Path, "home", return_value=self.root)
        self.mock(ci.deploy, "ROOT", new=self.root)
        self.mock(ci.deploy, "checked_assets", return_value=["asset"])
        self.phone = self.mock(ci.deploy, "Phone").return_value
        self.mock(ci, "run", side_effect=self.command)
        self.mock(ci, "api", side_effect=self.api)
        self.sha = "b" * 40
        self.job = dict(id=11, event="push", status="completed", conclusion="success",
                        path=ci.WORKFLOW, head_branch="main", head_sha=self.sha,
                        repository={"full_name": ci.REPO}, head_repository={"full_name": ci.REPO})
        self.kit = dict(id=22, name=ci.NAME, expired=False, workflow_run=self.job)
        self.archive()
        self.dirty = ""
        self.permission = "android.permission.RECORD_AUDIO"
        self.signer = "a" * 64
        self.generated = 0

    def archive(self, extras=()):
        handle = io.BytesIO()
        with zipfile.ZipFile(handle, "w") as z:
            for name in [*ci.FILES, *extras]:
                z.writestr(name, b"ci")
        self.payload = handle.getvalue()
        self.kit.update(size_in_bytes=len(self.payload),
                        digest="sha256:" + hashlib.sha256(self.payload).hexdigest())

    def api(self, endpoint, out=None):
        if endpoint == "git/ref/heads/main":
            return {"object": {"sha": self.sha}}
        if endpoint == "actions/runs/11":
            return self.job
        if endpoint == "actions/runs/11/artifacts?name=minutes-device-kit":
            return {"total_count": 1, "artifacts": [self.kit]}
        self.assertEqual(endpoint, "actions/artifacts/22/zip")
        out.write(self.payload)

    def command(self, *args):
        if args[0] == "git":
            return {"remote": "https://github.com/test-user98/vision-hack.git",
                    "symbolic-ref": "refs/heads/main", "--no-optional-locks": self.dirty,
                    "rev-parse": self.sha}[args[1]]
        if args[0] == str(ci.deploy.AAPT):
            package = "dev.vision.meet" + (".test" if "androidTest" in args[-1] else "")
            return f"package: {package}\nuses-permission: name='{self.permission}'"
        if "-genkeypair" in args:
            self.generated += 1
            Path(args[args.index("-keystore") + 1]).write_bytes(b"debug")
            return ""
        if "-list" in args:
            return "Owner: CN=Android Debug, O=Android, C=US\nPrivateKeyEntry\nSHA256: " + "a" * 64
        self.assertEqual(args[0], str(ci.SIGNER))
        if args[1] == "sign":
            Path(args[args.index("--out") + 1]).write_bytes(b"local")
            return ""
        self.assertEqual(args[1], "verify")
        return "Signer #1 certificate SHA-256 digest: " + self.signer

    def test_exact_signed_pair_and_existing_key_reuse(self):
        target = self.root / ".local/device-kit"

        def verify(assets, apk):
            self.assertEqual(assets, ["asset"])
            self.assertEqual(apk.read_bytes(), b"local")
            self.assertEqual(apk.name, "app-debug.apk")
            self.assertNotEqual(apk.parent, target)

        self.phone.install.side_effect = verify
        ci.install(11)
        self.phone.install.assert_called_once()
        self.assertEqual({p.name: p.read_bytes() for p in target.iterdir()},
                         {"app-debug.apk": b"local", "app-debug-androidTest.apk": b"local"})
        ci.install(11)
        self.assertEqual(self.generated, 1)

    def test_busy_phone_preserves_existing_kit_and_does_not_retry(self):
        target = self.root / ".local/device-kit"
        target.mkdir(parents=True)
        (target / "app-debug-androidTest.apk").write_bytes(b"previous")
        self.phone.install.side_effect = RuntimeError("active meeting")
        with self.assertRaisesRegex(RuntimeError, "active meeting"):
            ci.install(11)
        self.assertEqual((target / "app-debug-androidTest.apk").read_bytes(), b"previous")
        self.phone.install.assert_called_once()

    def test_bad_run_or_dirty_checkout_stops_before_phone(self):
        for field, value in [("event", "pull_request"), ("head_branch", "other"),
                             ("path", "other"), ("conclusion", "failure"), ("head_sha", "old")]:
            with patch.dict(self.job, {field: value}), self.assertRaises(RuntimeError):
                ci.install(11)
        self.dirty = " M app/source"
        with self.assertRaises(RuntimeError):
            ci.install(11)
        self.phone.check.assert_not_called()

    def test_stale_corrupt_or_unexpected_artifact_never_signed(self):
        for change in (dict(expired=True), dict(digest="sha256:" + "b" * 64)):
            with patch.dict(self.kit, change), self.assertRaises(RuntimeError):
                ci.install(11)
        self.archive(["../escape"])
        with self.assertRaises(RuntimeError):
            ci.install(11)
        self.assertEqual(self.generated, 0)
        self.phone.install.assert_not_called()

    def test_wrong_permissions_and_signer_are_rejected(self):
        for self.permission in ["android.permission.INTERNET", "android.permission.RECORD_AUDIO_OTHER"]:
            with self.assertRaises(RuntimeError):
                ci.install(11)
        self.permission = "android.permission.RECORD_AUDIO"
        self.signer = "b" * 64
        with self.assertRaises(RuntimeError):
            ci.install(11)
        self.phone.install.assert_not_called()

    def test_key_creation_cannot_replace_another_key(self):
        key = self.root / ".android/debug.keystore"

        def race(source, destination):
            key.write_bytes(b"already exists")
            raise FileExistsError

        with patch.object(ci.os, "link", side_effect=race), self.assertRaises(FileExistsError):
            ci.install(11)
        self.assertEqual(key.read_bytes(), b"already exists")
        self.phone.install.assert_not_called()


if __name__ == "__main__":
    unittest.main()
