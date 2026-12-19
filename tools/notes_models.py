#!/usr/bin/env python3
"""Stage the pinned Apache-2.0 Qwen notes pack on the development machine."""

import argparse
import hashlib
import os
from pathlib import Path
import subprocess
import sys


MODEL = "Qwen3.5-0.8B_mixed48_h1024.litertlm"
REVISION = "544ffe2ccf654a5e28f60d21f33db5c81899e961"
URL = f"https://huggingface.co/litert-community/Qwen3.5-0.8B/resolve/{REVISION}/{MODEL}"
# Upstream LFS pointer at /raw/<revision>/<filename>, not the Xet object hash.
SIZE = 486_539_264
SHA256 = "61c65dbcaa86461184df1b60a82941c5d3e65fb535411d1b2192ccf222e98b35"


def verified(path: Path) -> bool:
    if not path.is_file() or path.stat().st_size != SIZE:
        return False
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest() == SHA256


def stage(root: Path, verify_only: bool = False) -> Path:
    dest = root / "notes" / MODEL
    if verified(dest):
        return dest
    if verify_only:
        raise ValueError(f"Missing or corrupt notes model at {dest}")
    dest.parent.mkdir(parents=True, exist_ok=True)
    partial = dest.with_suffix(".part")
    if partial.exists() and partial.stat().st_size >= SIZE:
        partial.unlink()
    subprocess.run(
        [
            "curl", "--fail", "--location", "--show-error", "--retry", "3",
            "--connect-timeout", "20", "--proto", "=https", "--proto-redir", "=https",
            "--continue-at", "-", "--output", os.fspath(partial), URL,
        ],
        check=True,
    )
    if not verified(partial):
        partial.unlink(missing_ok=True)
        raise ValueError("Notes model failed size or SHA-256 verification")
    partial.replace(dest)
    return dest


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", required=True, type=Path, help="Root directory for all model packs")
    parser.add_argument("--verify-only", action="store_true", help="Check local files without network access")
    args = parser.parse_args()
    try:
        print("Verified", stage(args.output, args.verify_only))
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        print(error, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
