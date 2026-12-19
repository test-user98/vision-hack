#!/usr/bin/env python3
"""Test Minutes, verify its debug APK, and deploy it and pinned models to one S25.

Run tools/setup-mac.sh once. USB is the default. --serial chooses an already
authorised device explicitly when several devices are attached.
"""

import argparse
from contextlib import suppress
from pathlib import Path
import re
import shlex
import subprocess

if __package__:
    from . import notes_models, speech_models
else:
    import notes_models
    import speech_models


ROOT = Path(__file__).resolve().parents[1]
SDK = ROOT / ".tools" / "sdk"
ADB = SDK / "platform-tools" / "adb"
AAPT = SDK / "build-tools" / "35.0.0" / "aapt"
APK = ROOT / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
PACKAGE = "dev.vision.meet"


def checked_assets(fast=False):
    """Explicit pin list only. A stray local file must never be sent to the phone."""
    aar, _, digest = speech_models.ANDROID
    speech_models.ensure(aar, "", digest, verify_only=True)
    root = ROOT / ".models"
    manifest = [("speech/" + name, sha) for name, _, sha in speech_models.MODELS]
    if fast:
        manifest.extend(("speech-fast/" + name, sha) for name, _, sha in speech_models.FAST_MODELS)
    manifest.append(("notes/" + notes_models.MODEL, notes_models.SHA256))
    for relative, sha in manifest:
        if not re.fullmatch(r"(?:speech(?:-fast)?|notes)/[A-Za-z0-9][A-Za-z0-9._-]*", relative):
            raise ValueError("Invalid model filename")
        speech_models.ensure(root / relative, "", sha, verify_only=True)
    return manifest


def output(args, source=None):
    completed = subprocess.run(
        args, cwd=ROOT, stdin=source if source is not None else subprocess.DEVNULL,
        stdout=subprocess.PIPE, check=True,
    )
    return completed.stdout.decode("utf-8", errors="replace").strip()


def build():
    subprocess.run(
        ["./gradlew", ":app:testDebugUnitTest", ":app:assembleDebug"],
        cwd=ROOT, check=True,
    )
    manifest = output([str(AAPT), "dump", "permissions", str(APK)])
    packages, permissions = [], set()
    for line in manifest.splitlines():
        tag, _, raw = line.strip().partition(":")
        if tag != "package" and not tag.startswith("uses-permission"):
            continue
        fields = shlex.split(raw)
        if not fields:
            raise RuntimeError("Incomplete APK permission report")
        name = fields[0].removeprefix("name=")
        if tag == "package":
            packages.append(name)
        else:
            permissions.add(name)
    if "android.permission.INTERNET" in permissions:
        raise RuntimeError("Refusing to install an APK with INTERNET permission")
    if "android.permission.RECORD_AUDIO" not in permissions or packages != [PACKAGE]:
        raise RuntimeError("Cannot verify the Minutes APK permissions")


# Keep service details on the handset. Only a state token crosses USB.
SERVICE_CHECK = f"""
services=$(dumpsys activity services {PACKAGE} 2>&1) || exit 1
case "$services" in
  *MeetingService*|*InferenceService*) echo active ;;
  *'Permission Denial'*|*'Permission denied'*|*Exception*) echo unknown ;;
  'ACTIVITY MANAGER SERVICES (dumpsys activity services)'*'(nothing)'*) echo idle ;;
  *) echo unknown ;;
esac
"""


class Phone:
    def __init__(self, serial=None):
        self.command = [str(ADB)] + (["-s", serial] if serial else ["-d"])

    def adb(self, *args, source=None):
        return output([*self.command, *args], source)

    def check(self):
        try:
            if self.adb("get-state") != "device":
                raise RuntimeError("The selected Android device is unavailable")
        except subprocess.CalledProcessError as exc:
            raise RuntimeError(
                "Connect one phone, enable USB debugging and accept the Mac on the unlocked phone."
            ) from exc
        abis = self.adb("shell", "getprop", "ro.product.cpu.abilist")
        if "arm64-v8a" not in abis.split(","):
            raise RuntimeError("This build requires an arm64-v8a phone")
        if int(self.adb("shell", "getprop", "ro.build.version.sdk")) < 31:
            raise RuntimeError("This build requires Android 12 or later")

    def private(self, script, source=None):
        # Disable the PTY so every byte reaches cat unchanged. The phone's shell
        # parses the quoted command once. Only run-as handles private model files.
        cmd = shlex.join(["run-as", PACKAGE, "sh", "-c", script])
        return self.adb("shell", "-T", cmd, source=source)

    def transfer(self, relative, expected):
        destination = "no_backup/models/" + relative
        current = self.private(f"if [ -f {destination} ]; then sha256sum {destination}; fi")
        if current and current.split()[0] == expected:
            print("Already verified", relative, flush=True)
            return
        temp = destination + ".part"
        print("Installing", relative, flush=True)
        try:
            with (ROOT / ".models" / relative).open("rb") as source:
                self.private(f"umask 077; cat > {temp}", source)
            checksum = self.private(f"sha256sum {temp}")
            if not checksum or checksum.split()[0] != expected:
                raise RuntimeError(f"Device SHA-256 mismatch for {relative}")
            self.private(f"mv -f {temp} {destination}")
        except (OSError, RuntimeError, subprocess.CalledProcessError):
            with suppress(OSError, subprocess.CalledProcessError):
                self.private(f"rm -f {temp}")
            raise

    def install(self, assets):
        # Package replacement stops the running process. Never interrupt a meeting.
        active = self.adb("shell", "-T", SERVICE_CHECK)
        if active == "active":
            raise RuntimeError("Finish the active meeting or notes processing before updating Minutes")
        if active != "idle":
            raise RuntimeError("Could not confirm Minutes is idle. Check USB debugging and retry.")
        if "Success" not in self.adb("install", "-r", str(APK)):
            raise RuntimeError("APK install failed. Existing app data was left in place.")
        self.private("umask 077; mkdir -p no_backup/models/speech no_backup/models/notes")
        if any(relative.startswith("speech-fast/") for relative, _ in assets):
            self.private("umask 077; mkdir -p no_backup/models/speech-fast")
        for relative, expected in assets:
            self.transfer(relative, expected)
        launched = self.adb("shell", "am", "start", "-W", "-n", PACKAGE + "/.MainActivity")
        if "Status: ok" not in launched:
            raise RuntimeError("Unable to confirm that Minutes launched")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", help="Target device from adb devices")
    parser.add_argument("--fast", action="store_true", help="Also install the optional 160 ms encoder")
    args = parser.parse_args()
    phone = Phone(args.serial)
    try:
        phone.check()
        assets = checked_assets(args.fast)
        build()
        phone.install(assets)
    except FileNotFoundError as exc:
        parser.exit(1, f"Missing {exc.filename}. Run tools/setup-mac.sh first.\n")
    except subprocess.CalledProcessError as exc:
        parser.exit(1, f"Deployment stopped. {Path(exc.cmd[0]).name} exited {exc.returncode}.\n")
    except (OSError, ValueError, RuntimeError) as exc:
        parser.exit(1, f"Deployment stopped. {exc}\n")
    print("Minutes launched. Verify model readiness, then rehearse unplugged in airplane mode.")


if __name__ == "__main__":
    main()
