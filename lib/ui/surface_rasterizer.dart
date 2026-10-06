import 'dart:math' as math;
import 'dart:typed_data';

import 'package:vector_math/vector_math_64.dart' as vm;
import '../model/scan.dart';
import 'camera_math.dart';

/// Serializable frame request; rasterization runs in a background isolate.
class SurfaceFrameRequest {
  SurfaceFrameRequest(this.mesh, this.width, this.height, this.yaw, this.pitch,
      this.zoom, this.panX, this.panY, this.heightColours);
  final MeshData mesh;
  final int width, height;
  final double yaw, pitch, zoom, panX, panY;
  final bool heightColours;
}

Uint8List rasterizeSurface(SurfaceFrameRequest request) {
  final m = request.mesh;
  final (minimum, maximum) = m.bounds();
  final center = (minimum + maximum) * .5;
  final radius = math.max(.001, (maximum - minimum).length * .5);
  const fov = math.pi / 4;
  final aspect = request.width / request.height;
  final distance =
      CameraMath.fitDistance(radius, fov, aspect) / request.zoom.clamp(.3, 6);
  final eye = center +
      vm.Vector3(
              math.cos(request.pitch) * math.sin(request.yaw),
              math.sin(request.pitch),
              math.cos(request.pitch) * math.cos(request.yaw)) *
          distance;
  final matrix = CameraMath.perspective(
          fov, aspect, distance * .01, distance * 4 + radius * 4)
      .multiplied(CameraMath.lookAt(eye, center, vm.Vector3(0, 1, 0)));
  final light = (eye - center).normalized();
  final normals = m.hasNormals ? m.normals : _normals(m);
  final projected = Float64List(m.vertexCount * 4);
  final colours = Uint8List(m.vertexCount * 4);
  final heightRange = math.max(1e-9, maximum.y - minimum.y);
  for (var i = 0; i < m.vertexCount; i++) {
    final clip = matrix.transform(vm.Vector4(
        m.positions[i * 3], m.positions[i * 3 + 1], m.positions[i * 3 + 2], 1));
    // Clip-space coordinates retain the near plane for triangle clipping.
    projected.setRange(i * 4, i * 4 + 4, [clip.x, clip.y, clip.z, clip.w]);
    final n =
        vm.Vector3(normals[i * 3], normals[i * 3 + 1], normals[i * 3 + 2]);
    final lighting =
        n.length < 1e-9 ? .8 : .55 + .45 * n.normalized().dot(light).abs();
    var r = 191, g = 199, b = 210;
    if (request.heightColours) {
      final hue = 4 *
          (1 -
              ((m.positions[i * 3 + 1] - minimum.y) / heightRange).clamp(0, 1));
      final x = (255 * (1 - (hue % 2 - 1).abs())).round();
      (r, g, b) = switch (hue.floor()) {
        0 => (255, x, 0),
        1 => (x, 255, 0),
        2 => (0, 255, x),
        3 => (0, x, 255),
        _ => (0, 0, 255),
      };
    } else if (m.hasColors) {
      r = m.colors[i * 4];
      g = m.colors[i * 4 + 1];
      b = m.colors[i * 4 + 2];
    }
    colours[i * 4] = (r * lighting).round();
    colours[i * 4 + 1] = (g * lighting).round();
    colours[i * 4 + 2] = (b * lighting).round();
    colours[i * 4 + 3] = 255;
  }
  return rasterizeProjectedSurface(
      projected, colours, m.indices, request.width, request.height,
      panX: request.panX, panY: request.panY);
}

Float32List _normals(MeshData mesh) {
  final normals = Float32List(mesh.positions.length);
  for (var t = 0; t < mesh.indices.length; t += 3) {
    final a = mesh.indices[t], b = mesh.indices[t + 1], c = mesh.indices[t + 2];
    vm.Vector3 point(int v) => vm.Vector3(mesh.positions[v * 3],
        mesh.positions[v * 3 + 1], mesh.positions[v * 3 + 2]);
    final n = (point(b) - point(a)).cross(point(c) - point(a));
    for (final v in [a, b, c]) {
      normals[v * 3] += n.x;
      normals[v * 3 + 1] += n.y;
      normals[v * 3 + 2] += n.z;
    }
  }
  return normals;
}

/// Per-pixel depth replaces centroid sorting: overlapping/intersecting faces
/// cannot paint through nearer geometry. Only supplied triangles are drawn.
/// Colours use perspective-correct interpolation; both windings are visible.
Uint8List rasterizeProjectedSurface(Float64List clip, Uint8List colours,
    Uint32List indices, int width, int height,
    {double panX = 0, double panY = 0}) {
  final pixels = Uint8List(width * height * 4);
  final depth = Float64List(width * height)
    ..fillRange(0, width * height, double.infinity);
  List<double> vertex(int i) => [
        clip[i * 4],
        clip[i * 4 + 1],
        clip[i * 4 + 2],
        clip[i * 4 + 3],
        colours[i * 4].toDouble(),
        colours[i * 4 + 1].toDouble(),
        colours[i * 4 + 2].toDouble()
      ];
  void triangle(List<double> a, List<double> b, List<double> c) {
    if (a[3] <= 0 || b[3] <= 0 || c[3] <= 0) return;
    final aw = 1 / a[3], bw = 1 / b[3], cw = 1 / c[3];
    final ax = (a[0] * aw * .5 + .5) * width + panX * width * .25;
    final ay = (.5 - a[1] * aw * .5) * height + panY * height * .25;
    final bx = (b[0] * bw * .5 + .5) * width + panX * width * .25;
    final by = (.5 - b[1] * bw * .5) * height + panY * height * .25;
    final cx = (c[0] * cw * .5 + .5) * width + panX * width * .25;
    final cy = (.5 - c[1] * cw * .5) * height + panY * height * .25;
    final area = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax);
    if (!area.isFinite || area.abs() < 1e-10) return;
    final left = math.max(0, math.min(ax, math.min(bx, cx)).floor());
    final right = math.min(width - 1, math.max(ax, math.max(bx, cx)).ceil());
    final top = math.max(0, math.min(ay, math.min(by, cy)).floor());
    final bottom = math.min(height - 1, math.max(ay, math.max(by, cy)).ceil());
    final az = a[2] * aw, bz = b[2] * bw, cz = c[2] * cw;
    for (var y = top; y <= bottom; y++)
      for (var x = left; x <= right; x++) {
        final px = x + .5, py = y + .5;
        final u = ((bx - px) * (cy - py) - (by - py) * (cx - px)) / area;
        final v = ((cx - px) * (ay - py) - (cy - py) * (ax - px)) / area;
        final w = 1 - u - v;
        if (u < -1e-9 || v < -1e-9 || w < -1e-9) continue;
        final z = u * az + v * bz + w * cz, index = y * width + x;
        if (z < -1 || z > 1 || z >= depth[index]) continue;
        depth[index] = z;
        final reciprocal = u * aw + v * bw + w * cw;
        for (var channel = 0; channel < 3; channel++) {
          pixels[index * 4 + channel] = ((u * a[4 + channel] * aw +
                      v * b[4 + channel] * bw +
                      w * c[4 + channel] * cw) /
                  reciprocal)
              .round()
              .clamp(0, 255);
        }
        pixels[index * 4 + 3] = 255;
      }
  }

  for (var t = 0; t < indices.length; t += 3) {
    final vertices = [
      vertex(indices[t]),
      vertex(indices[t + 1]),
      vertex(indices[t + 2])
    ];
    // Sutherland-Hodgman near clipping, including colour attributes.
    final clipped = <List<double>>[];
    for (var i = 0; i < 3; i++) {
      final a = vertices[i], b = vertices[(i + 1) % 3];
      final da = a[2] + a[3], db = b[2] + b[3];
      if (da >= 0) clipped.add(a);
      if ((da >= 0) != (db >= 0)) {
        final f = da / (da - db);
        clipped.add(List.generate(7, (j) => a[j] + f * (b[j] - a[j])));
      }
    }
    for (var i = 1; i + 1 < clipped.length; i++)
      triangle(clipped[0], clipped[i], clipped[i + 1]);
  }
  return pixels;
}
