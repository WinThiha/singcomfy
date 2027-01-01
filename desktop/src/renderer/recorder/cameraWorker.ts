import { FaceLandmarker, ImageSegmenter } from '@mediapipe/tasks-vision'

export interface VisionRequest {
  task: 'face' | 'person'
  frame: ImageBitmap
  timestamp: number
  modelAssetPath: string
  wasm: { wasmLoaderPath: string; wasmBinaryPath: string }
}

export interface VisionResult {
  face?: { x: number; y: number }[]
  mask?: ImageData
  error?: string
}

// Each worker owns one task. The compositor only submits another frame
// once this one has completed, so a slow device never queues stale frames.
let face: FaceLandmarker | undefined
let person: ImageSegmenter | undefined

// Temporal EMA state for person segmentation mask to eliminate edge flicker
let emaScores: Float32Array | null = null
let emaWidth = 0
let emaHeight = 0
let lastTimestamp = 0

self.onmessage = async ({ data }: MessageEvent<VisionRequest>) => {
  const { task, frame, timestamp, modelAssetPath, wasm } = data
  const options = { baseOptions: { modelAssetPath }, runningMode: 'VIDEO' as const }
  const ts = Math.max(lastTimestamp + 1, Math.round(timestamp))
  lastTimestamp = ts
  try {
    if (task === 'face') {
      face ??= await FaceLandmarker.createFromOptions(wasm, options)
      const points = face.detectForVideo(frame, ts).faceLandmarks[0]
      self.postMessage({ face: points ?? [] })
    } else {
      person ??= await ImageSegmenter.createFromOptions(wasm, {
        ...options, outputCategoryMask: false, outputConfidenceMasks: true,
      })
      person.segmentForVideo(frame, ts, result => {
        const mask = result.confidenceMasks?.[0]
        if (!mask) {
          self.postMessage({ mask: undefined })
          return
        }
        const scores = mask.getAsFloat32Array()
        const count = mask.width * mask.height
        if (!emaScores || emaWidth !== mask.width || emaHeight !== mask.height) {
          emaScores = new Float32Array(scores)
          emaWidth = mask.width
          emaHeight = mask.height
        } else {
          // Adaptive temporal EMA: smoother on steady edges, responsive on fast motion
          for (let i = 0; i < count; i++) {
            const cur = scores[i]
            const prev = emaScores[i]
            const diff = Math.abs(cur - prev)
            const alpha = diff > 0.25 ? 0.85 : 0.65
            emaScores[i] = prev + (cur - prev) * alpha
          }
        }
        const image = new ImageData(mask.width, mask.height)
        const dst = image.data
        for (let i = 0; i < count; i++) {
          const v = Math.max(0, Math.min(255, Math.round(emaScores[i] * 255)))
          dst[i * 4 + 3] = v
        }
        self.postMessage({ mask: image }, { transfer: [image.data.buffer] })
      })
    }
  } catch (error) {
    self.postMessage({ error: String(error) })
  } finally {
    frame.close()
  }
}
