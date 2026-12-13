import { ArrayBufferTarget, Muxer } from 'mp4-muxer'
import type { RecordedTake } from './recorderEngine'

interface ExportInput extends Pick<RecordedTake, 'videoPackets' | 'videoDecoderConfig'> {
  width: number
  height: number
  targetSampleRate: number
  left: Float32Array
  right: Float32Array
}

async function pickSupportedAudioConfig(sampleRate: number): Promise<{ codec: 'aac' | 'opus'; config: AudioEncoderConfig } | null> {
  if (typeof AudioEncoder === 'undefined') return null
  const aac: AudioEncoderConfig = {
    codec: 'mp4a.40.2',
    sampleRate,
    numberOfChannels: 2,
    bitrate: 192_000,
  }
  try {
    const res = await AudioEncoder.isConfigSupported(aac)
    if (res.supported) return { codec: 'aac', config: res.config ?? aac }
  } catch { /* fall through */ }

  const opus: AudioEncoderConfig = {
    codec: 'opus',
    sampleRate: 48000,
    numberOfChannels: 2,
    bitrate: 160_000,
  }
  try {
    const res = await AudioEncoder.isConfigSupported(opus)
    if (res.supported) return { codec: 'opus', config: res.config ?? opus }
  } catch { /* unsupported */ }

  return null
}

async function encode(take: ExportInput): Promise<Uint8Array> {
  const { targetSampleRate, left, right } = take
  const audioSpec = await pickSupportedAudioConfig(targetSampleRate)
  if (!audioSpec) {
    throw new Error('Audio encoding (AAC/Opus) is not supported on this system; cannot export mixed MP4.')
  }

  const target = new ArrayBufferTarget()
  const muxer = new Muxer({
    target,
    video: {
      codec: 'avc',
      width: take.width,
      height: take.height,
    },
    audio: {
      codec: audioSpec.codec,
      sampleRate: targetSampleRate,
      numberOfChannels: 2,
    },
    fastStart: 'in-memory',
  })

  // 1. Add pre-encoded H.264 video packets (zero re-encoding!)
  let firstVideo = true
  for (const pkt of take.videoPackets) {
    const chunk = new EncodedVideoChunk({
      type: pkt.type,
      timestamp: pkt.timestamp,
      duration: pkt.duration,
      data: pkt.data,
    })
    if (firstVideo && take.videoDecoderConfig) {
      muxer.addVideoChunk(chunk, { decoderConfig: take.videoDecoderConfig })
      firstVideo = false
    } else {
      muxer.addVideoChunk(chunk)
    }
  }

  // 2. Encode and add mixed stereo audio
  if (audioSpec) {
    let audioError: unknown = null
    let drain: (() => void) | undefined
    const audioEncoder = new AudioEncoder({
      output: (chunk, meta) => {
        muxer.addAudioChunk(chunk, meta)
      },
      error: (err) => {
        audioError = err
        drain?.()
      },
    })
    audioEncoder.ondequeue = () => {
      if (audioEncoder.encodeQueueSize < 64) drain?.()
    }
    audioEncoder.configure(audioSpec.config)

    const totalFrames = left.length
    const chunkFrames = 1024

    for (let offset = 0; offset < totalFrames; offset += chunkFrames) {
      const frames = Math.min(chunkFrames, totalFrames - offset)
      const planar = new Float32Array(frames * 2)
      planar.set(left.subarray(offset, offset + frames), 0)
      planar.set(right.subarray(offset, offset + frames), frames)
      const timestamp = Math.round((offset * 1_000_000) / targetSampleRate)
      const audioData = new AudioData({
        format: 'f32-planar',
        sampleRate: targetSampleRate,
        numberOfFrames: frames,
        numberOfChannels: 2,
        timestamp,
        data: planar,
      })
      audioEncoder.encode(audioData)
      audioData.close()
      // A mid-song flush can end an AAC sequence and insert padding at each
      // queue boundary. Wait for space without interrupting the encoder.
      if (audioEncoder.encodeQueueSize >= 128) {
        await new Promise<void>(resolve => { drain = resolve })
        drain = undefined
        if (audioError) throw audioError
      }
    }

    await audioEncoder.flush()
    audioEncoder.close()
    if (audioError) throw audioError
  }

  muxer.finalize()
  return new Uint8Array(target.buffer)
}

self.onmessage = async ({ data }: MessageEvent<ExportInput>) => {
  try {
    const result = await encode(data)
    self.postMessage({ result }, { transfer: [result.buffer] })
  } catch (error) {
    self.postMessage({ error: error instanceof Error ? error.message : 'MP4 export failed.' })
  }
}
