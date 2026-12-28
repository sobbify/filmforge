package com.sobbify.filmforge

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** The viewfinder: camera frames drawn through the chosen stock's colour table on the GPU. */
class LutPreviewView(context: Context, private val onSurface: (SurfaceTexture) -> Unit) :
    GLSurfaceView(context), GLSurfaceView.Renderer {

    private var program = 0
    private var cameraTexture = 0
    private var lutTexture = 0
    private var surface: SurfaceTexture? = null
    private val transform = FloatArray(16)
    private val quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).position(0) }

    // Written on the GL thread only.
    private var lut: ByteArray? = null
    private var vignette = 0f
    private var lutDirty = false

    init {
        setEGLContextClientVersion(2)
        setRenderer(this)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    /** null shows the camera's own colours. */
    fun setLook(table: ByteArray?, lensFalloff: Float) {
        queueEvent {
            lut = table
            vignette = if (table == null) 0f else lensFalloff
            lutDirty = true
            requestRender()
        }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        program = link(VERTEX, FRAGMENT)
        val ids = IntArray(2)
        GLES20.glGenTextures(2, ids, 0)
        cameraTexture = ids[0]
        lutTexture = ids[1]
        parameters(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        parameters(GLES20.GL_TEXTURE_2D, lutTexture)
        lutDirty = lut != null
        surface?.release()
        val texture = SurfaceTexture(cameraTexture)
        texture.setOnFrameAvailableListener { requestRender() }
        surface = texture
        post { onSurface(texture) }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        val texture = surface ?: return
        texture.updateTexImage()
        texture.getTransformMatrix(transform)
        GLES20.glUseProgram(program)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTexture)
        val table = lut
        if (lutDirty && table != null) {
            val size = Film.LUT_SIZE
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, size * size, size, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, ByteBuffer.wrap(table),
            )
            lutDirty = false
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)

        fun uniform(name: String) = GLES20.glGetUniformLocation(program, name)
        GLES20.glUniform1i(uniform("uCamera"), 0)
        GLES20.glUniform1i(uniform("uLut"), 1)
        GLES20.glUniform1f(uniform("uUseLut"), if (table == null) 0f else 1f)
        GLES20.glUniform1f(uniform("uVignette"), vignette)
        GLES20.glUniform1f(uniform("uSize"), Film.LUT_SIZE.toFloat())
        GLES20.glUniformMatrix4fv(uniform("uTransform"), 1, false, transform, 0)

        val position = GLES20.glGetAttribLocation(program, "aPosition")
        GLES20.glEnableVertexAttribArray(position)
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(position)
    }

    private fun parameters(target: Int, id: Int) {
        GLES20.glBindTexture(target, id)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun link(vertex: String, fragment: String): Int {
        fun compile(type: Int, code: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, code)
            GLES20.glCompileShader(shader)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { GLES20.glGetShaderInfoLog(shader) }
            return shader
        }
        val id = GLES20.glCreateProgram()
        GLES20.glAttachShader(id, compile(GLES20.GL_VERTEX_SHADER, vertex))
        GLES20.glAttachShader(id, compile(GLES20.GL_FRAGMENT_SHADER, fragment))
        GLES20.glLinkProgram(id)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { GLES20.glGetProgramInfoLog(id) }
        return id
    }

    private companion object {
        const val VERTEX = """
            attribute vec2 aPosition;
            uniform mat4 uTransform;
            varying vec2 vCamera;
            varying vec2 vFrame;
            void main() {
                vFrame = aPosition * 0.5 + 0.5;
                vCamera = (uTransform * vec4(vFrame, 0.0, 1.0)).xy;
                gl_Position = vec4(aPosition, 0.0, 1.0);
            }
        """
        const val FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            uniform samplerExternalOES uCamera;
            uniform sampler2D uLut;
            uniform float uUseLut;
            uniform float uVignette;
            uniform float uSize;
            varying vec2 vCamera;
            varying vec2 vFrame;

            vec3 slice(vec3 c, float blue) {
                float n = uSize;
                vec2 at = vec2((blue * n + c.r * (n - 1.0) + 0.5) / (n * n), (c.g * (n - 1.0) + 0.5) / n);
                return texture2D(uLut, at).rgb;
            }

            void main() {
                vec3 c = texture2D(uCamera, vCamera).rgb;
                if (uUseLut > 0.5) {
                    // Lens falloff, as in the engine, for a 3:4 frame.
                    vec2 d = (vFrame - 0.5) * vec2(0.75, 1.0) / 0.625;
                    float f = 1.0 + uVignette * dot(d, d);
                    c *= pow(1.0 / (f * f), 1.0 / 2.2);
                    float blue = c.b * (uSize - 1.0);
                    float low = floor(blue);
                    float high = min(low + 1.0, uSize - 1.0);
                    c = mix(slice(c, low), slice(c, high), blue - low);
                }
                gl_FragColor = vec4(c, 1.0);
            }
        """
    }
}
