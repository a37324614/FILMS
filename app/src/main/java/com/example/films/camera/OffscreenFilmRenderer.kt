package com.example.films.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.opengl.Matrix
import com.example.films.model.FilmSpec
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

/**
 * 离屏 GPU 渲染器（OpenGL ES 3.0）：
 * 让相册高清成片 100% 复用与实时取景完全一致的 GLES 3.0 原生 3D LUT + RGBA16F 5-Pass 光学管线
 */
object OffscreenFilmRenderer {

    fun render(context: Context, inputBitmap: Bitmap, film: FilmSpec, strength: Float = 1f): Bitmap {
        val w = inputBitmap.width
        val h = inputBitmap.height

        var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        var pipeline: RetroFilmGlPipeline? = null
        var inputTex = 0
        var outTex = 0
        var outFbo = 0

        try {
            // 1. 初始化 EGL14（请求 OpenGL ES 3.0 上下文）
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(display != EGL14.EGL_NO_DISPLAY) { "无法获取 EGLDisplay" }
            val version = IntArray(2)
            check(EGL14.eglInitialize(display, version, 0, version, 1)) { "EGL 初始化失败" }

            val config = chooseEgl3Config(display)

            eglContext = EGL14.eglCreateContext(
                display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0
            )
            check(eglContext != EGL14.EGL_NO_CONTEXT) { "EGL 3.0 Context 创建失败" }

            eglSurface = EGL14.eglCreatePbufferSurface(
                display, config,
                intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
            )
            check(eglSurface != EGL14.EGL_NO_SURFACE) { "Pbuffer Surface 创建失败" }
            check(EGL14.eglMakeCurrent(display, eglSurface, eglSurface, eglContext)) { "eglMakeCurrent 失败" }

            // 2. 上传高清原图为 2D 纹理
            inputTex = create2dTexture()
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, inputBitmap, 0)

            // 3. 创建全尺寸输出 FBO（RGBA8 对应最终 ARGB_8888 Bitmap 读回）
            outTex = create2dTexture()
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
            )
            val fboArr = IntArray(1)
            GLES30.glGenFramebuffers(1, fboArr, 0)
            outFbo = fboArr[0]
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, outFbo)
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, outTex, 0
            )
            val fboStatus = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
            check(fboStatus == GLES30.GL_FRAMEBUFFER_COMPLETE) { "离屏 FBO 不完整: $fboStatus" }

            // 4. 复用 GLES 3.0 5-Pass 光学管线
            val flipYMatrix = FloatArray(16).apply {
                Matrix.setIdentityM(this, 0)
                Matrix.translateM(this, 0, 0f, 1f, 0f)
                Matrix.scaleM(this, 0, 1f, -1f, 1f)
            }
            pipeline = RetroFilmGlPipeline(context, isExternalOes = false).apply {
                init()
                resize(w, h)
                draw(
                    inputTexId = inputTex,
                    texMatrix = flipYMatrix,
                    scaleX = 1f,
                    scaleY = 1f,
                    film = film,
                    grainSeed = Random.nextInt(1, 97).toFloat(),
                    strength = strength,
                    outputFbo = outFbo
                )
            }

            // 5. 从输出 FBO 读回像素并翻回正向 Bitmap
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, outFbo)
            val pixelBuf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 4)
            GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixelBuf)
            pixelBuf.rewind()

            val glFlipped = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            glFlipped.copyPixelsFromBuffer(pixelBuf)

            val upright = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Canvas(upright).apply {
                scale(1f, -1f, w / 2f, h / 2f)
                drawBitmap(glFlipped, 0f, 0f, null)
            }
            glFlipped.recycle()
            return upright
        } finally {
            pipeline?.release()
            val texs = intArrayOf(inputTex, outTex).filter { it != 0 }.toIntArray()
            if (texs.isNotEmpty()) GLES30.glDeleteTextures(texs.size, texs, 0)
            if (outFbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(outFbo), 0)

            // 切勿调用 eglTerminate(display)，避免破坏前台 GLSurfaceView 的共享 Display
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, eglSurface)
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
            }
        }
    }

    private fun chooseEgl3Config(display: EGLDisplay): EGLConfig {
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)

        val es3Attribs = intArrayOf(
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_NONE
        )
        if (EGL14.eglChooseConfig(display, es3Attribs, 0, configs, 0, 1, numConfigs, 0) && numConfigs[0] > 0) {
            return configs[0]!!
        }

        // 部分驱动未单独标记 ES3_BIT_KHR，回退用 ES2_BIT 匹配后创建 ES3 上下文
        val es2Attribs = intArrayOf(
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_NONE
        )
        check(EGL14.eglChooseConfig(display, es2Attribs, 0, configs, 0, 1, numConfigs, 0) && numConfigs[0] > 0) {
            "找不到可用的 EGLConfig"
        }
        return configs[0]!!
    }

    private fun create2dTexture(): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        return ids[0]
    }
}
