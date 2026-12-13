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
self.onmessage = async ({ data }: MessageEvent<VisionRequest>) => {
  const { task, frame, timestamp, modelAssetPath, wasm } = data
  const options = { baseOptions: { modelAssetPath }, runningMode: 'VIDEO' as const }
  try {
    if (task === 'face') {
      face ??= await FaceLandmarker.createFromOptions(wasm, options)
      const points = face.detectForVideo(frame, timestamp).faceLandmarks[0]
      self.postMessage({ face: points ?? [] })
    } else {
      person ??= await ImageSegmenter.createFromOptions(wasm, {
        ...options, outputCategoryMask: false, outputConfidenceMasks: true,
      })
      person.segmentForVideo(frame, timestamp, result => {
        const mask = result.confidenceMasks![0]
        const scores = mask.getAsFloat32Array()
        const image = new ImageData(mask.width, mask.height)
        for (let i = 0; i < scores.length; i++) image.data[i * 4 + 3] = (scores[i] - 0.25) * 510
        self.postMessage({ mask: image }, { transfer: [image.data.buffer] })
      })
    }
  } catch (error) {
    self.postMessage({ error: String(error) })
  } finally {
    frame.close()
  }
}
