import { useEffect, useState, type ComponentProps, type ReactNode } from 'react'
import { Link } from 'react-router'
import { useTheme } from '../lib/theme'
import { api } from '../lib/api'
import googleMark from '../assets/google/google-g.png'
import googleDarkMark from '../assets/google/google-g-dark.png'
import { ThemeToggle } from './ThemeToggle'
import { BrandWordmark } from './ui'
import '../styles/entry.css'

const sizes = '(max-width: 47.5rem) min(100vw, 420px), min(1672px, max(100vw, 177.7svh))'

type EntryKind = 'signin' | 'register' | 'onboarding'

const content = {
  signin: {
    heading: 'Welcome back to ', accent: 'UniMateLK',
    detail: 'Find compatible roommates and pick up your conversations.',
    benefits: ['Find roommates', 'Built-in chat', 'Privacy controls'],
  },
  register: {
    heading: 'Find your people. ', accent: 'Feel at home.',
    detail: 'Create an account to discover compatible roommates and connect with other students.',
    benefits: ['Meet students', 'Compare preferences', 'Choose what to share'],
  },
  onboarding: {
    heading: 'Let’s set up your ', accent: 'roommate match.',
    detail: 'Add your campus details and the living preferences that matter to you.',
    benefits: ['Campus discovery', 'Living preferences', 'Better conversations'],
  },
} satisfies Record<EntryKind, { heading: string; accent: string; detail: string; benefits: string[] }>

function EntryArt({ theme, bedroom }: { theme: 'light' | 'dark'; bedroom: boolean }) {
  const path = import.meta.env.BASE_URL + (bedroom ? 'coastal-bedroom/bedroom-' : 'coastal-aurora/campus-') + theme
  const srcSet = (format: 'avif' | 'webp') => [768, 1280, 1672].map(width => `${path}-${width}.${format} ${width}w`).join(', ')
  const [failedSource, setFailedSource] = useState('')
  const failed = failedSource === path

  return (
    <div className="entry-art" aria-hidden="true">
      <picture>
        <source type="image/avif" srcSet={srcSet('avif')} sizes={sizes} />
        <source type="image/webp" srcSet={srcSet('webp')} sizes={sizes} />
        <img alt="" width={1672} height={941} fetchPriority="high" decoding="async"
          className={failed ? 'entry-image-failed' : undefined}
          onLoad={() => setFailedSource('')} onError={() => setFailedSource(path)} />
      </picture>
    </div>
  )
}

function EntryWaves() {
  return (
    <svg className="entry-waves" viewBox="0 0 1440 150" preserveAspectRatio="none" aria-hidden="true">
      <path d="M0 33C175 25 267 126 446 120s237-72 359-58c116 13 148 70 293 49 137-20 212-73 342-43v82H0Z" />
      <path d="M0 112c180-73 283-58 453-9 120 35 215 61 366 33 156-29 268-67 621-32v46H0Z" />
    </svg>
  )
}

export function EntryLayout({ kind, actions, children, standalone = false, brandOnly = false }: {
  kind: EntryKind; actions?: ReactNode; children: ReactNode; standalone?: boolean; brandOnly?: boolean
}) {
  const theme = useTheme()
  const entry = content[kind]
  const onboarding = kind === 'onboarding'

  return (
    <div className={`entry entry--${kind}`}>
      <EntryArt theme={theme} bedroom={onboarding} />
      {!onboarding && <EntryWaves />}
      <a className="entry-skip" href="#main-content">Skip to main content</a>
      <header className="entry-tools">
        {actions}
        <ThemeToggle className="entry-theme" />
      </header>

      <main className="entry-main" id="main-content" tabIndex={-1}>
        <div className="entry-copy">
          <Link to="/" reloadDocument={standalone} className="entry-brand" aria-label="UniMateLK home">
            <BrandWordmark />
          </Link>
          {!brandOnly && <>
            <p className="entry-story">{entry.heading}<span>{entry.accent}</span></p>
            <p className="entry-description">{entry.detail}</p>
            <ul className="entry-benefits">
              {entry.benefits.map(benefit => <li key={benefit}>{benefit}</li>)}
            </ul>
          </>}
        </div>
        {children}
      </main>
    </div>
  )
}

export function PasswordInput({ label, id, ...props }: Omit<ComponentProps<'input'>, 'type' | 'id'> & { label: string; id: string }) {
  const [visible, setVisible] = useState(false)
  return (
    <div className="entry-password">
      <input {...props} id={id} type={visible ? 'text' : 'password'} />
      <button type="button" aria-label={`${visible ? 'Hide' : 'Show'} ${label}`} aria-controls={id}
        onClick={() => setVisible(shown => !shown)}>
        <svg viewBox="0 0 24 24" aria-hidden="true" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round">
          <path d="M2 12s3.6-6 10-6 10 6 10 6-3.6 6-10 6-10-6-10-6Z" />
          <circle cx="12" cy="12" r="2.4" />
          {visible && <path d="m4 4 16 16" />}
        </svg>
      </button>
    </div>
  )
}

export function GoogleHandoff({ next, pending: waitingForSession = false }: { next?: string; pending?: boolean }) {
  const theme = useTheme()
  const [available, setAvailable] = useState<boolean | null>(null)

  useEffect(() => {
    const controller = new AbortController()
    void api.googleAvailability(controller.signal).then(
      enabled => { if (!controller.signal.aborted) setAvailable(enabled) },
      () => { if (!controller.signal.aborted) setAvailable(false) },
    )
    return () => controller.abort()
  }, [])

  if (available === false) return null
  const pending = waitingForSession || available === null
  const href = '/oauth2/authorization/google' + (next ? `?next=${encodeURIComponent(next)}` : '')
  return (
    <div className={pending ? 'entry-provider entry-provider--pending' : 'entry-provider'} inert={pending}>
      <div className="entry-divider"><span>or</span></div>
      <a className="btn btn--full entry-google" href={pending ? undefined : href}>
        <img src={theme === 'dark' ? googleDarkMark : googleMark} alt="" width={20} height={20} />
        Continue with Google
      </a>
    </div>
  )
}
