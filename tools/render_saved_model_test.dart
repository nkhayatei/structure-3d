// flutter test tools/render_saved_model_test.dart --dart-define=MODEL_DIRS=dir1,dir2
// Reads already reconstructed models; performs no photo reconstruction.
import 'dart:convert';
import 'dart:io';
import 'dart:ui' as ui;
import 'package:flutter_test/flutter_test.dart';
import 'package:structura/capture/capture_channel.dart';
import 'package:structura/mesh/scan_processor.dart';
import 'package:structura/model/scan.dart';
import 'package:structura/model/scan_kind.dart';
import 'package:structura/ui/mesh_view.dart';
import 'package:structura/ui/surface_rasterizer.dart';
import 'package:structura/io/openmvs_texture.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  test('render supplied saved meshes with the production viewer', () async {
    const tag = String.fromEnvironment('RENDER_TAG');
    final suffix = tag.isEmpty ? '' : '-$tag';
    const paths = String.fromEnvironment('MODEL_DIRS');
    expect(
      paths,
      isNotEmpty,
      reason: 'Pass MODEL_DIRS; no models are inferred.',
    );
    for (final path in paths.split(',')) {
      final report =
          jsonDecode(File('$path/photo_report.json').readAsStringSync())
              as Map<String, dynamic>;
      var source = Directory(path);
      // Developer fusion comparisons are nested one level below a replay.
      for (var level = 0; level < 3; level++) {
        if (File('${source.path}/poses/trajectory.jsonl').existsSync()) break;
        source = source.parent;
      }
      final poses = File('${source.path}/poses/trajectory.jsonl');
      if (poses.existsSync()) {
        final first =
            jsonDecode(poses.readAsLinesSync().first) as Map<String, dynamic>;
        report['previewCameraPosition'] = [
          first['tx'],
          first['ty'],
          first['tz'],
        ];
      }
      var scan = Scan(
        id: path,
        createdAt: DateTime(2026),
        kind: ScanKind.object,
        quality: CaptureQuality.depthFromMotion,
        objectSizeMeters: (report['selectionMeters'] as num).toDouble(),
        reconstructionReport: report,
        mesh: MeshCodec.decodeMesh(
          File(
            File('$path/photo_mesh.stm1').existsSync()
                ? '$path/photo_mesh.stm1'
                : '$path/mesh.stm1',
          ).readAsBytesSync(),
        ),
        pointCloud: MeshCodec.decodeCloud(
          File(
            File('$path/photo_cloud.stc1').existsSync()
                ? '$path/photo_cloud.stc1'
                : '$path/cloud.stc1',
          ).readAsBytesSync(),
        ),
      );
      if (File('$path/photo_uv.suv1').existsSync()) {
        await attachOpenMvsTexture(scan, path);
      } else {
        scan = await ScanProcessor.process(scan);
      }
      final timer = Stopwatch()..start();
      final pixels = rasterizeSurface(
        SurfaceFrameRequest(
          scan.mesh,
          480,
          720,
          .6,
          .5,
          1,
          0,
          0,
          false,
          detailCloud: scan.pointCloud,
          detailTolerance: surfaceDetailTolerance(scan),
        ),
      );
      timer.stop();
      expect(pixels.where((v) => v != 0).length, greaterThan(1000));
      final stats = {
        'verticesAfterCleanup': scan.mesh.vertexCount,
        'trianglesAfterCleanup': scan.mesh.triangleCount,
        'desktopRasterMilliseconds': timer.elapsedMilliseconds,
        'mobilePerformanceMeasured': false,
      };
      for (final mode in [ShadeMode.solid, ShadeMode.points]) {
        final png = await renderScanToPng(
          scan,
          size: const ui.Size(900, 900),
          mode: mode,
        );
        File('$path/viewer-${mode.name}$suffix.png').writeAsBytesSync(png);
      }
      File('$path/viewer-analysis$suffix.json')
          .writeAsStringSync(jsonEncode(stats));
      // ignore: avoid_print
      print('$path: $stats');
    }
  });
}
