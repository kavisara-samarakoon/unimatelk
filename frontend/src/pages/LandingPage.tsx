import { useCoastalScroll } from '../motion/useCoastalScroll'
import { useEffect, useRef, useState, type MouseEvent, type ReactNode } from 'react'
import { Link, useNavigate } from 'react-router'
import { FlowIcon } from '../components/FlowIcon'
import { ThemeToggle } from '../components/ThemeToggle'
import { Action } from '../components/Action'
import { AuroraReflection, CoastalProgress, CoastalRipple, coastalRipple } from '../components/PremiumMotion'
import { BrandWordmark } from '../components/ui'
import { LandingFooter } from '../components/LandingFooter'
import { useSession } from '../lib/session'
import { useTheme } from '../lib/theme'

const dashboardPath = '/dashboard'
const desktop = '(min-width: 60.01rem)'
const imageSizes = '(max-width: 47.5rem) min(100vw, 420px), min(1672px, max(100vw, 177.7svh))'
const assetRoot = `${import.meta.env.BASE_URL}coastal-aurora/`

const features = [
  { icon: 'people', title: 'Smart matching', description: 'Find roommates with compatible habits' },
  { icon: 'chat', title: 'Built-in chat', description: 'Connect and plan after matching' },
  { icon: 'shield', title: 'Privacy controls', description: 'Choose when to share contact details' },
] as const

type IconName = typeof features[number]['icon'] | 'play' | 'menu' | 'close' | 'down'

const iconPaths: Record<IconName, ReactNode> = {
  people: <><circle cx="12" cy="8" r="3.2" /><path d="M6 20v-2a4 4 0 0 1 4-4h4a4 4 0 0 1 4 4v2ZM4 18H2v-1.5a4 4 0 0 1 3.2-3.9M20 18h2v-1.5a4 4 0 0 0-3.2-3.9M5.9 6a3 3 0 0 0 0 5M18.1 6a3 3 0 0 1 0 5" /></>,
  chat: <><path d="M20.5 11.5a8.5 8.5 0 0 1-8.5 8.5 9 9 0 0 1-3.8-.8L4 21l1.4-4.3a8.5 8.5 0 1 1 15.1-5.2Z" /><path d="M8.4 11.5h.2m3.3 0h.2m3.3 0h.2" strokeWidth="2.4" /></>,
  shield: <><path d="M12 22s7-3.2 7-10V5.5c-2.7 0-5-1.3-7-3.5-2 2.2-4.3 3.5-7 3.5V12c0 6.8 7 10 7 10Z" /><path d="m9 12 2 2 4-4" /></>,
  play: <><circle cx="12" cy="12" r="9" /><path d="m10 8 6 4-6 4Z" /></>,
  menu: <path d="M4 8h16M4 16h16" />,
  close: <path d="m6 6 12 12M18 6 6 18" />,
  down: <path d="m5 9 7 7 7-7" />,
}

function Icon({ name }: { name: IconName }) {
  return <svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round">{iconPaths[name]}</svg>
}

function CampusArtwork({ theme }: { theme: ReturnType<typeof useTheme> }) {
  const image = `${assetRoot}campus-${theme}`
  const srcSet = (format: 'avif' | 'webp') =>
    [768, 1280, 1672].map(width => `${image}-${width}.${format} ${width}w`).join(', ')

  return (
    <div className="coast-art" aria-hidden="true">
      <picture>
        <source type="image/avif" srcSet={srcSet('avif')} sizes={imageSizes} />
        <img
          alt="" width="1672" height="941" fetchPriority="high" decoding="async"
          srcSet={srcSet('webp')} sizes={imageSizes} src={`${image}-1280.webp`}
        />
      </picture>
    </div>
  )
}

function CoastalWaves() {
  return (
    <svg className="coast-waves" viewBox="0 0 1440 182" preserveAspectRatio="none" aria-hidden="true">
      <defs>
        <linearGradient id="coast-wave-back">
          <stop offset="0%" stopColor="var(--coast-wave-accent)" />
          <stop offset="58%" stopColor="var(--coast-wave-middle)" />
          <stop offset="100%" stopColor="var(--coast-wave-edge)" />
        </linearGradient>
        <linearGradient id="coast-wave-front" x2=".7" y2="1">
          <stop stopColor="var(--coast-wave-middle)" />
          <stop offset="1" stopColor="var(--coast-paper)" />
        </linearGradient>
      </defs>
      <path d="M0 22C186 36 257 120 423 113s222-67 337-47 137 68 272 53c151-18 253-80 408-36v99H0Z" fill="url(#coast-wave-back)" stroke="var(--coast-wave-line)" strokeWidth="1.4" vectorEffect="non-scaling-stroke" />
      <path d="M0 118c168-64 265-64 428-12 116 37 224 88 396 60 129-21 245-58 369-68 95-7 166-4 247 9v75H0Z" fill="url(#coast-wave-front)" stroke="var(--coast-wave-line)" strokeWidth="1.4" vectorEffect="non-scaling-stroke" />
    </svg>
  )
}

export function LandingPage() {
  const theme = useTheme()
  const session = useSession()
  const signedIn = session.status === 'authenticated'
  const checkingSession = session.status === 'idle' || session.status === 'loading'
  const navigate = useNavigate()
  const homeRequested = useRef(false)
  const main = useRef<HTMLElement>(null)
  useCoastalScroll(main)
  const [compact, setCompact] = useState(() => !matchMedia(desktop).matches)
  const [menuOpen, setMenuOpen] = useState(false)
  const menuButton = useRef<HTMLButtonElement>(null)
  const firstMenuLink = useRef<HTMLAnchorElement>(null)
  const focusMenuOnOpen = useRef(false)

  useEffect(() => {
    const wide = matchMedia(desktop)
    function syncViewport(event: MediaQueryListEvent) {
      setCompact(!event.matches)
      if (event.matches) setMenuOpen(false)
    }
    wide.addEventListener('change', syncViewport)
    return () => wide.removeEventListener('change', syncViewport)
  }, [])

  useEffect(() => {
    if (menuOpen && focusMenuOnOpen.current) firstMenuLink.current?.focus()
    focusMenuOnOpen.current = false
  }, [menuOpen])

  useEffect(() => {
    document.title = 'UniMateLK — Find your people'
  }, [])

  useEffect(() => {
    if (!menuOpen) return
    function dismissOnEscape(event: KeyboardEvent) {
      if (event.key !== 'Escape') return
      event.preventDefault()
      menuButton.current?.focus()
      setMenuOpen(false)
    }
    document.addEventListener('keydown', dismissOnEscape)
    return () => document.removeEventListener('keydown', dismissOnEscape)
  }, [menuOpen])

  useEffect(() => {
    if (checkingSession || !homeRequested.current) return
    homeRequested.current = false
    if (signedIn) void navigate(dashboardPath)
  }, [checkingSession, signedIn, navigate])

  function closeMenu() {
    homeRequested.current = false
    if (menuOpen) menuButton.current?.focus()
    setMenuOpen(false)
  }

  function openHome(event: MouseEvent<HTMLAnchorElement>) {
    closeMenu()
    if (checkingSession && !event.defaultPrevented && event.button === 0 &&
        !event.metaKey && !event.ctrlKey && !event.shiftKey && !event.altKey) {
      // The initial session read already owns this decision. Keep the intent until it settles.
      event.preventDefault()
      homeRequested.current = true
    }
  }

  const homePath = signedIn || checkingSession ? dashboardPath : '/'
  const homeIsCurrent = homePath === '/'
  const accountAction = signedIn ? 'Open dashboard' : 'Create account'
  const accountPath = signedIn ? dashboardPath : '/register'

  return (
    <div className="coast">
      <CoastalProgress />
      <a className="coast-skip" href="#main-content" tabIndex={0}>Skip to content</a>
      <header className="coast-header flow-header">
        <AuroraReflection menuOpen={menuOpen} />
        <Link to="/" className="app-brand flow-brand" aria-label="UniMateLK home" onClick={closeMenu}>
          <BrandWordmark />
        </Link>
        <nav id="primary-navigation" aria-label="Main navigation" inert={compact && !menuOpen}
          className={menuOpen ? 'coast-nav flow-nav is-open' : 'coast-nav flow-nav'}>
          {homeIsCurrent && <span className="flow-nav-indicator" aria-hidden="true" />}
          <Link to={homePath} ref={firstMenuLink} className="coast-home" aria-current={homeIsCurrent ? 'page' : undefined} onClick={openHome}><FlowIcon name="home" /> Home</Link>
          <Link to="/discover" onClick={closeMenu}><FlowIcon name="discover" /> Discover</Link>
          <Link to="/safety" onClick={closeMenu}><Icon name="shield" /> Safety</Link>
          <div className="coast-menu-account">
            {!signedIn && <Link to="/signin" onClick={closeMenu}>Sign in</Link>}
            <Link to={accountPath} className="coast-nav-primary" onClick={closeMenu}>{accountAction}</Link>
          </div>
        </nav>
        <div className="coast-header-actions flow-tools">
          <ThemeToggle className="flow-theme" />
          <div className="coast-desktop-account">
            {!signedIn && <Link to="/signin" className="coast-signin">Sign in</Link>}
            <Link to={accountPath} className="coast-nav-primary">{accountAction}</Link>
          </div>
          <button type="button" className="coast-menu-toggle flow-account" ref={menuButton} aria-label="Menu" aria-expanded={menuOpen}
            aria-controls="primary-navigation" onClick={(event) => {
              focusMenuOnOpen.current = !menuOpen && event.detail === 0
              setMenuOpen(!menuOpen)
            }}>
            <Icon name={menuOpen ? 'close' : 'menu'} />
          </button>
        </div>
      </header>
      <main id="main-content" tabIndex={-1} ref={main}>
        <section className="coast-scene" aria-labelledby="coast-title">
          <CampusArtwork theme={theme} />
          <div className="coast-hero">
            <div className="coast-hero-copy">
              <p className="coast-kicker">Find · Connect · Share</p>
              <h1 id="coast-title">Find your ideal <br className="coast-desktop-break" /><span>university roommate.</span></h1>
              <p className="coast-intro">Find compatible roommates, connect with university students and make campus life easier.</p>
              <div className="coast-hero-actions">
                <Action to={accountPath} {...coastalRipple}>
                  {signedIn ? 'Open dashboard' : 'Get started'}<CoastalRipple />
                </Action>
                <a className="action action--secondary" href="#how-it-works"><Icon name="play" /> See how it works</a>
              </div>
            </div>
            <ul className="coast-features coast-glass" aria-label="UniMateLK features">
              {features.map(({ icon, title, description }) => (
                <li key={icon}>
                  <span className={`coast-feature-icon coast-feature-icon--${icon}`}><Icon name={icon} /></span>
                  <div><strong>{title}</strong><p>{description}</p></div>
                </li>
              ))}
            </ul>
          </div>
          <CoastalWaves />
          <a className="coast-scroll" href="#how-it-works">
            <span className="coast-scroll-mark" aria-hidden="true" />
            <span>Scroll to explore</span>
            <Icon name="down" />
          </a>
        </section>

        <div className="coast-content">
          <section className="coast-section coast-process" id="how-it-works" tabIndex={-1} aria-labelledby="coast-process-title">
            <div data-coastal-scroll>
              <p className="coast-kicker">How it works</p>
              <h2 id="coast-process-title">Find someone who fits your routine.</h2>
            </div>
            <ol data-coastal-scroll-group>
              <li data-coastal-scroll><h3>Set up your profile</h3><p>Share what matters to you, from sleep schedules to how quiet you like your room.</p></li>
              <li data-coastal-scroll><h3>Discover compatible roommates</h3><p>Browse suggestions and compare shared preferences before sending a request.</p></li>
              <li data-coastal-scroll><h3>Start a conversation</h3><p>Once a request is accepted, use built-in chat to talk through your plans.</p></li>
            </ol>
          </section>

          <section className="coast-section coast-details" data-coastal-scroll-group aria-label="Discovery and privacy">
            <article data-coastal-scroll>
              <span className="coast-feature-icon"><Icon name="people" /></span>
              <h2>Match on the details that matter.</h2>
              <p>See how your routines and living preferences compare, and use filters to focus your search.</p>
              <Link to="/discover" className="coast-text-link">Discover roommates <span aria-hidden="true">→</span></Link>
            </article>
            <article data-coastal-scroll>
              <span className="coast-feature-icon coast-feature-icon--chat"><Icon name="shield" /></span>
              <h2>Connect at your own pace.</h2>
              <p>Chat after a match. Choose whether to share your contact details, and block or report an account when needed.</p>
              <Link to="/safety" className="coast-text-link">Explore safety controls <span aria-hidden="true">→</span></Link>
            </article>
          </section>

          <section className="coast-invite" data-coastal-scroll aria-labelledby="coast-invite-title">
            <h2 id="coast-invite-title">Ready to find a roommate?</h2>
            <Action to={accountPath}>{accountAction}</Action>
          </section>
        </div>
      </main>
      <LandingFooter />
    </div>
  )
}
