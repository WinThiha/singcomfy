import React from 'react'
import type { UpdateState } from '@shared/types'
import { Icon } from './Icons'

function statusText(state: UpdateState): string {
  const version = `v${state.version}`
  switch (state.status) {
    case 'idle': return 'Ready to check for updates.'
    case 'checking': return 'Checking for updates…'
    case 'up-to-date': return 'SingComfy is up to date.'
    case 'available': return `Update ${version} available`
    case 'downloading': return `Downloading ${version}…`
    case 'downloaded': return `Update ${version} ready`
    case 'installing': return 'Starting installer…'
    case 'error': return state.error ?? 'The update could not be completed.'
  }
}

function UpdateButton({ children, action, primary = false }: {
  children: React.ReactNode
  action: () => Promise<unknown>
  primary?: boolean
}): React.ReactElement {
  return (
    <button
      type="button"
      className={primary ? 'btn-primary' : 'btn-soft'}
      onClick={() => void action().catch((error) => console.error('Update action failed', error))}
    >
      {children}
    </button>
  )
}

export function UpdateControls({ state, banner = false }: { state: UpdateState; banner?: boolean }): React.ReactElement {
  const updater = window.singcomfy.updater
  const { status, totalBytes, bytesDownloaded } = state
  const installLabel = state.installKind === 'package' ? 'Open Package'
    : state.installKind === 'reveal' ? 'Show in Folder' : 'Install & Restart'
  const releaseButton = state.pageUrl && <UpdateButton action={updater.openReleasePage}>View release</UpdateButton>
  const retry = state.assetName && (!totalBytes || bytesDownloaded < totalBytes) ? updater.download : updater.check
  return (
    <div className="update-controls">
      <span className="update-message" role="status">{statusText(state)}</span>
      {status === 'downloading' && (
        <div className="update-progress">
          <progress
            aria-label="Update download progress"
            max={totalBytes || 1}
            value={totalBytes ? bytesDownloaded : undefined}
          />
          <span>
            {(bytesDownloaded / 1_000_000).toFixed(1)} MB
            {totalBytes > 0 && ` · ${Math.min(100, Math.floor(bytesDownloaded / totalBytes * 100))}%`}
          </span>
        </div>
      )}
      {status === 'available' && (
        <>
          {state.installKind === 'external' ? releaseButton : <UpdateButton primary action={updater.download}>Download</UpdateButton>}
          <UpdateButton action={updater.skip}>Skip</UpdateButton>
        </>
      )}
      {status === 'downloading' && <UpdateButton action={updater.cancelDownload}>Cancel</UpdateButton>}
      {status === 'downloaded' && <UpdateButton primary action={updater.install}>{installLabel}</UpdateButton>}
      {status === 'error' && (
        <>
          <UpdateButton primary action={retry}>Retry</UpdateButton>
          {releaseButton}
          {banner && <UpdateButton action={updater.dismissBanner}>Dismiss</UpdateButton>}
        </>
      )}
      {banner && (status === 'available' || status === 'downloaded') && (
        <UpdateButton action={updater.dismissBanner}>Later</UpdateButton>
      )}
    </div>
  )
}

export function UpdateBanner({ state }: { state: UpdateState }): React.ReactElement | null {
  if (state.bannerDismissed || ['idle', 'checking', 'up-to-date'].includes(state.status)) return null
  return (
    <aside className="update-banner" aria-label="App update">
      <Icon name="download" />
      <UpdateControls state={state} banner />
    </aside>
  )
}
