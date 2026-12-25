import React, { useEffect, useRef, useState } from 'react'
import { QUICK_SITES } from '@shared/constants'
import type { SingBrowserTelemetry } from '@shared/types'
import { Icon, type IconName } from './Icons'

interface SingStageHostProps {
  visible: boolean
  compact: boolean
  browser: SingBrowserTelemetry
  isBookmarked: boolean
  onNavigate: (urlOrQuery: string, karaokeSuffix: boolean) => void
  onBack: () => void
  onForward: () => void
  onReload: () => void
  onToggleBookmark: () => void
  onResetRestored: () => void
  onDismissHint: () => void
  onReloadAfterCrash: () => void
  onAddCurrentToQueue: () => void
}

const SITE_ICONS: IconName[] = ['sing', 'spark', 'disc', 'cloud']

export function SingStageHost({
  visible,
  compact,
  browser,
  isBookmarked,
  onNavigate,
  onBack,
  onForward,
  onReload,
  onToggleBookmark,
  onResetRestored,
  onDismissHint,
  onReloadAfterCrash,
  onAddCurrentToQueue,
}: SingStageHostProps): React.ReactElement {
  const viewportRef = useRef<HTMLDivElement | null>(null)
  const [inputValue, setInputValue] = useState(browser.url)
  const [dirty, setDirty] = useState(false)

  useEffect(() => {
    setInputValue(browser.url)
    setDirty(false)
  }, [browser.url])

  const submit = (karaokeSuffix: boolean): void => {
    const trimmed = inputValue.trim()
    if (!trimmed) return
    setDirty(false)
    onNavigate(trimmed, karaokeSuffix)
  }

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

    let raf = 0
    let lastKey = ''
    const pushBounds = (): void => {
      if (raf) return
      raf = requestAnimationFrame(() => {
        raf = 0
        const rect = el.getBoundingClientRect()
        if (rect.width <= 0 || rect.height <= 0) return
        const x = Math.round(rect.left)
        const y = Math.round(rect.top)
        const width = Math.round(rect.width)
        const height = Math.round(rect.height)
        const key = `${x},${y},${width},${height}`
        if (key === lastKey) return
        lastKey = key
        void window.singcomfy.browser.setBounds({ x, y, width, height })
      })
    }

    pushBounds()
    const observer = new ResizeObserver(pushBounds)
    observer.observe(el)
    window.addEventListener('resize', pushBounds)
    return () => {
      if (raf) cancelAnimationFrame(raf)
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
    <div className={`sing-layout${compact ? ' is-compact' : ''}`}>
      <div className="sing-topbar">
        <div className="chrome-nav">
          <button
            type="button"
            className="icon-btn"
            disabled={!browser.canGoBack}
            onClick={onBack}
            aria-label="Back"
            title="Back"
          >
            <Icon name="back" />
          </button>
          <button
            type="button"
            className="icon-btn"
            disabled={!browser.canGoForward}
            onClick={onForward}
            aria-label="Forward"
            title="Forward"
          >
            <Icon name="fwd" />
          </button>
          <button
            type="button"
            className="icon-btn"
            onClick={onReload}
            aria-label="Reload page"
            title="Reload"
          >
            <Icon name="reload" />
          </button>
        </div>

        <form
          className="address-form"
          onSubmit={(e) => {
            e.preventDefault()
            submit(false)
          }}
        >
          <Icon name="search" />
          <input
            type="text"
            value={inputValue}
            onChange={(e) => {
              setInputValue(e.target.value)
              setDirty(true)
            }}
            onFocus={(e) => {
              if (!dirty) e.currentTarget.select()
            }}
            placeholder="Search songs or paste https:// URL"
            aria-label="Search songs or enter HTTPS URL"
            autoComplete="off"
            spellCheck={false}
          />
          <button
            type="button"
            className="karaoke-chip"
            onMouseDown={(e) => e.preventDefault()}
            onClick={() => submit(true)}
            title="Search YouTube with karaoke appended"
          >
            + Karaoke
          </button>
        </form>

        <div className="sing-sites-row" role="group" aria-label="Quick karaoke sites">
          {QUICK_SITES.map((site, idx) => {
            const active = browser.url.startsWith(site.url)
            return (
              <button
                key={site.url}
                type="button"
                className="pill"
                aria-pressed={active}
                title={site.label}
                onClick={() => onNavigate(site.url, false)}
              >
                <Icon name={SITE_ICONS[idx] ?? 'sing'} />
                <span className="site-pill-label">{site.label}</span>
              </button>
            )
          })}
        </div>

        <div className="sing-actions">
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

          <button
            type="button"
            className={`icon-btn bordered${isBookmarked ? ' starred' : ''}`}
            onClick={onToggleBookmark}
            aria-label={isBookmarked ? 'Remove bookmark' : 'Bookmark current song'}
            aria-pressed={isBookmarked}
            title={isBookmarked ? 'Saved to Songbook' : 'Save to Songbook'}
          >
            <Icon name="star" />
          </button>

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
