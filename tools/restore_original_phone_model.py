"""Restore the exact model used by 'Show original', preserving the latest pointer."""
import argparse
from datetime import datetime
import json
from pathlib import Path
import re
import struct
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('scan')
parser.add_argument('--adb', default='C:/Users/engkh/AppData/Local/Android/sdk/platform-tools/adb.exe')
args = parser.parse_args()
if not re.fullmatch(r'scan_[0-9]{8}_[0-9]{6}', args.scan):
    raise ValueError('Invalid scan identifier')
base = f'files/{args.scan}'
package = 'com.scan3d.structura'
def read(path):
    return subprocess.check_output([args.adb, 'exec-out', 'run-as', package, 'cat', path])
names = set(subprocess.check_output([args.adb, 'exec-out', 'run-as', package, 'ls', '-1', base]).decode().splitlines())
mesh = 'photo_mesh.stm1' if 'photo_mesh.stm1' in names else 'mesh.stm1'
blob = read(f'{base}/{mesh}')
magic, vertices, indices, flags = struct.unpack_from('<IIII', blob)
assert magic == 0x53544d31 and vertices > 0 and indices > 0
assert len(blob) == 16 + vertices * (12 + (12 if flags & 1 else 0) + (4 if flags & 2 else 0)) + indices * 4
if 'latest_reconstruction.json' not in names:
    print(f'{args.scan}: original already selected')
    raise SystemExit(0)
pointer = f'{base}/latest_reconstruction.json'
old = read(pointer)
assert re.fullmatch(r'(reconstruction_|phone-replay-)[0-9]+', json.loads(old)['directory'])
backup = f'latest_reconstruction_rejected_{datetime.now():%Y%m%d_%H%M%S}.json'
assert backup not in names
subprocess.check_call([args.adb, 'shell', 'run-as', package, 'mv', pointer, f'{base}/{backup}'])
names = set(subprocess.check_output([args.adb, 'exec-out', 'run-as', package, 'ls', '-1', base]).decode().splitlines())
assert 'latest_reconstruction.json' not in names and backup in names
assert read(f'{base}/{mesh}') == blob
root = Path(__file__).resolve().parents[1] / 'build/capture-diagnostics' / args.scan
root.mkdir(parents=True, exist_ok=True)
(root / backup).write_bytes(old)
local_pointer = root / 'latest_reconstruction.json'
if local_pointer.exists():
    local_pointer.rename(root / (backup + '.local'))
(root / 'original_model_restored.json').write_text(json.dumps({'model': mesh, 'rejectedPointerBackup': backup}))
print(f'{args.scan}: exact original model restored; rejected selection preserved as {backup}')
