import React from 'react'
import type { AppTab } from '@shared/types'
import { Icon, type IconName } from './Icons'

interface NavRailProps {
  activeTab: AppTab
  queueCount: number
  onSelectTab: (tab: AppTab) => void
}

const ITEMS: Array<{ id: AppTab; label: string; icon: IconName }> = [
  { id: 'sing', label: 'Sing', icon: 'sing' },
  { id: 'library', label: 'Library', icon: 'library' },
  { id: 'songbook', label: 'Songbook', icon: 'songbook' },
  { id: 'queue', label: 'Queue', icon: 'queue' },
  { id: 'support', label: 'Support', icon: 'heart' },
  { id: 'settings', label: 'Settings', icon: 'settings' },
]

export function NavRail({ activeTab, queueCount, onSelectTab }: NavRailProps): React.ReactElement {
  return (
    <nav className="rail" aria-label="Primary navigation">
      {ITEMS.map((item) => (
        <button
          key={item.id}
          type="button"
          className={item.id === 'support' ? 'nav-support' : undefined}
          aria-current={activeTab === item.id ? 'page' : undefined}
          aria-label={item.label}
          title={item.label}
          onClick={() => onSelectTab(item.id)}
        >
          <Icon name={item.icon} />
          <span className="nav-label">{item.label}</span>
          {item.id === 'queue' && queueCount > 0 ? (
            <span className="nav-count mono">{queueCount}</span>
          ) : null}
        </button>
      ))}
    </nav>
  )
}
