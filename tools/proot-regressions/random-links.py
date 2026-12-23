"""Print the result of random file calls and the files they leave: random-links.py SEED DIRECTORY"""
import ctypes
import errno
import os
import random
import sys

libc = ctypes.CDLL(None, use_errno=True)
CWD, NOREPLACE, EXCHANGE, FOLLOW = -100, 1, 2, 0x400
choose = random.Random(int(sys.argv[1]))
os.makedirs(sys.argv[2] + "/sub")
os.chdir(sys.argv[2])
NAMES = ["a", "b", "c", "d", "sub/a", "sub/b"]
ODD = ["", "/", ".", "..", "sub", "a/", "a/x", "missing/x", "missing", "x" * 300, "./a", "sub/../b", "sub//b",
       os.getcwd() + "/a", "/proc/self/fd/9999"]


def path():
    return choose.choice(NAMES if choose.random() < .8 else ODD)


def look(name):
    try:
        with open(name) as stream:
            return "%d:%s" % (os.stat(name).st_nlink, stream.read())
    except OSError:
        return "-"


directory = os.open("sub", os.O_RDONLY)
for step in range(200):
    call = choose.choice(["write", "append", "link", "link", "linkat", "rename", "renameat2", "unlink", "temporary"])
    old, new, flags = path(), path(), 0
    if call in ("rename", "renameat2"):
        old, new = [name if name not in ("", "/", ".", "..", "sub") else "missing" for name in (old, new)]
    if call in ("write", "append"):
        old = new = choose.choice(NAMES)
        with open(old, call[0]) as stream:
            stream.write("%d;" % step)
        status = 0
    elif call == "link":
        status = libc.link(old.encode(), new.encode())
    elif call == "linkat":
        flags = choose.choice([0, FOLLOW])
        status = libc.linkat(choose.choice([CWD, directory]), old.encode(), CWD, new.encode(), flags)
    elif call == "rename":
        status = libc.rename(old.encode(), new.encode())
    elif call == "renameat2":
        flags = choose.choice([0, NOREPLACE, EXCHANGE])
        status = libc.renameat2(CWD, old.encode(), CWD, new.encode(), flags)
    elif call == "unlink":
        status = libc.unlink(old.encode())
    else:
        new = choose.choice(NAMES)
        temporary = os.open(".", os.O_TMPFILE | os.O_RDWR, 0o600)
        os.write(temporary, b"t%d;" % step)
        status = libc.linkat(CWD, b"/proc/self/fd/%d" % temporary, CWD, new.encode(), FOLLOW)
        os.close(temporary)
    print(step, call, flags, *(name.replace(os.getcwd(), "<files>")[:20] for name in (old, new)), "ok" if status == 0 else "failed", *map(look, NAMES), len(os.listdir(".")))
