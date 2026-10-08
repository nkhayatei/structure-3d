import 'dart:async';
import 'dart:io';
import 'dart:typed_data';
import 'dart:ui' as ui;

import 'package:flutter_test/flutter_test.dart';
import 'package:structura/io/openmvs_texture.dart';
import 'package:structura/model/scan.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  test(
      'many photo atlases fit the preview budget without changing source files',
      () async {
    final directory = await Directory.systemTemp.createTemp('photo-atlas-test');
    try {
      final decoded = Completer<ui.Image>();
      ui.decodeImageFromPixels(
        Uint8List.fromList(List.generate(16, (i) => i % 4 == 3 ? 255 : 80)),
        2,
        2,
        ui.PixelFormat.rgba8888,
        decoded.complete,
      );
      final image = await decoded.future;
      final png = (await image.toByteData(format: ui.ImageByteFormat.png))!
          .buffer
          .asUint8List();
      image.dispose();
      for (var i = 0; i < 17; i++) {
        await File('${directory.path}/atlas-$i.png').writeAsBytes(png);
      }
      final data = ByteData(40)
        ..setUint32(0, 0x31565553, Endian.little)
        ..setUint32(4, 1, Endian.little)
        ..setUint32(8, 17, Endian.little)
        ..setUint32(36, 16, Endian.little);
      for (var i = 0; i < 6; i++) {
        data.setFloat32(12 + i * 4, i.isEven ? 0 : 1, Endian.little);
      }
      await File('${directory.path}/photo_uv.suv1')
          .writeAsBytes(data.buffer.asUint8List());
      final scan = Scan(
        id: 'atlas-budget',
        createdAt: DateTime(2026),
        quality: CaptureQuality.depthFromMotion,
        mesh: MeshData(
          positions: Float32List.fromList([0, 0, 0, 1, 0, 0, 0, 1, 0]),
          indices: Uint32List.fromList([0, 1, 2]),
        ),
      );
      await attachOpenMvsTexture(scan, directory.path, previewMemoryBytes: 68);
      final texture = scan.mesh.photoTexture!;
      expect(texture.atlases.length, 17);
      expect(
        texture.atlases.every((a) => a.width == 1 && a.height == 1),
        isTrue,
      );
      expect(texture.atlases.fold<int>(0, (n, a) => n + a.rgba.length), 68);
      expect(texture.faceUvs.take(2), [-.25, .25]);
      expect(texture.faceAtlases.single, 16);
      expect(await File('${directory.path}/atlas-16.png').readAsBytes(), png);
      expect(
        await File('${directory.path}/photo_uv.suv1').readAsBytes(),
        data.buffer.asUint8List(),
      );
    } finally {
      await directory.delete(recursive: true);
    }
  });
}
