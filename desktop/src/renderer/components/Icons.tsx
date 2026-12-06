import React from 'react'
import brandIconUrl from '../../../build/icons/64x64.png'

const PATHS = {
  sing: '<rect x="3" y="6" width="18" height="12" rx="3"/><path d="m10 9 5 3-5 3z" fill="currentColor" stroke="none"/>',
  library: '<rect x="3" y="4" width="4" height="16" rx="1"/><rect x="9" y="4" width="4" height="16" rx="1"/><path d="m16 5 4-1 3 15-4 1z"/>',
  live: '<path d="M2 12h3l2-6 4 12 3-14 3 11 2-3h3"/>',
  songbook: '<path d="M6 4h12v17l-6-4-6 4z"/>',
  queue: '<path d="M3 6h14M3 11h14M3 16h8m5-1 5 3-5 3z"/>',
  settings: '<circle cx="12" cy="12" r="3"/><path d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 1 1-4 0v-.09A1.65 1.65 0 0 0 9 19.4a1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06A1.65 1.65 0 0 0 4.68 15a1.65 1.65 0 0 0-1.51-1H3a2 2 0 1 1 0-4h.09A1.65 1.65 0 0 0 4.6 9a1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06A1.65 1.65 0 0 0 9 4.68a1.65 1.65 0 0 0 1-1.51V3a2 2 0 1 1 4 0v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82V9c.26.6.85 1 1.51 1H21a2 2 0 1 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1z"/>',
  back: '<path d="m14 6-6 6 6 6"/>',
  fwd: '<path d="m10 6 6 6-6 6"/>',
  reload: '<path d="M20 11a8 8 0 1 0 1 4m-1-9v5h-5"/>',
  search: '<circle cx="10.5" cy="10.5" r="5.5"/><path d="m15 15 5 5"/>',
  star: '<path d="m12 3 2.8 5.7 6.2.9-4.5 4.4 1.1 6.2L12 17.3 6.4 20.2l1.1-6.2L3 9.6l6.2-.9z"/>',
  min: '<path d="M5 12h14"/>',
  max: '<rect x="5" y="5" width="14" height="14" rx="1"/>',
  close: '<path d="m6 6 12 12M18 6 6 18"/>',
  play: '<path d="m8 5 12 7-12 7z" fill="currentColor" stroke="none"/>',
  pause: '<path d="M9 5v14m6-14v14" stroke-width="2.8"/>',
  next: '<path d="m6 5 10 7-10 7z" fill="currentColor" stroke="none"/><path d="M18 5v14"/>',
  plus: '<path d="M5 12h14m-7-7v14"/>',
  minus: '<path d="M5 12h14"/>',
  sliders: '<path d="M4 7h6m4 0h6M4 12h10m4 0h2M4 17h4m4 0h8"/><circle cx="12" cy="7" r="2"/><circle cx="16" cy="12" r="2"/><circle cx="10" cy="17" r="2"/>',
  fold: '<path d="M19 4v16m-9-15 6 7-6 7M3 12h12"/>',
  mic: '<rect x="9" y="2" width="6" height="11" rx="3"/><path d="M5 10v1a7 7 0 0 0 14 0v-1m-7 8v4m-4 0h8"/>',
  music: '<path d="M9 18V5l12-2v13M9 9l12-2"/><circle cx="6" cy="18" r="2.5"/><circle cx="18" cy="16" r="2.5"/>',
  video: '<rect x="3" y="5" width="18" height="14" rx="2"/><path d="m10 9 5 3-5 3z"/>',
  folder: '<path d="M3 6h6l2 2h10v11H3z"/>',
  link: '<path d="M10 13a4 4 0 0 0 6 0l3-3a4 4 0 0 0-6-6l-2 2m3 5a4 4 0 0 0-6 0l-3 3a4 4 0 0 0 6 6l2-2"/>',
  chevDown: '<path d="m6 9 6 6 6-6"/>',
  up: '<path d="m6 14 6-6 6 6"/>',
  down: '<path d="m6 10 6 6 6-6"/>',
  headphones: '<path d="M4 13v-2a8 8 0 0 1 16 0v2M4 13h4v6H5a1 1 0 0 1-1-1zm16 0h-4v6h3a1 1 0 0 0 1-1z"/>',
  spark: '<path d="m12 3 2 6 6 2-6 2-2 6-2-6-6-2 6-2z"/>',
  disc: '<circle cx="12" cy="12" r="9"/><circle cx="12" cy="12" r="2.2"/>',
  cloud: '<path d="M6 17h11a4 4 0 0 0 .5-8A5.5 5.5 0 0 0 7 7.5 3.5 3.5 0 0 0 6 17z"/>',
  download: '<path d="M12 3v12m-5-5 5 5 5-5M4 17v4h16v-4"/>',
  upload: '<path d="M12 17V5m-5 5 5-5 5 5M4 17v4h16v-4"/>',
  trash: '<path d="M3 6h18M8 6V4h8v2m-9 0 1 14h8l1-14"/>',
  heart: '<path d="M12 20.5s-7.5-4.8-9.2-9.2C1.6 8.2 3.6 5 6.8 5c1.9 0 3.5 1 4.2 2.4h2C13.7 6 15.3 5 17.2 5c3.2 0 5.2 3.2 4 6.3-1.7 4.4-9.2 9.2-9.2 9.2z"/>',
  copy: '<rect x="9" y="9" width="11" height="11" rx="2"/><path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"/>',
  check: '<path d="m5 12 5 5L20 7"/>',
  record: '<circle cx="12" cy="12" r="8"/><circle cx="12" cy="12" r="3.5" fill="currentColor" stroke="none"/>',
  stop: '<rect x="6" y="6" width="12" height="12" rx="2" fill="currentColor" stroke="none"/>',
} as const

export type IconName = keyof typeof PATHS

export function Icon({ name }: { name: IconName }): React.ReactElement {
  return (
    <svg
      className="ico"
      viewBox="0 0 24 24"
      aria-hidden="true"
      dangerouslySetInnerHTML={{ __html: PATHS[name] }}
    />
  )
}

export function BrandMark(): React.ReactElement {
  return (
    <span className="brand">
      <span className="brand-mark">
        <img src={brandIconUrl} alt="" />
      </span>
      <span>SingComfy</span>
    </span>
  )
}
