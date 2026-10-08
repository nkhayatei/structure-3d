import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:structura/ui/photo_rebuild_screen.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('structura/capture');
  const events = EventChannel('structura/capture/events');
  const explanation = 'مرکز جسم از نماهای ثبت‌شده مشخص نشد؛ عکس‌ها محفوظ‌اند.';
  var openMvsAvailable = false;
  MethodCall? reconstruction;
  setUp(() {
    openMvsAvailable = false;
    reconstruction = null;
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockStreamHandler(events,
        MockStreamHandler.inline(onListen: (_, sink) => sink.endOfStream()));
    messenger.setMockMethodCallHandler(channel, (call) async {
      switch (call.method) {
        case 'openMvsAvailable':
          return openMvsAvailable;
        case 'listPhotoCaptures':
          return [
            {
              'id': 'scan_20990101_000001',
              'name': 'blue box',
              'frames': 124,
              'modelAvailable': true,
              'hasReconstruction': true,
              'originalModelAvailable': false,
            },
          ];
        case 'capturePreview':
          return null;
        case 'reconstructSavedCapture':
        case 'reconstructOpenMvs':
          reconstruction = call;
          throw PlatformException(
              code: 'reconstruction_failed', message: explanation);
      }
      throw StateError('Unexpected method: ${call.method}');
    });
  });
  tearDown(() {
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(channel, null);
    messenger.setMockStreamHandler(events, null);
  });
  testWidgets('a rebuild failure shows its explanation and retains the capture',
      (tester) async {
    await tester.pumpWidget(const MaterialApp(home: PhotoRebuildScreen()));
    await tester.pumpAndSettle();
    expect(find.text('نمایش آخرین مدل'), findsOneWidget);
    expect(find.text('نمایش مدل اولیه برای مقایسه'), findsNothing);
    await tester.ensureVisible(find.text('بازسازی روی گوشی'));
    await tester.runAsync(() async {
      await tester.tap(find.text('بازسازی روی گوشی'));
      // Let platform-stream listen/cancel futures finish outside FakeAsync.
      await Future<void>.delayed(const Duration(milliseconds: 20));
    });
    await tester.pumpAndSettle();
    expect(find.text(explanation), findsOneWidget);
    expect(find.textContaining('PlatformException'), findsNothing);
    expect(find.text('blue box · شیء ثابت · 124 عکس'), findsOneWidget);
    expect(find.text('بازسازی روی گوشی'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });
  testWidgets(
      'primary object rebuild uses full OpenMVS with the bounded depth budget',
      (tester) async {
    openMvsAvailable = true;
    await tester.pumpWidget(const MaterialApp(home: PhotoRebuildScreen()));
    await tester.pumpAndSettle();
    await tester.ensureVisible(find.text('بازسازی روی گوشی'));
    await tester.runAsync(() async {
      await tester.tap(find.text('بازسازی روی گوشی'));
      await Future<void>.delayed(const Duration(milliseconds: 20));
    });
    await tester.pumpAndSettle();
    expect(reconstruction?.method, 'reconstructOpenMvs');
    expect(reconstruction?.arguments['mobileSurface'], isFalse);
    expect(reconstruction?.arguments['maxResolution'], 640);
    expect(find.text(explanation), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });
}
