import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:structura/capture/capture_channel.dart';
import 'package:structura/ui/capture_guidance_panel.dart';

void main() {
  test('guidance rejects invalid numbers and expires without a safe indication',
      () {
    final guide = CaptureGuidance.fromMap({
      'distanceMeters': double.nan,
      'distanceReferenceMeters': .3,
      'distanceMinMeters': .264,
      'distanceMaxMeters': .336,
      'distanceState': 'good',
      'focusState': 'locked',
    });
    expect(guide.distanceMeters, isNull);
    expect(guide.state, 'waiting');
    expect(guide.expired.state, 'waiting');
    expect(guide.expired.referenceMeters, .3);
    expect(guide.expired.focusState, 'unknown');
    final event = CaptureEvent.fromMap({
      'type': 'guidance',
      'distanceMeters': .25,
      'distanceState': 'tooClose',
    });
    expect(event.guidance!.distanceMeters, .25);
    expect(CaptureEvent.fromMap({'type': 'progress'}).guidance, isNull);
  });
  for (final state in [
    'good',
    'tooClose',
    'tooFar',
    'waiting',
    'trackingLost',
    'targetLost',
  ]) {
    testWidgets('distance panel $state wraps at narrow width and large text',
        (tester) async {
      await tester.pumpWidget(
        MaterialApp(
          home: MediaQuery(
            data: const MediaQueryData(
              size: Size(360, 780),
              textScaler: TextScaler.linear(1.5),
            ),
            child: Scaffold(
              body: Align(
                alignment: Alignment.topLeft,
                child: SizedBox(
                  width: 288,
                  child: CaptureGuidancePanel(
                    recording: true,
                    guidance: CaptureGuidance(
                      distanceMeters: state == 'waiting' ? null : .3,
                      referenceMeters: .3,
                      minMeters: .264,
                      maxMeters: .336,
                      state: state,
                      focusState: 'locked',
                    ),
                  ),
                ),
              ),
            ),
          ),
        ),
      );
      expect(tester.takeException(), isNull);
      expect(find.textContaining('فوکوس قفل است'), findsOneWidget);
      if (['waiting', 'trackingLost', 'targetLost'].contains(state)) {
        expect(find.text('—'), findsOneWidget);
      } else {
        expect(find.text('30 cm'), findsOneWidget);
      }
    });
  }
}
