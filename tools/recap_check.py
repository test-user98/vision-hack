#!/usr/bin/env python3
"""Check two dated commitments on the installed model using only a fictional transcript."""
import json
import subprocess
import sys

if __package__:
    from . import deploy, measure, phone_lock, rehearse
else:
    import deploy
    import measure
    import phone_lock
    import rehearse


FIELDS = {"ok", "tasks", "prep", "submission", "checked", "points",
          "outcome_summary", "review", "errors", "elapsed_ms"}


def passed(row):
    return (row.keys() == FIELDS and all(type(v) is int and v >= 0 for v in row.values())
            and row["ok"] == 1 and not row["errors"] and row["elapsed_ms"] > 0
            and row["tasks"] == row["checked"] == 2 and row["prep"] == row["submission"] == 1
            and ((row["points"] > 0 and row["outcome_summary"] == 0)
                 or (row["points"] == 0 and row["outcome_summary"] == 1)))


def main():
    try:
        phone = deploy.Phone()
        phone.check()
        digests = tuple(deploy.speech_models.digest(p) for p in (deploy.APK, rehearse.TEST_APK))
        measure.check_pair(phone, *digests)
        cmd = rehearse.filtered_command("dev.vision.meet.TwoSpeakerNotesTest",
                                        ["-e", "obligations", "true"], "obligations", FIELDS)
        result = rehearse.read_metrics(rehearse.run_test(phone, cmd, 120), "obligations", FIELDS)
        launched = measure.relaunch(phone, digests)
        print(json.dumps({"two_speakers": 1, **result, "launched": int(launched)}), flush=True)
        return int(not (launched and passed(result)))
    except rehearse.Refused as exc:
        print(str(exc), file=sys.stderr)
    except (OSError, RuntimeError, ValueError, subprocess.SubprocessError):
        print("Recap check did not complete. Check the matching build and USB connection.", file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(phone_lock.cli(main))
