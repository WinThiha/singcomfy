export const CAPTURE_MODULE_URL = 'singcomfy-dsp://worklet/capture.js'

export interface BackingTap {
  input: GainNode
  stop(): void
}

type Block = { time: number; left: Float32Array; right: Float32Array }

export function createBackingTap(ctx: AudioContext, url: string, emit: (block: Block & { capturedAt: number }) => void): BackingTap {
  const input = ctx.createGain()
  const sink = ctx.createGain()
  sink.gain.value = 0
  sink.connect(ctx.destination)
  let processor: AudioWorkletNode | ScriptProcessorNode | undefined
  let stopped = false
  let origin: number | undefined
  let originFromTimestamp = false
  function resetClock() { origin = undefined; originFromTimestamp = false }
  ctx.addEventListener('statechange', resetClock)

  function deliver(block: Block) {
    // Map the block to speaker/headphone playout, including queued device audio.
    const end = block.time + block.left.length / ctx.sampleRate
    const { contextTime = 0, performanceTime = 0 } = ctx.getOutputTimestamp?.() ?? {}
    const render = performance.now() - ctx.currentTime * 1000
    const output = performanceTime - contextTime * 1000
    const hasTimestamp = contextTime > 0 && output >= render && output <= render + 1000
    const fresh = hasTimestamp
      ? output : render + ((ctx.baseLatency || 0) + (ctx.outputLatency || 0)) * 1000
    if (origin === undefined || (hasTimestamp && !originFromTimestamp) || Math.abs(fresh - origin) > 250) {
      origin = fresh
      originFromTimestamp = hasTimestamp
    } else if (hasTimestamp) {
      origin += (fresh - origin) * 0.1
    }
    emit({ ...block, capturedAt: performance.timeOrigin + origin + end * 1000 })
  }

  async function attach() {
    try {
      await ctx.audioWorklet.addModule(url)
      if (stopped) return
      const node = new AudioWorkletNode(ctx, 'singcomfy-backing-capture', {
        channelCount: 2, channelCountMode: 'explicit',
      })
      node.port.onmessage = (event: MessageEvent<Block>) => {
        if (!stopped) deliver(event.data)
      }
      processor = node
    } catch (error) {
      if (stopped) return
      // Third-party frames may disallow the local worklet. Leave their policy intact.
      console.warn('Audio worklet unavailable, using buffered backing capture', error)
      const node = ctx.createScriptProcessor(4096, 2, 2)
      node.onaudioprocess = ({ inputBuffer, playbackTime }) => {
        if (!stopped) deliver({
          time: playbackTime - inputBuffer.duration,
          left: inputBuffer.getChannelData(0).slice(), right: inputBuffer.getChannelData(1).slice(),
        })
      }
      processor = node
    }
    input.connect(processor).connect(sink)
  }
  void attach()

  return {
    input,
    stop() {
      stopped = true
      ctx.removeEventListener('statechange', resetClock)
      input.disconnect()
      if (processor instanceof AudioWorkletNode) processor.port.close()
      else if (processor) processor.onaudioprocess = null
      processor?.disconnect()
      sink.disconnect()
    },
  }
}
