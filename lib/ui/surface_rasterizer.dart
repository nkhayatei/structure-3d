import 'dart:math' as math;
import 'dart:typed_data';

import 'package:vector_math/vector_math_64.dart' as vm;
import '../model/scan.dart';
import 'camera_math.dart';

/// Serializable frame request; rasterization runs in a background isolate.
class SurfaceFrameRequest {
  SurfaceFrameRequest(
    this.mesh,
    this.width,
    this.height,
    this.yaw,
    this.pitch,
    this.zoom,
    this.panX,
    this.panY,
    this.heightColours, {
    this.detailCloud,
    this.detailTolerance = .002,
    this.pointsOnly = false,
  });
  final MeshData mesh;
  final int width, height;
  final double yaw, pitch, zoom, panX, panY;
  final bool heightColours;
  final PointCloud? detailCloud;
  final double detailTolerance;
  final bool pointsOnly;
}

Uint8List rasterizeSurface(SurfaceFrameRequest request) {
  final m = request.mesh;
  var (minimum, maximum) = m.bounds();
  if (m.isEmpty && request.detailCloud != null) {
    final points = request.detailCloud!.positions;
    minimum = vm.Vector3.all(double.infinity);
    maximum = vm.Vector3.all(double.negativeInfinity);
    for (var i = 0; i < points.length; i += 3) {
      for (var axis = 0; axis < 3; axis++) {
        minimum[axis] = math.min(minimum[axis], points[i + axis]);
        maximum[axis] = math.max(maximum[axis], points[i + axis]);
      }
    }
  }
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
            math.cos(request.pitch) * math.cos(request.yaw),
          ) *
          distance;
  final matrix = CameraMath.perspective(
    fov,
    aspect,
    distance * .01,
    distance * 4 + radius * 4,
  ).multiplied(CameraMath.lookAt(eye, center, vm.Vector3(0, 1, 0)));
  if (request.pointsOnly) {
    final cloud = request.detailCloud;
    return rasterizeWorldPoints(
      cloud?.positions ?? m.positions,
      cloud?.colors ?? m.colors,
      matrix.storage,
      request.width,
      request.height,
      request.panX,
      request.panY,
      heightColours: request.heightColours,
      minimumY: minimum.y,
      maximumY: maximum.y,
    );
  }
  final light = (eye - center).normalized();
  // Photographs already contain illumination. Lighting them again muddies the
  // colour and changes it as the viewer orbits. Shade only analytical/grey views.
  final photographic =
      (m.hasColors || m.photoTexture != null) && !request.heightColours;
  final normals =
      photographic ? Float32List(0) : (m.hasNormals ? m.normals : _normals(m));
  final projected = Float64List(m.vertexCount * 4);
  final colours = Uint8List(m.vertexCount * 4);
  final heightRange = math.max(1e-9, maximum.y - minimum.y);
  for (var i = 0; i < m.vertexCount; i++) {
    final clip = matrix.transform(
      vm.Vector4(
        m.positions[i * 3],
        m.positions[i * 3 + 1],
        m.positions[i * 3 + 2],
        1,
      ),
    );
    // Clip-space coordinates retain the near plane for triangle clipping.
    projected.setRange(i * 4, i * 4 + 4, [clip.x, clip.y, clip.z, clip.w]);
    var lighting = 1.0;
    if (!photographic) {
      final n =
          vm.Vector3(normals[i * 3], normals[i * 3 + 1], normals[i * 3 + 2]);
      lighting =
          n.length < 1e-9 ? .8 : .55 + .45 * n.normalized().dot(light).abs();
    }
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
  final cloud = request.heightColours || m.photoTexture != null
      ? null
      : request.detailCloud;
  Float64List? detailClip;
  Uint8List? detailColours;
  if (cloud != null &&
      !cloud.isEmpty &&
      cloud.colors.length == cloud.count * 4) {
    // Bound isolate payload/work on large environment scans. Keep measured RGB,
    // not an average over triangles; unsupported regions remain the base mesh.
    final stride = math.max(1, (cloud.count / 350000).ceil());
    final count = (cloud.count / stride).ceil();
    detailClip = Float64List(count * 4);
    detailColours = Uint8List(count * 4);
    for (var j = 0, i = 0; i < cloud.count; i += stride, j++) {
      if (cloud.confidence.length == cloud.count &&
          (!cloud.confidence[i].isFinite || cloud.confidence[i] < .5)) {
        continue;
      }
      final clip = matrix.transform(
        vm.Vector4(
          cloud.positions[i * 3],
          cloud.positions[i * 3 + 1],
          cloud.positions[i * 3 + 2],
          1,
        ),
      );
      detailClip.setRange(j * 4, j * 4 + 4, [clip.x, clip.y, clip.z, clip.w]);
      detailColours.setRange(j * 4, j * 4 + 4, cloud.colors, i * 4);
    }
  }
  return rasterizeProjectedSurface(
    projected,
    colours,
    m.indices,
    request.width,
    request.height,
    photoTexture: request.heightColours ? null : m.photoTexture,
    panX: request.panX,
    panY: request.panY,
    detailClip: detailClip,
    detailColours: detailColours,
    detailTolerance: request.detailTolerance,
  );
}

/// A point cloud becomes one bounded RGBA frame. Recording millions of Canvas
/// drawRect commands can exhaust the mobile GPU/display-list heap.
Uint8List rasterizeWorldPoints(
  Float32List positions,
  Uint8List colors,
  Float64List matrix,
  int width,
  int height,
  double panX,
  double panY, {
  bool heightColours = false,
  double minimumY = 0,
  double maximumY = 1,
}) {
  final pixels = Uint8List(width * height * 4);
  final depth = Float32List(width * height)
    ..fillRange(0, width * height, double.infinity);
  final colored = colors.length == positions.length ~/ 3 * 4;
  for (var i = 0; i < positions.length; i += 3) {
    final x = positions[i], y = positions[i + 1], z = positions[i + 2];
    final w = matrix[3] * x + matrix[7] * y + matrix[11] * z + matrix[15];
    if (!w.isFinite || w <= 0) continue;
    final clipZ = matrix[2] * x + matrix[6] * y + matrix[10] * z + matrix[14];
    if (clipZ < -w || clipZ > w) continue;
    final sx =
        ((matrix[0] * x + matrix[4] * y + matrix[8] * z + matrix[12]) / w * .5 +
                    .5) *
                width +
            panX * width * .25;
    final sy = (.5 -
                (matrix[1] * x + matrix[5] * y + matrix[9] * z + matrix[13]) /
                    w *
                    .5) *
            height +
        panY * height * .25;
    if (!sx.isFinite ||
        !sy.isFinite ||
        sx < -1 ||
        sy < -1 ||
        sx >= width ||
        sy >= height) {
      continue;
    }
    final left = sx.floor(), top = sy.floor(), color = i ~/ 3 * 4;
    for (var py = math.max(0, top); py <= math.min(height - 1, top + 1); py++) {
      for (var px = math.max(0, left);
          px <= math.min(width - 1, left + 1);
          px++) {
        final index = py * width + px;
        if (w >= depth[index]) continue;
        depth[index] = w;
        var r = colored ? colors[color] : 76;
        var g = colored ? colors[color + 1] : 194;
        var b = colored ? colors[color + 2] : 255;
        if (heightColours) {
          final hue = 4 *
              (1 -
                  ((y - minimumY) / math.max(1e-9, maximumY - minimumY))
                      .clamp(0, 1));
          final channel = (255 * (1 - (hue % 2 - 1).abs())).round();
          (r, g, b) = switch (hue.floor()) {
            0 => (255, channel, 0),
            1 => (channel, 255, 0),
            2 => (0, 255, channel),
            3 => (0, channel, 255),
            _ => (0, 0, 255),
          };
        }
        pixels[index * 4] = r;
        pixels[index * 4 + 1] = g;
        pixels[index * 4 + 2] = b;
        pixels[index * 4 + 3] = 255;
      }
    }
  }
  return pixels;
}

Float32List _normals(MeshData mesh) {
  final normals = Float32List(mesh.positions.length);
  for (var t = 0; t < mesh.indices.length; t += 3) {
    final a = mesh.indices[t], b = mesh.indices[t + 1], c = mesh.indices[t + 2];
    vm.Vector3 point(int v) => vm.Vector3(
          mesh.positions[v * 3],
          mesh.positions[v * 3 + 1],
          mesh.positions[v * 3 + 2],
        );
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
Uint8List rasterizeProjectedSurface(
  Float64List clip,
  Uint8List colours,
  Uint32List indices,
  int width,
  int height, {
  double panX = 0,
  double panY = 0,
  Float64List? detailClip,
  Uint8List? detailColours,
  MeshPhotoTexture? photoTexture,
  double detailTolerance = .002,
}) {
  if (photoTexture != null &&
      photoTexture.faceAtlases.length * 3 != indices.length) {
    throw ArgumentError('Photo UV topology does not match mesh faces');
  }
  final pixels = Uint8List(width * height * 4);
  final depth = Float64List(width * height)
    ..fillRange(0, width * height, double.infinity);
  // Perspective clip w is camera-space depth in metres. Keep it separately
  // from NDC depth to test measured colour against the actual visible surface.
  final surfaceDistance =
      detailClip == null ? null : Float32List(width * height);
  List<double> vertex(int i) => [
        clip[i * 4],
        clip[i * 4 + 1],
        clip[i * 4 + 2],
        clip[i * 4 + 3],
        colours[i * 4].toDouble(),
        colours[i * 4 + 1].toDouble(),
        colours[i * 4 + 2].toDouble(),
      ];
  void triangle(
    List<double> a,
    List<double> b,
    List<double> c,
    PhotoTextureAtlas? atlas,
  ) {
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
    for (var y = top; y <= bottom; y++) {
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
        if (surfaceDistance != null) surfaceDistance[index] = 1 / reciprocal;
        double tx = 0, ty = 0;
        if (atlas != null) {
          tx = ((u * a[7] * aw + v * b[7] * bw + w * c[7] * cw) / reciprocal)
              .clamp(0, atlas.width - 1)
              .toDouble();
          ty = ((u * a[8] * aw + v * b[8] * bw + w * c[8] * cw) / reciprocal)
              .clamp(0, atlas.height - 1)
              .toDouble();
        }
        for (var channel = 0; channel < 3; channel++) {
          if (atlas != null) {
            final x0 = tx.floor(), y0 = ty.floor();
            final x1 = math.min(x0 + 1, atlas.width - 1),
                y1 = math.min(y0 + 1, atlas.height - 1);
            final fx = tx - x0, fy = ty - y0;
            int sample(int x, int y) =>
                atlas.rgba[(y * atlas.width + x) * 4 + channel];
            pixels[index * 4 + channel] =
                ((1 - fy) * ((1 - fx) * sample(x0, y0) + fx * sample(x1, y0)) +
                        fy * ((1 - fx) * sample(x0, y1) + fx * sample(x1, y1)))
                    .round()
                    .clamp(0, 255);
          } else {
            pixels[index * 4 + channel] = ((u * a[4 + channel] * aw +
                        v * b[4 + channel] * bw +
                        w * c[4 + channel] * cw) /
                    reciprocal)
                .round()
                .clamp(0, 255);
          }
        }
        pixels[index * 4 + 3] = 255;
      }
    }
  }

  for (var t = 0; t < indices.length; t += 3) {
    final vertices = [
      vertex(indices[t]),
      vertex(indices[t + 1]),
      vertex(indices[t + 2]),
    ];
    PhotoTextureAtlas? atlas;
    if (photoTexture != null) {
      atlas = photoTexture.atlases[photoTexture.faceAtlases[t ~/ 3]];
      for (var corner = 0; corner < 3; corner++) {
        vertices[corner].add(photoTexture.faceUvs[t * 2 + corner * 2]);
        vertices[corner].add(photoTexture.faceUvs[t * 2 + corner * 2 + 1]);
      }
    }
    // Sutherland-Hodgman near clipping, including colour attributes.
    final clipped = <List<double>>[];
    for (var i = 0; i < 3; i++) {
      final a = vertices[i], b = vertices[(i + 1) % 3];
      final da = a[2] + a[3], db = b[2] + b[3];
      if (da >= 0) clipped.add(a);
      if ((da >= 0) != (db >= 0)) {
        final f = da / (da - db);
        clipped.add(List.generate(a.length, (j) => a[j] + f * (b[j] - a[j])));
      }
    }
    for (var i = 1; i + 1 < clipped.length; i++) {
      triangle(clipped[0], clipped[i], clipped[i + 1], atlas);
    }
  }
  if (detailClip != null && detailColours != null && detailTolerance > 0) {
    final scores = Float32List(width * height)
      ..fillRange(0, width * height, double.infinity);
    const radius = 1.25;
    for (var i = 0; i + 3 < detailClip.length; i += 4) {
      final d = detailClip[i + 3];
      if (!d.isFinite || d <= 0 || i + 3 >= detailColours.length) continue;
      final z = detailClip[i + 2] / d;
      if (!z.isFinite || z < -1 || z > 1) continue;
      final x = (detailClip[i] / d * .5 + .5) * width + panX * width * .25;
      final y =
          (.5 - detailClip[i + 1] / d * .5) * height + panY * height * .25;
      if (!x.isFinite ||
          !y.isFinite ||
          x < -radius ||
          y < -radius ||
          x > width + radius ||
          y > height + radius) {
        continue;
      }
      for (var py = math.max(0, (y - radius).floor());
          py <= math.min(height - 1, (y + radius).ceil());
          py++) {
        for (var px = math.max(0, (x - radius).floor());
            px <= math.min(width - 1, (x + radius).ceil());
            px++) {
          final index = py * width + px;
          if (pixels[index * 4 + 3] == 0) continue; // never fill a mesh hole
          final gap = (surfaceDistance![index] - d).abs();
          if (gap > detailTolerance) continue; // never colour through a surface
          final dx = px + .5 - x, dy = py + .5 - y;
          final footprint = (dx * dx + dy * dy) / (radius * radius);
          if (footprint > 1) continue;
          final score = footprint + gap / detailTolerance;
          if (score >= scores[index]) continue;
          scores[index] = score;
          for (var c = 0; c < 3; c++) {
            pixels[index * 4 + c] = detailColours[i + c];
          }
        }
      }
    }
  }
  return pixels;
}
