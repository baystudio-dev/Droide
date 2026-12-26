#!/usr/bin/env python3
"""Explicit V2 APK source bridge; sealed composite remains at its original root."""
from current_native_jni_guard import verify_composite_jni
import argparse
import json
from pathlib import Path
import tempfile
import current_debug_inputs as legacy
from current_owned_command import supervise
regular, sha, source_manifest = legacy.regular, legacy.sha, legacy.source_manifest
COMPOSITE_TIMEOUT_SECONDS = legacy.COMPOSITE_TIMEOUT_SECONDS
ROOT = Path(__file__).resolve().parents[1]
CONTRACT = 'tools/current-debug-v2-bridge.json'
CONTRACT_SHA = '8b3e6e893e9a1cb874f886c45524d77916100cf53cff82d88766cacae0f1e5e3'

def require(value, message):
    if not value: raise ValueError(message)

def pinned_path(value, expected, label):
    require(isinstance(value, str) and Path(value).is_absolute() and
            sha(value.encode('utf-8')) == expected, label + ' path changed')
    return Path(value)

def verified_paths(root, composite):
    raw = regular(root / CONTRACT)
    require(sha(raw) == CONTRACT_SHA, 'V2 bridge contract changed')
    spec = json.loads(raw)
    raw_receipt = regular(composite / 'receipt.json')
    require(sha(raw_receipt) == spec['receiptSha256'], 'V2 composite receipt changed')
    receipt = json.loads(raw_receipt)
    require(receipt['kind'] == 'CURRENT_COMPOSITE_NATIVE_V2', 'Wrong composite')
    origin = pinned_path(receipt.get('sourceRoot'), spec['originRootSha256'], 'Composite origin')
    # The sealed receipt authenticates the recorded command. Keep local paths out of the source.
    name = 'verification/filesystem.command.json'
    command = regular(composite / name)
    require(sha(command) == receipt['evidence'].get(name), 'Composite command changed')
    argv = json.loads(command).get('argv')
    require(isinstance(argv, list) and argv, 'Missing composite interpreter')
    interpreter = pinned_path(argv[0], spec['compositePythonPathSha256'], 'Composite interpreter')
    require(sha(regular(interpreter)) == spec['compositePythonSha256'], 'Composite interpreter changed')
    expected = spec['sourceProjection']
    actual = source_manifest(root)
    require(set(actual) == set(expected) | set(spec['additions']), 'Unexpected successor source membership')
    require(all(actual[k] == v for k,v in expected.items()), 'Unreviewed baseline/build change')
    require(all(actual[k] == v for k,v in spec['additionPins'].items()), 'V2 helper changed')
    require(source_manifest(origin) == spec['originProjection'], 'Original composite source changed')
    return origin, str(interpreter)

def bridge(root, composite):
    return verified_paths(root, composite)[0]

def verify(root, composite, context):
    root, composite = Path(root).absolute(), Path(composite).absolute()
    require(root == ROOT, 'Verifier outside selected application source')
    verify_composite_jni(root, composite)
    context_bytes = regular(context); spec = json.loads(context_bytes)
    require(set(spec) == {'schemaVersion','sourceSha256','compositeReceiptSha256'} and spec['schemaVersion'] == 2, 'Wrong V2 context')
    require(source_manifest(root) == spec['sourceSha256'], 'Application source changed')
    receipt = regular(composite / 'receipt.json')
    require(sha(receipt) == spec['compositeReceiptSha256'], 'Context receipt changed')
    origin, interpreter = verified_paths(root, composite)
    logs = Path(tempfile.mkdtemp(prefix='droide-composite-v2-consumer-'))
    argv = [interpreter,'-B','-E','-s',str(origin/'tools/current_composite_native_v2.py'),'verify','--root',str(origin),'--output',str(composite)]
    env = {'PATH':'/usr/bin:/bin','LANG':'C.UTF-8','LC_ALL':'C.UTF-8','TZ':'UTC'}
    with (logs/'consumer.stdout').open('xb') as out, (logs/'consumer.stderr').open('xb') as err:
        result = supervise(argv, origin, env, out.fileno(), err.fileno(), COMPOSITE_TIMEOUT_SECONDS, 1)
    (logs/'consumer.command.json').write_text(json.dumps(result,indent=2)+'\n')
    require(result['outcome'] == 'SUCCESS', 'Composite verification failed; logs: '+str(logs))
    require(source_manifest(root) == spec['sourceSha256'] and regular(context) == context_bytes and regular(composite/'receipt.json') == receipt, 'Inputs changed during verification')
    bridge(root, composite)
    print('CURRENT_DEBUG_V2_INPUTS_OK APK_UNADMITTED evidence='+str(logs))

if __name__ == '__main__':
    p=argparse.ArgumentParser(description=__doc__)
    for n in ('root','composite','context'): p.add_argument('--'+n,required=True,type=Path)
    a=p.parse_args();verify(a.root,a.composite,a.context)
