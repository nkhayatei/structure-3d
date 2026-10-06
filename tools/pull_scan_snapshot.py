"""Preserve a complete, read-only snapshot of named phone scans locally."""
import argparse
import io
import json
from pathlib import Path
import subprocess
import tarfile
from datetime import datetime

parser = argparse.ArgumentParser()
parser.add_argument('scans', nargs='+')
parser.add_argument('--adb', default='C:/Users/engkh/AppData/Local/Android/sdk/platform-tools/adb.exe')
args = parser.parse_args()
root = Path(__file__).resolve().parents[1] / 'build' / 'capture-diagnostics'
for scan in args.scans:
    if not scan.startswith('scan_') or not all(c.isalnum() or c == '_' for c in scan):
        raise ValueError('Invalid scan directory')
    target_root = root / scan / ('device-snapshot-' + datetime.now().strftime('%Y%m%d-%H%M%S'))
    data = subprocess.check_output([args.adb, 'exec-out', 'run-as', 'com.scan3d.structura',
                                   'tar', '-cf', '-', '-C', f'files/{scan}', '.'])
    with tarfile.open(fileobj=io.BytesIO(data)) as archive:
        for member in archive:
            if not member.isfile():
                continue
            target = (target_root / member.name).resolve()
            if not target.is_relative_to(target_root.resolve()):
                raise ValueError('Unsafe archive path')
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(archive.extractfile(member).read())
    print(json.dumps({'scan': scan, 'snapshot': str(target_root),
                      'files': sum(p.is_file() for p in target_root.rglob('*')),
                      'bytes': sum(p.stat().st_size for p in target_root.rglob('*') if p.is_file())}))
