#!/usr/bin/env python3
"""Check two dated commitments on the installed model using only a fictional transcript."""
import argparse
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


def passed(row, brief=False):
    return (row.keys() == FIELDS and all(type(v) is int and v >= 0 for v in row.values())
            and row["ok"] == 1 and not row["errors"] and row["elapsed_ms"] > 0
            and row["tasks"] == 2 and row["checked"] == (1 if brief else 2)
            and (not brief or row["review"] >= 1) and row["prep"] == row["submission"] == 1
            and ((row["points"] > 0 and row["outcome_summary"] == 0)
                 or (row["points"] == 0 and row["outcome_summary"] == 1)))


VIDEO_FIELDS = set("""ok ambiguous summary_only facts valid_refs points topic_hits summary_hits
                   decision_hit dropped_hits tasks task_hit open time_hit review quantity_errors
                   summary_retries fallbacks errors elapsed_ms""".split())


def videos_passed(row, ambiguous=False, summary_only=False):
    if row.keys() != VIDEO_FIELDS or any(type(v) is not int or v < 0 for v in row.values()):
        return False
    expected = int(not summary_only)
    return (row["ok"] == 1 and row["errors"] == row["dropped_hits"] == row["quantity_errors"] == 0
            and row["ambiguous"] == int(ambiguous) and row["summary_only"] == int(summary_only)
            and row["elapsed_ms"] > 0 and row["facts"] == row["valid_refs"] == row["points"] + 2 * expected
            and 0 < row["summary_hits"] <= row["topic_hits"] == row["points"] <= 3
            and row["tasks"] == row["task_hit"] == row["open"] == row["time_hit"] == row["decision_hit"] == expected
            and row["review"] == int(ambiguous and not summary_only))


def check_videos(phone, digests):
    success = True
    for ambiguous, summary_only in [(False, False), (True, False), (False, True)]:
        measure.check_pair(phone, *digests)
        cmd = rehearse.filtered_command("dev.vision.meet.DemoVideosNotesTest",
                                        ["-e", "videos", "true", "-e", "ambiguous", str(ambiguous).lower(),
                                         "-e", "summaryOnly", str(summary_only).lower()], "videos", VIDEO_FIELDS)
        row = rehearse.read_metrics(rehearse.run_test(phone, cmd, 120), "videos", VIDEO_FIELDS)
        accepted = videos_passed(row, ambiguous, summary_only)
        print(json.dumps({"videos_passed": int(accepted), **row}), flush=True)
        success &= accepted
    return success


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--videos", action="store_true",
                        help="Also require a supported discussion summary, timed task and transcript-only recovery.")
    opts = parser.parse_args()
    try:
        phone = deploy.Phone()
        phone.check()
        digests = tuple(deploy.speech_models.digest(p) for p in (deploy.APK, rehearse.TEST_APK))
        measure.check_pair(phone, *digests)
        success = True
        for brief in (False, True):
            measure.check_pair(phone, *digests)
            cmd = rehearse.filtered_command("dev.vision.meet.TwoSpeakerNotesTest",
                                            ["-e", "obligations", "true", "-e", "brief", str(brief).lower()],
                                            "obligations", FIELDS)
            result = rehearse.read_metrics(rehearse.run_test(phone, cmd, 120), "obligations", FIELDS)
            print(json.dumps({"two_speakers": 1, "brief": int(brief), **result}), flush=True)
            success &= passed(result, brief)
        if opts.videos:
            success &= check_videos(phone, digests)
        launched = measure.relaunch(phone, digests)
        print(json.dumps({"recaps_ok": int(success), "launched": int(launched)}), flush=True)
        return int(not (launched and success))
    except rehearse.Refused as exc:
        print(str(exc), file=sys.stderr)
    except (OSError, RuntimeError, ValueError, subprocess.SubprocessError):
        print("Recap check did not complete. Check the matching build and USB connection.", file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(phone_lock.cli(main))
