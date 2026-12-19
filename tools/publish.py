#!/usr/bin/env python3
"""Import the reviewed Minutes bundle without checking out, replacing or adding files."""

import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
BUNDLE = ROOT / ".local/minutes.bundle"
TIP = ROOT / ".local/minutes.tip"
MAIN = "refs/heads/main"
ORIGIN = "https://github.com/test-user98/vision-hack.git"
PRIVATE_SUFFIXES = set("""
    pcm wav wave raw mp3 m4a aac ogg oga flac opus aif aiff amr caf webm mp4 mov mkv
    onnx litertlm tflite gguf ggml safetensors model weights pt pth task cact pb bin
    pem jks keystore key p12 hprof db sqlite sqlite3 log apk aab aar jar bundle zip tar gz
""".split())


def check_history(commit):
    # Scan every distinct tree, including removed or renamed files and merge parents.
    # A clean final checkout does not imply the earlier commits are safe to publish.
    trees = git("rev-list", "--format=%T", "--no-commit-header", commit).decode().splitlines()
    for tree in set(trees):
        for entry in git("ls-tree", "-rz", "--name-only", tree).split(b"\0"):
            if not entry:
                continue
            parts = os.fsdecode(entry).casefold().split("/")
            if parts[0] == ".github" and len(parts) > 1:
                parts = parts[1:]
            if parts[-1] in (".gitignore", ".gitattributes", ".editorconfig"):
                parts = parts[:-1]
            if any(part.startswith(".") or part == "local.properties" for part in parts):
                raise ValueError("Private path in bundle history. Remove it from every commit.")
            if parts:
                suffixes = {part.split("-")[0] for part in parts[-1].split(".")[1:]}
                if PRIVATE_SUFFIXES & suffixes:
                    raise ValueError("Private or binary file in bundle history. Remove it from every commit.")


def git(*args, index=None):
    env = dict(os.environ, GIT_OPTIONAL_LOCKS="0", GIT_NO_REPLACE_OBJECTS="1")
    if index is not None:
        env["GIT_INDEX_FILE"] = str(index)
    return subprocess.check_output(
        ["git", "-c", "core.fileMode=true", *args], cwd=ROOT, env=env
    )


def require_origin():
    for flag in [[], ["--push"]]:
        urls = git("remote", "get-url", *flag, "--all", "origin").splitlines()
        if urls != [ORIGIN.encode()]:
            raise ValueError(f"Expected exactly one fetch and push destination, {ORIGIN}.")


def check_branch():
    if git("symbolic-ref", "-q", "HEAD").strip() != MAIN.encode():
        raise ValueError("Switch to main first. No other branch can be imported.")
    for name in ("MERGE_HEAD", "CHERRY_PICK_HEAD", "REVERT_HEAD", "rebase-apply",
                 "rebase-merge", "sequencer", "BISECT_START"):
        if (ROOT / ".git" / name).exists():
            raise ValueError("Finish the current Git operation before importing history.")


def check_index(old):
    entries = git("ls-files", "-v", "-z").split(b"\0")
    if any(entry and not entry.startswith(b"H ") for entry in entries):
        raise ValueError("Resolve conflicts or special index flags first.")
    staged = git("diff", "--cached", "--ita-visible-in-index", "--name-only", "-z", "--")
    if staged or (not old and any(entries)):
        raise ValueError("The index has staged changes. Preserve or resolve them first.")


def check_files(index):
    changed = git("diff", "--no-ext-diff", "--no-textconv", "--name-only", "-z", "--",
                  index=index)
    extra = git("ls-files", "--others", "--exclude-standard", "--exclude=/.local/", "-z",
                index=index)
    if changed or extra:
        name = os.fsdecode((changed or extra).split(b"\0")[0])
        raise ValueError(f"Working files differ from the bundle at {name!r}. "
                         "Preserve edits and regenerate the bundle before publishing.")


def import_history():
    if any(k in os.environ for k in ("GIT_DIR", "GIT_COMMON_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE")):
        raise ValueError("Run from a normal shell without Git directory or index overrides.")
    metadata = ROOT / ".git"
    if not metadata.is_dir() or metadata.is_symlink() or not BUNDLE.is_file() or not TIP.is_file():
        raise ValueError("Expected the checkout, .local/minutes.bundle and .local/minutes.tip.")
    check_branch()
    old = git("for-each-ref", "--format=%(objectname)", MAIN).strip().decode()
    check_index(old)
    new = TIP.read_text(encoding="ascii").strip()
    if not re.fullmatch(r"[0-9a-f]{40}(?:[0-9a-f]{24})?", new):
        raise ValueError("The reviewed tip must contain a single full commit ID.")
    expected = f"{new} {MAIN}".encode()
    if git("bundle", "list-heads", str(BUNDLE), MAIN).strip() != expected:
        raise ValueError("The bundle main branch does not match the reviewed tip.")
    git("bundle", "verify", "--quiet", str(BUNDLE))
    # Unbundle installs immutable objects only. No branch or worktree has moved.
    if git("bundle", "unbundle", str(BUNDLE), MAIN).strip() != expected:
        raise ValueError("Bundle changed during import. Recheck the reviewed tip.")
    check_history(new)
    if old and old != new:
        try:
            git("merge-base", "--is-ancestor", old, new)
        except subprocess.CalledProcessError as error:
            raise ValueError("Refusing a non-fast-forward update of main. Preserve local history.") from error

    with tempfile.TemporaryDirectory(dir=metadata) as scratch:
        candidate = Path(scratch) / "candidate-index"
        git("read-tree", new, index=candidate)
        check_files(candidate)
        if old == new:
            return new

        # Respect Git's exclusive index lock. Recheck under the lock, then perform
        # a compare-and-swap on main. A failed check never installs this index.
        lock = metadata / "index.lock"
        handle = lock.open("xb")
        try:
            with handle, candidate.open("rb") as source:
                shutil.copyfileobj(source, handle)
                handle.flush()
                os.fsync(handle.fileno())
            check_branch()
            check_index(old)
            check_files(candidate)
            git("update-ref", "-m", "Import verified Minutes history", MAIN, new, old)
            try:
                os.replace(lock, metadata / "index")
            except OSError:
                # Undo only our ref update if the index could not be installed.
                if old:
                    git("update-ref", MAIN, old, new)
                else:
                    git("update-ref", "-d", MAIN, new)
                raise
        except BaseException:
            lock.unlink(missing_ok=True)
            raise
    return new


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--local-only", action="store_true", help="Import without contacting GitHub")
    args = parser.parse_args()
    try:
        if not args.local_only:
            require_origin()
        new = import_history()
        print(f"Verified local main at {new}.", flush=True)
        if not args.local_only:
            require_origin()
            check_branch()
            if git("rev-parse", MAIN).decode().strip() != new:
                raise ValueError("The branch changed during import. Check it before publishing.")
            # Pin the source even if another process advances the local branch.
            git("-c", "remote.origin.mirror=false", "push", "--no-follow-tags",
                "--recurse-submodules=no", "origin", f"{new}:{MAIN}")
            git("branch", "--set-upstream-to=origin/main", "main")
    except (ValueError, OSError, subprocess.CalledProcessError) as error:
        print(f"Publication stopped. {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
