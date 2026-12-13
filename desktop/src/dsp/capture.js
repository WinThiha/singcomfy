// Use a packaged module so the renderer's script policy also applies to capture.
class SingComfyMicCapture extends AudioWorkletProcessor {
  process(inputs) {
    const input = inputs[0]?.[0]
    if (input?.length) {
      const mono = input.slice()
      this.port.postMessage({ frame: currentFrame, mono }, [mono.buffer])
    }
    return true
  }
}
registerProcessor('singcomfy-mic-capture', SingComfyMicCapture)

// Batch stereo quanta to keep IPC off the render thread and preserve source time.
class SingComfyBackingCapture extends AudioWorkletProcessor {
  used = 0
  left = new Float32Array(1024)
  right = new Float32Array(1024)

  process(inputs) {
    const [left, right = left] = inputs[0]
    if (!left) {
      this.used = 0
      return true
    }
    for (let i = 0; i < left.length; i++) {
      this.left[this.used] = left[i]
      this.right[this.used++] = right[i]
      if (this.used === this.left.length) {
        this.port.postMessage({
          time: (currentFrame + i + 1 - this.used) / sampleRate, left: this.left, right: this.right,
        })
        this.used = 0
      }
    }
    return true
  }
}
registerProcessor('singcomfy-backing-capture', SingComfyBackingCapture)
