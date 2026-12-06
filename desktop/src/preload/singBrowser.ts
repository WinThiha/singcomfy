import { ipcRenderer } from 'electron'
// The query keeps this dependency bundled in the sandboxed preload.
// @ts-expect-error Signalsmith 1.3.2 has no TypeScript declarations.
import stretchFactory from 'signalsmith-stretch?inline'
import {
  BROWSER_ACTION_CHANNEL, BROWSER_COMMAND_CHANNEL, BROWSER_EDITABLE_FOCUS_CHANNEL, BROWSER_PLAYBACK_CHANNEL,
  BROWSER_READY_CHANNEL, BROWSER_RECORD_AUDIO_CHANNEL, BROWSER_RECORD_RECT_CHANNEL, BROWSER_SHORTCUT_CHANNEL,
  BROWSER_STATE_CHANNEL, createBrowserOutputRouter, installBrowserDsp, isBrowserShortcutCode, STRETCH_MODULE_URL,
} from '../dsp/webDspBridge'
import type { BrowserDspCommand, BrowserDspState, BrowserOutputDevice, StretchFactory } from '../dsp/webDspBridge'
import { DEFAULT_FX } from '../shared/constants'

const isMainFrame = window === window.top
let commandListener: ((command: BrowserDspCommand) => void) | undefined
ipcRenderer.on(BROWSER_COMMAND_CHANNEL, (_event, command: BrowserDspCommand) => commandListener?.(command))

let lastState: BrowserDspState | undefined
let pendingState: BrowserDspState | undefined
let lastSentAt = -Infinity
let timer: ReturnType<typeof setTimeout> | undefined

function flushState(): void {
  clearTimeout(timer)
  timer = undefined
  const state = pendingState
  pendingState = undefined
  if (!state || state.url !== location.href) return
  lastState = state
  lastSentAt = performance.now()
  ipcRenderer.send(BROWSER_STATE_CHANNEL, state)
}

function postPlaybackStarted(): void {
  ipcRenderer.send(BROWSER_PLAYBACK_CHANNEL)
}

if (isMainFrame && location.protocol === 'https:') {
  installBrowserDsp({
    postState(state) {
      pendingState = state
      const remaining = 250 - (performance.now() - lastSentAt)
      if (lastState?.url !== state.url || lastState.playing !== state.playing ||
          lastState.isFullscreen !== state.isFullscreen || remaining <= 0) {
        flushState()
      } else {
        timer ??= setTimeout(flushState, Math.ceil(remaining))
      }
    },
    postAction(action) {
      if (action.type === 'sinkResult' || (document.fullscreenElement && document.hasFocus())) {
        ipcRenderer.send(BROWSER_ACTION_CHANNEL, action)
      }
    },
    postPlaybackStarted,
    postAudioTap(sampleRate, left, right) {
      ipcRenderer.send(BROWSER_RECORD_AUDIO_CHANNEL, { sampleRate, left, right })
    },
    postVideoRect(rect) {
      ipcRenderer.send(BROWSER_RECORD_RECT_CHANNEL, rect)
    },
    onCommand(callback) {
      commandListener = callback
    },
  }, DEFAULT_FX, async (context) => {
    await context.audioWorklet.addModule(STRETCH_MODULE_URL)
    return stretchFactory as StretchFactory
  })
} else if (!isMainFrame) {
  let output: BrowserOutputDevice = { deviceId: '', revision: -1 }
  let recordTapActive = false
  let tapCtx: AudioContext | null = null
  let tapNode: ScriptProcessorNode | null = null
  const captures = new Map<HTMLMediaElement, {
    stream: MediaStream
    track?: MediaStreamTrack
    source?: MediaStreamAudioSourceNode
  }>()
  const activeMedia = new Set<HTMLMediaElement>()
  const observedRoots = new WeakSet<Node>()
  const routeOutput = createBrowserOutputRouter((action) => ipcRenderer.send(BROWSER_ACTION_CHANNEL, action))

  function ensureSubframeRecordTap(): void {
    if (!recordTapActive) return
    for (const [media, capture] of captures) {
      if (media.isConnected && activeMedia.has(media)) continue
      captures.delete(media)
      capture.source?.disconnect()
      capture.stream.removeEventListener('addtrack', ensureSubframeRecordTap)
      for (const track of capture.stream.getTracks()) track.stop()
    }
    for (const media of activeMedia) {
      if (!media.isConnected || media.paused || media.ended) continue
      let capture = captures.get(media)
      if (!capture) {
        const element = media as HTMLMediaElement & { captureStream?(): MediaStream }
        if (!element.captureStream || media.mediaKeys) continue
        let stream: MediaStream
        try {
          // A capture stream leaves native playback and the element's output device intact.
          stream = element.captureStream()
        } catch {
          continue
        }
        capture = { stream }
        captures.set(media, capture)
        stream.addEventListener('addtrack', ensureSubframeRecordTap)
      }
      for (const track of capture.stream.getVideoTracks()) track.stop()
      const track = capture.stream.getAudioTracks().find((audio) => audio.readyState === 'live')
      if (capture.track === track) continue
      capture.source?.disconnect()
      capture.source = undefined
      capture.track = track
      if (!track) continue

      if (!tapCtx) {
        const context = new AudioContext()
        tapCtx = context
        tapNode = context.createScriptProcessor(2048, 2, 2)
        const silentOutput = context.createGain()
        silentOutput.gain.value = 0
        tapNode.onaudioprocess = (event) => {
          if (!recordTapActive || ![...captures.values()].some(({ track }) => track?.readyState === 'live' && !track.muted)) return
          const left = new Float32Array(event.inputBuffer.getChannelData(0))
          const right = new Float32Array(event.inputBuffer.getChannelData(1))
          ipcRenderer.send(BROWSER_RECORD_AUDIO_CHANNEL, { sampleRate: context.sampleRate, left, right })
        }
        tapNode.connect(silentOutput).connect(context.destination)
      }
      capture.source = tapCtx.createMediaStreamSource(new MediaStream([track]))
      capture.source.connect(tapNode!)
    }
    if (tapCtx?.state === 'suspended') void tapCtx.resume().catch(() => {})
  }

  function disableSubframeRecordTap(): void {
    for (const { stream, source } of captures.values()) {
      source?.disconnect()
      stream.removeEventListener('addtrack', ensureSubframeRecordTap)
      for (const track of stream.getTracks()) track.stop()
    }
    captures.clear()
    if (tapNode) {
      tapNode.onaudioprocess = null
      tapNode.disconnect()
      tapNode = null
    }
    if (tapCtx) void tapCtx.close().catch(() => {})
    tapCtx = null
  }

  function onMediaEvent(event: Event): void {
    const media = event.composedPath()[0] ?? event.target
    if (!event.isTrusted || !(media instanceof HTMLMediaElement)) return
    if (!media.paused && !media.ended && event.type !== 'emptied') activeMedia.add(media)
    else activeMedia.delete(media)
    if (event.type === 'playing') postPlaybackStarted()
    syncOutput()
    if (recordTapActive) ensureSubframeRecordTap()
  }

  let discoveredPlaying = false

  function observeRoot(root: Document | ShadowRoot): void {
    if (!observedRoots.has(root)) {
      observedRoots.add(root)
      for (const type of ['play', 'playing', 'pause', 'ended', 'emptied']) {
        root.addEventListener(type, onMediaEvent, true)
      }
      if (root instanceof ShadowRoot) {
        observer.observe(root, { childList: true, subtree: true })
      }
    }
    root.querySelectorAll<HTMLMediaElement>('video, audio').forEach((media) => {
      if (!media.paused && !media.ended && !activeMedia.has(media)) {
        activeMedia.add(media)
        discoveredPlaying = true
      }
    })
    root.querySelectorAll('*').forEach((el) => {
      if (el.shadowRoot) observeRoot(el.shadowRoot)
    })
  }

  function scanSubframeMedia(): void {
    discoveredPlaying = false
    observeRoot(document)
    if (discoveredPlaying) {
      postPlaybackStarted()
      syncOutput()
    }
  }

  function collectMedia(root: ParentNode, target: Set<HTMLMediaElement>): void {
    root.querySelectorAll<HTMLMediaElement>('video, audio').forEach((media) => target.add(media))
    root.querySelectorAll('*').forEach((el) => {
      if (el.shadowRoot) {
        observeRoot(el.shadowRoot)
        collectMedia(el.shadowRoot, target)
      }
    })
  }

  function syncOutput(force = false): void {
    routeOutput(new Set(activeMedia), output, force)
  }

  const observer = new MutationObserver(() => scanSubframeMedia())
  const startObserving = (): void => {
    scanSubframeMedia()
    if (document.documentElement) observer.observe(document.documentElement, { childList: true, subtree: true })
  }
  if (document.documentElement) startObserving()
  else document.addEventListener('DOMContentLoaded', startObserving, { once: true })
  const shadowScanTimer = setInterval(() => {
    scanSubframeMedia()
    if (recordTapActive) ensureSubframeRecordTap()
  }, 300)
  window.addEventListener('pagehide', () => {
    clearInterval(shadowScanTimer)
    recordTapActive = false
    disableSubframeRecordTap()
  })

  navigator.mediaDevices?.addEventListener('devicechange', () => syncOutput(true))
  commandListener = (command) => {
    if (command.type === 'output') {
      output = command
      scanSubframeMedia()
      syncOutput(true)
    } else if (command.type === 'pauseAll') {
      collectMedia(document, activeMedia)
      for (const media of activeMedia) media.pause()
      activeMedia.clear()
      syncOutput()
    } else if (command.type === 'recordTap') {
      recordTapActive = command.active
      if (recordTapActive) {
        scanSubframeMedia()
        ensureSubframeRecordTap()
      } else {
        disableSubframeRecordTap()
      }
    }
  }
}

let editable = false
function isEditable(target: EventTarget | null): boolean {
  return target instanceof HTMLElement && (target.isContentEditable || target.matches('input, textarea, select'))
}

function reportEditable(target: EventTarget | null): void {
  const focused = isEditable(target)
  if (editable === focused) return
  editable = focused
  ipcRenderer.send(BROWSER_EDITABLE_FOCUS_CHANNEL, focused)
}

function reportActiveElement(): void {
  let target = document.hasFocus() ? document.activeElement : null
  while (target?.shadowRoot?.activeElement) target = target.shadowRoot.activeElement
  reportEditable(target)
}

document.addEventListener('focusin', (event) => {
  if (event.isTrusted) reportEditable(event.composedPath()[0] ?? null)
}, true)
document.addEventListener('focusout', (event) => {
  if (event.isTrusted) queueMicrotask(reportActiveElement)
}, true)
window.addEventListener('focus', (event) => { if (event.isTrusted) reportActiveElement() })
window.addEventListener('blur', (event) => { if (event.isTrusted) reportEditable(null) })
window.addEventListener('pagehide', (event) => { if (event.isTrusted) reportEditable(null) })

if (!isMainFrame) {
  // Input delivered directly to an out-of-process iframe can bypass WebContents' before-input-event.
  window.addEventListener('keydown', (event) => {
    if (!event.isTrusted || !document.hasFocus() || event.isComposing || event.ctrlKey || event.metaKey || event.altKey ||
        !isBrowserShortcutCode(event.code) || isEditable(event.composedPath()[0] ?? null)) return
    event.preventDefault()
    event.stopImmediatePropagation()
    ipcRenderer.send(BROWSER_SHORTCUT_CHANNEL, event.code, event.shiftKey, event.repeat)
  }, true)
}

document.addEventListener('playing', (event) => {
  const media = event.composedPath()[0] ?? event.target
  if (event.isTrusted && media instanceof HTMLMediaElement) postPlaybackStarted()
}, true)

function notifyReady(): void {
  ipcRenderer.send(BROWSER_READY_CHANNEL)
  reportActiveElement()
}

document.addEventListener('DOMContentLoaded', notifyReady, { once: true })
window.addEventListener('pageshow', (event) => { if (event.isTrusted && event.persisted) notifyReady() })
