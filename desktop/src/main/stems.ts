import { createHash } from 'node:crypto'
import { createWriteStream, existsSync, mkdirSync, readFileSync, statSync } from 'node:fs'
import { copyFile, mkdir, rename, stat, unlink, writeFile } from 'node:fs/promises'
import { join } from 'node:path'
import { Readable } from 'node:stream'
import { app, dialog, net, type BrowserWindow } from 'electron'
import type { SavedStem, StemModelStatus } from '../shared/types'

export const AI_MODEL_ID = 'mdx-inst'
export const AI_MODEL_FILENAME = 'UVR-MDX-NET-Inst_HQ_3.onnx'
export const AI_MODEL_DOWNLOAD_URL =
  'https://huggingface.co/seanghay/uvr_models/resolve/main/UVR-MDX-NET-Inst_HQ_3.onnx'
export const AI_MODEL_MEDIA_URL = `singcomfy-media://model/${AI_MODEL_ID}`

interface StoredStemRecord {
  trackId: string
  filePath: string
  codec: 'aac' | 'opus'
  sampleRate: number
  primingSamples: number
  durationSec: number
  sizeBytes: number
  createdAt: number
}

const TRACK_ID_PATTERN = /^local:[\da-f]{16}$/

export class StemManager {
  private readonly stemsDir: string
  private readonly modelsDir: string
  private readonly manifestPath: string
  private readonly modelPath: string
  private records = new Map<string, StoredStemRecord>()
  private downloadAbort: AbortController | null = null
  private modelStatus: StemModelStatus

  constructor(private readonly onProgress: (status: StemModelStatus) => void) {
    const userData = app.getPath('userData')
    this.stemsDir = join(userData, 'stems')
    this.modelsDir = join(userData, 'models')
    this.manifestPath = join(this.stemsDir, 'manifest.json')
    this.modelPath = join(this.modelsDir, AI_MODEL_FILENAME)
    mkdirSync(this.stemsDir, { recursive: true })
    mkdirSync(this.modelsDir, { recursive: true })
    this.loadManifest()
    this.modelStatus = this.computeModelStatus()
  }

  private computeModelStatus(extra?: Partial<StemModelStatus>): StemModelStatus {
    const exists = existsSync(this.modelPath)
    const sizeBytes = exists ? statSync(this.modelPath).size : 0
    return {
      downloaded: exists && sizeBytes > 1_000_000,
      downloading: Boolean(this.downloadAbort),
      bytesDownloaded: exists ? sizeBytes : 0,
      totalBytes: exists ? sizeBytes : 0,
      modelUrl: AI_MODEL_MEDIA_URL,
      sizeBytes,
      ...extra,
    }
  }

  private loadManifest(): void {
    this.records.clear()
    if (!existsSync(this.manifestPath)) return
    try {
      const raw = JSON.parse(readFileSync(this.manifestPath, 'utf8')) as Record<string, StoredStemRecord>
      if (!raw || typeof raw !== 'object') return
      for (const [id, rec] of Object.entries(raw)) {
        if (!TRACK_ID_PATTERN.test(id) || !rec || typeof rec.filePath !== 'string') continue
        if (!existsSync(rec.filePath)) continue
        this.records.set(id, rec)
      }
    } catch {
      // Ignore corrupt manifest
    }
  }

  private async saveManifest(): Promise<void> {
    const obj: Record<string, StoredStemRecord> = {}
    for (const [id, rec] of this.records) obj[id] = rec
    const tmp = `${this.manifestPath}.tmp`
    await writeFile(tmp, JSON.stringify(obj, null, 2), 'utf8')
    await rename(tmp, this.manifestPath)
  }

  getModelPath(): string | null {
    return existsSync(this.modelPath) ? this.modelPath : null
  }

  getStemPath(trackId: string): string | null {
    const rec = this.records.get(trackId)
    return rec && existsSync(rec.filePath) ? rec.filePath : null
  }

  list(): Record<string, SavedStem> {
    const out: Record<string, SavedStem> = {}
    for (const [id, rec] of this.records) {
      if (!existsSync(rec.filePath)) continue
      out[id] = this.toPublic(rec)
    }
    return out
  }

  private toPublic(rec: StoredStemRecord): SavedStem {
    return {
      trackId: rec.trackId,
      stemUrl: `singcomfy-media://stem/${encodeURIComponent(rec.trackId)}`,
      codec: rec.codec,
      sampleRate: rec.sampleRate,
      primingSamples: rec.primingSamples,
      durationSec: rec.durationSec,
      sizeBytes: rec.sizeBytes,
      createdAt: rec.createdAt,
    }
  }

  getModelStatus(): StemModelStatus {
    if (!this.downloadAbort) {
      this.modelStatus = this.computeModelStatus()
    }
    return this.modelStatus
  }

  cancelModelDownload(): void {
    this.downloadAbort?.abort()
    this.downloadAbort = null
    this.modelStatus = this.computeModelStatus()
    this.onProgress(this.modelStatus)
  }

  async downloadModel(): Promise<StemModelStatus> {
    const current = this.computeModelStatus()
    if (current.downloaded) {
      this.modelStatus = current
      this.onProgress(current)
      return current
    }
    if (this.downloadAbort) return this.modelStatus

    const controller = new AbortController()
    this.downloadAbort = controller
    const partPath = `${this.modelPath}.part`
    let bytesDownloaded = 0
    let totalBytes = 0

    const emit = (extra?: Partial<StemModelStatus>): void => {
      this.modelStatus = {
        downloaded: false,
        downloading: Boolean(this.downloadAbort),
        bytesDownloaded,
        totalBytes,
        modelUrl: AI_MODEL_MEDIA_URL,
        sizeBytes: 0,
        ...extra,
      }
      this.onProgress(this.modelStatus)
    }

    emit()
    try {
      await mkdir(this.modelsDir, { recursive: true })
      const response = await net.fetch(AI_MODEL_DOWNLOAD_URL, {
        signal: controller.signal,
        headers: { 'User-Agent': 'SingComfy-Desktop' },
      })
      if (!response.ok || !response.body) {
        throw new Error(`Model download failed (HTTP ${response.status})`)
      }
      const lenHeader = response.headers.get('content-length')
      totalBytes = lenHeader ? Number(lenHeader) || 0 : 0

      const writer = createWriteStream(partPath)
      const reader = (response.body as ReadableStream<Uint8Array>).getReader()
      let lastEmit = 0
      try {
        while (true) {
          const { done, value } = await reader.read()
          if (done) break
          if (!value) continue
          bytesDownloaded += value.byteLength
          if (!writer.write(value)) {
            await new Promise<void>((resolve, reject) => {
              writer.once('drain', resolve)
              writer.once('error', reject)
            })
          }
          const now = Date.now()
          if (now - lastEmit >= 120) {
            lastEmit = now
            emit()
          }
        }
        await new Promise<void>((resolve, reject) => {
          writer.end(() => resolve())
          writer.once('error', reject)
        })
      } catch (err) {
        writer.destroy()
        await unlink(partPath).catch(() => {})
        throw err
      }

      const info = await stat(partPath)
      if (info.size < 1_000_000) {
        await unlink(partPath).catch(() => {})
        throw new Error('Downloaded model file is unexpectedly small')
      }
      await rename(partPath, this.modelPath)
      this.downloadAbort = null
      this.modelStatus = this.computeModelStatus()
      this.onProgress(this.modelStatus)
      return this.modelStatus
    } catch (err) {
      this.downloadAbort = null
      const aborted = controller.signal.aborted
      const message = aborted ? undefined : (err instanceof Error ? err.message : 'Model download failed')
      this.modelStatus = this.computeModelStatus({ error: message })
      this.onProgress(this.modelStatus)
      return this.modelStatus
    }
  }

  async saveStem(
    trackId: string,
    data: Uint8Array,
    meta: { codec: 'aac' | 'opus'; sampleRate: number; primingSamples: number; durationSec: number },
  ): Promise<SavedStem> {
    if (!TRACK_ID_PATTERN.test(trackId)) throw new Error('Invalid track ID')
    await mkdir(this.stemsDir, { recursive: true })
    const hash = createHash('sha256').update(trackId).digest('hex').slice(0, 20)
    const filePath = join(this.stemsDir, `${hash}.m4a`)
    const tmp = `${filePath}.tmp`
    await writeFile(tmp, data)
    await rename(tmp, filePath)
    const rec: StoredStemRecord = {
      trackId,
      filePath,
      codec: meta.codec,
      sampleRate: meta.sampleRate,
      primingSamples: meta.primingSamples,
      durationSec: meta.durationSec,
      sizeBytes: data.byteLength,
      createdAt: Date.now(),
    }
    this.records.set(trackId, rec)
    await this.saveManifest()
    return this.toPublic(rec)
  }

  async exportStem(
    win: BrowserWindow,
    trackId: string,
    suggestedName: string,
  ): Promise<{ canceled: boolean; filePath?: string; error?: string }> {
    const srcPath = this.getStemPath(trackId)
    if (!srcPath) return { canceled: false, error: 'No saved instrumental stem for this track' }
    const safeName = suggestedName.replace(/[<>:"/\\|?*]+/g, '_').trim() || 'instrumental'
    const result = await dialog.showSaveDialog(win, {
      title: 'Export Instrumental',
      defaultPath: `${safeName} (Instrumental).m4a`,
      filters: [{ name: 'M4A Audio', extensions: ['m4a'] }],
    })
    if (result.canceled || !result.filePath) return { canceled: true }
    try {
      await copyFile(srcPath, result.filePath)
      return { canceled: false, filePath: result.filePath }
    } catch (err) {
      return { canceled: false, error: err instanceof Error ? err.message : 'Export failed' }
    }
  }

  async deleteStem(trackId: string): Promise<boolean> {
    const rec = this.records.get(trackId)
    if (!rec) return false
    this.records.delete(trackId)
    await unlink(rec.filePath).catch(() => {})
    await this.saveManifest()
    return true
  }
}

export function nodeStreamToWeb(stream: Readable): ReadableStream<Uint8Array> {
  return Readable.toWeb(stream) as ReadableStream<Uint8Array>
}
