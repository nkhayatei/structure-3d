package com.sinhaankur.structura

import android.app.Activity
import android.content.Context
import io.flutter.plugin.common.StandardMessageCodec
import io.flutter.plugin.platform.PlatformView
import io.flutter.plugin.platform.PlatformViewFactory

/** Creates the live ARCore camera [ArCameraView] for viewType `structura/ar_camera`. */
class ArCameraViewFactory(
  private val activity: Activity,
) : PlatformViewFactory(StandardMessageCodec.INSTANCE) {
  override fun create(context: Context, viewId: Int, args: Any?): PlatformView {
    return ArCameraView(activity)
  }
}
