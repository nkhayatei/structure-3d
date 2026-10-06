package com.scan3d.structura

import android.opengl.EGL14
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ar.core.Config
import com.google.ar.core.ImageMetadata
import com.google.ar.core.Session
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Read lens metadata only; never saves pixels or records a scan. */
@RunWith(AndroidJUnit4::class)
class FocusConfigProbeTest {
    @Test fun reportAutoToFixedLensTransition() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val session = Session(instrumentation.targetContext)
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
            val texture = IntArray(1)
            GLES20.glGenTextures(1, texture, 0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture[0])
            session.setCameraTextureName(texture[0])
            session.setDisplayGeometry(0, 1080, 1920)
            session.resume(); resumed = true
            val readings = mutableListOf<Float>()
            fun sample(mode: String, milliseconds: Long) {
                val deadline = SystemClock.elapsedRealtime() + milliseconds
                var lastTimestamp = -1L
                while (SystemClock.elapsedRealtime() < deadline) {
                    val frame = session.update()
                    if (frame.timestamp == lastTimestamp) { SystemClock.sleep(20); continue }
                    lastTimestamp = frame.timestamp
                    try {
                        val value = frame.imageMetadata.getFloat(ImageMetadata.LENS_FOCUS_DISTANCE)
                        if (value.isFinite()) readings.add(value)
                    } catch (_: Exception) { }
                    SystemClock.sleep(20)
                }
                instrumentation.sendStatus(0, Bundle().apply {
                    putString("lens_$mode", readings.takeLast(12).joinToString())
                    putString("requested_$mode", session.config.focusMode.name)
                })
                assertTrue("No lens metadata in $mode", readings.isNotEmpty())
                readings.clear()
            }
            sample("auto", 5000)
            val config = session.config
            config.focusMode = Config.FocusMode.FIXED
            session.configure(config)
            sample("fixed", 3000)
            config.focusMode = Config.FocusMode.AUTO
            session.configure(config)
            sample("restored_auto", 2000)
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
