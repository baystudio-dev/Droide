#!/usr/bin/env python3
"""Check grant changes in the same Bash process under a host build of Droide's PRoot.

Requires Linux, bubblewrap with user namespaces, and a host PRoot binary built from
the Droide sources. The namespace supplies its own /storage with temporary test data.
"""
import argparse
from contextlib import contextmanager
import os
from pathlib import Path
import selectors
import shutil
import signal
import subprocess
import tempfile


PRIMARY = "/storage/emulated/10"
CARD = "/storage/CAFE-1234"
OTHER = "/storage/emulated/0"


def launch_command(work, proot, library_dir, portal):
    guest = work / "guest"
    outer = ["bwrap", "--unshare-user", "--unshare-pid", "--unshare-net", "--die-with-parent",
             "--clearenv", "--setenv", "PATH", "/usr/bin:/bin", "--setenv", "LANG", "C",
             "--tmpfs", "/tmp", "--proc", "/proc", "--dev", "/dev",
             "--bind", str(work), "/fixture", "--bind", str(work / "volumes"), "/storage",
             "--ro-bind", str(proot), "/tracer", "--chdir", "/"]
    guest_bindings = []
    for path in ("/usr", "/bin", "/lib", "/lib64"):
        source = Path(path)
        if not source.exists():
            continue
        target = guest / source.name
        if source.is_symlink():
            link = os.readlink(source)
            outer.extend(["--symlink", link, path])
            if not target.is_symlink():
                target.symlink_to(link)
        else:
            outer.extend(["--ro-bind", path, path])
            target.mkdir(exist_ok=True)
            guest_bindings.extend(["-b", path])
    if library_dir:
        outer.extend(["--ro-bind", str(library_dir), "/host-libs", "--setenv", "LD_LIBRARY_PATH", "/host-libs"])
    if portal:
        outer.extend(["--setenv", "PROOT_DROIDE_STORAGE_PORTAL", "/fixture/control"])
    return outer + ["/tracer", "-r", "/fixture/guest", "-b", "/dev", "-b", "/proc",
                    *guest_bindings, "-w", "/", "/usr/bin/env", "-i", "PATH=/usr/bin:/bin",
                    "LANG=C", "/bin/bash", "--norc", "--noprofile"]


@contextmanager
def shell(argv):
    with subprocess.Popen(argv, stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True,
                          bufsize=1, start_new_session=True) as proc:
        try:
            with selectors.DefaultSelector() as poll:
                poll.register(proc.stdout, selectors.EVENT_READ)

                def check(label, command):
                    proc.stdin.write(f"if {{ {command}; }}; then echo PASS; else echo FAIL; fi\n")
                    proc.stdin.flush()
                    if not poll.select(15):
                        raise RuntimeError(f"{label}: shell timed out")
                    response = proc.stdout.readline().strip()
                    if response != "PASS":
                        raise RuntimeError(f"{label}: shell replied {response!r}")
                    print(f"PASS {label}")

                yield check
            proc.stdin.close()
            if proc.wait(timeout=10):
                raise RuntimeError(f"PRoot exited with {proc.returncode}")
        finally:
            if proc.poll() is None:
                os.killpg(proc.pid, signal.SIGKILL)


def publish(work, text):
    target = work / "control/locations"
    if text is None:
        target.unlink(missing_ok=True)
    else:
        pending = work / "control/locations.next"
        pending.write_text(text, encoding="utf-8")
        os.replace(pending, target)


def exercise(work, proot, library_dir):
    (work / "control/index/self/primary").mkdir(parents=True)
    for directory in ("guest/root", "guest/tmp", "guest/mnt", "guest/dev", "guest/proc"):
        (work / directory).mkdir(parents=True)
    for volume in (PRIMARY, CARD, OTHER):
        folder = work / "volumes" / volume.removeprefix("/storage/") / "Download"
        folder.mkdir(parents=True)
        (folder / "marker").write_text(volume, encoding="utf-8")
    for volume in (PRIMARY, CARD):
        (work / "control/index" / volume.removeprefix("/storage/")).mkdir(parents=True)
    # An outdated volume descriptor can contain a symlink component after a remount.
    retired_downloads = work / "retired-media/mount/Download"
    retired_downloads.mkdir(parents=True)
    (retired_downloads / "stale").touch()
    (work / "volumes/retired").symlink_to("/fixture/retired-media")
    aliases = ("/sdcard", "/storage/self/primary", "/mnt/sdcard", PRIMARY)
    hidden = " && ".join(f"[[ ! -r {path}/Download/marker ]]" for path in (*aliases, CARD, OTHER))
    primary_reads = " && ".join(f'[[ "$(cat {path}/Download/marker)" = {PRIMARY} ]]' for path in aliases)
    with shell(launch_command(work, proot, library_dir, True)) as check:
        check("ungranted at launch", "initial_pid=$$; " + hidden)
        publish(work, f"P\t{PRIMARY}\nS\t{CARD}\n")
        check("live primary aliases", primary_reads)
        check("live secondary storage", f'[[ "$(cat {CARD}/Download/marker)" = {CARD} ]]')
        check("only authorized volumes", f"[[ ! -r {OTHER}/Download/marker && ! -e /fixture/control ]]")
        check("list granted volumes", "ls /storage | grep -Fxq CAFE-1234 && ls /storage/emulated | grep -Fxq 10")
        check("write through alias", "printf 'one two' > '/sdcard/Download/file with spaces'")
        if (work / "volumes/emulated/10/Download/file with spaces").read_text() != "one two":
            raise RuntimeError("write did not reach the primary test volume")
        check("subprocess inherits access", "/bin/bash -c 'test -r /sdcard/Download/marker'")
        check("working directory", f'cd /sdcard/Download && [[ "$(cat marker)" = {PRIMARY} ]] && '
              f'[[ "$(cat "$(pwd -P)/marker")" = {PRIMARY} ]]')
        publish(work, f"P\t{PRIMARY}\n")
        check("remove one volume", f"[[ -r /sdcard/Download/marker && ! -r {CARD}/Download/marker ]]")
        publish(work, None)
        check("revoke live", hidden)
        check("new file access after revocation from current directory", "[[ ! -r marker ]] && cd /")
        publish(work, f"P\t{CARD}\n")
        check("switch primary", f'[[ "$(cat /sdcard/Download/marker)" = {CARD} ]]')
        publish(work, f"P\t{PRIMARY}\nP\t{CARD}\n")
        check("reject inconsistent primary metadata", hidden)
        publish(work, "P\t/storage/retired/mount\n")
        check("reject noncanonical volume root", "[[ ! -e /sdcard/Download/stale ]]")
        publish(work, f"P\t{PRIMARY}\n")
        check("regrant without replacing shell", f"[[ $$ = $initial_pid ]] && {primary_reads}")
    with shell(launch_command(work, proot, library_dir, False)) as check:
        check("private launches have no portal", hidden)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--proot", type=Path, required=True)
    parser.add_argument("--library-dir", type=Path, help="Host library directory for a dynamically linked tracer")
    args = parser.parse_args()
    if not shutil.which("bwrap"):
        parser.error("bubblewrap is required to create isolated test volumes")
    with tempfile.TemporaryDirectory(prefix="droide-live-storage-") as temp:
        exercise(Path(temp), args.proot.resolve(strict=True),
                 args.library_dir.resolve(strict=True) if args.library_dir else None)


if __name__ == "__main__":
    main()
