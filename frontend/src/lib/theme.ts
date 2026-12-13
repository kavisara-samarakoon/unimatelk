import { useSyncExternalStore } from 'react'
import { playSunriseBloom } from './sunriseBloom'

const themeChanged = 'unimatelk:theme-changed'

function readTheme() {
  return document.documentElement.dataset.theme === 'light' ? 'light' : 'dark'
}

function subscribe(onChange: () => void) {
  window.addEventListener(themeChanged, onChange)
  return () => window.removeEventListener(themeChanged, onChange)
}

export function toggleTheme(control: HTMLButtonElement) {
  const theme = readTheme() === 'dark' ? 'light' : 'dark'
  playSunriseBloom(control, theme, () => {
    document.documentElement.dataset.theme = theme
    try {
      localStorage.setItem('unimatelk-theme', theme)
    } catch {
      // Keep the in-page choice when storage is unavailable.
    }
    window.dispatchEvent(new Event(themeChanged))
  })
}

export function useTheme() {
  return useSyncExternalStore(subscribe, readTheme)
}
