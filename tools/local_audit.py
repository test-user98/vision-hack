#!/usr/bin/env python3
"""Compare only the newest two meetings to a replay of saved text. Counts only, no writing."""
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

FIELDS = frozenset("""
    ok present finished turns speakers unknown overlaps formatted cues timed
    prior_partial prior_tasks prior_points prior_decisions prior_review prior_rejected prior_interrupted
    explicit_tasks new_tasks new_points new_decisions new_review new_supported_points
    new_open new_dated rejected invalid retries selection selected errors
""".split())


def command(slot):
    if type(slot) is not int or slot not in (1, 2):
        raise rehearse.Refused("Only the two newest entries can be checked.")
    return rehearse.filtered_command("dev.vision.meet.SavedMeetingAuditTest",
                                     ["-e", "readOnlyLatestTwo", "true", "-e", "slot", str(slot)], "audit", FIELDS)


def counts(raw):
    row = rehearse.read_metrics(raw, "audit", FIELDS)
    if (not all(0 <= n <= 100_000 for n in row.values())
            or any(row[k] > 1 for k in ("present", "finished", "prior_partial", "prior_interrupted", "errors"))
            or not row["ok"] <= row["finished"] <= row["present"]
            or any(row[k] > row["turns"] for k in ("unknown", "overlaps", "timed", "formatted", "cues", "speakers"))
            or row["new_supported_points"] > row["new_points"]
            or max(row["new_dated"], row["new_open"]) > row["new_tasks"]
            or (row["ok"] and (not row["turns"] or row["errors"]))):
        raise rehearse.Refused("Inconsistent audit counters.")
    return row


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--latest-two", action="store_true", required=True,
                        help="Opt in to read-only local inference on the latest two saved transcripts.")
    parser.parse_args()
    try:
        usb = deploy.Phone()
        usb.check()
        serial = usb.adb("get-serialno").strip()
        if not serial or serial == "unknown":
            raise rehearse.Refused("Cannot identify the USB phone.")
        phone = deploy.Phone(serial)
        phone.check()
        if not phone.adb("shell", "getprop", "ro.product.model").strip().startswith("SM-S93"):
            raise rehearse.Refused("The connected phone is outside the S25 family.")
        digests = tuple(deploy.speech_models.digest(p) for p in (deploy.APK, rehearse.TEST_APK))
        success = True
        for slot in (1, 2):
            measure.check_pair(phone, *digests)
            row = counts(rehearse.run_test(phone, command(slot), 300))
            print(json.dumps({"audit_slot": slot, **row}), flush=True)
            success &= bool(row["ok"])
        # Do not launch the app. Normal startup may recover unfinished sessions.
        return int(not success)
    except rehearse.Refused as exc:
        print(str(exc), file=sys.stderr)
    except (OSError, ValueError, RuntimeError, subprocess.SubprocessError):
        print("Audit unavailable. Check USB, idle state and matching packages.", file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(phone_lock.cli(main))
