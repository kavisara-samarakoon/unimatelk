import { useEffect, useRef, useState } from 'react'
import { Link } from 'react-router'
import { Action } from '../components/Action'
import { useTheme } from '../lib/theme'
import { useEntrance } from '../motion/useEntrance'

const desktop = '(min-width: 761px)'

export function LandingPage() {
  const scene = useEntrance<HTMLDivElement>()
  const { preference, choose } = useTheme()
  const [compact, setCompact] = useState(() => !matchMedia(desktop).matches)
  const [menuOpen, setMenuOpen] = useState(false)
  const menuButton = useRef<HTMLButtonElement>(null)
  const about = useRef<HTMLDialogElement>(null)

  useEffect(() => {
    const wide = matchMedia(desktop)
    function closeOnDesktop(event: MediaQueryListEvent) {
      setCompact(!event.matches)
      if (event.matches) setMenuOpen(false)
    }
    wide.addEventListener('change', closeOnDesktop)
    return () => wide.removeEventListener('change', closeOnDesktop)
  }, [])

  function showAbout() {
    if (menuOpen) menuButton.current?.focus()
    setMenuOpen(false)
    about.current?.showModal()
  }

  return (
    <div className="coast" ref={scene} onKeyDown={(event) => {
      if (event.key === 'Escape' && menuOpen) {
        setMenuOpen(false)
        menuButton.current?.focus()
      }
    }}>
      <div className="coast-art" aria-hidden="true" />
      <a className="skip-link" href="#main-content">Skip to content</a>
      <div className="coast-frame">
        <header className="masthead">
          <Link to="/" className="brand" aria-label="UniMateLK home" onClick={() => setMenuOpen(false)}>
            <svg aria-hidden="true" viewBox="0 0 38 38" fill="none">
              <path d="M19 2v34M2 19h34M7 7l24 24M7 31 31 7" stroke="currentColor" strokeWidth="3.3" />
            </svg>
            <span>UniMate<span className="brand-accent">LK</span></span>
          </Link>
          <button type="button" className="menu-button" ref={menuButton} aria-expanded={menuOpen}
            aria-controls="primary-navigation" onClick={() => setMenuOpen(!menuOpen)}>
            Menu
          </button>
          <nav id="primary-navigation" aria-label="Main navigation" inert={compact && !menuOpen} className={menuOpen ? 'navigation is-open' : 'navigation'}>
            <Link to="/" aria-current="page" onClick={() => {
              if (menuOpen) menuButton.current?.focus()
              setMenuOpen(false)
            }}>Home</Link>
            <Link to="/discover" onClick={() => {
              if (menuOpen) menuButton.current?.focus()
              setMenuOpen(false)
            }}>Discover</Link>
            <button type="button" onClick={showAbout}>About</button>
          </nav>
          <Action to="/signin">Sign in</Action>
        </header>

        <main id="main-content" className="hero" tabIndex={-1}>
          <p className="eyebrow">Your campus. Your people.</p>
          <h1>Find your people.<br /><span>Feel at home.</span></h1>
          <p className="intro">Meet compatible roommates, discover genuine connections, and make university life a little easier.</p>
          <div className="hero-actions">
            <Action to="/discover">Find your roommate</Action>
            <Action to="/dashboard" kind="secondary">Explore UniMateLK</Action>
          </div>
        </main>

        <footer className="coast-footer">
          <span>UniMateLK · Sri Lanka</span>
          <label className="theme-picker">
            <span className="sr-only">Color theme</span>
            <select value={preference} onChange={(event) => {
              const value = event.currentTarget.value
              if (value === 'system' || value === 'light' || value === 'dark') choose(value)
            }}>
              <option value="system">System</option>
              <option value="light">Light</option>
              <option value="dark">Dark</option>
            </select>
          </label>
          <span>Made for student life</span>
        </footer>
      </div>
      <dialog ref={about} aria-labelledby="about-title" className="about-dialog">
        <h2 id="about-title">About UniMateLK</h2>
        <p>UniMateLK helps university students in Sri Lanka find compatible roommates and connect with other students.</p>
        <form method="dialog"><button className="action action--primary">Close</button></form>
      </dialog>
    </div>
  )
}
