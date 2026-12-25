import React from 'react'
import type { AppTab } from '@shared/types'
import { BrandMark, Icon, type IconName } from './Icons'

interface TopChromeProps {
  activeTab: AppTab
  queueCount: number
  profileLabel: string
  profileReady: boolean
  profileNeedsSetup: boolean
  recordStudioOpen: boolean
  isRecording: boolean
  recordingElapsed: string
  onSelectTab: (tab: AppTab) => void
  onOpenProfileModal: () => void
  onToggleRecordStudio: () => void
  onMinimize: () => void
  onMaximize: () => void
  onClose: () => void
}

const NAV_ITEMS: Array<{ id: AppTab; label: string; icon: IconName }> = [
  { id: 'sing', label: 'Sing', icon: 'sing' },
  { id: 'library', label: 'Library', icon: 'library' },
  { id: 'songbook', label: 'Songbook', icon: 'songbook' },
  { id: 'queue', label: 'Queue', icon: 'queue' },
  { id: 'settings', label: 'Settings', icon: 'settings' },
]

export function TopChrome({
  activeTab,
  queueCount,
  profileLabel,
  profileReady,
  profileNeedsSetup,
  recordStudioOpen,
  isRecording,
  recordingElapsed,
  onSelectTab,
  onOpenProfileModal,
  onToggleRecordStudio,
  onMinimize,
  onMaximize,
  onClose,
}: TopChromeProps): React.ReactElement {
  return (
    <header className="chrome">
      <BrandMark />

      <nav className="chrome-tabs" aria-label="Primary navigation">
        {NAV_ITEMS.map((item) => (
          <button
            key={item.id}
            type="button"
            className="chrome-tab"
            aria-current={activeTab === item.id ? 'page' : undefined}
            title={item.label}
            onClick={() => onSelectTab(item.id)}
          >
            <Icon name={item.icon} />
            <span>{item.label}</span>
            {item.id === 'queue' && queueCount > 0 ? (
              <span className="chrome-tab-count mono">{queueCount}</span>
            ) : null}
          </button>
        ))}
      </nav>

      <div className="chrome-spacer" />

      <div className="chrome-actions">
        <button
          type="button"
          className={`chrome-pill profile${profileReady ? ' ready' : ''}${profileNeedsSetup ? ' needs-setup' : ''}`}
          onClick={onOpenProfileModal}
          disabled={isRecording}
          title="Device profile & timing calibration"
        >
          <span className="pill-dot" aria-hidden="true" />
          <Icon name="headphones" />
          <span className="chrome-pill-text">{profileLabel}</span>
        </button>

        <button
          type="button"
          className={`chrome-pill studio${isRecording ? ' live' : recordStudioOpen ? ' active' : ''}`}
          aria-pressed={recordStudioOpen}
          onClick={onToggleRecordStudio}
          title={recordStudioOpen ? 'Exit Record Studio' : 'Open Record Studio'}
        >
          <span className="studio-dot" aria-hidden="true" />
          <span>
            {isRecording
              ? `REC ${recordingElapsed}`
              : recordStudioOpen
                ? 'Record Studio'
                : 'Record'}
          </span>
        </button>
      </div>

      <div className="win-captions">
        <button type="button" onClick={onMinimize} aria-label="Minimize window">
          <Icon name="min" />
        </button>
        <button type="button" onClick={onMaximize} aria-label="Maximize or restore window">
          <Icon name="max" />
        </button>
        <button
          type="button"
          className="close-btn"
          onClick={onClose}
          aria-label="Close window"
        >
          <Icon name="close" />
        </button>
      </div>
    </header>
  )
}
