"""Check the installed Minutes app, or deploy and rehearse two selected WAVs."""

import argparse
import json
from pathlib import Path
import struct
import subprocess
import sys

if __package__:
    from . import deploy, device_checks, measure, phone_lock, rehearse
else:
    import deploy
    import device_checks
    import measure
    import phone_lock
    import rehearse


def select(directory):
    # Duration ties are common. Never silently change clips when the WAV set grows.
    clips = rehearse.fixtures(directory)

    def find(duration, prefix):
        candidates = [(i, clip) for i, clip in enumerate(clips, 1)
                      if clip.stats["pcm_bytes"] == duration * 32_000
                      and clip.path.name.lower().startswith(prefix)]
        if len(candidates) != 1:
            raise rehearse.Refused("Expected one hinglish_ 120 s clip and one english_05m00s_ 300 s clip. "
                                   "For other inputs use tools/rehearse.py with explicit fixture numbers.")
        return candidates[0]

    return find(120, "hinglish_"), find(300, "english_05m00s_")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("directory", nargs="?", type=Path, help="Directory of test WAVs")
    group.add_argument("--checks-only", action="store_true",
                       help="Build and install only the test APK. Skip all recordings and models.")
    args = parser.parse_args()
    try:
        if args.checks_only:
            jobs = ()
            subprocess.run(["./gradlew", ":app:assembleDebugAndroidTest"], cwd=deploy.ROOT, check=True)
        else:
            jobs = select(args.directory)
            deploy.main([])
        phone, digests = measure.prepare()
        print("Checking caption timing, storage, scoring and UI. Keep the screen unlocked.", flush=True)
        failed = not device_checks.check(phone)
        if jobs:
            print("Checking synthetic notes", flush=True)
            measure.check_pair(phone, *digests)
            failed |= not rehearse.quality(phone, digests[0])
            phone.private("umask 077; mkdir -p no_backup/rehearsal")
            for (i, clip), paced in zip(jobs, (False, True)):
                print("Checking five-minute replay at recording speed" if paced else
                      "Checking two-minute Hinglish replay", flush=True)
                measure.check_pair(phone, *digests)
                result = rehearse.replay(phone, clip, paced, digests[0])
                print(json.dumps(dict(fixture=i, **result)), flush=True)
                failed |= result["ok"] == 0 or result["failures"] > 0 or result["points"] == 0
        launched = measure.relaunch(phone, digests)
        print(json.dumps(dict(launched=int(launched), checks_ok=int(not failed))), flush=True)
        return int(failed or not launched)
    except rehearse.Refused as exc:
        print(str(exc), file=sys.stderr)
    except KeyboardInterrupt:
        return 130
    except (OSError, RuntimeError, ValueError, struct.error, subprocess.SubprocessError):
        print("Device checks interrupted. Verify the build, USB and idle state.", file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(phone_lock.cli(main))
