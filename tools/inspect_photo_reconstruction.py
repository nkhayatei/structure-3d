"""Inspect a COLMAP photo cloud inside the recorded capture volume."""
import argparse
import json
from pathlib import Path
import struct

import numpy as np
from PIL import Image, ImageDraw, ImageFont

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("scan")
args = parser.parse_args()
if not args.scan.startswith("scan_") or not all(c.isalnum() or c == "_" for c in args.scan):
    raise ValueError("Invalid scan directory")
root = Path(__file__).resolve().parents[1] / "build/capture-diagnostics" / args.scan
output = root / "photo_reconstruction"
blob = (output / "fused.ply").read_bytes()
header_end = blob.index(b"\n", blob.index(b"end_header")) + 1
header = blob[:header_end].decode()
if "format binary_little_endian 1.0" not in header:
    raise ValueError("Expected COLMAP binary little-endian point PLY")
count = int(next(line.split()[-1] for line in header.splitlines() if line.startswith("element vertex")))
types = {"float": "<f4", "double": "<f8", "uchar": "u1"}
fields = [(line.split()[2], types[line.split()[1]]) for line in header.splitlines() if line.startswith("property ")]
records = np.frombuffer(blob, dtype=np.dtype(fields), count=count, offset=header_end)
points = np.column_stack([records[k] for k in ("x", "y", "z")])
normals = np.column_stack([records[k] for k in ("nx", "ny", "nz")])
colors = np.column_stack([records[k] for k in ("red", "green", "blue")])
bounds = json.loads((root / "object_bounds.json").read_text())
target = np.array([bounds[k] for k in ("x", "y", "z")])
half = bounds["sizeMeters"] / 2
selected = np.isfinite(points).all(axis=1) & (np.abs(points - target) <= half).all(axis=1)
points, normals, colors = points[selected], normals[selected], colors[selected]
if not len(points):
    raise SystemExit("No reconstructed photo points inside the capture volume")
summary = {
    "source_scan": args.scan, "experimental_desktop_only": True,
    "photo_points_all_scene": count, "photo_points_in_volume": len(points),
    "dimensions_m": np.ptp(points, axis=0).tolist(),
    "dimensions_1_to_99_percentile_m": (np.quantile(points, .99, axis=0)-np.quantile(points, .01, axis=0)).tolist(),
}
(output / "analysis.json").write_text(json.dumps(summary, indent=2))
print(json.dumps(summary, indent=2))
rgba = np.column_stack([colors, np.full(len(colors), 255, dtype=np.uint8)])
(output / "photo_cloud.stc1").write_bytes(struct.pack("<III", 0x53544331, len(points), 1) + points.astype("<f4").tobytes() + rgba.tobytes())
ply_header = ("ply\nformat binary_little_endian 1.0\nelement vertex " + str(len(points)) + "\n" +
              "\n".join(f"property {t} {name}" for name, t in [("x","float"),("y","float"),("z","float"),
                         ("nx","float"),("ny","float"),("nz","float"),("red","uchar"),("green","uchar"),("blue","uchar")]) + "\nend_header\n")
(output / "object_cloud.ply").write_bytes(ply_header.encode() + records[selected].tobytes())
canvas = Image.new("RGB", (1400, 1000), "white")
draw = ImageDraw.Draw(canvas)
font = ImageFont.truetype("C:/Windows/Fonts/arial.ttf", 20)
draw.text((24, 10), f"{args.scan}: experimental RGB stereo cloud; {len(points)} points", fill="black", font=font)
center = (points.min(axis=0)+points.max(axis=0))/2
radius = np.ptp(points, axis=0).max()/2
for panel, (elev, azim) in enumerate([(25, -55), (85, -90), (0, -90), (20, 135)]):
    az, el = np.radians([azim, elev])
    right = np.array([np.cos(az), 0, -np.sin(az)])
    up = np.array([-np.sin(az)*np.sin(el), np.cos(el), -np.cos(az)*np.sin(el)])
    forward = np.cross(right, up)
    projected = (points-center) @ np.array([right, up, forward]).T
    offset = np.array([350+(panel%2)*700, 265+(panel//2)*480])
    pixels = projected[:, :2]*[195/radius, -195/radius]+offset
    draw.rectangle((panel%2*700+15, panel//2*480+50, panel%2*700+685, panel//2*480+510), outline="gray")
    draw.text((panel%2*700+30, panel//2*480+65), f"azimuth {azim}, elevation {elev}; span {2*radius:.3f} m", fill="black", font=font)
    for i in np.argsort(projected[:, 2]):
        x, y = pixels[i]
        draw.ellipse((x-1, y-1, x+1, y+1), fill=tuple(map(int, colors[i])))
canvas.save(output / "photo_cloud.png")
print(f"Photo cloud preview: {output / 'photo_cloud.png'}")
