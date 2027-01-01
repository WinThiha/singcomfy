/**
 * Shared GLSL ES 3.00 shader suite for Recorder Mode camera effects.
 * Mirrors Android's CameraShaders.kt so Desktop (WebGL2) and Android (OpenGL ES 3.0)
 * run the exact same bilateral skin smoothing, YCbCr skin gate, landmark portrait polish,
 * joint-bilateral matte refinement, circular disc bokeh, and 3D LUT grading.
 */

export const QUAD_VERT = `#version 300 es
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
`

/**
 * Pass 1: Face-contour slimming warp + YCbCr skin-gated edge-preserving bilateral blur
 * with high-pass micro-texture retention + landmark portrait polish (directional/ring relighting,
 * under-eye lift, eye brightening/sharpening + catchlight, natural lip tint, gentle teeth brightening).
 */
export const BEAUTY_FRAG = `#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uCamera;
uniform sampler2D uFaceMask; // R: skin oval-(eyes/brows/lips), G: eyes, B: lips, A: inner mouth/teeth
uniform vec2 uTexelSize;     // 1.0 / vec2(width, height)
uniform float uAspect;       // width / height

uniform float uHasFace;
uniform float uBeautify;     // Master 0..1
uniform float uSmooth;       // 0..1
uniform float uTone;         // 0..1
uniform float uLighting;     // 0..1
uniform float uEyes;         // 0..1
uniform float uGlow;         // 0..1
uniform float uLipTint;      // 0..1
uniform float uTeeth;        // 0..1
uniform float uSlim;         // 0..1

// Normalized (0..1) landmark anchors in camera UV space
uniform vec2 uFaceCenter;
uniform vec2 uFaceSize;      // (width, height) of face oval in UV
uniform vec2 uLeftEye;
uniform vec2 uRightEye;
uniform vec2 uLeftJaw;
uniform vec2 uRightJaw;
uniform vec2 uChin;

// 12-tap Poisson disc around center for smooth isotropic bilateral filtering
const vec2 POISSON[12] = vec2[12](
  vec2(-0.326, -0.406), vec2(-0.840, -0.074), vec2(-0.696,  0.457),
  vec2(-0.203,  0.621), vec2( 0.962, -0.195), vec2( 0.473, -0.480),
  vec2( 0.519,  0.767), vec2( 0.185, -0.893), vec2( 0.507,  0.064),
  vec2( 0.896,  0.412), vec2(-0.322, -0.933), vec2(-0.792, -0.598)
);

float luma(vec3 c) {
  return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

// Inclusive YCbCr skin-color probability gate (protects hair/bangs, glasses, brows, lashes, lips)
float skinColorGate(vec3 c) {
  float y  = 0.299 * c.r + 0.587 * c.g + 0.114 * c.b;
  float cb = -0.168736 * c.r - 0.331264 * c.g + 0.5 * c.b + 0.5;
  float cr =  0.5 * c.r - 0.418688 * c.g - 0.081312 * c.b + 0.5;
  // Generous YCbCr skin window so cool/neutral/dim indoor webcams never gate out beautify
  float cbW = smoothstep(0.24, 0.34, cb) * (1.0 - smoothstep(0.50, 0.58, cb));
  float crW = smoothstep(0.47, 0.53, cr) * (1.0 - smoothstep(0.68, 0.78, cr));
  float yW  = smoothstep(0.03, 0.12, y);
  return cbW * crW * yW;
}

// Smooth localized inverse-distance warp pulling jaw/cheek gently toward chin/center
vec2 applySlimWarp(vec2 uv, float amount) {
  if (amount <= 0.001) return uv;
  float radius = max(uFaceSize.x * 0.58, 0.055);
  vec2 aspectVec = vec2(uAspect, 1.0);
  vec2 target = mix(uFaceCenter, uChin, 0.42);
  vec2 outUv = uv;

  // Left jaw pull
  vec2 dL = (uv - uLeftJaw) * aspectVec;
  float distL = length(dL) / (radius * uAspect);
  if (distL < 1.0) {
    float k = 1.0 - distL;
    float w = k * k * (3.0 - 2.0 * k) * amount * 0.085;
    outUv -= (target - uLeftJaw) * w;
  }

  // Right jaw pull
  vec2 dR = (uv - uRightJaw) * aspectVec;
  float distR = length(dR) / (radius * uAspect);
  if (distR < 1.0) {
    float k = 1.0 - distR;
    float w = k * k * (3.0 - 2.0 * k) * amount * 0.085;
    outUv -= (target - uRightJaw) * w;
  }
  return clamp(outUv, vec2(0.001), vec2(0.999));
}

void main() {
  vec2 uv = vUv;
  if (uHasFace > 0.5 && uBeautify > 0.001 && uSlim > 0.001) {
    uv = applySlimWarp(uv, uBeautify * uSlim);
  }

  vec3 src = texture(uCamera, uv).rgb;
  if (uHasFace < 0.5 || uBeautify <= 0.001) {
    fragColor = vec4(src, 1.0);
    return;
  }

  vec4 mask = texture(uFaceMask, uv);
  float faceSkin = mask.r;
  float eyeMask = mask.g;
  float lipMask = mask.b;
  float teethMask = mask.a;

  // Early out outside face bounding masks
  if (faceSkin + eyeMask + lipMask + teethMask < 0.003) {
    fragColor = vec4(src, 1.0);
    return;
  }

  // 1. Landmark face oval blended with generous YCbCr skin gate (never drops to 0 under cool webcams)
  float skinGate = faceSkin * mix(0.45, 1.0, skinColorGate(src));

  // 2. GPU Edge-Preserving Bilateral / Surface Blur + Balanced Micro-Texture Retention
  vec3 col = src;
  float blurRadiusPx = clamp(uFaceSize.x / max(uTexelSize.x, 1e-5) * 0.048, 5.0, 20.0);
  vec2 stepUv = uTexelSize * blurRadiusPx;

  if (skinGate > 0.004 && (uSmooth > 0.001 || uTone > 0.001 || uGlow > 0.001)) {
    vec3 sum = src * 1.1;
    float wSum = 1.1;
    float srcLum = luma(src);
    // Range sigma tuned to smooth blemishes/grain cleanly while keeping brows, nostrils, and glasses sharp
    float invTwoSigmaR2 = 1.0 / (2.0 * 0.115 * 0.115);

    for (int i = 0; i < 12; i++) {
      vec3 s = texture(uCamera, uv + POISSON[i] * stepUv).rgb;
      vec3 diff = s - src;
      float dLum = luma(s) - srcLum;
      float rangeDist2 = dot(diff, diff) * 0.50 + dLum * dLum * 0.80;
      float w = exp(-rangeDist2 * invTwoSigmaR2);
      sum += s * w;
      wSum += w;
    }
    vec3 bilateral = sum / wSum;

    // Subtle micro-texture retention (much cleaner than before at higher smoothing values)
    vec3 highPass = clamp(src - bilateral, vec3(-0.045), vec3(0.045));
    float textureKeep = mix(0.18, 0.05, uSmooth);
    vec3 naturalSmooth = clamp(bilateral + highPass * textureKeep, 0.0, 1.0);

    float smoothMix = clamp(uSmooth * uBeautify * 1.05, 0.0, 0.96) * skinGate;
    col = mix(col, naturalSmooth, smoothMix);

    // Skin tone evening (reduces blotchy chroma/luma unevenness and adds healthy warmth)
    if (uTone > 0.001) {
      float colL = luma(col);
      float biL = luma(bilateral);
      vec3 evened = col + (bilateral - col) * 0.52 + vec3(biL - colL) * 0.30;
      evened += vec3(0.032, 0.014, -0.006) * (1.0 - colL);
      col = mix(col, clamp(evened, 0.0, 1.0), clamp(uTone * uBeautify * 0.78, 0.0, 0.9) * skinGate);
    }

    // Soft diffuse highlight glow on cheekbones/forehead
    if (uGlow > 0.001) {
      float biL = luma(bilateral);
      float glowWeight = smoothstep(0.20, 0.82, biL) * (1.0 - biL * 0.25);
      col = clamp(col + bilateral * (uGlow * uBeautify * 0.28 * glowWeight * skinGate), 0.0, 1.0);
    }
  }

  // 3. Soft Directional / Ring-Light Face Relighting + Under-Eye Shadow Lift
  if (skinGate > 0.004 && uLighting > 0.001) {
    vec2 relCenter = (uv - (uFaceCenter - vec2(0.0, uFaceSize.y * 0.08))) / max(uFaceSize * 0.68, vec2(0.04));
    float ringRadial = clamp(1.0 - dot(relCenter, relCenter) * 0.50, 0.0, 1.0);
    float cLum = luma(col);
    float shadowRoom = pow(1.0 - cLum, 1.35) * (0.35 + 0.65 * smoothstep(0.02, 0.35, cLum));
    float relight = uLighting * uBeautify * 0.30 * ringRadial * shadowRoom * skinGate;
    col = clamp(col + vec3(relight * 1.04, relight * 1.0, relight * 0.95), 0.0, 1.0);

    // Under-eye shadow lift (two soft ellipses directly beneath each eye)
    vec2 eyeSpan = vec2(max(uFaceSize.x * 0.18, 0.015), max(uFaceSize.y * 0.08, 0.010));
    vec2 uL = (uv - (uLeftEye + vec2(0.0, eyeSpan.y * 1.15))) / eyeSpan;
    vec2 uR = (uv - (uRightEye + vec2(0.0, eyeSpan.y * 1.15))) / eyeSpan;
    float underEye = max(
      exp(-dot(uL, uL) * 1.35),
      exp(-dot(uR, uR) * 1.35)
    );
    float ueLift = underEye * skinGate * uLighting * uBeautify * 0.22 * pow(1.0 - cLum, 1.3);
    col = clamp(col + vec3(ueLift * 1.05, ueLift * 1.01, ueLift * 0.95), 0.0, 1.0);
  }

  // 4. Eye Brightening, Sharpening & Catchlight
  if (eyeMask > 0.004 && uEyes > 0.001) {
    float eAmt = eyeMask * uEyes * uBeautify;
    vec3 blurEye = (
      texture(uCamera, uv + vec2(uTexelSize.x, 0.0)).rgb +
      texture(uCamera, uv - vec2(uTexelSize.x, 0.0)).rgb +
      texture(uCamera, uv + vec2(0.0, uTexelSize.y)).rgb +
      texture(uCamera, uv - vec2(0.0, uTexelSize.y)).rgb
    ) * 0.25;
    vec3 sharp = clamp(col + (col - blurEye) * (0.95 * eAmt), 0.0, 1.0);
    float eLum = luma(sharp);
    sharp = clamp(sharp + vec3(0.13 * eAmt * (1.0 - eLum * 0.45)), 0.0, 1.0);

    float eyeRad = max(uFaceSize.x * 0.036, 0.003);
    vec2 catchOffset = vec2(-eyeRad * 0.55, -eyeRad * 0.55);
    float dCL = length(((uv - (uLeftEye + catchOffset)) * vec2(uAspect, 1.0)) / (eyeRad * uAspect));
    float dCR = length(((uv - (uRightEye + catchOffset)) * vec2(uAspect, 1.0)) / (eyeRad * uAspect));
    float catchlight = max(exp(-dCL * dCL * 4.2), exp(-dCR * dCR * 4.2));
    sharp = clamp(sharp + vec3(0.42 * catchlight * eAmt), 0.0, 1.0);
    col = sharp;
  }

  // 5. Natural Lip Tint (soft-light rose-coral tint)
  if (lipMask > 0.004 && uLipTint > 0.001) {
    float lAmt = clamp(lipMask * uLipTint * uBeautify * 0.58, 0.0, 0.72);
    vec3 rose = vec3(0.86, 0.28, 0.36);
    vec3 softLip = mix(
      2.0 * col * rose + col * col * (1.0 - 2.0 * rose),
      sqrt(max(col, vec3(0.0))) * (2.0 * rose - 1.0) + 2.0 * col * (1.0 - rose),
      step(vec3(0.5), rose)
    );
    col = mix(col, clamp(softLip, 0.0, 1.0), lAmt);
  }

  // 6. Teeth Brightening (only bright low-red pixels inside inner mouth mask)
  if (teethMask > 0.004 && uTeeth > 0.001) {
    float cLum = luma(col);
    float redExcess = col.r - col.b;
    float toothGate = smoothstep(0.24, 0.48, cLum) * (1.0 - smoothstep(0.18, 0.40, redExcess));
    float tAmt = teethMask * toothGate * uTeeth * uBeautify * 0.72;
    vec3 whiter = mix(col, vec3(min(1.0, cLum * 1.18 + 0.06)), 0.55);
    col = mix(col, clamp(whiter, 0.0, 1.0), tAmt);
  }

  fragColor = vec4(col, 1.0);
}
`

/**
 * Pass 2: GPU Joint-Bilateral / Guided Edge Refinement on segmentation matte.
 * Snaps low-res segmentation edges tightly onto real hair/shoulder color boundaries in the camera frame.
 */
export const MATTE_FRAG = `#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uCamera;
uniform sampler2D uRawMask;
uniform vec2 uTexelSize; // 1.0 / vec2(maskWidth, maskHeight) or camera resolution

void main() {
  vec3 centerRgb = texture(uCamera, vUv).rgb;
  float sum = 0.0;
  float wSum = 0.0;
  // Color-guided 3x3 joint bilateral filter over a ~4px neighborhood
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
  // Crisp silhouette curve that stays solid even under dim or backlit webcams
  float alpha = smoothstep(0.18, 0.62, refined);
  fragColor = vec4(alpha, alpha, alpha, alpha);
}
`

/**
 * Pass 3: GPU 24-tap Vogel-spiral circular disc bokeh blur with foreground halo suppression.
 * Prevents subject colors from bleeding into the blurred background around hair and shoulders.
 */
export const BOKEH_FRAG = `#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uCamera;
uniform sampler2D uMatte;
uniform vec2 uTexelSize; // 1.0 / vec2(bokehWidth, bokehHeight)
uniform float uRadius;   // Blur radius in bokeh-buffer pixels (e.g. 12.0)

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
    // Suppress foreground bleed into background bokeh (kills portrait halo)
    float bgWeight = 1.0 - fgMask * 0.92;
    // Gentle bokeh specular highlight emphasis for creamy optical discs
    float lum = dot(c, vec3(0.2126, 0.7152, 0.0722));
    float specBoost = 1.0 + smoothstep(0.65, 1.0, lum) * 0.55;
    float w = bgWeight * specBoost;
    acc += c * w;
    wSum += w;
  }

  vec3 bokeh = acc / max(wSum, 1e-4);
  fragColor = vec4(bokeh, 1.0);
}
`

/**
 * Pass 4: Final Composite (Foreground + Blur/Replace Background + optional Depth Layer behind singer)
 * + Filmic Fill Light + 3D LUT Color Look.
 */
export const COMPOSITE_FRAG = `#version 300 es
precision highp float;
precision highp sampler3D;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uForeground;
uniform sampler2D uMatte;
uniform sampler2D uBokeh;
uniform sampler2D uBackdrop;
uniform sampler2D uDepthLayer;
uniform sampler3D uLut;

uniform int uBgMode;           // 0 = None, 1 = Blur, 2 = Replace
uniform float uHasMatte;       // 1.0 when matte is ready
uniform float uHasBackdrop;    // 1.0 when Replace media texture is ready
uniform float uHasDepthLayer;  // 1.0 when Depth Layer title texture is ready
uniform vec4 uBackdropUvRect;  // (offsetX, offsetY, scaleX, scaleY) for cover-fit backdrop
uniform vec4 uDepthUvRect;     // (offsetX, offsetY, scaleX, scaleY) for depth title (mirrors X if camera mirrored)
uniform vec3 uDepthHaloColor;  // RGB 0..1 primary palette color for pulsing halo ring behind singer
uniform vec3 uDepthHaloAccent; // RGB 0..1 secondary palette color
uniform float uDepthEnergy;    // 0..1 bass/vocal energy driving halo pulse
uniform float uDepthTime;      // Elapsed seconds for subtle halo breathing
uniform float uAspect;         // width / height for circular halo ring
uniform float uFillLight;      // 0..1 filmic shadow lift
uniform float uLutStrength;    // 0..1
uniform float uUseLut;         // 1.0 when look != Original

vec3 applyFillLight(vec3 c, float amount) {
  if (amount <= 0.001) return c;
  float lum = dot(c, vec3(0.2126, 0.7152, 0.0722));
  // Filmic shadow lift with smooth shoulder rolloff (brightens faces, never clips highlights)
  float shadowMask = pow(1.0 - lum, 1.75);
  float lift = amount * 0.34 * shadowMask * (0.25 + 0.75 * smoothstep(0.0, 0.45, lum + 0.08));
  vec3 lifted = c + vec3(lift * 1.02, lift * 1.0, lift * 0.98);
  // Subtle midtone studio key boost with soft compression near 1.0
  float gain = 1.0 + amount * 0.12 * (1.0 - lum * 0.75);
  return clamp(lifted * gain / (1.0 + max(vec3(0.0), lifted * gain - 0.85) * 0.45), 0.0, 1.0);
}

vec3 sampleLut3D(vec3 c) {
  // Align to texel centers of 16x16x16 3D LUT
  const float scale = 15.0 / 16.0;
  const float offset = 0.5 / 16.0;
  return texture(uLut, clamp(c, 0.0, 1.0) * scale + offset).rgb;
}

void main() {
  vec3 fg = texture(uForeground, vUv).rgb;
  vec3 col = fg;

  if (uHasMatte > 0.5 && (uBgMode != 0 || uHasDepthLayer > 0.5)) {
    float alpha = texture(uMatte, vUv).a;
    vec3 bg = fg;
    if (uBgMode == 2 && uHasBackdrop > 0.5) {
      vec2 bgUv = vUv * uBackdropUvRect.zw + uBackdropUvRect.xy;
      bg = texture(uBackdrop, clamp(bgUv, vec2(0.0), vec2(1.0))).rgb;
    } else if (uBgMode != 0) {
      bg = texture(uBokeh, vUv).rgb;
    }

    if (uHasDepthLayer > 0.5) {
      // Atmospheric depth vignette + pulsing halo ring positioned behind singer's head/shoulders
      vec2 centered = (vUv - vec2(0.5, 0.42)) * vec2(uAspect, 1.0);
      float dist = length(centered);
      float pulse = 1.0 + uDepthEnergy * 0.16 + sin(uDepthTime * 2.8) * 0.025;
      float ringR = 0.34 * pulse;
      float ringWidth = 0.013 + uDepthEnergy * 0.015;
      float ring = exp(-pow((dist - ringR) / ringWidth, 2.0));
      float glow = exp(-pow((dist - ringR) / (0.10 + uDepthEnergy * 0.06), 2.0)) * (0.34 + uDepthEnergy * 0.34);
      float aura = exp(-dist * dist * 4.2) * (0.24 + uDepthEnergy * 0.28);

      float dimBand = smoothstep(0.72, 0.0, vUv.y) * 0.42;
      bg *= (1.0 - dimBand);
      vec3 haloCol = mix(uDepthHaloAccent, uDepthHaloColor, smoothstep(0.2, 0.8, vUv.x));
      bg = clamp(bg + haloCol * (aura + glow) + mix(haloCol, vec3(1.0), 0.35) * ring * 0.82, 0.0, 1.0);

      vec2 dlUv = vUv * uDepthUvRect.zw + uDepthUvRect.xy;
      if (dlUv.x >= 0.0 && dlUv.x <= 1.0 && dlUv.y >= 0.0 && dlUv.y <= 1.0) {
        vec4 dl = texture(uDepthLayer, dlUv);
        bg = mix(bg, dl.rgb, dl.a);
      }
    }

    col = mix(bg, fg, alpha);
  }

  // Filmic studio fill-light
  col = applyFillLight(col, uFillLight);

  // Hardware-trilinear 3D LUT grading
  if (uUseLut > 0.5 && uLutStrength > 0.001) {
    vec3 graded = sampleLut3D(col);
    col = mix(col, graded, uLutStrength);
  }

  fragColor = vec4(col, 1.0);
}
`
