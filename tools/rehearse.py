#!/usr/bin/env python3
"""Check local WAV fixtures or replay them through the installed Minutes debug app.

Use --verify-only first. This mode needs neither Android tools nor a phone.
Every stdout line is numeric JSON. A run of digital zeroes can be silence or
missing input. Full-scale samples flag possible clipping. Neither proves a fault.
"""

import argparse
from array import array
from dataclasses import dataclass, field
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import stat
import struct
import subprocess
import sys
import tempfile
import uuid

if __package__:
    from . import deploy
else:
    import deploy


TEST_APK = deploy.ROOT / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
KIT_APK = deploy.ROOT / ".local/device-kit/app-debug-androidTest.apk"
TEST_PACKAGE = "dev.vision.meet.test"
RUNNER = TEST_PACKAGE + "/androidx.test.runner.AndroidJUnitRunner"
TEST_CLASS = "dev.vision.meet.FixtureReplayTest"
QUALITY_CLASS = "dev.vision.meet.NotesQualityTest"
QUALITY_HITS = ("decision_hit", "corrected_hit", "second_hit", "open_hit")
QUALITY_KEYS = frozenset("""
    ok elapsed_ms facts points decisions tasks review valid_refs stale_hits dropped_hits
    validation_failures gpu_fallbacks failures
""".split()).union(QUALITY_HITS)
METRICS = frozenset("""
    ok paced duration_ms elapsed_ms after_stop_ms first_partial_ms turns words
    speakers overlaps facts decisions tasks review missing_evidence pss_kb pss_peak_kb pss_mean_kb
    max_writer_lag_ms asr_ms diarization_ms notes_ms validation_failures failures
    parse_errors invalid_rows rejected_claims reviewed_claims format_fallbacks summary_retries
    native_errors gpu_fallbacks partial_lag_p95_ms partial_samples recall english
    stt_load_ms startup_backlog_ms first_input_ms
""".split())


class Refused(Exception):
    """Only fixed, content-free diagnostics may reach the terminal."""


@dataclass(frozen=True)
class Fixture:
    path: Path = field(repr=False)
    offset: int
    digest: bytes = field(repr=False)
    stats: dict


def bounds(stream, size):
    """Walk RIFF chunks without copying metadata or accepting torn samples."""
    riff, declared, kind = struct.unpack("<4sI4s", stream.read(12))
    if riff != b"RIFF" or kind != b"WAVE" or declared + 8 != size:
        raise Refused("Invalid or truncated WAV container.")
    fmt = data = None
    while stream.tell() < size:
        tag, count = struct.unpack("<4sI", stream.read(8))
        start = stream.tell()
        end = start + count + (count & 1)
        if end > size:
            raise Refused("Truncated WAV chunk.")
        if tag == b"fmt ":
            if fmt is not None or count < 16:
                raise Refused("Invalid WAV format header.")
            fmt = struct.unpack("<HHIIHH", stream.read(16))
        elif tag == b"data":
            if data is not None or not 32 <= count <= 30 * 60 * 32_000 or count % 2:
                raise Refused("Expected one complete PCM stream of at most 30 minutes.")
            data = start, count
        stream.seek(end)
    if fmt != (1, 1, 16_000, 32_000, 2, 16) or data is None:
        raise Refused("Expected an uncompressed 16 kHz mono PCM16 WAV.")
    return data


def inspect(path, destination=None):
    # Reject links and special files. A second scan before upload also catches changes.
    flags = os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK
    with os.fdopen(os.open(path, flags), "rb") as stream:
        info = os.fstat(stream.fileno())
        if not stat.S_ISREG(info.st_mode):
            raise Refused("Expected regular WAV files only.")
        offset, length = bounds(stream, info.st_size)
        stream.seek(offset)
        digest = hashlib.sha256()
        remaining = length
        clipped = zeroes = longest = runs = 0
        while remaining:
            chunk = stream.read(min(remaining, 65_536))
            if not chunk or len(chunk) % 2:
                raise Refused("Truncated WAV data.")
            remaining -= len(chunk)
            digest.update(chunk)
            if destination is not None:
                destination.write(chunk)
            samples = array("h", chunk)
            if sys.byteorder == "big":
                samples.byteswap()
            for sample in samples:
                if sample == 0:
                    zeroes += 1
                    if zeroes == 1600:
                        runs += 1
                    if zeroes > longest:
                        longest = zeroes
                else:
                    zeroes = 0
                    if sample == 32767 or sample == -32768:
                        clipped += 1
        return Fixture(path, offset, digest.digest(), {
            "wav_bytes": info.st_size, "pcm_bytes": length, "duration_ms": length // 32,
            "zero_runs_100ms": runs, "longest_zero_ms": longest // 16,
            "full_scale_samples": clipped,
        })


def fixtures(directory):
    if not directory.is_dir() or directory.is_symlink():
        raise Refused("Specify a directory containing WAV files.")
    paths = [p for p in directory.iterdir() if p.suffix.lower() == ".wav"]
    if not paths:
        raise Refused("No WAV files to check.")
    clips = [inspect(p) for p in sorted(paths)]
    return sorted(clips, key=lambda clip: clip.stats["pcm_bytes"])


def verify_apk(path):
    manifest = deploy.output([str(deploy.AAPT), "dump", "permissions", str(path)])
    names = []
    for line in manifest.splitlines():
        tag, _, properties = line.strip().partition(":")
        if tag == "package":
            fields = shlex.split(properties)
            if fields:
                names.append(fields[0].removeprefix("name="))
    if names != [TEST_PACKAGE] or "android.permission.INTERNET" in manifest:
        raise Refused("Expected the offline Minutes Android test APK.")


def verify_target(phone, expected):
    """Compare the installed program to the selected local build before staging sample audio."""
    probe = f"""
exec 2>/dev/null
base=$(pm path {deploy.PACKAGE} | sed -n 's/^package://p') || exit 1
test -f "$base" || exit 1
actual=$(sha256sum "$base") || exit 1
if [ "${{actual%% *}}" = "{expected}" ]; then echo match; else echo mismatch; fi
"""
    if phone.adb("shell", "-T", probe) != "match":
        raise Refused("Installed Minutes does not match this build. Stopped before the next audio transfer.")


def idle(phone):
    if phone.adb("shell", "-T", deploy.SERVICE_CHECK) != "idle":
        raise Refused("Minutes is active or its service state is unknown. Rehearsal skipped.")


def filtered_command(test, extras, label, keys):
    # Filter on Android before USB transport. Never return runner stdout, errors,
    # traces or arbitrary strings. Repeat the metric checks on the host.
    pair = '"(' + "|".join(sorted(keys)) + ')":[ ]*-?[0-9]+'
    pattern = (r'^INSTRUMENTATION_STATUS: ' + label + '=[{]' + pair + '(,[ ]*' + pair +
               r')*[}]$|^INSTRUMENTATION(_STATUS)?_CODE: -?[0-9]+$')
    command = shlex.join(["am", "instrument", "-w", "-r", "-e", "class", test, *extras, RUNNER])
    return command + " 2>&1 | grep -E " + shlex.quote(pattern)


def test_command(token, paced, recall=False, english=False):
    extras = ["-e", "fixture", token, "-e", "paced", str(paced).lower()]
    if recall or english:
        extras.extend(["-e", "hint", "en" if english else "auto"])
    if recall:
        extras.extend(["-e", "preset", "recall"])
    return filtered_command(TEST_CLASS, extras, "metrics", METRICS)


def run_test(phone, command, timeout):
    # A native inference call may outlive Kotlin's coroutine timeout.
    completed = subprocess.run(
        [*phone.command, "shell", "-T", command],
        cwd=deploy.ROOT, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
        stderr=subprocess.DEVNULL, check=True, timeout=timeout,
    )
    return completed.stdout.decode("ascii")


def read_metrics(output, label, keys):
    lines = output.splitlines()
    prefix = f"INSTRUMENTATION_STATUS: {label}="
    rows = [line[len(prefix):] for line in lines if line.startswith(prefix)]
    if (len(rows) != 1 or not lines or lines[-1] != "INSTRUMENTATION_CODE: -1"
            or "INSTRUMENTATION_STATUS_CODE: 0" not in lines
            or any(line.startswith("INSTRUMENTATION_STATUS_CODE: -") for line in lines)):
        raise Refused("Incomplete instrumentation result. Rebuild and install matching app and test APKs.")
    metrics = json.loads(rows[0], object_pairs_hook=lambda pairs: dict(pairs) if len(pairs) == len(keys) else None)
    if (not isinstance(metrics, dict) or metrics.keys() != keys
            or any(type(value) is not int for value in metrics.values())
            or metrics["ok"] not in (0, 1)):
        raise Refused("Unexpected instrumentation schema. Rebuild and install matching app and test APKs.")
    return metrics


def point_count(metrics):
    # Every fact is exactly one of POINT, DECISION or ACTION.
    points = metrics["facts"] - metrics["decisions"] - metrics["tasks"]
    if (min(points, metrics["decisions"], metrics["tasks"], metrics["review"]) < 0
            or metrics["review"] > metrics["facts"]):
        raise Refused("Inconsistent note counts.")
    return points


def result(output, clip, paced, recall=False, english=False):
    metrics = read_metrics(output, "metrics", METRICS)
    if metrics["recall"] != int(recall) or metrics["english"] != int(english):
        raise Refused("Handset used a different speech profile. Rebuild both packages.")
    if metrics["paced"] != int(paced) or metrics["duration_ms"] != clip.stats["duration_ms"]:
        raise Refused("Invalid fixture metric schema or duration.")
    # Decoder startup is wall time. Live input positions use the recorded audio clock.
    limit = metrics["duration_ms"] if paced else -1
    if (metrics["stt_load_ms"] < -1 or not -1 <= metrics["startup_backlog_ms"] <= limit
            or not -1 <= metrics["first_input_ms"] <= limit):
        raise Refused("Invalid speech startup measurements.")
    metrics["points"] = point_count(metrics)
    return metrics


def quality(phone, expected):
    idle(phone)
    verify_target(phone, expected)
    command = filtered_command(QUALITY_CLASS, ["-e", "quality", "true"], "quality", QUALITY_KEYS)
    try:
        metrics = read_metrics(run_test(phone, command, 180), "quality", QUALITY_KEYS)
        if (min(metrics.values()) < 0 or any(metrics[key] > 1 for key in QUALITY_HITS)
                or metrics["points"] != point_count(metrics)
                or sum(metrics[key] for key in QUALITY_HITS) > metrics["facts"] - metrics["review"]
                or metrics["decision_hit"] > metrics["decisions"]
                or sum(metrics[key] for key in QUALITY_HITS[1:]) > metrics["tasks"]):
            raise Refused("Invalid quality counters.")
    except (Refused, ValueError, subprocess.CalledProcessError):
        print(json.dumps({"quality": 1, "quality_pass": 0, "runner_failures": 1}), flush=True)
        print("Quality test returned no valid result. Check the test APK. Continuing with audio.", file=sys.stderr)
        return False
    # Kotlin's ok means generation completed. The coverage checks can still fail.
    passed = (metrics["ok"] == 1 and metrics["points"] > 0 and all(metrics[key] for key in QUALITY_HITS)
              and metrics["valid_refs"] == metrics["facts"]
              and metrics["failures"] == metrics["stale_hits"] == metrics["dropped_hits"] == 0)
    print(json.dumps({"quality": 1, "quality_pass": int(passed), **metrics}), flush=True)
    if not passed:
        print("Notes quality check failed. Check the hit, citation and error counts. Continuing with audio.",
              file=sys.stderr)
    return passed


def replay(phone, clip, paced, expected, recall=False, english=False):
    token = str(uuid.uuid4())
    stem = "no_backup/rehearsal/" + token
    dest = stem + ".pcm"
    with tempfile.TemporaryFile() as pcm:
        if inspect(clip.path, pcm) != clip:
            raise Refused("A WAV changed after validation.")
        pcm.seek(0)
        idle(phone)
        verify_target(phone, expected)
        # Refuse a collision before enabling cleanup for this UUID only.
        phone.private(f"test ! -e {dest} && test ! -e {stem}.paced.pcm")
        try:
            phone.private(f"umask 077; set -C; cat > {dest}", source=pcm)
            if phone.private(f"wc -c < {dest}").strip() != str(clip.stats["pcm_bytes"]):
                raise Refused("Fixture byte count differs on the phone.")
            idle(phone)
            command = test_command(token, paced, recall, english)
            raw = run_test(phone, command, clip.stats["duration_ms"] / 1000 + 240)
            return result(raw, clip, paced, recall, english)
        finally:
            try:
                phone.private(f"rm -f {dest} {stem}.paced.pcm")
            except (OSError, subprocess.SubprocessError, RuntimeError):
                raise Refused(f"USB cleanup unconfirmed. Rehearsal UUID {token}.") from None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--directory", type=Path, required=True)
    parser.add_argument("--serial", help="Explicit ADB device selector")
    parser.add_argument("--kit", action="store_true", help="Use the matching locally signed CI test package")
    parser.add_argument("--paced", action="store_true", help="Feed audio at normal recording speed")
    parser.add_argument("--english", action="store_true", help="Force English recognition instead of Auto")
    parser.add_argument("--recall", action="store_true", help="Test the opt-in Distant voices profile")
    parser.add_argument("--fixture", type=int, action="append", help="One-based shortest-first index. Repeat to select several.")
    parser.add_argument("--quality", action="store_true", help="Check synthetic meeting notes once before replay")
    parser.add_argument("--verify-only", action="store_true", help="Local WAV checks only")
    args = parser.parse_args()
    try:
        clips = fixtures(args.directory)
        selected = set(args.fixture or range(1, len(clips) + 1))
        if any(i < 1 or i > len(clips) for i in selected):
            raise Refused(f"Fixture index must be between 1 and {len(clips)}.")
        numbered = [(i, clip) for i, clip in enumerate(clips, 1) if i in selected]
        if args.verify_only:
            for i, clip in numbered:
                print(json.dumps({"fixture": i, **clip.stats}), flush=True)
            return 0
        package = KIT_APK if args.kit else TEST_APK
        verify_apk(package)
        phone = deploy.Phone(args.serial)
        phone.check()
        idle(phone)
        main_apk = KIT_APK.with_name("app-debug.apk") if args.kit else deploy.APK
        expected = deploy.speech_models.digest(main_apk)
        verify_target(phone, expected)
        phone.private("test -d .")  # run-as verifies the installed debug target
        if "Success" not in phone.adb("install", "-r", "-t", str(package)).splitlines():
            raise Refused("Android test APK installation failed.")
        failed = args.quality and not quality(phone, expected)
        phone.private("umask 077; mkdir -p no_backup/rehearsal")
        for i, clip in numbered:
            metrics = replay(phone, clip, args.paced, expected, args.recall, args.english)
            print(json.dumps({"fixture": i, **metrics}), flush=True)
            failed |= metrics["ok"] == 0 or metrics["failures"] > 0 or metrics["points"] == 0
        return int(failed)
    except Refused as error:
        print(str(error), file=sys.stderr)
    except subprocess.TimeoutExpired:
        print("Offline rehearsal exceeded its time limit.", file=sys.stderr)
    except KeyboardInterrupt:
        print("Rehearsal cancelled.", file=sys.stderr)
        return 130
    except (OSError, ValueError, RuntimeError, struct.error, subprocess.CalledProcessError):
        print("Unable to verify the WAVs or run the offline rehearsal. Check files, test APK and USB.", file=sys.stderr)
    return 1


if __name__ == "__main__":
    if __package__:
        from . import phone_lock
    else:
        import phone_lock
    sys.exit(phone_lock.cli(main, offline="--verify-only" in sys.argv[1:]))
