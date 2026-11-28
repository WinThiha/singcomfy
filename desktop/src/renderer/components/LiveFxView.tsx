import React from 'react'
import { Icon } from './Icons'

export function LiveFxView(): React.ReactElement {
  return (
    <div className="pane-inner">
      <div className="view-header">
        <h2>Windows Live FX</h2>
        <span className="badge gold">Phase 3 · Rust WASAPI Engine</span>
      </div>

      <section className="card-box">
        <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
          <span className="art-thumb">
            <Icon name="live" />
          </span>
          <div>
            <h3 style={{ fontSize: '0.95rem' }}>System-Wide Key &amp; Vocal FX for External Apps</h3>
            <p style={{ fontSize: '0.78rem', color: 'var(--muted)', marginBlockStart: 2 }}>
              Process Spotify, Chrome, Tidal, Discord, and any other Windows app through native
              Signalsmith Stretch + 160 Hz vocal removal + 10-band EQ.
            </p>
          </div>
        </div>
      </section>

      <section className="card-box">
        <strong style={{ fontSize: '0.82rem' }}>Planned Routing Architecture (SPEC.md §4.4)</strong>
        <ul style={{ paddingInlineStart: 18, display: 'grid', gap: 6, color: 'var(--muted)', fontSize: '0.78rem' }}>
          <li>
            <strong style={{ color: 'var(--text)' }}>Tier 1 — Guided Virtual Cable (Zero Echo):</strong>{' '}
            Auto-detects VB-Cable, switches default Windows output with atomic crash-safe recovery,
            and renders shifted audio to your speakers or headphones.
          </li>
          <li>
            <strong style={{ color: 'var(--text)' }}>Tier 2 — Driverless Fallback:</strong>{' '}
            Dual-output loopback and Windows 10/11 per-app process loopback for multi-output setups.
          </li>
          <li>
            <strong style={{ color: 'var(--text)' }}>Double-Processing Guard:</strong>{' '}
            Automatically bypasses Sing Browser and Local Library DSP whenever Live FX is active.
          </li>
        </ul>
      </section>
    </div>
  )
}
