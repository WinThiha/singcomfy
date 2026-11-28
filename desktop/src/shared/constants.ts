import type { EqPreset, FxParams } from './types'

export const EQ_FREQS = [31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000] as const
export const EQ_LABELS = ['31', '62', '125', '250', '500', '1k', '2k', '4k', '8k', '16k'] as const

export const EQ_PRESETS: EqPreset[] = [
  { name: 'Flat', gains: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0] },
  { name: 'Bass boost', gains: [7, 6, 4.5, 2.5, 0.5, 0, 0, 0, 0, 0] },
  { name: 'Karaoke', gains: [3, 2.5, 1, 0, -1.5, -4, -5, -3, 0, 1] },
  { name: 'Vocal boost', gains: [-2, -1.5, -1, 0.5, 2, 3.5, 3.5, 2.5, 1, 0] },
  { name: 'Treble boost', gains: [0, 0, 0, 0, 0, 0.5, 2, 4, 5.5, 6.5] },
  { name: 'Loudness', gains: [6, 4.5, 2, 0, -1, 0, 0, 1.5, 4, 5] },
  { name: 'Pop', gains: [-1, 0.5, 2.5, 3.5, 3, 1, -0.5, -1, -1, -1] },
  { name: 'Rock', gains: [4.5, 3.5, 2, 0.5, -1, -1, 0.5, 2.5, 3.5, 4] },
  { name: 'Small speaker', gains: [-6, -3, 2, 3, 1.5, 0, 1, 2, 2, 1] },
]

export const DEFAULT_FX: FxParams = {
  pitchSemitones: 0,
  tempo: 1,
  vocalRemoval: 0,
  eqEnabled: true,
  eqGains: EQ_FREQS.map(() => 0),
  gainDb: 0,
  balance: 0,
  pitchProfile: 'low',
  formantPreserve: false,
  masterBypass: false,
}

export const QUICK_SITES = [
  { label: 'YouTube', url: 'https://www.youtube.com' },
  { label: 'Karaoke Picks', url: 'https://www.youtube.com/results?search_query=karaoke+lyrics' },
  { label: 'YouTube Music', url: 'https://music.youtube.com' },
  { label: 'SoundCloud', url: 'https://soundcloud.com' },
] as const

export const SUPPORTED_AUDIO_EXTS = new Set(['.mp3', '.m4a', '.aac', '.wav', '.flac', '.ogg', '.opus'])
export const SUPPORTED_VIDEO_EXTS = new Set(['.mp4', '.webm', '.mov'])
export const DIRECT_MEDIA_REGEX = /\.(mp3|m4a|aac|wav|flac|ogg|opus|mp4|mkv|webm|m3u8)$/i
export const DASH_MANIFEST_MESSAGE =
  'MPEG-DASH (.mpd) manifests are not supported. Use an HLS (.m3u8), direct audio/video link, or website.'

export function isDashManifestUrl(rawUrl: string): boolean {
  try {
    const parsed = new URL(rawUrl)
    if (parsed.protocol !== 'https:' && parsed.protocol !== 'http:') return false
    let decodedPath = parsed.pathname
    try {
      decodedPath = decodeURIComponent(parsed.pathname)
    } catch {
      // Keep raw pathname if percent-encoding is malformed.
    }
    return /\.mpd$/i.test(parsed.pathname) || /\.mpd$/i.test(decodedPath)
  } catch {
    return false
  }
}
