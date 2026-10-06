"""Read a saved device scan and inspect its measured geometry, without changing it."""
import argparse
import io
import json
from pathlib import Path
import struct
import subprocess
import tarfile

parser = argparse.ArgumentParser()
parser.add_argument("scan", nargs="?", default="latest", help="Scan directory, or latest completed scan (default)")
parser.add_argument("--adb", default="C:/Users/engkh/AppData/Local/Android/sdk/platform-tools/adb.exe")
parser.add_argument("--pull-only", action="store_true")
parser.add_argument("--offline", action="store_true", help="Inspect an already copied scan")
parser.add_argument("--all-rgb", action="store_true", help="Copy every diagnostic RGB keyframe")
parser.add_argument("--reconstruction", help="Inspect a preserved reconstruction or phone-replay directory")
parser.add_argument("--clean-preview", action="store_true", help="Hide camera paths and triangle wire edges")
parser.add_argument("--shared-framing", action="store_true", help="Use recorded target centre and selection span for comparable previews")
parser.add_argument("--measured-colours", action="store_true", help="Render stored RGB colours instead of height/grey shading")
args = parser.parse_args()
package = "com.scan3d.structura"
diagnostics = Path(__file__).resolve().parents[1] / "build" / "capture-diagnostics"
if args.scan == "latest":
    required = {"manifest.json", "cloud.stc1", "mesh.stm1"}
    if args.offline:
        candidates = sorted((p.name for p in diagnostics.glob("scan_*") if p.is_dir()), reverse=True)
    else:
        listing = subprocess.check_output([args.adb, "exec-out", "run-as", package, "ls", "-1", "files"]).decode().splitlines()
        candidates = sorted((name for name in listing if name.startswith("scan_") and all(c.isalnum() or c == "_" for c in name)), reverse=True)
    for name in candidates:
        if args.offline:
            available = {p.name for p in (diagnostics / name).iterdir()}
        else:
            available = set(subprocess.check_output([args.adb, "exec-out", "run-as", package, "ls", "-1", f"files/{name}"]).decode().splitlines())
        if required <= available:
            args.scan = name
            print(f"Latest completed scan: {name}")
            break
    else:
        raise SystemExit("No completed scan found (manifest.json, cloud.stc1 and mesh.stm1 required).")
if not args.scan.startswith("scan_") or not all(c.isalnum() or c == "_" for c in args.scan):
    raise ValueError("Invalid scan directory")
root = diagnostics / args.scan
if args.reconstruction and not (args.reconstruction.startswith(("phone-replay-", "reconstruction_")) and
                               all(c.isalnum() or c in "_-" for c in args.reconstruction)):
    raise ValueError("Invalid reconstruction directory")
root.mkdir(parents=True, exist_ok=True)
base = f"files/{args.scan}"
manifest = json.loads((root / "manifest.json").read_text()) if args.offline else json.loads(subprocess.check_output([args.adb, "exec-out", "run-as", package, "cat", f"{base}/manifest.json"]))
last = manifest["frameCount"] - 1
members = ["manifest.json", "cloud.stc1", "mesh.stm1", "camera_intrinsics.json", "poses", "depth"]
members += [f"rgb/frame_{n:05d}.jpg" for n in (range(last + 1) if args.all_rgb else sorted({0, last // 2, last})) if n >= 0]
if not args.offline:
    available = subprocess.check_output([args.adb, "exec-out", "run-as", package, "ls", "-1", base]).decode().splitlines()
    members += [name for name in ["confidence", "object_bounds.json", "photo_report.json", "photo_error.json", "latest_reconstruction.json"] if name in available]
    members += [name for name in available if name.startswith("reconstruction_") and name[15:].isdigit()]
    if args.reconstruction and args.reconstruction in available:
        members.append(args.reconstruction)
    data = subprocess.check_output([args.adb, "exec-out", "run-as", package, "tar", "-cf", "-", "-C", base, *members])
    with tarfile.open(fileobj=io.BytesIO(data)) as archive:
        for member in archive:
            if not member.isfile():
                continue
            target = (root / member.name).resolve()
            if not target.is_relative_to(root.resolve()):
                raise ValueError("Unsafe archive path")
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(archive.extractfile(member).read())
if args.pull_only:
    print(f"Artifacts: {root}")
    raise SystemExit(0)

import numpy as np
from PIL import Image, ImageDraw, ImageFont

geometry_root = root / args.reconstruction if args.reconstruction else root
framing = json.loads((geometry_root / "photo_report.json").read_text()) if args.shared_framing else None
cloud = (geometry_root / ("photo_cloud.stc1" if args.reconstruction else "cloud.stc1")).read_bytes()
magic, count, flags = struct.unpack_from("<III", cloud)
assert magic == 0x53544331
points = np.frombuffer(cloud, dtype="<f4", count=count * 3, offset=12).reshape(-1, 3)
cloud_colors = np.frombuffer(cloud, dtype="u1", count=count*4, offset=12+count*12).reshape(-1,4) if flags & 1 else None
mesh = (geometry_root / ("photo_mesh.stm1" if args.reconstruction else "mesh.stm1")).read_bytes()
magic, vertices, indices, flags = struct.unpack_from("<IIII", mesh)
assert magic == 0x53544D31
positions = np.frombuffer(mesh, dtype="<f4", count=vertices * 3, offset=16).reshape(-1, 3)
mesh_colors = np.frombuffer(mesh, dtype="u1", count=vertices*4, offset=16+vertices*12+(vertices*12 if flags & 1 else 0)).reshape(-1,4) if flags & 2 else None
offset = 16 + vertices * 12 + (vertices * 12 if flags & 1 else 0) + (vertices * 4 if flags & 2 else 0)
triangles = np.frombuffer(mesh, dtype="<u4", count=indices, offset=offset).reshape(-1, 3)
trajectory = [json.loads(line) for line in (root / "poses/trajectory.jsonl").read_text().splitlines()]
if not count or not vertices or not indices or not trajectory:
    print(json.dumps({"scan": args.scan, "points": count, "vertices": vertices,
                      "triangles": indices // 3, "status": "empty capture geometry"}, indent=2))
    raise SystemExit(0)
cameras = np.array([[p["tx"], p["ty"], p["tz"]] for p in trajectory])
edges = np.concatenate([triangles[:, [0, 1]], triangles[:, [1, 2]], triangles[:, [2, 0]]])
parent = list(range(vertices))
def find(v):
    while parent[v] != v:
        parent[v] = parent[parent[v]]
        v = parent[v]
    return v
for a, b in edges:
    a, b = find(int(a)), find(int(b))
    if a != b: parent[a] = b
labels = np.array([find(i) for i in range(vertices)])
component_counts = np.bincount(labels[triangles[:, 0]])
sample_indices = np.linspace(0, len(points)-1, min(512, len(points)), dtype=int)
nearest = []
for i in sample_indices:
    distances = np.sum((points-points[i]) ** 2, axis=1)
    distances[i] = np.inf
    nearest.append(np.sqrt(distances.min()))
depth_counts = []
confident_counts = []
for pose in trajectory:
    d = pose.get("depth")
    if d is None:
        continue  # Object photos do not depend on a depth frame.
    depth_bytes = np.fromfile(root / f"depth/depth_{pose['frame']:05d}.bin", dtype=np.uint8)
    rows, cols = np.indices((d["height"], d["width"]))
    offsets = rows * d["rowStride"] + cols * d["pixelStride"]
    mm = depth_bytes[offsets].astype(np.uint16) | (depth_bytes[offsets + 1].astype(np.uint16) << 8)
    depth_counts.append(int(np.count_nonzero(mm)))
    conf_path = root / f"confidence/confidence_{pose['frame']:05d}.bin"
    if conf_path.exists() and "confidence" in pose:
        c = pose["confidence"]
        confidence = np.fromfile(conf_path, dtype=np.uint8)[rows*c["rowStride"] + cols*c["pixelStride"]]
        confident_counts.append(int(np.count_nonzero((confidence >= 128) & (mm >= 200) & (mm <= 8000))))
summary = {
    "scan": args.scan, "points": count, "vertices": vertices, "triangles": indices // 3,
    "cloud_dimensions_m": np.ptp(points, axis=0).tolist(),
    "cloud_1_to_99_percentile_dimensions_m": (np.quantile(points, .99, axis=0)-np.quantile(points, .01, axis=0)).tolist(),
    "mesh_components_triangles_descending": sorted(component_counts[component_counts > 0].tolist(), reverse=True)[:20],
    "median_nearest_point_m": float(np.median(nearest)),
    "duration_s": (trajectory[-1]["timestamp"] - trajectory[0]["timestamp"]) / 1000,
    "camera_dimensions_m": np.ptp(cameras, axis=0).tolist(),
    "camera_start_end_distance_m": float(np.linalg.norm(cameras[-1] - cameras[0])),
    "raw_nonzero_depth_pixels_per_keyframe_min_median_max": [min(depth_counts), float(np.median(depth_counts)), max(depth_counts)] if depth_counts else None,
    "confident_depth_pixels_per_keyframe_min_median_max": [min(confident_counts), float(np.median(confident_counts)), max(confident_counts)] if confident_counts else None,
}
(geometry_root / "analysis.json").write_text(json.dumps(summary, indent=2))
print(json.dumps(summary, indent=2))

for name, coords, faces in [("cloud", points, None), ("mesh", positions, triangles)]:
    canvas = Image.new("RGB", (1400, 1000), "white")
    draw = ImageDraw.Draw(canvas)
    font = ImageFont.truetype("C:/Windows/Fonts/arial.ttf", 20)
    draw.text((24, 10), f"{args.scan}: {name}" + ("" if args.clean_preview else "; red = camera trajectory"), fill="black", font=font)
    center = np.array(framing["center"]) if framing else (coords.min(axis=0)+coords.max(axis=0))/2
    radius = framing["selectionMeters"]/2 if framing else np.ptp(coords, axis=0).max()/2
    for panel, (elev, azim) in enumerate([(25, -55), (85, -90), (0, -90), (20, 135)]):
        az, el = np.radians([azim, elev])
        right = np.array([np.cos(az), 0, -np.sin(az)])
        up = np.array([-np.sin(az)*np.sin(el), np.cos(el), -np.cos(az)*np.sin(el)])
        forward = np.cross(right, up)
        rotation = np.array([right, up, forward]).T
        projected = (coords-center) @ rotation
        camera_projected = (cameras-center) @ rotation
        offset = np.array([350+(panel%2)*700, 265+(panel//2)*480])
        scale = 195/max(radius, .01)
        pixels = projected[:, :2]*[scale, -scale]+offset
        camera_pixels = camera_projected[:, :2]*[scale, -scale]+offset
        draw.rectangle((panel%2*700+15, panel//2*480+50, panel%2*700+685, panel//2*480+510), outline="gray")
        draw.text((panel%2*700+30, panel//2*480+65), f"azimuth {azim}, elevation {elev}; span {2*radius:.2f} m", fill="black", font=font)
        if faces is None:
            heights = (coords[:, 1]-coords[:, 1].min()) / max(np.ptp(coords[:, 1]), .001)
            for i in np.argsort(projected[:, 2]):
                x, y = pixels[i]
                color = (int(220*heights[i]), int(100+100*heights[i]), int(230-160*heights[i]))
                if args.measured_colours and cloud_colors is not None:
                    color = tuple(map(int,cloud_colors[i,:3]))
                draw.ellipse((x-1.5,y-1.5,x+1.5,y+1.5), fill=color)
        else:
            depths = projected[faces, 2].mean(axis=1)
            for t in np.argsort(depths):
                tri = faces[t]
                normal = np.cross(coords[tri[1]]-coords[tri[0]], coords[tri[2]]-coords[tri[0]])
                brightness = int(85+150*abs(normal @ forward)/max(np.linalg.norm(normal), 1e-9))
                color = (brightness,brightness,brightness)
                if args.measured_colours and mesh_colors is not None:
                    color = tuple(map(int,mesh_colors[tri,:3].mean(axis=0)*brightness/235))
                draw.polygon([tuple(p) for p in pixels[tri]], fill=color, outline=None if args.clean_preview else (90,100,110))
        if not args.clean_preview:
            draw.line([tuple(p) for p in camera_pixels], fill="red", width=2)
    canvas.save(geometry_root / f"{name}.png")
print(f"Artifacts: {geometry_root}")
