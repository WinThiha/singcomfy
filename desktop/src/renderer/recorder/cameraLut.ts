/**
 * Procedural 16x16x16 3D LUT generator for TikTok-tier portrait/karaoke color looks.
 * Shared mathematical design with Android's CameraLut.kt so both platforms render
 * identical filmic S-curves, highlight rolloff, split-toning, and skin-tone protection.
 */

export const LUT_SIZE = 16

export const looks = [
  'Original',
  'Clean Portrait',
  'Warm Film',
  'Bright Pop',
  'Soft Glow',
  'Stage Neon',
  'Moody Noir',
] as const

export type CameraLook = typeof looks[number]

function clamp01(v: number): number {
  return v < 0 ? 0 : v > 1 ? 1 : v
}

function mix(a: number, b: number, t: number): number {
  return a + (b - a) * t
}

function smoothstep(edge0: number, edge1: number, x: number): number {
  const t = clamp01((x - edge0) / (edge1 - edge0))
  return t * t * (3 - 2 * t)
}

/** Filmic S-curve with gentle shadow toe and smooth highlight shoulder rolloff (no hard clipping). */
function filmicCurve(x: number, contrast: number, lift: number, shoulder: number): number {
  const v = clamp01(x)
  // Centered S-curve
  const s = v < 0.5
    ? 0.5 * Math.pow(2 * v, contrast)
    : 1 - 0.5 * Math.pow(2 * (1 - v), contrast)
  // Soft highlight shoulder compression so bright skin/lights roll off smoothly
  const rolled = shoulder > 0 ? s / (1 + shoulder * Math.max(0, s - 0.65) * 1.35) : s
  const maxRolled = shoulder > 0 ? 1 / (1 + shoulder * 0.35 * 1.35) : 1
  const norm = rolled / maxRolled
  return clamp01(lift + norm * (1 - lift * 0.88))
}

/** Inclusive YCbCr skin-tone probability (0..1) so stylized looks protect natural skin hues. */
function skinProtection(r: number, g: number, b: number): number {
  const y = 0.299 * r + 0.587 * g + 0.114 * b
  const cb = -0.168736 * r - 0.331264 * g + 0.5 * b + 0.5
  const cr = 0.5 * r - 0.418688 * g - 0.081312 * b + 0.5
  const cbW = smoothstep(0.29, 0.36, cb) * (1 - smoothstep(0.47, 0.53, cb))
  const crW = smoothstep(0.51, 0.56, cr) * (1 - smoothstep(0.67, 0.74, cr))
  const yW = smoothstep(0.06, 0.16, y) * (1 - smoothstep(0.92, 1.0, y))
  return cbW * crW * yW
}

function adjustVibrance(r: number, g: number, b: number, sat: number, vibrance: number): [number, number, number] {
  const luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
  const maxC = Math.max(r, g, b)
  const minC = Math.min(r, g, b)
  const chroma = maxC - minC
  // Vibrance boosts muted colors more than already-saturated ones
  const amount = sat + vibrance * (1 - chroma)
  return [
    clamp01(luma + (r - luma) * amount),
    clamp01(luma + (g - luma) * amount),
    clamp01(luma + (b - luma) * amount),
  ]
}

function splitTone(
  r: number,
  g: number,
  b: number,
  shR: number, shG: number, shB: number,
  hiR: number, hiG: number, hiB: number,
): [number, number, number] {
  const luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
  const shW = Math.pow(1 - luma, 1.8)
  const hiW = Math.pow(luma, 1.6) * (1 - luma * 0.25)
  return [
    clamp01(r + shR * shW + hiR * hiW),
    clamp01(g + shG * shW + hiG * hiW),
    clamp01(b + shB * shW + hiB * hiW),
  ]
}

function gradeRgb(look: CameraLook, r0: number, g0: number, b0: number): [number, number, number] {
  if (look === 'Original') return [r0, g0, b0]
  const skin = skinProtection(r0, g0, b0)
  let r = r0
  let g = g0
  let b = b0

  switch (look) {
    case 'Clean Portrait': {
      // Crisp studio clarity: gentle S-curve, clean whites, subtle neutral-cool shadow depth, flattering warm skin
      r = filmicCurve(r, 1.08, 0.012, 0.22)
      g = filmicCurve(g, 1.08, 0.012, 0.22)
      b = filmicCurve(b, 1.08, 0.014, 0.22)
      ;[r, g, b] = splitTone(r, g, b, -0.012, 0.0, 0.016, 0.016, 0.010, -0.008)
      ;[r, g, b] = adjustVibrance(r, g, b, 1.04, 0.12 * (1 - skin * 0.45))
      // Subtle healthy rosy warmth on skin
      r = clamp01(r + 0.014 * skin)
      g = clamp01(g + 0.005 * skin)
      break
    }
    case 'Warm Film': {
      // Kodak Portra-inspired: golden highlights, creamy shoulder rolloff, subtle teal-olive shadows, protected skin
      r = filmicCurve(r, 1.10, 0.025, 0.38)
      g = filmicCurve(g, 1.09, 0.022, 0.36)
      b = filmicCurve(b, 1.07, 0.020, 0.32)
      ;[r, g, b] = splitTone(r, g, b, -0.024, 0.006, 0.020, 0.052, 0.024, -0.036)
      ;[r, g, b] = adjustVibrance(r, g, b, 1.06, 0.14 * (1 - skin * 0.55))
      // Keep skin golden-peach, never muddy orange
      r = clamp01(mix(r, r + 0.018, skin))
      g = clamp01(mix(g, g + 0.008, skin))
      b = clamp01(mix(b, b - 0.010, skin))
      break
    }
    case 'Bright Pop': {
      // TikTok / K-pop studio look: lifted luminous midtones, crisp contrast, vivid colors, bright clean skin
      const liftMid = (v: number) => clamp01(Math.pow(v, 0.90))
      r = filmicCurve(liftMid(r), 1.12, 0.018, 0.30)
      g = filmicCurve(liftMid(g), 1.12, 0.018, 0.30)
      b = filmicCurve(liftMid(b), 1.11, 0.022, 0.28)
      ;[r, g, b] = splitTone(r, g, b, -0.008, 0.004, 0.022, 0.022, 0.016, 0.006)
      ;[r, g, b] = adjustVibrance(r, g, b, 1.10, 0.24 * (1 - skin * 0.65))
      // Slight skin brightening + neutral-peach tone
      r = clamp01(r + 0.018 * skin)
      g = clamp01(g + 0.014 * skin)
      b = clamp01(b + 0.010 * skin)
      break
    }
    case 'Soft Glow': {
      // Dreamy pastel filmic look: lifted blacks, soft highlight rolloff, subtle rose-lavender shadow tint
      r = filmicCurve(r, 0.94, 0.048, 0.45)
      g = filmicCurve(g, 0.94, 0.044, 0.45)
      b = filmicCurve(b, 0.95, 0.052, 0.42)
      ;[r, g, b] = splitTone(r, g, b, 0.022, -0.004, 0.036, 0.030, 0.016, 0.012)
      ;[r, g, b] = adjustVibrance(r, g, b, 0.92, 0.06)
      // Soft porcelain-warm skin glow
      r = clamp01(r + 0.016 * skin)
      g = clamp01(g + 0.010 * skin)
      b = clamp01(b + 0.008 * skin)
      break
    }
    case 'Stage Neon': {
      // Concert/karaoke stage vibe: deep cyan-violet shadows, magenta-pink highlights, strong skin protection
      r = filmicCurve(r, 1.18, 0.010, 0.26)
      g = filmicCurve(g, 1.16, 0.008, 0.26)
      b = filmicCurve(b, 1.18, 0.018, 0.24)
      const bgFactor = 1 - skin * 0.72
      ;[r, g, b] = splitTone(
        r, g, b,
        -0.055 * bgFactor, 0.028 * bgFactor, 0.085 * bgFactor,
        0.075 * bgFactor, -0.022 * bgFactor, 0.068 * bgFactor,
      )
      ;[r, g, b] = adjustVibrance(r, g, b, 1.0 + 0.26 * bgFactor, 0.22 * bgFactor)
      // Subtle stage rim warmth on skin without turning faces purple
      r = clamp01(r + 0.020 * skin)
      g = clamp01(g + 0.006 * skin)
      b = clamp01(b + 0.012 * skin)
      break
    }
    case 'Moody Noir': {
      // Cinematic B&W: portrait-flattering red-weighted luminance, deep S-curve, silver-halide rolloff + cool selenium tint
      const lum = clamp01(0.34 * r + 0.56 * g + 0.10 * b + 0.025 * skin)
      const c = filmicCurve(lum, 1.24, 0.016, 0.32)
      r = clamp01(c * 0.985 + 0.004 * (1 - c))
      g = clamp01(c * 0.995 + 0.006 * (1 - c))
      b = clamp01(c * 1.022 + 0.016 * (1 - c))
      break
    }
  }
  return [r, g, b]
}

const lutCache = new Map<CameraLook, Uint8Array>()

/**
 * Generates (and caches) a 16x16x16 RGBA8 3D LUT texture buffer ordered as:
 * index = ((b * LUT_SIZE + g) * LUT_SIZE + r) * 4
 * Suitable for direct upload to WebGL2 `texImage3D(TEXTURE_3D, 0, RGBA8, 16, 16, 16, 0, RGBA, UNSIGNED_BYTE, data)`.
 */
export function getLut3D(look: CameraLook): Uint8Array {
  const existing = lutCache.get(look)
  if (existing) return existing
  const size = LUT_SIZE
  const data = new Uint8Array(size * size * size * 4)
  const inv = 1 / (size - 1)
  let ptr = 0
  for (let b = 0; b < size; b++) {
    const bf = b * inv
    for (let g = 0; g < size; g++) {
      const gf = g * inv
      for (let r = 0; r < size; r++) {
        const rf = r * inv
        const [or, og, ob] = gradeRgb(look, rf, gf, bf)
        data[ptr++] = Math.round(clamp01(or) * 255)
        data[ptr++] = Math.round(clamp01(og) * 255)
        data[ptr++] = Math.round(clamp01(ob) * 255)
        data[ptr++] = 255
      }
    }
  }
  lutCache.set(look, data)
  return data
}

/**
 * Applies the exact 3D LUT via trilinear interpolation to a small 2D canvas (e.g. 64x64 look strip thumbnail).
 * Fast (~0.1ms for 64x64) and guarantees look preview tiles match the WebGL2 shader output exactly.
 */
export function applyLutToThumbnail(ctx: CanvasRenderingContext2D, look: CameraLook, strength = 0.85): void {
  if (look === 'Original' || strength <= 0.001) return
  const { width, height } = ctx.canvas
  if (width <= 0 || height <= 0) return
  const img = ctx.getImageData(0, 0, width, height)
  const px = img.data
  const lut = getLut3D(look)
  const n = LUT_SIZE
  const scale = (n - 1) / 255
  for (let i = 0; i < px.length; i += 4) {
    const rf = px[i] * scale
    const gf = px[i + 1] * scale
    const bf = px[i + 2] * scale
    const r0 = Math.min(n - 2, rf | 0)
    const g0 = Math.min(n - 2, gf | 0)
    const b0 = Math.min(n - 2, bf | 0)
    const tr = rf - r0
    const tg = gf - g0
    const tb = bf - b0
    const i000 = ((b0 * n + g0) * n + r0) * 4
    const i100 = i000 + 4
    const i010 = i000 + n * 4
    const i110 = i010 + 4
    const i001 = i000 + n * n * 4
    const i101 = i001 + 4
    const i011 = i001 + n * 4
    const i111 = i011 + 4
    for (let c = 0; c < 3; c++) {
      const c00 = lut[i000 + c] + (lut[i100 + c] - lut[i000 + c]) * tr
      const c10 = lut[i010 + c] + (lut[i110 + c] - lut[i010 + c]) * tr
      const c01 = lut[i001 + c] + (lut[i101 + c] - lut[i001 + c]) * tr
      const c11 = lut[i011 + c] + (lut[i111 + c] - lut[i011 + c]) * tr
      const c0 = c00 + (c10 - c00) * tg
      const c1 = c01 + (c11 - c01) * tg
      const graded = c0 + (c1 - c0) * tb
      px[i + c] = Math.round(px[i + c] + (graded - px[i + c]) * strength)
    }
  }
  ctx.putImageData(img, 0, 0)
}
