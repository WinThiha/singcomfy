import React, { useEffect, useState } from 'react'
import type { SingBrowserTelemetry } from '@shared/types'
import { BrandMark, Icon } from './Icons'

interface TopChromeProps {
  browser: SingBrowserTelemetry
  isBookmarked: boolean
  onNavigate: (query: string, karaokeSuffix: boolean) => void
  onBack: () => void
  onForward: () => void
  onReload: () => void
  onToggleBookmark: () => void
  onMinimize: () => void
  onMaximize: () => void
  onClose: () => void
}

export function TopChrome({
  browser,
  isBookmarked,
  onNavigate,
  onBack,
  onForward,
  onReload,
  onToggleBookmark,
  onMinimize,
  onMaximize,
  onClose,
}: TopChromeProps): React.ReactElement {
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

  return (
    <header className="chrome">
      <BrandMark />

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

      <div className="chrome-actions">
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
