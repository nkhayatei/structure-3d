import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:structura/main.dart';
import 'package:structura/model/scan_kind.dart';

void main() {
  testWidgets('app opens with all three scan modes and saved captures',
      (tester) async {
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    const capture = MethodChannel('structura/capture');
    const permission =
        MethodChannel('flutter.baseflow.com/permissions/methods');
    messenger.setMockMethodCallHandler(permission, (_) async => 1);
    messenger.setMockMethodCallHandler(capture, (call) async {
      if (call.method != 'querySupport') throw StateError(call.method);
      return {
        'supported': true,
        'quality': 'depthFromMotion',
        'supportsHeadCapScanning': true,
        'supportsPhotoReconstruction': true
      };
    });
    try {
      await tester.pumpWidget(const StructuraApp());
      await tester.pumpAndSettle();
      expect(find.text('Structura'), findsOneWidget);
      for (final kind in ScanKind.values) {
        final button = tester.widget<FilledButton>(
            find.widgetWithText(FilledButton, kind.label));
        expect(button.onPressed, isNotNull);
      }
      expect(find.text('بازسازی اسکن ذخیره‌شده'), findsOneWidget);
      expect(tester.takeException(), isNull);
    } finally {
      messenger.setMockMethodCallHandler(capture, null);
      messenger.setMockMethodCallHandler(permission, null);
    }
  });
}
