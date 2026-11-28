import { DIRECT_MEDIA_REGEX } from './constants'

function parseHttpsUrl(raw: string): URL | null {
  try {
    const url = new URL(raw)
    return url.protocol === 'https:' ? url : null
  } catch {
    return null
  }
}

export function extractVideoKey(rawUrl: string): string | null {
  const url = parseHttpsUrl(rawUrl)
  if (!url) return null

  const host = url.hostname
  if (host === 'youtu.be' || host === 'youtube.com' || host.endsWith('.youtube.com')) {
    const segments = url.pathname.split('/').map((segment) => {
      // Use forgiving percent decoding, preserving literal '+' in path segments.
      const encoded = segment.replaceAll('+', '%2B').replaceAll('&', '%26')
      return new URLSearchParams(`segment=${encoded}`).get('segment') ?? ''
    }).filter((segment) => segment.trim())

    if (host === 'youtu.be') return segments[0] ? `yt:${segments[0]}` : null

    const queryId = url.searchParams.get('v')?.trim()
    if (queryId) return `yt:${queryId}`

    const [route, id] = segments
    return id && ['shorts', 'live', 'embed', 'v'].includes(route) ? `yt:${id}` : null
  }

  if (host === 'google.com' || host.startsWith('www.google.') || url.pathname.length <= 1) {
    return null
  }
  return `web:${host}${url.pathname}`
}

const TRACKING_PARAMS = new Set([
  'utm_source',
  'utm_medium',
  'utm_campaign',
  'utm_term',
  'utm_content',
  'fbclid',
  'gclid',
  'si',
  'pp',
])

/**
 * Canonical bookmark identity: deduplicates YouTube videos by ID while keeping
 * port and content-selecting query params on generic sites so different songs
 * served from the same path (e.g. /player?id=1 vs /player?id=2) stay distinct.
 */
export function extractBookmarkIdentity(rawUrl: string): string | null {
  const url = parseHttpsUrl(rawUrl)
  if (!url) return null
  const ytKey = extractVideoKey(rawUrl)
  if (ytKey?.startsWith('yt:')) return ytKey

  const entries = [...url.searchParams.entries()]
    .filter(([k]) => !TRACKING_PARAMS.has(k.toLowerCase()))
    .sort(([a, av], [b, bv]) => (a === b ? av.localeCompare(bv) : a.localeCompare(b)))
  const qs = entries.length > 0 ? `?${new URLSearchParams(entries).toString()}` : ''
  const hostWithPort = url.port ? `${url.hostname}:${url.port}` : url.hostname
  return `url:${hostWithPort}${url.pathname}${qs}`
}

export function cleanTitle(raw: string): string {
  return raw.trim().replace(/ - YouTube$/, '').replace(/ — YouTube$/, '').trim()
}

export function isHttpsUrl(raw: string): boolean {
  return parseHttpsUrl(raw) !== null
}

export function isDirectMediaUrl(raw: string): boolean {
  const url = parseHttpsUrl(raw)
  return url !== null && DIRECT_MEDIA_REGEX.test(url.pathname)
}

export function normalizeInputToUrl(input: string, karaokeSuffix = false): string | null {
  const text = input.trim()
  if (!text) return null

  const hasScheme = /^[a-z][a-z\d+.-]*:/i.test(text)
  const isDomainWithPort = /^[^\s/:?#]+\.[^\s/:?#]+:\d+(?:[/?#]|$)/.test(text)
  if (hasScheme && !isDomainWithPort) {
    if (!isHttpsUrl(text)) return null
    if (!karaokeSuffix) return text
  } else if (!karaokeSuffix && text.includes('.') && !/\s/.test(text)) {
    const candidate = `https://${text}`
    if (isHttpsUrl(candidate)) return candidate
  }

  const query = karaokeSuffix && !/karaoke/i.test(text) ? `${text} karaoke` : text
  const search = new URLSearchParams({ search_query: query })
  return `https://www.youtube.com/results?${search}`
}
