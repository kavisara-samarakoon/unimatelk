import { useSyncExternalStore } from 'react'

const storageKey = 'unimatelk-interface-animations'
const platform = matchMedia('(prefers-reduced-motion: no-preference) and (forced-colors: none)')
export const motionChange = 'unimatelk:interface-motion-change'

function readChoice() {
  try { return localStorage.getItem(storageKey) !== 'off' } catch { return true }
}

let choice = readChoice()

function getPreference() {
  return !platform.matches ? 'system' : choice ? 'on' : 'off'
}

export function motionEnabled() {
  return getPreference() === 'on'
}

function sync() {
  document.documentElement.dataset.interfaceMotion = motionEnabled() ? 'on' : 'off'
  document.dispatchEvent(new Event(motionChange))
}

export function setMotionPreference(enabled: boolean) {
  if (!platform.matches || enabled === choice) return
  choice = enabled
  try { localStorage.setItem(storageKey, enabled ? 'on' : 'off') } catch { /* Keep the current page choice. */ }
  sync()
}

function onStorage(event: StorageEvent) {
  if (event.key !== null && event.key !== storageKey) return
  choice = readChoice()
  sync()
}

platform.addEventListener('change', sync)
window.addEventListener('storage', onStorage)
sync()
import.meta.hot?.dispose(() => {
  platform.removeEventListener('change', sync)
  window.removeEventListener('storage', onStorage)
})

function subscribe(notify: () => void) {
  document.addEventListener(motionChange, notify)
  return () => document.removeEventListener(motionChange, notify)
}

export function useMotionPreference() {
  return useSyncExternalStore(subscribe, getPreference)
}
