"""Build the shipped PRoot source for the host and use System V IPC the way Droide starts it."""
import importlib.util
import os
from pathlib import Path
import platform
import re
import shutil
import signal
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
ENGINE = ROOT / "third_party/native-engines"
SUBSTRATE = ROOT / "app/src/main/java/com/baystudio/droide/core/LocalExecutionSubstrate.kt"
LINKER = Path("/lib64/ld-linux-x86-64.so.2")
# Host headers no longer ship this one.
ASHMEM_HEADER = """#pragma once
#include <sys/ioctl.h>
#define ASHMEM_NAME_LEN 256
#define ASHMEM_SET_NAME _IOW(0x77, 1, char[ASHMEM_NAME_LEN])
#define ASHMEM_SET_SIZE _IOW(0x77, 3, size_t)
#define ASHMEM_GET_SIZE _IO(0x77, 4)
"""


def run(*command, cwd=None, stdin=None, env=None):
    result = subprocess.run(list(map(str, command)), cwd=cwd, input=stdin, env=env, capture_output=True, timeout=180)
    if result.returncode:
        raise AssertionError((result.stdout + result.stderr).decode(errors="replace"))


def build_host_proot(work):
    spec = importlib.util.spec_from_file_location("droide_proot", ENGINE / "proot/build_droide_proot.py")
    recipe = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(recipe)
    proot, talloc = work / "proot", work / "talloc"
    shutil.copytree(ENGINE / "source-build/proot", proot)
    shutil.copytree(ENGINE / "source-build/talloc", talloc)
    for patch in [ENGINE / "proot" / recipe.PATCH, *sorted((ENGINE / "source-build/patches").glob("*.patch"))]:
        run("patch", "-p1", "--fuzz=0", "--batch", cwd=proot, stdin=patch.read_bytes())
    (talloc / "replace.h").write_text(recipe.SHIM)
    run("gcc", "-c", "talloc.c", "-o", "talloc.o", "-I.", "-fPIC", "-O2", "-std=gnu99", "-DHAVE_STDARG_H=1",
        "-DHAVE_VA_COPY=1", "-DHAVE_UNISTD_H=1", "-DHAVE_INTPTR_T=1", "-include", "limits.h", cwd=talloc)
    run("ar", "rcs", "libtalloc.a", "talloc.o", cwd=talloc)
    (talloc / "linux").mkdir()
    (talloc / "linux/ashmem.h").write_text(ASHMEM_HEADER)
    # Compile the allocation path that phones use.
    shared_memory = proot / "src/extension/sysvipc/sysvipc_shm.c"
    shared_memory.write_text("#define __ANDROID__ 1\n" + shared_memory.read_text())
    # Host linkers may lack --rosegment; 32-bit guests are not part of this check.
    makefile = proot / "src/GNUmakefile"
    makefile.write_text(makefile.read_text().replace("--rosegment,", ""))
    shutil.copyfile("/bin/true", proot / "src/loader/loader-m32")
    run("make", "-j2", "-o", "loader/loader-m32", "GIT=false",
        "CPPFLAGS=-D_FILE_OFFSET_BITS=64 -D_GNU_SOURCE -I. -DARG_MAX=131072 -I" + str(talloc),
        "LDFLAGS=-L" + str(talloc) + " -ltalloc -Wl,-z,noexecstack", "proot", cwd=proot / "src")
    return proot / "src/proot"


@unittest.skipUnless(platform.system() == "Linux" and platform.machine() == "x86_64" and LINKER.exists(),
                     "Needs an x86_64 Linux host")
class ProotSysvIpcTest(unittest.TestCase):
    def test_processes_share_ipc_when_the_kernel_has_none_and_a_linker_starts_proot(self):
        prefix = SUBSTRATE.read_text().split("val prefix = buildList {", 1)[1].split("rootfs.absolutePath", 1)[0]
        options = re.findall(r'"(-[^"]+)"', prefix)
        self.assertEqual("-r", options[-1])
        with tempfile.TemporaryDirectory(prefix="droide-sysvipc-") as temporary:
            work = Path(temporary)
            probe, sockets = work / "probe", work / "runtime-tmp"
            sockets.mkdir()
            run("gcc", "-O2", "-Wall", "-Wextra", "-Werror", ROOT / "tools/proot-regressions/sysvipc-probe.c", "-o", probe)
            blocked = subprocess.run([probe, "filter", probe], capture_output=True, timeout=30)
            self.assertEqual(-signal.SIGSYS, blocked.returncode)
            environment = dict(os.environ, PROOT_TMP_DIR=str(sockets), PROOT_NO_SECCOMP="1", PROOT_L2S_DIR=str(sockets))
            result = subprocess.run([probe, "filter", LINKER, build_host_proot(work), *options, "/", probe],
                                    env=environment, capture_output=True, text=True, timeout=60)
            self.assertEqual((0, "shared queued 0\n", ""), (result.returncode, result.stdout, result.stderr))


if __name__ == "__main__":
    unittest.main()
