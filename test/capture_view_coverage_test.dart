import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:structura/capture/capture_channel.dart';
import 'package:structura/ui/capture_screen.dart';

void main() {
  test('older/native progress can omit the optional bearing fields', () {
    final legacy = CaptureEvent.fromMap({'keyframes': 79});
    expect(legacy.viewSectors, isNull);
    expect(legacy.largestViewGapDegrees, isNull);
    final current = CaptureEvent.fromMap({
      'keyframes': 79,
      'viewSectors': 9,
      'largestViewGapDegrees': 108.2,
    });
    expect(current.viewSectors, 9);
    expect(current.largestViewGapDegrees, 108.2);
  });
  testWidgets('bearing guidance wraps beside controls on a narrow screen',
      (tester) async {
    await tester.pumpWidget(const MaterialApp(
        home: Scaffold(
            body: Align(
      alignment: Alignment.topLeft,
      child: SizedBox(
          width: 240,
          child: Row(children: [
            Icon(Icons.flash_on),
            Flexible(
                child: CaptureCoverageChip(
                    coverage: 0,
                    verts: 20000,
                    depthFps: 0,
                    keyframes: 79,
                    photos: true,
                    simulated: false,
                    viewSectors: 9,
                    largestViewGapDegrees: 108.2)),
          ])),
    ))));
    expect(find.textContaining('108°'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });
}
