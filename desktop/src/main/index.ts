import { existsSync } from 'node:fs'
import { unlink, writeFile } from 'node:fs/promises'
import { basename, extname, join } from 'node:path'
import { pathToFileURL } from 'node:url'
import { app, BrowserWindow, dialog, ipcMain, Menu, net, powerSaveBlocker, screen, shell } from 'electron'
import type { BrowserLoopAction } from '../dsp/webDspBridge'
import { DASH_MANIFEST_MESSAGE, DEFAULT_FX, isDashManifestUrl, QUICK_SITES } from '../shared/constants'
import { isDirectMediaUrl, normalizeInputToUrl } from '../shared/songKey'
import type { AbLoop, ActivePlaybackTarget, AppStateSnapshot, BrowserTelemetryUpdate, FxParams, LocalPlayRequest, LocalTrack, SingBrowserTelemetry, SongFxMemory, WebOpenRequest } from '../shared/types'
import { GlobalHotkeys, type TransportHotkey } from './hotkeys'
import { LibraryIndexer } from './library'
import { LyricsManager } from './lyrics'
import { installMediaProtocol, registerMediaScheme, setStemProtocolResolvers } from './protocol'
import { SingBrowserController } from './singBrowser'
import { StemManager } from './stems'
import {
  asRecord, httpsUrl, isSongKey, MAX_IMPORTED_FILES, MAX_TEXT_LENGTH, MAX_URL_LENGTH,
  sanitizeEqPreset, sanitizeFx, sanitizePaths, sanitizeQueueItem, songbookTrimMessage, StateStore, type WindowBounds,
} from './store'
import { DesktopUpdater } from './updater'

const STATE_CHANNEL = 'singcomfy:state'
const TELEMETRY_CHANNEL = 'singcomfy:telemetry'
const TELEMETRY_INTERVAL_MS = 250
const TRANSPORT_CHANNEL = 'singcomfy:local-transport'

let mainWindow: BrowserWindow | null = null
let shutdown: (() => Promise<void>) | undefined
let quitting = false
let shutdownComplete = false

registerMediaScheme()

function restoredBounds(saved: WindowBounds | undefined): Electron.Rectangle & { minWidth: number; minHeight: number } {
  const { workArea: area } = saved ? screen.getDisplayMatching(saved) : screen.getPrimaryDisplay()
  const minWidth = Math.min(900, area.width)
  const minHeight = Math.min(620, area.height)
  const width = Math.max(minWidth, Math.min(saved?.width ?? 1280, area.width))
  const height = Math.max(minHeight, Math.min(saved?.height ?? 780, area.height))
  const x = Math.max(area.x, Math.min(saved?.x ?? area.x + Math.floor((area.width - width) / 2), area.x + area.width - width))
  const y = Math.max(area.y, Math.min(saved?.y ?? area.y + Math.floor((area.height - height) / 2), area.y + area.height - height))
  return { x, y, width, height, minWidth, minHeight }
}

function resolveWindowIconPath(): string | undefined {
  const file = process.platform === 'win32' ? 'icon.ico' : 'icon.png'
  const icon = join(app.getAppPath(), 'build', file)
  return existsSync(icon) ? icon : undefined
}

function finiteNumber(value: unknown): value is number {
  return typeof value === 'number' && Number.isFinite(value)
}

function validTime(value: unknown): value is number {
  return finiteNumber(value) && value >= 0
}

function songFxChanged(previous: Pick<FxParams, 'pitchSemitones' | 'tempo' | 'vocalRemoval'>, next: FxParams): boolean {
  return previous.pitchSemitones !== next.pitchSemitones || previous.tempo !== next.tempo || previous.vocalRemoval !== next.vocalRemoval
}

async function createStudio(): Promise<void> {
  installMediaProtocol()
  const store = new StateStore()
  const state = store.state
  const savedBounds = state.windowBounds
  const rendererFile = join(__dirname, '../renderer/index.html')
  const devUrl = !app.isPackaged ? process.env.ELECTRON_RENDERER_URL : undefined
  const studioUrl = new URL(devUrl || pathToFileURL(rendererFile).href)

  Menu.setApplicationMenu(null)
  const win = new BrowserWindow({
    ...restoredBounds(savedBounds),
    icon: resolveWindowIconPath(),
    frame: false,
    backgroundColor: '#0c0a12',
    show: false,
    webPreferences: {
      preload: join(__dirname, '../preload/studio.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
    },
  })
  mainWindow = win
  const updater = new DesktopUpdater((snapshot) => {
    if (!win.isDestroyed() && !win.webContents.isDestroyed()) win.webContents.send('singcomfy:updater:state', snapshot)
  })
  const stems = new StemManager((status) => {
    if (!win.isDestroyed() && !win.webContents.isDestroyed()) win.webContents.send('singcomfy:stems:progress', status)
  })
  setStemProtocolResolvers((trackId) => stems.getStemPath(trackId), () => stems.getModelPath())
  const lyrics = new LyricsManager()
  let updateTimer: ReturnType<typeof setTimeout> | undefined
  win.webContents.setWindowOpenHandler(() => ({ action: 'deny' }))
  win.webContents.on('will-navigate', (event) => event.preventDefault())
  win.webContents.on('will-frame-navigate', (event) => event.preventDefault())
  win.once('ready-to-show', () => {
    if (savedBounds?.maximized) win.maximize()
    win.show()
    updateTimer = setTimeout(() => void updater.startAutoCheck(), 3000)
  })

  let boundsTimer: ReturnType<typeof setTimeout> | undefined
  const saveBounds = (): void => {
    state.windowBounds = { ...win.getNormalBounds(), maximized: win.isMaximized() }
    store.save()
  }
  const scheduleSaveBounds = (): void => {
    clearTimeout(boundsTimer)
    boundsTimer = setTimeout(saveBounds, 250)
  }
  win.on('resize', scheduleSaveBounds)
  win.on('move', scheduleSaveBounds)
  win.on('maximize', scheduleSaveBounds)
  win.on('unmaximize', scheduleSaveBounds)
  win.on('close', () => {
    if (!quitting) saveBounds()
  })
  win.once('closed', () => { mainWindow = null })

  let browserTelemetry: SingBrowserTelemetry
  let loop: AbLoop
  let activeTarget: ActivePlaybackTarget = { kind: 'web', key: null }
  let lastBroadcastTarget = activeTarget
  let telemetryTimer: ReturnType<typeof setTimeout> | undefined
  let rendererKeepAwake = false
  let sleepBlocker: number | undefined
  let playSequence = 0
  let playbackRevision = 0
  let consumedLocalPlayRevision: number | null | undefined
  let localPlayRequest: LocalPlayRequest | null = null
  let webOpenSeq = 0
  let webOpenRequest: WebOpenRequest | null = null
  let lastBroadcastWebOpenSeq = 0
  let toastSequence = 0
  let lastToast: AppStateSnapshot['lastToast'] = null

  function snapshot(): AppStateSnapshot {
    return {
      fx: state.fx,
      activeTarget,
      bookmarks: state.bookmarks,
      localBookmarks: state.localBookmarks,
      savedRecordings: state.savedRecordings.filter((r) => existsSync(r.filePath)),
      memories: state.memories,
      queue: state.queue,
      settings: state.settings,
      browser: browserTelemetry,
      loop,
      localTracks: library.getTracks(),
      localPlayRequest,
      webOpenRequest,
      lastToast,
    }
  }

  function canBroadcast(): boolean {
    return !quitting && Boolean(browserTelemetry) && !win.isDestroyed() && !win.webContents.isDestroyed()
  }

  function broadcast(): void {
    if (canBroadcast()) {
      clearTimeout(telemetryTimer)
      telemetryTimer = undefined
      lastBroadcastTarget = activeTarget
      lastBroadcastWebOpenSeq = webOpenSeq
      win.webContents.send(STATE_CHANNEL, snapshot())
    }
  }

  function broadcastTelemetry(): void {
    if (activeTarget !== lastBroadcastTarget || webOpenSeq !== lastBroadcastWebOpenSeq) {
      broadcast()
      return
    }
    telemetryTimer ??= setTimeout(() => {
      telemetryTimer = undefined
      const update: BrowserTelemetryUpdate = { browser: browserTelemetry, loop }
      if (canBroadcast()) win.webContents.send(TELEMETRY_CHANNEL, update)
    }, TELEMETRY_INTERVAL_MS)
  }

  function toast(message: string, tone: NonNullable<AppStateSnapshot['lastToast']>['tone'] = 'info'): void {
    lastToast = { id: ++toastSequence, message, tone }
    broadcast()
  }

  function updateSleepBlocker(): void {
    const keepAwake = !quitting && (rendererKeepAwake || browserTelemetry?.playing || browserTelemetry?.isFullscreen)
    if (keepAwake && sleepBlocker === undefined) {
      sleepBlocker = powerSaveBlocker.start('prevent-display-sleep')
    } else if (!keepAwake && sleepBlocker !== undefined) {
      powerSaveBlocker.stop(sleepBlocker)
      sleepBlocker = undefined
    }
  }

  function requestLocalPlay(request: Omit<LocalPlayRequest, 'seq'>): void {
    activateLocal(request.track?.id ?? null)
    localPlayRequest = { ...request, seq: ++playSequence }
    broadcast()
  }

  function openDirectLink(value: unknown): void {
    if (typeof value === 'string' && rejectDash(value)) return
    const url = httpsUrl(value)
    if (!url) {
      toast('Enter an HTTPS link.', 'warning')
      return
    }
    navigate(url, false, true)
  }

  const library = new LibraryIndexer(store, broadcast, (error) => {
    console.error('SingComfy library indexing failed', error)
    const message = (error as NodeJS.ErrnoException | null)?.code === 'ENOSPC'
      ? 'Too many folders to watch (system file-watcher limit reached). Remove a large folder or increase fs.inotify.max_user_watches.'
      : 'A library path could not be read or watched.'
    toast(message, 'warning')
  })

  const browser = new SingBrowserController(win, join(__dirname, '../preload/singBrowser.js'), {
    getFx: () => state.fx,
    getOutputDeviceId: () => state.settings.outputDeviceId,
    getOutputDeviceLabel: () => state.settings.outputDeviceLabel,
    onTelemetryChanged: (telemetry, nextLoop) => {
      browserTelemetry = {
        ...telemetry,
        url: telemetry.url.length <= MAX_URL_LENGTH ? telemetry.url : '',
        title: telemetry.title.slice(0, MAX_TEXT_LENGTH),
        videoKey: isSongKey(telemetry.videoKey) ? telemetry.videoKey : null,
        currentTime: validTime(telemetry.currentTime) ? telemetry.currentTime : 0,
        duration: validTime(telemetry.duration) ? telemetry.duration : 0,
      }
      loop = nextLoop
      updateSleepBlocker()
      broadcastTelemetry()
    },
    onNavigationStarted: () => {
      beginWebTakeover()
      if (activeTarget.kind === 'local') restoreWebTarget(null)
      if (activeTarget !== lastBroadcastTarget || webOpenSeq !== lastBroadcastWebOpenSeq) broadcast()
    },
    onNavigation: (key) => activeTarget.kind === 'web' ? restoreWebTarget(key) : null,
    onPlaybackStarted: activateWeb,
    onNonHttpsBlocked: () => toast('Sing Browser opens HTTPS links only.', 'warning'),
    onDirectMediaUrl: openDirectLink,
    onDashBlocked: () => toast(DASH_MANIFEST_MESSAGE, 'error'),
    onSinkResult: (ok, detail) => {
      if (!ok) toast(`Sing Browser could not use the requested audio output. ${detail ?? ''}`.trim(), 'warning')
    },
    onFxStepPitch: stepPitch,
    onFxUpdate: (update) => update === 'toggleVocal' ? toggleVocal() : updateFx(update),
    onResetAll: resetAll,
    onLoopAction: runLoopAction,
    onRecordAudio: (chunk) => {
      if (!quitting && !win.isDestroyed() && !win.webContents.isDestroyed()) {
        win.webContents.send('singcomfy:recorder:browser-audio', chunk)
      }
    },
    onRecordVideoRect: (rect) => {
      if (!quitting && !win.isDestroyed() && !win.webContents.isDestroyed()) {
        win.webContents.send('singcomfy:recorder:browser-rect', rect)
      }
    },
  })
  win.webContents.session.setDisplayMediaRequestHandler((_request, callback) => {
    const target = browser.getWebContents()
    if (target?.mainFrame) callback({ video: target.mainFrame })
    else callback({})
  })
  browserTelemetry = browser.getTelemetry()
  loop = browser.getLoop()
  win.webContents.on('render-process-gone', () => {
    rendererKeepAwake = false
    updateSleepBlocker()
  })

  function restoreTarget(target: ActivePlaybackTarget): SongFxMemory | null {
    const changed = target.kind !== activeTarget.kind || target.key !== activeTarget.key
    if (changed) activeTarget = target
    if (!target.key) return null
    const saved = state.memories[target.key]
    if (!saved) return null
    if (!changed && !songFxChanged(saved, state.fx)) return saved
    const memory = store.restoreMemory(target.key)
    if (memory && songFxChanged(memory, state.fx)) {
      state.fx = sanitizeFx(memory, state.fx)
      store.save()
    }
    return memory
  }

  function activateWeb(key: string | null): SongFxMemory | null {
    beginWebTakeover()
    return restoreWebTarget(key)
  }

  function beginWebTakeover(): void {
    playbackRevision++
    pauseLocalPlayback()
    localPlayRequest = null
  }

  function restoreWebTarget(key: string | null): SongFxMemory | null {
    const validKey = isSongKey(key) ? key : null
    if (activeTarget.kind === 'web' && activeTarget.key === validKey) return null
    const memory = restoreTarget({ kind: 'web', key: validKey })
    browser.applyFx(state.fx)
    return memory
  }

  function pauseLocalPlayback(): void {
    rendererKeepAwake = false
    updateSleepBlocker()
    if (canBroadcast()) win.webContents.send(TRANSPORT_CHANNEL, 'pause')
  }

  function activateLocal(key: string | null): SongFxMemory | null {
    playbackRevision++
    localPlayRequest = null
    webOpenRequest = null
    browser.pauseAll()
    return restoreTarget({ kind: 'local', key })
  }

  function updateFx(partial: unknown): void {
    const previous = state.fx
    const fx = sanitizeFx(partial, previous)
    if (JSON.stringify(fx) === JSON.stringify(previous)) return
    state.fx = fx
    if (activeTarget.key && songFxChanged(previous, fx)) {
      store.saveMemory(activeTarget.key, fx)
    }
    store.save()
    if (activeTarget.kind === 'web') browser.applyFx(fx)
    broadcast()
  }

  function stepPitch(delta: unknown): void {
    if (finiteNumber(delta)) updateFx({ pitchSemitones: state.fx.pitchSemitones + delta })
  }

  function toggleVocal(): void {
    updateFx({ vocalRemoval: state.fx.vocalRemoval > 0 ? 0 : 0.85 })
  }

  function resetAll(): void {
    updateFx(DEFAULT_FX)
  }

  function runLoopAction(action: BrowserLoopAction, sec?: unknown): void {
    if (action === 'clearLoop') browser.clearLoop()
    else if (sec === undefined || validTime(sec)) browser[action](sec)
  }

  const hotkeys = new GlobalHotkeys({
    stepPitch,
    resetPitch: () => updateFx({ pitchSemitones: 0 }),
    toggleVocal,
    transport: (action: TransportHotkey) => {
      if (activeTarget.kind === 'local' && !win.isDestroyed()) {
        win.webContents.send(TRANSPORT_CHANNEL, action)
      } else {
        browser[action]()
      }
    },
  })

  function syncHotkeys(): void {
    if (!state.settings.globalHotkeysEnabled) {
      hotkeys.disable()
      return
    }
    const unavailable = hotkeys.enable()
    if (unavailable.length) toast(`Unavailable global shortcuts ${unavailable.join(', ')}.`, 'warning')
  }

  function handle(channel: string, action: (...args: unknown[]) => unknown): void {
    ipcMain.handle('singcomfy:' + channel, (event, ...args: unknown[]) => {
      const frame = event.senderFrame
      if (quitting || win.isDestroyed() || event.sender !== win.webContents || !frame || frame.parent) {
        throw new Error('SingComfy IPC requires the Studio frame')
      }
      const source = new URL(frame.url)
      source.hash = ''
      if (source.href !== studioUrl.href) throw new Error('Unexpected Studio IPC origin')
      return action(...args)
    })
  }

  async function withDialogFeedback<T>(task: () => Promise<T>, errorMessage: string): Promise<T | undefined> {
    try {
      return await task()
    } catch (error) {
      console.error(errorMessage, error)
      toast(errorMessage, 'error')
    }
  }

  function rejectDash(url: string): boolean {
    if (!isDashManifestUrl(url)) return false
    toast(DASH_MANIFEST_MESSAGE, 'error')
    return true
  }

  function probeRedirectHop(
    url: string,
    method: 'HEAD' | 'GET',
  ): Promise<{ status: number; redirectUrl?: string } | null> {
    return new Promise((resolve) => {
      let settled = false
      const finish = (value: { status: number; redirectUrl?: string } | null): void => {
        if (settled) return
        settled = true
        clearTimeout(timer)
        resolve(value)
      }
      const req = net.request({ url, method, redirect: 'manual' })
      if (method === 'GET') req.setHeader('Range', 'bytes=0-0')
      const timer = setTimeout(() => {
        req.abort()
        finish(null)
      }, 1500)
      req.on('redirect', (statusCode, _method, redirectUrl) => {
        req.abort()
        finish({ status: statusCode, redirectUrl })
      })
      req.on('response', (response) => {
        const status = response.statusCode
        const loc = response.headers.location
        const redirectUrl = Array.isArray(loc) ? loc[0] : loc
        req.abort()
        finish({ status, redirectUrl })
      })
      req.on('error', () => finish(null))
      req.end()
    })
  }

  async function redirectsToDash(initialUrl: string): Promise<string | null> {
    let current = initialUrl
    for (let hop = 0; hop < 5; hop++) {
      let result = await probeRedirectHop(current, 'HEAD')
      if (result?.status === 405) {
        result = await probeRedirectHop(current, 'GET')
      }
      if (!result || result.status < 300 || result.status >= 400 || !result.redirectUrl) return null
      try {
        const next = new URL(result.redirectUrl, current).href
        if (isDashManifestUrl(next)) return next
        if (!httpsUrl(next)) return null
        current = next
      } catch {
        return null
      }
    }
    return null
  }

  async function openDirectMediaUrl(url: string, queueUid?: string): Promise<void> {
    const revision = playbackRevision
    const dashTarget = await redirectsToDash(url)
    if (quitting || win.isDestroyed()) return
    if (dashTarget) {
      rejectDash(dashTarget)
      return
    }
    if (revision !== playbackRevision) return
    if (queueUid) {
      const queuedIndex = state.queue.findIndex((queued) => queued.uid === queueUid)
      if (queuedIndex < 0) return
      state.queue.splice(queuedIndex, 1)
      store.save()
    }
    requestLocalPlay({ directUrl: url })
  }

  function navigate(query: string, karaokeSuffix = false, requestWebOpen = false): void {
    if (rejectDash(query)) return
    const url = isDirectMediaUrl(query) ? httpsUrl(query) : normalizeInputToUrl(query, karaokeSuffix)
    if (!url) {
      toast('Sing Browser opens HTTPS links only.', 'warning')
      return
    }
    if (rejectDash(url)) return
    if (isDirectMediaUrl(url)) {
      void openDirectMediaUrl(url)
      return
    }
    if (requestWebOpen) webOpenRequest = { seq: ++webOpenSeq, url }
    browser.navigate(url)
    if (webOpenSeq !== lastBroadcastWebOpenSeq || activeTarget !== lastBroadcastTarget) broadcast()
  }

  function playFirstOpened(tracks: LocalTrack[], revision: number): void {
    if (tracks[0] && revision === playbackRevision) requestLocalPlay({ track: tracks[0] })
  }

  handle('getState', snapshot)
  handle('fx:update', (partial) => updateFx(partial))
  handle('fx:stepPitch', stepPitch)
  handle('fx:resetAll', resetAll)
  handle('fx:saveCustomEq', (name, gains) => {
    const preset = sanitizeEqPreset({ name, gains })
    if (!preset) {
      toast('Enter a custom preset name and ten valid EQ gains.', 'warning')
      return
    }
    store.saveCustomEq(preset)
    broadcast()
  })
  handle('fx:deleteCustomEq', (name) => {
    if (typeof name !== 'string' || name.length > MAX_TEXT_LENGTH || !name.trim()) return
    store.deleteCustomEq(name.trim())
    broadcast()
  })

  handle('browser:setVisible', (visible) => {
    if (typeof visible === 'boolean') browser.setVisible(visible)
  })
  handle('browser:setBounds', (value) => {
    const { x, y, width, height } = asRecord(value)
    if (!finiteNumber(x) || !finiteNumber(y) || !finiteNumber(width) || !finiteNumber(height) || width < 0 || height < 0) return
    const area = win.getContentBounds()
    const left = Math.max(0, Math.min(area.width, Math.round(x)))
    const top = Math.max(0, Math.min(area.height, Math.round(y)))
    browser.setBounds({
      x: left,
      y: top,
      width: Math.min(area.width - left, Math.round(width)),
      height: Math.min(area.height - top, Math.round(height)),
    })
  })
  handle('browser:navigate', (query, suffix) => {
    if (typeof query === 'string' && query.length <= MAX_URL_LENGTH && query.trim()) navigate(query, suffix === true)
  })
  handle('browser:goBack', () => browser.goBack())
  handle('browser:goForward', () => browser.goForward())
  handle('browser:reload', () => browser.reload())
  handle('browser:setLoopA', (sec) => runLoopAction('setLoopA', sec))
  handle('browser:setLoopB', (sec) => runLoopAction('setLoopB', sec))
  handle('browser:clearLoop', () => runLoopAction('clearLoop'))
  handle('browser:seek', (sec) => {
    if (validTime(sec)) browser.seek(sec)
  })
  handle('browser:togglePlay', () => {
    activateWeb(browserTelemetry.videoKey)
    browser.togglePlay()
    if (activeTarget !== lastBroadcastTarget) broadcast()
  })
  handle('browser:pauseAll', () => browser.pauseAll())
  handle('browser:dismissRestoredHint', () => browser.dismissRestoredHint())
  handle('browser:reloadAfterCrash', () => browser.reloadAfterCrash())
  handle('browser:setOutputDevice', (id, label) => {
    if (typeof id !== 'string' || id.length > MAX_TEXT_LENGTH) return
    const deviceChanged = id !== state.settings.outputDeviceId
    const deviceLabel = typeof label === 'string' ? label.slice(0, MAX_TEXT_LENGTH).trim() : ''
    const outputDeviceLabel = deviceLabel || (deviceChanged
      ? (id ? 'Selected Audio Output' : 'System Default Output')
      : state.settings.outputDeviceLabel)
    if (!deviceChanged && outputDeviceLabel === state.settings.outputDeviceLabel) return
    store.updateSettings({ outputDeviceId: id, outputDeviceLabel })
    browser.setOutputDevice(id, outputDeviceLabel)
    broadcast()
  })

  handle('songbook:toggleBookmark', (value, title) => {
    const url = httpsUrl(value)
    if (!url || typeof title !== 'string') return
    store.toggleBookmark(url, title.slice(0, MAX_TEXT_LENGTH))
    broadcast()
  })
  handle('songbook:removeBookmark', (value) => {
    const url = httpsUrl(value)
    if (!url) return
    store.removeBookmark(url)
    broadcast()
  })
  handle('songbook:toggleLocalBookmark', (trackId, title, artist, isVideo) => {
    if (typeof trackId !== 'string' || !/^local:[\da-f]{16}$/.test(trackId)) return
    store.toggleLocalBookmark(
      trackId,
      typeof title === 'string' ? title.slice(0, MAX_TEXT_LENGTH) : trackId,
      typeof artist === 'string' ? artist.slice(0, MAX_TEXT_LENGTH) : '',
      isVideo === true,
    )
    broadcast()
  })
  handle('songbook:removeLocalBookmark', (trackId) => {
    if (typeof trackId !== 'string' || !/^local:[\da-f]{16}$/.test(trackId)) return
    store.removeLocalBookmark(trackId)
    broadcast()
  })
  handle('songbook:activateLocalTrack', (trackId) => {
    const requestedRevision = consumedLocalPlayRevision
    consumedLocalPlayRevision = undefined
    if (requestedRevision !== undefined && requestedRevision !== playbackRevision) {
      pauseLocalPlayback()
      return null
    }
    if (trackId !== null && (!isSongKey(trackId) || !library.getTrack(trackId))) return null
    const previousFx = state.fx
    const memory = activateLocal(trackId)
    if (activeTarget !== lastBroadcastTarget || previousFx !== state.fx) broadcast()
    return memory
  })
  handle('songbook:saveSongMemory', (key, params) => {
    const { pitchSemitones, tempo, vocalRemoval } = asRecord(params)
    if (isSongKey(key) && key === activeTarget.key && pitchSemitones === state.fx.pitchSemitones &&
        tempo === state.fx.tempo && vocalRemoval === state.fx.vocalRemoval &&
        store.saveMemory(key, { pitchSemitones, tempo, vocalRemoval })) broadcast()
  })
  handle('songbook:restoreSongMemory', (key) => {
    if (!isSongKey(key)) return null
    return store.restoreMemory(key)
  })
  handle('songbook:clearMemory', (key) => {
    if (isSongKey(key) && store.clearMemory(key)) broadcast()
  })
  handle('songbook:exportJson', async () => {
    const result = await withDialogFeedback(() => store.exportJson(win), 'The Songbook backup could not be exported.')
    if (result?.trimmed) toast(`Songbook backup exported. ${songbookTrimMessage(result.trimmed)}`, 'warning')
    else if (result) toast('Songbook backup exported.')
  })
  handle('songbook:importJson', async () => {
    const result = await withDialogFeedback(() => store.importJson(win), 'The Songbook backup could not be imported.')
    if (result) {
      toast(`Songbook import accepted ${result.accepted} and skipped ${result.skipped}.`)
    }
  })

  handle('queue:add', (value) => {
    const item = sanitizeQueueItem(value)
    if (!item || (item.kind === 'local' && (!item.trackId || !library.getTrack(item.trackId)))) return
    store.addToQueue(item)
    broadcast()
  })
  handle('queue:remove', (uid) => {
    if (typeof uid !== 'string' || uid.length > MAX_TEXT_LENGTH) return
    const index = state.queue.findIndex((item) => item.uid === uid)
    if (index < 0) return
    state.queue.splice(index, 1)
    store.save()
    broadcast()
  })
  handle('queue:move', (uid, direction) => {
    if (typeof uid !== 'string' || uid.length > MAX_TEXT_LENGTH || (direction !== 'up' && direction !== 'down')) return
    const index = state.queue.findIndex((item) => item.uid === uid)
    const next = index + (direction === 'up' ? -1 : 1)
    if (index < 0 || next < 0 || next >= state.queue.length) return
    const [item] = state.queue.splice(index, 1)
    state.queue.splice(next, 0, item)
    store.save()
    broadcast()
  })
  function playQueueItem(index: number): Promise<void> | void {
    const item = state.queue[index]
    if (!item) return
    const track = item.kind === 'local' && item.trackId ? library.getTrack(item.trackId) : undefined
    const url = item.kind === 'web' ? httpsUrl(item.url) : null
    if (item.kind === 'local' && !track) {
      toast('The queued local track is unavailable. Reopen its file or remove it from the queue.', 'warning')
      return
    }
    if (item.kind === 'web' && !url) {
      toast('The queued link must use HTTPS.', 'warning')
      return
    }
    if (url && rejectDash(url)) return
    if (url && !isDirectMediaUrl(url)) {
      browser.navigate(url, false, (key, committedUrl) => {
        const queuedIndex = state.queue.findIndex((queued) => queued.uid === item.uid)
        if (queuedIndex >= 0) {
          state.queue.splice(queuedIndex, 1)
          store.save()
        }
        webOpenRequest = { seq: ++webOpenSeq, url: committedUrl }
        return activateWeb(key)
      })
      return
    }
    if (url && isDirectMediaUrl(url)) {
      return openDirectMediaUrl(url, item.uid)
    }
    state.queue.splice(index, 1)
    store.save()
    if (track) requestLocalPlay({ track })
  }

  handle('queue:playItem', (uid) => {
    if (typeof uid === 'string' && uid.length <= MAX_TEXT_LENGTH) {
      playQueueItem(state.queue.findIndex((item) => item.uid === uid))
    }
  })
  handle('queue:playNext', () => playQueueItem(0))
  handle('queue:clear', () => {
    state.queue = []
    store.save()
    broadcast()
  })

  handle('library:addWatchedFolder', async () => {
    await withDialogFeedback(() => library.addWatchedFolder(win), 'The watched folder could not be added.')
  })
  handle('library:removeWatchedFolder', async (folder) => {
    if (typeof folder !== 'string') return
    await withDialogFeedback(() => library.removeWatchedFolder(folder), 'The watched folder could not be removed.')
  })
  handle('library:rescan', async () => {
    await withDialogFeedback(() => library.rescan(), 'The library could not be scanned.')
  })
  handle('library:openFilesDialog', async () => {
    const revision = playbackRevision
    const tracks = await withDialogFeedback(() => library.openFilesDialog(win), 'The selected media could not be opened.')
    if (tracks) playFirstOpened(tracks, revision)
  })
  handle('library:openDirectLink', openDirectLink)
  handle('library:ingestPaths', async (value) => {
    const paths = sanitizePaths(Array.isArray(value) ? value.slice(0, MAX_IMPORTED_FILES) : value)
    if (!paths.length) return
    const revision = playbackRevision
    const tracks = await withDialogFeedback(() => library.ingestPaths(paths), 'The dropped media could not be opened.')
    if (tracks?.length) playFirstOpened(tracks, revision)
    else if (tracks) toast('No supported media was found in the dropped files or folders.', 'warning')
  })
  handle('library:consumePlayRequest', (seq) => {
    if (typeof seq !== 'number' || !Number.isSafeInteger(seq) || seq < 1 || seq > playSequence) return
    // Studio consumes a queued request immediately before activating its track.
    consumedLocalPlayRevision = seq === localPlayRequest?.seq ? playbackRevision : null
    if (localPlayRequest && seq === localPlayRequest.seq) {
      localPlayRequest = null
      broadcast()
    }
  })

  handle('window:minimize', () => win.minimize())
  handle('window:maximize', () => win.isMaximized() ? win.unmaximize() : win.maximize())
  handle('window:close', () => win.close())
  handle('window:setKeepAwake', (active) => {
    if (typeof active !== 'boolean') return
    // A local load or recovery can finish after the web target has taken over.
    if (active && activeTarget.kind === 'web') {
      pauseLocalPlayback()
      return
    }
    rendererKeepAwake = active
    updateSleepBlocker()
  })
  handle('settings:update', (partial) => {
    const previous = state.settings
    store.updateSettings(partial)
    if (state.settings.globalHotkeysEnabled !== previous.globalHotkeysEnabled) syncHotkeys()
    if (state.settings.outputDeviceId !== previous.outputDeviceId || state.settings.outputDeviceLabel !== previous.outputDeviceLabel) {
      browser.setOutputDevice(state.settings.outputDeviceId, state.settings.outputDeviceLabel)
    }
    broadcast()
  })

  handle('updater:getState', () => updater.getState())
  handle('updater:check', () => updater.check())
  handle('updater:download', () => updater.download())
  handle('updater:cancelDownload', () => updater.cancelDownload())
  handle('updater:install', () => updater.install())
  handle('updater:skip', () => updater.skip())
  handle('updater:dismissBanner', () => updater.dismissBanner())
  handle('updater:openReleasePage', () => updater.openReleasePage())

  handle('recorder:startBrowserTap', () => {
    browser.setRecordTap(true)
    return Boolean(browser.getWebContents())
  })
  handle('recorder:stopBrowserTap', () => {
    browser.setRecordTap(false)
  })
  handle('recorder:setRecording', (active) => {
    win.webContents.setBackgroundThrottling(active !== true)
  })
  // Only the native picker can authorize a path. The renderer receives a single-use job ID.
  const destinations = new Map<number, string>()
  const writing = new Set<string>()
  let nextSaveId = 1
  handle('recorder:chooseDestination', async (suggestedName) => {
    const safeName = (typeof suggestedName === 'string' && suggestedName.trim() ? suggestedName.trim() : 'singcomfy-cover')
      .replace(/[<>:"/\\|?*\x00-\x1f]/g, '_')
      .slice(0, 80)
    const defaultPath = join(app.getPath('videos'), `${safeName}.mp4`)
    const result = await dialog.showSaveDialog(win, {
      title: 'Save SingComfy Recording',
      defaultPath,
      filters: [{ name: 'MP4 Video', extensions: ['mp4'] }],
    })
    if (result.canceled || !result.filePath) return { canceled: true }
    if (writing.has(result.filePath) || [...destinations.values()].includes(result.filePath)) {
      return { canceled: false, error: 'Another recording is being saved here. Choose a different name.' }
    }
    const saveId = nextSaveId++
    destinations.set(saveId, result.filePath)
    return { canceled: false, saveId }
  })
  handle('recorder:finishSave', async (saveId, data) => {
    if (typeof saveId !== 'number') throw new Error('Invalid save ID.')
    const filePath = destinations.get(saveId)
    if (!filePath) throw new Error('Unknown recording destination.')
    destinations.delete(saveId)
    writing.add(filePath)
    try {
      if (data === null) return { canceled: true }
      if (!(data instanceof Uint8Array) || !data.byteLength) throw new Error('Recording data is empty.')
      await writeFile(filePath, Buffer.from(data.buffer, data.byteOffset, data.byteLength))
      store.addSavedRecording(filePath, basename(filePath, extname(filePath)), data.byteLength)
      broadcast()
      return { canceled: false, filePath }
    } catch (error) {
      return { canceled: false, error: error instanceof Error ? error.message : 'Could not save file.' }
    } finally {
      writing.delete(filePath)
    }
  })
  handle('recorder:reveal', (filePath) => {
    if (typeof filePath === 'string' && filePath.length > 0 && existsSync(filePath)) {
      shell.showItemInFolder(filePath)
    }
  })
  handle('recorder:deleteRecording', async (filePath) => {
    if (typeof filePath !== 'string' || !filePath) return false
    const known = state.savedRecordings.some((r) => r.filePath === filePath)
    if (!known) return false
    try {
      if (existsSync(filePath)) {
        try {
          await shell.trashItem(filePath)
        } catch {
          await unlink(filePath)
        }
      }
      store.removeSavedRecording(filePath)
      broadcast()
      return true
    } catch {
      return false
    }
  })
  handle('recorder:playRecording', async (filePath) => {
    if (typeof filePath !== 'string' || !filePath || !existsSync(filePath)) {
      toast('Recording file was moved or deleted.', 'warning')
      return
    }
    const revision = playbackRevision
    const tracks = await withDialogFeedback(() => library.ingestPaths([filePath]), 'Could not open recording.')
    if (tracks?.length) playFirstOpened(tracks, revision)
  })

  // Offline AI Stems
  handle('stems:list', () => stems.list())
  handle('stems:getModelStatus', () => stems.getModelStatus())
  handle('stems:downloadModel', () => stems.downloadModel())
  handle('stems:cancelModelDownload', () => stems.cancelModelDownload())
  handle('stems:saveStem', async (trackId, data, meta) => {
    if (typeof trackId !== 'string' || !(data instanceof Uint8Array) || !meta || typeof meta !== 'object') {
      throw new Error('Invalid stem payload')
    }
    const m = meta as { codec: 'aac' | 'opus'; sampleRate: number; primingSamples: number; durationSec: number }
    return stems.saveStem(trackId, data, m)
  })
  handle('stems:exportStem', async (trackId, suggestedName) => {
    if (typeof trackId !== 'string') return { canceled: false, error: 'Invalid track ID' }
    return stems.exportStem(win, trackId, typeof suggestedName === 'string' ? suggestedName : 'instrumental')
  })
  handle('stems:deleteStem', async (trackId) => {
    if (typeof trackId !== 'string') return false
    return stems.deleteStem(trackId)
  })

  // Offline / Local Lyrics
  handle('lyrics:load', async (trackId) => {
    if (typeof trackId !== 'string') return null
    const track = library.getTracks().find((t) => t.id === trackId)
    return lyrics.load(trackId, track?.filePath)
  })
  handle('lyrics:save', async (trackId, rawText, offsetSec) => {
    if (typeof trackId !== 'string' || typeof rawText !== 'string') throw new Error('Invalid lyrics payload')
    return lyrics.save(trackId, rawText, typeof offsetSec === 'number' ? offsetSec : undefined)
  })
  handle('lyrics:setOffset', async (trackId, offsetSec) => {
    if (typeof trackId !== 'string' || typeof offsetSec !== 'number') return
    await lyrics.setOffset(trackId, offsetSec)
  })
  handle('lyrics:importFile', async (trackId) => {
    if (typeof trackId !== 'string') return null
    return lyrics.importFile(win, trackId)
  })
  handle('lyrics:fetchLrclib', async (trackId, title, artist, durationSec) => {
    if (typeof trackId !== 'string') return null
    return lyrics.fetchLrclib(
      trackId,
      typeof title === 'string' ? title : '',
      typeof artist === 'string' ? artist : '',
      typeof durationSec === 'number' ? durationSec : 0,
    )
  })
  handle('lyrics:clear', async (trackId) => {
    if (typeof trackId !== 'string') return
    await lyrics.clear(trackId)
  })

  shutdown = async () => {
    clearTimeout(updateTimer)
    await updater.dispose()
    if (!win.isDestroyed()) saveBounds()
    clearTimeout(telemetryTimer)
    hotkeys.disable()
    updateSleepBlocker()
    try {
      try {
        browser.destroy()
      } finally {
        await library.close()
      }
    } finally {
      await store.flushNow()
    }
  }
  syncHotkeys()
  updateSleepBlocker()
  void withDialogFeedback(() => library.refreshWatchedFolders(), 'The watched folders could not be opened.')

  if (!httpsUrl(browserTelemetry.url)) navigate(QUICK_SITES[0].url)
  if (devUrl) await win.loadURL(devUrl)
  else await win.loadFile(rendererFile)
  if (store.startupWarning) toast(store.startupWarning, 'warning')
}

if (!app.requestSingleInstanceLock()) {
  app.quit()
} else {
  app.on('second-instance', () => {
    if (!mainWindow || mainWindow.isDestroyed()) return
    if (mainWindow.isMinimized()) mainWindow.restore()
    mainWindow.focus()
  })
  app.on('before-quit', (event) => {
    if (shutdownComplete || !shutdown) return
    event.preventDefault()
    if (quitting) return
    quitting = true
    void shutdown().catch((error) => console.error('Could not shut down SingComfy', error)).finally(() => {
      shutdownComplete = true
      app.quit()
    })
  })
  app.on('window-all-closed', () => app.quit())
  void app.whenReady().then(createStudio).catch((error) => {
    console.error('Could not start SingComfy', error)
    app.quit()
  })
}
