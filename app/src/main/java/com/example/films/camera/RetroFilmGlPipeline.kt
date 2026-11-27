package com.example.films.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.util.Log
import com.example.films.model.FilmCategory
import com.example.films.model.FilmSpec
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * 5-Pass 物理级复古胶片光学渲染管线（OpenGL ES 2.0）
 * - Pass 1 : 线性高光肩部 + 64³ HaldCLUT + 减色 CMY 染料密度 + 指数片基趾部
 * - Pass 2 : 线性光双通道提取（RGB = 柔焦黑柔，Alpha = 高阈值点光源红晕）
 * - Pass 3/4 : RGBA 分离式大半径高斯散射
 * - Pass 5 : 乳剂 MTF 微柔化 + 径向色散 + 线性光黑柔/真红晕 + 漏光/暗角 + ISO 联动多尺度有机银盐颗粒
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
    private var loadedLutId: String? = null
    private var hasValidLut = false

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
        loadedLutId = null
        hasValidLut = false
        curW = 0
        curH = 0
        fboBase = 0; texBase = 0
        fboGlowA = 0; texGlowA = 0
        fboGlowB = 0; texGlowB = 0

        progBase = createProgram(VS_BASE, buildFsBase(isExternalOes))
        basePosLoc = GLES20.glGetAttribLocation(progBase, "aPosition")
        baseUvLoc = GLES20.glGetAttribLocation(progBase, "aTexCoord")
        baseTexMatLoc = GLES20.glGetUniformLocation(progBase, "uTexMatrix")
        baseScaleLoc = GLES20.glGetUniformLocation(progBase, "uScale")
        baseInputLoc = GLES20.glGetUniformLocation(progBase, "uInputTex")
        baseLutLoc = GLES20.glGetUniformLocation(progBase, "uLutTex")
        baseLutAmtLoc = GLES20.glGetUniformLocation(progBase, "uLutAmount")
        baseStrengthLoc = GLES20.glGetUniformLocation(progBase, "uStrength")
        baseDensityLoc = GLES20.glGetUniformLocation(progBase, "uDensity")
        baseFadeLoc = GLES20.glGetUniformLocation(progBase, "uFadeBlack")

        progBright = createProgram(VS_SCREEN, FS_BRIGHT_EXTRACT)
        brightPosLoc = GLES20.glGetAttribLocation(progBright, "aPosition")
        brightUvLoc = GLES20.glGetAttribLocation(progBright, "aTexCoord")
        brightTexLoc = GLES20.glGetUniformLocation(progBright, "uTex")

        progBlur = createProgram(VS_SCREEN, FS_GAUSSIAN_BLUR)
        blurPosLoc = GLES20.glGetAttribLocation(progBlur, "aPosition")
        blurUvLoc = GLES20.glGetAttribLocation(progBlur, "aTexCoord")
        blurTexLoc = GLES20.glGetUniformLocation(progBlur, "uTex")
        blurStepLoc = GLES20.glGetUniformLocation(progBlur, "uTexelStep")

        progComposite = createProgram(VS_SCREEN, FS_COMPOSITE)
        compPosLoc = GLES20.glGetAttribLocation(progComposite, "aPosition")
        compUvLoc = GLES20.glGetAttribLocation(progComposite, "aTexCoord")
        compBaseLoc = GLES20.glGetUniformLocation(progComposite, "uBaseTex")
        compGlowLoc = GLES20.glGetUniformLocation(progComposite, "uGlowTex")
        compResLoc = GLES20.glGetUniformLocation(progComposite, "uResolution")
        compStrengthLoc = GLES20.glGetUniformLocation(progComposite, "uStrength")
        compCaLoc = GLES20.glGetUniformLocation(progComposite, "uCa")
        compBloomLoc = GLES20.glGetUniformLocation(progComposite, "uBloom")
        compHalationLoc = GLES20.glGetUniformLocation(progComposite, "uHalation")
        compLeakLoc = GLES20.glGetUniformLocation(progComposite, "uLeak")
        compVigLoc = GLES20.glGetUniformLocation(progComposite, "uVignette")
        compGrainLoc = GLES20.glGetUniformLocation(progComposite, "uGrain")
        compGrainSizeLoc = GLES20.glGetUniformLocation(progComposite, "uGrainSize")
        compIsBwLoc = GLES20.glGetUniformLocation(progComposite, "uIsBw")
        compSeedLoc = GLES20.glGetUniformLocation(progComposite, "uSeed")

        lutTexId = create2dTexture()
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

        val (fb0, tx0) = createFbo(curW, curH)
        fboBase = fb0; texBase = tx0

        val (fbA, txA) = createFbo(glowW, glowH)
        fboGlowA = fbA; texGlowA = txA

        val (fbB, txB) = createFbo(glowW, glowH)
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
        if (lutKey != loadedLutId) {
            loadedLutId = lutKey
            hasValidLut = uploadLut(film)
        }

        // 按胶卷类型决定减色 CMY 染料密度（反转片最油润深沉，彩负适中，黑白不压暗）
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

        // ===== Pass 1: 高光肩部 + HaldCLUT + 减色染料密度 + 暗部趾部 -> fboBase =====
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboBase)
        GLES20.glViewport(0, 0, curW, curH)
        GLES20.glUseProgram(progBase)

        bindQuad(basePosLoc, baseUvLoc)
        GLES20.glUniformMatrix4fv(baseTexMatLoc, 1, false, texMatrix, 0)
        GLES20.glUniform2f(baseScaleLoc, scaleX, scaleY)
        GLES20.glUniform1f(baseLutAmtLoc, if (hasValidLut) s else 0f)
        GLES20.glUniform1f(baseStrengthLoc, s)
        GLES20.glUniform1f(baseDensityLoc, subtractiveDensity)
        GLES20.glUniform1f(baseFadeLoc, film.fadeBlack * s)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(
            if (isExternalOes) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES20.GL_TEXTURE_2D,
            inputTexId
        )
        GLES20.glUniform1i(baseInputLoc, 0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTexId)
        GLES20.glUniform1i(baseLutLoc, 1)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        unbindQuad(basePosLoc, baseUvLoc)

        val effBloom = film.bloom * s
        val effHalation = film.halation * s
        val needGlow = effBloom > 0.005f || effHalation > 0.005f
        if (needGlow) {
            // ===== Pass 2: 线性光提取（RGB=黑柔，A=高阈值红晕） =====
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboGlowA)
            GLES20.glViewport(0, 0, glowW, glowH)
            GLES20.glUseProgram(progBright)
            bindQuad(brightPosLoc, brightUvLoc)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texBase)
            GLES20.glUniform1i(brightTexLoc, 0)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            unbindQuad(brightPosLoc, brightUvLoc)

            // ===== Pass 3: 水平高斯散射（RGBA 四通道同步模糊） =====
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboGlowB)
            GLES20.glUseProgram(progBlur)
            bindQuad(blurPosLoc, blurUvLoc)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texGlowA)
            GLES20.glUniform1i(blurTexLoc, 0)
            GLES20.glUniform2f(blurStepLoc, 1.85f / glowW, 0f)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            // ===== Pass 4: 垂直高斯散射 =====
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboGlowA)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texGlowB)
            GLES20.glUniform1i(blurTexLoc, 0)
            GLES20.glUniform2f(blurStepLoc, 0f, 1.85f / glowH)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            unbindQuad(blurPosLoc, blurUvLoc)
        }

        // ===== Pass 5: 最终物理光学合成 =====
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outputFbo)
        GLES20.glViewport(0, 0, curW, curH)
        GLES20.glUseProgram(progComposite)

        bindQuad(compPosLoc, compUvLoc)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texBase)
        GLES20.glUniform1i(compBaseLoc, 0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texGlowA)
        GLES20.glUniform1i(compGlowLoc, 1)

        GLES20.glUniform2f(compResLoc, curW.toFloat(), curH.toFloat())
        GLES20.glUniform1f(compStrengthLoc, s)
        GLES20.glUniform1f(compCaLoc, film.chromaticAberration * s)
        GLES20.glUniform1f(compBloomLoc, if (needGlow) effBloom else 0f)
        GLES20.glUniform1f(compHalationLoc, if (needGlow) effHalation else 0f)
        GLES20.glUniform1f(compLeakLoc, film.leak * s)
        GLES20.glUniform1f(compVigLoc, film.vignette * s)
        GLES20.glUniform1f(compGrainLoc, film.grain * s)
        GLES20.glUniform1f(compGrainSizeLoc, grainSize)
        GLES20.glUniform1f(compIsBwLoc, isBw)
        GLES20.glUniform1f(compSeedLoc, grainSeed)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        unbindQuad(compPosLoc, compUvLoc)
    }

    fun release() {
        deleteFbos()
        if (lutTexId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(lutTexId), 0)
            lutTexId = 0
        }
        listOf(progBase, progBright, progBlur, progComposite).forEach {
            if (it != 0) GLES20.glDeleteProgram(it)
        }
        progBase = 0; progBright = 0; progBlur = 0; progComposite = 0
    }

    private fun deleteFbos() {
        val fbos = intArrayOf(fboBase, fboGlowA, fboGlowB).filter { it != 0 }.toIntArray()
        if (fbos.isNotEmpty()) GLES20.glDeleteFramebuffers(fbos.size, fbos, 0)
        val texs = intArrayOf(texBase, texGlowA, texGlowB).filter { it != 0 }.toIntArray()
        if (texs.isNotEmpty()) GLES20.glDeleteTextures(texs.size, texs, 0)
        fboBase = 0; texBase = 0
        fboGlowA = 0; texGlowA = 0
        fboGlowB = 0; texGlowB = 0
    }

    private fun createFbo(w: Int, h: Int): Pair<Int, Int> {
        val tex = create2dTexture()
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
        )
        val fboArr = IntArray(1)
        GLES20.glGenFramebuffers(1, fboArr, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboArr[0])
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex, 0
        )
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        return fboArr[0] to tex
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

    private fun uploadLut(film: FilmSpec): Boolean {
        return try {
            val opts = BitmapFactory.Options().apply {
                inScaled = false
                inPremultiplied = false
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val customPath = film.customLutPath
            val bmp = if (!customPath.isNullOrBlank()) {
                BitmapFactory.decodeFile(customPath, opts)
            } else {
                context.assets.open("luts/${film.lutId}.png").use {
                    BitmapFactory.decodeStream(it, null, opts)
                }
            } ?: return false
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTexId)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            bmp.recycle()
            true
        } catch (e: Exception) {
            Log.w("RetroCam", "加载 LUT 失败: ${film.customLutPath ?: film.lutId}", e)
            false
        }
    }

    private fun bindQuad(posLoc: Int, uvLoc: Int) {
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 0, fullQuadPos)
        GLES20.glEnableVertexAttribArray(uvLoc)
        GLES20.glVertexAttribPointer(uvLoc, 2, GLES20.GL_FLOAT, false, 0, fullQuadUv)
    }

    private fun unbindQuad(posLoc: Int, uvLoc: Int) {
        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDisableVertexAttribArray(uvLoc)
    }

    private fun createProgram(vsCode: String, fsCode: String): Int {
        fun compile(type: Int, src: String): Int {
            val id = GLES20.glCreateShader(type)
            GLES20.glShaderSource(id, src)
            GLES20.glCompileShader(id)
            val status = IntArray(1)
            GLES20.glGetShaderiv(id, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                Log.e("RetroCamGL", "Shader 编译失败:\n${GLES20.glGetShaderInfoLog(id)}")
            }
            return id
        }
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, compile(GLES20.GL_VERTEX_SHADER, vsCode))
        GLES20.glAttachShader(prog, compile(GLES20.GL_FRAGMENT_SHADER, fsCode))
        GLES20.glLinkProgram(prog)
        return prog
    }

    private fun floatBufferOf(vararg values: Float): FloatBuffer =
        ByteBuffer.allocateDirect(values.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(values)
            .apply { position(0) }

    companion object {
        private const val VS_BASE = """
            attribute vec2 aPosition;
            attribute vec2 aTexCoord;
            uniform mat4 uTexMatrix;
            uniform vec2 uScale;
            varying vec2 vUv;
            void main() {
                vUv = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
                gl_Position = vec4(aPosition * uScale, 0.0, 1.0);
            }
        """

        private const val VS_SCREEN = """
            attribute vec2 aPosition;
            attribute vec2 aTexCoord;
            varying vec2 vUv;
            void main() {
                vUv = aTexCoord;
                gl_Position = vec4(aPosition, 0.0, 1.0);
            }
        """

        private fun buildFsBase(isExternalOes: Boolean): String {
            val ext = if (isExternalOes) "#extension GL_OES_EGL_image_external : require\n" else ""
            val samplerType = if (isExternalOes) "samplerExternalOES" else "sampler2D"
            return """
                ${ext}precision highp float;
                varying vec2 vUv;
                uniform $samplerType uInputTex;
                uniform sampler2D uLutTex;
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

                vec3 sampleLut(float r, float g, float b) {
                    float idx = g * 64.0 + b * 4096.0;
                    vec2 coord = vec2(mod(idx, 512.0) + r + 0.5, floor(idx / 512.0) + 0.5) / 512.0;
                    return texture2D(uLutTex, coord).rgb;
                }

                void main() {
                    vec3 raw = clamp(texture2D(uInputTex, vUv).rgb, 0.0, 1.0);

                // 1. 线性光高光肩部滚落 + 高光自然去饱和（暗部/中间调原样保留，仅压缩亮部肩区）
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

                    // 2. 64^3 HaldCLUT 三线性套色
                    vec3 s = clamp(c, 0.0, 1.0) * 63.0;
                    float g0 = floor(s.g);
                    float g1 = min(g0 + 1.0, 63.0);
                    float b0 = floor(s.b);
                    float b1 = min(b0 + 1.0, 63.0);
                    float fg = s.g - g0;
                    float fb = s.b - b0;

                    vec3 lutCol = mix(
                        mix(sampleLut(s.r, g0, b0), sampleLut(s.r, g1, b0), fg),
                        mix(sampleLut(s.r, g0, b1), sampleLut(s.r, g1, b1), fg),
                        fb
                    );
                    vec3 col = mix(c, lutCol, uLutAmount);

                    // 3. 减色 CMY 染料密度（颜色越饱和染料层越厚，明度自然下沉，出胶片油润厚重感）
                    if (uDensity > 0.001) {
                        vec3 linCol = srgbToLin(col);
                        float maxC = max(linCol.r, max(linCol.g, linCol.b));
                        float minC = min(linCol.r, min(linCol.g, linCol.b));
                        float chroma = maxC - minC;
                        float atten = max(1.0 - chroma * uDensity, 0.58);
                        col = linToSrgb(linCol * atten);
                    }

                    // 4. 真实暗部趾部（D-min 片基灰雾仅作用在极暗部，中亮部保持扎实通透）
                    if (uFadeBlack > 0.001) {
                        float luma = dot(col, vec3(0.2126, 0.7152, 0.0722));
                        float toe = exp(-luma * 4.8);
                        vec3 dMinTint = vec3(0.95, 1.00, 1.06) * (uFadeBlack * 1.15);
                        col = col + dMinTint * toe * (1.0 - col);
                    }

                    gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
                }
            """.trimIndent()
        }

        // Pass 2：在线性光空间分通道提取（RGB = 柔和光学黑柔，A = 高阈值点光源红晕能量）
        private const val FS_BRIGHT_EXTRACT = """
            precision highp float;
            varying vec2 vUv;
            uniform sampler2D uTex;
            void main() {
                vec3 c = texture2D(uTex, vUv).rgb;
                vec3 lin = pow(max(c, vec3(0.0001)), vec3(2.2));
                float luma = dot(lin, vec3(0.2126, 0.7152, 0.0722));

                // 黑柔：线性亮部柔和弥散
                float bloomMask = smoothstep(0.34, 0.96, luma);

                // 红晕：仅对强点光源 / 逆光硬边缘激发（不让普通阴天和白墙泛红）
                float haloLuma = dot(lin, vec3(0.42, 0.48, 0.10));
                float haloMask = pow(smoothstep(0.60, 0.98, haloLuma), 1.6);

                gl_FragColor = vec4(lin * bloomMask, haloMask);
            }
        """

        // Pass 3 & 4：RGBA 四通道 9-tap 分离式高斯散射
        private const val FS_GAUSSIAN_BLUR = """
            precision highp float;
            varying vec2 vUv;
            uniform sampler2D uTex;
            uniform vec2 uTexelStep;
            void main() {
                vec4 sum = texture2D(uTex, vUv) * 0.227027;
                sum += texture2D(uTex, vUv + uTexelStep * 1.0) * 0.1945946;
                sum += texture2D(uTex, vUv - uTexelStep * 1.0) * 0.1945946;
                sum += texture2D(uTex, vUv + uTexelStep * 2.0) * 0.1216216;
                sum += texture2D(uTex, vUv - uTexelStep * 2.0) * 0.1216216;
                sum += texture2D(uTex, vUv + uTexelStep * 3.0) * 0.054054;
                sum += texture2D(uTex, vUv - uTexelStep * 3.0) * 0.054054;
                sum += texture2D(uTex, vUv + uTexelStep * 4.0) * 0.016216;
                sum += texture2D(uTex, vUv - uTexelStep * 4.0) * 0.016216;
                gl_FragColor = sum;
            }
        """

        // Pass 5：乳剂 MTF 微柔化 + 径向色散 + 线性光黑柔/真红晕 + 漏光 + 暗角 + 多尺度有机银盐颗粒
        private const val FS_COMPOSITE = """
            precision highp float;
            varying vec2 vUv;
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

            float hash12(vec2 p) {
                vec3 p3 = fract(vec3(p.xyx) * 0.1031);
                p3 += dot(p3, p3.yzx + 33.33);
                return fract((p3.x + p3.y) * p3.z);
            }

            // 平滑二维值噪声：消除硬方块感，构造有机颗粒团簇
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

            // 三频段近似高斯分布的有机银盐团簇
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
                return 1.0 - (1.0 - base) * (1.0 - clamp(blend, 0.0, 1.0));
            }

            void main() {
                vec2 dir = vUv - 0.5;
                float distSq = dot(dir, dir);

                // 1. 径向色散 + 光学乳剂 MTF 微柔化（抹掉传感器残留像素锐边）
                vec3 col;
                if (uCa > 0.005) {
                    vec2 caOff = dir * distSq * uCa * 0.020;
                    col.r = texture2D(uBaseTex, clamp(vUv + caOff, 0.0, 1.0)).r;
                    col.g = texture2D(uBaseTex, vUv).g;
                    col.b = texture2D(uBaseTex, clamp(vUv - caOff, 0.0, 1.0)).b;
                } else {
                    col = texture2D(uBaseTex, vUv).rgb;
                }

                if (uStrength > 0.005) {
                    float minRes = min(uResolution.x, uResolution.y);
                    vec2 softStep = (max(0.75, minRes / 1150.0)) / uResolution;
                    vec3 mtf = (
                        texture2D(uBaseTex, vUv + vec2( softStep.x,  softStep.y)).rgb +
                        texture2D(uBaseTex, vUv + vec2(-softStep.x,  softStep.y)).rgb +
                        texture2D(uBaseTex, vUv + vec2( softStep.x, -softStep.y)).rgb +
                        texture2D(uBaseTex, vUv + vec2(-softStep.x, -softStep.y)).rgb
                    ) * 0.25;
                    col = mix(col, mtf, 0.22 * uStrength);
                }

                // 2. 线性光物理光学叠加：黑柔 Bloom + 片基背散射红晕 Halation
                if (uBloom > 0.005 || uHalation > 0.005) {
                    vec4 glow = texture2D(uGlowTex, vUv);
                    vec3 lin = srgbToLin(col);

                    if (uBloom > 0.005) {
                        vec3 bloomEnergy = glow.rgb * vec3(1.04, 1.00, 0.93) * (uBloom * 0.72);
                        lin += bloomEnergy;
                    }

                    if (uHalation > 0.005) {
                        // 红晕在亮光源向暗部边缘溢出时最显眼，外圈深红、内核暖橙
                        float h = glow.a;
                        float baseLuma = dot(lin, vec3(0.2126, 0.7152, 0.0722));
                        float edgeReveal = 1.0 - smoothstep(0.55, 0.98, baseLuma) * 0.55;
                        vec3 outerRed = vec3(1.00, 0.11, 0.02) * h;
                        vec3 innerOrange = vec3(1.00, 0.42, 0.07) * (h * h * 0.85);
                        lin += (outerRed + innerOrange) * (uHalation * 1.45 * edgeReveal);
                    }

                    // 柔和亮部限幅，避免叠加光晕后硬裁切成数码荧光
                    lin = lin / (1.0 + max(lin - 0.82, vec3(0.0)) * 0.55);
                    col = linToSrgb(lin);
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

                // 4. 光学暗角（自然余弦衰减）
                if (uVignette > 0.005) {
                    float r = length(dir * vec2(1.0, 1.12));
                    float vig = smoothstep(0.92, 0.20, r);
                    col *= mix(1.0 - uVignette * 0.78, 1.0, vig);
                }

                // 5. ISO 联动多尺度有机银盐颗粒（短边归一化，预览与成片颗粒 1:1 一致）
                if (uGrain > 0.005) {
                    float minDim = min(uResolution.x, uResolution.y);
                    vec2 aspectUv = vUv * (uResolution / minDim);
                    float freq = 520.0 / max(uGrainSize, 0.5);
                    vec2 gUv = aspectUv * freq;

                    vec2 seedBase = vec2(uSeed * 17.3, uSeed * 31.7);
                    float monoGrain = filmGrainSample(gUv, seedBase);

                    vec3 grainVec;
                    if (uIsBw > 0.5) {
                        // 黑白卷：纯粹单色银盐颗粒
                        grainVec = vec3(monoGrain);
                    } else {
                        // 彩色负片/反转片：82% 主体亮度颗粒 + 18% 有机三层染料云微差
                        float gR = filmGrainSample(gUv * 0.96, seedBase + vec2(19.1, 7.3));
                        float gB = filmGrainSample(gUv * 0.86, seedBase + vec2(5.7, 23.9));
                        grainVec = vec3(
                            monoGrain * 0.82 + gR * 0.18,
                            monoGrain * 0.88 + gR * 0.06 + gB * 0.06,
                            monoGrain * 0.78 + gB * 0.22
                        );
                    }

                    // 真实胶片钟形亮度响应：中间调最扎实，极暗与纯白自然消退
                    float luma = dot(col, vec3(0.2126, 0.7152, 0.0722));
                    float shadowMask = smoothstep(0.02, 0.24, luma);
                    float highlightMask = 1.0 - smoothstep(0.68, 0.98, luma);
                    float response = (0.16 + 0.84 * shadowMask) * (0.12 + 0.88 * highlightMask);

                    col += grainVec * (uGrain * 0.34) * response;
                }

                gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
            }
        """
    }
}