"""Compare stored production outputs without changing either reconstruction."""
import argparse
import hashlib
import json
from pathlib import Path

parser = argparse.ArgumentParser()
parser.add_argument('before', type=Path)
parser.add_argument('after', type=Path)
parser.add_argument('--output', type=Path)
args = parser.parse_args()
before = json.loads((args.before / 'photo_report.json').read_text())
after = json.loads((args.after / 'photo_report.json').read_text())
hashes = {}
for name in ('photo_mesh.stm1', 'photo_cloud.stc1'):
    a = hashlib.sha256((args.before / name).read_bytes()).hexdigest()
    b = hashlib.sha256((args.after / name).read_bytes()).hexdigest()
    if a != b:
        raise RuntimeError(f'Production geometry changed: {name}')
    hashes[name] = a
metadata_equal = {k: v for k, v in before.items() if k != 'seconds'} == {
    k: v for k, v in after.items() if k != 'seconds'
}
if not metadata_equal:
    raise RuntimeError('Reconstruction metadata changed beyond elapsed time')
result = {
    'geometryBitwiseEqual': True,
    'metadataEqualExceptTime': True,
    'sha256': hashes,
    'hostBeforeSeconds': before['seconds'],
    'hostAfterSeconds': after['seconds'],
    'singleRunReductionPercent': 100 * (1 - after['seconds'] / before['seconds']),
    'vertices': after['vertices'],
    'triangles': after['triangles'],
    'phonePerformanceMeasured': False,
    'physicalAccuracyValidated': False,
}
text = json.dumps(result, indent=2)
if args.output:
    args.output.write_text(text + '\n')
print(text)
