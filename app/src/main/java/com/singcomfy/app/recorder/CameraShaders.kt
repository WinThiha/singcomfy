package com.singcomfy.app.recorder

/**
 * Shared GLSL ES 3.00 shader suite for Android OpenGL ES 3.0 Recorder Mode camera effects.
 * Mirrors Desktop's cameraShaders.ts for joint-bilateral matte, disc bokeh, fill light, and 3D LUT grading.
 */
internal object CameraShaders {
    const val QUAD_VERT = """#version 300 es
precision highp float;

const vec2 POS[4] = vec2[4](
  vec2(-1.0, -1.0),
  vec2( 1.0, -1.0),
  vec2(-1.0,  1.0),
  vec2( 1.0,  1.0)
);

uniform float uFlipY;
out vec2 vUv;

void main() {
  vec2 p = POS[gl_VertexID];
  vec2 uv = p * 0.5 + 0.5;
  if (uFlipY > 0.5) uv.y = 1.0 - uv.y;
  vUv = uv;
  gl_Position = vec4(p, 0.0, 1.0);
}
"""

    const val MATTE_FRAG = """#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uCamera;
uniform sampler2D uRawMask;
uniform vec2 uTexelSize;

void main() {
  vec3 centerRgb = texture(uCamera, vUv).rgb;
  float sum = 0.0;
  float wSum = 0.0;
  vec2 stepUv = uTexelSize * 2.2;
  float invSigmaColor2 = 1.0 / (2.0 * 0.11 * 0.11);

  for (int dy = -1; dy <= 1; dy++) {
    for (int dx = -1; dx <= 1; dx++) {
      vec2 off = vec2(float(dx), float(dy)) * stepUv;
      vec2 sampleUv = clamp(vUv + off, vec2(0.001), vec2(0.999));
      vec3 sRgb = texture(uCamera, sampleUv).rgb;
      float sMask = texture(uRawMask, sampleUv).a;
      vec3 dRgb = sRgb - centerRgb;
      float wColor = exp(-dot(dRgb, dRgb) * invSigmaColor2);
      float wSpatial = (dx == 0 && dy == 0) ? 1.5 : ((dx == 0 || dy == 0) ? 1.0 : 0.7);
      float w = wColor * wSpatial;
      sum += sMask * w;
      wSum += w;
    }
  }

  float refined = sum / max(wSum, 1e-4);
  // Crisp silhouette curve that stays solid even under dim or backlit cameras
  float alpha = smoothstep(0.18, 0.62, refined);
  fragColor = vec4(alpha, alpha, alpha, alpha);
}
"""

    const val BOKEH_FRAG = """#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uCamera;
uniform sampler2D uMatte;
uniform vec2 uTexelSize;
uniform float uRadius;

const int TAPS = 24;
const float GOLDEN_ANGLE = 2.39996323;

void main() {
  vec3 acc = vec3(0.0);
  float wSum = 0.0;

  for (int i = 0; i < TAPS; i++) {
    float fi = float(i) + 0.5;
    float r = sqrt(fi / float(TAPS)) * uRadius;
    float theta = fi * GOLDEN_ANGLE;
    vec2 offset = vec2(cos(theta), sin(theta)) * r * uTexelSize;
    vec2 sampleUv = clamp(vUv + offset, vec2(0.002), vec2(0.998));

    vec3 c = texture(uCamera, sampleUv).rgb;
    float fgMask = texture(uMatte, sampleUv).a;
    float bgWeight = 1.0 - fgMask * 0.92;
    float lum = dot(c, vec3(0.2126, 0.7152, 0.0722));
    float specBoost = 1.0 + smoothstep(0.65, 1.0, lum) * 0.55;
    float w = bgWeight * specBoost;
    acc += c * w;
    wSum += w;
  }

  vec3 bokeh = acc / max(wSum, 1e-4);
  fragColor = vec4(bokeh, 1.0);
}
"""

    const val COMPOSITE_FRAG = """#version 300 es
precision highp float;
precision highp sampler3D;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uForeground;
uniform sampler2D uMatte;
uniform sampler2D uBokeh;
uniform sampler2D uBackdrop;
uniform sampler3D uLut;

uniform int uBgMode;           // 0 = None, 1 = Blur, 2 = Replace
uniform float uHasMatte;
uniform float uHasBackdrop;
uniform vec4 uBackdropUvRect;
uniform float uFillLight;
uniform float uLutStrength;
uniform float uUseLut;

vec3 applyFillLight(vec3 c, float amount) {
  if (amount <= 0.001) return c;
  float lum = dot(c, vec3(0.2126, 0.7152, 0.0722));
  float shadowMask = pow(1.0 - lum, 1.75);
  float lift = amount * 0.34 * shadowMask * (0.25 + 0.75 * smoothstep(0.0, 0.45, lum + 0.08));
  vec3 lifted = c + vec3(lift * 1.02, lift * 1.0, lift * 0.98);
  float gain = 1.0 + amount * 0.12 * (1.0 - lum * 0.75);
  return clamp(lifted * gain / (1.0 + max(vec3(0.0), lifted * gain - 0.85) * 0.45), 0.0, 1.0);
}

vec3 sampleLut3D(vec3 c) {
  const float scale = 15.0 / 16.0;
  const float offset = 0.5 / 16.0;
  return texture(uLut, clamp(c, 0.0, 1.0) * scale + offset).rgb;
}

void main() {
  vec3 fg = texture(uForeground, vUv).rgb;
  vec3 col = fg;

  if (uHasMatte > 0.5 && uBgMode != 0) {
    float alpha = texture(uMatte, vUv).a;
    vec3 bg = fg;
    if (uBgMode == 2 && uHasBackdrop > 0.5) {
      vec2 bgUv = vUv * uBackdropUvRect.zw + uBackdropUvRect.xy;
      bg = texture(uBackdrop, clamp(bgUv, vec2(0.0), vec2(1.0))).rgb;
    } else {
      bg = texture(uBokeh, vUv).rgb;
    }
    col = mix(bg, fg, alpha);
  }

  col = applyFillLight(col, uFillLight);

  if (uUseLut > 0.5 && uLutStrength > 0.001) {
    vec3 graded = sampleLut3D(col);
    col = mix(col, graded, uLutStrength);
  }

  fragColor = vec4(col, 1.0);
}
"""
}
