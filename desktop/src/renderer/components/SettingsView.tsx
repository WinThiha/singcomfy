import React, { useEffect, useState } from 'react'
import type { AppSettings, UpdateState } from '@shared/types'
import { Icon } from './Icons'
import { UpdateControls } from './UpdateBanner'

interface SettingsViewProps {
  settings: AppSettings
  updateState: UpdateState | null
  onUpdateSettings: (partial: Partial<AppSettings>) => void
  onSelectOutputDevice: (deviceId: string, label: string) => void
  onAddWatchedFolder: () => void
  onRemoveWatchedFolder: (folderPath: string) => void
  onExportJson: () => void
  onImportJson: () => void
}

interface AudioOutputOption {
  deviceId: string
  label: string
}

export function SettingsView({
  settings,
  updateState,
  onUpdateSettings,
  onSelectOutputDevice,
  onAddWatchedFolder,
  onRemoveWatchedFolder,
  onExportJson,
  onImportJson,
}: SettingsViewProps): React.ReactElement {
  const [outputs, setOutputs] = useState<AudioOutputOption[]>([
    { deviceId: '', label: 'System Default Output' },
  ])

  useEffect(() => {
    let active = true
    const loadDevices = async (): Promise<void> => {
      try {
        if (!navigator.mediaDevices?.enumerateDevices) return
        const devices = await navigator.mediaDevices.enumerateDevices()
        const sinks = devices
          .filter((d) => d.kind === 'audiooutput')
          .map((d, idx) => ({
            deviceId: d.deviceId,
            label: d.label || (d.deviceId === 'default' ? 'System Default Output' : `Output Device ${idx + 1}`),
          }))
        if (active && sinks.length > 0) {
          setOutputs([{ deviceId: '', label: 'System Default Output' }, ...sinks.filter((s) => s.deviceId !== 'default')])
        }
      } catch {
        // Fallback to default device
      }
    }
    void loadDevices()
    navigator.mediaDevices?.addEventListener?.('devicechange', loadDevices)
    return () => {
      active = false
      navigator.mediaDevices?.removeEventListener?.('devicechange', loadDevices)
    }
  }, [])

  return (
    <div className="pane-inner">
      <div className="view-header">
        <h2>Settings</h2>
      </div>

      <section className="card-box">
        <div className="ctrl-head">
          <strong style={{ fontSize: '0.84rem' }}>App Updates</strong>
          <button
            type="button"
            className="btn-soft"
            disabled={!updateState || ['checking', 'downloading', 'installing'].includes(updateState.status)}
            onClick={() => void window.singcomfy.updater.check().catch((error) => console.error('Update check failed', error))}
          >
            Check for updates
          </button>
        </div>
        {updateState && (
          <>
            <p className="update-version">SingComfy v{updateState.currentVersion}</p>
            <UpdateControls state={updateState} />
          </>
        )}
      </section>

      <section className="card-box">
        <strong style={{ fontSize: '0.84rem' }}>Audio Output Device</strong>
        <p style={{ fontSize: '0.76rem', color: 'var(--muted)' }}>
          Routes Sing Browser and Local Library audio to a specific system playback device.
        </p>
        <select
          className="sc-select"
          aria-label="Audio output device"
          value={settings.outputDeviceId}
          onChange={(e) => {
            const id = e.target.value
            const opt = outputs.find((o) => o.deviceId === id)
            onSelectOutputDevice(id, opt?.label ?? 'System Default Output')
          }}
        >
          {outputs.map((o) => (
            <option key={o.deviceId || 'default'} value={o.deviceId}>
              {o.label}
            </option>
          ))}
        </select>
      </section>

      <section className="card-box">
        <div className="switch-row">
          <div>
            <strong style={{ fontSize: '0.84rem' }}>Global Hotkeys</strong>
            <p style={{ fontSize: '0.74rem', color: 'var(--muted)', marginBlockStart: 2 }}>
              Control pitch, vocal removal, playback, and A–B loop even while another window is focused.
            </p>
          </div>
          <button
            type="button"
            className="switch"
            aria-label="Enable global hotkeys"
            aria-pressed={settings.globalHotkeysEnabled}
            onClick={() => onUpdateSettings({ globalHotkeysEnabled: !settings.globalHotkeysEnabled })}
          />
        </div>
        <p style={{ fontSize: '0.74rem', color: 'var(--muted)' }}>
          <code className="mono">Ctrl+Alt+↑/↓</code> Key ±1 ·{' '}
          <code className="mono">Ctrl+Alt+Shift+↑/↓</code> Key ±½ ·{' '}
          <code className="mono">Ctrl+Alt+0</code> Reset Key ·{' '}
          <code className="mono">Ctrl+Alt+V</code> Vocal ·{' '}
          <code className="mono">Ctrl+Alt+Space</code> Play/Pause ·{' '}
          <code className="mono">Ctrl+Alt+A/B/X</code> Loop
        </p>
        <p style={{ fontSize: '0.72rem', color: 'var(--subtle)' }}>
          On Linux, some Ctrl+Alt+↑/↓ shortcuts may be reserved by your desktop environment, and
          Wayland sessions can restrict global shortcuts.
        </p>
      </section>

      <section className="card-box">
        <div className="ctrl-head">
          <strong style={{ fontSize: '0.84rem' }}>Watched Library Folders</strong>
          <button type="button" className="btn-soft" onClick={onAddWatchedFolder}>
            <Icon name="plus" />
            Add folder
          </button>
        </div>
        {settings.watchedFolders.length === 0 ? (
          <p style={{ fontSize: '0.76rem', color: 'var(--muted)' }}>No watched folders configured.</p>
        ) : (
          <div style={{ display: 'grid', gap: 6 }}>
            {settings.watchedFolders.map((dir) => (
              <div key={dir} className="track-item">
                <Icon name="folder" />
                <span className="song-text url-text" style={{ fontSize: '0.76rem' }}>
                  {dir}
                </span>
                <button
                  type="button"
                  className="icon-btn"
                  aria-label={`Remove folder ${dir}`}
                  onClick={() => onRemoveWatchedFolder(dir)}
                >
                  <Icon name="trash" />
                </button>
              </div>
            ))}
          </div>
        )}
      </section>

      <section className="card-box">
        <strong style={{ fontSize: '0.84rem' }}>Songbook, Key Memory &amp; EQ Backup</strong>
        <p style={{ fontSize: '0.76rem', color: 'var(--muted)' }}>
          Export or import your saved songs, per-song keys (<code className="mono">yt:</code>,{' '}
          <code className="mono">web:</code>, <code className="mono">local:</code>), and custom EQ
          presets as portable JSON.
        </p>
        <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
          <button type="button" className="btn-soft" onClick={onExportJson}>
            <Icon name="download" />
            Export JSON
          </button>
          <button type="button" className="btn-soft" onClick={onImportJson}>
            <Icon name="upload" />
            Import JSON
          </button>
        </div>
      </section>
    </div>
  )
}
