import { lstat, open, realpath } from 'node:fs/promises'
import { extname, isAbsolute } from 'node:path'
import { Readable } from 'node:stream'
import { protocol } from 'electron'

const SCHEME = 'singcomfy-media'
const allowedTracks = new Map<string, string>()
let stemPathResolver: ((trackId: string) => string | null) | null = null
let modelPathResolver: (() => string | null) | null = null
const trackIdPattern = /^local:[\da-f]{16}$/
const mimeTypes = new Map([
  ['.mp3', 'audio/mpeg'],
  ['.m4a', 'audio/mp4'],
  ['.aac', 'audio/aac'],
  ['.wav', 'audio/wav'],
  ['.flac', 'audio/flac'],
  ['.ogg', 'audio/ogg'],
  ['.opus', 'audio/ogg; codecs=opus'],
  ['.mp4', 'video/mp4'],
  ['.webm', 'video/webm'],
  ['.mov', 'video/quicktime'],
])

export function registerMediaScheme(): void {
  protocol.registerSchemesAsPrivileged([
    { scheme: SCHEME, privileges: { standard: true, secure: true, supportFetchAPI: true, stream: true, corsEnabled: true } },
    { scheme: 'singcomfy-dsp', privileges: { standard: true, secure: true, supportFetchAPI: true, corsEnabled: true } },
  ])
}

export function setStemProtocolResolvers(
  getStemPath: (trackId: string) => string | null,
  getModelPath: () => string | null,
): void {
  stemPathResolver = getStemPath
  modelPathResolver = getModelPath
}

// LibraryIndexer is the sole publisher of this allowlist.
export function replaceMediaTracks(tracks: Iterable<readonly [string, string]>): void {
  allowedTracks.clear()
  for (const [id, filePath] of tracks) {
    if (trackIdPattern.test(id) && isAbsolute(filePath) && mimeTypes.has(extname(filePath).toLowerCase())) {
      allowedTracks.set(id, filePath)
    }
  }
}

function requestMediaTarget(rawUrl: string): { kind: 'track' | 'stem' | 'model'; id: string } | null {
  try {
    const url = new URL(rawUrl)
    if (url.protocol !== SCHEME + ':' || url.username || url.password || url.search || url.hash) return null
    const id = decodeURIComponent(url.pathname.slice(1))
    if (url.host === 'track' && trackIdPattern.test(id)) return { kind: 'track', id }
    if (url.host === 'stem' && trackIdPattern.test(id)) return { kind: 'stem', id }
    if (url.host === 'model' && id === 'mdx-inst') return { kind: 'model', id }
    return null
  } catch {
    return null
  }
}

function byteRange(header: string | null, size: number): { start: number; end: number } | null | 'invalid' {
  // An unsupported range unit or a multi-range request can be served in full.
  if (!header || !/^bytes=/i.test(header) || header.includes(',')) return null
  const match = /^bytes=(\d*)-(\d*)$/i.exec(header.trim())
  if (!match || (!match[1] && !match[2]) || size === 0) return 'invalid'
  if (!match[1]) {
    const count = Number(match[2])
    return count > 0 ? { start: Math.max(0, size - count), end: size - 1 } : 'invalid'
  }
  const start = Number(match[1])
  const end = match[2] ? Math.min(Number(match[2]), size - 1) : size - 1
  return start <= end ? { start, end } : 'invalid'
}

async function serveTrack(request: Request): Promise<Response> {
  if (request.method !== 'GET' && request.method !== 'HEAD') {
    return new Response(null, { status: 405, headers: { Allow: 'GET, HEAD' } })
  }

  const target = requestMediaTarget(request.url)
  if (!target) return new Response(null, { status: 404 })
  const filePath = target.kind === 'track'
    ? allowedTracks.get(target.id)
    : target.kind === 'stem'
      ? stemPathResolver?.(target.id) ?? undefined
      : modelPathResolver?.() ?? undefined
  if (!filePath) return new Response(null, { status: 404 })

  let handle
  try {
    const expected = await lstat(filePath)
    if (!expected.isFile() || await realpath(filePath) !== filePath) return new Response(null, { status: 404 })
    handle = await open(filePath, 'r')
    const info = await handle.stat()
    const current = await lstat(filePath)
    if (!info.isFile() || !current.isFile() || expected.dev !== info.dev || expected.ino !== info.ino ||
        current.dev !== info.dev || current.ino !== info.ino ||
        await realpath(filePath) !== filePath ||
        (target.kind === 'track' && allowedTracks.get(target.id) !== filePath)) {
      return new Response(null, { status: 404 })
    }
    const { size } = info
    const range = byteRange(request.method === 'GET' ? request.headers.get('range') : null, size)
    const contentType = target.kind === 'model'
      ? 'application/octet-stream'
      : mimeTypes.get(extname(filePath).toLowerCase()) ?? 'audio/mp4'
    const headers = new Headers({
      'Accept-Ranges': 'bytes',
      'Access-Control-Allow-Origin': '*',
      'Content-Type': contentType,
    })

    if (range === 'invalid') {
      headers.set('Content-Range', `bytes */${size}`)
      headers.set('Content-Length', '0')
      return new Response(null, { status: 416, headers })
    }
    if (range) {
      headers.set('Content-Range', `bytes ${range.start}-${range.end}/${size}`)
    }
    headers.set('Content-Length', String(range ? range.end - range.start + 1 : size))
    const status = range ? 206 : 200
    if (request.method === 'HEAD' || size === 0) return new Response(null, { status, headers })

    const stream = handle.createReadStream(range ?? { start: 0, end: size - 1 })
    handle = undefined // The stream closes its file handle on completion or cancellation.
    const body = Readable.toWeb(stream, {
      strategy: { highWaterMark: 64 * 1024, size: (chunk: Buffer) => chunk.byteLength },
    }) as ReadableStream<Uint8Array>
    return new Response(body, { status, headers })
  } catch {
    return new Response(null, { status: 404 })
  } finally {
    await handle?.close()
  }
}

export function installMediaProtocol(): void {
  protocol.handle(SCHEME, serveTrack)
}
