#!/usr/bin/env bash
# Local USB deployment and rehearsal. No publication or recording output.
set -euo pipefail
exec python3 "$(dirname "$0")/phone_check.py" "$@"
