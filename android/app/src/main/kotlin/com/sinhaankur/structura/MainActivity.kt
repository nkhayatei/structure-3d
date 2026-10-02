package com.sinhaankur.structura

import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine

/** Wires the capture MethodChannel and the live AR camera platform view. */
class MainActivity : FlutterActivity() {
  override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
    super.configureFlutterEngine(flutterEngine)

    StructuraCapturePlugin(this)
      .register(flutterEngine.dartExecutor.binaryMessenger)

    flutterEngine
      .platformViewsController
      .registry
      .registerViewFactory("structura/ar_camera", ArCameraViewFactory(this))
  }
}
