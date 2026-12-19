#!/usr/bin/env python3
"""Fetch pinned Android speech assets on the development host only.

python3 tools/speech_models.py --aar-only
python3 tools/speech_models.py --models-only --output .models
python3 tools/speech_models.py --models-only --fast
python3 tools/speech_models.py --models-only --whisper --turbo --parakeet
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

# Optional evaluation packs. Never needed for microphone capture or live captions.
WHISPER_URL = (
    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-small/"
    "resolve/8f3c18b358db4d1f2fc1eae49d75cd20989e4309/"
)
WHISPER_MODELS = (
    ("small-encoder.int8.onnx", WHISPER_URL + "small-encoder.int8.onnx",
     "4cbe7b22fa9026b843b60a68640c747de05bafb1a11b57edc0e66c232d9f33a9"),
    ("small-decoder.int8.onnx", WHISPER_URL + "small-decoder.int8.onnx",
     "acad50b5c782696e91b55914cc5ab4f756f1532f76e22aa6fc615f39fb69a8ee"),
    ("small-tokens.txt", WHISPER_URL + "small-tokens.txt",
     "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126"),
)

# Large v3 Turbo with cross-attention outputs for token alignment. No external weights.
TURBO_URL = (
    "https://huggingface.co/cohearo/sherpa-onnx-whisper-large-v3-turbo-attention-int8/"
    "resolve/2113f27d685916e4963627c86699e3fb1e61470a/"
)
TURBO_MODELS = (
    ("turbo-encoder.int8.onnx", TURBO_URL + "turbo-encoder.int8.onnx",
     "1944cc0d1c50724b2437887519bae67e9bae48dcee794efbf604db8461c5e50e"),
    ("turbo-decoder.int8.onnx", TURBO_URL + "turbo-decoder.int8.onnx",
     "0f5e075e6d6a4ea709e62b3664ded0b65ed0ce0359b1d83c1eafa3834e73648a"),
    ("turbo-tokens.txt", TURBO_URL + "turbo-tokens.txt",
     "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126"),
)

# Community INT8 conversion of Trelis Whisper Hinglish. This encoder carries
# the fine-tune's special mixed-code prompt in its start sequence metadata.
TRELIS_URL = (
    "https://huggingface.co/deepankar17/whisper-hinglish-sherpa-onnx-int8/"
    "resolve/ead14f54ba2cad3f3d66e5aa3d0eb17293b3d76b/"
)
TRELIS_MODELS = (
    ("encoder.int8.onnx", TRELIS_URL + "encoder.int8.onnx",
     "efe2b26b667cb62b165eac420f029fe2b0c63a4801f7ae548d9401755e307408"),
    ("decoder.int8.onnx", TRELIS_URL + "decoder.int8.onnx",
     "b92bf6d132043d07ce147d44bebd75be0ec8f483eb665c2bfb0b52b58ef11a30"),
    ("tokens.txt", TRELIS_URL + "tokens.txt",
     "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126"),
)


# English control only. This model does not support Hindi.
PARAKEET_URL = (
    "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8/"
    "resolve/84b478d541cdbf0c296a7ab5f1e20a6f8f998114/"
)
PARAKEET_MODELS = (
    ("encoder.int8.onnx", PARAKEET_URL + "encoder.int8.onnx",
     "92a10bd9c23936ea0566c29f963bc57c2a5df4261b6a8921c39abea66557ca8b"),
    ("decoder.int8.onnx", PARAKEET_URL + "decoder.int8.onnx",
     "4d097bae3bac5c96018d5293ba39f1b657296102b142affda40378f38b020f41"),
    ("joiner.int8.onnx", PARAKEET_URL + "joiner.int8.onnx",
     "77a29f3e5ac7d37074e0af465391b80f314015d5b97f0f90c6c7767f1d56f428"),
    ("tokens.txt", PARAKEET_URL + "tokens.txt",
     "ec182b70dd42113aff6c5372c75cac58c952443eb22322f57bbd7f53977d497d"),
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
    parser.add_argument("--whisper", action="store_true", help="Also fetch multilingual Whisper Small INT8 (376 MB)")
    parser.add_argument("--turbo", action="store_true", help="Also fetch Whisper Large v3 Turbo INT8 (1.04 GB)")
    parser.add_argument("--parakeet", action="store_true", help="Also fetch Parakeet TDT v2 INT8 (662 MB, English only)")
    parser.add_argument("--trelis", action="store_true", help="Also fetch Trelis Whisper Hinglish INT8 (1.78 GB)")
    parser.add_argument("--fast", action="store_true",
                        help="Also install the optional 160 ms speech encoder (658 MB)")
    parser.add_argument("--verify-only", action="store_true", help="Never download or modify files")
    parser.add_argument("--output", type=Path, default=PROJECT / ".models",
                        help="Parent directory for the speech/ model folder")
    args = parser.parse_args()
    if args.aar_only and (args.fast or args.whisper or args.turbo or args.parakeet or args.trelis):
        parser.error("Optional profiles require models, omit --aar-only")
    assets = [] if args.models_only else [ANDROID]
    if not args.aar_only:
        assets.extend((args.output / "speech" / name, url, sha) for name, url, sha in MODELS)
        for enabled, folder, models in ((args.whisper, "whisper", WHISPER_MODELS),
                                        (args.turbo, "turbo", TURBO_MODELS),
                                        (args.parakeet, "parakeet", PARAKEET_MODELS),
                                        (args.trelis, "trelis", TRELIS_MODELS),
                                        (args.fast, "speech-fast", FAST_MODELS)):
            if enabled:
                assets.extend((args.output / folder / name, url, sha) for name, url, sha in models)
    try:
        with ThreadPoolExecutor(max_workers=3) as workers:
            jobs = [workers.submit(ensure, *asset, args.verify_only) for asset in assets]
            for job in jobs:
                job.result()
    except (ValueError, OSError, subprocess.CalledProcessError) as error:
        raise SystemExit(f"Speech setup failed: {error}") from None


if __name__ == "__main__":
    main()
