"""Build the shipped PRoot source, with its patches, for an x86_64 Linux host."""
import importlib.util
from pathlib import Path
import shutil
import subprocess

ROOT = Path(__file__).resolve().parents[2]
ENGINE = ROOT / "third_party/native-engines"
ASHMEM_HEADER = """#pragma once
#include <sys/ioctl.h>
#define ASHMEM_NAME_LEN 256
#define ASHMEM_SET_NAME _IOW(0x77, 1, char[ASHMEM_NAME_LEN])
#define ASHMEM_SET_SIZE _IOW(0x77, 3, size_t)
#define ASHMEM_GET_SIZE _IO(0x77, 4)
"""


def run(*command, cwd=None, stdin=None):
    result = subprocess.run(list(map(str, command)), cwd=cwd, input=stdin, capture_output=True, timeout=180)
    if result.returncode:
        raise AssertionError((result.stdout + result.stderr).decode(errors="replace"))


def build(work):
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
    # Host headers no longer ship this one.
    (talloc / "linux").mkdir()
    (talloc / "linux/ashmem.h").write_text(ASHMEM_HEADER)
    # Host linkers may lack --rosegment; 32-bit guests are not part of these checks.
    makefile = proot / "src/GNUmakefile"
    makefile.write_text(makefile.read_text().replace("--rosegment,", ""))
    shutil.copyfile("/bin/true", proot / "src/loader/loader-m32")
    run("make", "-j2", "-o", "loader/loader-m32", "GIT=false",
        "CPPFLAGS=-D_FILE_OFFSET_BITS=64 -D_GNU_SOURCE -I. -DARG_MAX=131072 -I" + str(talloc),
        "LDFLAGS=-L" + str(talloc) + " -ltalloc -Wl,-z,noexecstack", "proot", cwd=proot / "src")
    return proot / "src/proot"
