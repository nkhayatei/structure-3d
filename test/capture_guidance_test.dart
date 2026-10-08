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
    'surfaceUncertain',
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
      if (state == 'waiting' ||
          state == 'surfaceUncertain' ||
          state == 'targetLost') {
        expect(find.text('فاصله نامشخص؛ ثبت عکس ادامه دارد'), findsOneWidget);
      }
      expect(find.text('فوکوس قفل است'), findsOneWidget);
      expect(tester.widget<Text>(find.text('فوکوس قفل است')).style!.color,
          Colors.greenAccent);
      expect(
          find.byKey(const ValueKey('capture-distance-scale')), findsOneWidget);
      final panel = tester.widget<Container>(
        find
            .descendant(
              of: find.byType(CaptureGuidancePanel),
              matching: find.byType(Container),
            )
            .first,
      );
      final border = (panel.decoration! as BoxDecoration).border! as Border;
      if (state == 'good') {
        expect(border.top.color, Colors.greenAccent);
        expect(
          tester.widget<Text>(find.text('30 cm')).style!.color,
          Colors.greenAccent,
        );
      } else if (state == 'trackingLost') {
        expect(border.top.color, Colors.redAccent);
        expect(
          tester.widget<Text>(find.text('—')).style!.color,
          Colors.redAccent,
        );
      } else if (state == 'targetLost' || state == 'surfaceUncertain') {
        expect(border.top.color, Colors.white70);
        expect(find.text('فاصله نامشخص؛ ثبت عکس ادامه دارد'), findsOneWidget);
        expect(find.textContaining('نشانگر'), findsNothing);
      }
      if (['waiting', 'trackingLost', 'targetLost', 'surfaceUncertain']
          .contains(state)) {
        expect(find.text('—'), findsOneWidget);
      } else {
        expect(find.text('30 cm'), findsOneWidget);
      }
    });
  }
}
