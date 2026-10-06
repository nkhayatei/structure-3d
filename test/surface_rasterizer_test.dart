import 'dart:typed_data';
import 'package:flutter_test/flutter_test.dart';
import 'package:structura/ui/surface_rasterizer.dart';

void main() {
  test('intersecting faces occlude per pixel regardless of triangle order', () {
    final clip = Float64List.fromList([
      -.8,
      -.8,
      -.8,
      1,
      .8,
      -.8,
      .8,
      1,
      0,
      .8,
      .8,
      1,
      -.8,
      -.8,
      0,
      1,
      .8,
      -.8,
      0,
      1,
      0,
      .8,
      0,
      1,
    ]);
    final colours = Uint8List.fromList([
      for (var i = 0; i < 3; i++) ...[255, 0, 0, 255],
      for (var i = 0; i < 3; i++) ...[0, 0, 255, 255],
    ]);
    for (final order in [
      [0, 1, 2, 3, 4, 5],
      [3, 4, 5, 0, 1, 2],
      [2, 1, 0, 5, 4, 3]
    ]) {
      final pixels = rasterizeProjectedSurface(
          clip, colours, Uint32List.fromList(order), 100, 100);
      final left = (75 * 100 + 25) * 4, right = (75 * 100 + 75) * 4;
      expect(pixels.sublist(left, left + 4), [255, 0, 0, 255]);
      expect(pixels.sublist(right, right + 4), [0, 0, 255, 255]);
      expect(pixels[3], 0); // unmeasured area remains transparent
    }
  });

  test('triangles crossing the near plane are clipped instead of disappearing',
      () {
    final pixels = rasterizeProjectedSurface(
        Float64List.fromList([-.8, -.8, -2, 1, .8, -.8, 0, 1, 0, .8, 0, 1]),
        Uint8List.fromList(
            [255, 255, 255, 255, 255, 255, 255, 255, 255, 255, 255, 255]),
        Uint32List.fromList([0, 1, 2]),
        100,
        100);
    expect(pixels[(80 * 100 + 15) * 4 + 3], 0);
    expect(pixels[(60 * 100 + 55) * 4 + 3], 255);
  });

  test('colour interpolation accounts for perspective depth', () {
    final clip =
        Float64List.fromList([-.8, -.8, 0, 1, 1.6, -1.6, 0, 2, 0, 1.6, 0, 2]);
    final pixels = rasterizeProjectedSurface(
        clip,
        Uint8List.fromList([255, 0, 0, 255, 0, 0, 255, 255, 0, 0, 255, 255]),
        Uint32List.fromList([0, 1, 2]),
        100,
        100);
    final p = (63 * 100 + 50) * 4;
    // At roughly equal screen weights the closer red vertex contributes more.
    expect(pixels[p], greaterThan(120));
    expect(pixels[p + 3], 255);
  });
}
