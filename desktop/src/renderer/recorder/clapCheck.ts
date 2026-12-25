// https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task
import { HandLandmarker } from '@mediapipe/tasks-vision'
import loader from '@mediapipe/tasks-vision/vision_wasm_module_internal.js?url'
import binary from '@mediapipe/tasks-vision/vision_wasm_module_internal.wasm?url'
import model from './vision/hand_landmarker.task?url'
import type { AudioStem } from './mixEngine'

export async function checkHands(frames: [number, HTMLCanvasElement][], mic: AudioStem, vocal: number, live: () => boolean) {
  const peaks: number[] = []
  for (let i = 0; i + 240 <= mic.left.length; i += 240) {
    let peak = 0
    for (let j = i; j < i + 240; j++) peak = Math.max(peak, Math.abs(mic.left[j]))
    peaks.push(peak)
  }
  const threshold = Math.max(.037, [...peaks].sort((a, b) => a - b)[Math.floor(peaks.length / 2)] * 8, Math.max(...peaks) / 5)
  const attacks: number[] = []
  peaks.forEach((peak, i) => {
    if (i >= 15 && peak >= threshold && peaks.slice(i - 15, i).every(x => x < threshold / 2)
      && i * 5 - (attacks.at(-1) ?? -500) > 350) attacks.push(i * 5)
  })
  if (attacks.length !== 3) return
  const url = (path: string) => new URL(path, document.baseURI).href
  const detector = await HandLandmarker.createFromOptions({ wasmLoaderPath: url(loader), wasmBinaryPath: url(binary) },
    { baseOptions: { modelAssetPath: url(model) }, runningMode: 'VIDEO', numHands: 2 })
  const gaps: { time: number; distance: number }[] = []
  try {
    for (const [time, image] of frames) {
      if (!live()) return
      if (!attacks.some(t => Math.abs(t - time) <= 300)) continue
      const hands = detector.detectForVideo(image, time).landmarks
      if (hands.length === 2) {
        const distance = (a: typeof hands[0][0], b: typeof hands[0][0]) =>
          Math.hypot((a.x - b.x) * image.width, (a.y - b.y) * image.height)
        const scale = Math.min(...hands.map(h => distance(h[0], h[9])))
        if (scale >= 10) gaps.push({ time, distance: distance(hands[0][9], hands[1][9]) / scale })
      }
      await new Promise(resolve => setTimeout(resolve, 0))
    }
  } finally { detector.close() }
  const offsets: number[] = []
  for (const sound of attacks) {
    const window = gaps.filter(g => Math.abs(g.time - sound) <= 300)
    const contact = window.sort((a, b) => a.distance - b.distance)[0]
    if (!contact || contact.distance > .55 || ![-1, 1].every(sign => window.some(g => {
      const dt = (g.time - contact.time) * sign
      return dt >= 30 && dt <= 200 && g.distance > 1
    }))) return
    offsets.push(Math.round(contact.time - sound))
  }
  offsets.sort((a, b) => a - b)
  if (offsets[2] - offsets[0] <= 40 && Math.abs(offsets[1] - vocal) <= 1000) return offsets[1] - vocal
}
