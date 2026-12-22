"""Hard links made in the Ubuntu guest keep every file and leave project files in the project."""
import os
from pathlib import Path
import platform
import subprocess
import tempfile
import unittest

import host_proot

SUBSTRATE = host_proot.ROOT / "app/src/main/java/com/baystudio/droide/core/LocalExecutionSubstrate.kt"

SAME_NAMES = """
import os
count = 1100
for i in range(count):
    os.makedirs(f"{i}/copy")
    open(f"{i}/index.js", "w").write(str(i))
for i in range(count):
    os.link(f"{i}/index.js", f"{i}/copy/index.js")
print(all(open(f"{i}/{name}").read() == str(i) for i in range(count) for name in ("index.js", "copy/index.js")))
"""

LINKS = """
import os
def write(name, text):
    open(name, "w").write(text)
write("a", "a"); os.link("a", "b")
print("count", os.stat("a").st_nlink, os.stat("a").st_ino == os.stat("b").st_ino)
os.rename("a", "b")
print("same file", sorted(n for n in os.listdir() if n in "ab"))
try: os.rename("missing", "b")
except FileNotFoundError: pass
os.unlink("a"); print("last name", open("b").read())
os.symlink("b", "s"); os.link("s", "t", follow_symlinks=False)
print("symbolic link", os.readlink("s"), os.readlink("t"))
# How glibc publishes a named semaphore: the descriptor must keep naming the published file.
f = os.open("tmp", os.O_CREAT | os.O_RDWR); os.link("tmp", "sem"); os.unlink("tmp"); os.write(f, b"shared")
print("published", open("sem").read())
"""

PACKAGE_CACHE = """
import os
open("cached", "w").write("text"); os.link("cached", "store")
os.link("cached", "../project/installed")
print(open("../project/installed").read(), open("cached").read(), open("store").read(), os.stat("cached").st_nlink)
"""

PROJECT = """
import os, subprocess
def write(name, text):
    open(name, "w").write(text)
def git(*command, cwd="repo"):
    return subprocess.run(("git",) + command, cwd=cwd, check=True, capture_output=True, text=True).stdout
write("a", "one"); os.chmod("a", 0o555); inode = os.stat("a").st_ino; os.link("a", "b")
print("copy", open("b").read(), oct(os.stat("a").st_mode & 0o777), oct(os.stat("b").st_mode & 0o777), os.stat("b").st_ino == inode)
try: os.link("a", "b")
except FileExistsError: print("kept")
log = open("log", "w"); os.link("log", "backup"); log.write("later"); log.close()
print("written file", open("log").read())
os.mkdir("repo"); git("init", "-q"); write("repo/file", "text"); git("add", "."); git("commit", "-qm", "first")
git("clone", "-q", "repo", "local", cwd="."); git("clone", "-q", "file://" + os.getcwd() + "/repo", "remote", cwd=".")
for name in ("repo", "local", "remote"):
    git("fsck", "--strict", cwd=name); print(name, open(name + "/file").read())
"""


@unittest.skipUnless(platform.system() == "Linux" and platform.machine() == "x86_64", "Needs an x86_64 Linux host")
class ProotHardLinksTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary = tempfile.TemporaryDirectory(prefix="droide-hard-links-")
        cls.addClassCleanup(cls.temporary.cleanup)
        cls.proot = host_proot.build(Path(cls.temporary.name))

    def guest(self, script):
        """Run a script and return its output with the project's links and moved files that the app then finds."""
        with tempfile.TemporaryDirectory(prefix="droide-hard-links-") as temporary:
            work = Path(temporary).resolve()
            for name in ("project", "other", "store", "tmp"):
                (work / name).mkdir()
            environment = {k: v for k, v in os.environ.items() if not k.startswith(("GIT_", "PROOT_"))}
            environment |= {"PROOT_TMP_DIR": str(work / "tmp"), "PROOT_NO_SECCOMP": "1", "PROOT_L2S_DIR": str(work / "store"),
                            "PROOT_L2S_COPY_DIR": str(work / "project"), "GIT_CONFIG_GLOBAL": "/dev/null", "GIT_CONFIG_NOSYSTEM": "1",
                            "GIT_AUTHOR_NAME": "t", "GIT_AUTHOR_EMAIL": "t@example.invalid",
                            "GIT_COMMITTER_NAME": "t", "GIT_COMMITTER_EMAIL": "t@example.invalid"}
            directory = work / ("project" if script is PROJECT else "other")
            result = subprocess.run([self.proot, "-0", "--link2symlink", "--kill-on-exit", "-r", "/", "-w", directory,
                                     "/usr/bin/python3", "-I", "-c", script],
                                    env=environment, capture_output=True, text=True, timeout=120)
            self.assertEqual((0, ""), (result.returncode, result.stderr))
            links = [p for p in (work / "project").rglob("*") if p.is_symlink()]
            return result.stdout.splitlines(), links, list((work / "store").iterdir())

    def test_more_than_999_files_with_one_name_are_kept(self):
        self.assertEqual(["True"], self.guest(SAME_NAMES)[0])

    def test_hard_links_outside_the_project_name_one_file(self):
        self.assertEqual(["count 2 True", "same file ['a', 'b']", "last name a", "symbolic link b b", "published shared"],
                         self.guest(LINKS)[0])

    def test_project_files_stay_in_the_project(self):
        output, links, store = self.guest(PROJECT)
        self.assertEqual(["copy one 0o555 0o555 True", "kept", "written file later", "repo text", "local text", "remote text"], output)
        self.assertEqual(([], []), (links, store))

    def test_files_linked_in_a_package_cache_are_ordinary_files_in_the_project(self):
        output, links, _ = self.guest(PACKAGE_CACHE)
        self.assertEqual((["text text text 2"], []), (output, links))

    def test_droide_names_the_project_directory(self):
        source = SUBSTRATE.read_text()
        launch = source.split("val prefix = buildList {", 1)[1].split("return spec", 1)[0]
        self.assertRegex(launch, r'"-b", "\$workspace:\$workspace"')
        self.assertRegex(launch, r'"PROOT_L2S_COPY_DIR" to workspace\b')
        self.assertRegex(source, r"val workspace = workspaceRoot\.canonicalPath")


if __name__ == "__main__":
    unittest.main()
