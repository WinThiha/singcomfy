import { globalShortcut } from 'electron'

export type TransportHotkey = 'togglePlay' | 'setLoopA' | 'setLoopB' | 'clearLoop'

interface HotkeyActions {
  stepPitch(delta: number): void
  resetPitch(): void
  toggleVocal(): void
  transport(action: TransportHotkey): void
}

export class GlobalHotkeys {
  private registered = new Set<string>()

  constructor(private readonly actions: HotkeyActions) {}

  enable(): string[] {
    const bindings: [string, () => void][] = [
      ['Up', () => this.actions.stepPitch(1)],
      ['Down', () => this.actions.stepPitch(-1)],
      ['Shift+Up', () => this.actions.stepPitch(0.5)],
      ['Shift+Down', () => this.actions.stepPitch(-0.5)],
      ['0', () => this.actions.resetPitch()],
      ['V', () => this.actions.toggleVocal()],
      ['Space', () => this.actions.transport('togglePlay')],
      ['A', () => this.actions.transport('setLoopA')],
      ['B', () => this.actions.transport('setLoopB')],
      ['X', () => this.actions.transport('clearLoop')],
    ]
    const unavailable: string[] = []
    for (const [key, callback] of bindings) {
      const shortcut = 'CommandOrControl+Alt+' + key
      if (this.registered.has(shortcut)) continue
      try {
        if (globalShortcut.register(shortcut, callback)) {
          this.registered.add(shortcut)
          continue
        }
      } catch {
        // A shortcut can be unavailable or reserved by the OS or desktop environment.
      }
      unavailable.push('Ctrl+Alt+' + key)
    }
    return unavailable
  }

  disable(): void {
    for (const shortcut of this.registered) globalShortcut.unregister(shortcut)
    this.registered.clear()
  }
}
