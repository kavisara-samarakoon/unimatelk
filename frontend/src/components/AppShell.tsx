import { useEffect, useRef, useState, type ReactNode } from 'react'
import { Link, NavLink, useNavigate } from 'react-router'
import { useSession } from '../lib/session'
import { useTheme, type ThemePreference } from '../lib/theme'
import { Avatar, BrandWordmark, Button } from './ui'

const PRIMARY_NAV = [
  { to: '/dashboard', label: 'Dashboard' },
  { to: '/discover', label: 'Discover' },
  { to: '/friends', label: 'Friends' },
  { to: '/requests', label: 'Requests' },
  { to: '/messages', label: 'Messages' },
  { to: '/profile', label: 'Profile' },
  { to: '/preferences', label: 'Preferences' },
  { to: '/safety', label: 'Safety' },
] as const

export function AppShell({
  title,
  eyebrow,
  subtitle,
  actions,
  compactHeader = false,
  mobileThreadMode = false,
  children,
}: {
  title: string
  eyebrow?: string
  subtitle?: string
  actions?: ReactNode
  compactHeader?: boolean
  mobileThreadMode?: boolean
  children: ReactNode
}) {
  const session = useSession()
  const { preference, choose } = useTheme()
  const navigate = useNavigate()
  const [drawerOpen, setDrawerOpen] = useState(false)
  const [signingOut, setSigningOut] = useState(false)
  const menuButtonRef = useRef<HTMLButtonElement>(null)
  const closeButtonRef = useRef<HTMLButtonElement>(null)

  const user = session.status === 'authenticated' ? session.user : null

  useEffect(() => {
    document.title = `${title} — UniMateLK`
  }, [title])

  useEffect(() => {
    if (!drawerOpen) return
    closeButtonRef.current?.focus()
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        setDrawerOpen(false)
        menuButtonRef.current?.focus()
      }
    }
    window.addEventListener('keydown', onKeyDown)
    return () => window.removeEventListener('keydown', onKeyDown)
  }, [drawerOpen])

  function closeDrawer(restoreFocus = false) {
    setDrawerOpen(false)
    if (restoreFocus) {
      menuButtonRef.current?.focus()
    }
  }

  async function handleSignOut() {
    if (signingOut) return
    setSigningOut(true)
    try {
      await session.logout()
      navigate('/signin', { replace: true })
    } finally {
      setSigningOut(false)
    }
  }

  return (
    <div className="app-shell">
      <a className="app-skip" href="#main-content">Skip to main content</a>

      <header className="app-header">
        <div className="app-header-inner">
          <div className="app-brand-group">
            <button
              ref={menuButtonRef}
              type="button"
              className="app-menu-toggle"
              aria-label="Open navigation menu"
              aria-expanded={drawerOpen}
              aria-controls="mobile-app-drawer"
              onClick={() => setDrawerOpen(true)}
            >
              <svg aria-hidden="true" width="20" height="20" viewBox="0 0 24 24" fill="none">
                <path d="M4 7h16M4 12h16M4 17h16" stroke="currentColor" strokeWidth="2.1" strokeLinecap="round" />
              </svg>
            </button>

            <Link to="/dashboard" className="app-brand">
              <BrandWordmark />
            </Link>

            <nav className="app-nav" aria-label="Application navigation">
              {PRIMARY_NAV.map((item) => (
                <NavLink key={item.to} to={item.to} className="app-nav-link">
                  {item.label}
                </NavLink>
              ))}
              {user?.approvedAdmin && (
                <NavLink to="/admin" className="app-nav-link">Admin</NavLink>
              )}
            </nav>
          </div>

          <div className="app-header-actions">
            {user && (
              <Link to="/profile" className="app-user-chip" title={user.email}>
                <Avatar src={user.picture} name={user.name} size="sm" />
                <span className="app-user-chip-name">{user.name}</span>
              </Link>
            )}
            <Button
              type="button"
              kind="secondary"
              size="sm"
              className="btn--desktop-only"
              loading={signingOut}
              onClick={() => void handleSignOut()}
            >
              {signingOut ? 'Signing out...' : 'Sign out'}
            </Button>
          </div>
        </div>
      </header>

      {drawerOpen && (
        <div
          className="app-drawer-backdrop"
          onClick={(event) => {
            if (event.target === event.currentTarget) closeDrawer(true)
          }}
        >
          <aside
            id="mobile-app-drawer"
            className="app-drawer"
            role="dialog"
            aria-modal="true"
            aria-label="Mobile navigation"
          >
            <div className="app-drawer-head">
              <span className="app-brand">
                <BrandWordmark />
              </span>
              <button
                ref={closeButtonRef}
                type="button"
                className="btn btn--ghost btn--sm"
                aria-label="Close navigation menu"
                onClick={() => closeDrawer(true)}
              >
                Close
              </button>
            </div>

            {user && (
              <div className="match-card-person">
                <Avatar src={user.picture} name={user.name} size="sm" />
                <div>
                  <div className="field-label">{user.name}</div>
                  <div className="app-caption">{user.email}</div>
                </div>
              </div>
            )}

            <p className="app-drawer-section-label">Workspace</p>
            <nav className="app-drawer-nav" aria-label="Mobile workspace links">
              {PRIMARY_NAV.map((item) => (
                <NavLink
                  key={item.to}
                  to={item.to}
                  className="app-nav-link"
                  onClick={() => closeDrawer(false)}
                >
                  {item.label}
                </NavLink>
              ))}
              {user?.approvedAdmin && (
                <NavLink
                  to="/admin"
                  className="app-nav-link"
                  onClick={() => closeDrawer(false)}
                >
                  Admin
                </NavLink>
              )}
            </nav>

            <hr className="app-drawer-divider" />
            <label className="theme-select">
              <span>Theme</span>
              <select
                aria-label="Theme"
                value={preference}
                onChange={(event) => choose(event.target.value as ThemePreference)}
              >
                <option value="system">System</option>
                <option value="light">Light</option>
                <option value="dark">Dark</option>
              </select>
            </label>

            <Button
              type="button"
              kind="secondary"
              fullWidth
              loading={signingOut}
              onClick={() => void handleSignOut()}
            >
              {signingOut ? 'Signing out...' : 'Sign out'}
            </Button>
          </aside>
        </div>
      )}

      <main
        id="main-content"
        className={
          mobileThreadMode
            ? 'app-main app-main--mobile-thread'
            : compactHeader
              ? 'app-main app-main--compact'
              : 'app-main'
        }
        tabIndex={-1}
        inert={drawerOpen}
      >
        {mobileThreadMode ? (
          <h1 className="app-sr-only">{title}</h1>
        ) : (
          <div className={compactHeader ? 'app-page-head app-page-head--compact' : 'app-page-head'}>
            <div>
              {eyebrow && <p className="app-eyebrow">{eyebrow}</p>}
              <h1 className="app-h1">{title}</h1>
              {subtitle && <p className="app-lead">{subtitle}</p>}
            </div>
            {actions && <div className="btn-row">{actions}</div>}
          </div>
        )}
        {children}
      </main>

      {!mobileThreadMode && (
        <footer className="app-footer" inert={drawerOpen}>
          <span>UniMateLK Student Roommate Finder</span>
          <div className="btn-row">
            <Link to="/" className="app-nav-link">Landing page</Link>
            <label className="theme-select">
              <span>Theme</span>
              <select
                aria-label="Color theme"
                value={preference}
                onChange={(event) => choose(event.target.value as ThemePreference)}
              >
                <option value="system">System</option>
                <option value="light">Light</option>
                <option value="dark">Dark</option>
              </select>
            </label>
          </div>
        </footer>
      )}
    </div>
  )
}
