import 'dart:async';
import 'dart:io' show Platform;

import 'package:flutter/foundation.dart';
import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter/services.dart';

/// Native AR camera surface (ARCore on Android, ARKit on iOS).
///
/// Hosted as a platform view so the OS camera feed renders under the Flutter
/// capture HUD. Simulated captures skip this and keep a dark placeholder.
class ArCameraView extends StatelessWidget {
  const ArCameraView({
    super.key,
    this.onCreated,
    this.placeholder = false,
  });

  /// Fired once the native view is attached — call [CaptureChannel.start] after.
  final VoidCallback? onCreated;

  /// When true (simulate mode / unsupported platform), show a dark stand-in.
  final bool placeholder;

  static const viewType = 'structura/ar_camera';

  @override
  Widget build(BuildContext context) {
    if (placeholder || kIsWeb) {
      return const _DarkPlaceholder();
    }
    if (Platform.isAndroid) {
      // Hybrid composition (initExpensiveAndroidView) is required for a
      // GLSurfaceView camera feed — Virtual Display often renders black.
      return PlatformViewLink(
        viewType: viewType,
        surfaceFactory: (context, controller) {
          return AndroidViewSurface(
            controller: controller as AndroidViewController,
            gestureRecognizers: const <Factory<OneSequenceGestureRecognizer>>{},
            hitTestBehavior: PlatformViewHitTestBehavior.transparent,
          );
        },
        onCreatePlatformView: (params) {
          final controller = PlatformViewsService.initExpensiveAndroidView(
            id: params.id,
            viewType: viewType,
            layoutDirection: TextDirection.ltr,
            creationParamsCodec: const StandardMessageCodec(),
            onFocus: () => params.onFocusChanged(true),
          );
          controller.addOnPlatformViewCreatedListener(params.onPlatformViewCreated);
          controller.addOnPlatformViewCreatedListener((_) => onCreated?.call());
          controller.create();
          return controller;
        },
      );
    }
    if (Platform.isIOS) {
      return UiKitView(
        viewType: viewType,
        layoutDirection: TextDirection.ltr,
        creationParamsCodec: const StandardMessageCodec(),
        gestureRecognizers: const <Factory<OneSequenceGestureRecognizer>>{},
        onPlatformViewCreated: (_) => onCreated?.call(),
        hitTestBehavior: PlatformViewHitTestBehavior.transparent,
      );
    }
    return const _DarkPlaceholder();
  }
}

class _DarkPlaceholder extends StatelessWidget {
  const _DarkPlaceholder();

  @override
  Widget build(BuildContext context) {
    return const ColoredBox(
      color: Color(0xFF0A0C10),
      child: Center(
        child: Icon(Icons.camera_rear, color: Colors.white24, size: 48),
      ),
    );
  }
}
