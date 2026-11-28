import React, { useEffect, useRef } from 'react'
import { QUICK_SITES } from '@shared/constants'
import type { SingBrowserTelemetry } from '@shared/types'
import { Icon, type IconName } from './Icons'

interface SingStageHostProps {
  visible: boolean
  browser: SingBrowserTelemetry
  onNavigate: (url: string) => void
  onResetRestored: () => void
  onDismissHint: () => void
  onReloadAfterCrash: () => void
  onAddCurrentToQueue: () => void
}

const SITE_ICONS: IconName[] = ['sing', 'spark', 'disc', 'cloud']

export function SingStageHost({
  visible,
  browser,
  onNavigate,
  onResetRestored,
  onDismissHint,
  onReloadAfterCrash,
  onAddCurrentToQueue,
}: SingStageHostProps): React.ReactElement {
  const viewportRef = useRef<HTMLDivElement | null>(null)

  useEffect(() => {
    const syncVisibility = (): void => {
      void window.singcomfy.browser.setVisible(visible && !browser.crashed)
    }
    syncVisibility()
    return () => {
      void window.singcomfy.browser.setVisible(false)
    }
  }, [visible, browser.crashed])

  useEffect(() => {
    if (!visible || browser.crashed) return
    const el = viewportRef.current
    if (!el) return

    const pushBounds = (): void => {
      const rect = el.getBoundingClientRect()
      if (rect.width <= 0 || rect.height <= 0) return
      void window.singcomfy.browser.setBounds({
        x: Math.round(rect.left),
        y: Math.round(rect.top),
        width: Math.round(rect.width),
        height: Math.round(rect.height),
      })
    }

    pushBounds()
    const observer = new ResizeObserver(pushBounds)
    observer.observe(el)
    window.addEventListener('resize', pushBounds)
    return () => {
      observer.disconnect()
      window.removeEventListener('resize', pushBounds)
    }
  }, [visible, browser.crashed])

  const statusNotice =
    browser.restoredHint ??
    (browser.dspMode === 'cors_unsupported'
      ? 'This stream blocks browser audio FX'
      : browser.dspMode === 'unsupported'
        ? 'Web audio effects unsupported on this page'
        : null)

  return (
    <div className="sing-layout">
      <div className="sing-topbar">
        <div className="pill-row" role="group" aria-label="Quick karaoke sites">
          {QUICK_SITES.map((site, idx) => {
            const active = browser.url.startsWith(site.url)
            return (
              <button
                key={site.url}
                type="button"
                className="pill"
                aria-pressed={active}
                onClick={() => onNavigate(site.url)}
              >
                <Icon name={SITE_ICONS[idx] ?? 'sing'} />
                {site.label}
              </button>
            )
          })}
        </div>

        <div style={{ display: 'inline-flex', alignItems: 'center', gap: 6 }}>
          {statusNotice ? (
            <span className="badge gold" role="status">
              {statusNotice}
              {browser.restoredHint ? (
                <>
                  <button
                    type="button"
                    className="mini-chip"
                    onClick={onResetRestored}
                    style={{ marginInlineStart: 4 }}
                  >
                    Reset
                  </button>
                  <button
                    type="button"
                    className="icon-btn"
                    onClick={onDismissHint}
                    aria-label="Dismiss hint"
                    style={{ inlineSize: 20, minBlockSize: 20 }}
                  >
                    <Icon name="close" />
                  </button>
                </>
              ) : null}
            </span>
          ) : null}
          {browser.videoKey ? (
            <button
              type="button"
              className="btn-soft"
              onClick={onAddCurrentToQueue}
              title="Add current video to Up Next queue"
            >
              <Icon name="plus" />
              Queue
            </button>
          ) : null}
        </div>
      </div>

      <div ref={viewportRef} className="sing-viewport">
        {browser.crashed ? (
          <div className="sing-crash">
            <h3>The web page stopped unexpectedly</h3>
            <p style={{ color: 'var(--muted)', maxInlineSize: '42ch' }}>
              The embedded Chromium view closed. Reload to restore your karaoke session.
            </p>
            <button type="button" className="btn-primary" onClick={onReloadAfterCrash}>
              <Icon name="reload" />
              Reload Sing Browser
            </button>
          </div>
        ) : null}
      </div>
    </div>
  )
}
