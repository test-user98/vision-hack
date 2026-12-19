#!/usr/bin/env python3
"""Fetch pinned Android speech assets on the development host only.

python3 tools/speech_models.py --aar-only
python3 tools/speech_models.py --models-only --output .models
python3 tools/speech_models.py --models-only --fast
python3 tools/speech_models.py --verify-only
"""

import argparse
import hashlib
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import subprocess
import tempfile


PROJECT = Path(__file__).resolve().parents[1]
VERSION = "2.0.4"
AAR = f"sherpa-onnx-{VERSION}.aar"
ASR = (
    "https://huggingface.co/csukuangfj2/"
    "sherpa-onnx-nemotron-3.5-asr-streaming-0.6b-560ms-int8-2026-06-11/"
    "resolve/ab43d895f5985b1bbab8b6eac8607fcdc05343f3/"
)
# SHA-256 of the actual files, never Xet hashes or Git LFS pointers.
ANDROID = (
    PROJECT / "app" / "libs" / AAR,
    f"https://github.com/k2-fsa/sherpa-onnx/releases/download/v{VERSION}/{AAR}",
    "1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc",
)
MODELS = (
    (
        "encoder.int8.onnx", ASR + "encoder.int8.onnx",
        "012e9321373af99021415e0b0eb3ec827b4be3153be6f30d9b448fe65e896e68",
    ),
    (
        "decoder.int8.onnx", ASR + "decoder.int8.onnx",
        "19f9c98fc6d0a2c33a65a43b36fdb2e914c26c0aa9764be3aebc502a1e982fb0",
    ),
    (
        "joiner.int8.onnx", ASR + "joiner.int8.onnx",
        "4101c7c679a0bc30483794b27a059e34e79232aa2068d78d51231a22c8b0d7ce",
    ),
    (
        "tokens.txt", ASR + "tokens.txt",
        "729cc103155bafa785f9cd45746cd41cabe97eab7182fc04d594129587958f8a",
    ),
    (
        "segmentation.int8.onnx",
        "https://huggingface.co/csukuangfj/sherpa-onnx-pyannote-segmentation-3-0/"
        "resolve/main/model.int8.onnx",
        "d582f4b4c6b48205de7e0643c57df0df5615a3c176189be3fc461e9d18827b5d",
    ),
    (
        "titanet.onnx",
        "https://huggingface.co/csukuangfj/speaker-embedding-models/"
        "resolve/main/nemo_en_titanet_small.onnx",
        "ad4a1802485d8b34c722d2a9d04249662f2ece5d28a7a039063ca22f515a789e",
    ),
)

# The 160 ms export shares the decoder, joiner and vocabulary byte-for-byte
# with the 560 ms export. Only the encoder requires additional space.
FAST_MODELS = (
    (
        "encoder.int8.onnx",
        "https://huggingface.co/csukuangfj2/"
        "sherpa-onnx-nemotron-3.5-asr-streaming-0.6b-160ms-int8-2026-06-11/"
        "resolve/b3a4dbde84fba1a13cb4270e6730b525ac6a2db6/encoder.int8.onnx",
        "e1b39e5e16bef578a54ed2fba5f031438e000cc36c3ea2ca49d55699d5baebd4",
    ),
)


def digest(path):
    sha = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            sha.update(chunk)
    return sha.hexdigest()


def ensure(path, url, expected, verify_only):
    if path.is_file() and digest(path) == expected:
        print(f"Verified {path.name}", flush=True)
        return
    if verify_only:
        raise ValueError(f"Missing or corrupt file: {path}")
    path.parent.mkdir(parents=True, exist_ok=True)
    print(f"Fetching {path.name}", flush=True)
    with tempfile.TemporaryDirectory(dir=path.parent) as staging:
        tmp = Path(staging) / path.name
        subprocess.run(
            ["curl", "-q", "-fsSL", "--proto", "=https", "--proto-redir", "=https",
             "--connect-timeout", "20", "--max-time", "1800", "--retry", "3",
             "--output", str(tmp), url],
            check=True,
        )
        actual = digest(tmp)
        if actual != expected:
            raise ValueError(f"Unexpected SHA-256 for {path.name}: {actual}")
        tmp.replace(path)
    print(f"Verified {path.name}", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--aar-only", action="store_true")
    mode.add_argument("--models-only", action="store_true")
    parser.add_argument("--fast", action="store_true",
                        help="Also install the optional 160 ms speech encoder (658 MB)")
    parser.add_argument("--verify-only", action="store_true", help="Never download or modify files")
    parser.add_argument("--output", type=Path, default=PROJECT / ".models",
                        help="Parent directory for the speech/ model folder")
    args = parser.parse_args()
    if args.aar_only and args.fast:
        parser.error("--fast requires models, omit --aar-only")
    assets = [] if args.models_only else [ANDROID]
    if not args.aar_only:
        assets.extend((args.output / "speech" / name, url, sha) for name, url, sha in MODELS)
        if args.fast:
            assets.extend((args.output / "speech-fast" / name, url, sha)
                          for name, url, sha in FAST_MODELS)
    try:
        with ThreadPoolExecutor(max_workers=3) as workers:
            jobs = [workers.submit(ensure, *asset, args.verify_only) for asset in assets]
            for job in jobs:
                job.result()
    except (ValueError, OSError, subprocess.CalledProcessError) as error:
        raise SystemExit(f"Speech setup failed: {error}") from None


if __name__ == "__main__":
    main()
