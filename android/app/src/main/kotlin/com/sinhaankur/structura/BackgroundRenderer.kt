package com.sinhaankur.structura

import android.opengl.GLES11Ext
import android.opengl.GLES20
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Draws the ARCore camera image as a full-screen textured quad
 * (GL_TEXTURE_EXTERNAL_OES). Pattern matches Google's hello_ar BackgroundRenderer.
 */
class BackgroundRenderer {
  private var quadProgram = 0
  private var positionAttrib = -1
  private var texCoordAttrib = -1
  private var textureUniform = -1

  var textureId = -1
    private set

  private lateinit var quadVertices: FloatBuffer
  private lateinit var quadTexCoord: FloatBuffer
  private lateinit var quadTexCoordTransformed: FloatBuffer

  fun createOnGlThread() {
    val textures = IntArray(1)
    GLES20.glGenTextures(1, textures, 0)
    textureId = textures[0]
    GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
    GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
    GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
    GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)

    val numVertices = 4
    if (numVertices != QUAD_COORDS.size / COORDS_PER_VERTEX) {
      throw RuntimeException("Unexpected number of vertices in BackgroundRenderer.")
    }

    val bbVertices = ByteBuffer.allocateDirect(QUAD_COORDS.size * FLOAT_SIZE)
    bbVertices.order(ByteOrder.nativeOrder())
    quadVertices = bbVertices.asFloatBuffer()
    quadVertices.put(QUAD_COORDS)
    quadVertices.position(0)

    val bbTexCoords = ByteBuffer.allocateDirect(numVertices * TEXCOORDS_PER_VERTEX * FLOAT_SIZE)
    bbTexCoords.order(ByteOrder.nativeOrder())
    quadTexCoord = bbTexCoords.asFloatBuffer()
    quadTexCoord.put(QUAD_TEXCOORDS)
    quadTexCoord.position(0)

    val bbTexCoordsTransformed =
      ByteBuffer.allocateDirect(numVertices * TEXCOORDS_PER_VERTEX * FLOAT_SIZE)
    bbTexCoordsTransformed.order(ByteOrder.nativeOrder())
    quadTexCoordTransformed = bbTexCoordsTransformed.asFloatBuffer()

    val vertexShader = loadShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
    val fragmentShader = loadShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
    quadProgram = GLES20.glCreateProgram()
    GLES20.glAttachShader(quadProgram, vertexShader)
    GLES20.glAttachShader(quadProgram, fragmentShader)
    GLES20.glLinkProgram(quadProgram)
    GLES20.glUseProgram(quadProgram)
    positionAttrib = GLES20.glGetAttribLocation(quadProgram, "a_Position")
    texCoordAttrib = GLES20.glGetAttribLocation(quadProgram, "a_TexCoord")
    textureUniform = GLES20.glGetUniformLocation(quadProgram, "u_Texture")
  }

  /** Draws the camera using ARCore-transformed UVs (length 8: 4× uv pairs). */
  fun drawTransformed(uvsOut: FloatArray) {
    quadTexCoordTransformed.position(0)
    quadTexCoordTransformed.put(uvsOut)
    quadTexCoordTransformed.position(0)

    GLES20.glDisable(GLES20.GL_DEPTH_TEST)
    GLES20.glDepthMask(false)
    GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
    GLES20.glUseProgram(quadProgram)
    GLES20.glUniform1i(textureUniform, 0)

    GLES20.glVertexAttribPointer(positionAttrib, COORDS_PER_VERTEX, GLES20.GL_FLOAT, false, 0, quadVertices)
    GLES20.glVertexAttribPointer(
      texCoordAttrib,
      TEXCOORDS_PER_VERTEX,
      GLES20.GL_FLOAT,
      false,
      0,
      quadTexCoordTransformed,
    )
    GLES20.glEnableVertexAttribArray(positionAttrib)
    GLES20.glEnableVertexAttribArray(texCoordAttrib)
    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    GLES20.glDisableVertexAttribArray(positionAttrib)
    GLES20.glDisableVertexAttribArray(texCoordAttrib)

    GLES20.glDepthMask(true)
    GLES20.glEnable(GLES20.GL_DEPTH_TEST)
  }

  companion object {
    private const val COORDS_PER_VERTEX = 3
    private const val TEXCOORDS_PER_VERTEX = 2
    private const val FLOAT_SIZE = 4

    private val QUAD_COORDS = floatArrayOf(
      -1.0f, -1.0f, 0.0f,
      +1.0f, -1.0f, 0.0f,
      -1.0f, +1.0f, 0.0f,
      +1.0f, +1.0f, 0.0f,
    )
    private val QUAD_TEXCOORDS = floatArrayOf(
      0.0f, 1.0f,
      1.0f, 1.0f,
      0.0f, 0.0f,
      1.0f, 0.0f,
    )

    private const val VERTEX_SHADER = """
      attribute vec4 a_Position;
      attribute vec2 a_TexCoord;
      varying vec2 v_TexCoord;
      void main() {
        gl_Position = a_Position;
        v_TexCoord = a_TexCoord;
      }
    """

    private const val FRAGMENT_SHADER = """
      #extension GL_OES_EGL_image_external : require
      precision mediump float;
      varying vec2 v_TexCoord;
      uniform samplerExternalOES u_Texture;
      void main() {
        gl_FragColor = texture2D(u_Texture, v_TexCoord);
      }
    """

    private fun loadShader(type: Int, code: String): Int {
      val shader = GLES20.glCreateShader(type)
      GLES20.glShaderSource(shader, code)
      GLES20.glCompileShader(shader)
      return shader
    }
  }
}
