import 'dart:typed_data';
import 'package:flutter_test/flutter_test.dart';
import 'package:structura/ui/surface_rasterizer.dart';
import 'package:structura/ui/mesh_view.dart';
import 'package:structura/model/scan.dart';
import 'dart:ui' show Size;

void main() {
  test('photo UVs preserve atlas orientation and independent face materials',
      () {
    final atlas = PhotoTextureAtlas(
        2,
        2,
        Uint8List.fromList([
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
          255,
          255,
        ]));
    final clip = Float64List.fromList(
        [-1, 1, 0, 1, 1, 1, 0, 1, -1, -1, 0, 1, 1, -1, 0, 1]);
    final pixels = rasterizeProjectedSurface(
        clip, Uint8List(16), Uint32List.fromList([0, 1, 2, 1, 3, 2]), 100, 100,
        photoTexture: MeshPhotoTexture(
            Float32List.fromList([0, 0, 1, 0, 0, 1, 1, 0, 1, 1, 0, 1]),
            Uint32List.fromList([0, 0]),
            [atlas]));
    List<int> at(int x, int y) =>
        pixels.sublist((y * 100 + x) * 4, (y * 100 + x) * 4 + 4);
    expect(at(0, 0)[0], greaterThan(250));
    expect(at(99, 0)[1], greaterThan(250));
    expect(at(0, 99)[2], greaterThan(250));
    expect(at(99, 99).take(3), everyElement(greaterThan(250)));
  });

  test('photo UV interpolation respects perspective and near clipping', () {
    final atlas = PhotoTextureAtlas(
        2, 1, Uint8List.fromList([0, 0, 0, 255, 255, 255, 255, 255]));
    final clip =
        Float64List.fromList([-.8, -.8, 0, 1, 1.6, -1.6, 0, 2, 0, 1.6, 0, 2]);
    final pixels = rasterizeProjectedSurface(
        clip, Uint8List(12), Uint32List.fromList([0, 1, 2]), 100, 100,
        photoTexture: MeshPhotoTexture(Float32List.fromList([0, 0, 1, 0, 1, 0]),
            Uint32List.fromList([0]), [atlas]));
    // Equal screen weights would be ~170; the near black corner has more weight.
    expect(pixels[(63 * 100 + 50) * 4], inInclusiveRange(110, 145));
    final crossing =
        Float64List.fromList([-.8, -.8, -2, 1, .8, -.8, 0, 1, 0, .8, 0, 1]);
    final cropped = rasterizeProjectedSurface(
        crossing, Uint8List(12), Uint32List.fromList([0, 1, 2]), 100, 100,
        photoTexture: MeshPhotoTexture(Float32List.fromList([0, 0, 1, 0, 1, 0]),
            Uint32List.fromList([0]), [atlas]));
    expect(cropped.where((p) => p != 0).length, greaterThan(100));
  });

  test('settled surface uses display pixels; gesture work remains bounded', () {
    expect(surfaceRasterSize(const Size(400, 800), 3), (720, 1440));
    expect(surfaceRasterSize(const Size(400, 800), 3, interacting: true),
        (360, 720));
    expect(surfaceRasterSize(const Size(400, 800), 1), (400, 800));
  });

  test('recorded RGB is not darkened by an artificial orbit light', () {
    final mesh = MeshData(
      positions: Float32List.fromList([-.1, -.1, 0, .1, -.1, 0, 0, .1, 0]),
      indices: Uint32List.fromList([0, 1, 2]),
      normals: Float32List.fromList([1, 0, 0, 1, 0, 0, 1, 0, 0]),
      colors: Uint8List.fromList([
        for (var i = 0; i < 3; i++) ...[220, 100, 40, 255]
      ]),
    );
    for (final yaw in [0.0, .4]) {
      final pixels = rasterizeSurface(
          SurfaceFrameRequest(mesh, 80, 80, yaw, 0, 1, 0, 0, false));
      var drawn = 0;
      for (var i = 0; i < pixels.length; i += 4) {
        if (pixels[i + 3] == 0) continue;
        drawn++;
        expect(pixels.sublist(i, i + 4), [220, 100, 40, 255]);
      }
      expect(drawn, greaterThan(100));
    }
  });

  test('measured colour detail preserves small marks without filling holes',
      () {
    final clip =
        Float64List.fromList([-.8, -.8, 0, 1, .8, -.8, 0, 1, 0, .8, 0, 1]);
    final colors = Uint8List.fromList([
      for (var i = 0; i < 3; i++) ...[100, 100, 100, 255]
    ]);
    final indices = Uint32List.fromList([0, 1, 2]);
    final base = rasterizeProjectedSurface(clip, colors, indices, 100, 100);
    final detail = rasterizeProjectedSurface(clip, colors, indices, 100, 100,
        detailClip: Float64List.fromList([.01, -.01, 0, 1, .9, .9, 0, 1]),
        detailColours: Uint8List.fromList([255, 20, 0, 255, 0, 255, 0, 255]));
    final at = (50 * 100 + 50) * 4;
    expect(detail.sublist(at, at + 4), [255, 20, 0, 255]);
    expect(base.sublist(at, at + 4), [100, 100, 100, 255]);
    for (var i = 3; i < base.length; i += 4) expect(detail[i], base[i]);
  });

  test('foreground and rear samples cannot recolour a different surface', () {
    final clip =
        Float64List.fromList([-.8, -.8, 0, 1, .8, -.8, 0, 1, 0, .8, 0, 1]);
    final colors = Uint8List.fromList([
      for (var i = 0; i < 3; i++) ...[100, 100, 100, 255]
    ]);
    final indices = Uint32List.fromList([0, 1, 2]);
    final base = rasterizeProjectedSurface(clip, colors, indices, 100, 100);
    for (final distance in [.8, 1.1]) {
      final output = rasterizeProjectedSurface(clip, colors, indices, 100, 100,
          detailClip: Float64List.fromList([0, 0, 0, distance]),
          detailColours: Uint8List.fromList([255, 0, 0, 255]));
      expect(output, orderedEquals(base));
    }
  });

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
