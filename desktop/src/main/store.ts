import { randomUUID } from 'node:crypto'
import { readFileSync, renameSync, statSync } from 'node:fs'
import { open, rename, unlink, writeFile } from 'node:fs/promises'
import { dirname, isAbsolute, join, resolve } from 'node:path'
import { setTimeout as delay } from 'node:timers/promises'
import { app, dialog, type BrowserWindow } from 'electron'
import { DEFAULT_FX, EQ_FREQS, EQ_PRESETS } from '../shared/constants'
import { cleanTitle, extractBookmarkIdentity, extractVideoKey, isHttpsUrl } from '../shared/songKey'
import type { AppSettings, EqPreset, FxParams, LocalBookmark, QueueItem, SavedRecording, SongFxMemory, WebBookmark } from '../shared/types'

const MAX_BOOKMARKS = 500
const MAX_MEMORIES = 1000
const MAX_SONGBOOK_BYTES = 8 * 1024 * 1024
const MAX_CUSTOM_EQ_PRESETS = 100
const WRITE_BACKOFF_MS = [60, 150, 300, 600]
const SHARING_ERRORS = new Set(['EPERM', 'EBUSY', 'EACCES'])
export const MAX_IMPORTED_FILES = 200
export const MAX_URL_LENGTH = 8192
export const MAX_TEXT_LENGTH = 512

export interface WindowBounds {
  x: number
  y: number
  width: number
  height: number
  maximized: boolean
}

interface PersistedState {
  fx: FxParams
  bookmarks: WebBookmark[]
  localBookmarks: LocalBookmark[]
  savedRecordings: SavedRecording[]
  memories: Record<string, SongFxMemory>
  queue: QueueItem[]
  importedFiles: string[]
  settings: AppSettings
  windowBounds?: WindowBounds
}

export function asRecord(value: unknown): Record<string, unknown> {
  return value !== null && typeof value === 'object' && !Array.isArray(value)
    ? value as Record<string, unknown>
    : {}
}

function num(value: unknown, fallback: number, min: number, max: number, step?: number): number {
  if (typeof value !== 'number' || !Number.isFinite(value)) return fallback
  const clamped = Math.max(min, Math.min(max, value))
  return step === undefined ? clamped : Number((Math.round(clamped / step) * step).toFixed(2))
}

function timestamp(value: unknown): number {
  return num(value, 0, 0, Number.MAX_SAFE_INTEGER)
}

function bool(value: unknown, fallback: boolean): boolean {
  return typeof value === 'boolean' ? value : fallback
}

export function sanitizeEqGains(value: unknown): number[] | null {
  if (!Array.isArray(value) || value.length !== EQ_FREQS.length) return null
  const gains = Array.from(value)
  if (!gains.every((band) => typeof band === 'number' && Number.isFinite(band))) return null
  return gains.map((band) => num(band, 0, -12, 12, 0.5))
}

export function sanitizeFx(value: unknown, base = DEFAULT_FX): FxParams {
  const fx = asRecord(value)
  return {
    pitchSemitones: num(fx.pitchSemitones, base.pitchSemitones, -12, 12, 0.5),
    tempo: num(fx.tempo, base.tempo, 0.5, 1.5, 0.05),
    vocalRemoval: num(fx.vocalRemoval, base.vocalRemoval, 0, 1),
    eqEnabled: bool(fx.eqEnabled, base.eqEnabled),
    eqGains: sanitizeEqGains(fx.eqGains) ?? [...base.eqGains],
    gainDb: num(fx.gainDb, base.gainDb, -6, 12, 1),
    balance: num(fx.balance, base.balance, -1, 1),
    pitchProfile: fx.pitchProfile === 'low' || fx.pitchProfile === 'clarity' ? fx.pitchProfile : base.pitchProfile,
    formantPreserve: bool(fx.formantPreserve, base.formantPreserve),
    masterBypass: bool(fx.masterBypass, base.masterBypass),
  }
}

export function httpsUrl(value: unknown): string | null {
  if (typeof value !== 'string' || value.length > MAX_URL_LENGTH || !isHttpsUrl(value)) return null
  const url = new URL(value).href
  return url.length <= MAX_URL_LENGTH ? url : null
}

export function isSongKey(value: unknown): value is string {
  return typeof value === 'string' && value.length <= MAX_URL_LENGTH && /^(yt|web|local):\S/.test(value)
}

export function pathKey(path: string): string {
  return process.platform === 'win32' ? path.toLowerCase() : path
}

export function sanitizePaths(value: unknown): string[] {
  if (!Array.isArray(value)) return []
  const paths = new Map<string, string>()
  for (const entry of value) {
    if (typeof entry !== 'string' || entry.length > 32767 || !isAbsolute(entry) || entry.includes('\0')) continue
    const path = resolve(entry)
    paths.set(pathKey(path), path)
  }
  return [...paths.values()]
}

export function sanitizeEqPreset(value: unknown): EqPreset | null {
  const preset = asRecord(value)
  const name = typeof preset.name === 'string' && preset.name.length <= MAX_TEXT_LENGTH ? preset.name.trim() : ''
  const gains = sanitizeEqGains(preset.gains)
  if (!name || !gains || EQ_PRESETS.some((entry) => entry.name.toLowerCase() === name.toLowerCase())) return null
  return { name, gains, custom: true }
}

function sanitizePresets(value: unknown): EqPreset[] {
  if (!Array.isArray(value)) return []
  const presets = new Map<string, EqPreset>()
  for (const entry of value.slice(-MAX_CUSTOM_EQ_PRESETS)) {
    const preset = sanitizeEqPreset(entry)
    if (preset) presets.set(preset.name.toLowerCase(), preset)
  }
  return [...presets.values()].slice(-MAX_CUSTOM_EQ_PRESETS)
}

function sanitizeSettings(value: unknown, defaults: AppSettings): AppSettings {
  const settings = asRecord(value)
  return {
    outputDeviceId: typeof settings.outputDeviceId === 'string' && settings.outputDeviceId.length <= MAX_TEXT_LENGTH
      ? settings.outputDeviceId : defaults.outputDeviceId,
    outputDeviceLabel: typeof settings.outputDeviceLabel === 'string' && settings.outputDeviceLabel.length <= MAX_TEXT_LENGTH
      ? settings.outputDeviceLabel : defaults.outputDeviceLabel,
    globalHotkeysEnabled: bool(settings.globalHotkeysEnabled, defaults.globalHotkeysEnabled),
    watchedFolders: defaults.watchedFolders,
    dockOpen: bool(settings.dockOpen, defaults.dockOpen),
    customEqPresets: Array.isArray(settings.customEqPresets) ? sanitizePresets(settings.customEqPresets) : defaults.customEqPresets,
  }
}

function parseBookmark(value: unknown, strict = false): WebBookmark | null {
  const item = asRecord(value)
  const url = httpsUrl(item.url ?? item.u)
  if (!url) return null
  const rawTitle = item.title ?? item.t
  const savedKey = item.videoKey ?? item.k
  const savedAt = item.savedAt ?? item.ts
  if (strict && (typeof rawTitle !== 'string' || rawTitle.length > MAX_TEXT_LENGTH ||
      (savedKey != null && !isSongKey(savedKey)) ||
      (savedAt !== undefined && (typeof savedAt !== 'number' || !Number.isFinite(savedAt) || savedAt < 0)))) return null
  const videoKey = extractVideoKey(url) ?? savedKey
  return {
    url,
    title: (typeof rawTitle === 'string' && cleanTitle(rawTitle.slice(0, MAX_TEXT_LENGTH))) ||
      new URL(url).hostname.slice(0, MAX_TEXT_LENGTH),
    videoKey: isSongKey(videoKey) ? videoKey : null,
    savedAt: timestamp(savedAt),
  }
}

function cappedBookmarks(bookmarks: WebBookmark[]): WebBookmark[] {
  const keys = new Set<string>()
  return bookmarks.sort((a, b) => b.savedAt - a.savedAt).filter(({ url }) => {
    const key = extractBookmarkIdentity(url)
    if (!key || keys.has(key)) return false
    keys.add(key)
    return true
  }).slice(0, MAX_BOOKMARKS)
}

function parseLocalBookmark(value: unknown): LocalBookmark | null {
  const item = asRecord(value)
  if (typeof item.trackId !== 'string' || !/^local:[\da-f]{16}$/.test(item.trackId)) return null
  const title = typeof item.title === 'string' && item.title.trim() ? item.title.trim().slice(0, MAX_TEXT_LENGTH) : item.trackId
  const artist = typeof item.artist === 'string' ? item.artist.trim().slice(0, MAX_TEXT_LENGTH) : ''
  return {
    trackId: item.trackId,
    title,
    artist,
    isVideo: item.isVideo === true,
    savedAt: timestamp(item.savedAt),
  }
}

function cappedLocalBookmarks(items: LocalBookmark[]): LocalBookmark[] {
  const seen = new Set<string>()
  return items.sort((a, b) => b.savedAt - a.savedAt).filter((b) => {
    if (seen.has(b.trackId)) return false
    seen.add(b.trackId)
    return true
  }).slice(0, MAX_BOOKMARKS)
}

function parseSavedRecording(value: unknown): SavedRecording | null {
  const item = asRecord(value)
  if (typeof item.filePath !== 'string' || !isAbsolute(item.filePath) || item.filePath.includes('\0')) return null
  const id = typeof item.id === 'string' && item.id ? item.id.slice(0, 64) : randomUUID()
  const title = typeof item.title === 'string' && item.title.trim() ? item.title.trim().slice(0, MAX_TEXT_LENGTH) : item.filePath
  return {
    id,
    filePath: resolve(item.filePath),
    title,
    sizeBytes: num(item.sizeBytes, 0, 0, Number.MAX_SAFE_INTEGER),
    savedAt: timestamp(item.savedAt),
  }
}

function cappedRecordings(items: SavedRecording[]): SavedRecording[] {
  const seen = new Set<string>()
  return items.sort((a, b) => b.savedAt - a.savedAt).filter((r) => {
    const k = pathKey(r.filePath)
    if (seen.has(k)) return false
    seen.add(k)
    return true
  }).slice(0, MAX_BOOKMARKS)
}

function nonDefaultMemory(value: unknown, updatedAt: number): SongFxMemory | null {
  const memory = asRecord(value)
  const { pitchSemitones, tempo, vocalRemoval } = sanitizeFx({
    pitchSemitones: memory.pitchSemitones ?? memory.p,
    tempo: memory.tempo ?? memory.t,
    vocalRemoval: memory.vocalRemoval ?? memory.v,
  })
  if (pitchSemitones === 0 && tempo === 1 && vocalRemoval === 0) return null
  return { pitchSemitones, tempo, vocalRemoval, updatedAt }
}

function rawMemoryEntries(value: unknown): [unknown, unknown][] {
  return Array.isArray(value)
    ? value.map((entry) => [asRecord(entry).k, entry])
    : Object.entries(asRecord(value))
}

function memoryEntries(entries: [unknown, unknown][], strict = false): [string, SongFxMemory][] {
  const memories: [string, SongFxMemory][] = []
  for (const [key, entry] of entries) {
    if (!isSongKey(key)) continue
    const item = asRecord(entry)
    const updatedAt = item.updatedAt ?? item.u
    if (strict && (![item.pitchSemitones ?? item.p, item.tempo ?? item.t, item.vocalRemoval ?? item.v]
      .every((field) => typeof field === 'number' && Number.isFinite(field)) ||
      (updatedAt !== undefined && (typeof updatedAt !== 'number' || !Number.isFinite(updatedAt) || updatedAt < 0)))) continue
    const memory = nonDefaultMemory(item, Math.min(Date.now(), timestamp(updatedAt)))
    if (memory) memories.push([key, memory])
  }
  return memories
}

function cappedMemories(entries: [string, SongFxMemory][]): Record<string, SongFxMemory> {
  const sorted = entries.sort((a, b) => b[1].updatedAt - a[1].updatedAt)
  const result: Record<string, SongFxMemory> = Object.create(null)
  let remaining = MAX_MEMORIES
  for (const [key, memory] of sorted) {
    if (result[key]) continue
    result[key] = memory
    if (--remaining === 0) break
  }
  return result
}

export function songbookTrimMessage(count: number): string {
  return `Trimmed ${count} oldest Songbook ${count === 1 ? 'entry' : 'entries'} to fit the 8 MiB backup limit.`
}

function fitSongbook(bookmarks: WebBookmark[], memories: Record<string, SongFxMemory>, customEqPresets: EqPreset[]) {
  const serialize = () => JSON.stringify({ version: 1, bookmarks, memories, customEqPresets })
  let json = serialize()
  let bytes = Buffer.byteLength(json, 'utf8')
  let trimmed = 0
  if (bytes > MAX_SONGBOOK_BYTES) {
    const oldestMemories = Object.entries(memories).sort(([, a], [, b]) => a.updatedAt - b.updatedAt)
    let remaining = oldestMemories.length
    for (const [key, memory] of oldestMemories) {
      if (bytes <= MAX_SONGBOOK_BYTES) break
      // The single-entry object includes two braces. Removing a non-final entry also removes a comma.
      bytes -= Buffer.byteLength(JSON.stringify({ [key]: memory }), 'utf8') - 2 + Number(--remaining > 0)
      delete memories[key]
      trimmed++
    }
    if (bytes > MAX_SONGBOOK_BYTES) {
      const oldestBookmarks = bookmarks.slice().reverse().sort((a, b) => a.savedAt - b.savedAt)
      const removed = new Set<WebBookmark>()
      for (const bookmark of oldestBookmarks) {
        if (bytes <= MAX_SONGBOOK_BYTES) break
        removed.add(bookmark)
        bytes -= Buffer.byteLength(JSON.stringify(bookmark), 'utf8') + Number(removed.size < bookmarks.length)
      }
      bookmarks = bookmarks.filter((bookmark) => !removed.has(bookmark))
      trimmed += removed.size
    }
    json = serialize()
  }
  if (Buffer.byteLength(json, 'utf8') > MAX_SONGBOOK_BYTES) {
    throw new Error('The Songbook backup exceeds the 8 MiB limit.')
  }
  return { bookmarks, memories, json, trimmed }
}

export function sanitizeQueueItem(value: unknown): Omit<QueueItem, 'uid' | 'addedAt'> | null {
  const item = asRecord(value)
  const singer = typeof item.singer === 'string' ? item.singer.slice(0, MAX_TEXT_LENGTH).trim() : undefined
  const title = typeof item.title === 'string' ? item.title.slice(0, MAX_TEXT_LENGTH).trim() : ''
  const subtitle = typeof item.subtitle === 'string' ? item.subtitle.slice(0, MAX_TEXT_LENGTH).trim() : ''
  if (item.kind === 'web') {
    const url = httpsUrl(item.url)
    if (!url) return null
    const videoKey = extractVideoKey(url) ?? (isSongKey(item.videoKey) ? item.videoKey : null)
    return { kind: 'web', url, title: title || url, subtitle, videoKey, singer }
  }
  if (item.kind === 'local' && typeof item.trackId === 'string' && /^local:[\da-f]{16}$/.test(item.trackId)) {
    return { kind: 'local', trackId: item.trackId, title: title || item.trackId, subtitle, singer }
  }
  return null
}

function normalizeQueue(value: unknown): QueueItem[] {
  if (!Array.isArray(value)) return []
  const queue: QueueItem[] = []
  const ids = new Set<string>()
  for (const entry of value) {
    const item = sanitizeQueueItem(entry)
    const { uid, addedAt } = asRecord(entry)
    if (!item || typeof uid !== 'string' || !uid || ids.has(uid)) continue
    ids.add(uid)
    queue.push({ ...item, uid, addedAt: timestamp(addedAt) })
  }
  return queue
}

function normalizeBounds(value: unknown): WindowBounds | undefined {
  const { x, y, width, height, maximized } = asRecord(value)
  if (typeof x !== 'number' || !Number.isSafeInteger(x) ||
      typeof y !== 'number' || !Number.isSafeInteger(y) ||
      typeof width !== 'number' || !Number.isSafeInteger(width) ||
      typeof height !== 'number' || !Number.isSafeInteger(height)) return undefined
  if (Math.max(Math.abs(x), Math.abs(y), width, height) > 0x7fffffff || width <= 0 || height <= 0) return undefined
  return { x, y, width, height, maximized: maximized === true }
}

function readState(file: string): { saved: Record<string, unknown>; warning?: string; readOnly?: boolean } {
  let source: string
  try {
    source = readFileSync(file, 'utf8')
  } catch (error) {
    if ((error as NodeJS.ErrnoException).code === 'ENOENT') return { saved: {} }
    console.error('Could not read SingComfy state', error)
    return { saved: {}, warning: 'SingComfy could not read its state file. Changes will only last for this session.', readOnly: true }
  }
  try {
    const saved: unknown = JSON.parse(source)
    if (saved === null || typeof saved !== 'object' || Array.isArray(saved)) throw new Error('Invalid state object')
    return { saved: asRecord(saved) }
  } catch (error) {
    console.error('Invalid SingComfy state', error)
    const backup = `singcomfy-state.corrupt-${Date.now()}.json`
    try {
      renameSync(file, join(dirname(file), backup))
      return { saved: {}, warning: `SingComfy moved its damaged state to ${backup} and loaded defaults.` }
    } catch (renameError) {
      console.error('Could not preserve damaged SingComfy state', renameError)
      return { saved: {}, warning: 'SingComfy could not back up its damaged state. Changes will only last for this session.', readOnly: true }
    }
  }
}

async function retrySharingError(operation: () => Promise<void>): Promise<void> {
  for (let attempt = 0; ; attempt++) {
    try {
      await operation()
      return
    } catch (error) {
      const retryIn = WRITE_BACKOFF_MS[attempt]
      if (retryIn === undefined || process.platform !== 'win32' ||
          !SHARING_ERRORS.has((error as NodeJS.ErrnoException).code ?? '')) throw error
      await delay(retryIn)
    }
  }
}

async function readBackup(filePath: string): Promise<unknown> {
  const file = await open(filePath, 'r')
  try {
    const info = await file.stat()
    if (!info.isFile()) throw new Error('Select a regular Songbook backup file.')
    if (info.size > MAX_SONGBOOK_BYTES) throw new Error('Songbook backups must be 8 MiB or smaller.')
    const buffer = Buffer.alloc(MAX_SONGBOOK_BYTES + 1)
    let length = 0
    while (length < buffer.length) {
      const { bytesRead } = await file.read(buffer, length, buffer.length - length, length)
      if (!bytesRead) break
      length += bytesRead
    }
    if (length > MAX_SONGBOOK_BYTES) throw new Error('Songbook backups must be 8 MiB or smaller.')
    try {
      return JSON.parse(buffer.toString('utf8', 0, length))
    } catch {
      throw new Error('The Songbook backup contains invalid JSON.')
    }
  } finally {
    await file.close()
  }
}

function isDirectory(path: string): boolean {
  try {
    return statSync(path).isDirectory()
  } catch {
    return false
  }
}

function safeAppPath(name: 'home' | 'music' | 'videos'): string | null {
  try {
    return app.getPath(name)
  } catch {
    return null
  }
}

function defaultWatchedFolders(): string[] {
  const home = safeAppPath('home')
  const homeKey = home ? pathKey(resolve(home)) : null
  const candidates = [safeAppPath('music'), safeAppPath('videos')].filter((p): p is string => Boolean(p))
  return sanitizePaths(candidates).filter((folder) => {
    const key = pathKey(folder)
    return key !== homeKey && key !== '/' && isDirectory(folder)
  })
}

export class StateStore {
  private readonly file = join(app.getPath('userData'), 'singcomfy-state.json')
  private readonly readOnly: boolean
  private timer: ReturnType<typeof setTimeout> | undefined
  private writing: Promise<void> | undefined
  private dirty = false
  private lastMemoryUse = 0
  readonly state: PersistedState
  readonly startupWarning: string | undefined

  constructor() {
    const { saved, warning, readOnly } = readState(this.file)
    this.readOnly = readOnly === true
    const savedSettings = asRecord(saved.settings)
    const watchedFolders = Array.isArray(savedSettings.watchedFolders) ? sanitizePaths(savedSettings.watchedFolders) :
      defaultWatchedFolders()
    this.state = {
      fx: sanitizeFx(saved.fx),
      bookmarks: cappedBookmarks(Array.isArray(saved.bookmarks)
        ? saved.bookmarks.map((item) => parseBookmark(item)).filter((item) => item !== null) : []),
      localBookmarks: cappedLocalBookmarks(Array.isArray(saved.localBookmarks)
        ? saved.localBookmarks.map((item) => parseLocalBookmark(item)).filter((item) => item !== null) : []),
      savedRecordings: cappedRecordings(Array.isArray(saved.savedRecordings)
        ? saved.savedRecordings.map((item) => parseSavedRecording(item)).filter((item) => item !== null) : []),
      memories: cappedMemories(memoryEntries(rawMemoryEntries(saved.memories))),
      queue: normalizeQueue(saved.queue),
      importedFiles: sanitizePaths(saved.importedFiles).slice(-MAX_IMPORTED_FILES),
      settings: sanitizeSettings(savedSettings, {
        outputDeviceId: '',
        outputDeviceLabel: 'System Default Output',
        globalHotkeysEnabled: true,
        watchedFolders,
        dockOpen: true,
        customEqPresets: [],
      }),
      windowBounds: normalizeBounds(saved.windowBounds),
    }
    const trimmed = this.fitSongbook().trimmed
    this.startupWarning = [warning, trimmed ? songbookTrimMessage(trimmed) : undefined].filter(Boolean).join(' ') || undefined
    if (trimmed) this.save()
  }

  private fitSongbook() {
    const result = fitSongbook(this.state.bookmarks, this.state.memories, this.state.settings.customEqPresets)
    this.state.bookmarks = result.bookmarks
    return result
  }

  save(): void {
    if (this.readOnly) return
    this.dirty = true
    this.timer ??= setTimeout(() => {
      void this.flushNow().catch((error) => console.error('Could not save SingComfy state', error))
    }, 175)
  }

  async flushNow(): Promise<void> {
    clearTimeout(this.timer)
    this.timer = undefined
    while (this.writing || this.dirty) {
      this.writing ??= this.writePending().finally(() => { this.writing = undefined })
      await this.writing
    }
  }

  private async writePending(): Promise<void> {
    while (this.dirty) {
      this.dirty = false
      const temp = `${this.file}.${randomUUID()}.tmp`
      try {
        const json = JSON.stringify(this.state)
        await retrySharingError(() => writeFile(temp, json, { encoding: 'utf8', flush: true }))
        await retrySharingError(() => rename(temp, this.file))
      } catch (error) {
        this.dirty = true
        await unlink(temp).catch(() => undefined)
        throw error
      }
    }
  }

  updateSettings(value: unknown): void {
    const previousPresets = this.state.settings.customEqPresets
    this.state.settings = sanitizeSettings(value, this.state.settings)
    if (this.state.settings.customEqPresets !== previousPresets) this.fitSongbook()
    this.save()
  }

  setWatchedFolders(paths: string[]): void {
    this.state.settings = { ...this.state.settings, watchedFolders: sanitizePaths(paths) }
    this.save()
  }

  rememberImportedFiles(paths: string[]): void {
    if (!paths.length) return
    const recent = new Set(paths.map(pathKey))
    this.state.importedFiles = sanitizePaths([
      ...this.state.importedFiles.filter((path) => !recent.has(pathKey(path))), ...paths,
    ]).slice(-MAX_IMPORTED_FILES)
    this.save()
  }

  remapLocalTrackIds(replacements: Map<string, string>): void {
    let changed = false
    for (const item of this.state.queue) {
      const nextId = item.kind === 'local' && item.trackId ? replacements.get(item.trackId) : undefined
      if (!nextId) continue
      item.trackId = nextId
      changed = true
    }
    for (const [previousId, nextId] of replacements) {
      const memory = this.state.memories[previousId]
      if (!memory) continue
      this.state.memories[nextId] ??= memory
      delete this.state.memories[previousId]
      changed = true
    }
    if (changed) this.save()
  }

  toggleBookmark(url: string, title: string): void {
    const key = extractBookmarkIdentity(url)
    if (!key) return
    if (this.state.bookmarks.some((bookmark) => extractBookmarkIdentity(bookmark.url) === key)) {
      this.removeBookmark(url)
      return
    }
    const bookmark = parseBookmark({ url, title, savedAt: Date.now() })
    if (!bookmark) return
    this.state.bookmarks.unshift(bookmark)
    this.state.bookmarks = this.state.bookmarks.slice(0, MAX_BOOKMARKS)
    this.fitSongbook()
    this.save()
  }

  removeBookmark(url: string): void {
    const key = extractBookmarkIdentity(url)
    this.state.bookmarks = this.state.bookmarks.filter((bookmark) => extractBookmarkIdentity(bookmark.url) !== key)
    this.save()
  }

  toggleLocalBookmark(trackId: string, title: string, artist: string, isVideo: boolean): void {
    if (!/^local:[\da-f]{16}$/.test(trackId)) return
    if (this.state.localBookmarks.some((b) => b.trackId === trackId)) {
      this.removeLocalBookmark(trackId)
      return
    }
    const item = parseLocalBookmark({ trackId, title, artist, isVideo, savedAt: Date.now() })
    if (!item) return
    this.state.localBookmarks = cappedLocalBookmarks([item, ...this.state.localBookmarks])
    this.save()
  }

  removeLocalBookmark(trackId: string): void {
    this.state.localBookmarks = this.state.localBookmarks.filter((b) => b.trackId !== trackId)
    this.save()
  }

  addSavedRecording(filePath: string, title: string, sizeBytes: number): void {
    const item = parseSavedRecording({ id: randomUUID(), filePath, title, sizeBytes, savedAt: Date.now() })
    if (!item) return
    this.state.savedRecordings = cappedRecordings([item, ...this.state.savedRecordings])
    this.save()
  }

  removeSavedRecording(filePath: string): void {
    const key = pathKey(resolve(filePath))
    this.state.savedRecordings = this.state.savedRecordings.filter((r) => pathKey(r.filePath) !== key)
    this.save()
  }

  saveMemory(key: string, value: unknown, touch = false): boolean {
    const usedAt = Math.max(Date.now(), this.lastMemoryUse + 1)
    const memory = nonDefaultMemory(value, usedAt)
    if (!memory) return this.clearMemory(key)
    const memories = this.state.memories
    const previous = memories[key]
    const same = previous && previous.pitchSemitones === memory.pitchSemitones &&
      previous.tempo === memory.tempo && previous.vocalRemoval === memory.vocalRemoval
    if (same && !touch) return false
    this.lastMemoryUse = usedAt
    delete memories[key]
    if (Object.keys(memories).length >= MAX_MEMORIES) {
      this.state.memories = cappedMemories([[key, memory], ...Object.entries(memories)])
    } else {
      memories[key] = memory
    }
    this.fitSongbook()
    this.save()
    return !same
  }

  restoreMemory(key: string): SongFxMemory | null {
    const memory = this.state.memories[key]
    if (!memory) return null
    this.saveMemory(key, memory, true)
    return this.state.memories[key]
  }

  clearMemory(key: string): boolean {
    if (!Object.hasOwn(this.state.memories, key)) return false
    delete this.state.memories[key]
    this.save()
    return true
  }

  saveCustomEq(preset: EqPreset): void {
    const remaining = this.state.settings.customEqPresets.filter((item) => item.name.toLowerCase() !== preset.name.toLowerCase())
    this.updateSettings({ customEqPresets: [...remaining, preset] })
  }

  deleteCustomEq(name: string): void {
    this.updateSettings({
      customEqPresets: this.state.settings.customEqPresets.filter((preset) => preset.name.toLowerCase() !== name.toLowerCase()),
    })
  }

  addToQueue(item: Omit<QueueItem, 'uid' | 'addedAt'>): void {
    this.state.queue.push({ ...item, uid: randomUUID(), addedAt: Date.now() })
    this.save()
  }

  async exportJson(win: BrowserWindow): Promise<{ trimmed: number } | null> {
    const { canceled, filePath } = await dialog.showSaveDialog(win, {
      title: 'Export SingComfy Songbook',
      defaultPath: 'singcomfy-songbook.json',
      filters: [{ name: 'JSON', extensions: ['json'] }],
    })
    if (canceled || !filePath) return null
    const { json, trimmed } = this.fitSongbook()
    if (trimmed) this.save()
    await writeFile(filePath, json, 'utf8')
    return { trimmed }
  }

  async importJson(win: BrowserWindow): Promise<{ accepted: number; skipped: number } | null> {
    const { canceled, filePaths } = await dialog.showOpenDialog(win, {
      title: 'Import SingComfy Songbook',
      properties: ['openFile'],
      filters: [{ name: 'JSON', extensions: ['json'] }],
    })
    if (canceled || !filePaths[0]) return null
    const backup = asRecord(await readBackup(filePaths[0]))
    const { bookmarks, memories, customEqPresets } = backup
    if ([bookmarks, memories, customEqPresets].every((section) => section === undefined) ||
        (bookmarks !== undefined && !Array.isArray(bookmarks)) ||
        (memories !== undefined && (memories === null || typeof memories !== 'object')) ||
        (customEqPresets !== undefined && !Array.isArray(customEqPresets))) {
      throw new Error('The file is not a valid SingComfy Songbook backup.')
    }
    const incomingMemories = rawMemoryEntries(memories)
    const total = (bookmarks?.length ?? 0) + incomingMemories.length + (customEqPresets?.length ?? 0)
    const validBookmarks = (bookmarks ?? []).map((item) => parseBookmark(item, true)).filter((item) => item !== null)
    const validMemories = memoryEntries(incomingMemories, true)
    const validPresets = (customEqPresets ?? []).map(sanitizeEqPreset).filter((item) => item !== null)
    if (total && !validBookmarks.length && !validMemories.length && !validPresets.length) {
      throw new Error('The Songbook backup contains no valid entries.')
    }

    const nextBookmarks = cappedBookmarks([...this.state.bookmarks, ...validBookmarks])
    const nextMemories = cappedMemories([...Object.entries(this.state.memories), ...validMemories])
    const presets = new Map(this.state.settings.customEqPresets.map((preset) => [preset.name.toLowerCase(), preset]))
    for (const preset of validPresets) presets.set(preset.name.toLowerCase(), preset)
    const nextPresets = [...presets.values()].slice(-MAX_CUSTOM_EQ_PRESETS)
    const fitted = fitSongbook(nextBookmarks, nextMemories, nextPresets)
    const accepted = validBookmarks.filter((item) => fitted.bookmarks.includes(item)).length +
      validMemories.filter(([key, item]) => fitted.memories[key] === item).length +
      validPresets.filter((item) => nextPresets.includes(item)).length
    this.state.bookmarks = fitted.bookmarks
    this.state.memories = fitted.memories
    this.state.settings = { ...this.state.settings, customEqPresets: nextPresets }
    this.save()
    return { accepted, skipped: total - accepted }
  }
}
