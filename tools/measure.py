#!/usr/bin/env python3
"""Score referenced WAVs on the installed debug app. Build :app:assembleDebugAndroidTest first.

Only numeric error counts, timings and a speaker matrix return over USB.
Timed deletion counts use other voices active at the reference word midpoint.
Untimed references have zero solo and overlap counters regardless of WER.
An adjacent .sha256.json pins original fixture IDs to PCM digests. Otherwise
indices are one-based, shortest first, exactly as in tools/rehearse.py.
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
DELETION_SPLIT = frozenset({"solo_ref_words", "solo_deletions", "overlap_ref_words", "overlap_deletions"})
SCORES = frozenset("""
    ok duration_ms asr_ms diarization_ms ref_words hyp_words substitutions deletions
    insertions ref_speakers hyp_speakers recall english
""".split()).union(MATRIX, DELETION_SPLIT)


def unique_keys(pairs):
    data = dict(pairs)
    if len(data) != len(pairs):
        raise rehearse.Refused("Duplicate reference index.")
    return data


def read_map(path):
    with os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as stream:
        info = os.fstat(stream.fileno())
        if not stat.S_ISREG(info.st_mode) or info.st_size > 8 * 1024 * 1024:
            raise rehearse.Refused("Expected a regular reference JSON file.")
        refs = json.load(stream, object_pairs_hook=unique_keys)
    if not isinstance(refs, dict) or any(not re.fullmatch(r"[1-9][0-9]*", k) for k in refs):
        raise rehearse.Refused("Expected numeric reference indices.")
    return refs


def selected(directory, references, requested):
    refs = read_map(references)
    clips = rehearse.fixtures(directory)
    try:
        hashes = read_map(references.with_suffix(".sha256.json"))
    except FileNotFoundError:
        hashes = None
        by_id = {i: clip for i, clip in enumerate(clips, 1) if str(i) in refs}
    else:
        if (hashes.keys() != refs.keys()
                or any(not isinstance(h, str) or not re.fullmatch(r"[0-9a-f]{64}", h) for h in hashes.values())
                or len(set(hashes.values())) != len(hashes)):
            raise rehearse.Refused("Expected one unique PCM digest per reference index.")
        by_id = {}
        for key, digest in hashes.items():
            matches = [clip for clip in clips if clip.digest.hex() == digest]
            if len(matches) != 1:
                raise rehearse.Refused("Referenced audio is missing, changed or duplicated.")
            by_id[int(key)] = matches[0]
    indices = set(requested or by_id)
    if not indices or not indices.issubset(by_id):
        raise rehearse.Refused("No matching reference for a requested fixture.")
    jobs = []
    for i in sorted(indices):
        clip, reference = by_id[i], refs[str(i)]
        if isinstance(reference, dict):
            if hashes is None:
                raise rehearse.Refused("Untimed references require a companion PCM digest file.")
            text = reference.get("text")
            if (reference.keys() != {"text"} or not isinstance(text, str) or not text.strip()
                    or len(text.encode("utf-16-le")) // 2 > 524_288):
                raise rehearse.Refused("Invalid untimed reference.")
            rows = ()
        elif isinstance(reference, list) and 1 <= len(reference) <= 12_000:
            rows = reference
        else:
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
        payload = json.dumps(reference, ensure_ascii=False, separators=(",", ":")).encode()
        if len(payload) > 2_000_000:
            raise rehearse.Refused("Selected reference is too large.")
        jobs.append((i, clip, payload))
    return jobs


def command(token, english, recall=False):
    extras = ["-e", "fixture", token, "-e", "hint", "en" if english else "auto"]
    if recall:
        extras.extend(["-e", "preset", "recall"])
    return rehearse.filtered_command(TEST, extras, "scores", SCORES)


def valid_deletion_split(row, timed):
    """Untimed speech has no acoustic breakdown. Missing counters are never interpreted as zero."""
    if not DELETION_SPLIT.issubset(row):
        return False
    if not timed:
        return all(row[key] == 0 for key in DELETION_SPLIT)
    return (0 <= row["solo_deletions"] <= row["solo_ref_words"]
            and 0 <= row["overlap_deletions"] <= row["overlap_ref_words"]
            and row["solo_ref_words"] + row["overlap_ref_words"] == row["ref_words"]
            and row["solo_deletions"] + row["overlap_deletions"] == row["deletions"]
            and (not row["overlap_ref_words"] or row["ref_speakers"] >= 2))


def scores(output, clip, timed=True, recall=False, english=False):
    row = rehearse.read_metrics(output, "scores", SCORES)
    if row["recall"] != int(recall) or row["english"] != int(english):
        raise rehearse.Refused("Handset used a different speech profile. Rebuild both packages.")
    if min(row.values()) < 0 or row["duration_ms"] != clip.stats["duration_ms"]:
        raise rehearse.Refused("Invalid benchmark counters or duration.")
    voices = sum(any(row[f"speaker_{r}{c}"] for c in range(6)) for r in range(4))
    if row["ok"] and (voices != row["ref_speakers"] or not row["ref_words"]
                      or not valid_deletion_split(row, timed)
                      or not row["asr_ms"] or not row["diarization_ms"]
                      or sum(row[key] for key in MATRIX) != (row["ref_words"] if timed else 0)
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


def measure(phone, clip, payload, english, digests, recall=False):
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
            output = rehearse.run_test(phone, command(token, english, recall), clip.stats["duration_ms"] / 1000 + 240)
            # The exact compact JSON uploaded above determines the expected mode.
            return scores(output, clip, timed=payload.startswith(b"["), recall=recall, english=english)
        finally:
            try:
                phone.private(f"rm -f {audio} {reference}")
            except (OSError, RuntimeError, subprocess.SubprocessError):
                raise rehearse.Refused(f"USB cleanup unconfirmed. Benchmark UUID {token}.") from None


def prepare():
    """Install only the instrumentation, after an idle check on the verified target."""
    digests = tuple(deploy.speech_models.digest(p) for p in (deploy.APK, rehearse.TEST_APK))
    rehearse.verify_apk(rehearse.TEST_APK)
    phone = deploy.Phone()
    phone.check()
    rehearse.idle(phone)
    rehearse.verify_target(phone, digests[0])
    phone.private("test -d .")
    if "Success" not in phone.adb("install", "-r", "-t", str(rehearse.TEST_APK)).splitlines():
        raise rehearse.Refused("Android test APK installation failed.")
    check_pair(phone, *digests)
    return phone, digests


def relaunch(phone, digests):
    check_pair(phone, *digests)
    launched = phone.adb("shell", "am", "start", "-W", "-n", "dev.vision.meet/.MainActivity")
    return "Status: ok" in launched


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--directory", type=Path, required=True)
    parser.add_argument("--references", type=Path, required=True)
    parser.add_argument("--fixture", type=int, action="append", help="Repeat to select multiple referenced clips")
    parser.add_argument("--english", action="store_true", help="Force English recognition instead of Auto")
    parser.add_argument("--check-app", action="store_true", help="Run isolated app tests before scoring")
    parser.add_argument("--recall", action="store_true", help="Test the opt-in Distant voices profile")
    parser.add_argument("--deploy", action="store_true", help="Build and deploy the matching app first")
    parser.add_argument("--quality", action="store_true", help="Run the known-answer synthetic notes check")
    args = parser.parse_args()
    try:
        jobs = selected(args.directory, args.references, args.fixture)
        if args.deploy:
            deploy.main([])
        phone, digests = prepare()
        failed = False
        if args.check_app:
            if __package__:
                from . import device_checks
            else:
                import device_checks
            failed = not device_checks.check(phone)
        if args.quality:
            check_pair(phone, *digests)
            failed |= not rehearse.quality(phone, digests[0])
        phone.private("umask 077; mkdir -p no_backup/rehearsal")
        for i, clip, payload in jobs:
            result = measure(phone, clip, payload, args.english, digests, args.recall)
            print(json.dumps({"fixture": i, **result}), flush=True)
            failed |= result["ok"] == 0
        if args.check_app or args.deploy:
            launched = relaunch(phone, digests)
            failed |= not launched
            print(json.dumps(dict(launched=int(launched), checks_ok=int(not failed))), flush=True)
        return int(failed)
    except rehearse.Refused as exc:
        print(str(exc), file=sys.stderr)
    except KeyboardInterrupt:
        return 130
    except (OSError, RuntimeError, ValueError, struct.error, subprocess.SubprocessError):
        print("Unable to run private benchmark. Check inputs, USB and matching test APK.", file=sys.stderr)
    return 1


if __name__ == "__main__":
    if __package__:
        from . import phone_lock
    else:
        import phone_lock
    sys.exit(phone_lock.cli(main))
