import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:structura/capture/capture_channel.dart';
import 'package:structura/export/gltf_exporter.dart';
import 'package:structura/mesh/scan_processor.dart';
import 'package:structura/model/scan.dart';

// Generate this blob with test/native_mesher_test.cpp, then set
// STRUCTURA_NATIVE_FIXTURE to its path when running flutter test.
void main() {
  final fixture = Platform.environment['STRUCTURA_NATIVE_FIXTURE'];
  test('production native box survives channel decode, cleanup and export',
      () async {
    final raw = MeshCodec.decodeMesh(await File(fixture!).readAsBytes());
    expect(raw.triangleCount, greaterThan(1000));
    final scan = await ScanProcessor.process(Scan(
      id: 'native-box',
      createdAt: DateTime(2026),
      quality: CaptureQuality.depthFromMotion,
      mesh: raw,
    ));
    final mesh = scan.mesh;
    expect(mesh.triangleCount, greaterThan(1000));
    // The support plane spans 70 cm; the box is 30 cm tall.
    final dims = mesh.dimensions();
    expect(dims.x, closeTo(0.7, 0.06));
    expect(dims.y, closeTo(0.3, 0.06));
    expect(dims.z, closeTo(0.7, 0.06));
    for (var t = 0; t < mesh.indices.length; t += 3) {
      expect(mesh.indices[t], lessThan(mesh.vertexCount));
      expect(mesh.indices[t], isNot(mesh.indices[t + 1]));
      expect(mesh.indices[t + 1], isNot(mesh.indices[t + 2]));
      expect(mesh.indices[t], isNot(mesh.indices[t + 2]));
    }
    expect(GltfExporter.encodeGlb(mesh).length, greaterThan(1000));
  }, skip: fixture == null ? 'Generate the native mesher fixture first.' : false);
}
