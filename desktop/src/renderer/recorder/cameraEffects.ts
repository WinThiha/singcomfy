// Bundled MediaPipe models, loaded only for the requested effect.
// https://storage.googleapis.com/mediapipe-models/image_segmenter/selfie_segmenter/float16/1/selfie_segmenter.tflite
// https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task
import VisionWorker from './cameraWorker?worker'
import type { VisionRequest, VisionResult } from './cameraWorker'
import loaderUrl from '@mediapipe/tasks-vision/vision_wasm_module_internal.js?url'
import binaryUrl from '@mediapipe/tasks-vision/vision_wasm_module_internal.wasm?url'
import personUrl from './vision/selfie_segmenter.tflite?url'
import faceUrl from './vision/face_landmarker.task?url'

export const looks = ['Original', 'Golden', 'Soft', 'Neon', 'Noir'] as const
export interface CameraEffects {
  look: typeof looks[number]
  strength: number
  beautify: number
  smoothing: number
  tone: number
  lighting: number
  eyes: number
  glow: number
  light: number
  background: 'None' | 'Blur' | 'Replace'
}

export const defaultCamera: CameraEffects = {
  look: 'Original', strength: 80, beautify: 0, smoothing: 65, tone: 45,
  lighting: 55, eyes: 50, glow: 30, light: 0, background: 'None',
}

function surface(willReadFrequently = false) {
  return document.createElement('canvas').getContext('2d', { willReadFrequently })!
}

const absolute = (url: string) => new URL(url, document.baseURI).href
class Tracker {
  private worker?: Worker
  private sample = new OffscreenCanvas(1, 1)
  busy = false
  private timeout?: number
  result?: VisionResult

  constructor(private task: VisionRequest['task'], notify: (message: string) => void) {
    const fail = (reason: string) => {
      console.error('Camera tracking', task, reason)
      this.stop()
      notify(task === 'face' ? 'Beautify unavailable. Turn it off and on to retry.' :
        'Person detection unavailable. Turn background off and on to retry.')
    }
    try {
      this.worker = new VisionWorker()
    } catch (error) {
      fail(String(error))
      return
    }
    this.timeout = window.setTimeout(() => fail('No camera result within 15 seconds'), 15000)
    this.worker.onerror = event => fail(event.message)
    this.worker.onmessage = ({ data }: MessageEvent<VisionResult>) => {
      if (data.error) return fail(data.error)
      if (!this.result) {
        window.clearTimeout(this.timeout)
        notify('')
      }
      this.result = data
      this.busy = false
    }
  }

  update(source: HTMLCanvasElement, timestamp: number) {
    if (!this.worker) return
    const scale = Math.min(1, 384 / Math.max(source.width, source.height))
    const width = Math.max(1, Math.round(source.width * scale))
    const height = Math.max(1, Math.round(source.height * scale))
    if (this.sample.width !== width || this.sample.height !== height) {
      this.sample.width = width
      this.sample.height = height
    }
    this.sample.getContext('2d')!.drawImage(source, 0, 0, width, height)
    const frame = this.sample.transferToImageBitmap()
    const request: VisionRequest = {
      task: this.task, timestamp, frame,
      modelAssetPath: absolute(this.task === 'face' ? faceUrl : personUrl),
      wasm: { wasmLoaderPath: absolute(loaderUrl), wasmBinaryPath: absolute(binaryUrl) },
    }
    this.busy = true
    this.worker.postMessage(request, [frame])
  }

  stop() {
    window.clearTimeout(this.timeout)
    this.worker?.terminate()
    this.worker = undefined
    this.busy = false
    this.result = undefined
  }
}

// Ordered MediaPipe face contours. Keep lips and eyes out of the skin pass.
const oval = [10,338,297,332,284,251,389,356,454,323,361,288,397,365,379,378,400,377,152,148,176,149,150,136,172,58,132,93,234,127,162,21,54,103,67,109]
const eyes = [[33,160,158,133,153,144], [362,385,387,263,373,380]]
const lips = [61,39,0,269,291,405,17,181]

// Work only on a face crop. Red stores the feathered skin weight, green
// the eye detail weight. The face boundary never receives a painted color.
class BeautyPass {
  private region = surface()
  private weights = surface(true)
  private detail = surface(true)
  private soft = surface(true)

  apply(ctx: CanvasRenderingContext2D, points: NonNullable<VisionResult['face']>, fx: CameraEffects) {
    const { width: w, height: h } = ctx.canvas
    const xs = oval.map(i => points[i].x * w)
    const ys = oval.map(i => points[i].y * h)
    const x = Math.max(0, Math.floor(Math.min(...xs)))
    const y = Math.max(0, Math.floor(Math.min(...ys)))
    const width = Math.min(w, Math.ceil(Math.max(...xs))) - x
    const height = Math.min(h, Math.ceil(Math.max(...ys))) - y
    if (width < 16 || height < 16) return

    // Keep the working surfaces stable as the detected bounds move.
    const size = 256
    const { region, weights, detail, soft } = this
    for (const layer of [region, weights, detail, soft]) {
      if (layer.canvas.width !== size) layer.canvas.width = layer.canvas.height = size
    }
    const path = (indices: number[]) => {
      const shape = new Path2D()
      for (const i of indices) shape.lineTo((points[i].x * w - x) * size / width, (points[i].y * h - y) * size / height)
      shape.closePath()
      return shape
    }
    region.fillStyle = 'black'
    region.fillRect(0, 0, size, size)
    region.fillStyle = 'red'
    region.fill(path(oval))
    region.lineJoin = 'round'
    region.lineWidth = 34
    region.stroke(path(oval))
    region.lineWidth = 13
    for (const indices of [lips, ...eyes, [70, 63, 105, 66, 107], [336, 296, 334, 293, 300]]) {
      const feature = path(indices)
      region.stroke(feature)
      region.fillStyle = eyes.includes(indices) ? 'lime' : 'black'
      region.fill(feature)
    }
    weights.globalCompositeOperation = 'copy'
    weights.filter = 'blur(6px)'
    weights.drawImage(region.canvas, 0, 0)
    detail.drawImage(ctx.canvas, x, y, width, height, 0, 0, size, size)
    soft.globalCompositeOperation = 'copy'
    soft.filter = 'blur(3px)'
    soft.drawImage(detail.canvas, 0, 0)

    const mask = weights.getImageData(0, 0, size, size).data
    const base = soft.getImageData(0, 0, size, size).data
    const image = detail.getImageData(0, 0, size, size)
    const pixels = image.data
    const strength = fx.beautify / 100
    const skinStrength = Math.max(fx.smoothing, fx.tone, fx.lighting, fx.glow) / 100
    for (let i = 0; i < pixels.length; i += 4) {
      const skin = mask[i] / 255
      const eye = mask[i + 1] / 255
      const weight = Math.max(skin * skinStrength, eye * fx.eyes / 100)
      pixels[i + 3] = 255 * strength * weight
      if (!weight) continue
      const light = (pixels[i] + 2 * pixels[i + 1] + pixels[i + 2]) / 4
      const low = (base[i] + 2 * base[i + 1] + base[i + 2]) / 4
      // Preserve high contrast features, shadows and specular highlights.
      const edge = 1 / (1 + ((light - low) / 14) ** 2)
      const exposure = light * (255 - light) / 16256
      const lift = exposure * (fx.lighting * 0.14 + fx.glow * low / 2400)
      for (let k = i; k < i + 3; k++) {
        const delta = base[k] - pixels[k]
        const smooth = delta * fx.smoothing * 0.007 + (delta + light - low) * fx.tone * 0.004
        const enhance = exposure * 0.12 - delta * 0.004
        pixels[k] += (skin * edge * (smooth + lift) + eye * fx.eyes * enhance) / weight
      }
    }
    detail.putImageData(image, 0, 0)
    ctx.drawImage(detail.canvas, x, y, width, height)
  }
}

export class CameraBackground {
  private mask = surface()
  private beauty = new BeautyPass()
  private source = surface()
  private foreground = surface()
  private backdrop = surface()
  private person?: Tracker
  private face?: Tracker
  private pending = false
  private ready = false
  private last = -Infinity

  track(task: VisionRequest['task'], notify: (message: string) => void) {
    notify(task === 'face' ? 'Starting Beautify…' : 'Finding people…')
    const tracker = new Tracker(task, notify)
    this[task] = tracker
    this.pending = this.ready = false
    return () => {
      tracker.stop()
      this[task] = undefined
      this.pending = this.ready = false
      notify('')
    }
  }

  get blurSource() {
    return this.ready ? this.backdrop.canvas : null
  }

  compose(video: HTMLVideoElement, fx: CameraEffects) {
    const segmented = fx.background !== 'None'
    if (!segmented && !fx.beautify) return video
    if (segmented && !this.person) return null
    const person = segmented ? this.person : undefined
    const face = fx.beautify ? this.face : undefined
    const w = video.videoWidth, h = video.videoHeight
    const source = this.source.canvas
    if (source.width !== w || source.height !== h) {
      source.width = w
      source.height = h
      this.foreground.canvas.width = w
      this.foreground.canvas.height = h
      this.backdrop.canvas.width = Math.max(1, Math.round(w / 4))
      this.backdrop.canvas.height = Math.max(1, Math.round(h / 4))
      this.pending = this.ready = false
    }

    // Both workers inspect the same immutable camera frame. Keep displaying
    // the previous completed composite until all requested results arrive.
    if (!person?.busy && !face?.busy) {
      if (this.pending) {
        const mask = person?.result?.mask
        this.ready = !segmented || !!mask
        if (this.ready) this.render(fx, mask, face?.result?.face)
        this.pending = false
      }
      const now = performance.now()
      if (now - this.last >= 30) {
        this.last = now
        this.source.drawImage(video, 0, 0, w, h)
        person?.update(source, now)
        face?.update(source, now)
        this.pending = true
      }
    }
    return this.ready ? this.foreground.canvas : segmented ? null : video
  }

  private render(fx: CameraEffects, mask?: ImageData, points?: VisionResult['face']) {
    const source = this.source.canvas
    const { width: w, height: h } = source
    const fg = this.foreground
    fg.drawImage(source, 0, 0)
    if (fx.beautify && points?.length) this.beauty.apply(fg, points, fx)
    if (mask) {
      this.backdrop.drawImage(source, 0, 0, this.backdrop.canvas.width, this.backdrop.canvas.height)
      if (this.mask.canvas.width !== mask.width || this.mask.canvas.height !== mask.height) {
        this.mask.canvas.width = mask.width
        this.mask.canvas.height = mask.height
      }
      this.mask.putImageData(mask, 0, 0)
      fg.save()
      fg.globalCompositeOperation = 'destination-in'
      fg.filter = 'blur(' + Math.max(1, w / mask.width * 0.6) + 'px)'
      fg.drawImage(this.mask.canvas, 0, 0, w, h)
      fg.restore()
    }
  }
}

export function cameraFilter(settings: CameraEffects): string {
  const p = settings.strength / 100
  const look = {
    Original: '', Golden: 'sepia(' + 0.45 * p + ') saturate(' + (1 + p * 0.38) + ')',
    Soft: 'contrast(' + (1 - 0.18 * p) + ') brightness(' + (1 + p * 0.14) + ')',
    Neon: 'hue-rotate(' + (-55 * p) + 'deg) saturate(' + (1 + p * 0.85) + ')',
    Noir: 'grayscale(' + p + ') contrast(' + (1 + p * 0.22) + ')',
  }[settings.look]
  return (look + (settings.light ? ' brightness(' + (1 + settings.light / 200) + ')' : '')).trim() || 'none'
}
