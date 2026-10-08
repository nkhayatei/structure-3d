import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:structura/ui/reconstruction_progress.dart';

void main() {
  test('native counts yield progress and malformed events stay unknown', () {
    expect(reconstructionFraction('dense:425:1000', 'dense'), .425);
    expect(reconstructionFraction('dense:1000:1000', 'dense'), 1);
    for (final event in [
      'dense',
      'dense:1',
      'dense:x:10',
      'dense:-1:10',
      'dense:11:10',
      'dense:0:0',
      'mesh:1:10',
      'dense:1:10:extra',
    ]) {
      expect(reconstructionFraction(event, 'dense'), isNull);
    }
  });
  testWidgets('shows n% without prematurely rounding to completion',
      (tester) async {
    Future<void> show(double? value) => tester.pumpWidget(
          MaterialApp(
            home: Scaffold(body: ReconstructionProgress(value: value)),
          ),
        );
    await show(.999);
    expect(find.text('99%'), findsOneWidget);
    expect(
      tester
          .widget<LinearProgressIndicator>(
            find.byType(LinearProgressIndicator),
          )
          .value,
      .999,
    );
    await show(1);
    expect(find.text('100%'), findsOneWidget);
    await show(null);
    expect(find.text('100%'), findsNothing);
    expect(
      tester
          .widget<LinearProgressIndicator>(
            find.byType(LinearProgressIndicator),
          )
          .value,
      isNull,
    );
  });
}
