package com.ola.espcamdrive

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLExt
import android.opengl.GLES20
import android.opengl.GLUtils
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** OpenGL input for MediaCodec. Software Surface.lockCanvas is not supported by encoders.
 * The EGL context is detached between calls because IO coroutines may resume on another thread.
 */
internal class EncoderSurface(surface: Surface, private val width: Int, private val height: Int) {
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private var context = EGL14.EGL_NO_CONTEXT
    private var window = EGL14.EGL_NO_SURFACE
    private var program = 0
    private var released = false
    private val texture = IntArray(1)
    // Flip texture Y: Android bitmaps have their origin at the top left.
    private val vertices = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder())
        .asFloatBuffer().apply {
            put(floatArrayOf(-1f, -1f, 0f, 1f, 1f, -1f, 1f, 1f,
                -1f, 1f, 0f, 0f, 1f, 1f, 1f, 0f))
            position(0)
        }
    private var position = -1
    private var texCoord = -1

    init {
        try {
            requireEgl(display != EGL14.EGL_NO_DISPLAY && EGL14.eglInitialize(display, null, 0, null, 0))
            val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
            val count = IntArray(1)
            requireEgl(EGL14.eglChooseConfig(display, intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                0x3142, 1, // EGL_RECORDABLE_ANDROID
                EGL14.EGL_NONE), 0, configs, 0, 1, count, 0) && count[0] > 0)
            val config = configs[0] ?: throw AppError("Brak konfiguracji obrazu dla kodera")
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            requireEgl(context != EGL14.EGL_NO_CONTEXT)
            window = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
            requireEgl(window != EGL14.EGL_NO_SURFACE)
            makeCurrent()
            val vertex = shader(GLES20.GL_VERTEX_SHADER,
                "attribute vec2 aPosition; attribute vec2 aTexCoord; varying vec2 vTexCoord;" +
                    "void main(){ gl_Position=vec4(aPosition,0.0,1.0); vTexCoord=aTexCoord; }")
            var fragment = 0
            try {
                fragment = shader(GLES20.GL_FRAGMENT_SHADER,
                    "precision mediump float; varying vec2 vTexCoord; uniform sampler2D uTexture;" +
                        "void main(){ gl_FragColor=texture2D(uTexture,vTexCoord); }")
                program = GLES20.glCreateProgram()
                GLES20.glAttachShader(program, vertex)
                GLES20.glAttachShader(program, fragment)
                GLES20.glLinkProgram(program)
                val linked = IntArray(1)
                GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0)
                if (linked[0] == 0) throw AppError("Nie można przygotować obrazu dla kodera")
            } finally {
                GLES20.glDeleteShader(vertex)
                if (fragment != 0) GLES20.glDeleteShader(fragment)
            }
            position = GLES20.glGetAttribLocation(program, "aPosition")
            texCoord = GLES20.glGetAttribLocation(program, "aTexCoord")
            GLES20.glUseProgram(program)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uTexture"), 0)
            GLES20.glGenTextures(1, texture, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            checkGl()
            detach()
        } catch (e: Exception) {
            release()
            throw e
        }
    }

    fun draw(bitmap: Bitmap, timestampNs: Long) {
        makeCurrent()
        try {
            GLES20.glViewport(0, 0, width, height)
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture[0])
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
            vertices.position(0)
            GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 16, vertices)
            vertices.position(2)
            GLES20.glVertexAttribPointer(texCoord, 2, GLES20.GL_FLOAT, false, 16, vertices)
            GLES20.glEnableVertexAttribArray(position)
            GLES20.glEnableVertexAttribArray(texCoord)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            checkGl()
            requireEgl(EGLExt.eglPresentationTimeANDROID(display, window, timestampNs))
            requireEgl(EGL14.eglSwapBuffers(display, window))
        } finally {
            detach()
        }
    }

    fun release() {
        if (released) return
        released = true
        if (display == EGL14.EGL_NO_DISPLAY) return
        // Destroying the context also frees its textures and shader program.
        detach()
        if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        window = EGL14.EGL_NO_SURFACE
        context = EGL14.EGL_NO_CONTEXT
        EGL14.eglReleaseThread()
        EGL14.eglTerminate(display)
    }

    private fun makeCurrent() = requireEgl(EGL14.eglMakeCurrent(display, window, window, context))

    private fun detach() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
    }

    private fun requireEgl(success: Boolean) {
        if (!success) throw AppError("Błąd powierzchni kodera: 0x${EGL14.eglGetError().toString(16)}")
    }

    private fun checkGl() {
        val error = GLES20.glGetError()
        if (error != GLES20.GL_NO_ERROR) throw AppError("Błąd obrazu kodera: 0x${error.toString(16)}")
    }

    private fun shader(type: Int, source: String): Int {
        val id = GLES20.glCreateShader(type)
        GLES20.glShaderSource(id, source)
        GLES20.glCompileShader(id)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(id, GLES20.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            GLES20.glDeleteShader(id)
            throw AppError("Nie można uruchomić przetwarzania obrazu kodera")
        }
        return id
    }
}
