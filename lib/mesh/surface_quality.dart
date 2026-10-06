import 'dart:math' as math;
import 'dart:typed_data';

import '../model/scan.dart';

/// Topology facts for the actual displayed/exported surface. These are not a
/// sensor accuracy estimate, a coverage certificate, or a clinical score.
class SurfaceAssessment {
  const SurfaceAssessment({
    required this.components,
    required this.largestAreaFraction,
    required this.boundaryEdges,
    required this.nonManifoldEdges,
    required this.invalidTriangles,
    required this.areaSquareMeters,
  });
  final int components, boundaryEdges, nonManifoldEdges, invalidTriangles;
  final double largestAreaFraction, areaSquareMeters;
}

/// Top-level entry point for compute(); keeps large scene meshes off the UI.
SurfaceAssessment assessSurface(MeshData mesh) {
  final n = mesh.vertexCount;
  final parent = Int32List(n);
  for (var i = 0; i < n; i++) {
    parent[i] = i;
  }
  int root(int v) {
    while (parent[v] != v) {
      parent[v] = parent[parent[v]];
      v = parent[v];
    }
    return v;
  }

  void join(int a, int b) {
    final ra = root(a), rb = root(b);
    if (ra != rb) parent[ra] = rb;
  }

  final edgeUses = <int, int>{};
  final areas = Float64List(mesh.triangleCount);
  var invalid = 0;
  double area = 0;
  for (var t = 0; t < mesh.triangleCount; t++) {
    final a = mesh.indices[t * 3],
        b = mesh.indices[t * 3 + 1],
        c = mesh.indices[t * 3 + 2];
    if (a >= n || b >= n || c >= n || a == b || b == c || a == c) {
      invalid++;
      continue;
    }
    final p = mesh.positions;
    final ux = p[b * 3] - p[a * 3],
        uy = p[b * 3 + 1] - p[a * 3 + 1],
        uz = p[b * 3 + 2] - p[a * 3 + 2];
    final vx = p[c * 3] - p[a * 3],
        vy = p[c * 3 + 1] - p[a * 3 + 1],
        vz = p[c * 3 + 2] - p[a * 3 + 2];
    final x = uy * vz - uz * vy, y = uz * vx - ux * vz, z = ux * vy - uy * vx;
    final triangleArea = .5 * math.sqrt(x * x + y * y + z * z);
    if (!triangleArea.isFinite || triangleArea <= 1e-14) {
      invalid++;
      continue;
    }
    areas[t] = triangleArea;
    area += triangleArea;
    join(a, b);
    join(b, c);
    for (final (u, v) in [(a, b), (b, c), (c, a)]) {
      final key = u < v ? u * n + v : v * n + u;
      edgeUses[key] = (edgeUses[key] ?? 0) + 1;
    }
  }
  final componentAreas = <int, double>{};
  for (var t = 0; t < areas.length; t++) {
    if (areas[t] == 0) continue;
    final r = root(mesh.indices[t * 3]);
    componentAreas[r] = (componentAreas[r] ?? 0) + areas[t];
  }
  return SurfaceAssessment(
    components: componentAreas.length,
    largestAreaFraction: area == 0
        ? 0
        : componentAreas.values.reduce(math.max) / area,
    boundaryEdges: edgeUses.values.where((n) => n == 1).length,
    nonManifoldEdges: edgeUses.values.where((n) => n > 2).length,
    invalidTriangles: invalid,
    areaSquareMeters: area,
  );
}
