/// <reference lib="dom" />

import type { AbLoop, FxParams, RecorderVideoRect, SingBrowserTelemetry } from '../shared/types'

export const STRETCH_MODULE_URL = 'singcomfy-dsp://worklet/stretch.mjs'
export const BROWSER_STATE_CHANNEL = 'singcomfy:browser:state'
export const BROWSER_COMMAND_CHANNEL = 'singcomfy:browser:cmd'
export const BROWSER_ACTION_CHANNEL = 'singcomfy:browser:action'
export const BROWSER_READY_CHANNEL = 'singcomfy:browser:ready'
export const BROWSER_EDITABLE_FOCUS_CHANNEL = 'singcomfy:browser:editable'
export const BROWSER_PLAYBACK_CHANNEL = 'singcomfy:browser:playback'
export const BROWSER_SHORTCUT_CHANNEL = 'singcomfy:browser:shortcut'
export const BROWSER_RECORD_AUDIO_CHANNEL = 'singcomfy:browser:record-audio'
export const BROWSER_RECORD_RECT_CHANNEL = 'singcomfy:browser:record-rect'

const browserShortcutCodes = ['BracketLeft', 'BracketRight', 'Digit0', 'KeyV'] as const
export type BrowserShortcutCode = typeof browserShortcutCodes[number]

export function isBrowserShortcutCode(code: unknown): code is BrowserShortcutCode {
  return browserShortcutCodes.some((shortcut) => shortcut === code)
}

export type DspMode = Exclude<SingBrowserTelemetry['dspMode'], 'cors_unsupported'>
export type BrowserDspState = Pick<SingBrowserTelemetry,
  'url' | 'hasMedia' | 'playing' | 'currentTime' | 'duration' | 'dspMode' | 'isFullscreen'> & {
  loop: AbLoop
  loopRevision: number
}

export type BrowserLoopAction = 'setLoopA' | 'setLoopB' | 'clearLoop'
export type BrowserFxUpdate = { tempo: number } | { vocalRemoval: number } | { formantPreserve: boolean }
type BrowserSinkFailure = 'unavailable' | 'rejected' | 'unsupported'

export type BrowserDspAction =
  | { type: 'fxStepPitch'; delta: -1 | 1 }
  | { type: 'fxUpdate'; update: BrowserFxUpdate }
  | { type: 'loopAction'; action: BrowserLoopAction }
  | { type: 'toggleVocal' | 'resetAll' | 'exitFullscreen' }
  | { type: 'sinkResult'; ok: true; revision: number }
  | { type: 'sinkResult'; ok: false; revision: number; reason: BrowserSinkFailure }

export type BrowserOutputDevice = { deviceId: string; label?: string; revision: number }

export function parseBrowserDspAction(value: unknown): BrowserDspAction | null {
  if (!value || typeof value !== 'object') return null
  const { type, action, delta, update, ok, revision, reason } = value as Record<string, unknown>
  switch (type) {
    case 'fxStepPitch':
      return delta === -1 || delta === 1 ? { type, delta } : null
    case 'fxUpdate': {
      if (!update || typeof update !== 'object') return null
      const { tempo, vocalRemoval, formantPreserve } = update as Record<string, unknown>
      if (typeof tempo === 'number' && tempo >= 0.5 && tempo <= 1.5) return { type, update: { tempo } }
      if (typeof vocalRemoval === 'number' && vocalRemoval >= 0 && vocalRemoval <= 1) return { type, update: { vocalRemoval } }
      if (typeof formantPreserve === 'boolean') return { type, update: { formantPreserve } }
      return null
    }
    case 'loopAction':
      return action === 'setLoopA' || action === 'setLoopB' || action === 'clearLoop' ? { type, action } : null
    case 'toggleVocal':
    case 'resetAll':
    case 'exitFullscreen':
      return { type }
    case 'sinkResult':
      if (typeof revision !== 'number' || !Number.isSafeInteger(revision) || revision < 0) return null
      if (ok === true) return { type, ok, revision }
      if (ok === false && (reason === 'unavailable' || reason === 'rejected' || reason === 'unsupported')) {
        return { type, ok, revision, reason }
      }
  }
  return null
}

export function isBrowserDspState(value: unknown): value is BrowserDspState {
  if (!value || typeof value !== 'object') return false
  const { url, hasMedia, playing, currentTime, duration, dspMode, isFullscreen, loop, loopRevision } = value as BrowserDspState
  const validTime = (time: number) => Number.isFinite(time) && time >= 0
  return typeof url === 'string' && url.length <= 16_384 && typeof hasMedia === 'boolean' &&
    typeof playing === 'boolean' && (!playing || hasMedia) && typeof isFullscreen === 'boolean' &&
    validTime(currentTime) && validTime(duration) &&
    ['idle', 'loading', 'signalsmith', 'wsola_fallback', 'bypass', 'cors_unsupported', 'unsupported'].includes(dspMode) &&
    !!loop && (loop.a === null || validTime(loop.a)) &&
    (loop.b === null || (loop.a !== null && validTime(loop.b) && loop.b > loop.a + 0.25)) &&
    Number.isSafeInteger(loopRevision) && loopRevision >= 0
}

export type BrowserDspCommand =
  | { type: 'fx'; fx: FxParams; liveBypass: boolean }
  | { type: 'loop'; loop: AbLoop; revision: number }
  | { type: 'setLoopA' | 'setLoopB'; sec?: number; revision: number }
  | ({ type: 'output' } & BrowserOutputDevice)
  | { type: 'seek'; sec: number }
  | { type: 'togglePlay' | 'pauseAll' | 'exitFullscreen' }
  | { type: 'recordTap'; active: boolean }

interface BrowserBridge {
  postState(state: BrowserDspState): void
  postAction(action: BrowserDspAction): void
  postPlaybackStarted(): void
  postAudioTap?(sampleRate: number, left: Float32Array, right: Float32Array): void
  postVideoRect?(rect: RecorderVideoRect | null): void
  onCommand(callback: (command: BrowserDspCommand) => void): void
}

type AudioOutput = HTMLMediaElement | (AudioContext & { setSinkId?(id: string): Promise<void> })

export function createBrowserOutputRouter(postAction: BrowserBridge['postAction']) {
  let routing = Promise.resolve()
  let revision = 0
  let routed = new Set<AudioOutput>()

  return (targets: Set<AudioOutput>, output: BrowserOutputDevice, force = false): void => {
    if (!force && targets.size === routed.size && [...targets].every((target) => routed.has(target))) return
    routed = targets
    const current = ++revision
    if (targets.size === 0 || output.revision < 0) return
    routing = routing.then(async () => {
      if (current !== revision) return
      let sinkId = ''
      let reason: BrowserSinkFailure | undefined
      if (output.deviceId) {
        try {
          const devices = await navigator.mediaDevices?.enumerateDevices()
          const sinks = devices?.filter((device) => device.kind === 'audiooutput' && device.deviceId)
          const sink = sinks?.find((device) => device.deviceId === output.deviceId) ??
            sinks?.find((device) => output.label && device.label === output.label)
          if (sink) sinkId = sink.deviceId
          else reason = 'unavailable'
        } catch {
          reason = 'rejected'
        }
      }
      if (current !== revision) return
      await Promise.all([...targets].map(async (target) => {
        if (!target.setSinkId) {
          if (output.deviceId) reason ??= 'unsupported'
          return
        }
        try {
          await target.setSinkId(sinkId)
        } catch {
          reason ??= 'rejected'
          if (sinkId && current === revision) await target.setSinkId('').catch(() => {})
        }
      }))
      if (current !== revision) return
      if (reason) postAction({ type: 'sinkResult', ok: false, revision: output.revision, reason })
      else postAction({ type: 'sinkResult', ok: true, revision: output.revision })
    })
  }
}

export interface StretchFactory {
  (context: AudioContext): Promise<StretchNode>
  moduleUrl?: string
}

interface StretchNode extends AudioWorkletNode {
  configure(options: { preset?: 'default'; blockMs: number; intervalMs?: number; splitComputation?: boolean }): Promise<void>
  schedule(options: { active: boolean; semitones: number; tonalityHz: number; formantSemitones: number; formantCompensation: boolean; formantBaseHz: number }): Promise<unknown>
  latency(): Promise<number>
  stop(): Promise<unknown>
}

// Keep this function self-contained. The main process serializes it into the page.
export function createMediaDsp(
  ctx: AudioContext,
  el: HTMLMediaElement,
  loadStretch: () => Promise<StretchFactory>,
  initialFx: FxParams,
  initialLiveBypass: boolean,
  onMode: (mode: DspMode) => void,
  existingSource?: MediaElementAudioSourceNode,
) {
  const gains: GainNode[] = []
  const gain = (value = 1) => {
    const node = ctx.createGain()
    node.gain.value = value
    gains.push(node)
    return node
  }
  const inputBus = gain()
  inputBus.channelCount = 2
  inputBus.channelCountMode = 'explicit'
  inputBus.channelInterpretation = 'speakers'
  const splitter = ctx.createChannelSplitter(2)
  const mid = gain()
  const side = gain()
  inputBus.connect(splitter)
  splitter.connect(gain(0.5), 0).connect(mid)
  splitter.connect(gain(0.5), 1).connect(mid)
  splitter.connect(gain(0.5), 0).connect(side)
  splitter.connect(gain(-0.5), 1).connect(side)

  const midLp = ctx.createBiquadFilter()
  midLp.type = 'lowpass'
  midLp.frequency.value = 160
  midLp.Q.value = Math.SQRT1_2
  const midDryGain = gain()
  const midLpGain = gain(0)
  const sideToL = gain()
  const sideToR = gain(-1)
  mid.connect(midDryGain)
  mid.connect(midLp).connect(midLpGain)
  side.connect(sideToL)
  side.connect(sideToR)
  const merger = ctx.createChannelMerger(2)
  for (const channel of [0, 1]) {
    midDryGain.connect(merger, 0, channel)
    midLpGain.connect(merger, 0, channel)
  }
  sideToL.connect(merger, 0, 0)
  sideToR.connect(merger, 0, 1)

  const pitchDryGain = gain()
  const pitchWetGain = gain(0)
  const pitchOut = gain()
  merger.connect(pitchDryGain)
  pitchDryGain.connect(pitchOut)
  pitchWetGain.connect(pitchOut)

  // Android's shelves use 45 Hz and 12 kHz, while the UI labels are 31 Hz and 16 kHz.
  const eqFilters = [45, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 12000].map((hz, i) => {
    const filter = ctx.createBiquadFilter()
    filter.type = i === 0 ? 'lowshelf' : i === 9 ? 'highshelf' : 'peaking'
    if (filter.type === 'peaking') filter.Q.value = 1.2
    filter.frequency.value = hz
    return filter
  })
  let tail: AudioNode = pitchOut
  for (const filter of eqFilters) tail = tail.connect(filter)
  const panner = ctx.createStereoPanner()
  const master = gain()
  const limiter = ctx.createDynamicsCompressor()
  tail.connect(panner).connect(master).connect(limiter)
  limiter.threshold.value = -1
  limiter.knee.value = 3
  limiter.ratio.value = 20
  limiter.attack.value = 0.002
  limiter.release.value = 0.15
  // Build the rest of the graph before taking ownership of the element's output.
  const source = existingSource ?? ctx.createMediaElementSource(el)
  source.connect(inputBus)
  limiter.connect(ctx.destination)
  let connected = true
  let disposed = false
  let engine: DspMode = 'loading'
  let fx = initialFx
  let liveBypass = initialLiveBypass
  let stretch: StretchNode | undefined
  let fallback: ScriptProcessorNode | undefined
  let resetFallback: (() => void) | undefined
  let fallbackRatio = 1
  let configuredProfile: FxParams['pitchProfile'] | undefined
  let configuring = false
  let readyAt = 0
  let latency = 0
  let lastSemitones: number | undefined
  let lastFormant: boolean | undefined
  let wetTarget = false
  let dryAt = 0
  let resetPending = false
  const pitchFade = 0.025

  const bypassed = () => fx.masterBypass || liveBypass
  const semitones = () => bypassed() ? 0 : Math.max(-12, Math.min(12, fx.pitchSemitones))
  const mode = () => bypassed() ? 'bypass' : engine

  function smooth(param: AudioParam, value: number, at = ctx.currentTime): void {
    if (ctx.state === 'running' || at > ctx.currentTime) {
      param.setTargetAtTime(value, at, 0.015)
    } else {
      param.value = value
    }
  }

  function mixPitch(wet: boolean, at = ctx.currentTime): void {
    if (wet === wetTarget) return
    wetTarget = wet
    const now = ctx.currentTime
    const fadeEnd = Math.max(now, at) + pitchFade
    for (const [param, target] of [[pitchDryGain.gain, wet ? 0 : 1], [pitchWetGain.gain, wet ? 1 : 0]] as const) {
      param.cancelAndHoldAtTime(now)
      if (ctx.state === 'running') {
        const fadeStart = Math.max(now, at)
        // Hold the current mix during DSP warm-up, then start the fade.
        if (fadeStart > now) param.setValueAtTime(param.value, fadeStart)
        param.linearRampToValueAtTime(target, fadeEnd)
      } else {
        param.setValueAtTime(target, now)
      }
    }
    if (!wet) dryAt = fadeEnd
  }

  function setPitchDry(): void {
    wetTarget = false
    dryAt = ctx.currentTime
    for (const [param, target] of [[pitchDryGain.gain, 1], [pitchWetGain.gain, 0]] as const) {
      param.cancelScheduledValues(dryAt)
      param.setValueAtTime(target, dryAt)
    }
  }

  async function withTimeout<T>(promise: Promise<T>): Promise<T> {
    let timer = 0
    try {
      return await Promise.race([
        promise,
        new Promise<never>((_, reject) => {
          timer = window.setTimeout(() => reject(new Error('Signalsmith worklet did not respond')), 4000)
        }),
      ])
    } finally {
      window.clearTimeout(timer)
    }
  }

  function closeStretch(node: StretchNode): void {
    void node.stop().catch(() => {})
    node.port.onmessage = null
    node.port.close()
  }

  function dropStretch(): void {
    if (!stretch) return
    merger.disconnect(stretch)
    stretch.disconnect()
    closeStretch(stretch)
    stretch = undefined
  }

  function useFallback(): void {
    if (disposed || fallback) return
    mixPitch(false)
    dropStretch()
    try {
      fallback = ctx.createScriptProcessor(2048, 2, 2)
      let process = createFallbackShifter()
      resetFallback = () => { process = createFallbackShifter() }
      fallback.onaudioprocess = ({ inputBuffer, outputBuffer }) => {
        const left = inputBuffer.getChannelData(0)
        if (!wetTarget && ctx.currentTime >= dryAt) fallbackRatio = 1
        process(left, inputBuffer.numberOfChannels > 1 ? inputBuffer.getChannelData(1) : left,
          outputBuffer.getChannelData(0), outputBuffer.getChannelData(1), fallbackRatio)
      }
      merger.connect(fallback).connect(pitchWetGain)
      engine = 'wsola_fallback'
      readyAt = ctx.currentTime + (fallback.bufferSize + 2048) / ctx.sampleRate
      updatePitch()
    } catch {
      engine = 'unsupported'
    }
    onMode(mode())
  }

  async function configureStretch(node: StretchNode): Promise<void> {
    configuring = true
    mixPitch(false)
    const loading = engine === 'loading'
    try {
      if (!loading && ctx.state === 'running') {
        await new Promise<void>((resolve) => window.setTimeout(resolve, 40))
      }
      if (disposed || stretch !== node) return
      // Background pages and the audio clock can advance independently.
      if (ctx.currentTime < dryAt) setPitchDry()
      const profile = fx.pitchProfile
      resetPending = false
      await withTimeout(node.configure(profile === 'low'
        ? { blockMs: 72, intervalMs: 18, splitComputation: true }
        : { preset: 'default', blockMs: 0, splitComputation: false }))
      const nextLatency = await withTimeout(node.latency())
      if (disposed || stretch !== node) return
      latency = nextLatency
      configuredProfile = profile
      lastSemitones = undefined
      readyAt = ctx.currentTime + latency
    } catch {
      if (stretch === node) useFallback()
    } finally {
      configuring = false
    }
    if (!disposed && stretch === node) {
      engine = 'signalsmith'
      updatePitch()
      if (loading) onMode(mode())
    }
  }

  function updatePitch(): void {
    const shifted = Math.abs(semitones()) >= 0.01
    if (fallback) {
      if (shifted) fallbackRatio = 2 ** (semitones() / 12)
      mixPitch(shifted, readyAt)
      return
    }
    if (!stretch || configuring) return
    if (resetPending || configuredProfile !== fx.pitchProfile) {
      void configureStretch(stretch)
      return
    }
    const pitch = semitones()
    const formant = fx.formantPreserve
    // Retain the last wet signal while fading to dry. A muted wet path adds no spectral latency.
    if ((shifted || lastSemitones === undefined) && (pitch !== lastSemitones || formant !== lastFormant)) {
      const node = stretch
      if (!wetTarget && shifted) readyAt = ctx.currentTime + latency
      lastSemitones = pitch
      lastFormant = formant
      void withTimeout(node.schedule({
        active: true, semitones: pitch, tonalityHz: 8000,
        formantSemitones: 0, formantCompensation: formant, formantBaseHz: 0,
      })).catch(() => { if (stretch === node) useFallback() })
    }
    mixPitch(shifted, readyAt)
  }

  const apply = (next: FxParams, bypass: boolean) => {
    fx = next
    liveBypass = bypass
    const bypassedNow = bypassed()
    const vocal = bypassedNow ? 0 : Math.min(1, Math.max(0, fx.vocalRemoval))
    const sideGain = 1 + 0.6 * vocal
    smooth(midDryGain.gain, 1 - vocal)
    smooth(midLpGain.gain, vocal)
    smooth(sideToL.gain, sideGain)
    smooth(sideToR.gain, -sideGain)
    eqFilters.forEach((filter, i) => smooth(filter.gain, !bypassedNow && fx.eqEnabled ? fx.eqGains[i] ?? 0 : 0))
    smooth(panner.pan, bypassedNow ? 0 : Math.min(1, Math.max(-1, fx.balance)))
    smooth(master.gain, bypassedNow ? 1 : 10 ** (fx.gainDb / 20))
    el.preservesPitch = true
    const tempo = bypassedNow ? 1 : Math.min(1.5, Math.max(0.5, fx.tempo))
    if (el.playbackRate !== tempo) el.playbackRate = tempo
    updatePitch()
  }

  async function initStretch(): Promise<void> {
    let abandoned = false
    try {
      if (!ctx.audioWorklet) throw new Error('AudioWorklet unavailable')
      const factory = await withTimeout(loadStretch())
      if (disposed) return
      const pending = factory(ctx).then((node) => {
        if (abandoned || disposed) closeStretch(node)
        return node
      })
      const node = await withTimeout(pending)
      if (disposed) return
      stretch = node
      merger.connect(node).connect(pitchWetGain)
      node.addEventListener('processorerror', () => { if (stretch === node) useFallback() }, { once: true })
      await configureStretch(node)
    } catch {
      abandoned = true
      useFallback()
    }
  }

  // Android's stereo WSOLA fallback. It keeps both channels on the same grain offsets.
  function createFallbackShifter() {
    const ringSize = 8192
    const mask = ringSize - 1
    const grainSize = 2048
    const searchRadius = 256
    const correlationLength = 64
    const searchStep = 4
    const headroom = searchRadius + 64
    const bufL = new Float32Array(ringSize)
    const bufR = new Float32Array(ringSize)
    let writeIndex = 0
    let phase1 = 0
    let phase2 = 0.5
    let delay1 = 0
    let delay2 = 0
    let increment1 = 0
    let increment2 = 0
    let initialized = false

    function baseDelay(ratio: number): number {
      return headroom + Math.max(0, Math.ceil(grainSize * (ratio - 1)))
    }

    function pickDelay(reference: number, ratio: number): number {
      const nominal = baseDelay(ratio)
      const increment = 1 - ratio
      const travel = increment * grainSize
      const min = Math.max(-searchRadius, Math.ceil(32 - nominal - Math.min(0, travel)))
      const max = Math.min(searchRadius, Math.floor(ringSize - 64 - nominal - Math.max(0, travel)))
      let best = 0
      let bestScore = -Infinity
      const search = (start: number, end: number, step: number) => {
        for (let d = start; d <= end; d += step) {
          let score = 0
          for (let i = 0; i < correlationLength; i += 2) {
            const a = (writeIndex - reference - i) & mask
            const b = (writeIndex - nominal - d - i) & mask
            score += bufL[a] * bufL[b] + bufR[a] * bufR[b]
          }
          if (score > bestScore || (score === bestScore && Math.abs(d) < Math.abs(best))) {
            bestScore = score
            best = d
          }
        }
      }
      search(min, max, searchStep)
      search(Math.max(min, best - searchStep), Math.min(max, best + searchStep), 1)
      return nominal + best
    }

    function read(buffer: Float32Array, delay: number): number {
      const position = writeIndex - delay
      const floor = Math.floor(position)
      const i = floor & mask
      return buffer[i] + (position - floor) * (buffer[(i + 1) & mask] - buffer[i])
    }

    return (inL: Float32Array, inR: Float32Array, outL: Float32Array, outR: Float32Array, ratio: number) => {
      const skip = Math.abs(ratio - 1) < 0.0005
      const increment = 1 - ratio
      if (skip) initialized = false
      else if (!initialized) {
        initialized = true
        phase1 = 0
        phase2 = 0.5
        delay1 = delay2 = baseDelay(ratio)
        increment1 = increment2 = increment
      }
      for (let i = 0; i < outL.length; i++) {
        bufL[writeIndex] = inL[i]
        bufR[writeIndex] = inR[i]
        writeIndex = (writeIndex + 1) & mask
        if (skip) {
          outL[i] = inL[i]
          outR[i] = inR[i]
          continue
        }
        phase1 += 1 / grainSize
        phase2 += 1 / grainSize
        if (phase1 >= 1) {
          phase1--
          delay1 = pickDelay(Math.round(delay2), ratio)
          increment1 = increment
        }
        if (phase2 >= 1) {
          phase2--
          delay2 = pickDelay(Math.round(delay1), ratio)
          increment2 = increment
        }
        const weight = 0.5 * (1 - Math.cos(2 * Math.PI * phase1))
        outL[i] = weight * read(bufL, delay1) + (1 - weight) * read(bufL, delay2)
        outR[i] = weight * read(bufR, delay1) + (1 - weight) * read(bufR, delay2)
        delay1 += increment1
        delay2 += increment2
      }
    }
  }

  apply(fx, liveBypass)
  void initStretch()
  return {
    apply,
    mode,
    source,
    outputNode: limiter,
    resetHistory() {
      if (disposed) return
      if (fallback) {
        setPitchDry()
        resetFallback?.()
        readyAt = ctx.currentTime + (fallback.bufferSize + 2048) / ctx.sampleRate
      } else if (stretch) {
        resetPending = true
      }
      updatePitch()
    },
    setConnected(value: boolean) {
      if (connected === value || disposed) return
      connected = value
      if (value) limiter.connect(ctx.destination)
      else {
        try { limiter.disconnect(ctx.destination) } catch { /* already disconnected */ }
      }
    },
    destroy() {
      if (disposed) return
      disposed = true
      dropStretch()
      if (fallback) {
        fallback.onaudioprocess = null
        merger.disconnect(fallback)
        fallback.disconnect()
      }
      for (const node of [source, splitter, merger, midLp, ...gains, ...eqFilters, panner, limiter]) node.disconnect()
    },
  }
}

export function installBrowserDsp(
  bridge: BrowserBridge,
  initialFx: FxParams,
  loadFactory: (context: AudioContext) => Promise<StretchFactory>,
): void {
  let fx = initialFx
  let liveBypass = false
  let loop: AbLoop = { a: null, b: null }
  let loopRevision = -1
  let output: BrowserOutputDevice = { deviceId: '', revision: -1 }
  let ctx: AudioContext | undefined
  let stretchFactory: Promise<StretchFactory> | undefined
  let primary: HTMLMediaElement | undefined
  let loopFrame = 0
  let scanTimer = 0
  const routeOutputs = createBrowserOutputRouter(bridge.postAction)
  let overlayTarget: Element | null = null
  let overlayHost: HTMLElement | undefined
  let overlay: HTMLElement | undefined
  let playButton: HTMLButtonElement | undefined
  let keyLabel: HTMLElement | undefined
  let vocalButton: HTMLButtonElement | undefined
  let formantButton: HTMLButtonElement | undefined
  let speedSlider: HTMLInputElement | undefined
  let vocalSlider: HTMLInputElement | undefined
  let loopAButton: HTMLButtonElement | undefined
  let loopBButton: HTMLButtonElement | undefined
  let clearLoopButton: HTMLButtonElement | undefined
  let dimTimer = 0
  type MediaState = {
    graph?: ReturnType<typeof createMediaDsp>
    blocked?: boolean
    unsupported?: boolean
    detachTimer?: number
    source?: string | MediaProvider
    nativeAudio?: HTMLAudioElement
    nativeClock?: GainNode
  }
  const elements = new Map<HTMLMediaElement, MediaState>()
  const sources = new WeakMap<HTMLMediaElement, MediaElementAudioSourceNode>()
  let recordTapActive = false
  let recordTapNode: ScriptProcessorNode | undefined
  let recordTapSink: GainNode | undefined
  const recordTappedOutputs = new WeakSet<AudioNode>()
  let recordRectTimer = 0
  let lastRecordRectKey = ''

  function ensureRecordTapGraph(): void {
    if (!recordTapActive || !ctx || !bridge.postAudioTap) return
    if (!recordTapNode) {
      recordTapNode = ctx.createScriptProcessor(2048, 2, 2)
      recordTapSink = ctx.createGain()
      recordTapSink.gain.value = 0
      recordTapNode.onaudioprocess = (event) => {
        if (!recordTapActive || !bridge.postAudioTap || !ctx) return
        if (![...elements].some(([el, state]) => state.graph && playing(el))) return
        const left = new Float32Array(event.inputBuffer.getChannelData(0))
        const right = event.inputBuffer.numberOfChannels > 1
          ? new Float32Array(event.inputBuffer.getChannelData(1))
          : new Float32Array(left)
        bridge.postAudioTap(ctx.sampleRate, left, right)
      }
      recordTapNode.connect(recordTapSink)
      recordTapSink.connect(ctx.destination)
    }
    for (const state of elements.values()) {
      const node = state.graph?.outputNode
      if (node && !recordTappedOutputs.has(node)) {
        try {
          node.connect(recordTapNode)
          recordTappedOutputs.add(node)
        } catch { /* ignore cross-context or disposed node */ }
      }
    }
  }

  function pushRecordVideoRect(force = false): void {
    if (!bridge.postVideoRect) return
    const el = pickPrimary()
    const vw = window.innerWidth
    const vh = window.innerHeight
    let rect: RecorderVideoRect | null = null
    if (el instanceof HTMLVideoElement && el.videoWidth > 0 && el.videoHeight > 0 && vw > 0 && vh > 0) {
      const box = el.getBoundingClientRect()
      if (box.width > 16 && box.height > 16) {
        const x = Math.max(0, Math.min(1, box.left / vw))
        const y = Math.max(0, Math.min(1, box.top / vh))
        const right = Math.max(0, Math.min(1, box.right / vw))
        const bottom = Math.max(0, Math.min(1, box.bottom / vh))
        const width = Math.max(0, right - x)
        const height = Math.max(0, bottom - y)
        if (width > 0.02 && height > 0.02) {
          rect = { x, y, width, height }
        }
      }
    }
    const key = rect ? `${rect.x.toFixed(3)},${rect.y.toFixed(3)},${rect.width.toFixed(3)},${rect.height.toFixed(3)}` : 'null'
    if (force || key !== lastRecordRectKey) {
      lastRecordRectKey = key
      bridge.postVideoRect(rect)
    }
  }

  function setRecordTap(active: boolean): void {
    recordTapActive = active
    if (active) {
      ensureRecordTapGraph()
      pushRecordVideoRect(true)
      if (!recordRectTimer) {
        recordRectTimer = window.setInterval(() => {
          ensureRecordTapGraph()
          pushRecordVideoRect(false)
        }, 200)
      }
    } else {
      clearInterval(recordRectTimer)
      recordRectTimer = 0
      lastRecordRectKey = ''
      if (recordTapNode) {
        recordTapNode.onaudioprocess = null
        try { recordTapNode.disconnect() } catch { /* ignore */ }
        recordTapNode = undefined
      }
      if (recordTapSink) {
        try { recordTapSink.disconnect() } catch { /* ignore */ }
        recordTapSink = undefined
      }
      for (const state of elements.values()) {
        const node = state.graph?.outputNode
        if (node) recordTappedOutputs.delete(node)
      }
      bridge.postVideoRect?.(null)
    }
  }

  function loadStretch(): Promise<StretchFactory> {
    if (!ctx) return Promise.reject(new Error('AudioContext unavailable'))
    stretchFactory ??= loadFactory(ctx)
    return stretchFactory
  }

  function getContext(): AudioContext | undefined {
    if (ctx) return ctx
    try {
      ctx = new AudioContext()
      ctx.addEventListener('statechange', () => { if (ctx?.state === 'running') scan() })
      return ctx
    } catch {
      return undefined
    }
  }

  function routeOutput(force = false): void {
    const targets = new Set<AudioOutput>()
    for (const [el, state] of elements) {
      if (!el.isConnected || !hasSource(el) || (el !== primary && !playing(el))) continue
      targets.add(state.nativeAudio ?? (state.graph && ctx ? ctx : el))
    }
    routeOutputs(targets, output, force)
  }

  function resume(): void {
    if (ctx && ctx.state !== 'running' && ctx.state !== 'closed') void ctx.resume().catch(() => {})
  }

  function canTapElement(el: HTMLMediaElement): boolean {
    const src = el.currentSrc || el.getAttribute('src')
    const url = src && URL.canParse(src, location.href) ? new URL(src, location.href) : null
    return !url || ['blob:', 'data:'].includes(url.protocol) || url.origin === location.origin || el.crossOrigin !== null
  }

  function releaseNativeAudio(el: HTMLMediaElement, state: MediaState): void {
    if (state.nativeClock) {
      sources.get(el)?.disconnect(state.nativeClock)
      state.nativeClock.disconnect()
      state.nativeClock = undefined
    }
    const audio = state.nativeAudio
    if (!audio) return
    state.nativeAudio = undefined
    audio.pause()
    audio.removeAttribute('src')
    audio.load()
  }

  function syncNativeAudio(el: HTMLMediaElement, state: MediaState): void {
    const source = sources.get(el)
    if (!source || !el.currentSrc || el.readyState < HTMLMediaElement.HAVE_METADATA) return
    // A tapped element stays bound to its Web Audio source and becomes silent on a CORS-blocked load.
    // Play that resource through an untapped element, keeping the page's video and controls in place.
    if (state.nativeAudio?.src !== el.currentSrc) {
      releaseNativeAudio(el, state)
      // Chromium advances the original media clock only while the Web Audio source is being pulled.
      state.nativeClock = source.context.createGain()
      state.nativeClock.gain.value = 0
      source.connect(state.nativeClock).connect(source.context.destination)
      state.nativeAudio = new Audio(el.currentSrc)
      state.nativeAudio.addEventListener('playing', (event) => {
        if (event.isTrusted) bridge.postPlaybackStarted()
      })
      state.nativeAudio.currentTime = el.currentTime
    }
    const audio = state.nativeAudio
    audio.volume = el.volume
    audio.muted = el.muted
    audio.preservesPitch = el.preservesPitch
    audio.playbackRate = el.playbackRate
    if (audio.readyState >= HTMLMediaElement.HAVE_METADATA && !audio.seeking && Math.abs(audio.currentTime - el.currentTime) > 0.15) {
      audio.currentTime = el.currentTime
    }
    if (playing(el) && !el.seeking && el.readyState >= HTMLMediaElement.HAVE_FUTURE_DATA) {
      if (audio.paused) void audio.play().catch(() => {})
    } else {
      audio.pause()
    }
  }

  function tap(el: HTMLMediaElement, recheckCors = false): void {
    const state = elements.get(el) ?? {}
    elements.set(el, state)
    clearTimeout(state.detachTimer)
    state.detachTimer = undefined
    const source = el.srcObject ?? (el.currentSrc || el.getAttribute('src') || undefined)
    const sourceChanged = state.source !== source
    if (sourceChanged) {
      if (state.source !== undefined) resetMediaHistory(el, state)
      state.source = source
    }
    if (sourceChanged || recheckCors || state.blocked === undefined) state.blocked = !!source && !canTapElement(el)
    if (state.blocked) {
      state.graph?.destroy()
      state.graph = undefined
      syncNativeAudio(el, state)
      return
    }
    releaseNativeAudio(el, state)
    if (!source) {
      state.graph?.setConnected(false)
      return
    }
    if (state.graph) {
      state.graph.setConnected(true)
      return
    }
    // Wait for resource selection before permanently routing the element through Web Audio.
    if (el.readyState < HTMLMediaElement.HAVE_METADATA || state.unsupported) return
    const context = getContext()
    if (!context) {
      state.unsupported = true
      return
    }
    // Keep native audio audible while Chromium is waiting for a user gesture.
    if (context.state !== 'running') {
      resume()
      return
    }
    try {
      state.graph = createMediaDsp(context, el, loadStretch, fx, liveBypass, report, sources.get(el))
      sources.set(el, state.graph.source)
      if (recordTapActive) ensureRecordTapGraph()
    } catch {
      state.unsupported = true
    }
  }

  function hasSource(el: HTMLMediaElement): boolean {
    return !!(el.currentSrc || el.getAttribute('src') || el.srcObject)
  }

  function playing(el: HTMLMediaElement): boolean {
    return !el.paused && !el.ended
  }

  function selectPrimary(el: HTMLMediaElement | undefined): void {
    if (primary && el && primary !== el) loop = { a: null, b: null }
    primary = el
  }

  function pickPrimary(): HTMLMediaElement | undefined {
    if (primary?.isConnected && hasSource(primary) && playing(primary)) return primary
    const available = [...elements.keys()].filter((el) => el.isConnected && hasSource(el))
    selectPrimary(available.find(playing) ?? (primary && available.includes(primary) ? primary : available[0]))
    return primary
  }

  function report(): void {
    const fullscreen = document.fullscreenElement
    syncFullscreenOverlay(fullscreen)
    const el = pickPrimary()
    const state = el && elements.get(el)
    routeOutput()
    if (playButton) {
      playButton.disabled = !el
      const label = el && playing(el) ? 'Pause' : 'Play'
      if (playButton.textContent !== label) playButton.textContent = label
    }
    if (loopAButton && loopBButton && clearLoopButton) {
      loopAButton.disabled = !el
      loopBButton.disabled = !el || loop.a === null
      clearLoopButton.disabled = loop.a === null
      loopAButton.setAttribute('aria-pressed', String(loop.a !== null))
      loopBButton.setAttribute('aria-pressed', String(loop.b !== null))
    }
    let dspMode: BrowserDspState['dspMode'] = 'idle'
    if (el) {
      if (state?.blocked) dspMode = 'cors_unsupported'
      else if (fx.masterBypass || liveBypass) dspMode = 'bypass'
      else if (state?.unsupported) dspMode = 'unsupported'
      else dspMode = state?.graph?.mode() ?? 'loading'
    }
    bridge.postState({
      url: location.href, hasMedia: !!el, playing: !!el && playing(el),
      currentTime: el && Number.isFinite(el.currentTime) ? el.currentTime : 0,
      duration: el && Number.isFinite(el.duration) ? el.duration : 0,
      dspMode, isFullscreen: !!fullscreen, loop, loopRevision: Math.max(0, loopRevision),
    })
  }

  function enforceLoop(el = pickPrimary()): void {
    if (el && loop.a !== null && loop.b !== null && (el.ended || (!el.seeking && playing(el) && el.currentTime >= loop.b))) {
      const ended = el.ended
      el.currentTime = loop.a
      if (ended) void el.play().catch(() => {})
    }
  }

  function watchLoop(): void {
    const el = pickPrimary()
    const active = el && playing(el) && loop.a !== null && loop.b !== null && loop.b > loop.a + 0.25
    if (active && !loopFrame) {
      loopFrame = requestAnimationFrame(() => {
        loopFrame = 0
        enforceLoop()
        watchLoop()
      })
    } else if (!active && loopFrame) {
      cancelAnimationFrame(loopFrame)
      loopFrame = 0
    }
  }

  function applyTempo(el: HTMLMediaElement): void {
    el.preservesPitch = true
    const tempo = fx.masterBypass || liveBypass ? 1 : Math.min(1.5, Math.max(0.5, fx.tempo))
    if (el.playbackRate !== tempo) el.playbackRate = tempo
  }

  function scan(): void {
    for (const [el, state] of elements) {
      if (!el.isConnected && state.detachTimer === undefined) {
        state.graph?.setConnected(false)
        releaseNativeAudio(el, state)
        state.detachTimer = window.setTimeout(() => {
          state.detachTimer = undefined
          if (el.isConnected) tap(el)
          else {
            state.graph?.destroy()
            elements.delete(el)
          }
          report()
        }, 2000)
      }
    }
    document.querySelectorAll<HTMLMediaElement>('video, audio').forEach((el) => {
      tap(el)
      if (hasSource(el)) applyTempo(el)
    })
    watchLoop()
    report()
  }

  function resetMediaHistory(el: HTMLMediaElement, state: MediaState): void {
    state.graph?.resetHistory()
    if (el === primary) loop = { a: null, b: null }
  }

  function onMediaEvent(event: Event): void {
    const el = event.target
    if (!event.isTrusted || !(el instanceof HTMLMediaElement)) return
    const frequent = event.type === 'timeupdate'
    if (event.type === 'play' || event.type === 'playing') {
      selectPrimary(el)
      resume()
    }
    if (!frequent) {
      const state = elements.get(el)
      if (event.type === 'emptied') {
        if (state) {
          resetMediaHistory(el, state)
          state.source = undefined
          state.graph?.setConnected(false)
          releaseNativeAudio(el, state)
        }
      } else tap(el, event.type === 'loadstart' || event.type === 'loadedmetadata')
      if (event.type === 'ended' && (el === primary || el === pickPrimary())) enforceLoop(el)
      if (hasSource(el)) applyTempo(el)
      watchLoop()
    } else {
      enforceLoop()
      const state = elements.get(el)
      if (state?.nativeAudio) syncNativeAudio(el, state)
    }
    report()
  }

  function updateOverlay(): void {
    if (!keyLabel || !vocalButton || !formantButton || !speedSlider || !vocalSlider) return
    const pitch = fx.pitchSemitones
    keyLabel.textContent = `KEY ${pitch > 0 ? '+' : ''}${pitch}`
    vocalButton.setAttribute('aria-pressed', String(fx.vocalRemoval > 0))
    vocalButton.style.color = fx.vocalRemoval > 0 ? '#ff3d8b' : '#fff'
    formantButton.setAttribute('aria-pressed', String(fx.formantPreserve))
    formantButton.style.color = fx.formantPreserve ? '#ff3d8b' : '#fff'
    if (!speedSlider.matches(':active')) speedSlider.value = String(fx.tempo)
    if (!vocalSlider.matches(':active')) vocalSlider.value = String(fx.vocalRemoval)
  }

  function wakeOverlay(): void {
    if (!overlay) return
    overlay.style.opacity = '1'
    clearTimeout(dimTimer)
    dimTimer = window.setTimeout(() => {
      if (overlay && !overlay.matches(':hover, :focus-within')) overlay.style.opacity = '0.28'
    }, 3000)
  }

  function syncFullscreenOverlay(fullscreen: Element | null): void {
    if (fullscreen === overlayTarget && (!fullscreen || overlayHost?.isConnected)) return
    overlayTarget = fullscreen
    overlayHost?.remove()
    overlayHost = playButton = undefined
    overlay = keyLabel = vocalButton = undefined
    formantButton = speedSlider = vocalSlider = undefined
    loopAButton = loopBButton = clearLoopButton = undefined
    clearTimeout(dimTimer)
    if (fullscreen) {
      const host = document.createElement('div')
      const shadow = host.attachShadow({ mode: 'closed', delegatesFocus: true })
      const style = document.createElement('style')
      style.textContent = `
        :host {
          all: initial !important;
          direction: ltr !important;
          unicode-bidi: isolate !important;
          display: block !important;
          position: fixed !important;
          inset: auto 16px 16px auto !important;
          margin: 0 !important;
          max-width: calc(100% - 32px) !important;
          overflow: visible !important;
        }
        button {
          min-width: 32px;
          min-height: 32px;
          padding: 0 8px;
          font: inherit;
          color: inherit;
          border: 0;
          border-radius: 999px;
          background: #272130;
          cursor: pointer;
        }
        button:disabled { opacity: .5; cursor: default; }
      `
      shadow.append(style)
      const pill = document.createElement('div')
      pill.setAttribute('role', 'group')
      pill.setAttribute('aria-label', 'Karaoke controls')
      Object.assign(pill.style, {
        boxSizing: 'border-box', padding: '4px 6px',
        border: '1px solid #ff3d8b', borderRadius: '18px', background: '#14111d',
        color: '#fff', font: '600 13px/1.2 system-ui, sans-serif', pointerEvents: 'auto',
        transition: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'none' : 'opacity 180ms ease',
      })
      const button = (text: string, label: string | null, onClick: () => void) => {
        const control = document.createElement('button')
        control.type = 'button'
        control.textContent = text
        if (label) control.setAttribute('aria-label', label)
        control.addEventListener('click', (event) => {
          event.stopPropagation()
          if (event.isTrusted === true) onClick()
        })
        return control
      }
      overlay = pill
      keyLabel = document.createElement('span')
      keyLabel.style.padding = '0 4px'
      const send = (action: BrowserDspAction) => () => bridge.postAction(action)
      playButton = button('Play', null, togglePlayback)
      vocalButton = button('Vocal', 'Vocal remover', send({ type: 'toggleVocal' }))
      loopAButton = button('A', 'Set loop start A', send({ type: 'loopAction', action: 'setLoopA' }))
      loopBButton = button('B', 'Set loop end B', send({ type: 'loopAction', action: 'setLoopB' }))
      clearLoopButton = button('Clear', 'Clear A–B loop', send({ type: 'loopAction', action: 'clearLoop' }))

      const drawer = document.createElement('div')
      drawer.id = 'singcomfy-fullscreen-fx'
      drawer.hidden = true
      const fxButton = button('FX', 'FX controls', () => {
        drawer.hidden = !drawer.hidden
        fxButton.setAttribute('aria-expanded', String(!drawer.hidden))
      })
      fxButton.setAttribute('aria-expanded', 'false')
      fxButton.setAttribute('aria-controls', drawer.id)

      const row = document.createElement('div')
      Object.assign(row.style, { display: 'flex', flexWrap: 'wrap', alignItems: 'center', gap: '4px' })
      row.append(playButton, button('−', 'Lower key', send({ type: 'fxStepPitch', delta: -1 })), keyLabel,
        button('+', 'Raise key', send({ type: 'fxStepPitch', delta: 1 })), vocalButton,
        loopAButton, loopBButton, clearLoopButton, fxButton,
        button('Exit', 'Exit fullscreen', send({ type: 'exitFullscreen' })))

      const controls = document.createElement('div')
      Object.assign(controls.style, { display: 'flex', flexWrap: 'wrap', alignItems: 'center', gap: '8px', padding: '6px 2px' })
      const slider = (name: string, min: string, max: string, update: (value: number) => BrowserFxUpdate) => {
        const label = document.createElement('label')
        const input = document.createElement('input')
        label.textContent = name
        Object.assign(label.style, { display: 'inline-flex', alignItems: 'center', gap: '4px' })
        input.type = 'range'
        input.min = min
        input.max = max
        input.step = '0.01'
        input.style.width = '82px'
        input.style.accentColor = '#ff3d8b'
        input.addEventListener('change', (event) => {
          event.stopPropagation()
          if (event.isTrusted === true) bridge.postAction({ type: 'fxUpdate', update: update(input.valueAsNumber) })
        })
        label.append(input)
        controls.append(label)
        return input
      }
      speedSlider = slider('Speed', '0.5', '1.5', (tempo) => ({ tempo }))
      vocalSlider = slider('Vocal', '0', '1', (vocalRemoval) => ({ vocalRemoval }))
      formantButton = button('Formant', 'Preserve formants', () => {
        bridge.postAction({ type: 'fxUpdate', update: { formantPreserve: !fx.formantPreserve } })
      })
      controls.append(formantButton, button('Reset all', 'Reset all effects', send({ type: 'resetAll' })))
      drawer.append(controls)
      pill.append(row, drawer)
      pill.addEventListener('focusin', wakeOverlay)
      pill.addEventListener('focusout', wakeOverlay)
      pill.addEventListener('pointerleave', wakeOverlay)
      // Replaced elements have no rendered child boxes, so use a document-level top-layer popover for those.
      const container = fullscreen instanceof HTMLMediaElement || fullscreen instanceof HTMLIFrameElement ? document.documentElement : fullscreen
      shadow.append(pill)
      overlayHost = host
      host.popover = 'manual'
      container.append(host)
      if (!style.sheet) {
        // Constructed stylesheets also work when the site's CSP forbids inline styles.
        const sheet = new CSSStyleSheet()
        sheet.replaceSync(style.textContent)
        shadow.adoptedStyleSheets = [sheet]
      }
      host.showPopover()
      updateOverlay()
      wakeOverlay()
    }
  }

  function togglePlayback(): void {
    const el = pickPrimary()
    if (el?.paused) {
      resume()
      void el.play().catch(() => {})
    } else el?.pause()
  }

  for (const event of ['play', 'playing', 'pause', 'ended', 'emptied', 'loadstart', 'loadedmetadata', 'durationchange',
    'waiting', 'seeking', 'seeked', 'ratechange', 'volumechange', 'timeupdate']) {
    document.addEventListener(event, onMediaEvent, true)
  }
  for (const event of ['pointerdown', 'keydown']) document.addEventListener(event, resume, true)
  document.addEventListener('fullscreenchange', report, true)
  document.addEventListener('mousemove', () => {
    if (document.fullscreenElement !== overlayTarget) report()
    wakeOverlay()
  }, true)
  window.addEventListener('yt-navigate-finish', scan)
  window.addEventListener('popstate', scan)
  navigator.mediaDevices?.addEventListener('devicechange', () => routeOutput(true))
  new MutationObserver(() => {
    if (scanTimer) return
    scanTimer = window.setTimeout(() => {
      scanTimer = 0
      scan()
    }, 150)
  }).observe(document, { childList: true, subtree: true, attributes: true, attributeFilter: ['src', 'crossorigin'] })

  bridge.onCommand((command) => {
    const el = pickPrimary()
    switch (command.type) {
      case 'fx':
        fx = command.fx
        liveBypass = command.liveBypass
        for (const [media, state] of elements) {
          if (state.graph) state.graph.apply(fx, liveBypass)
          else if (hasSource(media)) applyTempo(media)
        }
        updateOverlay()
        break
      case 'loop':
        if (command.revision <= loopRevision) return
        loopRevision = command.revision
        loop = command.loop
        watchLoop()
        break
      case 'setLoopA':
      case 'setLoopB': {
        if (command.revision <= loopRevision) return
        loopRevision = command.revision
        const sec = command.sec ?? el?.currentTime
        if (sec !== undefined && Number.isFinite(sec) && sec >= 0) {
          if (command.type === 'setLoopA') {
            loop = { a: sec, b: loop.b !== null && loop.b > sec + 0.25 ? loop.b : null }
          } else if (loop.a !== null && sec > loop.a + 0.25) {
            const a = loop.a
            loop = { a, b: sec }
            if (el) el.currentTime = a
          }
        }
        watchLoop()
        break
      }
      case 'output':
        if (output.revision === command.revision) return
        output = command
        routeOutput(true)
        return
      case 'exitFullscreen':
        if (document.fullscreenElement) void document.exitFullscreen().then(report, () => {})
        return
      case 'seek':
        if (el) el.currentTime = Number.isFinite(el.duration) ? Math.min(command.sec, el.duration) : command.sec
        break
      case 'togglePlay':
        togglePlayback()
        break
      case 'pauseAll':
        document.querySelectorAll<HTMLMediaElement>('video, audio').forEach((media) => media.pause())
        for (const state of elements.values()) state.nativeAudio?.pause()
        break
      case 'recordTap':
        setRecordTap(command.active)
        return
    }
    report()
  })
  scan()
}
