package com.example.films.camera

import android.content.Context
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.util.Log
import com.example.films.data.CubeLutConverter
import com.example.films.model.FilmCategory
import com.example.films.model.FilmSpec
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * 5-Pass 物理级复古胶片光学渲染管线（OpenGL ES 3.0）
 * - 原生 3D LUT（GL_TEXTURE_3D + sampler3D 硬件三线性插值，.cube 直跑 RGBA16F，无缝兼容旧版 PNG）
 * - RGBA16F 半精度浮点中间 FBO（高光零硬裁切、暗部零色阶断层，不支持的设备自动回退 RGBA8）
 * - Pass 1 : 线性高光肩部 + 原生 3D LUT + 减色 CMY 染料密度 + 指数片基趾部
 * - Pass 2 : 线性光双通道提取（RGB = 柔焦黑柔，Alpha = 高阈值点光源红晕）
 * - Pass 3/4 : RGBA 分离式大半径高斯散射
 * - Pass 5 : 乳剂 MTF 微柔化 + 径向色散 + 线性光黑柔/真红晕 + 漏光/暗角 + 32-bit 整数无伪影有机银盐颗粒
 */
class RetroFilmGlPipeline(
    private val context: Context,
    private val isExternalOes: Boolean
) {
    private var progBase = 0
    private var progBright = 0
    private var progBlur = 0
    private var progComposite = 0

    private var lutTexId = 0
    private var loadedLutKey: String? = null
    private var supportsFloatFbo = false
    private var hasValidLut = false
    private var lutSize = 0f
    private var lutDomainMin = floatArrayOf(0f, 0f, 0f)
    private var lutDomainMax = floatArrayOf(1f, 1f, 1f)

    private var fboBase = 0
    private var texBase = 0
    private var fboGlowA = 0
    private var texGlowA = 0
    private var fboGlowB = 0
    private var texGlowB = 0

    private var curW = 0
    private var curH = 0
    private var glowW = 0
    private var glowH = 0

    private val fullQuadPos: FloatBuffer = floatBufferOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    private val fullQuadUv: FloatBuffer = floatBufferOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)

    // Pass 1 Uniforms
    private var basePosLoc = 0
    private var baseUvLoc = 0
    private var baseTexMatLoc = 0
    private var baseScaleLoc = 0
    private var baseInputLoc = 0
    private var baseLutLoc = 0
    private var baseLutSizeLoc = 0
    private var baseLutMinLoc = 0
    private var baseLutMaxLoc = 0
    private var baseLutAmtLoc = 0
    private var baseStrengthLoc = 0
    private var baseDensityLoc = 0
    private var baseFadeLoc = 0

    // Pass 2 Uniforms
    private var brightPosLoc = 0
    private var brightUvLoc = 0
    private var brightTexLoc = 0

    // Pass 3/4 Uniforms
    private var blurPosLoc = 0
    private var blurUvLoc = 0
    private var blurTexLoc = 0
    private var blurStepLoc = 0

    // Pass 5 Uniforms
    private var compPosLoc = 0
    private var compUvLoc = 0
    private var compBaseLoc = 0
    private var compGlowLoc = 0
    private var compResLoc = 0
    private var compStrengthLoc = 0
    private var compCaLoc = 0
    private var compBloomLoc = 0
    private var compHalationLoc = 0
    private var compLeakLoc = 0
    private var compVigLoc = 0
    private var compGrainLoc = 0
    private var compGrainSizeLoc = 0
    private var compIsBwLoc = 0
    private var compSeedLoc = 0

    fun init() {
        loadedLutKey = null
        val exts = GLES30.glGetString(GLES30.GL_EXTENSIONS).orEmpty()
        supportsFloatFbo = exts.contains("EXT_color_buffer_float") || exts.contains("EXT_color_buffer_half_float")
        hasValidLut = false
        lutSize = 0f
        curW = 0
        curH = 0
        fboBase = 0; texBase = 0
        fboGlowA = 0; texGlowA = 0
        fboGlowB = 0; texGlowB = 0

        progBase = createBaseProgram(isExternalOes)
        basePosLoc = GLES30.glGetAttribLocation(progBase, "aPosition")
        baseUvLoc = GLES30.glGetAttribLocation(progBase, "aTexCoord")
        baseTexMatLoc = GLES30.glGetUniformLocation(progBase, "uTexMatrix")
        baseScaleLoc = GLES30.glGetUniformLocation(progBase, "uScale")
        baseInputLoc = GLES30.glGetUniformLocation(progBase, "uInputTex")
        baseLutLoc = GLES30.glGetUniformLocation(progBase, "uLutTex")
        baseLutSizeLoc = GLES30.glGetUniformLocation(progBase, "uLutSize")
        baseLutMinLoc = GLES30.glGetUniformLocation(progBase, "uLutDomainMin")
        baseLutMaxLoc = GLES30.glGetUniformLocation(progBase, "uLutDomainMax")
        baseLutAmtLoc = GLES30.glGetUniformLocation(progBase, "uLutAmount")
        baseStrengthLoc = GLES30.glGetUniformLocation(progBase, "uStrength")
        baseDensityLoc = GLES30.glGetUniformLocation(progBase, "uDensity")
        baseFadeLoc = GLES30.glGetUniformLocation(progBase, "uFadeBlack")

        progBright = createProgram(VS_SCREEN, FS_BRIGHT_EXTRACT)
        brightPosLoc = GLES30.glGetAttribLocation(progBright, "aPosition")
        brightUvLoc = GLES30.glGetAttribLocation(progBright, "aTexCoord")
        brightTexLoc = GLES30.glGetUniformLocation(progBright, "uTex")

        progBlur = createProgram(VS_SCREEN, FS_GAUSSIAN_BLUR)
        blurPosLoc = GLES30.glGetAttribLocation(progBlur, "aPosition")
        blurUvLoc = GLES30.glGetAttribLocation(progBlur, "aTexCoord")
        blurTexLoc = GLES30.glGetUniformLocation(progBlur, "uTex")
        blurStepLoc = GLES30.glGetUniformLocation(progBlur, "uTexelStep")

        progComposite = createProgram(VS_SCREEN, FS_COMPOSITE)
        compPosLoc = GLES30.glGetAttribLocation(progComposite, "aPosition")
        compUvLoc = GLES30.glGetAttribLocation(progComposite, "aTexCoord")
        compBaseLoc = GLES30.glGetUniformLocation(progComposite, "uBaseTex")
        compGlowLoc = GLES30.glGetUniformLocation(progComposite, "uGlowTex")
        compResLoc = GLES30.glGetUniformLocation(progComposite, "uResolution")
        compStrengthLoc = GLES30.glGetUniformLocation(progComposite, "uStrength")
        compCaLoc = GLES30.glGetUniformLocation(progComposite, "uCa")
        compBloomLoc = GLES30.glGetUniformLocation(progComposite, "uBloom")
        compHalationLoc = GLES30.glGetUniformLocation(progComposite, "uHalation")
        compLeakLoc = GLES30.glGetUniformLocation(progComposite, "uLeak")
        compVigLoc = GLES30.glGetUniformLocation(progComposite, "uVignette")
        compGrainLoc = GLES30.glGetUniformLocation(progComposite, "uGrain")
        compGrainSizeLoc = GLES30.glGetUniformLocation(progComposite, "uGrainSize")
        compIsBwLoc = GLES30.glGetUniformLocation(progComposite, "uIsBw")
        compSeedLoc = GLES30.glGetUniformLocation(progComposite, "uSeed")

        lutTexId = create3dTexture()
    }

    fun resize(width: Int, height: Int) {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        if (w == curW && h == curH && fboBase != 0) return

        deleteFbos()
        curW = w
        curH = h
        glowW = (w / 6).coerceAtLeast(32)
        glowH = (h / 6).coerceAtLeast(32)

        val (fb0, tx0) = createHdrFbo(curW, curH)
        fboBase = fb0; texBase = tx0

        val (fbA, txA) = createHdrFbo(glowW, glowH)
        fboGlowA = fbA; texGlowA = txA

        val (fbB, txB) = createHdrFbo(glowW, glowH)
        fboGlowB = fbB; texGlowB = txB
    }

    fun draw(
        inputTexId: Int,
        texMatrix: FloatArray,
        scaleX: Float,
        scaleY: Float,
        film: FilmSpec,
        grainSeed: Float,
        strength: Float = 1f,
        outputFbo: Int = 0
    ) {
        if (fboBase == 0) return

        val s = strength.coerceIn(0f, 1f)
        val lutKey = film.customLutPath ?: film.lutId
        if (lutKey != loadedLutKey) {
            loadedLutKey = lutKey
            hasValidLut = uploadLut3D(film)
        }

        // 按胶卷类型决定减色 CMY 染料密度
        val subtractiveDensity = when (film.category) {
            FilmCategory.SLIDE -> 0.34f
            FilmCategory.NEG -> 0.24f
            FilmCategory.CREATIVE -> 0.22f
            FilmCategory.INSTANT -> 0.18f
            FilmCategory.BW -> 0.0f
            FilmCategory.ALL -> 0.22f
        } * s

        // 按胶卷 ISO 决定银盐颗粒物理尺度
        val grainSize = when {
            film.iso <= 160 -> 0.85f
            film.iso <= 250 -> 1.00f
            film.iso <= 500 -> 1.18f
            film.iso <= 1000 -> 1.42f
            else -> 1.65f
        }
        val isBw = if (film.category == FilmCategory.BW) 1f else 0f

        // ===== Pass 1: 高光肩部 + 原生 3D LUT + 减色染料密度 + 暗部趾部 -> fboBase (RGBA16F) =====
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboBase)
        GLES30.glViewport(0, 0, curW, curH)
        GLES30.glUseProgram(progBase)

        bindQuad(basePosLoc, baseUvLoc)
        GLES30.glUniformMatrix4fv(baseTexMatLoc, 1, false, texMatrix, 0)
        GLES30.glUniform2f(baseScaleLoc, scaleX, scaleY)
        GLES30.glUniform1f(baseLutSizeLoc, if (hasValidLut) lutSize else 0f)
        GLES30.glUniform3f(baseLutMinLoc, lutDomainMin[0], lutDomainMin[1], lutDomainMin[2])
        GLES30.glUniform3f(baseLutMaxLoc, lutDomainMax[0], lutDomainMax[1], lutDomainMax[2])
        GLES30.glUniform1f(baseLutAmtLoc, if (hasValidLut) s else 0f)
        GLES30.glUniform1f(baseStrengthLoc, s)
        GLES30.glUniform1f(baseDensityLoc, subtractiveDensity)
        GLES30.glUniform1f(baseFadeLoc, film.fadeBlack * s)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(
            if (isExternalOes) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES30.GL_TEXTURE_2D,
            inputTexId
        )
        GLES30.glUniform1i(baseInputLoc, 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTexId)
        GLES30.glUniform1i(baseLutLoc, 1)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        unbindQuad(basePosLoc, baseUvLoc)

        val effBloom = film.bloom * s
        val effHalation = film.halation * s
        val needGlow = effBloom > 0.005f || effHalation > 0.005f
        if (needGlow) {
            // ===== Pass 2: 线性光提取（RGB=黑柔，A=高阈值红晕） =====
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboGlowA)
            GLES30.glViewport(0, 0, glowW, glowH)
            GLES30.glUseProgram(progBright)
            bindQuad(brightPosLoc, brightUvLoc)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texBase)
            GLES30.glUniform1i(brightTexLoc, 0)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
            unbindQuad(brightPosLoc, brightUvLoc)

            // ===== Pass 3: 水平高斯散射 =====
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboGlowB)
            GLES30.glUseProgram(progBlur)
            bindQuad(blurPosLoc, blurUvLoc)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texGlowA)
            GLES30.glUniform1i(blurTexLoc, 0)
            GLES30.glUniform2f(blurStepLoc, 1.85f / glowW, 0f)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

            // ===== Pass 4: 垂直高斯散射 =====
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboGlowA)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texGlowB)
            GLES30.glUniform1i(blurTexLoc, 0)
            GLES30.glUniform2f(blurStepLoc, 0f, 1.85f / glowH)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
            unbindQuad(blurPosLoc, blurUvLoc)
        }

        // ===== Pass 5: 最终物理光学合成 =====
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, outputFbo)
        GLES30.glViewport(0, 0, curW, curH)
        GLES30.glUseProgram(progComposite)

        bindQuad(compPosLoc, compUvLoc)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texBase)
        GLES30.glUniform1i(compBaseLoc, 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texGlowA)
        GLES30.glUniform1i(compGlowLoc, 1)

        GLES30.glUniform2f(compResLoc, curW.toFloat(), curH.toFloat())
        GLES30.glUniform1f(compStrengthLoc, s)
        GLES30.glUniform1f(compCaLoc, film.chromaticAberration * s)
        GLES30.glUniform1f(compBloomLoc, if (needGlow) effBloom else 0f)
        GLES30.glUniform1f(compHalationLoc, if (needGlow) effHalation else 0f)
        GLES30.glUniform1f(compLeakLoc, film.leak * s)
        GLES30.glUniform1f(compVigLoc, film.vignette * s)
        GLES30.glUniform1f(compGrainLoc, film.grain * s)
        GLES30.glUniform1f(compGrainSizeLoc, grainSize)
        GLES30.glUniform1f(compIsBwLoc, isBw)
        GLES30.glUniform1f(compSeedLoc, grainSeed)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        unbindQuad(compPosLoc, compUvLoc)
    }

    fun release() {
        deleteFbos()
        if (lutTexId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(lutTexId), 0)
            lutTexId = 0
        }
        listOf(progBase, progBright, progBlur, progComposite).forEach {
            if (it != 0) GLES30.glDeleteProgram(it)
        }
        progBase = 0; progBright = 0; progBlur = 0; progComposite = 0
    }

    private fun deleteFbos() {
        val fbos = intArrayOf(fboBase, fboGlowA, fboGlowB).filter { it != 0 }.toIntArray()
        if (fbos.isNotEmpty()) GLES30.glDeleteFramebuffers(fbos.size, fbos, 0)
        val texs = intArrayOf(texBase, texGlowA, texGlowB).filter { it != 0 }.toIntArray()
        if (texs.isNotEmpty()) GLES30.glDeleteTextures(texs.size, texs, 0)
        fboBase = 0; texBase = 0
        fboGlowA = 0; texGlowA = 0
        fboGlowB = 0; texGlowB = 0
    }

    /** 仅在 GPU 明确声明支持浮点颜色缓冲扩展时启用 RGBA16F，规避部分天玑 Mali/旧驱动黑屏 */
    private fun createHdrFbo(w: Int, h: Int): Pair<Int, Int> {
        val tex = create2dTexture()
        val fboArr = IntArray(1)
        GLES30.glGenFramebuffers(1, fboArr, 0)
        val fbo = fboArr[0]

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        var floatOk = false
        if (supportsFloatFbo) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, w, h, 0,
                GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, null
            )
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0
            )
            floatOk = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE
        }

        if (!floatOk) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
            )
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0
            )
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return fbo to tex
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

    private fun create3dTexture(): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, ids[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        return ids[0]
    }

    private fun uploadLut3D(film: FilmSpec): Boolean {
        val lut = CubeLutConverter.loadLutForFilm(context, film) ?: return false
        return try {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTexId)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)

            // 清空历史错误标志
            while (GLES30.glGetError() != GLES30.GL_NO_ERROR) { /* drain */ }

            if (lut.rgbaFloatBuffer != null) {
                lut.rgbaFloatBuffer.rewind()
                GLES30.glTexImage3D(
                    GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGBA16F,
                    lut.size, lut.size, lut.size, 0,
                    GLES30.GL_RGBA, GLES30.GL_FLOAT, lut.rgbaFloatBuffer
                )
                if (GLES30.glGetError() != GLES30.GL_NO_ERROR) {
                    // 兜底降级为 RGBA8 3D 纹理
                    val fallbackBytes = CubeLutConverter.floatLutToByteBuffer(lut)
                    GLES30.glTexImage3D(
                        GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGBA8,
                        lut.size, lut.size, lut.size, 0,
                        GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, fallbackBytes
                    )
                }
            } else if (lut.rgbaByteBuffer != null) {
                lut.rgbaByteBuffer.rewind()
                GLES30.glTexImage3D(
                    GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGBA8,
                    lut.size, lut.size, lut.size, 0,
                    GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, lut.rgbaByteBuffer
                )
            } else {
                return false
            }

            lutSize = lut.size.toFloat()
            lutDomainMin = lut.domainMin
            lutDomainMax = lut.domainMax
            true
        } catch (e: Exception) {
            Log.e("RetroCamGL", "上传 3D LUT 失败: ${film.customLutPath ?: film.lutId}", e)
            false
        }
    }

    private fun bindQuad(posLoc: Int, uvLoc: Int) {
        GLES30.glEnableVertexAttribArray(posLoc)
        GLES30.glVertexAttribPointer(posLoc, 2, GLES30.GL_FLOAT, false, 0, fullQuadPos)
        GLES30.glEnableVertexAttribArray(uvLoc)
        GLES30.glVertexAttribPointer(uvLoc, 2, GLES30.GL_FLOAT, false, 0, fullQuadUv)
    }

    private fun unbindQuad(posLoc: Int, uvLoc: Int) {
        GLES30.glDisableVertexAttribArray(posLoc)
        GLES30.glDisableVertexAttribArray(uvLoc)
    }

    private fun createBaseProgram(isExternalOes: Boolean): Int {
        if (!isExternalOes) {
            return createProgram(VS_BASE, buildFsBase(externalExt = null))
        }
        // 标准 GLES 3.0 外部纹理扩展，若遇极老旧驱动自动尝试旧扩展名
        val prog = tryCreateProgram(VS_BASE, buildFsBase("GL_OES_EGL_image_external_essl3"))
        if (prog != 0) return prog
        Log.w("RetroCamGL", "回退尝试 GL_OES_EGL_image_external")
        return createProgram(VS_BASE, buildFsBase("GL_OES_EGL_image_external"))
    }

    private fun createProgram(vsCode: String, fsCode: String): Int {
        return tryCreateProgram(vsCode, fsCode)
    }

    private fun tryCreateProgram(vsCode: String, fsCode: String): Int {
        fun compile(type: Int, src: String): Int {
            val id = GLES30.glCreateShader(type)
            GLES30.glShaderSource(id, src)
            GLES30.glCompileShader(id)
            val status = IntArray(1)
            GLES30.glGetShaderiv(id, GLES30.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                Log.e("RetroCamGL", "Shader 编译失败:\n${GLES30.glGetShaderInfoLog(id)}")
                GLES30.glDeleteShader(id)
                return 0
            }
            return id
        }
        val vs = compile(GLES30.GL_VERTEX_SHADER, vsCode)
        val fs = compile(GLES30.GL_FRAGMENT_SHADER, fsCode)
        if (vs == 0 || fs == 0) {
            if (vs != 0) GLES30.glDeleteShader(vs)
            if (fs != 0) GLES30.glDeleteShader(fs)
            return 0
        }
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)

        val linkStatus = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            Log.e("RetroCamGL", "Program 链接失败:\n${GLES30.glGetProgramInfoLog(prog)}")
            GLES30.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    private fun floatBufferOf(vararg values: Float): FloatBuffer =
        ByteBuffer.allocateDirect(values.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(values)
            .apply { position(0) }

    companion object {
        private const val VS_BASE = """#version 300 es
in vec2 aPosition;
in vec2 aTexCoord;
uniform mat4 uTexMatrix;
uniform vec2 uScale;
out vec2 vUv;
void main() {
    vUv = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
    gl_Position = vec4(aPosition * uScale, 0.0, 1.0);
}
"""

        private const val VS_SCREEN = """#version 300 es
in vec2 aPosition;
in vec2 aTexCoord;
out vec2 vUv;
void main() {
    vUv = aTexCoord;
    gl_Position = vec4(aPosition, 0.0, 1.0);
}
"""

        private fun buildFsBase(externalExt: String?): String {
            val ext = if (externalExt != null) "#extension $externalExt : require\n" else ""
            val samplerType = if (externalExt != null) "samplerExternalOES" else "sampler2D"
            return """#version 300 es
${ext}precision highp float;
in vec2 vUv;
out vec4 fragColor;

uniform $samplerType uInputTex;
uniform highp sampler3D uLutTex;
uniform float uLutSize;
uniform vec3 uLutDomainMin;
uniform vec3 uLutDomainMax;
uniform float uLutAmount;
uniform float uStrength;
uniform float uDensity;
uniform float uFadeBlack;

vec3 srgbToLin(vec3 c) {
    return pow(max(c, vec3(0.00001)), vec3(2.2));
}

vec3 linToSrgb(vec3 c) {
    return pow(max(c, vec3(0.000001)), vec3(1.0 / 2.2));
}

void main() {
    vec3 raw = clamp(texture(uInputTex, vUv).rgb, 0.0, 1.0);

    // 1. 线性光高光肩部滚落 + 高光自然去饱和
    vec3 c = raw;
    if (uStrength > 0.001) {
        vec3 lin = srgbToLin(raw);
        float knee = 0.55;
        vec3 basePart = min(lin, vec3(knee));
        vec3 over = max(lin - knee, vec3(0.0)) / (1.0 - knee);
        vec3 rolled = basePart + (1.0 - knee) * (over / (1.0 + 0.35 * over));
        float hiLuma = dot(rolled, vec3(0.2126, 0.7152, 0.0722));
        float hiDesat = smoothstep(0.56, 0.92, hiLuma) * 0.24;
        rolled = mix(rolled, vec3(hiLuma), hiDesat);
        c = mix(raw, linToSrgb(rolled), uStrength * 0.85);
    }

    // 2. GLES 3.0 硬件原生 3D LUT 三线性插值（自动适配任意尺寸 17³/33³/64³/65³ 与 DOMAIN 范围）
    vec3 col = c;
    if (uLutAmount > 0.001 && uLutSize > 1.5) {
        vec3 dSpan = max(uLutDomainMax - uLutDomainMin, vec3(0.00001));
        vec3 dCoord = clamp((c - uLutDomainMin) / dSpan, 0.0, 1.0);
        vec3 lutCoord = (dCoord * (uLutSize - 1.0) + 0.5) / uLutSize;
        vec3 lutCol = texture(uLutTex, lutCoord).rgb;
        col = mix(c, lutCol, uLutAmount);
    }

    // 3. 减色 CMY 染料密度
    if (uDensity > 0.001) {
        vec3 linCol = srgbToLin(max(col, vec3(0.0)));
        float maxC = max(linCol.r, max(linCol.g, linCol.b));
        float minC = min(linCol.r, min(linCol.g, linCol.b));
        float chroma = maxC - minC;
        float atten = max(1.0 - chroma * uDensity, 0.58);
        col = linToSrgb(linCol * atten);
    }

    // 4. 真实暗部趾部（D-min 片基灰雾）
    if (uFadeBlack > 0.001) {
        float luma = dot(max(col, vec3(0.0)), vec3(0.2126, 0.7152, 0.0722));
        float toe = exp(-luma * 4.8);
        vec3 dMinTint = vec3(0.95, 1.00, 1.06) * (uFadeBlack * 1.15);
        col = col + dMinTint * toe * (1.0 - clamp(col, 0.0, 1.0));
    }

    // 在 RGBA16F 下保留柔和的高光余量（最高 2.0），供后续黑柔/红晕在线性光空间完整散射
    fragColor = vec4(clamp(col, 0.0, 2.0), 1.0);
}
"""
        }

        // Pass 2：线性光双通道提取（RGB = 柔和黑柔，A = 高阈值点光源红晕能量）
        private const val FS_BRIGHT_EXTRACT = """#version 300 es
precision highp float;
in vec2 vUv;
out vec4 fragColor;
uniform sampler2D uTex;

void main() {
    vec3 c = max(texture(uTex, vUv).rgb, vec3(0.0));
    vec3 lin = pow(max(c, vec3(0.0001)), vec3(2.2));
    float luma = dot(lin, vec3(0.2126, 0.7152, 0.0722));

    float bloomMask = smoothstep(0.34, 0.96, luma);

    float haloLuma = dot(lin, vec3(0.42, 0.48, 0.10));
    float haloMask = pow(smoothstep(0.60, 0.98, haloLuma), 1.6);

    fragColor = vec4(lin * bloomMask, haloMask);
}
"""

        // Pass 3 & 4：RGBA 四通道 9-tap 分离式高斯散射
        private const val FS_GAUSSIAN_BLUR = """#version 300 es
precision highp float;
in vec2 vUv;
out vec4 fragColor;
uniform sampler2D uTex;
uniform vec2 uTexelStep;

void main() {
    vec4 sum = texture(uTex, vUv) * 0.227027;
    sum += texture(uTex, vUv + uTexelStep * 1.0) * 0.1945946;
    sum += texture(uTex, vUv - uTexelStep * 1.0) * 0.1945946;
    sum += texture(uTex, vUv + uTexelStep * 2.0) * 0.1216216;
    sum += texture(uTex, vUv - uTexelStep * 2.0) * 0.1216216;
    sum += texture(uTex, vUv + uTexelStep * 3.0) * 0.054054;
    sum += texture(uTex, vUv - uTexelStep * 3.0) * 0.054054;
    sum += texture(uTex, vUv + uTexelStep * 4.0) * 0.016216;
    sum += texture(uTex, vUv - uTexelStep * 4.0) * 0.016216;
    fragColor = sum;
}
"""

        // Pass 5：乳剂 MTF + 径向色散 + 线性光黑柔/真红晕 + 漏光 + 暗角 + 32-bit 整数无伪影银盐颗粒
        private const val FS_COMPOSITE = """#version 300 es
precision highp float;
in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uBaseTex;
uniform sampler2D uGlowTex;
uniform vec2 uResolution;
uniform float uStrength;
uniform float uCa;
uniform float uBloom;
uniform float uHalation;
uniform float uLeak;
uniform float uVignette;
uniform float uGrain;
uniform float uGrainSize;
uniform float uIsBw;
uniform float uSeed;

// GLES 3.0 真 32-bit 无符号整数 PCG 哈希：彻底消除浮点哈希在高清大图上的周期条纹
float hash12(vec2 p) {
    uvec2 q = uvec2(ivec2(floor(p)) + ivec2(1048576));
    q = q * 1664525u + 1013904223u;
    q.x += q.y * 1664525u;
    q.y += q.x * 1664525u;
    q = q ^ (q >> 16u);
    q.x += q.y * 1664525u;
    q.y += q.x * 1664525u;
    q = q ^ (q >> 16u);
    return float(q.x & 0x00FFFFFFu) * (1.0 / 16777216.0);
}

float vnoise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    vec2 u = f * f * (3.0 - 2.0 * f);
    float a = hash12(i);
    float b = hash12(i + vec2(1.0, 0.0));
    float c = hash12(i + vec2(0.0, 1.0));
    float d = hash12(i + vec2(1.0, 1.0));
    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

float filmGrainSample(vec2 uvCoord, vec2 seedOff) {
    float fine = vnoise(uvCoord * 1.85 + seedOff);
    float mid  = vnoise(uvCoord * 1.00 + seedOff * 1.37);
    float clump = vnoise(uvCoord * 0.52 + seedOff * 0.73);
    return (fine * 0.42 + mid * 0.38 + clump * 0.20) - 0.5;
}

vec3 srgbToLin(vec3 c) {
    return pow(max(c, vec3(0.0001)), vec3(2.2));
}

vec3 linToSrgb(vec3 c) {
    return pow(max(c, vec3(0.0001)), vec3(1.0 / 2.2));
}

vec3 screenBlend(vec3 base, vec3 blend) {
    return 1.0 - (1.0 - clamp(base, 0.0, 1.0)) * (1.0 - clamp(blend, 0.0, 1.0));
}

void main() {
    vec2 dir = vUv - 0.5;
    float distSq = dot(dir, dir);

    // 1. 径向色散 + 光学乳剂 MTF 微柔化
    vec3 col;
    if (uCa > 0.005) {
        vec2 caOff = dir * distSq * uCa * 0.020;
        col.r = texture(uBaseTex, clamp(vUv + caOff, 0.0, 1.0)).r;
        col.g = texture(uBaseTex, vUv).g;
        col.b = texture(uBaseTex, clamp(vUv - caOff, 0.0, 1.0)).b;
    } else {
        col = texture(uBaseTex, vUv).rgb;
    }

    if (uStrength > 0.005) {
        float minRes = min(uResolution.x, uResolution.y);
        vec2 softStep = (max(0.75, minRes / 1150.0)) / uResolution;
        vec3 mtf = (
            texture(uBaseTex, vUv + vec2( softStep.x,  softStep.y)).rgb +
            texture(uBaseTex, vUv + vec2(-softStep.x,  softStep.y)).rgb +
            texture(uBaseTex, vUv + vec2( softStep.x, -softStep.y)).rgb +
            texture(uBaseTex, vUv + vec2(-softStep.x, -softStep.y)).rgb
        ) * 0.25;
        col = mix(col, mtf, 0.22 * uStrength);
    }

    // 2. 线性光物理光学叠加：黑柔 Bloom + 片基背散射红晕 Halation
    if (uBloom > 0.005 || uHalation > 0.005) {
        vec4 glow = texture(uGlowTex, vUv);
        vec3 lin = srgbToLin(max(col, vec3(0.0)));

        if (uBloom > 0.005) {
            vec3 bloomEnergy = glow.rgb * vec3(1.04, 1.00, 0.93) * (uBloom * 0.72);
            lin += bloomEnergy;
        }

        if (uHalation > 0.005) {
            float h = glow.a;
            float baseLuma = dot(lin, vec3(0.2126, 0.7152, 0.0722));
            float edgeReveal = 1.0 - smoothstep(0.55, 0.98, baseLuma) * 0.55;
            vec3 outerRed = vec3(1.00, 0.11, 0.02) * h;
            vec3 innerOrange = vec3(1.00, 0.42, 0.07) * (h * h * 0.85);
            lin += (outerRed + innerOrange) * (uHalation * 1.45 * edgeReveal);
        }

        lin = lin / (1.0 + max(lin - 0.82, vec3(0.0)) * 0.55);
        col = linToSrgb(lin);
    } else {
        col = clamp(col, 0.0, 1.0);
    }

    // 3. 暖橙胶片漏光
    if (uLeak > 0.005) {
        float d1 = length((vUv - vec2(0.0, 0.88)) * vec2(1.0, 1.25));
        float l1 = smoothstep(0.72, 0.0, d1);
        vec3 leak1 = mix(vec3(1.0, 0.24, 0.12), vec3(1.0, 0.48, 0.16), l1) * l1 * l1 * 0.85;

        float d2 = length((vUv - vec2(1.0, 0.05)) * vec2(1.2, 1.4));
        float l2 = smoothstep(0.55, 0.0, d2);
        vec3 leak2 = vec3(1.0, 0.67, 0.24) * l2 * l2 * 0.45;

        col = screenBlend(col, (leak1 + leak2) * uLeak);
    }

    // 4. 光学暗角
    if (uVignette > 0.005) {
        float r = length(dir * vec2(1.0, 1.12));
        float vig = smoothstep(0.92, 0.20, r);
        col *= mix(1.0 - uVignette * 0.78, 1.0, vig);
    }

    // 5. ISO 联动多尺度有机银盐颗粒
    if (uGrain > 0.005) {
        float minDim = min(uResolution.x, uResolution.y);
        vec2 aspectUv = vUv * (uResolution / minDim);
        float freq = 520.0 / max(uGrainSize, 0.5);
        vec2 gUv = aspectUv * freq;

        vec2 seedBase = vec2(uSeed * 17.3, uSeed * 31.7);
        float monoGrain = filmGrainSample(gUv, seedBase);

        vec3 grainVec;
        if (uIsBw > 0.5) {
            grainVec = vec3(monoGrain);
        } else {
            float gR = filmGrainSample(gUv * 0.96, seedBase + vec2(19.1, 7.3));
            float gB = filmGrainSample(gUv * 0.86, seedBase + vec2(5.7, 23.9));
            grainVec = vec3(
                monoGrain * 0.82 + gR * 0.18,
                monoGrain * 0.88 + gR * 0.06 + gB * 0.06,
                monoGrain * 0.78 + gB * 0.22
            );
        }

        float luma = dot(col, vec3(0.2126, 0.7152, 0.0722));
        float shadowMask = smoothstep(0.02, 0.24, luma);
        float highlightMask = 1.0 - smoothstep(0.68, 0.98, luma);
        float response = (0.16 + 0.84 * shadowMask) * (0.12 + 0.88 * highlightMask);

        col += grainVec * (uGrain * 0.34) * response;
    }

    fragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
}
"""
    }
}
