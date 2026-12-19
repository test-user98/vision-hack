#!/usr/bin/env python3
"""Install a verified Minutes main-branch CI build using the local Android debug identity."""

import argparse
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import shutil
import stat
import subprocess
import sys
import tempfile
import zipfile

if __package__:
    from . import deploy
else:
    import deploy

REPO = "test-user98/vision-hack"
WORKFLOW = ".github/workflows/android.yml"
NAME = "minutes-device-kit"
FILES = {"debug/app-debug.apk": deploy.PACKAGE,
         "androidTest/debug/app-debug-androidTest.apk": deploy.PACKAGE + ".test"}
JAVA = deploy.ROOT / ".tools/jdk/Contents/Home"
SIGNER = deploy.AAPT.with_name("apksigner")
ALIAS = "androiddebugkey"
LIMIT = 256 * 1024 * 1024


def require(ok, message):
    if not ok:
        raise RuntimeError(message)


def run(*args, out=subprocess.PIPE):
    env = dict(os.environ, JAVA_HOME=str(JAVA), PATH=str(JAVA / "bin") + os.pathsep + os.environ["PATH"])
    result = subprocess.run(args, cwd=deploy.ROOT, env=env, stdin=subprocess.DEVNULL,
                            stdout=out, stderr=subprocess.PIPE, check=True)
    return (result.stdout or b"").decode().strip()


def api(endpoint, out=None):
    args = ("gh", "api", "--hostname", "github.com", f"repos/{REPO}/{endpoint}")
    if out is not None:
        run(*args, out=out)
    else:
        return json.loads(run(*args))


def checkout():
    require(run("git", "remote", "get-url", "--all", "origin") == f"https://github.com/{REPO}.git"
            and run("git", "symbolic-ref", "HEAD") == "refs/heads/main", "Unexpected checkout.")
    require(not run("git", "--no-optional-locks", "status", "--porcelain", "--untracked-files=all",
                    "--", "app", "gradle", "gradlew", "*.gradle*", "gradle.properties",
                    WORKFLOW, "tools"), "Commit local build changes before installing a CI build.")
    return run("git", "rev-parse", "HEAD")


def artifact(run_id, sha):
    endpoint = f"actions/runs/{run_id}"
    job = api(endpoint)
    require(job["id"] == run_id and job["repository"]["full_name"] == REPO
            and job["head_repository"]["full_name"] == REPO and job["event"] == "push"
            and job["status"] == "completed" and job["conclusion"] == "success"
            and job["head_sha"] == sha and job["head_branch"] == "main" and job["path"] == WORKFLOW
            and api("git/ref/heads/main")["object"]["sha"] == sha,
            "Run must be a successful Android push matching local and GitHub main.")
    data = api(endpoint + f"/artifacts?name={NAME}")
    kits = [a for a in data["artifacts"] if a["name"] == NAME]
    require(len(kits) == 1 and data["total_count"] == 1, "Expected one device kit.")
    kit = kits[0]
    require(kit["expired"] is False and type(kit["id"]) is int and kit["id"] > 0
            and 0 < kit["size_in_bytes"] <= LIMIT
            and re.fullmatch("sha256:[0-9a-f]{64}", kit["digest"])
            and kit["workflow_run"]["id"] == run_id and kit["workflow_run"]["head_sha"] == sha,
            "Unverifiable or expired device kit.")
    return kit


def unpack(kit, folder):
    archive = folder / "kit.zip"
    with archive.open("xb") as stream:
        api(f"actions/artifacts/{kit['id']}/zip", out=stream)
    digest = hashlib.sha256()
    with archive.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    require("sha256:" + digest.hexdigest() == kit["digest"], "Artifact SHA-256 mismatch.")
    with zipfile.ZipFile(archive) as bundle:
        require(sorted(bundle.namelist()) == sorted(FILES), "Unexpected device kit contents.")
        for path in FILES:
            info = bundle.getinfo(path)
            require(info.orig_filename == path and 0 < info.file_size <= LIMIT
                    and stat.S_IFMT(info.external_attr >> 16) in (0, stat.S_IFREG),
                    "Unexpected APK type or size.")
            with bundle.open(info) as src, (folder / Path(path).name).open("xb") as dst:
                shutil.copyfileobj(src, dst)


def check_apk(path, package):
    manifest = run(str(deploy.AAPT), "dump", "permissions", str(path))
    packages, permissions = [], set()
    for line in manifest.splitlines():
        tag, _, values = line.strip().partition(":")
        if tag == "package" or tag.startswith("uses-permission"):
            name = shlex.split(values)[0].removeprefix("name=")
            if tag == "package":
                packages.append(name)
            else:
                permissions.add(name)
    require(packages == [package] and "android.permission.INTERNET" not in manifest and
            (package != deploy.PACKAGE or "android.permission.RECORD_AUDIO" in permissions),
            "APK package or permissions failed verification.")


def debug_key():
    directory = Path.home() / ".android"
    key = directory / "debug.keystore"
    require(not directory.is_symlink() and not key.is_symlink(), "Unexpected debug keystore link.")
    directory.mkdir(mode=0o700, exist_ok=True)
    tool = str(JAVA / "bin/keytool")
    options = ["-alias", ALIAS, "-storepass", "android"]
    if not key.exists():
        # Create beside the target. Linking is atomic and cannot overwrite an existing key.
        with tempfile.TemporaryDirectory(dir=directory) as tmp:
            fresh = Path(tmp) / "new.keystore"
            run(tool, "-genkeypair", "-keystore", str(fresh), *options,
                "-keypass", "android", "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "10000", "-dname", "CN=Android Debug,O=Android,C=US")
            fresh.chmod(0o600)
            os.link(fresh, key)
    require(key.is_file() and not key.is_symlink(), "Invalid debug key path.")
    details = run(tool, "-J-Duser.language=en", "-J-Duser.country=US", "-list", "-v",
                  "-keystore", str(key), *options)
    owner = re.search(r"^Owner: (.+)$", details, re.M)
    fingerprint = re.search(r"SHA256:\s*([0-9A-Fa-f:]+)", details)
    require(owner and set(owner[1].split(", ")) == {"CN=Android Debug", "O=Android", "C=US"}
            and "PrivateKeyEntry" in details and fingerprint, "Expected the standard Android debug key.")
    return key, fingerprint[1].replace(":", "").lower()


def sign(folder):
    for name, package in FILES.items():
        check_apk(folder / Path(name).name, package)
    key, fingerprint = debug_key()
    signed = folder / "signed"
    signed.mkdir()
    for name, package in FILES.items():
        apk = signed / Path(name).name
        run(str(SIGNER), "sign", "--ks", str(key), "--ks-key-alias", ALIAS,
            "--ks-pass", "pass:android", "--key-pass", "pass:android", "--v4-signing-enabled",
            "false", "--out", str(apk), str(folder / apk.name))
        cert = run(str(SIGNER), "verify", "--print-certs", str(apk))
        require(re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})$", cert, re.M)
                == [fingerprint], "Local APK signer mismatch.")
        check_apk(apk, package)
    return signed


def install(run_id, serial=None, fast=False):
    require(run_id > 0, "Supply a positive GitHub run ID.")
    sha = checkout()
    print("Checking GitHub Actions run and device kit.", flush=True)
    kit = artifact(run_id, sha)
    deploy.progress("usb_check")
    phone = deploy.Phone(serial)
    phone.check()
    deploy.progress("verify_assets")
    assets = deploy.checked_assets(fast)
    target = deploy.ROOT / ".local/device-kit"
    require(not target.parent.is_symlink() and not target.is_symlink(), "Unsafe kit directory.")
    target.mkdir(mode=0o700, parents=True, exist_ok=True)
    with (target.parent / "ci-install.lock").open("a+b") as lock, tempfile.TemporaryDirectory(dir=target) as temp:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        folder = Path(temp)
        unpack(kit, folder)
        signed = sign(folder)
        require(checkout() == sha and api("git/ref/heads/main")["object"]["sha"] == sha,
                "Main changed. Run cancelled.")
        # Pass this invocation's immutable input to ADB. Keep the previous kit
        # intact if the idle check, install, model verification or launch fails.
        phone.install(assets, apk=signed / "app-debug.apk")
        for path in FILES:
            apk = signed / Path(path).name
            apk.replace(target / apk.name)
    print("Verified and launched Minutes from the current main build.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run-id", type=int, required=True)
    parser.add_argument("--serial")
    parser.add_argument("--fast", action="store_true")
    args = parser.parse_args()
    try:
        install(args.run_id, args.serial, args.fast)
    except subprocess.CalledProcessError as error:
        parser.exit(1, f"Stopped. {Path(error.cmd[0]).name} exited {error.returncode}.\n")
    except RuntimeError as error:
        parser.exit(1, f"Stopped. {error}\n")
    except (OSError, ValueError, KeyError, TypeError, IndexError, zipfile.BadZipFile):
        parser.exit(1, "Stopped. Check GitHub CLI access, SDK, debug key and device kit.\n")


if __name__ == "__main__":
    if __package__:
        from . import phone_lock
    else:
        import phone_lock
    raise SystemExit(phone_lock.cli(main))
