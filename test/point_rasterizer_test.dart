import 'dart:typed_data';
import 'package:flutter_test/flutter_test.dart';
import 'package:structura/ui/surface_rasterizer.dart';

Float64List _projection() => Float64List.fromList([
      1,
      0,
      0,
      0,
      0,
      1,
      0,
      0,
      0,
      0,
      1,
      1,
      0,
      0,
      0,
      1,
    ]);

void main() {
  test('overlapping points show the nearest measured color in either order',
      () {
    for (final nearFirst in [true, false]) {
      final positions = Float32List.fromList(
          nearFirst ? [0, 0, 0, 0, 0, .5] : [0, 0, .5, 0, 0, 0],);
      final colors = Uint8List.fromList(nearFirst
          ? [255, 0, 0, 255, 0, 0, 255, 255]
          : [0, 0, 255, 255, 255, 0, 0, 255],);
      final result =
          rasterizeWorldPoints(positions, colors, _projection(), 20, 20, 0, 0);
      expect(result.sublist((10 * 20 + 10) * 4, (10 * 20 + 10) * 4 + 4),
          [255, 0, 0, 255],);
    }
  });
  test('offscreen, behind-camera and nonfinite points are skipped', () {
    final result = rasterizeWorldPoints(
        Float32List.fromList([10, 0, 0, 0, 0, -2, double.nan, 0, 0]),
        Uint8List(0),
        _projection(),
        20,
        20,
        0,
        0,);
    expect(result, everyElement(0));
  });
  test('a million-point cloud produces a fixed-size image', () {
    final positions = Float32List(1311826 * 3);
    final result = rasterizeWorldPoints(
        positions, Uint8List(0), _projection(), 100, 100, 0, 0,);
    expect(result.length, 100 * 100 * 4);
    expect(result.where((p) => p != 0).length, 16);
  });
}
