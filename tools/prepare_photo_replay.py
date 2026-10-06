"""Prepare recorded photos for the SAME portable reconstruction used on device.

Only a development replay adapter. The app writes this input on the phone.
Needs NumPy; images are read unmodified and are never uploaded.
"""
import argparse
import json
from pathlib import Path
import struct
import numpy as np
from reconstruct_capture_photos import rotation

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("scan")
args = parser.parse_args()
root = (Path(__file__).resolve().parents[1] / "build/capture-diagnostics" / args.scan).resolve()
if root.parent.name != "capture-diagnostics" or not root.name.startswith("scan_"):
    raise ValueError("Invalid scan")
poses = [json.loads(x) for x in (root / "poses/trajectory.jsonl").read_text().splitlines()]
poses = [p for p in poses if (root / f"rgb/frame_{p['frame']:05d}.jpg").is_file()]
if not 3 <= len(poses) <= 160:
    raise ValueError("3–160 photos required")
fallback = json.loads((root / "camera_intrinsics.json").read_text())
with (root / "photo_input.sph1").open("wb") as out:
    out.write(struct.pack("<II", 0x31504853, len(poses)))
    for p in poses:
        path = str(root / f"rgb/frame_{p['frame']:05d}.jpg").encode("utf-8")
        out.write(struct.pack("<I", len(path)))
        out.write(path)
        k = p.get("rgb", fallback)
        R = np.diag([1., -1., -1.]) @ rotation(p).T
        C = np.array([p[x] for x in ("tx", "ty", "tz")])
        out.write(struct.pack("<d16f", p["timestamp"], *(k[x] for x in ("fx", "fy", "cx", "cy")), *R.ravel(), *(-R @ C)))
print(root / "photo_input.sph1")
