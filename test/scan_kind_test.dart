import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:structura/capture/capture_channel.dart';
import 'package:structura/mesh/scan_processor.dart';
import 'package:structura/model/scan_kind.dart';
import 'package:structura/model/head_scan_profile.dart';
import 'package:structura/ui/home_screen.dart';
import 'package:structura/ui/photo_rebuild_screen.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const method = MethodChannel('structura/capture');
  final calls = <MethodCall>[];
  final profile = HeadScanProfile(
      name: 'test child',
      dateOfBirth: DateTime(2025, 1, 1),
      capturedOn: DateTime(2026, 10, 5));
  setUp(() {
    CaptureChannel.instance.simulate = false;
    calls.clear();
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(
        const MethodChannel('flutter.baseflow.com/permissions/methods'),
        (_) async => 1);
    messenger.setMockMethodCallHandler(method, (call) async {
      calls.add(call);
      switch (call.method) {
        case 'openMvsAvailable':
          return false;
        case 'querySupport':
          return {
            'supported': true,
            'quality': 'lidar',
            'supportsHeadCapScanning': false
          };
        case 'listPhotoCaptures':
          return [
            {
              'id': 'scan_20990101_000001',
              'name': 'cap',
              'frames': 12,
              'scanKind': 'head',
              'planarSurfaces': true
            }
          ];
        case 'capturePreview':
          return null;
        case 'startRecording':
          return null;
        case 'loadSavedCapture':
          return {
            'id': 'cap',
            'scanKind': 'head',
            'quality': 'depthFromMotion',
            'headProfile': profile.toJson(),
            'objectSizeMeters': .3
          };
      }
      throw StateError(call.method);
    });
  });
  tearDown(() {
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(method, null);
    messenger.setMockMethodCallHandler(
        const MethodChannel('flutter.baseflow.com/permissions/methods'), null);
  });

  test('modes route independently and head disables planar completion',
      () async {
    for (final kind in ScanKind.values) {
      await CaptureChannel.instance.startRecording(
          kind: kind,
          planarSurfaces: true,
          objectSizeMeters: .3,
          headProfile: kind == ScanKind.head ? profile : null);
      final args = calls.last.arguments as Map;
      expect(args['scanKind'], kind.name);
      expect(args['planarSurfaces'], kind != ScanKind.head);
      expect(
          args['headProfile'], kind == ScanKind.head ? profile.toJson() : null);
      expect(
          args.containsKey('objectSizeMeters'), kind != ScanKind.environment);
    }
    final raw =
        await CaptureChannel.instance.loadSavedCapture('scan_20990101_000001');
    final cleaned = await ScanProcessor.process(raw);
    expect(cleaned.kind, ScanKind.head);
    expect(cleaned.objectSizeMeters, .3);
    expect(cleaned.headProfile?.name, profile.name);
    expect(cleaned.headProfile?.capturedOn, profile.capturedOn);
  });

  test(
      'arbitrary objects default to measured surfaces without planar completion',
      () async {
    await CaptureChannel.instance
        .startRecording(kind: ScanKind.object, objectSizeMeters: .25);
    expect((calls.last.arguments as Map)['planarSurfaces'], isFalse);
  });

  testWidgets(
      'unsupported head has its own disabled button; other modes stay enabled',
      (tester) async {
    await tester.pumpWidget(const MaterialApp(home: HomeScreen()));
    await tester.pumpAndSettle();
    final head = tester.widget<FilledButton>(
        find.widgetWithText(FilledButton, ScanKind.head.label));
    expect(head.onPressed, isNull);
    for (final kind in [ScanKind.environment, ScanKind.object]) {
      expect(
          tester
              .widget<FilledButton>(
                  find.widgetWithText(FilledButton, kind.label))
              .onPressed,
          isNotNull);
    }
    expect(tester.takeException(), isNull);
  });

  testWidgets(
      'saved head retains its type and cannot enable flat surface filling',
      (tester) async {
    await tester.pumpWidget(const MaterialApp(home: PhotoRebuildScreen()));
    await tester.pumpAndSettle();
    expect(find.byType(CheckboxListTile), findsNothing);
    final menu = tester.widget<DropdownButton<PhotoCapture>>(
        find.byType(DropdownButton<PhotoCapture>));
    expect(menu.value?.kind, ScanKind.head);
    expect(menu.value?.frames, 12);
  });
}
