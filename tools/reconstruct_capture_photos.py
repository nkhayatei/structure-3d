"""Experimental desktop MVS from saved RGB and AR camera poses; no uploads.

This is a diagnostic alternative, not an installed on-device reconstruction
provider. It preserves the recorded files and writes beside their desktop copy.
Requires COLMAP with CUDA, NumPy and Pillow. Known-pose procedure:
https://colmap.github.io/faq.html#reconstruct-sparse-dense-model-from-known-camera-poses
"""
import argparse
import itertools
import json
from pathlib import Path
import subprocess
import sys

import numpy as np


def rotation(pose):
    x, y, z, w = (pose[k] for k in ("qx", "qy", "qz", "qw"))
    return np.array([
        [1-2*(y*y+z*z), 2*(x*y-z*w), 2*(x*z+y*w)],
        [2*(x*y+z*w), 1-2*(x*x+z*z), 2*(y*z-x*w)],
        [2*(x*z-y*w), 2*(y*z+x*w), 1-2*(x*x+y*y)],
    ])


def prepare(root, max_views):
    poses = [json.loads(line) for line in (root / "poses/trajectory.jsonl").read_text().splitlines()]
    poses = [p for p in poses if (root / f"rgb/frame_{p['frame']:05d}.jpg").is_file()]
    if len(poses) < 3:
        raise ValueError("At least three posed RGB images are required")
    # Keep temporally distributed views; source recordings stay untouched.
    poses = [poses[i] for i in np.linspace(0, len(poses)-1, min(max_views, len(poses)), dtype=int)]
    output = root / "photo_reconstruction"
    sparse = output / "known_poses"
    sparse.mkdir(parents=True, exist_ok=True)
    bounds = json.loads((root / "object_bounds.json").read_text())
    center = np.array([bounds[k] for k in ("x", "y", "z")])
    half = bounds["sizeMeters"] / 2
    corners = center + np.array(list(itertools.product([-half, half], repeat=3)))
    cameras, images = [], []
    positions, directions, names = [], [], []
    min_depth, max_depth = np.inf, 0
    fallback_k = json.loads((root / "camera_intrinsics.json").read_text())
    for number, p in enumerate(poses, 1):
        k = p.get("rgb", fallback_k)
        cameras.append(f"{number} PINHOLE {k['width']} {k['height']} {k['fx']} {k['fy']} {k['cx']} {k['cy']}")
        camera = np.array([p[k] for k in ("tx", "ty", "tz")])
        # AR cameras are Y-up/-Z-forward. COLMAP cameras are Y-down/+Z-forward.
        world_to_camera = np.diag([1, -1, -1]) @ rotation(p).T
        translation = -world_to_camera @ camera
        # q_flip_x * inverse(q_AR), expressed in COLMAP's scalar-first order.
        q = np.array([p['qx'], p['qw'], p['qz'], -p['qy']])
        q /= np.linalg.norm(q)
        name = f"frame_{p['frame']:05d}.jpg"
        images.append(f"{number} {' '.join(map(str, q))} {' '.join(map(str, translation))} {number} {name}\n")
        positions.append(camera)
        direction = center - camera
        directions.append(direction / np.linalg.norm(direction))
        names.append(name)
        depths = ((corners - camera) @ world_to_camera.T)[:, 2]
        if depths.max() <= 0:
            raise ValueError(f"Selected object is behind the camera in {name}")
        min_depth = min(min_depth, depths.min())
        max_depth = max(max_depth, depths.max())
    (sparse / "cameras.txt").write_text("\n".join(cameras) + "\n")
    (sparse / "images.txt").write_text("\n".join(images) + "\n")
    (sparse / "points3D.txt").write_text("")
    # Explicit neighbors are required when the model has no sparse feature tracks.
    positions, directions = np.array(positions), np.array(directions)
    matches = []
    for i, name in enumerate(names):
        angles = np.degrees(np.arccos(np.clip(directions @ directions[i], -1, 1)))
        distances = np.linalg.norm(positions - positions[i], axis=1)
        candidates = [j for j in range(len(names)) if j != i and 0.02 < distances[j] < 0.6 and angles[j] < 60]
        candidates.sort(key=lambda j: abs(angles[j] - 15) + 20 * abs(distances[j] - 0.1))
        if len(candidates) < 2:
            candidates = [j for j in range(len(names)) if j != i]
            candidates.sort(key=lambda j: angles[j] + 10 * distances[j])
        matches.extend([name, ", ".join(names[j] for j in candidates[:6])])
    depth_range = [max(0.08, float(min_depth) - 0.03), float(max_depth) + 0.03]
    (output / "provenance.json").write_text(json.dumps({
        "experimental_desktop_only": True, "source_scan": root.name,
        "images": names, "known_pose_convention": "AR camera world pose to COLMAP camera",
        "depth_range_m": depth_range, "object_bounds": bounds,
    }, indent=2))
    return output, sparse, matches, depth_range


def run_stage(colmap, output, command, options):
    log_path = output / f"{command}.log"
    print(f"Running {command}; log: {log_path}", flush=True)
    with log_path.open("w") as log:
        result = subprocess.run([str(colmap), command, *map(str, options)], stdout=log,
                                stderr=subprocess.STDOUT,
                                creationflags=subprocess.CREATE_NO_WINDOW if sys.platform == "win32" else 0)
    if result.returncode:
        raise RuntimeError(f"{command} failed ({result.returncode}); inspect {log_path}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("scan")
    parser.add_argument("--colmap", default="C:/COLMAP/colmap.BAT")
    parser.add_argument("--max-views", type=int, default=24)
    parser.add_argument("--run", action="store_true", help="Run local CUDA stereo and fusion after preparing")
    args = parser.parse_args()
    if not args.scan.startswith("scan_") or not all(c.isalnum() or c == "_" for c in args.scan):
        raise ValueError("Invalid scan directory")
    if args.max_views < 3:
        raise ValueError("At least three views required")
    root = Path(__file__).resolve().parents[1] / "build/capture-diagnostics" / args.scan
    output, sparse, matches, depth_range = prepare(root, args.max_views)
    print(f"Prepared photo reconstruction in {output}", flush=True)
    if args.run:
        dense = output / "dense"
        run_stage(args.colmap, output, "image_undistorter", [
            "--image_path", root / "rgb", "--input_path", sparse,
            "--output_path", dense, "--output_type", "COLMAP"])
        (dense / "stereo/patch-match.cfg").write_text("\n".join(matches) + "\n")
        run_stage(args.colmap, output, "patch_match_stereo", [
            "--workspace_path", dense, "--PatchMatchStereo.depth_min", depth_range[0],
            "--PatchMatchStereo.depth_max", depth_range[1],
            "--PatchMatchStereo.max_image_size", 640, "--PatchMatchStereo.cache_size", 2])
        run_stage(args.colmap, output, "stereo_fusion", [
            "--workspace_path", dense, "--input_type", "geometric",
            "--StereoFusion.min_num_pixels", 1, "--StereoFusion.cache_size", 2,
            "--output_path", output / "fused.ply"])
        print(f"Experimental photo cloud: {output / 'fused.ply'}", flush=True)
