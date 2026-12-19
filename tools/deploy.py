#!/usr/bin/env python3
"""Test Minutes, verify its debug APK, and deploy it and pinned models to one S25.

Run tools/setup-mac.sh once. USB is the default. --serial chooses an already
authorised device explicitly when several devices are attached.
"""

import argparse
from contextlib import suppress
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shlex
import subprocess
import tempfile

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
STAGES = {"usb_check", "verify_assets", "build", "idle_check", "install",
          "model_transfer", "launch", "launched"}


def progress(stage, verified=0, total=0):
    """Replace the last-known stage atomically. Never persist ADB output or identifiers."""
    if type(stage) is not str or stage not in STAGES:
        return
    if type(verified) is not int or type(total) is not int or not 0 <= verified <= total:
        return
    folder = ROOT / ".local"
    with suppress(OSError):
        if folder.is_symlink():
            return
        folder.mkdir(exist_ok=True)
        snapshot = {"stage": stage, "utc": datetime.now(timezone.utc).isoformat(timespec="seconds")}
        if stage in {"model_transfer", "launch", "launched"}:
            snapshot.update(verified=verified, total=total)
        temp = tempfile.NamedTemporaryFile(dir=folder, mode="w", encoding="ascii", delete=False)
        try:
            with temp:
                json.dump(snapshot, temp)
                temp.write("\n")
            Path(temp.name).replace(folder / "deployment.json")
        finally:
            Path(temp.name).unlink(missing_ok=True)


def checked_assets(fast=False, whisper=False, turbo=False, parakeet=False, trelis=False):
    """Explicit pin list only. A stray local file must never be sent to the phone."""
    aar, _, digest = speech_models.ANDROID
    speech_models.ensure(aar, "", digest, verify_only=True)
    root = ROOT / ".models"
    manifest = [("speech/" + name, sha) for name, _, sha in speech_models.MODELS]
    if fast:
        manifest.extend(("speech-fast/" + name, sha) for name, _, sha in speech_models.FAST_MODELS)
    if whisper:
        manifest.extend(("whisper/" + name, sha) for name, _, sha in speech_models.WHISPER_MODELS)
    if turbo:
        manifest.extend(("turbo/" + name, sha) for name, _, sha in speech_models.TURBO_MODELS)
    if parakeet:
        manifest.extend(("parakeet/" + name, sha) for name, _, sha in speech_models.PARAKEET_MODELS)
    if trelis:
        manifest.extend(("trelis/" + name, sha) for name, _, sha in speech_models.TRELIS_MODELS)
    manifest.append(("notes/" + notes_models.MODEL, notes_models.SHA256))
    for relative, sha in manifest:
        if not re.fullmatch(r"(?:speech(?:-fast)?|notes|whisper|turbo|parakeet|trelis)/[A-Za-z0-9][A-Za-z0-9._-]*", relative):
            raise ValueError("Invalid model filename")
        speech_models.ensure(root / relative, "", sha, verify_only=True)
    return manifest


def output(args, source=None):
    completed = subprocess.run(
        args, cwd=ROOT, stdin=source if source is not None else subprocess.DEVNULL,
        stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, check=True,
    )
    return completed.stdout.decode("utf-8", errors="replace").strip()


def build():
    subprocess.run(
        ["./gradlew", ":app:testDebugUnitTest", ":app:assembleDebug", ":app:assembleDebugAndroidTest"],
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

    def install(self, assets, apk=None):
        # Package replacement stops the running process. Never interrupt a meeting.
        progress("idle_check")
        active = self.adb("shell", "-T", SERVICE_CHECK)
        if active == "active":
            raise RuntimeError("Finish the active meeting or notes processing before updating Minutes")
        if active != "idle":
            raise RuntimeError("Could not confirm Minutes is idle. Check USB debugging and retry.")
        progress("install")
        if "Success" not in self.adb("install", "-r", str(APK if apk is None else apk)):
            raise RuntimeError("APK install failed. Existing app data was left in place.")
        total = len(assets)
        progress("model_transfer", 0, total)
        self.private("umask 077; mkdir -p no_backup/models/speech no_backup/models/notes")
        for folder in ("speech-fast", "whisper", "turbo", "parakeet", "trelis"):
            if any(relative.startswith(folder + "/") for relative, _ in assets):
                self.private(f"umask 077; mkdir -p no_backup/models/{folder}")
        for n, (relative, expected) in enumerate(assets, 1):
            self.transfer(relative, expected)
            progress("model_transfer", n, total)
        progress("launch", total, total)
        launched = self.adb("shell", "am", "start", "-W", "-n", PACKAGE + "/.MainActivity")
        if "Status: ok" not in launched:
            raise RuntimeError("Unable to confirm that Minutes launched")
        progress("launched", total, total)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", help="Target device from adb devices")
    parser.add_argument("--fast", action="store_true", help="Also install the optional 160 ms encoder")
    parser.add_argument("--whisper", action="store_true", help="Install the optional Whisper Small benchmark pack")
    parser.add_argument("--turbo", action="store_true", help="Install the optional Whisper Large v3 Turbo benchmark pack")
    parser.add_argument("--parakeet", action="store_true", help="Install the English-only Parakeet TDT v2 pack")
    parser.add_argument("--trelis", action="store_true", help="Install the Trelis Whisper Hinglish INT8 pack")
    args = parser.parse_args(argv)
    phone = Phone(args.serial)
    try:
        progress("usb_check")
        phone.check()
        progress("verify_assets")
        assets = checked_assets(fast=args.fast, whisper=args.whisper, turbo=args.turbo,
                                parakeet=args.parakeet, trelis=args.trelis)
        progress("build")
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
    if __package__:
        from . import phone_lock
    else:
        import phone_lock
    raise SystemExit(phone_lock.cli(main))
