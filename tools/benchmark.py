#!/usr/bin/env python3
"""Run a repeatable Minutes benchmark on one idle USB phone. See skills/minutes-benchmark."""
import argparse
from contextlib import redirect_stdout
from datetime import datetime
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


def suite(directory, references, paced_fixture, fixtures=None):
    """Use the reference ID and exact PCM + annotation payload, never a directory index."""
    if fixtures is not None and (not fixtures or any(type(i) is not int or i < 1 for i in fixtures)
                                 or len(set(fixtures)) != len(fixtures)):
        raise Refused("Use distinct positive fixture IDs.")
    if not references.with_suffix(".sha256.json").is_file():
        raise Refused("The fixed suite requires a companion .sha256.json PCM digest map.")
    jobs = measure.selected(directory, references, fixtures)
    if not jobs:
        raise Refused("The suite is empty.")
    ids = [i for i, _, _ in jobs]
    if len(set(ids)) != len(ids) or (fixtures is not None and sorted(fixtures) != sorted(ids)):
        raise Refused("Missing or duplicate reference fixture.")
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
    _, status = comparison.read_run(log, baseline=True)
    identity = comparison.identity(log, status)
    if identity is None:
        raise Refused("Historical results lack device identity. Collect a fresh control run.")
    if identity[0] != fingerprint or status["paced"].get("fixture") != paced_fixture:
        raise Refused("Baseline audio, annotations, scoring protocol or metrics changed.")
    if (status["checks"]["status"] != "passed"
            or paced_fixture is not None and (status["paced"].get("fixture") != paced_fixture
                or status["paced"]["status"] != "passed")):
        raise Refused("Baseline has missing or failed checks. Inspect it before a paired run.")
    return log, identity[1], identity[2:4]


def target(fingerprint, prior):
    # Resolve one USB target, then pin all installs and tests to it. Only a
    # suite-specific digest is stored locally. Never print the device serial.
    try:
        serial = deploy.Phone().adb("get-serialno").strip()
    except (OSError, subprocess.CalledProcessError) as exc:
        raise Refused("USB target unavailable. Connect one phone with a data cable, unlock it and "
                      "accept USB debugging. No app was installed.") from exc
    if not re.fullmatch("[a-zA-Z0-9][a-zA-Z0-9_-]{0,127}", serial) or serial.lower() in {"unknown", "null", "none"}:
        raise Refused("Unable to identify a single USB device.")
    signature = sha256((fingerprint + ":" + serial).encode()).hexdigest()
    if prior and prior[1] != signature:
        raise Refused("Connect the same phone used for the baseline.")
    return serial, signature


def verify_models(phone, assets):
    # Names and digests come from deploy.checked_assets, a fixed local allowlist.
    for name, digest in assets:
        result = phone.private(f'v=$(sha256sum no_backup/models/{name}) && '
                               f'test "${{v%% *}}" = "{digest}" && echo match')
        if result != "match":
            raise Refused("Installed model hashes differ. Deploy a matching model pack first.")


def local_build():
    return tuple(deploy.speech_models.digest(path) for path in (deploy.APK, rehearse.TEST_APK))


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


def run(args, *, install_packs=(), same_build=False):
    if args.profile in measure.EXPERIMENTAL and args.paced_fixture is not None:
        raise Refused("Experimental comparisons are unpaced. Omit --paced-fixture for both runs.")
    jobs, fingerprint = suite(args.directory, args.references, args.paced_fixture, args.fixture)
    ids = {i for i, _, _ in jobs}
    if len(set(args.hinglish)) != len(args.hinglish) or not set(args.hinglish) <= ids:
        raise Refused("Check the Hinglish reference IDs.")
    prior = baseline(args.against, fingerprint, args.paced_fixture) if args.against else None
    if install_packs:
        # Check the entire sweep on the Mac before any USB action. Never fetch a missing pack.
        try:
            deploy.checked_assets(**{name: True for name in install_packs})
        except (OSError, RuntimeError, ValueError):
            raise Refused("A pinned local model or runtime is missing or corrupt. "
                          "Check the staged packs before connecting the phone.") from None
    if args.verify_only:
        print(json.dumps(dict(fixtures=sorted(ids), audio_ms=sum(c.stats["duration_ms"] for _, c, _ in jobs),
                              matched_prior=int(prior is not None))))
        return 0
    path = folder(args.run)
    if path.exists():
        raise Refused("Run ID already exists. Keep earlier measurements and choose another ID.")
    serial, signature = target(fingerprint, prior)
    pack = args.profile in measure.EXTRA_PACKS
    if install_packs:
        deploy.main(["--serial", serial, *("--" + name for name in install_packs)])
    elif args.deploy:
        deploy.main(["--serial", serial] + (["--" + args.profile] if pack else []))
    assets = deploy.checked_assets(**({args.profile: True} if pack else {}))
    # prepare() installs the test APK. Refuse a changed local build before that
    # install, then check the actual prepared digests again to cover a rebuild race.
    if same_build and prior and local_build() != prior[2]:
        raise Refused("The app or test APK changed during the sweep. Collect a fresh baseline.")
    phone, digests = measure.prepare(deploy.Phone(serial))
    if same_build and prior and tuple(digests) != prior[2]:
        raise Refused("The app or test APK changed during the sweep. Collect a fresh baseline.")
    verify_models(phone, assets)
    path.mkdir(mode=0o700, parents=True)
    metric_log = path / "metrics.log"
    with metric_log.open("x", encoding="ascii") as log:
        passed = save_check(log, device_checks.check, phone)
        measure.check_pair(phone, *digests)
        passed &= save_check(log, rehearse.quality, phone, digests[0])
        phone.private("umask 077; mkdir -p no_backup/rehearsal")
        for i, clip, payload in jobs:
            metrics = measure.measure(phone, clip, payload, digests=digests,
                                      preset=args.profile, english=args.english)
            record(log, {"fixture": i, **metrics})
            passed &= metrics["ok"] == 1
        if args.paced_fixture is not None:
            clip = next(c for i, c, _ in jobs if i == args.paced_fixture)
            measure.check_pair(phone, *digests)
            metrics = rehearse.replay(phone, clip, True, digests[0],
                                      recall=args.profile == "recall", english=args.english)
            row = {"fixture": args.paced_fixture, **metrics}
            record(log, row)
            passed &= comparison.replay(row)["status"] == "passed"
        launched = measure.relaunch(phone, digests)
        passed &= launched
        record(log, dict(launched=int(launched), checks_ok=int(passed)))
    measured, summary = comparison.read_run(metric_log)
    if (summary["profile"]["preset"] != args.profile or summary["profile"]["english"] != args.english
            or summary["paced"].get("fixture") != args.paced_fixture):
        raise Refused("Phone profile or pacing differed. Rebuild both packages.")
    if set(measured) != ids or any(summary[name]["status"] == "missing"
                                  for name in ("known_answer", "app", "launch", "checks")):
        raise Refused("Incomplete run. Preserved partial counters for investigation.")
    manifest = dict(version=2, suite=fingerprint, device_sha256=signature, profile=args.profile, english=args.english,
                    paced_fixture=args.paced_fixture, apk_sha256=digests[0], test_sha256=digests[1],
                    assets=dict(assets), metrics_sha256=deploy.speech_models.digest(metric_log))
    with (path / "run.json").open("x", encoding="utf8") as out:
        json.dump(manifest, out, sort_keys=True, indent=2)
    if prior:
        report = comparison.compare(prior[0], metric_log, args.hinglish)
        if report["same_device_and_inputs"] is not True:
            raise Refused("Paired comparison identity unavailable.")
        if same_build and report["same_build"] is not True:
            raise Refused("The comparison does not use the same app and test build.")
        with (path / "comparison.json").open("x", encoding="ascii") as out:
            json.dump(report, out, sort_keys=True, indent=2)
        print(json.dumps(report["groups"]["all"]["delta"]))
    print("Finished. Review the counts and evidence before changing any default.")
    return 0 if passed and summary["checks"]["status"] == "passed" else 1


def parse_run(argv):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--directory", type=Path, required=True)
    parser.add_argument("--references", type=Path, default=ROOT / ".local/ami-check/reference.json")
    parser.add_argument("--profile", choices=measure.PRESETS, default="balanced",
                        help="Experimental presets are unpaced. Parakeet is an English-only control.")
    parser.add_argument("--english", action="store_true")
    parser.add_argument("--run", help="New run ID in .local/benchmarks")
    parser.add_argument("--against", help="Earlier run ID with identical inputs")
    parser.add_argument("--fixture", type=int, action="append",
                        help="Repeat to select specific pinned reference IDs. Default is all.")
    parser.add_argument("--hinglish", type=int, action="append", default=[], help="Repeat for each bilingual ID")
    parser.add_argument("--paced-fixture", type=int, help="Also run this five-minute reference ID at normal speed")
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--verify-only", action="store_true", help="Check fixture and baseline identity without USB")
    modes.add_argument("--deploy", action="store_true", help="Build, check and deploy first")
    args = parser.parse_args(argv)
    if not args.run and not args.verify_only:
        parser.error("--run is required for device tests")
    return args


def sweep(argv):
    """Run one unpaced baseline and compare each candidate on the same phone and build."""
    parser = argparse.ArgumentParser(prog="tools/speech-sweep.sh", description=sweep.__doc__, allow_abbrev=False)
    parser.add_argument("directory", type=Path, help="Directory of reference-matched WAVs")
    parser.add_argument("--full", action="store_true", help="Use all pinned clips. Default is 4, 9 and 10.")
    parser.add_argument("--trelis", action="store_true", help="Include the separately staged Trelis pack")
    parser.add_argument("--verify-only", action="store_true", help="Check WAVs, references and packs without USB")
    options = parser.parse_args(argv)
    packs = ["whisper", "turbo", "parakeet"]
    profiles = ["recall", "parakeet", "recall125", "turbo", "beam", "whisper"]
    if options.trelis:
        packs.append("trelis")
        profiles.append("trelis")
    common = ["--directory", str(options.directory), "--hinglish", "9", "--hinglish", "10"]
    if not options.full:
        common += ["--fixture", "4", "--fixture", "9", "--fixture", "10"]
    if options.verify_only:
        return run(parse_run([*common, "--verify-only"]), install_packs=packs)

    prefix = datetime.now().strftime("s25-%Y%m%d-%H%M%S")
    plans = []
    for profile in profiles:
        name = f"{prefix}-{profile}"
        if folder(name).exists():
            raise Refused("A sweep with this run ID already exists.")
        against = ["--against", prefix + "-recall"] if plans else []
        plans.append(parse_run([*common, "--profile", profile, "--run", name, *against]))
    with phone_lock.exclusive():
        for plan in plans:
            print(f"Starting {plan.run}", flush=True)
            status = run(plan, install_packs=packs if not plan.against else (), same_build=True)
            if status:
                return status
    return 0


def main(argv=None):
    if argv is None:
        argv = sys.argv[1:]
    try:
        if argv[:1] == ["sweep"]:
            return sweep(argv[1:])
        args = parse_run(argv)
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
