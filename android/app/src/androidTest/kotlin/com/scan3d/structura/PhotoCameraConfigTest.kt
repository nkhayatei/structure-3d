package com.scan3d.structura

import android.opengl.EGL14
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ar.core.Config
import com.google.ar.core.Session
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Acquires one CPU frame without saving/transferring its pixels. Verifies actual calibration. */
@RunWith(AndroidJUnit4::class)
class PhotoCameraConfigTest {
    @Test fun configuredResolutionMatchesAcquiredImage() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val session = Session(instrumentation.targetContext)
        val original = session.cameraConfig
        val hadDepth = session.isDepthModeSupported(Config.DepthMode.AUTOMATIC)
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        assertTrue(EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 1))
        val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
        assertTrue(EGL14.eglChooseConfig(display, intArrayOf(EGL14.EGL_RENDERABLE_TYPE,
            EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE), 0, configs, 0, 1, IntArray(1), 0))
        val context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        val surface = EGL14.eglCreatePbufferSurface(display, configs[0],
            intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        assertTrue(EGL14.eglMakeCurrent(display, surface, surface, context))
        var resumed = false
        try {
            PhotoCameraConfig.configure(session)
            val selected = session.cameraConfig
            assertEquals(original.cameraId, selected.cameraId)
            assertEquals(original.depthSensorUsage, selected.depthSensorUsage)
            assertTrue(selected.imageSize.width.toLong() * selected.imageSize.height >=
                original.imageSize.width.toLong() * original.imageSize.height)
            if (hadDepth) assertEquals(Config.DepthMode.AUTOMATIC, session.config.depthMode)
            val texture = IntArray(1)
            GLES20.glGenTextures(1, texture, 0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture[0])
            session.setCameraTextureName(texture[0])
            session.setDisplayGeometry(0, 1080, 1920)
            session.resume(); resumed = true
            val deadline = SystemClock.elapsedRealtime() + 10000
            var acquired = false
            while (!acquired && SystemClock.elapsedRealtime() < deadline) {
                val frame = session.update()
                try {
                    frame.acquireCameraImage().use { image ->
                        assertEquals(selected.imageSize.width, image.width)
                        assertEquals(selected.imageSize.height, image.height)
                        val intrinsics = frame.camera.imageIntrinsics
                        assertArrayEquals(intArrayOf(image.width, image.height), intrinsics.imageDimensions)
                        assertTrue(intrinsics.focalLength.all { it.isFinite() && it > 0 })
                        instrumentation.sendStatus(0, Bundle().apply {
                            putString("cameraResolution", "${image.width}x${image.height}")
                            putString("previousResolution", "${original.imageSize}")
                        })
                        acquired = true
                    }
                } catch (_: com.google.ar.core.exceptions.NotYetAvailableException) {
                    SystemClock.sleep(30)
                }
            }
            assertTrue("No calibrated CPU camera frame received", acquired)
        } finally {
            if (resumed) session.pause()
            session.close()
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, surface)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display)
        }
    }
}
