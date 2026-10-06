import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:structura/model/head_scan_profile.dart';
import 'package:structura/ui/head_profile_dialog.dart';

void main() {
  test(
      'age guidance is frozen at capture and does not infer physical measurement',
      () {
    final infant = HeadScanProfile(
        name: ' کودک ',
        dateOfBirth: DateTime(2026, 1, 1),
        capturedOn: DateTime(2026, 1, 1));
    expect(infant.ageDays, 0);
    expect(infant.referenceLowerCm, 31.7);
    expect(infant.referenceUpperCm, 36.9);
    expect(infant.measuredCircumferenceCm, isNull);
    expect(infant.name, 'کودک');
    final saved = HeadScanProfile.fromJson(infant.toJson());
    expect(saved.ageDays, 0);
    expect(saved.capturedOn, DateTime.utc(2026, 1, 1));
    final adult = HeadScanProfile(
        name: 'نمونه', dateOfBirth: DateTime(2000), capturedOn: DateTime(2026));
    expect(adult.referenceUpperCm, isNull);
    expect(adult.suggestedVolumeMeters, inInclusiveRange(.2, .4));
    final measured = HeadScanProfile(
        name: 'نمونه',
        dateOfBirth: DateTime(2026),
        capturedOn: DateTime(2026),
        measuredCircumferenceCm: 50);
    expect(measured.suggestedVolumeMeters,
        greaterThan(infant.suggestedVolumeMeters));
    expect(measured.referenceUpperCm,
        36.9); // Real measurement does not rewrite growth data.
  });
  test('future births and invalid circumference rejected', () {
    expect(
        () => HeadScanProfile(
            name: 'کودک',
            dateOfBirth: DateTime(2027),
            capturedOn: DateTime(2026)),
        throwsArgumentError);
    expect(
        () => HeadScanProfile(
            name: ' ', dateOfBirth: DateTime(2026), capturedOn: DateTime(2026)),
        throwsArgumentError);
    expect(
        () => HeadScanProfile(
            name: 'کودک',
            dateOfBirth: DateTime(2026),
            capturedOn: DateTime(2026),
            measuredCircumferenceCm: double.nan),
        throwsArgumentError);
  });
  testWidgets('head intake requires date and returns entered identity',
      (tester) async {
    HeadScanProfile? result;
    await tester.pumpWidget(MaterialApp(
        home: Builder(
            builder: (context) => Scaffold(
                body: TextButton(
                    onPressed: () async {
                      result = await showHeadProfileDialog(context);
                    },
                    child: const Text('head'))))));
    await tester.tap(find.text('head'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField).first, ' کودک ');
    await tester.tap(find.text('ادامهٔ اسکن سر'));
    await tester.pumpAndSettle();
    expect(find.text('تاریخ تولد را انتخاب کنید.'), findsOneWidget);
    expect(result, isNull);
    await tester.tap(find.text('انتخاب تاریخ تولد (میلادی)'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('OK'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField).last, '36.5');
    await tester.tap(find.text('ادامهٔ اسکن سر'));
    await tester.pumpAndSettle();
    expect(result?.name, 'کودک');
    expect(result?.ageDays, 0);
    expect(result?.measuredCircumferenceCm, 36.5);
  });
}
