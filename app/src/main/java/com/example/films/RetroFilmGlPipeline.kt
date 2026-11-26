package com.example.films

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * 5-Pass 复古胶片光学渲染管线（OpenGL ES 2.0）
 * - isExternalOes = true  : 实时预览模式（接收 CameraX 的 SurfaceTexture / samplerExternalOES）
 * - isExternalOes = false : 离屏出图模式（接收高清 Bitmap / sampler2D，供第 3 步复用）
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

    // FBO 与离屏纹理：base(全尺寸) + glowA/glowB(1/6 尺寸用于大半径光晕)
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

    // Uniform / Attribute 句柄缓存
    private var basePosLoc = 0
    private var baseUvLoc = 0
    private var baseTexMatLoc = 0
    private var baseScaleLoc = 0
    private var baseInputLoc = 0
    private var baseLutLoc = 0
    private var baseLutAmtLoc = 0
    private var baseFadeLoc = 0

    private var brightPosLoc = 0
    private var brightUvLoc = 0
    private var brightTexLoc = 0

    private var blurPosLoc = 0
    private var blurUvLoc = 0
    private var blurTexLoc = 0
    private var blurStepLoc = 0

    private var compPosLoc = 0
    private var compUvLoc = 0
    private var compBaseLoc = 0
    private var compGlowLoc = 0
    private var compResLoc = 0
    private var compCaLoc = 0
    private var compBloomLoc = 0
    private var compHalationLoc = 0
    private var compLeakLoc = 0
    private var compVigLoc = 0
    private var compGrainLoc = 0
    private var compSeedLoc = 0

    fun init() {
        // EGL 上下文重建（如 App 切后台再回来）时清空缓存状态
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
        compCaLoc = GLES20.glGetUniformLocation(progComposite, "uCa")
        compBloomLoc = GLES20.glGetUniformLocation(progComposite, "uBloom")
        compHalationLoc = GLES20.glGetUniformLocation(progComposite, "uHalation")
        compLeakLoc = GLES20.glGetUniformLocation(progComposite, "uLeak")
        compVigLoc = GLES20.glGetUniformLocation(progComposite, "uVignette")
        compGrainLoc = GLES20.glGetUniformLocation(progComposite, "uGrain")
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

        if (film.lutId != loadedLutId) {
            loadedLutId = film.lutId
            hasValidLut = uploadLutFromAssets(film.lutId)
        }

        // ===== Pass 1: 裁切 + HaldCLUT 套色 + 暗部抬黑 -> fboBase =====
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboBase)
        GLES20.glViewport(0, 0, curW, curH)
        GLES20.glUseProgram(progBase)

        bindQuad(basePosLoc, baseUvLoc)
        GLES20.glUniformMatrix4fv(baseTexMatLoc, 1, false, texMatrix, 0)
        GLES20.glUniform2f(baseScaleLoc, scaleX, scaleY)
        GLES20.glUniform1f(baseLutAmtLoc, if (hasValidLut) s else 0f)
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
            // ===== Pass 2: 提取高光 =====
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboGlowA)
            GLES20.glViewport(0, 0, glowW, glowH)
            GLES20.glUseProgram(progBright)
            bindQuad(brightPosLoc, brightUvLoc)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texBase)
            GLES20.glUniform1i(brightTexLoc, 0)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            unbindQuad(brightPosLoc, brightUvLoc)

            // ===== Pass 3: 水平高斯模糊 =====
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboGlowB)
            GLES20.glUseProgram(progBlur)
            bindQuad(blurPosLoc, blurUvLoc)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texGlowA)
            GLES20.glUniform1i(blurTexLoc, 0)
            GLES20.glUniform2f(blurStepLoc, 1.6f / glowW, 0f)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            // ===== Pass 4: 垂直高斯模糊 =====
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboGlowA)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texGlowB)
            GLES20.glUniform1i(blurTexLoc, 0)
            GLES20.glUniform2f(blurStepLoc, 0f, 1.6f / glowH)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            unbindQuad(blurPosLoc, blurUvLoc)
        }

        // ===== Pass 5: 最终光学合成 =====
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
        GLES20.glUniform1f(compCaLoc, film.chromaticAberration * s)
        GLES20.glUniform1f(compBloomLoc, if (needGlow) effBloom else 0f)
        GLES20.glUniform1f(compHalationLoc, if (needGlow) effHalation else 0f)
        GLES20.glUniform1f(compLeakLoc, film.leak * s)
        GLES20.glUniform1f(compVigLoc, film.vignette * s)
        GLES20.glUniform1f(compGrainLoc, film.grain * s)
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

    private fun uploadLutFromAssets(lutId: String): Boolean {
        return try {
            val opts = BitmapFactory.Options().apply {
                inScaled = false
                inPremultiplied = false
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bmp = context.assets.open("luts/$lutId.png").use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return false
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTexId)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            bmp.recycle()
            true
        } catch (e: Exception) {
            Log.w("RetroCam", "未找到 LUT assets/luts/$lutId.png，已回退原图", e)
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
                uniform float uFadeBlack;

                vec3 sampleLut(float r, float g, float b) {
                    float idx = g * 64.0 + b * 4096.0;
                    vec2 coord = vec2(mod(idx, 512.0) + r + 0.5, floor(idx / 512.0) + 0.5) / 512.0;
                    return texture2D(uLutTex, coord).rgb;
                }

                void main() {
                    vec3 c = texture2D(uInputTex, vUv).rgb;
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

                    // 暗部哑光抬黑位（带极微弱胶片暗部冷青灰）
                    if (uFadeBlack > 0.001) {
                        vec3 blackLift = vec3(uFadeBlack * 0.96, uFadeBlack * 1.00, uFadeBlack * 1.06);
                        col = mix(blackLift, col, 1.0 - uFadeBlack);
                    }
                    gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
                }
            """.trimIndent()
        }

        // Pass 2：提取高光区域用于黑柔 & 红晕
        private const val FS_BRIGHT_EXTRACT = """
            precision highp float;
            varying vec2 vUv;
            uniform sampler2D uTex;
            void main() {
                vec3 c = texture2D(uTex, vUv).rgb;
                float luma = dot(c, vec3(0.2126, 0.7152, 0.0722));
                float mask = smoothstep(0.58, 0.96, luma);
                gl_FragColor = vec4(c * mask, 1.0);
            }
        """

        // Pass 3 & 4：9-tap 分离式高斯模糊
        private const val FS_GAUSSIAN_BLUR = """
            precision highp float;
            varying vec2 vUv;
            uniform sampler2D uTex;
            uniform vec2 uTexelStep;
            void main() {
                vec3 sum = texture2D(uTex, vUv).rgb * 0.227027;
                sum += texture2D(uTex, vUv + uTexelStep * 1.0).rgb * 0.1945946;
                sum += texture2D(uTex, vUv - uTexelStep * 1.0).rgb * 0.1945946;
                sum += texture2D(uTex, vUv + uTexelStep * 2.0).rgb * 0.1216216;
                sum += texture2D(uTex, vUv - uTexelStep * 2.0).rgb * 0.1216216;
                sum += texture2D(uTex, vUv + uTexelStep * 3.0).rgb * 0.054054;
                sum += texture2D(uTex, vUv - uTexelStep * 3.0).rgb * 0.054054;
                sum += texture2D(uTex, vUv + uTexelStep * 4.0).rgb * 0.016216;
                sum += texture2D(uTex, vUv - uTexelStep * 4.0).rgb * 0.016216;
                gl_FragColor = vec4(sum, 1.0);
            }
        """

        // Pass 5：边缘色散 + 黑柔 Bloom + 胶片红晕 Halation + 漏光 + 暗角 + 亮度响应颗粒
        private const val FS_COMPOSITE = """
            precision highp float;
            varying vec2 vUv;
            uniform sampler2D uBaseTex;
            uniform sampler2D uGlowTex;
            uniform vec2 uResolution;
            uniform float uCa;
            uniform float uBloom;
            uniform float uHalation;
            uniform float uLeak;
            uniform float uVignette;
            uniform float uGrain;
            uniform float uSeed;

            float hash12(vec2 p) {
                vec3 p3 = fract(vec3(p.xyx) * 0.1031);
                p3 += dot(p3, p3.yzx + 33.33);
                return fract((p3.x + p3.y) * p3.z);
            }

            vec3 screenBlend(vec3 base, vec3 blend) {
                return 1.0 - (1.0 - base) * (1.0 - clamp(blend, 0.0, 1.0));
            }

            void main() {
                vec2 dir = vUv - 0.5;
                float distSq = dot(dir, dir);

                // 1. 镜头边缘径向色散（中心完全清晰，四角轻微红蓝偏移）
                vec3 col;
                if (uCa > 0.005) {
                    vec2 caOff = dir * distSq * uCa * 0.022;
                    col.r = texture2D(uBaseTex, clamp(vUv + caOff, 0.0, 1.0)).r;
                    col.g = texture2D(uBaseTex, vUv).g;
                    col.b = texture2D(uBaseTex, clamp(vUv - caOff, 0.0, 1.0)).b;
                } else {
                    col = texture2D(uBaseTex, vUv).rgb;
                }

                // 2. 黑柔高光柔焦 (Bloom) + 胶片片基红晕 (Halation)
                if (uBloom > 0.005 || uHalation > 0.005) {
                    vec3 glow = texture2D(uGlowTex, vUv).rgb;
                    if (uBloom > 0.005) {
                        vec3 bloomCol = glow * vec3(1.04, 1.00, 0.94) * (uBloom * 0.90);
                        col = screenBlend(col, bloomCol);
                    }
                    if (uHalation > 0.005) {
                        float gLum = dot(glow, vec3(0.299, 0.587, 0.114));
                        vec3 haloCol = vec3(1.0, 0.20, 0.05) * pow(gLum, 1.15) * (uHalation * 1.25);
                        col = screenBlend(col, haloCol);
                    }
                }

                // 3. 暖橙胶片漏光（左上 + 右下，与原型保持一致）
                if (uLeak > 0.005) {
                    float d1 = length((vUv - vec2(0.0, 0.88)) * vec2(1.0, 1.25));
                    float l1 = smoothstep(0.72, 0.0, d1);
                    vec3 leak1 = mix(vec3(1.0, 0.24, 0.12), vec3(1.0, 0.48, 0.16), l1) * l1 * l1 * 0.85;

                    float d2 = length((vUv - vec2(1.0, 0.05)) * vec2(1.2, 1.4));
                    float l2 = smoothstep(0.55, 0.0, d2);
                    vec3 leak2 = vec3(1.0, 0.67, 0.24) * l2 * l2 * 0.45;

                    col = screenBlend(col, (leak1 + leak2) * uLeak);
                }

                // 4. 镜头暗角
                if (uVignette > 0.005) {
                    float vig = smoothstep(0.88, 0.22, length(dir * vec2(1.0, 1.12)));
                    col *= mix(1.0 - uVignette * 0.80, 1.0, vig);
                }

                // 5. 亮度响应有机胶片颗粒（两层不同尺度叠出团簇感，中间调强、极暗/极亮弱）
                if (uGrain > 0.005) {
                    float grainScale = max(1.4, min(uResolution.x, uResolution.y) / 480.0);
                    vec2 cell = floor(vUv * uResolution / grainScale);
                    float n1 = hash12(cell + vec2(uSeed * 13.7, uSeed * 29.3));
                    float n2 = hash12(floor(cell * 0.5) + vec2(uSeed * 7.1, uSeed * 41.9));
                    float noise = (n1 * 0.65 + n2 * 0.35) - 0.5;

                    float luma = dot(col, vec3(0.2126, 0.7152, 0.0722));
                    float midToneMask = 1.0 - pow(abs(luma * 2.0 - 1.0), 1.5);
                    col += noise * (uGrain * 0.30) * (0.25 + 0.75 * midToneMask);
                }

                gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
            }
        """
    }
}