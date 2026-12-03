import { useSyncExternalStore } from 'react'

const themeChanged = 'unimatelk:theme-changed'

function readTheme() {
  return document.documentElement.dataset.theme === 'light' ? 'light' : 'dark'
}

function subscribe(onChange: () => void) {
  window.addEventListener(themeChanged, onChange)
  return () => window.removeEventListener(themeChanged, onChange)
}

export function toggleTheme() {
  const next = readTheme() === 'dark' ? 'light' : 'dark'
  document.documentElement.dataset.theme = next
  try {
    localStorage.setItem('unimatelk-theme', next)
  } catch {
    // Keep the in-page choice when storage is unavailable.
  }
  window.dispatchEvent(new Event(themeChanged))
}

export function useTheme() {
  return useSyncExternalStore(subscribe, readTheme)
}
