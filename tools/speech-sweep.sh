#!/usr/bin/env bash
# Unpaced, paired speech checks. Use --verify-only to check local inputs without a phone.
set -euo pipefail
umask 077
exec python3 -B "$(dirname "$0")/benchmark.py" sweep "$@"
