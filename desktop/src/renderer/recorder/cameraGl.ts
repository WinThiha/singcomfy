/**
 * WebGL2 GPU Camera Effects Pipeline for Desktop Recorder Mode.
 * Runs all 4 GPU passes (Beauty + Warp + Landmark Polish -> Joint-Bilateral Matte ->
 * Circular Disc Bokeh -> Composite + Filmic Fill Light + 3D LUT) into a persistent
 * WebGL2 canvas that feeds both live preview and WebCodecs RecorderSession at 30-60fps.
 */
import { getLut3D, LUT_SIZE, type CameraLook } from './cameraLut'
import { BEAUTY_FRAG, BOKEH_FRAG, COMPOSITE_FRAG, MATTE_FRAG, QUAD_VERT } from './cameraShaders'
import type { VisionResult } from './cameraWorker'

export interface DepthLayerSpec {
  title: string
  primaryHex: string
  secondaryHex: string
  accentHex: string
  energy: number
  timeSec: number
  mirrorX?: boolean
}

function hexToRgb01(hex: string): [number, number, number] {
  const clean = hex.replace('#', '')
  const val = parseInt(clean.length === 3 ? clean.replace(/(.)/g, '$1$1') : clean, 16)
  if (!Number.isFinite(val)) return [1, 0.24, 0.55]
  return [((val >> 16) & 255) / 255, ((val >> 8) & 255) / 255, (val & 255) / 255]
}

export interface GlCameraParams {
  look: CameraLook
  strength: number
  beautify: number
  smoothing: number
  tone: number
  lighting: number
  eyes: number
  glow: number
  lipTint: number
  teeth: number
  slim: number
  light: number
  background: 'None' | 'Blur' | 'Replace'
}

// MediaPipe 468-point face landmark contours
const FACE_OVAL = [
  10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288, 397, 365, 379, 378, 400, 377,
  152, 148, 176, 149, 150, 136, 172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109,
]
const LEFT_EYE = [33, 246, 161, 160, 159, 158, 157, 173, 133, 155, 154, 153, 145, 144, 163, 7]
const RIGHT_EYE = [362, 398, 384, 385, 386, 387, 388, 466, 263, 249, 390, 373, 374, 380, 381, 382]
const LEFT_BROW = [70, 63, 105, 66, 107, 55, 65, 52, 53, 46]
const RIGHT_BROW = [336, 296, 334, 293, 300, 276, 283, 282, 295, 285]
const OUTER_LIPS = [61, 185, 40, 39, 37, 0, 267, 269, 270, 409, 291, 375, 321, 405, 314, 17, 84, 181, 91, 146]
const INNER_LIPS = [78, 191, 80, 81, 82, 13, 312, 311, 310, 415, 308, 324, 318, 402, 317, 14, 87, 178, 88, 95]

interface FboTarget {
  fbo: WebGLFramebuffer
  tex: WebGLTexture
  width: number
  height: number
}

interface FaceAnchors {
  center: [number, number]
  size: [number, number]
  leftEye: [number, number]
  rightEye: [number, number]
  leftJaw: [number, number]
  rightJaw: [number, number]
  chin: [number, number]
}

function compileShader(gl: WebGL2RenderingContext, type: number, source: string): WebGLShader {
  const shader = gl.createShader(type)
  if (!shader) throw new Error('Failed to create WebGL2 shader')
  gl.shaderSource(shader, source)
  gl.compileShader(shader)
  if (!gl.getShaderParameter(shader, gl.COMPILE_STATUS)) {
    const log = gl.getShaderInfoLog(shader) || 'Unknown shader compile error'
    gl.deleteShader(shader)
    throw new Error(log)
  }
  return shader
}

function createProgram(gl: WebGL2RenderingContext, vertSrc: string, fragSrc: string): WebGLProgram {
  const vs = compileShader(gl, gl.VERTEX_SHADER, vertSrc)
  const fs = compileShader(gl, gl.FRAGMENT_SHADER, fragSrc)
  const prog = gl.createProgram()
  if (!prog) throw new Error('Failed to create WebGL2 program')
  gl.attachShader(prog, vs)
  gl.attachShader(prog, fs)
  gl.linkProgram(prog)
  gl.deleteShader(vs)
  gl.deleteShader(fs)
  if (!gl.getProgramParameter(prog, gl.LINK_STATUS)) {
    const log = gl.getProgramInfoLog(prog) || 'Unknown program link error'
    gl.deleteProgram(prog)
    throw new Error(log)
  }
  return prog
}

function createTex2D(gl: WebGL2RenderingContext, filter: number = gl.LINEAR): WebGLTexture {
  const tex = gl.createTexture()
  if (!tex) throw new Error('Failed to create WebGL2 texture')
  gl.bindTexture(gl.TEXTURE_2D, tex)
  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, filter)
  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, filter)
  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE)
  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE)
  return tex
}

function createFbo(gl: WebGL2RenderingContext, width: number, height: number): FboTarget {
  const tex = createTex2D(gl, gl.LINEAR)
  gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, width, height, 0, gl.RGBA, gl.UNSIGNED_BYTE, null)
  const fbo = gl.createFramebuffer()
  if (!fbo) throw new Error('Failed to create WebGL2 framebuffer')
  gl.bindFramebuffer(gl.FRAMEBUFFER, fbo)
  gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, tex, 0)
  gl.bindFramebuffer(gl.FRAMEBUFFER, null)
  return { fbo, tex, width, height }
}

function resizeFbo(gl: WebGL2RenderingContext, target: FboTarget, width: number, height: number): void {
  if (target.width === width && target.height === height) return
  target.width = width
  target.height = height
  gl.bindTexture(gl.TEXTURE_2D, target.tex)
  gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, width, height, 0, gl.RGBA, gl.UNSIGNED_BYTE, null)
}

export class CameraGlPipeline {
  readonly canvas: HTMLCanvasElement
  private gl: WebGL2RenderingContext | null = null
  private contextLost = false

  private beautyProg: WebGLProgram | null = null
  private matteProg: WebGLProgram | null = null
  private bokehProg: WebGLProgram | null = null
  private compositeProg: WebGLProgram | null = null
  private vao: WebGLVertexArrayObject | null = null

  private cameraTex: WebGLTexture | null = null
  private faceMaskTex: WebGLTexture | null = null
  private segMaskTex: WebGLTexture | null = null
  private backdropTex: WebGLTexture | null = null
  private depthLayerTex: WebGLTexture | null = null
  private lutTextures = new Map<CameraLook, WebGLTexture>()

  private readonly depthCanvas: HTMLCanvasElement
  private readonly depthCtx: CanvasRenderingContext2D
  private lastDepthKey = ''
  private hasDepthTex = false

  private beautyFbo: FboTarget | null = null
  private matteFbo: FboTarget | null = null
  private bokehFbo: FboTarget | null = null

  // Persistent 256x256 2D canvas for rasterizing MediaPipe landmark channels (packed into raw RGBA bytes)
  private readonly maskSize = 256
  private readonly maskTmpCanvas: HTMLCanvasElement
  private readonly maskTmpCtx: CanvasRenderingContext2D
  private readonly maskBytes: Uint8Array
  private lastFaceRef: VisionResult['face'] | undefined
  private lastMaskRef: ImageData | undefined
  private anchors: FaceAnchors | null = null
  private hasFaceMask = false
  private hasSegMask = false
  private width = 0
  private height = 0

  private readonly onContextLost = (e: Event): void => {
    e.preventDefault()
    this.contextLost = true
  }
  private readonly onContextRestored = (): void => {
    this.contextLost = false
    this.initGl()
  }

  constructor() {
    this.canvas = document.createElement('canvas')
    this.canvas.width = 2
    this.canvas.height = 2
    this.canvas.addEventListener('webglcontextlost', this.onContextLost, false)
    this.canvas.addEventListener('webglcontextrestored', this.onContextRestored, false)

    this.maskTmpCanvas = document.createElement('canvas')
    this.maskTmpCanvas.width = this.maskSize
    this.maskTmpCanvas.height = this.maskSize
    this.maskTmpCtx = this.maskTmpCanvas.getContext('2d', { willReadFrequently: true })!
    this.maskBytes = new Uint8Array(this.maskSize * this.maskSize * 4)

    this.depthCanvas = document.createElement('canvas')
    this.depthCanvas.width = 768
    this.depthCanvas.height = 512
    this.depthCtx = this.depthCanvas.getContext('2d')!

    this.initGl()
  }

  get available(): boolean {
    return this.gl !== null && !this.contextLost
  }

  private initGl(): void {
    const gl = this.canvas.getContext('webgl2', {
      alpha: false,
      antialias: false,
      depth: false,
      stencil: false,
      preserveDrawingBuffer: false,
      powerPreference: 'high-performance',
    })
    if (!gl) {
      this.gl = null
      return
    }
    try {
      this.gl = gl
      this.beautyProg = createProgram(gl, QUAD_VERT, BEAUTY_FRAG)
      this.matteProg = createProgram(gl, QUAD_VERT, MATTE_FRAG)
      this.bokehProg = createProgram(gl, QUAD_VERT, BOKEH_FRAG)
      this.compositeProg = createProgram(gl, QUAD_VERT, COMPOSITE_FRAG)
      this.vao = gl.createVertexArray()

      this.cameraTex = createTex2D(gl, gl.LINEAR)
      this.faceMaskTex = createTex2D(gl, gl.LINEAR)
      this.segMaskTex = createTex2D(gl, gl.LINEAR)
      this.backdropTex = createTex2D(gl, gl.LINEAR)
      this.depthLayerTex = createTex2D(gl, gl.LINEAR)

      this.lutTextures.clear()
      this.beautyFbo = null
      this.matteFbo = null
      this.bokehFbo = null
      this.lastFaceRef = undefined
      this.lastMaskRef = undefined
      this.hasFaceMask = false
      this.hasSegMask = false
      this.hasDepthTex = false
      this.lastDepthKey = ''
      this.width = 0
      this.height = 0
    } catch (err) {
      console.error('CameraGlPipeline init failed, falling back to 2D:', err)
      this.gl = null
    }
  }

  private ensureSize(w: number, h: number): void {
    const gl = this.gl
    if (!gl) return
    if (this.width !== w || this.height !== h) {
      this.width = w
      this.height = h
      this.canvas.width = w
      this.canvas.height = h
    }
    const halfW = Math.max(2, Math.round(w / 2))
    const halfH = Math.max(2, Math.round(h / 2))
    if (!this.beautyFbo) {
      this.beautyFbo = createFbo(gl, w, h)
      this.matteFbo = createFbo(gl, halfW, halfH)
      this.bokehFbo = createFbo(gl, halfW, halfH)
    } else {
      resizeFbo(gl, this.beautyFbo, w, h)
      resizeFbo(gl, this.matteFbo!, halfW, halfH)
      resizeFbo(gl, this.bokehFbo!, halfW, halfH)
    }
  }

  private getLutTexture(look: CameraLook): WebGLTexture {
    const gl = this.gl!
    const cached = this.lutTextures.get(look)
    if (cached) return cached
    const tex = gl.createTexture()!
    gl.bindTexture(gl.TEXTURE_3D, tex)
    gl.texParameteri(gl.TEXTURE_3D, gl.TEXTURE_MIN_FILTER, gl.LINEAR)
    gl.texParameteri(gl.TEXTURE_3D, gl.TEXTURE_MAG_FILTER, gl.LINEAR)
    gl.texParameteri(gl.TEXTURE_3D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE)
    gl.texParameteri(gl.TEXTURE_3D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE)
    gl.texParameteri(gl.TEXTURE_3D, gl.TEXTURE_WRAP_R, gl.CLAMP_TO_EDGE)
    gl.texImage3D(
      gl.TEXTURE_3D,
      0,
      gl.RGBA8,
      LUT_SIZE,
      LUT_SIZE,
      LUT_SIZE,
      0,
      gl.RGBA,
      gl.UNSIGNED_BYTE,
      getLut3D(look),
    )
    this.lutTextures.set(look, tex)
    return tex
  }

  /**
   * Rasterizes MediaPipe 468-point face landmarks into a 256x256 RGBA mask texture:
   * - R: feathered face skin oval minus eyes, eyebrows, and lips
   * - G: feathered eye region (sclera/iris)
   * - B: feathered outer lip ring (outer minus inner mouth)
   * - A: inner mouth (teeth) mask
   */
  private updateFaceMask(points: VisionResult['face'] | undefined): void {
    if (points === this.lastFaceRef) return
    this.lastFaceRef = points
    if (!points || points.length < 468) {
      this.hasFaceMask = false
      this.anchors = null
      return
    }

    const sz = this.maskSize
    const trace = (indices: number[], scale = 1, cx = 0.5, cy = 0.5): Path2D => {
      const p = new Path2D()
      for (let i = 0; i < indices.length; i++) {
        const pt = points[indices[i]]
        const x = (cx + (pt.x - cx) * scale) * sz
        const y = (cy + (pt.y - cy) * scale) * sz
        if (i === 0) p.moveTo(x, y)
        else p.lineTo(x, y)
      }
      p.closePath()
      return p
    }

    // Compute face bounding anchors in normalized UV (0..1)
    let minX = 1, maxX = 0, minY = 1, maxY = 0
    for (const idx of FACE_OVAL) {
      const pt = points[idx]
      if (pt.x < minX) minX = pt.x
      if (pt.x > maxX) maxX = pt.x
      if (pt.y < minY) minY = pt.y
      if (pt.y > maxY) maxY = pt.y
    }
    const faceW = Math.max(0.04, maxX - minX)
    const faceH = Math.max(0.04, maxY - minY)
    const centerX = (minX + maxX) * 0.5
    const centerY = (minY + maxY) * 0.5

    const avgPts = (ids: number[]): [number, number] => {
      let sx = 0, sy = 0
      for (const id of ids) {
        sx += points[id].x
        sy += points[id].y
      }
      return [sx / ids.length, sy / ids.length]
    }
    const leftEye = avgPts([33, 133, 159, 145])
    const rightEye = avgPts([362, 263, 386, 374])
    const leftJaw: [number, number] = [points[172].x, points[172].y]
    const rightJaw: [number, number] = [points[397].x, points[397].y]
    const chin: [number, number] = [points[152].x, points[152].y]

    this.anchors = {
      center: [centerX, centerY],
      size: [faceW, faceH],
      leftEye,
      rightEye,
      leftJaw,
      rightJaw,
      chin,
    }

    // Draw R/G/B/A channels cleanly via temporary canvas + ImageData packing so channels never bleed
    const tmp = this.maskTmpCtx
    const drawChannel = (drawFn: (c: CanvasRenderingContext2D) => void, blurPx: number): Uint8ClampedArray => {
      tmp.save()
      tmp.globalCompositeOperation = 'source-over'
      tmp.filter = 'none'
      tmp.clearRect(0, 0, sz, sz)
      tmp.fillStyle = '#000'
      tmp.fillRect(0, 0, sz, sz)
      if (blurPx > 0) tmp.filter = `blur(${blurPx}px)`
      drawFn(tmp)
      tmp.restore()
      return tmp.getImageData(0, 0, sz, sz).data
    }

    const featherSkin = Math.max(2, faceW * sz * 0.085)
    const featherFeat = Math.max(1, faceW * sz * 0.025)

    // R channel: face oval (slightly inset) minus eyes, brows, and lips
    const rData = drawChannel((c) => {
      c.fillStyle = '#fff'
      c.fill(trace(FACE_OVAL, 0.94, centerX, centerY))
      c.fillStyle = '#000'
      c.strokeStyle = '#000'
      c.lineJoin = 'round'
      c.lineWidth = Math.max(2, faceW * sz * 0.032)
      for (const poly of [LEFT_EYE, RIGHT_EYE, LEFT_BROW, RIGHT_BROW, OUTER_LIPS]) {
        const path = trace(poly)
        c.fill(path)
        c.stroke(path)
      }
    }, featherSkin)

    // G channel: eyes
    const gData = drawChannel((c) => {
      c.fillStyle = '#fff'
      c.fill(trace(LEFT_EYE))
      c.fill(trace(RIGHT_EYE))
    }, featherFeat)

    // B channel: lips (outer minus inner opening)
    const bData = drawChannel((c) => {
      c.fillStyle = '#fff'
      c.fill(trace(OUTER_LIPS))
      c.fillStyle = '#000'
      c.fill(trace(INNER_LIPS))
    }, featherFeat)

    // A channel: inner mouth / teeth
    const aData = drawChannel((c) => {
      c.fillStyle = '#fff'
      c.fill(trace(INNER_LIPS))
    }, featherFeat * 0.7)

    const dst = this.maskBytes
    for (let i = 0; i < dst.length; i += 4) {
      dst[i] = rData[i]
      dst[i + 1] = gData[i]
      dst[i + 2] = bData[i]
      dst[i + 3] = aData[i]
    }

    const gl = this.gl
    if (gl && this.faceMaskTex) {
      gl.bindTexture(gl.TEXTURE_2D, this.faceMaskTex)
      gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, 0)
      gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, 0)
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, sz, sz, 0, gl.RGBA, gl.UNSIGNED_BYTE, dst)
      this.hasFaceMask = true
    }
  }

  private updateSegMask(mask: ImageData | undefined): void {
    if (mask === this.lastMaskRef) return
    this.lastMaskRef = mask
    if (!mask || !this.gl || !this.segMaskTex) {
      this.hasSegMask = false
      return
    }
    const gl = this.gl
    gl.activeTexture(gl.TEXTURE1)
    gl.bindTexture(gl.TEXTURE_2D, this.segMaskTex)
    gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, 0)
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, mask)
    this.hasSegMask = true
  }

  private updateDepthLayer(spec: DepthLayerSpec | null | undefined, w: number, h: number): void {
    const gl = this.gl
    if (!gl || !this.depthLayerTex || !spec) {
      this.hasDepthTex = false
      return
    }
    const cleanTitle = (spec.title.trim() || 'SINGCOMFY').toUpperCase()
    const key = `${cleanTitle}|${w}x${h}|${spec.primaryHex}|${spec.secondaryHex}|${spec.accentHex}`
    if (key === this.lastDepthKey && this.hasDepthTex) return
    this.lastDepthKey = key

    // Size offscreen title canvas proportionally to camera frame (max 1024px wide)
    const targetW = Math.min(1024, Math.max(512, w))
    const targetH = Math.max(256, Math.round((targetW * h) / Math.max(1, w)))
    if (this.depthCanvas.width !== targetW || this.depthCanvas.height !== targetH) {
      this.depthCanvas.width = targetW
      this.depthCanvas.height = targetH
    }
    const ctx = this.depthCtx
    ctx.clearRect(0, 0, targetW, targetH)

    // Place title cleanly across upper backdrop behind/above head so it never covers the singer's face
    const maxTextW = targetW * 0.88
    const baseSize = Math.round(Math.min(targetW * 0.13, targetH * 0.135))
    ctx.textAlign = 'center'
    ctx.textBaseline = 'middle'

    const layoutLines = (size: number): string[] => {
      ctx.font = `900 ${size}px system-ui, -apple-system, "Segoe UI", sans-serif`
      if (ctx.measureText(cleanTitle).width <= maxTextW) return [cleanTitle]
      const words = cleanTitle.split(/\s+/)
      if (words.length <= 1) return [cleanTitle.slice(0, 14)]
      const line1: string[] = []
      const line2: string[] = []
      for (const word of words) {
        const candidate = [...line1, word].join(' ')
        if (line1.length === 0 || (line2.length === 0 && ctx.measureText(candidate).width <= maxTextW)) {
          line1.push(word)
        } else {
          line2.push(word)
        }
      }
      return line2.length > 0 ? [line1.join(' '), line2.join(' ')] : [line1.join(' ')]
    }

    let fontSize = baseSize
    let lines = layoutLines(fontSize)
    while (fontSize > 36 && lines.some((l) => ctx.measureText(l).width > maxTextW)) {
      fontSize -= 6
      lines = layoutLines(fontSize)
    }

    const lineHeight = fontSize * 1.04
    const centerY = targetH * (lines.length > 1 ? 0.19 : 0.16)
    const grad = ctx.createLinearGradient(targetW * 0.15, centerY - lineHeight, targetW * 0.85, centerY + lineHeight)
    grad.addColorStop(0, '#ffffff')
    grad.addColorStop(0.5, spec.accentHex)
    grad.addColorStop(1, spec.primaryHex)

    ctx.save()
    ctx.shadowColor = spec.primaryHex
    ctx.shadowBlur = Math.max(16, fontSize * 0.28)
    ctx.lineJoin = 'round'
    ctx.lineWidth = Math.max(4, fontSize * 0.06)
    ctx.strokeStyle = 'rgba(10, 8, 18, 0.52)'
    ctx.fillStyle = grad
    lines.forEach((line, idx) => {
      const y = centerY + (idx - (lines.length - 1) * 0.5) * lineHeight
      ctx.strokeText(line, targetW * 0.5, y)
      ctx.fillText(line, targetW * 0.5, y)
    })
    ctx.restore()

    gl.activeTexture(gl.TEXTURE5)
    gl.bindTexture(gl.TEXTURE_2D, this.depthLayerTex)
    gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, 0)
    gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, 0)
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, this.depthCanvas)
    this.hasDepthTex = true
  }

  render(
    video: HTMLVideoElement,
    fx: GlCameraParams,
    segMask?: ImageData,
    facePoints?: VisionResult['face'],
    backdropMedia?: HTMLImageElement | HTMLVideoElement | null,
    depthLayer?: DepthLayerSpec | null,
    backdropFocus?: { x: number; y: number },
  ): HTMLCanvasElement | null {
    const gl = this.gl
    if (!gl || this.contextLost || !this.beautyProg || !this.matteProg || !this.bokehProg || !this.compositeProg) {
      return null
    }
    const w = video.videoWidth
    const h = video.videoHeight
    if (w <= 0 || h <= 0) return null

    this.ensureSize(w, h)

    // Upload camera video frame (top-to-bottom UV matches MediaPipe normalized coords when FLIP_Y = 0)
    gl.activeTexture(gl.TEXTURE0)
    gl.bindTexture(gl.TEXTURE_2D, this.cameraTex)
    gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, 0)
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, video)

    const needBeauty = fx.beautify > 0
    if (needBeauty) {
      this.updateFaceMask(facePoints)
    }

    const bgMode = fx.background === 'Blur' ? 1 : fx.background === 'Replace' ? 2 : 0
    const wantDepth = Boolean(depthLayer)
    if (bgMode !== 0 || wantDepth) {
      this.updateSegMask(segMask)
    }
    if (wantDepth) {
      this.updateDepthLayer(depthLayer, w, h)
    } else {
      this.hasDepthTex = false
    }

    gl.bindVertexArray(this.vao)

    // --- PASS 1: Beauty + Warp + Landmark Polish ---
    let fgTex = this.cameraTex!
    if (needBeauty && this.hasFaceMask && this.anchors && this.beautyFbo) {
      gl.bindFramebuffer(gl.FRAMEBUFFER, this.beautyFbo.fbo)
      gl.viewport(0, 0, this.beautyFbo.width, this.beautyFbo.height)
      gl.useProgram(this.beautyProg)

      gl.activeTexture(gl.TEXTURE0)
      gl.bindTexture(gl.TEXTURE_2D, this.cameraTex)
      gl.uniform1i(gl.getUniformLocation(this.beautyProg, 'uCamera'), 0)

      gl.activeTexture(gl.TEXTURE1)
      gl.bindTexture(gl.TEXTURE_2D, this.faceMaskTex)
      gl.uniform1i(gl.getUniformLocation(this.beautyProg, 'uFaceMask'), 1)

      gl.uniform1f(gl.getUniformLocation(this.beautyProg, 'uFlipY'), 0.0)
      gl.uniform2f(gl.getUniformLocation(this.beautyProg, 'uTexelSize'), 1 / w, 1 / h)
      gl.uniform1f(gl.getUniformLocation(this.beautyProg, 'uAspect'), w / h)
      gl.uniform1f(gl.getUniformLocation(this.beautyProg, 'uHasFace'), 1.0)
      gl.uniform1f(gl.getUniformLocation(this.beautyProg, 'uBeautify'), fx.beautify / 100)
      gl.uniform1f(gl.getUniformLocation(this.beautyProg, 'uSmooth'), fx.smoothing / 100)
      gl.uniform1f(gl.getUniformLocation(this.beautyProg, 'uTone'), fx.tone / 100)
      gl.uniform1f(gl.getUniformLocation(this.beautyProg, 'uLighting'), fx.lighting / 100)
      gl.uniform1f(gl.getUniformLocation(this.beautyProg, 'uEyes'), fx.eyes / 100)
      gl.uniform1f(gl.getUniformLocation(this.beautyProg, 'uGlow'), fx.glow / 100)
      gl.uniform1f(gl.getUniformLocation(this.beautyProg, 'uLipTint'), fx.lipTint / 100)
      gl.uniform1f(gl.getUniformLocation(this.beautyProg, 'uTeeth'), fx.teeth / 100)
      gl.uniform1f(gl.getUniformLocation(this.beautyProg, 'uSlim'), fx.slim / 100)

      const a = this.anchors
      gl.uniform2f(gl.getUniformLocation(this.beautyProg, 'uFaceCenter'), a.center[0], a.center[1])
      gl.uniform2f(gl.getUniformLocation(this.beautyProg, 'uFaceSize'), a.size[0], a.size[1])
      gl.uniform2f(gl.getUniformLocation(this.beautyProg, 'uLeftEye'), a.leftEye[0], a.leftEye[1])
      gl.uniform2f(gl.getUniformLocation(this.beautyProg, 'uRightEye'), a.rightEye[0], a.rightEye[1])
      gl.uniform2f(gl.getUniformLocation(this.beautyProg, 'uLeftJaw'), a.leftJaw[0], a.leftJaw[1])
      gl.uniform2f(gl.getUniformLocation(this.beautyProg, 'uRightJaw'), a.rightJaw[0], a.rightJaw[1])
      gl.uniform2f(gl.getUniformLocation(this.beautyProg, 'uChin'), a.chin[0], a.chin[1])

      gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4)
      fgTex = this.beautyFbo.tex
    }

    // --- PASS 2: Joint-Bilateral Edge-Refined Matte ---
    const matteReady = (bgMode !== 0 || wantDepth) && this.hasSegMask && this.matteFbo !== null
    if (matteReady && this.matteFbo) {
      gl.bindFramebuffer(gl.FRAMEBUFFER, this.matteFbo.fbo)
      gl.viewport(0, 0, this.matteFbo.width, this.matteFbo.height)
      gl.useProgram(this.matteProg)

      gl.activeTexture(gl.TEXTURE0)
      gl.bindTexture(gl.TEXTURE_2D, this.cameraTex)
      gl.uniform1i(gl.getUniformLocation(this.matteProg, 'uCamera'), 0)

      gl.activeTexture(gl.TEXTURE1)
      gl.bindTexture(gl.TEXTURE_2D, this.segMaskTex)
      gl.uniform1i(gl.getUniformLocation(this.matteProg, 'uRawMask'), 1)

      gl.uniform1f(gl.getUniformLocation(this.matteProg, 'uFlipY'), 0.0)
      gl.uniform2f(gl.getUniformLocation(this.matteProg, 'uTexelSize'), 1 / this.matteFbo.width, 1 / this.matteFbo.height)

      gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4)
    }

    // --- PASS 3: Circular Disc Bokeh (for Blur, or Replace fallback when no media picked yet) ---
    let hasBackdrop = false
    let bgUvRect: [number, number, number, number] = [0, 0, 1, 1]
    if (bgMode === 2 && backdropMedia) {
      const ready = backdropMedia instanceof HTMLVideoElement
        ? backdropMedia.readyState >= 2 && backdropMedia.videoWidth > 0
        : backdropMedia.complete && backdropMedia.naturalWidth > 0
      if (ready && this.backdropTex) {
        const bw = backdropMedia instanceof HTMLVideoElement ? backdropMedia.videoWidth : backdropMedia.naturalWidth
        const bh = backdropMedia instanceof HTMLVideoElement ? backdropMedia.videoHeight : backdropMedia.naturalHeight
        gl.activeTexture(gl.TEXTURE3)
        gl.bindTexture(gl.TEXTURE_2D, this.backdropTex)
        gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, 0)
        gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, backdropMedia)
        // Compute aspect-fill (cover) UV rect so backdrop never stretches
        // Note: camera output is mirrored horizontally when drawn on screen, so flip X for Replace media
        // so user's backdrop text/image stays un-mirrored!
        const fx = Math.max(0, Math.min(1, backdropFocus?.x ?? 0.5))
        const fy = Math.max(0, Math.min(1, backdropFocus?.y ?? 0.5))
        const srcAspect = bw / bh
        const dstAspect = w / h
        let sx = 1, sy = 1, ox = 0, oy = 0
        if (srcAspect > dstAspect) {
          sx = dstAspect / srcAspect
          ox = Math.max(0, Math.min(1 - sx, fx - sx * 0.5))
        } else {
          sy = srcAspect / dstAspect
          oy = Math.max(0, Math.min(1 - sy, fy - sy * 0.5))
        }
        // Mirror X in UV so drawCover(..., mirror=true) displays backdrop un-mirrored
        bgUvRect = [ox + sx, oy, -sx, sy]
        hasBackdrop = true
      }
    }

    if (matteReady && (bgMode === 1 || (bgMode === 2 && !hasBackdrop)) && this.bokehFbo && this.matteFbo) {
      gl.bindFramebuffer(gl.FRAMEBUFFER, this.bokehFbo.fbo)
      gl.viewport(0, 0, this.bokehFbo.width, this.bokehFbo.height)
      gl.useProgram(this.bokehProg)

      gl.activeTexture(gl.TEXTURE0)
      gl.bindTexture(gl.TEXTURE_2D, this.cameraTex)
      gl.uniform1i(gl.getUniformLocation(this.bokehProg, 'uCamera'), 0)

      gl.activeTexture(gl.TEXTURE1)
      gl.bindTexture(gl.TEXTURE_2D, this.matteFbo.tex)
      gl.uniform1i(gl.getUniformLocation(this.bokehProg, 'uMatte'), 1)

      gl.uniform1f(gl.getUniformLocation(this.bokehProg, 'uFlipY'), 0.0)
      gl.uniform2f(gl.getUniformLocation(this.bokehProg, 'uTexelSize'), 1 / this.bokehFbo.width, 1 / this.bokehFbo.height)
      const radius = Math.max(8, Math.min(20, Math.min(this.bokehFbo.width, this.bokehFbo.height) * 0.032))
      gl.uniform1f(gl.getUniformLocation(this.bokehProg, 'uRadius'), radius)

      gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4)
    }

    // --- PASS 4: Composite + Filmic Fill Light + 3D LUT Color Grading ---
    gl.bindFramebuffer(gl.FRAMEBUFFER, null)
    gl.viewport(0, 0, w, h)
    gl.useProgram(this.compositeProg)

    gl.activeTexture(gl.TEXTURE0)
    gl.bindTexture(gl.TEXTURE_2D, fgTex)
    gl.uniform1i(gl.getUniformLocation(this.compositeProg, 'uForeground'), 0)

    gl.activeTexture(gl.TEXTURE1)
    gl.bindTexture(gl.TEXTURE_2D, this.matteFbo ? this.matteFbo.tex : this.segMaskTex)
    gl.uniform1i(gl.getUniformLocation(this.compositeProg, 'uMatte'), 1)

    gl.activeTexture(gl.TEXTURE2)
    gl.bindTexture(gl.TEXTURE_2D, this.bokehFbo ? this.bokehFbo.tex : this.cameraTex)
    gl.uniform1i(gl.getUniformLocation(this.compositeProg, 'uBokeh'), 2)

    gl.activeTexture(gl.TEXTURE3)
    gl.bindTexture(gl.TEXTURE_2D, this.backdropTex)
    gl.uniform1i(gl.getUniformLocation(this.compositeProg, 'uBackdrop'), 3)

    const useLut = fx.look !== 'Original'
    gl.activeTexture(gl.TEXTURE4)
    gl.bindTexture(gl.TEXTURE_3D, this.getLutTexture(fx.look))
    gl.uniform1i(gl.getUniformLocation(this.compositeProg, 'uLut'), 4)

    const depthActive = wantDepth && this.hasDepthTex && this.depthLayerTex !== null
    gl.activeTexture(gl.TEXTURE5)
    gl.bindTexture(gl.TEXTURE_2D, this.depthLayerTex)
    gl.uniform1i(gl.getUniformLocation(this.compositeProg, 'uDepthLayer'), 5)

    // Flip Y on final screen output so WebGL bottom-left origin aligns with Canvas 2D top-left origin
    gl.uniform1f(gl.getUniformLocation(this.compositeProg, 'uFlipY'), 1.0)
    gl.uniform1i(gl.getUniformLocation(this.compositeProg, 'uBgMode'), bgMode)
    gl.uniform1f(gl.getUniformLocation(this.compositeProg, 'uHasMatte'), matteReady ? 1.0 : 0.0)
    gl.uniform1f(gl.getUniformLocation(this.compositeProg, 'uHasBackdrop'), hasBackdrop ? 1.0 : 0.0)
    gl.uniform1f(gl.getUniformLocation(this.compositeProg, 'uHasDepthLayer'), depthActive ? 1.0 : 0.0)
    gl.uniform4f(gl.getUniformLocation(this.compositeProg, 'uBackdropUvRect'), bgUvRect[0], bgUvRect[1], bgUvRect[2], bgUvRect[3])
    // Mirror X in depth UV when camera output is drawn mirrored so title reads left-to-right
    const mirrorDepth = depthLayer?.mirrorX ?? true
    gl.uniform4f(
      gl.getUniformLocation(this.compositeProg, 'uDepthUvRect'),
      mirrorDepth ? 1.0 : 0.0,
      0.0,
      mirrorDepth ? -1.0 : 1.0,
      1.0,
    )
    const pRgb = hexToRgb01(depthLayer?.primaryHex ?? '#ff3d8b')
    const sRgb = hexToRgb01(depthLayer?.secondaryHex ?? '#8b5cf6')
    gl.uniform3f(gl.getUniformLocation(this.compositeProg, 'uDepthHaloColor'), pRgb[0], pRgb[1], pRgb[2])
    gl.uniform3f(gl.getUniformLocation(this.compositeProg, 'uDepthHaloAccent'), sRgb[0], sRgb[1], sRgb[2])
    gl.uniform1f(gl.getUniformLocation(this.compositeProg, 'uDepthEnergy'), depthLayer?.energy ?? 0.2)
    gl.uniform1f(gl.getUniformLocation(this.compositeProg, 'uDepthTime'), depthLayer?.timeSec ?? 0)
    gl.uniform1f(gl.getUniformLocation(this.compositeProg, 'uAspect'), w / Math.max(1, h))
    gl.uniform1f(gl.getUniformLocation(this.compositeProg, 'uFillLight'), fx.light / 100)
    gl.uniform1f(gl.getUniformLocation(this.compositeProg, 'uLutStrength'), fx.strength / 100)
    gl.uniform1f(gl.getUniformLocation(this.compositeProg, 'uUseLut'), useLut ? 1.0 : 0.0)

    gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4)
    gl.bindVertexArray(null)

    return this.canvas
  }

  dispose(): void {
    this.canvas.removeEventListener('webglcontextlost', this.onContextLost)
    this.canvas.removeEventListener('webglcontextrestored', this.onContextRestored)
    const gl = this.gl
    if (!gl) return
    for (const prog of [this.beautyProg, this.matteProg, this.bokehProg, this.compositeProg]) {
      if (prog) gl.deleteProgram(prog)
    }
    for (const tex of [this.cameraTex, this.faceMaskTex, this.segMaskTex, this.backdropTex, this.depthLayerTex]) {
      if (tex) gl.deleteTexture(tex)
    }
    for (const tex of this.lutTextures.values()) {
      gl.deleteTexture(tex)
    }
    this.lutTextures.clear()
    for (const target of [this.beautyFbo, this.matteFbo, this.bokehFbo]) {
      if (target) {
        gl.deleteFramebuffer(target.fbo)
        gl.deleteTexture(target.tex)
      }
    }
    if (this.vao) gl.deleteVertexArray(this.vao)
    this.gl = null
  }
}
