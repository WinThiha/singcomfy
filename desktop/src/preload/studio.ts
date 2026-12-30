import { contextBridge, ipcRenderer, webUtils, type IpcRendererEvent } from 'electron'
import type { TransportHotkey } from '../main/hotkeys'
import type { AppStateSnapshot, BrowserTelemetryUpdate, RecorderAudioChunk, RecorderVideoRect, SingComfyApi, StemModelStatus, UpdateState } from '../shared/types'

function invoke<T = void>(channel: string, ...args: unknown[]): Promise<T> {
  return ipcRenderer.invoke('singcomfy:' + channel, ...args)
}

const stateListeners = new Set<(state: AppStateSnapshot) => void>()
const telemetryListeners = new Set<(update: BrowserTelemetryUpdate) => void>()
let latestState: AppStateSnapshot | undefined
let latestTelemetry: BrowserTelemetryUpdate | undefined
let stateRevision = 0

ipcRenderer.on('singcomfy:state', (_event: IpcRendererEvent, state: AppStateSnapshot) => {
  stateRevision++
  latestTelemetry = undefined
  latestState = state
  for (const listener of stateListeners) listener(state)
})
ipcRenderer.on('singcomfy:telemetry', (_event: IpcRendererEvent, { browser, loop }: BrowserTelemetryUpdate) => {
  const update = { browser, loop }
  latestTelemetry = update
  for (const listener of telemetryListeners) listener(update)
})

const api: SingComfyApi = {
  async getState() {
    const revision = stateRevision
    const telemetry = latestTelemetry
    const snapshot = await invoke<AppStateSnapshot>('getState')
    const current = revision !== stateRevision && latestState ? latestState : snapshot
    return latestTelemetry && telemetry !== latestTelemetry ? { ...current, ...latestTelemetry } : current
  },
  onStateChanged(cb) {
    stateListeners.add(cb)
    return () => { stateListeners.delete(cb) }
  },
  onTelemetryChanged(cb) {
    telemetryListeners.add(cb)
    return () => { telemetryListeners.delete(cb) }
  },
  updater: {
    getState: () => invoke('updater:getState'),
    onStateChanged(cb) {
      const listener = (_event: IpcRendererEvent, state: UpdateState): void => cb(state)
      ipcRenderer.on('singcomfy:updater:state', listener)
      return () => { ipcRenderer.removeListener('singcomfy:updater:state', listener) }
    },
    check: () => invoke('updater:check'),
    download: () => invoke('updater:download'),
    cancelDownload: () => invoke('updater:cancelDownload'),
    install: () => invoke('updater:install'),
    skip: () => invoke('updater:skip'),
    dismissBanner: () => invoke('updater:dismissBanner'),
    openReleasePage: () => invoke('updater:openReleasePage'),
  },
  fx: {
    update: (partial) => invoke('fx:update', partial),
    stepPitch: (delta) => invoke('fx:stepPitch', delta),
    resetAll: () => invoke('fx:resetAll'),
    saveCustomEq: (name, gains) => invoke('fx:saveCustomEq', name, gains),
    deleteCustomEq: (name) => invoke('fx:deleteCustomEq', name),
  },
  browser: {
    setVisible: (visible) => invoke('browser:setVisible', visible),
    setBounds: (bounds) => invoke('browser:setBounds', bounds),
    navigate: (query, suffix) => invoke('browser:navigate', query, suffix),
    goBack: () => invoke('browser:goBack'),
    goForward: () => invoke('browser:goForward'),
    reload: () => invoke('browser:reload'),
    setLoopA: (sec) => invoke('browser:setLoopA', sec),
    setLoopB: (sec) => invoke('browser:setLoopB', sec),
    clearLoop: () => invoke('browser:clearLoop'),
    seek: (sec) => invoke('browser:seek', sec),
    togglePlay: () => invoke('browser:togglePlay'),
    pauseAll: () => invoke('browser:pauseAll'),
    dismissRestoredHint: () => invoke('browser:dismissRestoredHint'),
    reloadAfterCrash: () => invoke('browser:reloadAfterCrash'),
    setOutputDevice: (deviceId, label) => invoke('browser:setOutputDevice', deviceId, label),
  },
  songbook: {
    toggleBookmark: (url, title) => invoke('songbook:toggleBookmark', url, title),
    removeBookmark: (url) => invoke('songbook:removeBookmark', url),
    toggleLocalBookmark: (trackId, title, artist, isVideo) =>
      invoke('songbook:toggleLocalBookmark', trackId, title, artist, isVideo),
    removeLocalBookmark: (trackId) => invoke('songbook:removeLocalBookmark', trackId),
    activateLocalTrack: (trackId) => invoke('songbook:activateLocalTrack', trackId),
    saveSongMemory: (key, params) => invoke('songbook:saveSongMemory', key, params),
    restoreSongMemory: (key) => invoke('songbook:restoreSongMemory', key),
    clearMemory: (key) => invoke('songbook:clearMemory', key),
    exportJson: () => invoke('songbook:exportJson'),
    importJson: () => invoke('songbook:importJson'),
  },
  queue: {
    add: (item) => invoke('queue:add', item),
    remove: (uid) => invoke('queue:remove', uid),
    move: (uid, direction) => invoke('queue:move', uid, direction),
    playItem: (uid) => invoke('queue:playItem', uid),
    playNext: () => invoke('queue:playNext'),
    clear: () => invoke('queue:clear'),
  },
  library: {
    addWatchedFolder: () => invoke('library:addWatchedFolder'),
    removeWatchedFolder: (folder) => invoke('library:removeWatchedFolder', folder),
    rescan: () => invoke('library:rescan'),
    openFilesDialog: () => invoke('library:openFilesDialog'),
    openDirectLink: (url) => invoke('library:openDirectLink', url),
    ingestPaths: (paths) => invoke('library:ingestPaths', paths),
    consumePlayRequest: (seq) => invoke('library:consumePlayRequest', seq),
    getPathForFile: (file: File) => webUtils.getPathForFile(file),
  },
  window: {
    minimize: () => invoke('window:minimize'),
    maximize: () => invoke('window:maximize'),
    close: () => invoke('window:close'),
    setKeepAwake: (active) => invoke('window:setKeepAwake', active),
  },
  settings: {
    update: (partial) => invoke('settings:update', partial),
  },
  recorder: {
    startBrowserTap: () => invoke('recorder:startBrowserTap'),
    stopBrowserTap: () => invoke('recorder:stopBrowserTap'),
    onBrowserAudioChunk(cb) {
      const listener = (_event: IpcRendererEvent, chunk: RecorderAudioChunk): void => cb(chunk)
      ipcRenderer.on('singcomfy:recorder:browser-audio', listener)
      return () => { ipcRenderer.removeListener('singcomfy:recorder:browser-audio', listener) }
    },
    onBrowserVideoRect(cb) {
      const listener = (_event: IpcRendererEvent, rect: RecorderVideoRect | null): void => cb(rect)
      ipcRenderer.on('singcomfy:recorder:browser-rect', listener)
      return () => { ipcRenderer.removeListener('singcomfy:recorder:browser-rect', listener) }
    },
    setRecording: (active) => invoke('recorder:setRecording', active),
    chooseDestination: (name) => invoke('recorder:chooseDestination', name),
    finishSave: (id, data) => invoke('recorder:finishSave', id, data),
    revealFile: (filePath) => invoke('recorder:reveal', filePath),
    deleteRecording: (filePath) => invoke('recorder:deleteRecording', filePath),
    playRecording: (filePath) => invoke('recorder:playRecording', filePath),
  },
  stems: {
    list: () => invoke('stems:list'),
    getModelStatus: () => invoke('stems:getModelStatus'),
    downloadModel: () => invoke('stems:downloadModel'),
    cancelModelDownload: () => invoke('stems:cancelModelDownload'),
    onModelProgress(cb) {
      const listener = (_event: IpcRendererEvent, status: StemModelStatus): void => cb(status)
      ipcRenderer.on('singcomfy:stems:progress', listener)
      return () => { ipcRenderer.removeListener('singcomfy:stems:progress', listener) }
    },
    saveStem: (trackId, data, meta) => invoke('stems:saveStem', trackId, data, meta),
    exportStem: (trackId, suggestedName) => invoke('stems:exportStem', trackId, suggestedName),
    deleteStem: (trackId) => invoke('stems:deleteStem', trackId),
  },
  lyrics: {
    load: (trackId) => invoke('lyrics:load', trackId),
    save: (trackId, rawText, offsetSec) => invoke('lyrics:save', trackId, rawText, offsetSec),
    setOffset: (trackId, offsetSec) => invoke('lyrics:setOffset', trackId, offsetSec),
    importFile: (trackId) => invoke('lyrics:importFile', trackId),
    fetchLrclib: (trackId, title, artist, durationSec) => invoke('lyrics:fetchLrclib', trackId, title, artist, durationSec),
    clear: (trackId) => invoke('lyrics:clear', trackId),
  },
}

contextBridge.exposeInMainWorld('singcomfy', api)

// The renderer owns local transport and receives only the action, never an IPC event.
const studioWindow = globalThis as typeof globalThis & { dispatchEvent(event: Event): boolean }
ipcRenderer.on('singcomfy:local-transport', (_event, action: TransportHotkey | 'pause') => {
  studioWindow.dispatchEvent(new CustomEvent('singcomfy:local-transport', { detail: action }))
})
