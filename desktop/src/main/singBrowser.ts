import { CAPTURE_MODULE_URL } from '../dsp/backingTap'
import captureModule from '../dsp/capture.js?raw'
import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { ipcMain, session, webFrameMain, WebContentsView } from 'electron'
import type { BrowserWindow, IpcMainEvent, Rectangle, Session, WebContents, WebFrameMain } from 'electron'
import {
  BROWSER_ACTION_CHANNEL, BROWSER_COMMAND_CHANNEL, BROWSER_EDITABLE_FOCUS_CHANNEL, BROWSER_PLAYBACK_CHANNEL,
  BROWSER_READY_CHANNEL, BROWSER_RECORD_AUDIO_CHANNEL, BROWSER_RECORD_RECT_CHANNEL, BROWSER_SHORTCUT_CHANNEL,
  BROWSER_STATE_CHANNEL, isBrowserDspState, isBrowserShortcutCode, parseBrowserDspAction, STRETCH_MODULE_URL,
} from '../dsp/webDspBridge'
import type { BrowserDspCommand, BrowserDspState, BrowserFxUpdate, BrowserLoopAction, BrowserOutputDevice, BrowserShortcutCode } from '../dsp/webDspBridge'
import { isDashManifestUrl } from '../shared/constants'
import { cleanTitle, extractVideoKey, isDirectMediaUrl, isHttpsUrl, normalizeInputToUrl } from '../shared/songKey'
import type { AbLoop, FxParams, RecorderAudioChunk, RecorderVideoRect, SingBrowserTelemetry, SongFxMemory } from '../shared/types'

export interface SingBrowserCallbacks {
  getFx: () => FxParams
  isLiveRunning: () => boolean
  getOutputDeviceId: () => string
  getOutputDeviceLabel?: () => string
  onTelemetryChanged: (telemetry: SingBrowserTelemetry, loop: AbLoop) => void
  onNavigationStarted: () => void
  onNavigation: (videoKey: string | null) => SongFxMemory | null
  onPlaybackStarted: (videoKey: string | null) => SongFxMemory | null
  onNonHttpsBlocked: (url: string) => void
  onDirectMediaUrl: (url: string) => void
  onDashBlocked: (url: string, isMainFrame: boolean) => void
  onSinkResult?: (ok: boolean, detail?: string) => void
  onFxStepPitch: (delta: number) => void
  onFxUpdate: (update: BrowserFxUpdate | { pitchSemitones: 0 } | 'toggleVocal') => void
  onResetAll: () => void
  onLoopAction: (action: BrowserLoopAction) => void
  onRecordAudio?: (chunk: RecorderAudioChunk) => void
  onRecordVideoRect?: (rect: RecorderVideoRect | null) => void
}

type NavigationCommit = (videoKey: string | null, url: string) => SongFxMemory | null
type PlaybackSinkCheck = { frame?: WebFrameMain; timer: ReturnType<typeof setTimeout> }

const partition = 'persist:sing-browser'
const configuredSessions = new WeakMap<Session, Set<number>>()
const mediaReset = { hasMedia: false, playing: false, currentTime: 0, duration: 0, dspMode: 'idle' } as const
const playbackPermissions = new Set(['fullscreen', 'mediaKeySystem', 'speaker-selection'])
const sinkCheckDelayMs = 500
const sinkFailureDetails = {
  unavailable: 'The requested device is unavailable in this browser context.',
  rejected: 'The browser rejected the audio output selection.',
  unsupported: 'Audio output selection is unavailable in this browser.',
}

function isAuthPopup({ url, frameName, features, postBody }: Electron.HandlerDetails): boolean {
  const popup = /(?:^|,)\s*(?:popup\b|width\s*=|height\s*=)/i.test(features)
  if (url === 'about:blank') return popup
  const { hostname, pathname, searchParams } = new URL(url)
  return !!postBody || popup || /(?:^|[._-])(?:oauth|auth|signin|login)(?:[._-]|$)/i.test(frameName) ||
    /^(?:accounts|auth|login|signin)\./i.test(hostname) ||
    /\/(?:oauth2?|authorize|signin|login)(?:\/|$)/i.test(pathname) ||
    (searchParams.has('client_id') && searchParams.has('redirect_uri'))
}

function permitStretch(policy: string): string {
  // Policy lists are independently enforced by Chromium, including multiple values in one header.
  return policy.split(',').map((value) => {
    const directives = value.trim().split(';').map((rule) => rule.trim()).filter(Boolean)
    const find = (name: string) => directives.findIndex((rule) => rule.split(/\s+/)[0].toLowerCase() === name)
    const original = directives.slice()
    for (const [name, ...fallbacks] of [
      ['script-src', 'default-src'],
      ['script-src-elem'],
      ['worker-src', 'child-src', 'script-src', 'default-src'],
      ['connect-src', 'default-src'],
    ]) {
      const index = find(name)
      const inherited = index === -1 ? fallbacks.map(find).find((fallback) => original[fallback] !== undefined) : index
      if (inherited === undefined) continue
      const sources = original[inherited].split(/\s+/).slice(1).filter((source) => source !== "'none'")
      if (!sources.includes('singcomfy-dsp:')) sources.push('singcomfy-dsp:')
      if (name === 'script-src' && !sources.includes("'unsafe-eval'") && !sources.includes("'wasm-unsafe-eval'")) {
        sources.push("'wasm-unsafe-eval'")
      }
      const rule = [name, ...sources].join(' ')
      if (index === -1) directives.push(rule)
      else directives[index] = rule
    }
    return directives.join('; ')
  }).join(', ')
}

function configureSession(browserSession: Session): Set<number> {
  const existing = configuredSessions.get(browserSession)
  if (existing) return existing

  // The package exports only its root. The CommonJS and ESM entry files are siblings.
  const moduleFile = join(dirname(require.resolve('signalsmith-stretch')), 'SignalsmithStretch.mjs')
  const moduleBytes = new Uint8Array(readFileSync(moduleFile))
  const webContentsIds = new Set<number>()
  browserSession.setPermissionRequestHandler((contents, permission, done, details) => {
    done(webContentsIds.has(contents.id) && (details.isMainFrame || permission === 'speaker-selection') &&
      isHttpsUrl(details.requestingUrl) && playbackPermissions.has(permission))
  })
  browserSession.setPermissionCheckHandler((contents, permission, origin, details) =>
    !!contents && webContentsIds.has(contents.id) && (details.isMainFrame || permission === 'speaker-selection') &&
    isHttpsUrl(origin) && playbackPermissions.has(permission))
  browserSession.protocol.handle('singcomfy-dsp', (request) => {
    if ((request.url !== STRETCH_MODULE_URL && request.url !== CAPTURE_MODULE_URL) || (request.method !== 'GET' && request.method !== 'HEAD')) {
      return new Response(null, { status: 404 })
    }
    const source = request.url === CAPTURE_MODULE_URL ? captureModule : moduleBytes
    return new Response(request.method === 'HEAD' ? null : source, {
      headers: {
        'Content-Type': 'application/javascript; charset=utf-8', 'Access-Control-Allow-Origin': '*',
        'Cross-Origin-Resource-Policy': 'cross-origin', 'Cache-Control': 'no-store',
      },
    })
  })
  browserSession.webRequest.onHeadersReceived({ urls: ['https://*/*'], types: ['mainFrame'] }, (details, done) => {
    const headers = details.responseHeaders
    if (!headers || details.webContentsId === undefined || !webContentsIds.has(details.webContentsId)) {
      done({})
      return
    }
    const cspKeys = Object.keys(headers).filter((name) => name.toLowerCase() === 'content-security-policy')
    if (!cspKeys.length || details.statusCode >= 300 && details.statusCode < 400) {
      done({})
      return
    }
    const responseHeaders = { ...headers }
    for (const key of cspKeys) responseHeaders[key] = headers[key].map(permitStretch)
    done({ responseHeaders })
  })
  configuredSessions.set(browserSession, webContentsIds)
  return webContentsIds
}

export class SingBrowserController {
  private readonly view: WebContentsView
  private readonly webContentsIds: Set<number>
  private telemetry: SingBrowserTelemetry = {
    ...mediaReset, url: '', title: '', canGoBack: false, canGoForward: false, isLoading: false,
    isFullscreen: false, videoKey: null, restoredHint: null, crashed: false,
  }
  private loop: AbLoop = { a: null, b: null }
  private loopRevision = 0
  private bounds: Rectangle = { x: 0, y: 0, width: 0, height: 0 }
  private visible = false
  private disposed = false
  private targetUrl = ''
  private hintTimer?: ReturnType<typeof setTimeout>
  private loadRevision = 0
  private pendingCommit?: { url: string; callback: NavigationCommit }
  private lastStateAt = -Infinity
  private pendingState?: BrowserDspState
  private stateTimer?: ReturnType<typeof setTimeout>
  private nativeFullscreen = false
  private authPopup?: BrowserWindow
  private fx: FxParams
  private liveBypass: boolean
  private output: BrowserOutputDevice
  private sinkResults = new WeakMap<WebFrameMain, boolean>()
  private sinkWarningShown = false
  private readonly sinkChecks = new Set<PlaybackSinkCheck>()
  private playbackReports: { frame: WebFrameMain; time: number }[] = []
  private editableFrames = new WeakSet<WebFrameMain>()

  constructor(private readonly parentWindow: BrowserWindow, preloadPath: string, private readonly callbacks: SingBrowserCallbacks) {
    this.fx = callbacks.getFx()
    this.liveBypass = callbacks.isLiveRunning()
    const deviceId = callbacks.getOutputDeviceId()
    this.output = { deviceId, label: deviceId ? callbacks.getOutputDeviceLabel?.() : undefined, revision: 0 }
    const browserSession = session.fromPartition(partition)
    this.webContentsIds = configureSession(browserSession)
    this.view = new WebContentsView({ webPreferences: {
      partition, preload: preloadPath, contextIsolation: true, nodeIntegration: false, sandbox: true,
      nodeIntegrationInSubFrames: true,
    } })
    const contents = this.view.webContents
    this.webContentsIds.add(contents.id)
    this.view.setVisible(false)
    parentWindow.contentView.addChildView(this.view)
    // app.getName() can also be present as a product token before Electron's token.
    contents.setUserAgent(contents.getUserAgent().replace(/(Chrome\/\S+)\s+.*?\b(Safari\/\S+)/, '$1 $2').replace(/\sElectron\/\S+/g, ''))

    contents.on('will-frame-navigate', (event) => {
      if (this.rejectDash(event.url, event.isMainFrame)) {
        event.preventDefault()
        return
      }
      if (!event.isMainFrame) return
      if (!isHttpsUrl(event.url)) {
        event.preventDefault()
        callbacks.onNonHttpsBlocked(event.url)
      } else if (isDirectMediaUrl(event.url)) {
        event.preventDefault()
        callbacks.onDirectMediaUrl(event.url)
      } else {
        this.pendingCommit = undefined
        callbacks.onNavigationStarted()
      }
    })
    contents.on('will-redirect', (event) => {
      if (this.rejectDash(event.url, event.isMainFrame)) {
        event.preventDefault()
      } else if (event.isMainFrame && !isHttpsUrl(event.url)) {
        event.preventDefault()
        callbacks.onNonHttpsBlocked(event.url)
      } else if (event.isMainFrame && this.pendingCommit) {
        this.pendingCommit.url = event.url
      }
    })
    contents.setWindowOpenHandler((details) => {
      const { url } = details
      if (this.rejectDash(url)) return { action: 'deny' }
      if ((isHttpsUrl(url) || url === 'about:blank') && isAuthPopup(details)) {
        if (this.authPopup && !this.authPopup.isDestroyed()) return { action: 'deny' }
        return { action: 'allow', overrideBrowserWindowOptions: {
          parent: parentWindow,
          webPreferences: { partition, contextIsolation: true, sandbox: true, nodeIntegration: false, webviewTag: false },
        } }
      }
      if (isHttpsUrl(url)) this.navigate(url)
      else callbacks.onNonHttpsBlocked(url)
      return { action: 'deny' }
    })
    contents.on('did-create-window', (popup) => {
      this.authPopup = popup
      const child = popup.webContents
      child.setWindowOpenHandler(() => ({ action: 'deny' }))
      child.on('will-frame-navigate', (event) => {
        if (this.rejectDash(event.url) || (event.isMainFrame && !isHttpsUrl(event.url) && event.url !== 'about:blank')) {
          event.preventDefault()
        }
      })
      child.on('will-redirect', (event) => {
        if (this.rejectDash(event.url) || (event.isMainFrame && !isHttpsUrl(event.url))) event.preventDefault()
      })
      popup.once('closed', () => { if (this.authPopup === popup) this.authPopup = undefined })
    })

    contents.on('did-start-loading', () => this.update({ isLoading: true }))
    contents.on('did-stop-loading', () => this.update({ isLoading: false }))
    contents.on('page-title-updated', (_event, title) => this.update({ title: cleanTitle(title) }))
    contents.on('did-start-navigation', (event) => {
      if (!event.isMainFrame || this.pendingCommit?.url === event.url) return
      this.pendingCommit = undefined
      if (event.isSameDocument && isHttpsUrl(event.url) && !isDashManifestUrl(event.url)) {
        callbacks.onNavigationStarted()
      }
    })
    contents.on('did-frame-navigate', (_event, _url, _code, _status, isMainFrame, processId, routingId) => {
      if (isMainFrame) return
      const frame = webFrameMain.fromId(processId, routingId)
      if (!frame) return
      if (this.recordAudioFrame === frame) this.recordAudioFrame = undefined
      if (this.preferredRecordAudioFrame === frame) this.preferredRecordAudioFrame = undefined
      this.editableFrames.delete(frame)
      this.sinkResults.delete(frame)
      this.playbackReports = this.playbackReports.filter((report) => report.frame !== frame)
      for (const check of this.sinkChecks) {
        if (check.frame === frame) {
          clearTimeout(check.timer)
          this.sinkChecks.delete(check)
        }
      }
    })
    contents.on('did-navigate', (_event, url) => this.commitNavigation(url, false))
    contents.on('did-navigate-in-page', (_event, url, mainFrame) => {
      if (mainFrame) this.commitNavigation(url, true)
    })
    contents.on('media-started-playing', this.onNativePlayback)
    contents.on('before-input-event', this.onBeforeInput)
    contents.on('enter-html-full-screen', () => {
      this.nativeFullscreen = true
      this.update({ isFullscreen: true })
      this.layout()
    })
    contents.on('leave-html-full-screen', () => {
      this.nativeFullscreen = false
      this.update({ isFullscreen: false })
      this.layout()
    })
    contents.on('render-process-gone', () => {
      this.loadRevision++
      this.pendingCommit = undefined
      this.nativeFullscreen = false
      this.editableFrames = new WeakSet()
      this.resetOutputTracking()
      this.resetStateThrottle()
      this.update({ ...mediaReset, crashed: true, isLoading: false, isFullscreen: false })
      this.layout()
    })
    ipcMain.on(BROWSER_STATE_CHANNEL, this.onState)
    ipcMain.on(BROWSER_ACTION_CHANNEL, this.onAction)
    ipcMain.on(BROWSER_READY_CHANNEL, this.onReady)
    ipcMain.on(BROWSER_EDITABLE_FOCUS_CHANNEL, this.onEditable)
    ipcMain.on(BROWSER_PLAYBACK_CHANNEL, this.onFramePlayback)
    ipcMain.on(BROWSER_SHORTCUT_CHANNEL, this.onFrameShortcut)
    ipcMain.on(BROWSER_RECORD_AUDIO_CHANNEL, this.onRecordAudio)
    ipcMain.on(BROWSER_RECORD_RECT_CHANNEL, this.onRecordRect)
    parentWindow.on('resize', this.layout)
    parentWindow.once('closed', this.destroy)
  }

  getTelemetry(): SingBrowserTelemetry {
    return { ...this.telemetry }
  }

  getLoop(): AbLoop {
    return { ...this.loop }
  }

  setVisible(visible: boolean): void {
    this.visible = visible
    this.layout()
  }

  setBounds(bounds: Rectangle): void {
    this.bounds = { ...bounds }
    this.layout()
  }

  navigate(urlOrQuery: string, karaokeSuffix = false, onCommit?: NavigationCommit): void {
    if (this.disposed) return
    const input = urlOrQuery.trim()
    if (this.rejectDash(input, true)) return
    const url = isDirectMediaUrl(input) ? input : normalizeInputToUrl(input, karaokeSuffix)
    if (!url) {
      if (input) this.callbacks.onNonHttpsBlocked(input)
      return
    }
    if (this.rejectDash(url, true)) return
    if (isDirectMediaUrl(url)) {
      this.callbacks.onDirectMediaUrl(url)
      return
    }
    this.load(url, onCommit)
  }

  goBack(): void {
    if (this.disposed) return
    const history = this.view.webContents.navigationHistory
    if (!history.canGoBack()) return
    const entry = history.getEntryAtIndex(history.getActiveIndex() - 1)
    if (!entry || this.rejectDash(entry.url, true)) return
    this.pendingCommit = undefined
    this.callbacks.onNavigationStarted()
    history.goBack()
  }

  goForward(): void {
    if (this.disposed) return
    const history = this.view.webContents.navigationHistory
    if (!history.canGoForward()) return
    const entry = history.getEntryAtIndex(history.getActiveIndex() + 1)
    if (!entry || this.rejectDash(entry.url, true)) return
    this.pendingCommit = undefined
    this.callbacks.onNavigationStarted()
    history.goForward()
  }

  reload(): void {
    if (this.disposed) return
    if (this.telemetry.crashed) this.reloadAfterCrash()
    else if (this.telemetry.url && !this.rejectDash(this.telemetry.url, true)) {
      this.pendingCommit = undefined
      this.callbacks.onNavigationStarted()
      this.view.webContents.reload()
    }
  }

  applyFx(fx: FxParams, liveRunning: boolean): void {
    this.fx = fx
    this.liveBypass = liveRunning
    this.send({ type: 'fx', fx, liveBypass: liveRunning })
  }

  setLoopA(sec?: number): void {
    if (sec !== undefined && (!Number.isFinite(sec) || sec < 0)) return
    this.send({ type: 'setLoopA', sec, revision: ++this.loopRevision })
  }

  setLoopB(sec?: number): void {
    if (sec !== undefined && (!Number.isFinite(sec) || sec < 0)) return
    this.send({ type: 'setLoopB', sec, revision: ++this.loopRevision })
  }

  clearLoop(): void {
    this.loop = { a: null, b: null }
    this.send({ type: 'loop', loop: this.loop, revision: ++this.loopRevision })
    this.update({})
  }

  seek(sec: number): void {
    if (Number.isFinite(sec)) this.send({ type: 'seek', sec: Math.max(0, sec) })
  }

  togglePlay(): void {
    this.send({ type: 'togglePlay' })
  }

  pauseAll(): void {
    this.send({ type: 'pauseAll' })
  }

  dismissRestoredHint(): void {
    clearTimeout(this.hintTimer)
    if (this.telemetry.restoredHint) this.update({ restoredHint: null })
  }

  reloadAfterCrash(): void {
    if (this.disposed || !this.telemetry.crashed) return
    const url = this.targetUrl || this.telemetry.url
    if (url) this.load(url)
  }

  setOutputDevice(deviceId: string, label?: string): void {
    this.output = { deviceId, label: deviceId ? label : undefined, revision: this.output.revision + 1 }
    this.sinkResults = new WeakMap()
    this.sinkWarningShown = false
    this.send({ type: 'output', ...this.output })
  }

  getWebContents(): WebContents | null {
    if (this.disposed || this.telemetry.crashed || this.view.webContents.isDestroyed()) return null
    return this.view.webContents
  }

  private recordTapActive = false
  private recordAudioFrame?: WebFrameMain
  private preferredRecordAudioFrame?: WebFrameMain
  private recordAudioAt = -Infinity
  private recordAudioStreamId = 0

  setRecordTap(active: boolean): void {
    if (this.disposed) return
    this.recordTapActive = active
    if (!active) {
      this.recordAudioFrame = undefined
      this.preferredRecordAudioFrame = undefined
    }
    this.send({ type: 'recordTap', active })
  }

  private onRecordAudio = (event: IpcMainEvent, payload: unknown): void => {
    const frame = this.browserFrame(event)
    if (!frame || !this.recordTapActive || !this.callbacks.onRecordAudio) return
    if (frame === this.view.webContents.mainFrame && !this.fromMainFrame(event)) return
    if (!payload || typeof payload !== 'object') return
    const { sampleRate, left, right, sourceTime, capturedAt } = payload as Partial<RecorderAudioChunk>
    if (typeof sourceTime !== 'number' || !Number.isFinite(sourceTime) || sourceTime < 0 ||
        typeof capturedAt !== 'number' || !Number.isFinite(capturedAt)) return
    if (typeof sampleRate !== 'number' || !Number.isInteger(sampleRate) || sampleRate < 8000 || sampleRate > 384000) return
    const toFloat32 = (v: unknown): Float32Array | null => {
      if (v instanceof Float32Array) return v
      if (ArrayBuffer.isView(v) && v.byteLength % 4 === 0) {
        return new Float32Array(v.buffer, v.byteOffset, v.byteLength / 4)
      }
      return null
    }
    const leftF32 = toFloat32(left)
    const rightF32 = toFloat32(right)
    if (!leftF32?.length || leftF32.length !== rightF32?.length) return

    // Keep one PCM clock. A newer playing frame can take over once it actually produces audio.
    const now = performance.now()
    const stalled = now - this.recordAudioAt > Math.max(150, 3000 * leftF32.length / sampleRate)
    if (frame !== this.recordAudioFrame || stalled) {
      const current = this.recordAudioFrame
      if (current && !current.isDestroyed() && !current.detached && !stalled && frame !== this.preferredRecordAudioFrame) return
      if (!leftF32.some((sample, i) => sample !== 0 || rightF32[i] !== 0)) return
      this.recordAudioFrame = frame
      ++this.recordAudioStreamId
    }
    this.recordAudioAt = now
    this.callbacks.onRecordAudio({ streamId: this.recordAudioStreamId, sampleRate, sourceTime, capturedAt, left: leftF32, right: rightF32 })
  }

  private onRecordRect = (event: IpcMainEvent, payload: unknown): void => {
    if (this.disposed || event.sender !== this.view.webContents || !this.callbacks.onRecordVideoRect) return
    if (payload === null) {
      this.callbacks.onRecordVideoRect(null)
      return
    }
    if (!payload || typeof payload !== 'object') return
    const { x, y, width, height } = payload as Record<string, unknown>
    if (typeof x === 'number' && typeof y === 'number' && typeof width === 'number' && typeof height === 'number') {
      this.callbacks.onRecordVideoRect({ x, y, width, height })
    }
  }

  destroy = (): void => {
    if (this.disposed) return
    this.disposed = true
    this.pendingCommit = undefined
    clearTimeout(this.hintTimer)
    this.resetStateThrottle()
    this.resetOutputTracking()
    ipcMain.off(BROWSER_STATE_CHANNEL, this.onState)
    ipcMain.off(BROWSER_ACTION_CHANNEL, this.onAction)
    ipcMain.off(BROWSER_READY_CHANNEL, this.onReady)
    ipcMain.off(BROWSER_EDITABLE_FOCUS_CHANNEL, this.onEditable)
    ipcMain.off(BROWSER_PLAYBACK_CHANNEL, this.onFramePlayback)
    ipcMain.off(BROWSER_SHORTCUT_CHANNEL, this.onFrameShortcut)
    ipcMain.off(BROWSER_RECORD_AUDIO_CHANNEL, this.onRecordAudio)
    ipcMain.off(BROWSER_RECORD_RECT_CHANNEL, this.onRecordRect)
    this.parentWindow.off('resize', this.layout)
    this.parentWindow.off('closed', this.destroy)
    this.webContentsIds.delete(this.view.webContents.id)
    if (this.authPopup && !this.authPopup.isDestroyed()) this.authPopup.destroy()
    if (!this.parentWindow.isDestroyed()) this.parentWindow.contentView.removeChildView(this.view)
    if (!this.view.webContents.isDestroyed()) this.view.webContents.close({ waitForBeforeUnload: false })
  }

  private lastAppliedBounds = ''
  private layout = (): void => {
    if (this.disposed || this.parentWindow.isDestroyed()) return
    this.view.setVisible(this.visible && !this.telemetry.crashed)
    const { width, height } = this.parentWindow.getContentBounds()
    const target = this.telemetry.isFullscreen ? { x: 0, y: 0, width, height } : this.bounds
    const key = `${target.x},${target.y},${target.width},${target.height}`
    if (key === this.lastAppliedBounds) return
    this.lastAppliedBounds = key
    this.view.setBounds(target)
  }

  private load(url: string, onCommit?: NavigationCommit): void {
    if (this.rejectDash(url, true)) return
    this.pendingCommit = onCommit ? { url: new URL(url).href, callback: onCommit } : undefined
    if (!onCommit) this.callbacks.onNavigationStarted()
    const contents = this.view.webContents
    const revision = ++this.loadRevision
    this.targetUrl = url
    // loadURL resolves at did-finish-load and rejects for a failed navigation.
    void contents.loadURL(url).then(() => {
      if (this.disposed || revision !== this.loadRevision || contents.isCrashed() || !this.telemetry.crashed) return
      this.update({ crashed: false })
      this.layout()
      this.syncPreload()
    }).catch(() => {
      if (this.disposed || revision !== this.loadRevision) return
      if (onCommit && this.pendingCommit?.callback === onCommit) {
        this.pendingCommit = undefined
        this.targetUrl = this.telemetry.url
      }
      if (this.telemetry.crashed) this.update({ isLoading: false })
    })
  }

  private rejectDash(url: string, isMainFrame = false): boolean {
    if (!isDashManifestUrl(url)) return false
    if (isMainFrame && this.pendingCommit) {
      this.pendingCommit = undefined
      this.targetUrl = this.telemetry.url
    }
    this.callbacks.onDashBlocked(url, isMainFrame)
    return true
  }

  private update(partial: Partial<SingBrowserTelemetry>): void {
    if (this.disposed) return
    const history = this.view.webContents.navigationHistory
    this.telemetry = { ...this.telemetry, ...partial, canGoBack: history.canGoBack(), canGoForward: history.canGoForward() }
    this.callbacks.onTelemetryChanged(this.getTelemetry(), this.getLoop())
  }

  private commitNavigation(url: string, inPage: boolean): void {
    if (this.rejectDash(url, true)) {
      const contents = this.view.webContents
      contents.stop()
      this.targetUrl = this.telemetry.url
      void contents.loadURL(this.targetUrl || 'about:blank').catch(() => {})
      return
    }
    if (!isHttpsUrl(url)) return
    this.targetUrl = url
    const previous = this.telemetry
    const videoKey = extractVideoKey(url)
    this.resetStateThrottle()
    const navigated = url !== previous.url || !inPage
    if (navigated) {
      this.loop = { a: null, b: null }
      this.loopRevision++
      this.sinkWarningShown = false
    }
    if (!inPage) {
      this.editableFrames = new WeakSet()
      this.recordAudioFrame = undefined
      this.preferredRecordAudioFrame = undefined
      this.resetOutputTracking()
    }
    let restoredHint = videoKey === previous.videoKey ? previous.restoredHint : null
    if (restoredHint === null) clearTimeout(this.hintTimer)
    const complete = this.pendingCommit?.url === url ? this.pendingCommit.callback : undefined
    if (complete || !inPage) this.pendingCommit = undefined
    const saved = complete ? complete(videoKey, url) : navigated ? this.callbacks.onNavigation(videoKey) : null
    if (saved) restoredHint = this.restoredHint(saved)
    this.update({ ...(inPage ? {} : mediaReset), url, videoKey, restoredHint, title: cleanTitle(this.view.webContents.getTitle()) })
    if (inPage) {
      this.send({ type: 'loop', loop: this.loop, revision: this.loopRevision })
      this.send({ type: 'fx', fx: this.fx, liveBypass: this.liveBypass })
    }
  }

  private restoredHint({ pitchSemitones, vocalRemoval }: SongFxMemory): string {
    clearTimeout(this.hintTimer)
    this.hintTimer = setTimeout(() => this.dismissRestoredHint(), 4500)
    const key = pitchSemitones > 0 ? `+${pitchSemitones}` : pitchSemitones
    return `Restored key ${key} · vocal ${Math.round(vocalRemoval * 100)}%`
  }

  private send(command: BrowserDspCommand): void {
    const contents = this.view.webContents
    if (!this.disposed && !contents.isDestroyed() && !this.telemetry.crashed) {
      if (command.type === 'output' || command.type === 'pauseAll' || command.type === 'recordTap') {
        for (const frame of contents.mainFrame.framesInSubtree) {
          if (!frame.detached) frame.send(BROWSER_COMMAND_CHANNEL, command)
        }
      } else {
        contents.send(BROWSER_COMMAND_CHANNEL, command)
      }
    }
  }

  private browserFrame(event: IpcMainEvent): WebFrameMain | null {
    if (this.disposed || this.telemetry.crashed || event.sender !== this.view.webContents) return null
    const frame = event.senderFrame
    return frame && !frame.detached ? frame : null
  }

  private fromMainFrame(event: IpcMainEvent): boolean {
    const frame = this.browserFrame(event)
    return frame !== null && frame === this.view.webContents.mainFrame && frame.url === this.telemetry.url
  }

  private onReady = (event: IpcMainEvent): void => {
    const frame = this.browserFrame(event)
    if (!frame) return
    if (frame === this.view.webContents.mainFrame) {
      if (this.fromMainFrame(event)) this.syncPreload()
    } else {
      frame.send(BROWSER_COMMAND_CHANNEL, { type: 'output', ...this.output } satisfies BrowserDspCommand)
      if (this.recordTapActive) {
        frame.send(BROWSER_COMMAND_CHANNEL, { type: 'recordTap', active: true } satisfies BrowserDspCommand)
      }
    }
  }

  private onEditable = (event: IpcMainEvent, focused: unknown): void => {
    const frame = this.browserFrame(event)
    if (!frame || typeof focused !== 'boolean') return
    if (focused) this.editableFrames.add(frame)
    else this.editableFrames.delete(frame)
  }

  private notifyPlaybackStarted(): void {
    const saved = this.callbacks.onPlaybackStarted(this.telemetry.videoKey)
    this.update(saved ? { restoredHint: this.restoredHint(saved) } : {})
  }

  private onFramePlayback = (event: IpcMainEvent): void => {
    const frame = this.browserFrame(event)
    if (!frame) return
    this.preferredRecordAudioFrame = frame
    if (frame !== this.view.webContents.mainFrame) this.notifyPlaybackStarted()
    if (!this.output.deviceId || this.sinkWarningShown) return
    const check = [...this.sinkChecks].find((pending) => !pending.frame)
    if (check) check.frame = frame
    else {
      const now = performance.now()
      this.playbackReports = this.playbackReports.filter((report) => now - report.time < sinkCheckDelayMs)
      this.playbackReports.push({ frame, time: now })
    }
  }

  private onNativePlayback = (): void => {
    this.notifyPlaybackStarted()
    if (!this.output.deviceId || this.sinkWarningShown) return
    // Chromium provides no frame on this event. Match it to a recent preload report, allowing either event to arrive first.
    const now = performance.now()
    this.playbackReports = this.playbackReports.filter((report) =>
      now - report.time < sinkCheckDelayMs && !report.frame.isDestroyed() && !report.frame.detached)
    const check: PlaybackSinkCheck = {
      frame: this.playbackReports.shift()?.frame,
      timer: setTimeout(() => {
        this.sinkChecks.delete(check)
        if (check.frame && (check.frame.isDestroyed() || check.frame.detached)) return
        if (this.output.deviceId && (!check.frame || !this.sinkResults.get(check.frame))) {
          this.warnOutput('Audio output could not be verified for the playing media.')
        }
      }, sinkCheckDelayMs),
    }
    this.sinkChecks.add(check)
  }

  private warnOutput(detail: string): void {
    if (this.output.deviceId) {
      if (this.sinkWarningShown) return
      this.sinkWarningShown = true
    }
    this.callbacks.onSinkResult?.(false, detail)
  }

  private resetOutputTracking(): void {
    for (const check of this.sinkChecks) clearTimeout(check.timer)
    this.sinkChecks.clear()
    this.playbackReports = []
    this.sinkResults = new WeakMap()
  }

  private onBeforeInput = (event: Electron.Event, input: Electron.Input): void => {
    const contents = this.view.webContents
    const frame = contents.focusedFrame
    if (!this.visible || !contents.isFocused() || (frame && this.editableFrames.has(frame)) ||
        input.type !== 'keyDown' || input.isComposing || input.control || input.meta || input.alt ||
        !isBrowserShortcutCode(input.code)) return
    event.preventDefault()
    this.runShortcut(input.code, input.shift, input.isAutoRepeat)
  }

  private onFrameShortcut = (event: IpcMainEvent, code: unknown, shift: unknown, repeat: unknown): void => {
    const frame = this.browserFrame(event)
    const contents = this.view.webContents
    if (!this.visible || !frame || frame === contents.mainFrame || frame !== contents.focusedFrame ||
        !contents.isFocused() || this.editableFrames.has(frame) || !isBrowserShortcutCode(code) ||
        typeof shift !== 'boolean' || typeof repeat !== 'boolean') return
    this.runShortcut(code, shift, repeat)
  }

  private runShortcut(code: BrowserShortcutCode, shift: boolean, repeat: boolean): void {
    switch (code) {
      case 'BracketLeft':
      case 'BracketRight':
        this.callbacks.onFxStepPitch((code === 'BracketLeft' ? -1 : 1) * (shift ? 0.5 : 1))
        break
      case 'Digit0':
      case 'KeyV':
        if (!repeat) this.callbacks.onFxUpdate(code === 'Digit0' ? { pitchSemitones: 0 } : 'toggleVocal')
        break
    }
  }

  private onState = (event: IpcMainEvent, state: unknown): void => {
    if (!this.fromMainFrame(event) || !isBrowserDspState(state) || state.url !== this.telemetry.url) return
    this.pendingState = state
    const remaining = 250 - (performance.now() - this.lastStateAt)
    if (state.playing !== this.telemetry.playing || (this.nativeFullscreen || state.isFullscreen) !== this.telemetry.isFullscreen || remaining <= 0) {
      this.flushState()
    } else {
      this.stateTimer ??= setTimeout(this.flushState, Math.ceil(remaining))
    }
  }

  private resetStateThrottle(): void {
    clearTimeout(this.stateTimer)
    this.stateTimer = undefined
    this.pendingState = undefined
    this.lastStateAt = -Infinity
  }

  private flushState = (): void => {
    clearTimeout(this.stateTimer)
    this.stateTimer = undefined
    const state = this.pendingState
    this.pendingState = undefined
    if (!state) return
    const { hasMedia, playing, currentTime, duration, dspMode } = state
    const saved = playing && !this.telemetry.playing ? this.callbacks.onPlaybackStarted(this.telemetry.videoKey) : null
    const restoredHint = saved ? this.restoredHint(saved) : this.telemetry.restoredHint
    const isFullscreen = this.nativeFullscreen || state.isFullscreen
    const fullscreenChanged = isFullscreen !== this.telemetry.isFullscreen
    this.lastStateAt = performance.now()
    const loopChanged = state.loopRevision === this.loopRevision && (state.loop.a !== this.loop.a || state.loop.b !== this.loop.b)
    if (loopChanged) this.loop = state.loop
    if (hasMedia === this.telemetry.hasMedia && playing === this.telemetry.playing && currentTime === this.telemetry.currentTime &&
        duration === this.telemetry.duration && dspMode === this.telemetry.dspMode && !fullscreenChanged && !loopChanged) return
    this.update({ hasMedia, playing, currentTime, duration, dspMode, isFullscreen, restoredHint })
    if (fullscreenChanged) this.layout()
  }

  private onAction = (event: IpcMainEvent, payload: unknown): void => {
    const frame = this.browserFrame(event)
    if (!frame) return
    const action = parseBrowserDspAction(payload)
    if (!action) return
    if (action.type === 'sinkResult') {
      if (action.revision !== this.output.revision || this.sinkResults.get(frame) === action.ok) return
      this.sinkResults.set(frame, action.ok)
      if (action.ok) this.callbacks.onSinkResult?.(true)
      else this.warnOutput(sinkFailureDetails[action.reason])
      return
    }
    if (!this.fromMainFrame(event)) return
    if (!this.visible || !this.view.webContents.isFocused()) return
    if (!this.telemetry.isFullscreen) return
    switch (action.type) {
      case 'fxStepPitch': this.callbacks.onFxStepPitch(action.delta); break
      case 'fxUpdate': this.callbacks.onFxUpdate(action.update); break
      case 'toggleVocal': this.callbacks.onFxUpdate('toggleVocal'); break
      case 'resetAll': this.callbacks.onResetAll(); break
      case 'loopAction': this.callbacks.onLoopAction(action.action); break
      case 'exitFullscreen': this.send({ type: 'exitFullscreen' }); break
    }
  }

  private syncPreload(): void {
    this.send({ type: 'fx', fx: this.fx, liveBypass: this.liveBypass })
    this.send({ type: 'loop', loop: this.loop, revision: this.loopRevision })
    this.send({ type: 'output', ...this.output })
    if (this.recordTapActive) {
      this.send({ type: 'recordTap', active: true })
    }
  }
}
