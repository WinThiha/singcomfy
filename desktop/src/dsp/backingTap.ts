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

  function deliver(block: Block) {
    // Convert the end of the source block into the shared performance timeline,
    // including the time it spent queued before the page received the message.
    const end = block.time + block.left.length / ctx.sampleRate
    const age = Math.max(0, ctx.currentTime - end)
    emit({ ...block, capturedAt: performance.timeOrigin + performance.now() - age * 1000 })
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
          time: playbackTime - 2 * inputBuffer.duration,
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
      input.disconnect()
      if (processor instanceof AudioWorkletNode) processor.port.close()
      else if (processor) processor.onaudioprocess = null
      processor?.disconnect()
      sink.disconnect()
    },
  }
}
