package com.example.films

object HaldClutShaders {
    const val VERTEX_SHADER = """
        attribute vec4 aPosition;
        attribute vec2 aTexCoord;
        uniform mat4 uTexMatrix;
        varying vec2 vUv;
        void main() {
            vUv = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
            gl_Position = aPosition;
        }
    """

    // 直接移植自原型 FS：Level 8 HaldCLUT (512x512, 64³) 三线性插值
    const val FRAGMENT_SHADER = """
        #extension GL_OES_EGL_image_external : require
        precision highp float;
        varying vec2 vUv;
        uniform samplerExternalOES uCameraTex;
        uniform sampler2D uLutTex;
        uniform float uLutAmount;

        vec3 sampleLut(float r, float g, float b) {
            float idx = g * 64.0 + b * 4096.0;
            vec2 coord = vec2(mod(idx, 512.0) + r + 0.5, floor(idx / 512.0) + 0.5) / 512.0;
            return texture2D(uLutTex, coord).rgb;
        }

        void main() {
            vec3 c = texture2D(uCameraTex, vUv).rgb;
            vec3 s = clamp(c, 0.0, 1.0) * 63.0;
            float g0 = floor(s.g);
            float g1 = min(g0 + 1.0, 63.0);
            float b0 = floor(s.b);
            float b1 = min(b0 + 1.0, 63.0);
            float fg = s.g - g0;
            float fb = s.b - b0;

            vec3 outColor = mix(
                mix(sampleLut(s.r, g0, b0), sampleLut(s.r, g1, b0), fg),
                mix(sampleLut(s.r, g0, b1), sampleLut(s.r, g1, b1), fg),
                fb
            );
            gl_FragColor = vec4(mix(c, outColor, uLutAmount), 1.0);
        }
    """
}