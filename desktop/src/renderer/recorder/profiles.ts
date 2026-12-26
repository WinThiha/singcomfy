import type { ListeningMode, MixSettings } from './mixEngine'

export interface Route { key: string; output: string; mic: string }
export interface Timing { ms: number; automatic?: boolean }
export interface Profile {
  id: string
  revision: number
  name: string
  mode: ListeningMode
  route: Route
  vocal?: Timing
  cameras: Record<string, Timing>
}
export interface CaptureSetup { profile: Profile; camera?: string; changed: boolean }
interface Profiles { rows: Profile[]; selected?: string; dismissed?: boolean }
const key = 'recorder.profiles.v1'

export function profiles(): Profiles {
  return JSON.parse(localStorage.getItem(key) ?? '{"rows":[]}')
}
export function write(data: Profiles) {
  localStorage.setItem(key, JSON.stringify(data))
  window.dispatchEvent(new Event('recorder-profiles'))
}
export function save(p: Profile) {
  const data = profiles()
  const current = data.rows.find(row => row.id === p.id)
  if ((current?.revision ?? 0) !== p.revision) throw Error('Profile changed. Reopen it before saving.')
  const next = { ...p, revision: p.revision + 1 }
  write({ rows: [...data.rows.filter(row => row.id !== p.id), next], selected: p.id, dismissed: true })
  return next
}
export function newProfile(route: Route, mode: ListeningMode): Profile {
  return { id: crypto.randomUUID(), revision: 0, name: route.output, mode, route, cameras: {} }
}
export function cameraTiming(profile: Profile | undefined, camera?: string): Timing | undefined {
  if (!profile || !camera) return undefined
  if (profile.cameras[camera]) return profile.cameras[camera]
  // Backward compatibility: older profiles keyed cameras by JSON.stringify([label, effects]).
  let fallback: Timing | undefined
  for (const [key, timing] of Object.entries(profile.cameras)) {
    if (!key.startsWith('[')) continue
    try {
      const parsed = JSON.parse(key)
      if (!Array.isArray(parsed) || typeof parsed[0] !== 'string') continue
      if (parsed[0] === camera) return timing
      if (!parsed[0] && !fallback) fallback = timing
    } catch { /* ignore malformed legacy key */ }
  }
  return fallback
}

export function manualChanges({ profile, camera, changed }: CaptureSetup, edits: Partial<MixSettings>, mix: MixSettings) {
  if (changed) return profile
  let next = profile
  if (edits.syncOffsetMs === mix.syncOffsetMs && mix.syncOffsetMs !== (profile.vocal?.ms ?? 0))
    next = { ...next, vocal: { ms: mix.syncOffsetMs } }
  if (camera && edits.audioOffsetMs === mix.audioOffsetMs && mix.audioOffsetMs !== (cameraTiming(profile, camera)?.ms ?? 0))
    next = { ...next, cameras: { ...profile.cameras, [camera]: { ms: mix.audioOffsetMs } } }
  return next
}
