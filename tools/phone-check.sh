#!/usr/bin/env bash
# Local USB deployment and rehearsal. No publication or recording output.
set -euo pipefail
if [[ $# != 1 || ! -d "$1" ]]; then
    echo 'Usage: tools/phone-check.sh <directory-of-test-wavs>' >&2
    exit 2
fi
dir=$1
[[ $dir == /* ]] || dir="$PWD/$dir"
cd -- "$(dirname -- "$0")/.."
python3 tools/deploy.py

failed=0
replay() {
    local out status=0
    out=$(python3 tools/rehearse.py "$@" --directory "$dir") || status=$?
    printf '%s\n' "$out"
    if (( status )); then
        # Continue on completed runs with poor metrics. Stop on cancellation,
        # USB errors, timeouts, unconfirmed cleanup, or an active service.
        [[ $status == 1 && $out == *'"fixture": '* ]] || exit "$status"
        failed=1
    fi
}
echo 'Checking synthetic notes and short Hinglish replay'
replay --quality --fixture 3
echo 'Checking five-minute replay at recording speed'
replay --paced --fixture 4

echo 'Checking caption timing, storage and UI'
python3 - <<'PY'
import json
import sys
from tools import deploy, rehearse

phone = deploy.Phone()
passed = launched = 0
try:
    rehearse.verify_target(phone, deploy.speech_models.digest(deploy.APK))
    expected = deploy.speech_models.digest(rehearse.TEST_APK)
    check = f"""exec 2>/dev/null
base=$(pm path dev.vision.meet.test | sed -n 's/^package://p')
test -f "$base" || exit 1
actual=$(sha256sum "$base") || exit 1
test "${{actual%% *}}" = "{expected}" && echo match"""
    if phone.adb("shell", "-T", check) != "match":
        raise RuntimeError()
    rehearse.idle(phone)
    command = ("am instrument -w -r -e class dev.vision.meet.CaptionTimingTest,"
               "dev.vision.meet.storage.RoomStoreTest,dev.vision.meet.ui.MinutesAppTest "
               "dev.vision.meet.test/androidx.test.runner.AndroidJUnitRunner "
               "2>&1 | grep -E '^INSTRUMENTATION(_STATUS)?_CODE: -?[0-9]+$'")
    lines = rehearse.run_test(phone, command, 180).splitlines()
    starts = lines.count("INSTRUMENTATION_STATUS_CODE: 1")
    passed = lines.count("INSTRUMENTATION_STATUS_CODE: 0")
    # Require the complete current suite: 2 caption, 12 storage and 10 UI tests.
    success = (starts == passed and passed >= 24 and len(lines) == starts + passed + 1
               and lines[-1] == "INSTRUMENTATION_CODE: -1")
    rehearse.idle(phone)
    launched = int("Status: ok" in phone.adb("shell", "am", "start", "-W", "-n", "dev.vision.meet/.MainActivity"))
except Exception:
    sys.exit("Device checks interrupted. Verify USB, matching APKs and idle state.")
print(json.dumps(dict(synthetic_passed=passed, synthetic_started=starts, synthetic_ok=int(success), launched=launched)))
sys.exit(int(not (success and launched)))
PY
exit "$failed"
