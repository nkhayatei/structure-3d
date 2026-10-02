package com.sinhaankur.structura

import android.opengl.GLES20
import android.opengl.Matrix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Renders the accumulated point cloud overlaid on the AR camera feed.
 */
class PointCloudRenderer {
  private var program = 0
  private var positionAttrib = -1
  private var mvpMatrixUniform = -1
  private var colorUniform = -1

  private val mvpMatrix = FloatArray(16)

  fun createOnGlThread() {
    val vertexShader = loadShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
    val fragmentShader = loadShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
    program = GLES20.glCreateProgram()
    GLES20.glAttachShader(program, vertexShader)
    GLES20.glAttachShader(program, fragmentShader)
    GLES20.glLinkProgram(program)

    positionAttrib = GLES20.glGetAttribLocation(program, "a_Position")
    mvpMatrixUniform = GLES20.glGetUniformLocation(program, "u_MvpMatrix")
    colorUniform = GLES20.glGetUniformLocation(program, "u_Color")
  }

  fun draw(points: FloatArray, pointCount: Int, viewMatrix: FloatArray, projectionMatrix: FloatArray) {
    if (pointCount == 0) return

    // Calculate MVP matrix
    Matrix.multiplyMM(mvpMatrix, 0, projectionMatrix, 0, viewMatrix, 0)
    
    val bb = ByteBuffer.allocateDirect(pointCount * 3 * 4)
    bb.order(ByteOrder.nativeOrder())
    val fb = bb.asFloatBuffer()
    fb.put(points, 0, pointCount * 3)
    fb.position(0)

    GLES20.glUseProgram(program)

    // Set point color to a nice cyan/blue matching the Flutter UI
    GLES20.glUniform4f(colorUniform, 0.2f, 0.7f, 1.0f, 0.8f)
    
    GLES20.glUniformMatrix4fv(mvpMatrixUniform, 1, false, mvpMatrix, 0)

    GLES20.glEnableVertexAttribArray(positionAttrib)
    GLES20.glVertexAttribPointer(positionAttrib, 3, GLES20.GL_FLOAT, false, 0, fb)

    // ARCore depth can occlude, but we want to see what we're scanning, 
    // so we disable depth testing so points render over the background camera.
    GLES20.glDisable(GLES20.GL_DEPTH_TEST)
    
    GLES20.glEnable(GLES20.GL_BLEND)
    GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

    GLES20.glDrawArrays(GLES20.GL_POINTS, 0, pointCount)

    GLES20.glDisable(GLES20.GL_BLEND)
    GLES20.glEnable(GLES20.GL_DEPTH_TEST)
    GLES20.glDisableVertexAttribArray(positionAttrib)
  }

  companion object {
    private const val VERTEX_SHADER = """
      uniform mat4 u_MvpMatrix;
      attribute vec4 a_Position;
      void main() {
        gl_Position = u_MvpMatrix * a_Position;
        gl_PointSize = 3.0; // Finer size for high density point cloud
      }
    """

    private const val FRAGMENT_SHADER = """
      precision mediump float;
      uniform vec4 u_Color;
      void main() {
        // Draw a soft circle
        vec2 coord = gl_PointCoord - vec2(0.5);
        if (length(coord) > 0.5) {
          discard;
        }
        gl_FragColor = u_Color;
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
