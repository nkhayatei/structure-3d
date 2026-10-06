import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:flutter_test/flutter_test.dart';
import 'package:structura/capture/capture_channel.dart';
import 'package:structura/export/gltf_exporter.dart';
import 'package:structura/mesh/scan_processor.dart';
import 'package:structura/model/scan.dart';

// Point this at photo_mesh.stm1 produced by PhotoReplayTest on the phone.
void main() {
  final fixture = Platform.environment['STRUCTURA_PHOTO_FIXTURE'];
  test('device photo surface retains geometry and colours through export',
      () async {
    final mesh = MeshCodec.decodeMesh(await File(fixture!).readAsBytes());
    expect(mesh.hasColors, isTrue);
    final reportFile = File('${File(fixture).parent.path}/photo_report.json');
    final report = reportFile.existsSync()
        ? jsonDecode(await reportFile.readAsString()) as Map<String, dynamic>
        : <String, dynamic>{};
    final selection = (report['selectionMeters'] as num?)?.toDouble() ?? .15;
    final voxel = (report['voxelSizeMeters'] as num?)?.toDouble() ?? .0025;
    final scan = await ScanProcessor.process(Scan(
      id: 'device-photo-replay',
      createdAt: DateTime(2026),
      quality: CaptureQuality.depthFromMotion,
      objectSizeMeters: selection,
      gravityAligned: true,
      reconstructionReport: report,
      mesh: mesh,
    ));
    final cleaned = scan.mesh;
    expect(cleaned.triangleCount, greaterThan(1000));
    expect(cleaned.triangleCount, lessThanOrEqualTo(120000));
    expect(cleaned.colors.length, cleaned.vertexCount * 4);
    expect(cleaned.normals.length, cleaned.vertexCount * 3);
    expect(cleaned.positions.every((v) => v.isFinite), isTrue);
    expect(cleaned.normals.every((v) => v.isFinite), isTrue);
    for (final index in cleaned.indices) {
      expect(index, lessThan(cleaned.vertexCount));
    }
    final bounds = cleaned.dimensions();
    expect(
        [bounds.x, bounds.y, bounds.z].every((v) => v <= selection + voxel * 2),
        isTrue);
    final built = GltfExporter.build(cleaned);
    final primitive = (built.json['meshes'] as List).first['primitives'][0];
    expect(primitive['attributes']['COLOR_0'], isNotNull);
    final glb = GltfExporter.encodeGlb(cleaned);
    expect(ByteData.sublistView(glb).getUint32(0, Endian.little), 0x46546c67);
    final gltf = jsonDecode(GltfExporter.encodeGltf(cleaned)) as Map;
    expect(gltf['asset']['version'], '2.0');
    // Retain a reviewable cleaned version beside this ignored real scan fixture.
    await File('$fixture.cleaned.glb').writeAsBytes(glb);
    // This verifies the data path, not surface coverage or physical accuracy.
  },
      skip: fixture == null
          ? 'Run an explicit device photo replay first.'
          : false);
}
