package com.scan3d.structura

import android.util.Log
import com.google.ar.core.CameraConfig
import com.google.ar.core.CameraConfigFilter
import com.google.ar.core.Config
import com.google.ar.core.Session
import java.util.EnumSet

/** Select once, before resume/anchors. CPU photos, not the GPU preview, feed reconstruction. */
object PhotoCameraConfig {
    fun configure(session: Session) {
        val original = session.cameraConfig
        val filter = CameraConfigFilter(session)
            .setFacingDirection(CameraConfig.FacingDirection.BACK)
            .setTargetFps(EnumSet.of(CameraConfig.TargetFps.TARGET_FPS_30))
        val candidates = session.getSupportedCameraConfigs(filter)
            .filter { it.cameraId == original.cameraId && it.depthSensorUsage == original.depthSensorUsage }
            .filter { it.imageSize.width <= 1920 && it.imageSize.height <= 1440 }
            .sortedByDescending { it.imageSize.width.toLong() * it.imageSize.height }
        val hadDepth = session.isDepthModeSupported(Config.DepthMode.AUTOMATIC)
        for (candidate in candidates + original) {
            try {
                session.cameraConfig = candidate
                val config = Config(session).apply {
                    if (hadDepth) depthMode = Config.DepthMode.AUTOMATIC
                    focusMode = Config.FocusMode.AUTO
                    updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                }
                session.configure(config)
                Log.i("PhotoCameraConfig", "CPU ${candidate.imageSize}, GPU ${candidate.textureSize}, fps ${candidate.fpsRange}, depth ${config.depthMode}")
                return
            } catch (error: com.google.ar.core.exceptions.UnsupportedConfigurationException) {
                Log.w("PhotoCameraConfig", "Unsupported photo configuration; trying next", error)
            }
        }
        error("No compatible camera configuration")
    }
}
