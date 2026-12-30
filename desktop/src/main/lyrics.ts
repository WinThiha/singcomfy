import { createHash } from 'node:crypto'
import { existsSync, mkdirSync, readFileSync } from 'node:fs'
import { mkdir, readFile, rename, unlink, writeFile } from 'node:fs/promises'
import { dirname, extname, join, basename } from 'node:path'
import { app, dialog, net, type BrowserWindow } from 'electron'
import { parseFile } from 'music-metadata'
import { parseLrcText } from '../shared/lrcParser'
import type { LyricLine, TrackLyrics } from '../shared/types'

const TRACK_ID_PATTERN = /^local:[\da-f]{16}$/

export class LyricsManager {
  private readonly lyricsDir: string
  private readonly offsetsPath: string
  private offsets: Record<string, number> = {}

  constructor() {
    this.lyricsDir = join(app.getPath('userData'), 'lyrics')
    this.offsetsPath = join(this.lyricsDir, 'offsets.json')
    mkdirSync(this.lyricsDir, { recursive: true })
    this.loadOffsets()
  }

  private loadOffsets(): void {
    if (!existsSync(this.offsetsPath)) return
    try {
      const parsed = JSON.parse(readFileSync(this.offsetsPath, 'utf8')) as Record<string, unknown>
      for (const [k, v] of Object.entries(parsed)) {
        if (TRACK_ID_PATTERN.test(k) && typeof v === 'number' && Number.isFinite(v)) {
          this.offsets[k] = Math.max(-30, Math.min(30, v))
        }
      }
    } catch {
      // ignore
    }
  }

  private async saveOffsets(): Promise<void> {
    await mkdir(this.lyricsDir, { recursive: true })
    const tmp = `${this.offsetsPath}.tmp`
    await writeFile(tmp, JSON.stringify(this.offsets, null, 2), 'utf8')
    await rename(tmp, this.offsetsPath)
  }

  private savedPath(trackId: string): string {
    const hash = createHash('sha256').update(trackId).digest('hex').slice(0, 20)
    return join(this.lyricsDir, `${hash}.lrc`)
  }

  private buildResult(
    trackId: string,
    rawText: string,
    source: TrackLyrics['source'],
  ): TrackLyrics {
    const parsed = parseLrcText(rawText)
    const storedOffset = this.offsets[trackId]
    const offsetSec = storedOffset !== undefined ? storedOffset : parsed.embeddedOffsetSec
    return {
      trackId,
      source,
      synced: parsed.synced,
      lines: parsed.lines,
      rawText,
      offsetSec,
    }
  }

  async load(trackId: string, trackFilePath?: string): Promise<TrackLyrics | null> {
    if (!TRACK_ID_PATTERN.test(trackId)) return null

    // 1. User-saved .lrc in app storage
    const saved = this.savedPath(trackId)
    if (existsSync(saved)) {
      try {
        const text = await readFile(saved, 'utf8')
        if (text.trim()) return this.buildResult(trackId, text, 'saved')
      } catch { /* fall through */ }
    }

    // 2. Sidecar .lrc next to the media file
    if (trackFilePath && existsSync(trackFilePath)) {
      const sidecar = join(dirname(trackFilePath), `${basename(trackFilePath, extname(trackFilePath))}.lrc`)
      if (existsSync(sidecar)) {
        try {
          const text = await readFile(sidecar, 'utf8')
          if (text.trim()) return this.buildResult(trackId, text, 'sidecar')
        } catch { /* fall through */ }
      }

      // 3. Embedded tags (SYLT / USLT / ©lyr / Vorbis LYRICS) via music-metadata
      try {
        const meta = await parseFile(trackFilePath, { skipCovers: true })
        const lyricsArr = meta.common.lyrics
        if (lyricsArr && lyricsArr.length > 0) {
          for (const tag of lyricsArr) {
            if (tag.syncText && tag.syncText.length > 0) {
              const lines: LyricLine[] = tag.syncText
                .filter((s) => typeof s.text === 'string' && s.text.trim().length > 0)
                .map((s) => ({ timeSec: (s.timestamp ?? 0) / 1000, text: s.text.trim() }))
                .sort((a, b) => a.timeSec - b.timeSec)
              if (lines.length > 0) {
                const rawLrc = lines
                  .map((l) => {
                    const m = Math.floor(l.timeSec / 60)
                    const s = (l.timeSec % 60).toFixed(2).padStart(5, '0')
                    return `[${String(m).padStart(2, '0')}:${s}]${l.text}`
                  })
                  .join('\n')
                return {
                  trackId,
                  source: 'embedded',
                  synced: true,
                  lines,
                  rawText: rawLrc,
                  offsetSec: this.offsets[trackId] ?? 0,
                }
              }
            }
            if (typeof tag.text === 'string' && tag.text.trim().length > 0) {
              return this.buildResult(trackId, tag.text, 'embedded')
            }
          }
        }
      } catch { /* ignore metadata errors */ }
    }

    return null
  }

  async save(trackId: string, rawText: string, offsetSec?: number): Promise<TrackLyrics> {
    if (!TRACK_ID_PATTERN.test(trackId)) throw new Error('Invalid track ID')
    await mkdir(this.lyricsDir, { recursive: true })
    const filePath = this.savedPath(trackId)
    const tmp = `${filePath}.tmp`
    await writeFile(tmp, rawText, 'utf8')
    await rename(tmp, filePath)
    if (typeof offsetSec === 'number' && Number.isFinite(offsetSec)) {
      this.offsets[trackId] = Math.max(-30, Math.min(30, offsetSec))
      await this.saveOffsets()
    }
    return this.buildResult(trackId, rawText, 'saved')
  }

  async setOffset(trackId: string, offsetSec: number): Promise<void> {
    if (!TRACK_ID_PATTERN.test(trackId) || !Number.isFinite(offsetSec)) return
    this.offsets[trackId] = Math.max(-30, Math.min(30, offsetSec))
    await this.saveOffsets()
  }

  async importFile(win: BrowserWindow, trackId: string): Promise<TrackLyrics | null> {
    if (!TRACK_ID_PATTERN.test(trackId)) return null
    const result = await dialog.showOpenDialog(win, {
      title: 'Import Lyrics (.lrc or .txt)',
      properties: ['openFile'],
      filters: [{ name: 'Lyrics Files', extensions: ['lrc', 'txt'] }],
    })
    if (result.canceled || !result.filePaths[0]) return null
    const text = await readFile(result.filePaths[0], 'utf8')
    if (!text.trim()) return null
    return this.save(trackId, text)
  }

  async fetchLrclib(
    trackId: string,
    title: string,
    artist: string,
    durationSec: number,
  ): Promise<TrackLyrics | null> {
    if (!TRACK_ID_PATTERN.test(trackId)) return null
    const cleanTitle = title.trim()
    if (!cleanTitle) return null
    const cleanArtist = artist.trim()

    const fetchJson = async (url: string): Promise<unknown> => {
      const resp = await net.fetch(url, {
        headers: { 'User-Agent': 'SingComfy/0.8 (https://singcomfy.winthiha.com)' },
      })
      if (!resp.ok) return null
      return resp.json()
    }

    type LrcLibItem = { syncedLyrics?: string | null; plainLyrics?: string | null }
    let picked: LrcLibItem | null = null

    if (cleanArtist) {
      const params = new URLSearchParams({
        track_name: cleanTitle,
        artist_name: cleanArtist,
      })
      if (durationSec > 0) params.set('duration', String(Math.round(durationSec)))
      const exact = (await fetchJson(`https://lrclib.net/api/get?${params.toString()}`).catch(() => null)) as LrcLibItem | null
      if (exact && (exact.syncedLyrics || exact.plainLyrics)) picked = exact
    }

    if (!picked) {
      const q = cleanArtist ? `${cleanArtist} ${cleanTitle}` : cleanTitle
      const list = (await fetchJson(`https://lrclib.net/api/search?q=${encodeURIComponent(q)}`).catch(() => null)) as LrcLibItem[] | null
      if (Array.isArray(list) && list.length > 0) {
        picked = list.find((item) => Boolean(item.syncedLyrics)) ?? list.find((item) => Boolean(item.plainLyrics)) ?? null
      }
    }

    const rawText = picked?.syncedLyrics?.trim() || picked?.plainLyrics?.trim()
    if (!rawText) return null
    const saved = await this.save(trackId, rawText)
    return { ...saved, source: 'lrclib' }
  }

  async clear(trackId: string): Promise<void> {
    if (!TRACK_ID_PATTERN.test(trackId)) return
    await unlink(this.savedPath(trackId)).catch(() => {})
    if (trackId in this.offsets) {
      delete this.offsets[trackId]
      await this.saveOffsets()
    }
  }
}
