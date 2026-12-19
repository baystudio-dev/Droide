"""Install the two public release APKs in a disposable Android emulator and verify an in-place update."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import time

PACKAGE = "com.baystudio.droide"
ACTIVITY = PACKAGE + "/.MainActivity"
marker_path = "/data/user/0/" + PACKAGE + "/files/projects/default/upgrade-62.txt"
identity = json.loads(Path("identity.json").read_text())

def command(*args, timeout=90):
    result = subprocess.run(args, capture_output=True, text=True, timeout=timeout)
    if result.returncode:
        raise RuntimeError(f"{args[:3]} failed: {result.stdout[-500:]} {result.stderr[-500:]}")
    return result.stdout.strip()

def adb(*args, timeout=90):
    return command("adb", "-s", "emulator-5588", *args, timeout=timeout)

def shell(*args):
    return adb("shell", *args)

def wait(check, seconds, description):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        try:
            if check():
                return
        except (RuntimeError, subprocess.TimeoutExpired):
            pass
        time.sleep(2)
    raise RuntimeError("Timed out waiting for " + description)

def apk_hash(path):
    with Path(path).open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()

def installed():
    text = shell("dumpsys", "package", PACKAGE)
    patterns = {"uid": r"^\s*(?:userId|appId)=(\d+)", "firstInstall": r"^\s*firstInstallTime=([^\r\n]+)", "code": r"^\s*versionCode=(\d+)", "version": r"^\s*versionName=(\S+)"}
    return {key: re.search(pattern,text,re.M)[1] for key,pattern in patterns.items()}

def installed_hash():
    path = shell("pm", "path", PACKAGE)
    assert path.startswith("package:") and "\n" not in path, path
    return shell("sha256sum", path.removeprefix("package:")).split()[0]

def launch():
    shell("input","keyevent","KEYCODE_WAKEUP")
    shell("wm","dismiss-keyguard")
    result=adb("shell","am","start","-W","-a","android.intent.action.MAIN","-c","android.intent.category.LAUNCHER","-n",ACTIVITY,timeout=150)
    assert "Error:" not in result and "Exception" not in result, result
    def foreground():
        text=shell("dumpsys","activity","activities")
        return any(ACTIVITY in x and any(key in x for key in ("mResumedActivity","topResumedActivity","ResumedActivity:")) for x in text.splitlines()) and bool(shell("pidof",PACKAGE))
    wait(foreground,90,"foreground Droide activity")

assert apk_hash("previous.apk")==identity["oldSha256"]
assert apk_hash("candidate.apk")==identity["apkSha256"]
wait(lambda: shell("getprop","sys.boot_completed")=="1",420,"Android boot")
assert shell("getprop","ro.build.version.sdk")==os.environ["SDK"]
adb("root")
wait(lambda: shell("id","-u")=="0",80,"disposable AOSP shell")
assert "Success" in adb("install","--no-streaming","-g","previous.apk",timeout=300)
before=installed()
assert (before["version"],before["code"])==("1.03.14","61") and installed_hash()==identity["oldSha256"]
def workspace(updated=False):
    from xml.etree import ElementTree
    def taplabel(xml,label):
        for node in ElementTree.fromstring(xml).iter("node"):
            if label not in (node.get("text"),node.get("content-desc")):
                continue
            x,y,right,bottom=map(int,re.findall("[0-9]+",node.get("bounds")))
            if right>x and bottom>y:
                shell("input","tap",str((x+right)//2),str((y+bottom)//2))
                return True
        return False
    seen=set()
    def ready():
        shell("uiautomator", "dump", "/sdcard/screen.xml")
        xml=shell("cat","/sdcard/screen.xml")
        labels=list(dict.fromkeys(v[:72] for v in re.findall(r'(?:text|content-desc)="([^"]+)"',xml)))[:44]
        if tuple(labels) not in seen:
            print("Fresh emulator screen",labels,flush=True)
            seen.add(tuple(labels))
        if PACKAGE in xml and "Open Droide" in xml and "WORKSPACE / PAUSED" in xml and taplabel(xml,"Open Droide"):
            return False
        if "Not now" in xml and ("Install environment" in xml or "Your workspace starts here" in xml or "Ubuntu" in xml):
            if not taplabel(xml,"Not now"):
                shell("input","keyevent","KEYCODE_BACK")
            return False
        if "permissioncontroller" in xml and "notifications" in xml.lower():
            shell("input","keyevent","KEYCODE_BACK")
            return False
        assert not any(x in xml for x in ("Enrollment membership", "Retry normal startup", "Cannot initialize workspace", "Temporary built-in startup", "Open temporarily with built-ins")), "Workspace failure or recovery UI"
        if PACKAGE not in xml:
            return False
        if "Project root" in xml or "Search files" in xml:
            return "README.md" in xml and (not updated or "upgrade-62.txt" in xml)
        if "README.md" in xml:
            taplabel(xml,"Files")
        return False
    wait(ready,120,"the normal project explorer")
    assert "Welcome to Droide" in shell("cat", "/data/user/0/"+PACKAGE+"/files/projects/default/README.md")
launch()
workspace()
data="/data/user/0/"+PACKAGE
shell("mkdir","-p",data+"/files")
value="Droide existing app data "+os.urandom(12).hex()
Path("marker.txt").write_text(value)
adb("push","marker.txt",marker_path)
shell("chown",before["uid"]+":"+before["uid"],marker_path)
assert shell("cat",marker_path)==value
assert "Success" in adb("install","--no-streaming","-r","candidate.apk",timeout=300)
after=installed()
assert (after["version"],after["code"])==("1.03.15","62") and installed_hash()==identity["apkSha256"]
assert before["uid"]==after["uid"] and before["firstInstall"]==after["firstInstall"]
assert shell("cat",marker_path)==value
launch()
workspace(updated=True)
assert shell("cat",marker_path)==value
report={"projectFileShownInExplorerAfterUpdate":True,"normalExplorerBeforeAndAfter":True,"readmeRetained":True,"commit":identity["commit"],"apkSha256":identity["apkSha256"],"previousApkSha256":identity["oldSha256"],"api":int(os.environ["SDK"]),"architecture":shell("getprop","ro.product.cpu.abi"),"from":before["version"],"to":after["version"],"versionCodes":[61,62],"originalInstallTimePreserved":True,"uidPreserved":True,"privateFileContentsPreserved":True,"installedApkDigestsVerified":True,"oldAndNewActivityStarted":True}
Path("android-update.json").write_text(json.dumps(report,indent=2)+"\n")
print(json.dumps(report,indent=2))
