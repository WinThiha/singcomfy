import type { LyricLine } from './types'

const TIME_TAG_RE = /\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?\]/g
const OFFSET_TAG_RE = /^\[offset:\s*([+-]?\d+)\s*\]$/i
const META_TAG_RE = /^\[[a-z]{2,8}:[^\]]*\]$/i

export function parseLrcText(raw: string): { synced: boolean; lines: LyricLine[]; embeddedOffsetSec: number } {
  const normalized = raw.replace(/\r\n/g, '\n').replace(/\r/g, '\n')
  const rawLines = normalized.split('\n')
  let embeddedOffsetSec = 0
  const syncedLines: LyricLine[] = []
  const plainLines: LyricLine[] = []

  for (const rawLine of rawLines) {
    const trimmed = rawLine.trim()
    if (!trimmed) continue

    const offsetMatch = OFFSET_TAG_RE.exec(trimmed)
    if (offsetMatch) {
      const ms = Number(offsetMatch[1])
      if (Number.isFinite(ms)) embeddedOffsetSec = ms / 1000
      continue
    }

    TIME_TAG_RE.lastIndex = 0
    const timestamps: number[] = []
    let match: RegExpExecArray | null
    while ((match = TIME_TAG_RE.exec(trimmed)) !== null) {
      const min = Number(match[1])
      const sec = Number(match[2])
      const fracStr = match[3] ?? '0'
      const frac = fracStr.length === 3 ? Number(fracStr) / 1000
        : fracStr.length === 2 ? Number(fracStr) / 100
          : Number(fracStr) / 10
      timestamps.push(min * 60 + sec + frac)
    }

    if (timestamps.length > 0) {
      const text = trimmed.replace(TIME_TAG_RE, '').trim()
      if (text) {
        for (const t of timestamps) {
          syncedLines.push({ timeSec: t, text })
        }
      }
      continue
    }

    if (META_TAG_RE.test(trimmed)) continue
    plainLines.push({ timeSec: -1, text: trimmed })
  }

  if (syncedLines.length > 0) {
    syncedLines.sort((a, b) => a.timeSec - b.timeSec)
    return { synced: true, lines: syncedLines, embeddedOffsetSec }
  }
  return { synced: false, lines: plainLines, embeddedOffsetSec: 0 }
}

export function findActiveLyricIndex(lines: LyricLine[], currentSec: number, offsetSec: number): number {
  if (lines.length === 0 || lines[0].timeSec < 0) return -1
  const t = currentSec + offsetSec
  let lo = 0
  let hi = lines.length - 1
  let best = -1
  while (lo <= hi) {
    const mid = (lo + hi) >>> 1
    if (lines[mid].timeSec <= t + 0.05) {
      best = mid
      lo = mid + 1
    } else {
      hi = mid - 1
    }
  }
  return best
}
