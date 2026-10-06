"""Copy a developer phone replay for local inspection; never rebuild on the PC."""
import argparse
import io
from pathlib import Path
import re
import subprocess
import tarfile

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('scan')
parser.add_argument('--fusion', choices=['coarse', 'short-band', 'coarse-short-band', 'unsmoothed'],
                    help='Copy an explicit on-phone fusion comparison instead of the baseline')
parser.add_argument('--adb', default='C:/Users/engkh/AppData/Local/Android/sdk/platform-tools/adb.exe')
args = parser.parse_args()
if not re.fullmatch(r'scan_[0-9]{8}_[0-9]{6}', args.scan):
    raise ValueError('Invalid scan identifier')
base = f'files/{args.scan}'
package = 'com.scan3d.structura'
names = subprocess.check_output([args.adb, 'exec-out', 'run-as', package, 'ls', '-1', base]).decode().splitlines()
names = sorted(n for n in names if re.fullmatch(r'phone-replay-[0-9]+', n))
if not names:
    raise SystemExit('No device replay found')
sub = names[-1]
if args.fusion:
    sub += '/fusion-' + args.fusion
members = {'photo_mesh.stm1', 'photo_cloud.stc1', 'photo_report.json'}
available = set(subprocess.check_output([args.adb, 'exec-out', 'run-as', package,
                                       'ls', '-1', f'{base}/{sub}']).decode().splitlines())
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
