package com.scan3d.structura

import android.opengl.EGL14
import android.opengl.GLES20
import android.opengl.Matrix
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer

/** Synthetic geometry only: verify the production GL point renderer on the phone. */
@RunWith(AndroidJUnit4::class)
class PointPreviewTest {
    @Test fun observedPointRendersInSquareInset() {
        val display=EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        assertTrue(EGL14.eglInitialize(display,IntArray(2),0,IntArray(2),0))
        val configs=arrayOfNulls<android.opengl.EGLConfig>(1)
        val attributes=intArrayOf(EGL14.EGL_RENDERABLE_TYPE,EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE,EGL14.EGL_PBUFFER_BIT,EGL14.EGL_RED_SIZE,8,
            EGL14.EGL_GREEN_SIZE,8,EGL14.EGL_BLUE_SIZE,8,EGL14.EGL_NONE)
        assertTrue(EGL14.eglChooseConfig(display,attributes,0,configs,0,1,IntArray(1),0))
        val context=EGL14.eglCreateContext(display,configs[0],EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION,2,EGL14.EGL_NONE),0)
        val surface=EGL14.eglCreatePbufferSurface(display,configs[0],
            intArrayOf(EGL14.EGL_WIDTH,64,EGL14.EGL_HEIGHT,64,EGL14.EGL_NONE),0)
        try {
            assertTrue(EGL14.eglMakeCurrent(display,surface,surface,context))
            GLES20.glViewport(0,0,64,64)
            GLES20.glClearColor(0f,0f,0f,1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            val view=FloatArray(16).also { Matrix.setIdentityM(it,0) }
            val projection=FloatArray(16).also { Matrix.perspectiveM(it,0,45f,1f,.01f,20f) }
            val renderer=PointCloudRenderer()
            renderer.createOnGlThread()
            val preview=ObjectTrackingPreview()
            val depth=ByteBuffer.allocate(16*32)
            for(i in 0 until 16*16) { depth.put(i*2,150.toByte());depth.put(i*2+1,0) }
            preview.updateDepth(depth,16,16,32,2,50f,50f,8f,8f,.5f,.5f,view,.2f)
            assertTrue(preview.store.count>100)
            renderer.draw(preview.store.positions,preview.store.count,preview.store.revision,view,projection)
            GLES20.glFinish()
            assertEquals(GLES20.GL_NO_ERROR,GLES20.glGetError())
            val pixels=ByteBuffer.allocateDirect(64*64*4)
            GLES20.glReadPixels(0,0,64,64,GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,pixels)
            var cyan=0
            for(i in 0 until 64*64) {
                val green=pixels[i*4+1].toInt() and 255
                val blue=pixels[i*4+2].toInt() and 255
                if(green>80 && blue>120)cyan++
            }
            assertTrue("Depth surface must be visible without sparse features",cyan>80)
            renderer.draw(FloatArray(0),0,2,view,projection)
            // A cleared/restarted store must upload again even if its revision repeats.
            renderer.draw(floatArrayOf(.03f,0f,-.4f),1,1,view,projection)
            assertEquals(GLES20.GL_NO_ERROR,GLES20.glGetError())
        } finally {
            EGL14.eglMakeCurrent(display,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display,surface)
            EGL14.eglDestroyContext(display,context)
            EGL14.eglTerminate(display)
        }
    }
}
