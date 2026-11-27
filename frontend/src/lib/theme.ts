import { useEffect, useState } from 'react'

type Theme = 'light' | 'dark'
export type ThemePreference = Theme | 'system'
const key = 'unimatelk-theme'
const systemQuery = '(prefers-color-scheme: dark)'

function readPreference(): ThemePreference {
  try {
    const value = localStorage.getItem(key)
    if (value === 'light' || value === 'dark') return value
  } catch {
    // An explicit choice can still apply for this page visit.
  }
  return 'system'
}

export function useTheme() {
  const [preference, setPreference] = useState(readPreference)

  useEffect(() => {
    const media = matchMedia(systemQuery)
    function apply() {
      const theme = preference === 'system' ? (media.matches ? 'dark' : 'light') : preference
      document.documentElement.dataset.theme = theme
    }
    apply()
    if (preference !== 'system') return
    media.addEventListener('change', apply)
    return () => media.removeEventListener('change', apply)
  }, [preference])

  function choose(value: ThemePreference) {
    try {
      if (value === 'system') localStorage.removeItem(key)
      else localStorage.setItem(key, value)
    } catch {
      // Apply immediately even if persistence is disabled.
    }
    setPreference(value)
  }

  return { preference, choose }
}
