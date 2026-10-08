import 'dart:io';
import 'dart:typed_data';
import 'dart:ui' as ui;
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:structura/capture/capture_channel.dart';
import 'package:structura/mesh/scan_processor.dart';
import 'package:structura/export/export_service.dart';
import 'package:structura/export/exporters.dart';
import 'package:structura/export/gltf_exporter.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('structura/capture');
  test('finish and reopening preserve photo detail and exact native topology',
      () async {
    final directory = await Directory.systemTemp.createTemp('textured-finish');
    final mesh = ByteData(64)
      ..setUint32(0, MeshCodec.meshMagic, Endian.little)
      ..setUint32(4, 3, Endian.little)
      ..setUint32(8, 3, Endian.little);
    final positions = [0.0, 0.0, 0.0, .001, 0.0, 0.0, 0.0, .001, 0.0];
    for (var i = 0; i < positions.length; i++) {
      mesh.setFloat32(16 + i * 4, positions[i], Endian.little);
    }
    for (var i = 0; i < 3; i++) {
      mesh.setUint32(52 + i * 4, i, Endian.little);
    }
    final uv = ByteData(40)
      ..setUint32(0, 0x31565553, Endian.little)
      ..setUint32(4, 1, Endian.little)
      ..setUint32(8, 1, Endian.little);
    final recorder = ui.PictureRecorder();
    ui.Canvas(recorder).drawColor(const ui.Color(0xff2588dd), ui.BlendMode.src);
    final picture = recorder.endRecording();
    final image = await picture.toImage(2, 2);
    final png = (await image.toByteData(format: ui.ImageByteFormat.png))!
        .buffer
        .asUint8List();
    image.dispose();
    picture.dispose();
    await File('${directory.path}/atlas-0.png').writeAsBytes(png);
    await File('${directory.path}/photo_uv.suv1')
        .writeAsBytes(uv.buffer.asUint8List());
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(
        channel,
        (call) async => {
              'id': 'photo-object',
              'scanKind': 'object',
              'objectSizeMeters': .3,
              'mesh': mesh.buffer.asUint8List(),
              'textureDirectory': directory.path,
            });
    CaptureChannel.instance.simulate = false;
    try {
      final finished = await CaptureChannel.instance.finish();
      final textured = finished.mesh;
      expect(textured.photoTexture, isNotNull);
      expect(textured.photoTexture!.atlases.single.rgba.take(4),
          [37, 136, 221, 255]);
      final processed = await ScanProcessor.process(finished);
      expect(identical(processed.mesh, textured), isTrue);
      expect(
          identical(await ScanProcessor.reclean(textured), textured), isTrue);
      expect(processed.mesh.triangleCount,
          1); // Cleanup used to discard this valid small face.
      final reopened =
          await CaptureChannel.instance.loadSavedCapture('photo-object');
      expect(
          reopened.mesh.photoTexture!.faceUvs, textured.photoTexture!.faceUvs);
      expect(reopened.mesh.indices, textured.indices);
      final fullGlb = GltfExporter.encodeGlb(
          MeshCodec.decodeMesh(mesh.buffer.asUint8List()));
      await File('${directory.path}/textured.glb').writeAsBytes(fullGlb);
      const pathsChannel = MethodChannel('plugins.flutter.io/path_provider');
      messenger.setMockMethodCallHandler(
          pathsChannel, (_) async => directory.path);
      try {
        final exported =
            await ExportService().writeToFile(reopened, ExportFormat.glb);
        expect(await File(exported).readAsBytes(), fullGlb);
        await File('${directory.path}/textured.glb').delete();
        await expectLater(
            ExportService().writeToFile(reopened, ExportFormat.glb),
            throwsA(isA<ExportException>()));
      } finally {
        messenger.setMockMethodCallHandler(pathsChannel, null);
      }
      uv.setUint32(4, 2, Endian.little);
      await File('${directory.path}/photo_uv.suv1')
          .writeAsBytes(uv.buffer.asUint8List());
      await expectLater(
          CaptureChannel.instance.finish(), throwsFormatException);
    } finally {
      messenger.setMockMethodCallHandler(channel, null);
      await directory.delete(recursive: true);
    }
  });
}
