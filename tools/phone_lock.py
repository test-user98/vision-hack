"""One device job at a time per checkout. Direct callers lock the whole workflow."""

from contextlib import contextmanager
import fcntl
import os
from pathlib import Path
import stat
import sys


ROOT = Path(__file__).resolve().parents[1]


class LockError(RuntimeError):
    pass


@contextmanager
def exclusive():
    """Hold a nonblocking lock until this block exits or the process dies."""
    folder = ROOT / ".local"
    try:
        folder.mkdir(mode=0o700, exist_ok=True)
        parent = os.open(folder, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        try:
            flags = os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW | os.O_NONBLOCK
            fd = os.open("phone.lock", flags, 0o600, dir_fd=parent)
        finally:
            os.close(parent)
    except OSError:
        raise LockError("Cannot open the local phone lock safely.") from None
    try:
        if not stat.S_ISREG(os.fstat(fd).st_mode):
            raise LockError("Expected a regular local phone lock.")
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise LockError("Stopped because another phone job is running. Retry when it finishes.") from None
        except OSError:
            raise LockError("Cannot acquire the local phone lock.") from None
        yield
    finally:
        # Keep the inode stable. Unlinking it can admit a concurrent holder.
        os.close(fd)


def cli(main, *, offline=False):
    """Wrap standalone invocations. Multi-stage Python jobs use exclusive() once."""
    if offline or {"-h", "--help"}.intersection(sys.argv[1:]):
        return main()
    try:
        with exclusive():
            return main()
    except LockError as exc:
        print(str(exc), file=sys.stderr)
        return 1
