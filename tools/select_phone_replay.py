"""Select an explicitly verified on-phone replay, preserving the old pointer."""
import argparse
from datetime import datetime
import json
from pathlib import Path
import subprocess

parser = argparse.ArgumentParser()
parser.add_argument('scan')
parser.add_argument('replay')
parser.add_argument('--adb', default='C:/Users/engkh/AppData/Local/Android/sdk/platform-tools/adb.exe')
args = parser.parse_args()
if not args.scan.startswith('scan_') or not all(c.isalnum() or c == '_' for c in args.scan):
    raise ValueError('Invalid scan')
if not args.replay.startswith('phone-replay-') or not args.replay[13:].isdigit():
    raise ValueError('Invalid replay')
base = f'files/{args.scan}'
root = Path(__file__).resolve().parents[1] / 'build' / 'capture-diagnostics' / args.scan
def read(file):
    return subprocess.check_output([args.adb, 'exec-out', 'run-as', 'com.scan3d.structura', 'cat', file])
report = json.loads(read(f'{base}/{args.replay}/photo_report.json'))
assert report['viewsWithDepth'] >= 3 and report['triangles'] >= 300
assert len(read(f'{base}/{args.replay}/photo_mesh.stm1')) > 16
pointer = f'{base}/latest_reconstruction.json'
old = read(pointer)
backup = f'latest_reconstruction_before_surface_{datetime.now():%Y%m%d_%H%M%S}.json'
subprocess.check_call([args.adb, 'shell', 'run-as', 'com.scan3d.structura', 'cp', pointer, f'{base}/{backup}'])
new = json.dumps({'directory': args.replay}).encode()
subprocess.run([args.adb, 'shell', '-T', 'run-as', 'com.scan3d.structura', 'tee', f'{base}/latest_surface.tmp'],
               input=new, capture_output=True, check=True)
subprocess.check_call([args.adb, 'shell', 'run-as', 'com.scan3d.structura', 'mv', f'{base}/latest_surface.tmp', pointer])
assert read(pointer) == new
root.mkdir(parents=True, exist_ok=True)
(root / backup).write_bytes(old)
(root / 'latest_reconstruction.json').write_bytes(new)
print(f'{args.scan}: {args.replay}; previous pointer saved as {backup}')
