"""Print a raw GitHub Actions artifact ZIP as base64 notices after checking its digest."""
import base64
import hashlib
import sys
from pathlib import Path

path, label, digest = Path(sys.argv[1]), sys.argv[2], sys.argv[3]
data = path.read_bytes()
actual = 'sha256:' + hashlib.sha256(data).hexdigest()
if actual != digest:
    raise SystemExit(f'{label}: digest mismatch {actual} != {digest}')
encoded = base64.b64encode(data).decode()
size = 4000
parts = [encoded[i:i + size] for i in range(0, len(encoded), size)]
print(f'::notice title={label}-meta::{{"bytes": {len(data)}, "digest": "{actual}", "parts": {len(parts)}}}')
for index, part in enumerate(parts, 1):
    print(f'::notice title={label}-part{index:02d}::{part}')
