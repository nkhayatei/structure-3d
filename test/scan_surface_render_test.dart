import 'dart:typed_data';
import 'dart:ui' as ui;
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:structura/model/scan.dart';
import 'package:structura/ui/mesh_view.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  test(
      'initial view follows recorded camera position and rejects invalid metadata',
      () {
    Scan scan(Map<String, dynamic> report) => Scan(
        id: 'bearing',
        createdAt: DateTime(2026),
        quality: CaptureQuality.unknown,
        reconstructionReport: report,
        mesh: MeshData(positions: Float32List(0), indices: Uint32List(0)));
    final orbit = initialSurfaceOrbit(scan({
      'center': [1, 0, 0],
      'previewCameraPosition': [0, 0, 0]
    }));
    expect(orbit.yaw, closeTo(-1.57079632679, 1e-8));
    expect(orbit.pitch, 0);
    expect(
        initialSurfaceOrbit(scan({
          'center': [1, 0, 0],
          'previewCameraPosition': [double.nan, 0, 0]
        })).yaw,
        .6);
  });
  testWidgets('interactive surface loads and survives orbit and disposal',
      (tester) async {
    final scan = Scan(
        id: 'interactive',
        createdAt: DateTime(2026),
        quality: CaptureQuality.unknown,
        mesh: MeshData(
            positions:
                Float32List.fromList([-.1, -.1, 0, .1, -.1, 0, 0, .1, 0]),
            indices: Uint32List.fromList([0, 1, 2])));
    await tester.pumpWidget(MaterialApp(
        home: Material(
            child: SizedBox(
                width: 200, height: 200, child: MeshView(scan: scan)))));
    for (var i = 0;
        i < 20 && find.byType(CircularProgressIndicator).evaluate().isNotEmpty;
        i++) {
      await tester.runAsync(
          () => Future<void>.delayed(const Duration(milliseconds: 30)));
      await tester.pump();
    }
    expect(find.byType(CircularProgressIndicator), findsNothing);
    expect(find.byType(CustomPaint), findsWidgets);
    await tester.drag(find.byType(MeshView), const Offset(35, 10));
    await tester.pump();
    await tester.pumpWidget(const SizedBox());
    await tester
        .runAsync(() => Future<void>.delayed(const Duration(milliseconds: 80)));
    await tester.pump();
    expect(tester.takeException(), isNull);
  });
  test('an open scanned surface renders with either triangle winding',
      () async {
    Future<int> renderedPixels(Uint32List indices) async {
      final scan = Scan(
          id: 'synthetic-plane',
          createdAt: DateTime(2026),
          quality: CaptureQuality.depthFromMotion,
          mesh: MeshData(
              positions: Float32List.fromList(
                  [-.1, -.1, 0, .1, -.1, 0, .1, .1, 0, -.1, .1, 0]),
              indices: indices));
      final png = await renderScanToPng(scan, size: const ui.Size(200, 200));
      final codec = await ui.instantiateImageCodec(png);
      final frame = await codec.getNextFrame();
      final pixels =
          (await frame.image.toByteData(format: ui.ImageByteFormat.rawRgba))!;
      var count = 0;
      // Exclude axes/labels near the edges; look for the actual surface.
      for (var y = 40; y < 160; y++)
        for (var x = 40; x < 160; x++) {
          final offset = (y * 200 + x) * 4;
          if (pixels.getUint8(offset) > 60 &&
              pixels.getUint8(offset + 1) > 60 &&
              pixels.getUint8(offset + 2) > 60) count++;
        }
      frame.image.dispose();
      codec.dispose();
      return count;
    }

    final front = await renderedPixels(Uint32List.fromList([0, 1, 2, 0, 2, 3]));
    final back = await renderedPixels(Uint32List.fromList([0, 2, 1, 0, 3, 2]));
    expect(front, greaterThan(2000));
    expect(back, greaterThan(2000));
    expect(front, back);
  });
  test(
      'surface rendering interpolates measured colours instead of flat patches',
      () async {
    final scan = Scan(
        id: 'synthetic-colours',
        createdAt: DateTime(2026),
        quality: CaptureQuality.unknown,
        mesh: MeshData(
            positions: Float32List.fromList([
              -.1,
              -.1,
              0,
              .1,
              -.1,
              0,
              .1,
              .1,
              0,
              -.1,
              .1,
              0,
            ]),
            indices: Uint32List.fromList([0, 1, 2, 0, 2, 3]),
            colors: Uint8List.fromList([
              255,
              0,
              0,
              255,
              0,
              255,
              0,
              255,
              0,
              0,
              255,
              255,
              255,
              255,
              0,
              255
            ])));
    final png = await renderScanToPng(scan, size: const ui.Size(200, 200));
    final codec = await ui.instantiateImageCodec(png);
    final frame = await codec.getNextFrame();
    final pixels =
        (await frame.image.toByteData(format: ui.ImageByteFormat.rawRgba))!;
    final colours = <int>{};
    for (var y = 65; y < 135; y++) {
      for (var x = 65; x < 135; x++) {
        final p = (y * 200 + x) * 4;
        if (pixels.getUint8(p) +
                pixels.getUint8(p + 1) +
                pixels.getUint8(p + 2) >
            80) {
          colours.add(pixels.getUint32(p));
        }
      }
    }
    frame.image.dispose();
    codec.dispose();
    expect(colours.length, greaterThan(200));
    expect(ShadeMode.heatmap.label, 'Height');
  });
}
