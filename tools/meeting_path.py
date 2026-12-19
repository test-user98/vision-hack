#!/usr/bin/env python3
"""Rehearse an invented three-voice conversation from local Mac system voices through Minutes."""
import argparse
import json
import subprocess
import sys
import tempfile
import uuid
from pathlib import Path

if __package__:
    from . import deploy, measure, phone_lock, rehearse
else:
    import deploy
    import measure
    import phone_lock
    import rehearse

FIELDS = rehearse.METRICS | frozenset("""
    points path_ok quality_ok pace_ok audio_ok refs_ok reopen_ok seek_ok decisions_hit dropped_hits
    topic_hits report_hit videos_hit time_hit open_hit stale_hits slots_matched slots_total voices_matched
    late_join_hit turns_saved facts_saved tasks_saved turns_reopened facts_reopened tasks_reopened
""".split())
# Start seconds and speakers must agree with MeetingPathScore. C joins midway through.
SCRIPT = (
    (1, "Aman", "Good morning everyone. We reviewed the field trial this morning. Large video files noticeably slowed uploads on mobile networks."),
    (11, "Tara", "We tested the same clips on the same phones. Video compression significantly reduced upload times in the trial."),
    (22, "Aman", "The trial also covered users in smaller towns. Large files slowed video uploads over mobile networks."),
    (33, "Tara", "The field team ran another test on Monday. Video compression reduced the upload time on every phone."),
    (45, "Aman", "Haan, theek hai. Large video files slowed uploads for customers in busy places."),
    (55, "Tara", "The picture quality was fine. The upload speed improved considerably after video compression."),
    (70, "Aman", "Maybe we could offer a discount."),
    (82, "Tara", "No, drop the discount."),
    (94, "Karen", "Sorry I am late. The trains were running behind schedule. Did we make a decision about the field trial?"),
    (106, "Aman", "We agreed to use video compression for uploads."),
    (117, "Karen", "That makes sense. Thanks for explaining the results of the test. What about the report?"),
    (128, "Tara", "I will send the report tomorrow."),
    (143, "Karen", "Post two demo videos as well by six thirty P M."),
    (151, "Karen", "Actually, make that seven P M."),
    (165, "Tara", "Okay, thanks everyone for joining the call. See you at the next meeting."),
)
RATE_BYTES = 32_000
LENGTH = 180


def synthesise(voice, text):
    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder) / "line.aiff"
        # No microphone, remote service, user text or output to speakers.
        subprocess.run(["/usr/bin/say", "-v", voice, "-r", "158", "-o", str(path), text],
                       check=True, timeout=20, capture_output=True)
        return subprocess.check_output(
            ["ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error", "-i", str(path), "-f", "s16le",
             "-ac", "1", "-ar", "16000", "pipe:1"], timeout=20, stderr=subprocess.DEVNULL)


def render(speak=synthesise):
    audio = bytearray(RATE_BYTES * LENGTH)
    for i, (sec, voice, line) in enumerate(SCRIPT):
        pcm = speak(voice, line)
        end = SCRIPT[i + 1][0] if i + 1 < len(SCRIPT) else LENGTH
        if (len(pcm) % 2 or not RATE_BYTES // 2 <= len(pcm) <= (end - sec) * RATE_BYTES
                or not any(pcm)):
            raise rehearse.Refused(f"Check installed Mac speech voices and ffmpeg. Invalid audio in slot {i + 1}.")
        offset = sec * RATE_BYTES
        audio[offset:offset + len(pcm)] = pcm
    return bytes(audio)


def score(raw, paced):
    row = rehearse.read_metrics(raw, "metrics", FIELDS)
    if (row["duration_ms"] != LENGTH * 1000 or row["paced"] != int(paced)
            or row["recall"] != 1 or row["english"] != 0
            or any(not -1 <= value <= 100_000_000 for value in row.values())):
        raise rehearse.Refused("Unexpected audio test settings.")
    if row["ok"] and not (
            row["failures"] == row["missing_evidence"] == row["dropped_hits"] == row["stale_hits"] == 0
            and all(row[name] == 1 for name in ("path_ok", "quality_ok", "audio_ok", "refs_ok", "reopen_ok",
                                                "seek_ok", "decisions_hit", "late_join_hit", "report_hit",
                                                "videos_hit", "time_hit", "open_hit"))
            and row["slots_total"] == row["slots_matched"] == len(SCRIPT)
            and row["voices_matched"] == row["speakers"] == 3
            and row["tasks_saved"] == row["tasks_reopened"] == row["tasks"] == 2
            and row["turns_saved"] == row["turns_reopened"] > 0
            and row["facts_saved"] == row["facts_reopened"] == row["facts"]
            and row["topic_hits"] == row["points"] > 0 and row["decisions"] == 1
            and (not paced or row["pace_ok"] == 1 and 0 <= row["after_stop_ms"] < 58_000
                 and 0 <= row["partial_lag_p95_ms"] <= 3000)):
        raise rehearse.Refused("Inconsistent meeting path result.")
    return row


def replay(phone, digests, pcm, paced):
    import hashlib
    token = str(uuid.uuid4())
    stem = "no_backup/rehearsal/" + token
    paths = [stem + suffix for suffix in (".pcm", ".paced.pcm", ".path.db",
                                          ".path.db-wal", ".path.db-shm", ".path.db-journal")]
    measure.check_pair(phone, *digests)
    safe = "test ! -L no_backup/rehearsal"
    phone.private("umask 077; " + safe + " && mkdir -p no_backup/rehearsal")
    phone.private(" && ".join("test ! -e " + path + " && test ! -L " + path for path in paths))
    try:
        with tempfile.TemporaryFile() as stream:
            stream.write(pcm)
            stream.seek(0)
            measure.upload(phone, paths[0], stream, len(pcm), hashlib.sha256(pcm).hexdigest())
        measure.check_pair(phone, *digests)
        cmd = rehearse.filtered_command("dev.vision.meet.MeetingPathTest",
                                        ["-e", "meetingPath", "true", "-e", "fixture", token,
                                         "-e", "paced", str(paced).lower(), "-e", "preset", "recall",
                                         "-e", "hint", "auto"], "metrics", FIELDS)
        raw = rehearse.run_test(phone, cmd, LENGTH + 240)
        return score(raw, paced)
    finally:
        try:
            phone.private(safe + " && rm -f " + " ".join(paths))
        except (OSError, RuntimeError, subprocess.SubprocessError):
            raise rehearse.Refused(f"Rehearsal cleanup unconfirmed for {token}.") from None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--accelerated", action="store_true", help="Skip real-time pacing. No live latency result.")
    parser.add_argument("--verify-only", action="store_true", help="Verify generated speech without USB.")
    args = parser.parse_args()
    try:
        pcm = render()
        print(json.dumps({"synthetic_seconds": LENGTH, "speech_slots": len(SCRIPT), "voices": 3}), flush=True)
        if args.verify_only:
            return 0
        usb = deploy.Phone()
        usb.check()
        serial = usb.adb("get-serialno").strip()
        if not serial or serial == "unknown":
            raise rehearse.Refused("Cannot identify the USB device.")
        phone = deploy.Phone(serial)
        phone.check()
        digests = tuple(deploy.speech_models.digest(p) for p in (deploy.APK, rehearse.TEST_APK))
        row = replay(phone, digests, pcm, not args.accelerated)
        print(json.dumps({"meeting_path": 1, **row}), flush=True)
        return int(not row["ok"])
    except rehearse.Refused as exc:
        print(str(exc), file=sys.stderr)
    except (OSError, ValueError, RuntimeError, subprocess.SubprocessError):
        print("Could not run the meeting path. Check Mac voices, ffmpeg, USB and matching APKs.", file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(phone_lock.cli(main, offline="--verify-only" in sys.argv[1:]))
