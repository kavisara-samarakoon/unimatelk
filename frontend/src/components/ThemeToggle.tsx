import { useEffect } from 'react'
import { useLocation } from 'react-router'
import { prepareSunriseArtwork } from '../lib/sunriseBloom'
import { toggleTheme, useTheme } from '../lib/theme'

export function ThemeToggle({ className }: { className: string }) {
  const dark = useTheme() === 'dark'
  const { pathname } = useLocation()
  useEffect(() => prepareSunriseArtwork(), [pathname])

  return (
    <button type="button" className={className} aria-label={dark ? 'Switch to light theme' : 'Switch to dark theme'}
      onClick={event => toggleTheme(event.currentTarget)}>
      <svg aria-hidden="true" width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round">
        {dark
          ? <><circle cx="12" cy="12" r="4" /><path d="M12 2v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5m11 11L19 19m0-14-1.5 1.5m-11 11L5 19" /></>
          : <path d="M20.2 15a8.6 8.6 0 0 1-11.3-11 8.7 8.7 0 1 0 11.3 11Z" />}
      </svg>
    </button>
  )
}
