import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:structura/capture/capture_channel.dart';
import 'package:structura/ui/photo_rebuild_screen.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('structura/capture');
  final deletions = <String>[];
  setUp(() {
    deletions.clear();
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
      switch (call.method) {
        case 'openMvsAvailable':
          return false;
        case 'listPhotoCaptures':
          return [
            {'id': 'scan_20990101_000002', 'frames': 12},
            {'id': 'scan_20990101_000001', 'frames': 8},
          ];
        case 'capturePreview':
          return null;
        case 'deleteSavedCapture':
          deletions.add((call.arguments as Map)['id'] as String);
          return null;
      }
      throw StateError('Unexpected call: ${call.method}');
    });
  });
  tearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, null);
  });

  testWidgets('cancel preserves scans; confirm deletes only the selected scan',
      (tester) async {
    await tester.pumpWidget(const MaterialApp(home: PhotoRebuildScreen()));
    await tester.pumpAndSettle();
    await tester.tap(find.text('حذف اسکن انتخاب‌شده'));
    await tester.pumpAndSettle();
    expect(find.textContaining('scan_20990101_000002\n\n'), findsOneWidget);
    await tester.tap(find.text('انصراف'));
    await tester.pumpAndSettle();
    expect(deletions, isEmpty);
    await tester.tap(find.text('حذف اسکن انتخاب‌شده'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('حذف اسکن'));
    await tester.pumpAndSettle();
    expect(deletions, ['scan_20990101_000002']);
    final dropdown = tester.widget<DropdownButton<PhotoCapture>>(
      find.byType(DropdownButton<PhotoCapture>),
    );
    expect(dropdown.items, hasLength(1));
    expect(
        find.text('scan_20990101_000001 · شیء ثابت · 8 عکس'), findsOneWidget);
    await tester.tap(find.text('حذف اسکن انتخاب‌شده'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('حذف اسکن'));
    await tester.pumpAndSettle();
    expect(deletions, ['scan_20990101_000002', 'scan_20990101_000001']);
    expect(
        find.text('اسکنی با حداقل سه عکس ذخیره‌شده پیدا نشد.'), findsOneWidget);
    expect(find.text('حذف اسکن انتخاب‌شده'), findsNothing);
  });
}
