import 'dart:io';
import 'dart:typed_data';
import 'dart:ui' as ui;
import 'package:flutter/foundation.dart';
import '../model/scan.dart';
import '../processing/cancellation.dart';

/// Reads the independent on-phone result. No model/texture reconstruction here.
Future<void> attachOpenMvsTexture(
  Scan scan,
  String directory, {
  int previewMemoryBytes = 32 * 1024 * 1024,
  ProcessingCancellation? cancellation,
}) async {
  cancellation?.check();
  final bytes = await File('$directory/photo_uv.suv1').readAsBytes();
  final header = ByteData.sublistView(bytes);
  if (bytes.length < 12 || header.getUint32(0, Endian.little) != 0x31565553) {
    throw const FormatException('Invalid photo UV file');
  }
  final faces = header.getUint32(4, Endian.little);
  final atlasCount = header.getUint32(8, Endian.little);
  if (faces != scan.mesh.triangleCount ||
      atlasCount < 1 ||
      atlasCount > 128 ||
      bytes.length != 12 + faces * 28) {
    throw const FormatException('Photo texture topology mismatch');
  }
  final uvs = Float32List(faces * 6);
  for (var i = 0; i < uvs.length; i++) {
    uvs[i] = header.getFloat32(12 + i * 4, Endian.little);
  }
  final ids = Uint32List(faces);
  for (var i = 0; i < faces; i++) {
    ids[i] = header.getUint32(12 + uvs.lengthInBytes + i * 4, Endian.little);
  }
  final atlases = <PhotoTextureAtlas>[];
  final dimensions = <(int, int)>[];
  for (var i = 0; i < atlasCount; i++) {
    cancellation?.check();
    final file = await File('$directory/atlas-$i.png').open();
    try {
      final png = await file.read(24);
      const signature = [137, 80, 78, 71, 13, 10, 26, 10];
      if (png.length != 24 ||
          !List.generate(8, (j) => png[j] == signature[j]).every((v) => v) ||
          String.fromCharCodes(png.sublist(12, 16)) != 'IHDR') {
        throw const FormatException('Invalid photo atlas PNG');
      }
      final info = ByteData.sublistView(png);
      final width = info.getUint32(16), height = info.getUint32(20);
      if (width < 1 || height < 1 || width > 4096 || height > 4096) {
        throw const FormatException('Invalid photo atlas dimensions');
      }
      dimensions.add((width, height));
    } finally {
      await file.close();
    }
  }
  if (previewMemoryBytes < atlasCount * 4) {
    throw const FormatException('Photo preview memory budget is too small');
  }
  var divisor = 1;
  int previewBytes() => dimensions.fold(
        0,
        (sum, d) =>
            sum +
            ((d.$1 + divisor - 1) ~/ divisor) *
                ((d.$2 + divisor - 1) ~/ divisor) *
                4,
      );
  while (previewBytes() > previewMemoryBytes) {
    divisor *= 2;
  }
  debugPrint(
    'OpenMVS preview: $atlasCount atlases, divisor $divisor, ${previewBytes()} RGBA bytes',
  );
  var decodedBytes = 0;
  for (var i = 0; i < atlasCount; i++) {
    cancellation?.check();
    final codec = await ui.instantiateImageCodec(
      await File('$directory/atlas-$i.png').readAsBytes(),
      targetWidth: (dimensions[i].$1 + divisor - 1) ~/ divisor,
      targetHeight: (dimensions[i].$2 + divisor - 1) ~/ divisor,
    );
    try {
      final image = (await codec.getNextFrame()).image;
      try {
        cancellation?.check();
        decodedBytes += image.width * image.height * 4;
        if (decodedBytes > previewMemoryBytes) {
          throw const FormatException(
            'Photo atlas exceeds preview memory budget',
          );
        }
        final pixels =
            await image.toByteData(format: ui.ImageByteFormat.rawRgba);
        if (pixels == null) {
          throw const FormatException('Photo atlas decode failed');
        }
        atlases.add(
          PhotoTextureAtlas(
            image.width,
            image.height,
            pixels.buffer
                .asUint8List(pixels.offsetInBytes, pixels.lengthInBytes),
          ),
        );
      } finally {
        image.dispose();
      }
    } finally {
      codec.dispose();
    }
    if (i % 5 == 0 || i == atlasCount - 1) {
      debugPrint('OpenMVS preview decoded atlas ${i + 1}/$atlasCount');
    }
  }
  // Native UVs are in source-atlas pixels. Resize only the preview, preserving
  // pixel centres and the full-resolution PNG/GLB files on disk.
  for (var face = 0; face < faces; face++) {
    final id = ids[face];
    if (id >= atlasCount) throw const FormatException('Invalid photo atlas ID');
    final sx = atlases[id].width / dimensions[id].$1;
    final sy = atlases[id].height / dimensions[id].$2;
    for (var corner = 0; corner < 3; corner++) {
      final index = face * 6 + corner * 2;
      uvs[index] = (uvs[index] + .5) * sx - .5;
      uvs[index + 1] = (uvs[index + 1] + .5) * sy - .5;
    }
  }
  final m = scan.mesh;
  cancellation?.check();
  scan.mesh = MeshData(
    positions: m.positions,
    indices: m.indices,
    normals: m.normals,
    colors: m.colors,
    extractionTruncated: m.extractionTruncated,
    photoTexture: MeshPhotoTexture(uvs, ids, atlases,
        sourceGlbPath: '$directory/textured.glb'),
  );
}
