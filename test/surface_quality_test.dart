import 'dart:typed_data';

import 'package:flutter_test/flutter_test.dart';
import 'package:structura/mesh/surface_quality.dart';
import 'package:structura/model/scan.dart';

void main() {
  test(
    'closed tetrahedron has one surface and no open or nonmanifold edge',
    () {
      final mesh = MeshData(
        positions: Float32List.fromList([0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0, 1]),
        indices: Uint32List.fromList([0, 2, 1, 0, 1, 3, 0, 3, 2, 1, 2, 3]),
      );
      final result = assessSurface(mesh);
      expect(result.components, 1);
      expect(result.largestAreaFraction, 1);
      expect(result.boundaryEdges, 0);
      expect(result.nonManifoldEdges, 0);
    },
  );
  test(
    'open disconnected surfaces and invalid faces are reported separately',
    () {
      final mesh = MeshData(
        positions: Float32List.fromList([
          0,
          0,
          0,
          1,
          0,
          0,
          0,
          1,
          0,
          2,
          0,
          0,
          3,
          0,
          0,
          2,
          1,
          0,
        ]),
        indices: Uint32List.fromList([0, 1, 2, 3, 4, 5, 0, 0, 1, 0, 1, 99]),
      );
      final result = assessSurface(mesh);
      expect(result.components, 2);
      expect(result.largestAreaFraction, .5);
      expect(result.boundaryEdges, 6);
      expect(result.invalidTriangles, 2);
      expect(result.areaSquareMeters, 1);
    },
  );
}
