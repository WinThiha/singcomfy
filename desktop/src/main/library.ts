import { createHash } from 'node:crypto'
import { lstat, open, readdir, realpath, stat } from 'node:fs/promises'
import { basename, dirname, extname, isAbsolute, join, normalize, relative, sep } from 'node:path'
import type { FSWatcher } from 'chokidar'
import { dialog, nativeImage, type BrowserWindow } from 'electron'
import type { IPicture } from 'music-metadata'
import { SUPPORTED_AUDIO_EXTS, SUPPORTED_VIDEO_EXTS } from '../shared/constants'
import type { LocalTrack } from '../shared/types'
import { replaceMediaTracks } from './protocol'
import { MAX_IMPORTED_FILES, pathKey, sanitizePaths, type StateStore } from './store'

const MEDIA_EXTENSIONS = [...SUPPORTED_AUDIO_EXTS, ...SUPPORTED_VIDEO_EXTS].map((ext) => ext.slice(1))
const SKIPPED_DIRECTORIES = new Set(['node_modules', 'system volume information', '$recycle.bin', 'lost+found'])
const COVER_MAX_BYTES = 120 * 1024

function ignoredName(name: string): boolean {
  return name.startsWith('.') || SKIPPED_DIRECTORIES.has(name.toLowerCase())
}

function supportedFile(filePath: string): boolean {
  const ext = extname(filePath).toLowerCase()
  return SUPPORTED_AUDIO_EXTS.has(ext) || SUPPORTED_VIDEO_EXTS.has(ext)
}

function coverDataUrl(picture: IPicture | undefined): string | undefined {
  if (!picture) return undefined
  const bytes = Buffer.from(picture.data)
  const image = nativeImage.createFromBuffer(bytes)
  if (image.isEmpty()) return undefined
  if ((picture.format === 'image/jpeg' || picture.format === 'image/png') &&
      4 * Math.ceil(bytes.length / 3) + 'data:image/jpeg;base64,'.length <= COVER_MAX_BYTES) {
    return `data:${picture.format};base64,${bytes.toString('base64')}`
  }

  const { width, height } = image.getSize()
  for (const maxEdge of [384, 256, 128]) {
    const scale = Math.min(1, maxEdge / Math.max(width, height))
    const resized = image.resize({
      width: Math.max(1, Math.round(width * scale)),
      height: Math.max(1, Math.round(height * scale)),
      quality: 'good',
    })
    const url = 'data:image/jpeg;base64,' + resized.toJPEG(75).toString('base64')
    if (url.length <= COVER_MAX_BYTES) return url
  }
}

async function trackIds(filePath: string, size: number): Promise<{ id: string; legacyId: string }> {
  const file = await open(filePath, 'r')
  try {
    const full = createHash('sha256')
    const legacy = createHash('sha256')
    let prefixRemaining = 8192
    for await (const chunk of file.createReadStream({ autoClose: false })) {
      full.update(chunk)
      if (prefixRemaining > 0) {
        const prefix = chunk.subarray(0, prefixRemaining)
        legacy.update(prefix)
        prefixRemaining -= prefix.length
      }
    }
    return {
      id: 'local:' + full.digest('hex').slice(0, 16),
      legacyId: 'local:' + legacy.update(String(size)).digest('hex').slice(0, 16),
    }
  } finally {
    await file.close()
  }
}

async function* mediaPaths(root: string, onRootError?: (error: unknown) => void): AsyncGenerator<string> {
  try {
    if (ignoredName(basename(root)) || pathKey(await realpath(root)) !== pathKey(root)) return
    for (const entry of await readdir(root, { withFileTypes: true })) {
      if (ignoredName(entry.name)) continue
      const path = join(root, entry.name)
      if (entry.isDirectory()) yield* mediaPaths(path)
      else if (entry.isFile() && supportedFile(path)) yield path
    }
  } catch (error) {
    onRootError?.(error)
  }
}

interface CachedTrack {
  modifiedAt: number
  changedAt: number
  legacyId: string
  track: LocalTrack
}

async function readTrack(filePath: string, previous?: CachedTrack): Promise<CachedTrack | undefined> {
  const file = await lstat(filePath)
  if (!file.isFile() || pathKey(await realpath(filePath)) !== pathKey(filePath)) return undefined
  if (previous && previous.track.sizeBytes === file.size &&
      previous.modifiedAt === file.mtimeMs && previous.changedAt === file.ctimeMs) return previous

  const { id, legacyId } = await trackIds(filePath, file.size)
  const extension = extname(filePath)
  const track: LocalTrack = {
    id,
    filePath,
    mediaUrl: 'singcomfy-media://track/' + encodeURIComponent(id),
    title: basename(filePath, extension),
    artist: '',
    durationSec: 0,
    isVideo: SUPPORTED_VIDEO_EXTS.has(extension.toLowerCase()),
    format: extension.slice(1).toLowerCase(),
    folder: dirname(filePath),
    sizeBytes: file.size,
    addedAt: previous?.track.addedAt ?? (file.birthtimeMs > 0 ? file.birthtimeMs : file.mtimeMs),
  }
  try {
    const { parseFile, selectCover } = await import('music-metadata')
    const { common, format } = await parseFile(filePath, { duration: true, skipCovers: false })
    track.title = common.title?.trim() || track.title
    track.artist = common.artist?.trim() || ''
    track.album = common.album?.trim() || undefined
    if (typeof format.duration === 'number' && Number.isFinite(format.duration) && format.duration > 0) {
      track.durationSec = format.duration
    }
    track.coverDataUrl = coverDataUrl(selectCover(common.picture) ?? undefined)
  } catch {
    // Some playable media files have missing or malformed metadata.
  }
  const current = await lstat(filePath)
  if (!current.isFile() || current.dev !== file.dev || current.ino !== file.ino || current.size !== file.size ||
      current.mtimeMs !== file.mtimeMs || current.ctimeMs !== file.ctimeMs) return undefined
  return { modifiedAt: file.mtimeMs, changedAt: file.ctimeMs, legacyId, track }
}

function isInside(root: string, path: string): boolean {
  const suffix = relative(root, path)
  return suffix !== '..' && !suffix.startsWith('..' + sep) && !isAbsolute(suffix)
}

export class LibraryIndexer {
  private cache = new Map<string, CachedTrack>()
  private tracks = new Map<string, LocalTrack>()
  private watcher: FSWatcher | undefined
  private watchRevision = 0
  private watchedPaths?: string[]
  private watchedRoots: string[] = []
  private finishWatchSetup?: () => void
  private pending: Promise<void> = Promise.resolve()
  private closed = false

  constructor(
    private readonly store: StateStore,
    private readonly onChanged: () => void,
    private readonly onWatchError: (error: unknown) => void,
  ) {}

  getTracks(): LocalTrack[] {
    return [...this.tracks.values()]
  }

  getTrack(id: string): LocalTrack | undefined {
    return this.tracks.get(id)
  }

  async refreshWatchedFolders(): Promise<void> {
    if (this.closed) return
    const folders = this.store.state.settings.watchedFolders
    const previous = this.watchedPaths
    if (previous && folders.length === previous.length &&
        folders.every((path, index) => pathKey(path) === pathKey(previous[index]))) return
    this.watchedPaths = [...folders]
    const revision = ++this.watchRevision
    this.finishWatchSetup?.()
    this.finishWatchSetup = undefined
    const oldWatcher = this.watcher
    this.watcher = undefined
    await oldWatcher?.close()
    if (this.closed || this.watchRevision !== revision) return

    const canonical = await Promise.all(folders.map((path) => realpath(path).catch(() => path)))
    if (this.closed || this.watchRevision !== revision) return
    this.watchedRoots = canonical.filter((path) => !ignoredName(basename(path)))
    if (this.watchedRoots.length) {
      const { watch } = await import('chokidar')
      if (this.closed || this.watchRevision !== revision) return
      const roots = new Set(this.watchedRoots.map(pathKey))
      const watcher = watch(this.watchedRoots, {
        ignoreInitial: true,
        followSymlinks: false,
        ignored: (path, stats) => !roots.has(pathKey(normalize(path))) &&
          (ignoredName(basename(path)) || Boolean(stats?.isFile() && !supportedFile(path))),
      })
      this.watcher = watcher
      watcher.on('add', (path) => this.onFileChanged(path, false, revision))
        .on('change', (path) => this.onFileChanged(path, false, revision))
        .on('unlink', (path) => this.onFileChanged(path, true, revision))
      await new Promise<void>((resolve) => {
        this.finishWatchSetup = resolve
        watcher.once('ready', resolve).on('error', (error) => {
          this.onWatchError(error)
          resolve()
        })
      })
      if (this.closed || this.watchRevision !== revision) return
      this.finishWatchSetup = undefined
    }
    await this.rescan()
  }

  private onFileChanged(path: string, removed: boolean, revision: number): void {
    if (!supportedFile(path)) return
    const filePath = normalize(path)
    void this.enqueue(async () => {
      if (this.closed || this.watchRevision !== revision) return
      const key = pathKey(filePath)
      const entry = removed ? undefined : await this.indexPath(filePath)
      if (this.closed || this.watchRevision !== revision) return
      if (entry) this.cache.set(key, entry)
      else this.cache.delete(key)
      this.publishTracks()
    })
  }

  async addWatchedFolder(win: BrowserWindow): Promise<void> {
    const { canceled, filePaths } = await dialog.showOpenDialog(win, { properties: ['openDirectory'] })
    if (canceled || !filePaths[0] || this.closed) return
    const path = await realpath(filePaths[0])
    if (!(await stat(path)).isDirectory() || this.closed) return
    this.store.setWatchedFolders([...this.store.state.settings.watchedFolders, path])
    this.onChanged()
    await this.refreshWatchedFolders()
  }

  async removeWatchedFolder(path: string): Promise<void> {
    const [folder] = sanitizePaths([path])
    if (!folder) return
    const watchedFolders = this.store.state.settings.watchedFolders.filter((entry) => pathKey(entry) !== pathKey(folder))
    this.store.setWatchedFolders(watchedFolders)
    this.onChanged()
    await this.refreshWatchedFolders()
  }

  async openFilesDialog(win: BrowserWindow): Promise<LocalTrack[]> {
    const { canceled, filePaths } = await dialog.showOpenDialog(win, {
      properties: ['openFile', 'multiSelections'],
      filters: [{ name: 'Karaoke media', extensions: MEDIA_EXTENSIONS }],
    })
    return canceled ? [] : this.ingestPaths(filePaths)
  }

  async ingestPaths(paths: string[]): Promise<LocalTrack[]> {
    const files: string[] = []
    const folders: string[] = []
    for (const path of sanitizePaths(paths.slice(0, MAX_IMPORTED_FILES))) {
      try {
        const canonical = await realpath(path)
        const info = await lstat(canonical)
        if (info.isFile() && supportedFile(canonical)) files.push(canonical)
        else if (info.isDirectory()) folders.push(canonical)
      } catch (error) {
        this.onWatchError(error)
      }
    }
    // Explicit files bypass the watched-folder scan queue.
    const opened = await this.indexOpened(files)
    if (opened.length) {
      if (folders.length) void this.indexDroppedFolders(folders).catch(this.onWatchError)
      return opened
    }
    return this.indexDroppedFolders(folders)
  }

  async rescan(): Promise<void> {
    const revision = this.watchRevision
    await this.enqueue(async () => {
      if (this.closed || revision !== this.watchRevision) return
      const before = new Map(this.cache)
      const scanned = new Map<string, CachedTrack>()
      const index = async (path: string): Promise<void> => {
        const key = pathKey(path)
        if (scanned.has(key)) return
        const entry = await this.indexPath(path)
        if (entry) scanned.set(key, entry)
      }
      for (const path of this.store.state.importedFiles) {
        if (this.closed || revision !== this.watchRevision) return
        await index(path)
      }
      for (const folder of this.store.state.settings.watchedFolders) {
        let root: string
        try {
          root = await realpath(folder)
        } catch (error) {
          this.onWatchError(error)
          continue
        }
        for await (const path of mediaPaths(root, this.onWatchError)) {
          if (this.closed || revision !== this.watchRevision) return
          await index(path)
        }
      }
      if (this.closed || revision !== this.watchRevision) return
      // Preserve explicit files indexed while this scan was in flight.
      for (const [key, entry] of this.cache) {
        if (before.get(key) !== entry) scanned.set(key, entry)
      }
      this.cache = scanned
      this.publishTracks(true)
    })
  }

  private enqueue(task: () => Promise<void>): Promise<void> {
    const operation = this.pending.then(task)
    this.pending = operation.catch(this.onWatchError)
    return operation
  }

  private async indexPath(path: string): Promise<CachedTrack | undefined> {
    if (!supportedFile(path)) return undefined
    return readTrack(path, this.cache.get(pathKey(path))).catch(() => undefined)
  }

  private async indexDroppedFolders(folders: string[]): Promise<LocalTrack[]> {
    const tracks: LocalTrack[] = []
    for (const folder of folders) {
      for (const track of await this.indexOpened(mediaPaths(folder, this.onWatchError))) tracks.push(track)
    }
    return tracks
  }

  private async indexOpened(paths: Iterable<string> | AsyncIterable<string>): Promise<LocalTrack[]> {
    const opened = new Map<string, LocalTrack>()
    const imported: string[] = []
    for await (const path of paths) {
      if (this.closed) return []
      const entry = await this.indexPath(path)
      if (!entry || this.closed) continue
      this.cache.set(pathKey(path), entry)
      opened.set(entry.track.id, entry.track)
      if (imported.length < MAX_IMPORTED_FILES &&
          !this.watchedRoots.some((root) => isInside(root, path)) &&
          !this.store.state.settings.watchedFolders.some((root) => isInside(root, path))) imported.push(path)
    }
    if (this.closed) return []
    this.store.rememberImportedFiles(imported)
    this.publishTracks()
    return [...opened.keys()].map((id) => this.tracks.get(id)!)
  }

  private publishTracks(migrateLegacyIds = false): void {
    const tracks = new Map<string, LocalTrack>()
    for (const { track } of this.cache.values()) {
      if (!tracks.has(track.id)) tracks.set(track.id, track)
    }
    if (migrateLegacyIds) {
      const candidates = new Map<string, string | null>()
      for (const { track, legacyId } of this.cache.values()) {
        if (tracks.has(legacyId)) continue
        const previous = candidates.get(legacyId)
        candidates.set(legacyId, previous === undefined || previous === track.id ? track.id : null)
      }
      const replacements = new Map<string, string>()
      for (const [oldId, id] of candidates) {
        if (id) replacements.set(oldId, id)
      }
      this.store.remapLocalTrackIds(replacements)
    }
    const changed = tracks.size !== this.tracks.size || [...tracks].some(([id, track]) => this.tracks.get(id) !== track)
    if (changed) {
      replaceMediaTracks([...tracks.values()].map(({ id, filePath }) => [id, filePath] as const))
      this.tracks = tracks
    }
    if (changed || migrateLegacyIds) {
      this.onChanged()
    }
  }

  async close(): Promise<void> {
    this.closed = true
    this.finishWatchSetup?.()
    replaceMediaTracks([])
    await this.watcher?.close()
  }
}
