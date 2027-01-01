// Bundled MediaPipe model, loaded only when person segmentation is requested.
// https://storage.googleapis.com/mediapipe-models/image_segmenter/selfie_segmenter/float16/1/selfie_segmenter.tflite
import VisionWorker from './cameraWorker?worker'
import type { VisionRequest, VisionResult } from './cameraWorker'
import loaderUrl from '@mediapipe/tasks-vision/vision_wasm_module_internal.js?url'
import binaryUrl from '@mediapipe/tasks-vision/vision_wasm_module_internal.wasm?url'
import personUrl from './vision/selfie_segmenter.tflite?url'
import { CameraGlPipeline, type DepthLayerSpec } from './cameraGl'
import { applyLutToThumbnail, looks, type CameraLook } from './cameraLut'

export { applyLutToThumbnail, looks, type CameraLook, type DepthLayerSpec }

export interface CameraEffects {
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

export const defaultCamera: CameraEffects = {
  look: 'Original',
  strength: 80,
  beautify: 0,
  smoothing: 65,
  tone: 45,
  lighting: 55,
  eyes: 50,
  glow: 30,
  lipTint: 25,
  teeth: 25,
  slim: 0,
  light: 0,
  background: 'None',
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
  private lastTimestamp = 0
  private started = false
  private fail: (reason: string) => void
  result?: VisionResult

  constructor(private task: VisionRequest['task'], notify: (message: string) => void) {
    const fail = (reason: string) => {
      console.error('Camera tracking', task, reason)
      this.stop()
      notify('Person detection unavailable. Turn background off and on to retry.')
    }
    this.fail = fail
    try {
      this.worker = new VisionWorker()
    } catch (error) {
      fail(String(error))
      return
    }
    this.worker.onerror = event => fail(event.message)
    this.worker.onmessage = ({ data }: MessageEvent<VisionResult>) => {
      if (data.error) return fail(data.error)
      if (!this.result && data.mask) {
        window.clearTimeout(this.timeout)
        this.timeout = undefined
        notify('')
      }
      if (data.mask) this.result = data
      this.busy = false
    }
  }

  update(source: HTMLVideoElement, timestamp: number) {
    if (!this.worker || this.busy) return
    const vw = source.videoWidth
    const vh = source.videoHeight
    if (vw <= 0 || vh <= 0) return
    if (!this.started) {
      this.started = true
      this.timeout = window.setTimeout(() => {
        this.fail('No camera result within 25 seconds')
      }, 25000)
    }
    // selfie_segmenter operates at 256x256; avoid wasting CPU scaling up to 384px.
    const scale = Math.min(1, 256 / Math.max(vw, vh))
    const width = Math.max(1, Math.round(vw * scale))
    const height = Math.max(1, Math.round(vh * scale))
    if (this.sample.width !== width || this.sample.height !== height) {
      this.sample.width = width
      this.sample.height = height
    }
    this.sample.getContext('2d')!.drawImage(source, 0, 0, width, height)
    const frame = this.sample.transferToImageBitmap()
    const ts = Math.max(this.lastTimestamp + 1, Math.round(timestamp))
    this.lastTimestamp = ts
    const request: VisionRequest = {
      task: this.task, timestamp: ts, frame,
      modelAssetPath: absolute(personUrl),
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

export class CameraBackground {
  private gl = new CameraGlPipeline()
  // Lightweight 2D fallback surfaces used only when WebGL2 is unavailable or context-lost
  private mask = surface()
  private foreground = surface()
  private backdrop = surface()
  private person?: Tracker
  private face?: Tracker
  private exportWorker?: Worker
  private exportSample = new OffscreenCanvas(1, 1)
  private exportLastTs = 0
  private exportMask?: ImageData
  private lastVision = -Infinity
  private ready2d = false

  /** True when the WebGL2 pipeline handles full composite + 3D LUT + fill light in GPU. */
  get usesGpu(): boolean {
    return this.gl.available
  }

  track(task: VisionRequest['task'], notify: (message: string) => void) {
    if (task !== 'person') return () => {}
    notify('Finding people…')
    const tracker = new Tracker(task, notify)
    this.person = tracker
    this.lastVision = -Infinity
    this.ready2d = false
    return () => {
      tracker.stop()
      this.person = undefined
      this.ready2d = false
      notify('')
    }
  }

  /** Runs deterministic single-frame person segmentation for offline MP4 export. */
  async segmentFrame(video: HTMLVideoElement, timestampMs: number): Promise<void> {
    const vw = video.videoWidth
    const vh = video.videoHeight
    if (vw <= 0 || vh <= 0) return
    if (!this.exportWorker) {
      this.exportWorker = new VisionWorker()
      this.exportLastTs = 0
    }
    const worker = this.exportWorker
    const scale = Math.min(1, 256 / Math.max(vw, vh))
    const width = Math.max(1, Math.round(vw * scale))
    const height = Math.max(1, Math.round(vh * scale))
    if (this.exportSample.width !== width || this.exportSample.height !== height) {
      this.exportSample.width = width
      this.exportSample.height = height
    }
    this.exportSample.getContext('2d')!.drawImage(video, 0, 0, width, height)
    const frame = this.exportSample.transferToImageBitmap()
    const ts = Math.max(this.exportLastTs + 1, Math.round(timestampMs))
    this.exportLastTs = ts
    const request: VisionRequest = {
      task: 'person',
      timestamp: ts,
      frame,
      modelAssetPath: absolute(personUrl),
      wasm: { wasmLoaderPath: absolute(loaderUrl), wasmBinaryPath: absolute(binaryUrl) },
    }
    const result = await new Promise<VisionResult>((resolve, reject) => {
      const cleanup = () => {
        worker.removeEventListener('message', onMsg)
        worker.removeEventListener('error', onErr)
        window.clearTimeout(timer)
      }
      const onMsg = (ev: MessageEvent<VisionResult>) => {
        cleanup()
        if (ev.data.error) reject(new Error(ev.data.error))
        else resolve(ev.data)
      }
      const onErr = (ev: ErrorEvent) => {
        cleanup()
        reject(new Error(ev.message || 'Segmentation worker error'))
      }
      const timer = window.setTimeout(() => {
        cleanup()
        reject(new Error('Segmentation timed out during export'))
      }, 25000)
      worker.addEventListener('message', onMsg)
      worker.addEventListener('error', onErr)
      worker.postMessage(request, [frame])
    }).catch((err) => {
      console.error('Export segmentation error:', err)
      return undefined
    })
    if (result?.mask) {
      this.exportMask = result.mask
    }
  }

  get blurSource() {
    return this.ready2d ? this.backdrop.canvas : null
  }

  compose(
    video: HTMLVideoElement,
    fx: CameraEffects,
    backdropMedia?: HTMLImageElement | HTMLVideoElement | null,
    depthLayer?: DepthLayerSpec | null,
    backdropFocus?: { x: number; y: number },
  ): HTMLVideoElement | HTMLCanvasElement | null {
    const segmented = fx.background !== 'None' || Boolean(depthLayer)
    const hasGrade = fx.look !== 'Original' || fx.light > 0
    if (!segmented && !hasGrade) return video

    // Schedule non-blocking MediaPipe person segmentation at ~30Hz in live mode;
    // offline export populates this.exportMask deterministically per frame.
    let mask: ImageData | undefined
    if (segmented) {
      if (this.exportMask) {
        mask = this.exportMask
      } else {
        const now = performance.now()
        if (now - this.lastVision >= 32) {
          this.lastVision = now
          this.person?.update(video, now)
        }
        mask = this.person?.result?.mask
      }
    }

    // Primary path: WebGL2 GPU pipeline (3D LUT, filmic fill light, joint-bilateral matte, disc bokeh, depth layer)
    if (this.gl.available) {
      const safeFx = fx.beautify > 0 ? { ...fx, beautify: 0 } : fx
      const rendered = this.gl.render(video, safeFx, mask, undefined, backdropMedia, depthLayer, backdropFocus)
      if (rendered) return rendered
    }

    // Graceful 2D fallback if WebGL2 is unavailable or context is lost
    if (!segmented) return video
    if (!this.person && !this.exportMask) return null
    if (!mask) return null
    const w = video.videoWidth
    const h = video.videoHeight
    if (w <= 0 || h <= 0) return null
    if (this.foreground.canvas.width !== w || this.foreground.canvas.height !== h) {
      this.foreground.canvas.width = w
      this.foreground.canvas.height = h
      this.backdrop.canvas.width = Math.max(1, Math.round(w / 4))
      this.backdrop.canvas.height = Math.max(1, Math.round(h / 4))
    }
    this.backdrop.drawImage(video, 0, 0, this.backdrop.canvas.width, this.backdrop.canvas.height)
    const fg = this.foreground
    fg.globalCompositeOperation = 'source-over'
    fg.filter = 'none'
    fg.drawImage(video, 0, 0, w, h)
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
    this.ready2d = true
    return this.foreground.canvas
  }

  dispose(): void {
    this.person?.stop()
    this.face?.stop()
    this.exportWorker?.terminate()
    this.exportWorker = undefined
    this.exportMask = undefined
    this.gl.dispose()
  }
}

/**
 * CSS filter approximation used only as a graceful fallback when WebGL2 is unavailable.
 * When WebGL2 is active, all color looks & fill light run via hardware 3D LUT in cameraGl.ts.
 */
export function cameraFilter(settings: CameraEffects): string {
  const p = settings.strength / 100
  const look = {
    Original: '',
    'Clean Portrait': `contrast(${1 + 0.06 * p}) saturate(${1 + 0.08 * p}) brightness(${1 + 0.03 * p})`,
    'Warm Film': `sepia(${0.28 * p}) contrast(${1 + 0.06 * p}) saturate(${1 + 0.14 * p})`,
    'Bright Pop': `brightness(${1 + 0.10 * p}) contrast(${1 + 0.10 * p}) saturate(${1 + 0.22 * p})`,
    'Soft Glow': `contrast(${1 - 0.12 * p}) brightness(${1 + 0.10 * p}) saturate(${1 - 0.08 * p})`,
    'Stage Neon': `contrast(${1 + 0.16 * p}) saturate(${1 + 0.40 * p})`,
    'Moody Noir': `grayscale(${p}) contrast(${1 + 0.24 * p})`,
  }[settings.look]
  return (look + (settings.light ? ` brightness(${1 + settings.light / 220})` : '')).trim() || 'none'
}
