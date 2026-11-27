package com.example.films.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.opengl.Matrix
import com.example.films.model.FilmSpec
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

/**
 * 离屏 GPU 渲染器：让相册高清成片 100% 复用与实时取景完全一致的 5-Pass 光学管线
 * 同步方法，请在后台线程（如 Dispatchers.Default）中调用，避免线程切换导致 EGL 上下文失效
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
            // 1. 初始化 EGL14（1x1 Pbuffer 占位，实际渲染输出到全尺寸 FBO）
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(display != EGL14.EGL_NO_DISPLAY) { "无法获取 EGLDisplay" }
            val version = IntArray(2)
            check(EGL14.eglInitialize(display, version, 0, version, 1)) { "EGL 初始化失败" }

            val configAttribs = intArrayOf(
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            check(EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0) && numConfigs[0] > 0) {
                "找不到可用的 EGLConfig"
            }
            val config = configs[0]!!

            eglContext = EGL14.eglCreateContext(
                display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
            )
            check(eglContext != EGL14.EGL_NO_CONTEXT) { "EGLContext 创建失败" }

            eglSurface = EGL14.eglCreatePbufferSurface(
                display, config,
                intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
            )
            check(eglSurface != EGL14.EGL_NO_SURFACE) { "Pbuffer Surface 创建失败" }
            check(EGL14.eglMakeCurrent(display, eglSurface, eglSurface, eglContext)) { "eglMakeCurrent 失败" }

            // 2. 上传高清原图为 2D 纹理
            inputTex = create2dTexture()
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, inputBitmap, 0)

            // 3. 创建全尺寸输出 FBO
            outTex = create2dTexture()
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
            )
            val fboArr = IntArray(1)
            GLES20.glGenFramebuffers(1, fboArr, 0)
            outFbo = fboArr[0]
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outFbo)
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, outTex, 0
            )
            val fboStatus = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
            check(fboStatus == GLES20.GL_FRAMEBUFFER_COMPLETE) { "离屏 FBO 不完整: $fboStatus" }

            // 4. 复用 5-Pass 光学管线（Y 轴翻转使 GL 内部上方与视觉上方一致，保证漏光位置与预览完全相同）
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
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outFbo)
            val pixelBuf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, 4)
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixelBuf)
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
            if (texs.isNotEmpty()) GLES20.glDeleteTextures(texs.size, texs, 0)
            if (outFbo != 0) GLES20.glDeleteFramebuffers(1, intArrayOf(outFbo), 0)

            // 注意：切勿调用 eglTerminate(display)，否则会破坏前台 GLSurfaceView 的共享 Display
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, eglSurface)
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
            }
        }
    }

    private fun create2dTexture(): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return ids[0]
    }
}