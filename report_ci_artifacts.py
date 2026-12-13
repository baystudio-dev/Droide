"""Summarize one Droide CI run's downloaded artifacts as a compact JSON annotation."""
import hashlib
import json
import sys
from pathlib import Path
from xml.etree import ElementTree

run = sys.argv[1]
root = Path(run)
apks = {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in sorted((root / "apk").rglob("*.apk"))}
sums = [line.split() for line in (root / "apk").rglob("fdroid-apk-sha256.txt").__next__().read_text().splitlines() if line.strip()]
native = json.loads(next((root / "apk").rglob("native-reproducibility.json")).read_text())
totals = {"tests": 0, "failures": 0, "errors": 0, "skipped": 0}
suites = 0
for xml in sorted((root / "tests").rglob("TEST-*.xml")):
    suite = ElementTree.parse(xml).getroot()
    suites += 1
    for key in totals:
        totals[key] += int(suite.get(key, "0"))
report = {"runId": int(run), "apkSha256": apks, "fdroidApkSha256Txt": {Path(name).name: digest for digest, name in sums},
          "suites": suites, "hostTests": totals, "nativeReproducibility": native}
print("::notice title=ci-artifacts-" + run + "::" + json.dumps(report, separators=(",", ":")))
