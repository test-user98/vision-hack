#!/usr/bin/env python3
"""Score referenced WAVs on the installed debug app. Build :app:assembleDebugAndroidTest first.

Only numeric error counts, timings and a speaker matrix return over USB.
Indices are one-based, shortest first, exactly as in tools/rehearse.py.
"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import struct
import subprocess
import sys
import tempfile
import uuid

if __package__:
    from . import deploy, rehearse
else:
    import deploy
    import rehearse


TEST = "dev.vision.meet.ReferenceReplayTest"
MATRIX = tuple(f"speaker_{row}{column}" for row in range(4) for column in range(6))
SCORES = frozenset("""
    ok duration_ms asr_ms diarization_ms ref_words hyp_words substitutions deletions
    insertions ref_speakers hyp_speakers
""".split()).union(MATRIX)


def unique_keys(pairs):
    data = dict(pairs)
    if len(data) != len(pairs):
        raise rehearse.Refused("Duplicate reference index.")
    return data


def selected(directory, references, requested):
    with os.fdopen(os.open(references, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as stream:
        info = os.fstat(stream.fileno())
        if not stat.S_ISREG(info.st_mode) or info.st_size > 8 * 1024 * 1024:
            raise rehearse.Refused("Expected a regular reference JSON file.")
        refs = json.load(stream, object_pairs_hook=unique_keys)
    if not isinstance(refs, dict) or any(not re.fullmatch(r"[1-9][0-9]*", k) for k in refs):
        raise rehearse.Refused("Expected numeric reference indices.")
    clips = rehearse.fixtures(directory)
    indices = set(requested or (int(k) for k in refs if int(k) <= len(clips)))
    if not indices or any(i < 1 or i > len(clips) or str(i) not in refs for i in indices):
        raise rehearse.Refused("No matching reference for a requested fixture.")
    jobs = []
    for i in sorted(indices):
        clip, rows = clips[i - 1], refs[str(i)]
        if not isinstance(rows, list) or not 1 <= len(rows) <= 12_000:
            raise rehearse.Refused("Expected between one and 12,000 reference rows.")
        total_units = 0
        for row in rows:
            if (not isinstance(row, list) or len(row) != 4
                    or type(row[0]) is not int or type(row[1]) is not int
                    or not 0 <= row[0] < row[1] <= clip.stats["duration_ms"]
                    or row[2] not in ("A", "B", "C", "D")
                    or not isinstance(row[3], str) or not row[3].strip()):
                raise rehearse.Refused("Invalid word interval or reference format.")
            # Match the Android reader's Kotlin String.length limits.
            units = len(row[3].encode("utf-16-le")) // 2
            total_units += units
            if units > 160 or total_units > 524_288:
                raise rehearse.Refused("Reference text exceeds the benchmark limits.")
        payload = json.dumps(rows, ensure_ascii=False, separators=(",", ":")).encode()
        if len(payload) > 2_000_000:
            raise rehearse.Refused("Selected reference is too large.")
        jobs.append((i, clip, payload))
    return jobs


def command(token, english):
    extras = ["-e", "fixture", token, "-e", "hint", "en" if english else "auto"]
    return rehearse.filtered_command(TEST, extras, "scores", SCORES)


def scores(output, clip):
    row = rehearse.read_metrics(output, "scores", SCORES)
    if min(row.values()) < 0 or row["duration_ms"] != clip.stats["duration_ms"]:
        raise rehearse.Refused("Invalid benchmark counters or duration.")
    voices = sum(any(row[f"speaker_{r}{c}"] for c in range(6)) for r in range(4))
    if row["ok"] and (voices != row["ref_speakers"] or not row["ref_words"]
                      or not row["asr_ms"] or not row["diarization_ms"]
                      or row["ref_words"] != sum(row[key] for key in MATRIX)
                      or row["ref_words"] - row["deletions"] != row["hyp_words"] - row["insertions"]
                      or row["substitutions"] + row["deletions"] > row["ref_words"]):
        raise rehearse.Refused("Inconsistent error counts or speaker matrix.")
    return row


def check_pair(phone, app_digest, test_digest):
    rehearse.idle(phone)
    rehearse.verify_target(phone, app_digest)
    probe = f"""exec 2>/dev/null
base=$(pm path dev.vision.meet.test | sed -n 's/^package://p')
test -f "$base" || exit 1
actual=$(sha256sum "$base") || exit 1
test "${{actual%% *}}" = "{test_digest}" && echo match"""
    if phone.adb("shell", "-T", probe) != "match":
        raise rehearse.Refused("Installed instrumentation differs from this build.")


def upload(phone, path, stream, size, digest):
    stream.seek(0)
    phone.private(f"umask 077; set -C; cat > {path}", source=stream)
    check = (f'test "$(wc -c < {path})" -eq {size} && actual=$(sha256sum {path}) && '
             f'test "${{actual%% *}}" = "{digest}" && echo match')
    if phone.private(check) != "match":
        raise rehearse.Refused("Private benchmark file verification failed.")


def measure(phone, clip, payload, english, digests):
    token = str(uuid.uuid4())
    stem = "no_backup/rehearsal/" + token
    audio, reference = stem + ".pcm", stem + ".json"
    with tempfile.TemporaryFile() as pcm, tempfile.TemporaryFile() as words:
        if rehearse.inspect(clip.path, pcm) != clip:
            raise rehearse.Refused("A WAV changed after validation.")
        words.write(payload)
        check_pair(phone, *digests)
        phone.private(f"test ! -e {audio} && test ! -e {reference}")
        try:
            upload(phone, audio, pcm, clip.stats["pcm_bytes"], clip.digest.hex())
            upload(phone, reference, words, len(payload), hashlib.sha256(payload).hexdigest())
            check_pair(phone, *digests)
            output = rehearse.run_test(phone, command(token, english), clip.stats["duration_ms"] / 1000 + 240)
            return scores(output, clip)
        finally:
            try:
                phone.private(f"rm -f {audio} {reference}")
            except (OSError, RuntimeError, subprocess.SubprocessError):
                raise rehearse.Refused(f"USB cleanup unconfirmed. Benchmark UUID {token}.") from None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--directory", type=Path, required=True)
    parser.add_argument("--references", type=Path, required=True)
    parser.add_argument("--fixture", type=int, action="append", help="Repeat to select multiple referenced clips")
    parser.add_argument("--english", action="store_true", help="Force English recognition instead of Auto")
    args = parser.parse_args()
    try:
        jobs = selected(args.directory, args.references, args.fixture)
        digests = tuple(deploy.speech_models.digest(p) for p in (deploy.APK, rehearse.TEST_APK))
        rehearse.verify_apk(rehearse.TEST_APK)
        phone = deploy.Phone()
        phone.check()
        rehearse.idle(phone)
        rehearse.verify_target(phone, digests[0])
        phone.private("test -d .")
        if "Success" not in phone.adb("install", "-r", "-t", str(rehearse.TEST_APK)).splitlines():
            raise rehearse.Refused("Android test APK installation failed.")
        phone.private("umask 077; mkdir -p no_backup/rehearsal")
        failed = False
        for i, clip, payload in jobs:
            result = measure(phone, clip, payload, args.english, digests)
            print(json.dumps({"fixture": i, **result}), flush=True)
            failed |= result["ok"] == 0
        return int(failed)
    except rehearse.Refused as exc:
        print(str(exc), file=sys.stderr)
    except KeyboardInterrupt:
        return 130
    except (OSError, RuntimeError, ValueError, struct.error, subprocess.SubprocessError):
        print("Unable to run private benchmark. Check inputs, USB and matching test APK.", file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(main())
