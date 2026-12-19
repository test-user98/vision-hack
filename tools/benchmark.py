#!/usr/bin/env python3
"""Run a repeatable Minutes benchmark on one idle USB phone. See skills/minutes-benchmark."""
import argparse
from contextlib import redirect_stdout
from hashlib import sha256
import io
import json
from pathlib import Path
import re
import subprocess
import sys

if __package__:
    from . import compare_benchmarks as comparison
    from . import deploy, device_checks, measure, phone_lock, rehearse
else:
    import compare_benchmarks as comparison
    import deploy, device_checks, measure, phone_lock, rehearse

ROOT = deploy.ROOT
Refused = rehearse.Refused


def scoring_protocol():
    # Keep the comparison code and the reference, pacing and quality definitions fixed.
    tools = Path(__file__).resolve().parent
    tests = tools.parent / "app/src/androidTest/java/dev/vision/meet"
    sources = [tools / name for name in ("benchmark.py", "compare_benchmarks.py", "measure.py", "rehearse.py")]
    sources += [tests / name for name in ("ReferenceScore.kt", "ReferenceReplayTest.kt",
                                          "FixtureReplayTest.kt", "CaptionTiming.kt", "NotesQualityTest.kt")]
    return sha256(b"".join(sha256(path.read_bytes()).digest() for path in sources)).hexdigest()


def suite(directory, references, paced_fixture):
    """Use the reference ID and exact PCM + annotation payload, never a directory index."""
    if not references.with_suffix(".sha256.json").is_file():
        raise Refused("The fixed suite requires a companion .sha256.json PCM digest map.")
    jobs = measure.selected(directory, references, None)
    if not jobs:
        raise Refused("The suite is empty.")
    manifests = [(i, clip.digest.hex(), sha256(payload).hexdigest()) for i, clip, payload in jobs]
    payload = [scoring_protocol(), manifests]
    fingerprint = sha256(json.dumps(payload, separators=(",", ":")).encode()).hexdigest()
    if paced_fixture is not None and not any(
        i == paced_fixture and clip.stats["duration_ms"] == 300000 for i, clip, _ in jobs
    ):
        raise Refused("Expected a five-minute paced reference ID.")
    return jobs, fingerprint


def folder(label):
    if not re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,63}", label):
        raise Refused("Use a short lowercase run ID.")
    path = ROOT
    for component in (".local", "benchmarks", label):
        path /= component
        if path.is_symlink():
            raise Refused("Run directories must be local directories.")
    return path


def baseline(label, fingerprint, paced_fixture):
    path = folder(label)
    meta, log = path / "run.json", path / "metrics.log"
    if any(p.is_symlink() or not p.is_file() for p in (meta, log)):
        raise Refused("Baseline is missing or unfinished.")
    manifest = json.loads(meta.read_text(encoding="utf8"), object_pairs_hook=measure.unique_keys)
    if (not isinstance(manifest, dict) or manifest.get("version") != 1
            or manifest.get("suite") != fingerprint or manifest.get("paced_fixture") != paced_fixture
            or manifest.get("metrics_sha256") != deploy.speech_models.digest(log)):
        raise Refused("Baseline audio, annotations, scoring protocol or metrics changed.")
    _, status = comparison.read_run(log)
    if (status["checks"]["status"] != "passed"
            or paced_fixture is not None and (status["paced"].get("fixture") != paced_fixture
                or status["paced"]["status"] != "passed")):
        raise Refused("Baseline has missing or failed checks. Inspect it before a paired run.")
    return log


def verify_models(phone, assets):
    # Names and digests come from deploy.checked_assets, a fixed local allowlist.
    for name, digest in assets:
        result = phone.private(f'v=$(sha256sum no_backup/models/{name}) && '
                               f'test "${{v%% *}}" = "{digest}" && echo match')
        if result != "match":
            raise Refused("Installed model hashes differ. Deploy a matching model pack first.")


def save_check(log, check, *args):
    # The existing checkers already redact on the handset. Only retain their numeric rows.
    buffer = io.StringIO()
    with redirect_stdout(buffer):
        passed = check(*args)
    for line in buffer.getvalue().splitlines():
        row = json.loads(line, object_pairs_hook=measure.unique_keys)
        if not isinstance(row, dict) or not row or any(type(v) is not int for v in row.values()):
            raise Refused("Unexpected test counters.")
        record(log, row)
    return passed


def record(log, row):
    line = json.dumps(row, separators=(",", ":"))
    print(line, file=log, flush=True)
    print(line, flush=True)


def run(args):
    jobs, fingerprint = suite(args.directory, args.references, args.paced_fixture)
    ids = {i for i, _, _ in jobs}
    if len(set(args.hinglish)) != len(args.hinglish) or not set(args.hinglish) <= ids:
        raise Refused("Check the Hinglish reference IDs.")
    prior = baseline(args.against, fingerprint, args.paced_fixture) if args.against else None
    if args.verify_only:
        print(json.dumps(dict(fixtures=sorted(ids), audio_ms=sum(c.stats["duration_ms"] for _, c, _ in jobs),
                              matched_prior=int(prior is not None))))
        return 0
    path = folder(args.run)
    if path.exists():
        raise Refused("Run ID already exists. Keep earlier measurements and choose another ID.")
    if args.deploy:
        deploy.main([])
    assets = deploy.checked_assets()
    phone, digests = measure.prepare()
    verify_models(phone, assets)
    path.mkdir(mode=0o700, parents=True)
    metric_log = path / "metrics.log"
    flags = dict(recall=args.profile == "recall", english=args.english)
    with metric_log.open("x", encoding="ascii") as log:
        passed = save_check(log, device_checks.check, phone)
        measure.check_pair(phone, *digests)
        passed &= save_check(log, rehearse.quality, phone, digests[0])
        phone.private("umask 077; mkdir -p no_backup/rehearsal")
        for i, clip, payload in jobs:
            metrics = measure.measure(phone, clip, payload, digests=digests, **flags)
            record(log, {"fixture": i, **metrics})
            passed &= metrics["ok"] == 1
        if args.paced_fixture is not None:
            clip = next(c for i, c, _ in jobs if i == args.paced_fixture)
            measure.check_pair(phone, *digests)
            metrics = rehearse.replay(phone, clip, True, digests[0], **flags)
            row = {"fixture": args.paced_fixture, **metrics}
            record(log, row)
            passed &= comparison.replay(row)["status"] == "passed"
        launched = measure.relaunch(phone, digests)
        passed &= launched
        record(log, dict(launched=int(launched), checks_ok=int(passed)))
    measured, summary = comparison.read_run(metric_log)
    if set(measured) != ids or any(summary[name]["status"] == "missing"
                                  for name in ("known_answer", "app", "launch", "checks")):
        raise Refused("Incomplete run. Preserved partial counters for investigation.")
    manifest = dict(version=1, suite=fingerprint, profile=args.profile, english=args.english,
                    paced_fixture=args.paced_fixture, apk_sha256=digests[0], test_sha256=digests[1],
                    assets=dict(assets), metrics_sha256=deploy.speech_models.digest(metric_log))
    with (path / "run.json").open("x", encoding="utf8") as out:
        json.dump(manifest, out, sort_keys=True, indent=2)
    if prior:
        report = comparison.compare(prior, metric_log, args.hinglish)
        with (path / "comparison.json").open("x", encoding="ascii") as out:
            json.dump(report, out, sort_keys=True, indent=2)
        print(json.dumps(report["groups"]["all"]["delta"]))
    print("Finished. Review the counts and evidence before changing any default.")
    return 0 if passed and summary["checks"]["status"] == "passed" else 1


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--directory", type=Path, required=True)
    parser.add_argument("--references", type=Path, default=ROOT / ".local/ami-check/reference.json")
    parser.add_argument("--profile", choices=("balanced", "recall"), default="balanced")
    parser.add_argument("--english", action="store_true")
    parser.add_argument("--run", help="New run ID in .local/benchmarks")
    parser.add_argument("--against", help="Earlier run ID with identical inputs")
    parser.add_argument("--hinglish", type=int, action="append", default=[], help="Repeat for each bilingual ID")
    parser.add_argument("--paced-fixture", type=int, help="Also run this five-minute reference ID at normal speed")
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--verify-only", action="store_true", help="Check fixture and baseline identity without USB")
    modes.add_argument("--deploy", action="store_true", help="Build, check and deploy first")
    args = parser.parse_args(argv)
    if not args.run and not args.verify_only:
        parser.error("--run is required for device tests")
    try:
        if args.verify_only:
            return run(args)
        with phone_lock.exclusive():
            return run(args)
    except (Refused, comparison.Invalid, phone_lock.LockError) as failure:
        print(str(failure), file=sys.stderr)
    except (OSError, RuntimeError, ValueError, subprocess.SubprocessError):
        print("Benchmark incomplete. Check the build, storage, idle USB device and pinned inputs.", file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main())
