"""Copy a developer phone replay for local inspection; never rebuild on the PC."""
import argparse
import io
import json
from pathlib import Path
import re
import subprocess
import tarfile

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('scan')
parser.add_argument('--openmvs', action='store_true', help='Copy the latest complete independent OpenMVS result, including photo texture')
parser.add_argument('--skip-glb', action='store_true', help='Inspect mesh/UV/atlases without transferring the large exported GLB')
parser.add_argument('--fusion', choices=['coarse', 'short-band', 'coarse-short-band', 'unsmoothed'],
                    help='Copy an explicit on-phone fusion comparison instead of the baseline')
parser.add_argument('--adb', default='C:/Users/engkh/AppData/Local/Android/sdk/platform-tools/adb.exe')
args = parser.parse_args()
if args.openmvs and args.fusion:
    parser.error('--openmvs and --fusion cannot be combined')
if args.skip_glb and not args.openmvs:
    parser.error('--skip-glb requires --openmvs')
if not re.fullmatch(r'scan_[0-9]{8}_[0-9]{6}', args.scan):
    raise ValueError('Invalid scan identifier')
base = f'files/{args.scan}'
package = 'com.scan3d.structura'
names = subprocess.check_output([args.adb, 'exec-out', 'run-as', package, 'ls', '-1', base]).decode().splitlines()
prefix = 'openmvs' if args.openmvs else 'phone-replay'
names = sorted((n for n in names if re.fullmatch(prefix+r'-[0-9]+', n)), key=lambda n: int(n.rsplit('-',1)[1]))
if not names:
    raise SystemExit('No device replay found')
sub = names[-1]
if args.openmvs:
    complete = None
    for candidate in reversed(names):
        try:
            status = subprocess.check_output([args.adb, 'exec-out', 'run-as', package, 'cat', f'{base}/{candidate}/openmvs_status.json'], stderr=subprocess.DEVNULL)
            if json.loads(status).get('phase') == 'complete':
                complete = candidate
                break
        except (subprocess.CalledProcessError, json.JSONDecodeError):
            pass
    if complete is None:
        raise SystemExit('No complete OpenMVS result to copy')
    sub = complete
if args.fusion:
    sub += '/fusion-' + args.fusion
members = {'photo_mesh.stm1', 'photo_cloud.stc1', 'photo_report.json'}
available = set(subprocess.check_output([args.adb, 'exec-out', 'run-as', package,
                                       'ls', '-1', f'{base}/{sub}']).decode().splitlines())
if args.openmvs:
    members |= {'photo_uv.suv1', 'openmvs_input.json', 'openmvs_status.json', 'openmvs.log'}
    if not args.skip_glb:
        members.add('textured.glb')
    if 'view_selection.json' in available:
        members.add('view_selection.json')
    members |= {name for name in available if re.fullmatch(r'atlas-[0-9]+\.png',name)}
if not members <= available:
    raise SystemExit(f'{sub}: reconstruction is still running or failed; no completed model to copy')
data = subprocess.check_output([args.adb, 'exec-out', 'run-as', package, 'tar', '-cf', '-', '-C', f'{base}/{sub}', *sorted(members)])
out = Path(__file__).resolve().parents[1] / 'build/capture-diagnostics' / args.scan / sub
out.mkdir(parents=True, exist_ok=True)
with tarfile.open(fileobj=io.BytesIO(data)) as archive:
    for member in archive:
        if member.isfile() and member.name in members:
            (out / member.name).write_bytes(archive.extractfile(member).read())
print(out)
