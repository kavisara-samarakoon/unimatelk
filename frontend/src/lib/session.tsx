import { createContext, useCallback, useContext, useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { Navigate, useLocation, useNavigate } from 'react-router'
import { api, ApiError, registerSessionRequestOwner, type CurrentUser } from './api'
import { AuroraCurrent } from '../app/AuroraCurrent'
import { cancelSunriseBloom } from './sunriseBloom'

type AccountRevocationAction = 'password' | 'sessions' | 'deletion'

type SessionState =
  | { status: 'idle' | 'loading'; user: null; error: null }
  | { status: 'authenticated'; user: CurrentUser; error: null }
  | { status: 'anonymous'; user: null; error: string | null; explicitLogout?: boolean; revocation?: AccountRevocationAction }
  | { status: 'restricted' | 'verification_required'; user: null; error: string }

type SessionContextValue = SessionState & {
  identityMode: 'checking' | 'compatibility' | 'enforcing' | 'unavailable'
  retryIdentityCheck: () => void
  logoutError: string | null
  clearLogoutError: () => void
  refresh: () => Promise<CurrentUser | null>
  authenticate: (submit: () => Promise<void>) => Promise<CurrentUser | null>
  hasExistingSession: () => Promise<boolean>
  logout: () => Promise<boolean>
  completeRevocation: (action: AccountRevocationAction) => void
}

const SessionContext = createContext<SessionContextValue | null>(null)
const initialState: SessionState = { status: 'idle', user: null, error: null }
type LogoutPhase = 'idle' | 'pending' | 'uncertain'

function restricted(error: ApiError): SessionState {
  return {
    status: 'restricted', user: null,
    error: error.serverMessage ?? 'Your account is restricted from signing in right now.',
  }
}

export function SessionProvider({ children }: { children: ReactNode }) {
  const location = useLocation()
  const { pathname } = location
  const publicForm = /^\/(?:signin|register)\/?$/i.test(pathname)
  const navigate = useNavigate()
  const navigateRef = useRef(navigate)
  const pathnameRef = useRef(pathname)
  useLayoutEffect(() => {
    navigateRef.current = navigate
    pathnameRef.current = pathname
  }, [navigate, pathname])
  const [state, setState] = useState(initialState)
  const [identityMode, setIdentityMode] = useState<SessionContextValue['identityMode']>('checking')
  const [identityCheck, setIdentityCheck] = useState(0)
  const current = useRef<SessionState>(initialState)
  const [phase, setPhase] = useState<LogoutPhase>('idle')
  const logoutPhase = useRef<LogoutPhase>('idle')
  const [logoutError, setLogoutError] = useState<string | null>(null)
  const generation = useRef(0)
  const [ownerVersion, setOwnerVersion] = useState(0)
  const latestRead = useRef<AbortController | null>(null)
  const logoutInFlight = useRef<Promise<boolean> | null>(null)
  const authenticationInFlight = useRef(false)

  const cancelRead = useCallback(() => {
    latestRead.current?.abort()
    latestRead.current = null
  }, [])

  useEffect(() => {
    if (!publicForm) return
    const controller = new AbortController()
    void api.identitySession(controller.signal).then(
      identity => { if (!controller.signal.aborted) setIdentityMode(identity === null ? 'compatibility' : 'enforcing') },
      () => { if (!controller.signal.aborted) setIdentityMode('unavailable') },
    )
    return () => controller.abort()
  }, [publicForm, identityCheck])

  const changeOwner = useCallback(() => {
    cancelSunriseBloom()
    generation.current++
    setOwnerVersion(generation.current)
    cancelRead()
  }, [cancelRead])

  const publish = useCallback((next: SessionState) => {
    if (current.current.status !== next.status || current.current.user?.userId !== next.user?.userId) {
      changeOwner()
    }
    current.current = next
    setState(next)
  }, [changeOwner])

  const setLogoutPhase = useCallback((next: LogoutPhase) => {
    logoutPhase.current = next
    setPhase(next)
  }, [])

  useLayoutEffect(() => registerSessionRequestOwner(() => {
    if (current.current.status !== 'authenticated' || logoutPhase.current !== 'idle') return
    const owner = generation.current
    const isCurrent = () => generation.current === owner && logoutPhase.current === 'idle'
    return {
      isCurrent,
      expire: () => {
        if (isCurrent()) publish({ status: 'anonymous', user: null, error: 'Your session expired. Sign in again to continue.' })
      },
    }
  }), [publish])

  const checkSession = useCallback(async (kind: 'initial' | 'refresh' | 'authentication' | 'recheck') => {
    if (logoutPhase.current === 'pending' ||
        (logoutPhase.current === 'uncertain' && kind !== 'recheck')) return null
    const owner = generation.current
    cancelRead()
    const controller = new AbortController()
    latestRead.current = controller
    const ownsRead = () => generation.current === owner && latestRead.current === controller
      && !controller.signal.aborted && logoutPhase.current !== 'pending'
    try {
      const user = await api.currentUser(controller.signal)
      if (!ownsRead()) return null
      publish({ status: 'authenticated', user, error: null })
      if (kind === 'recheck') {
        setLogoutPhase('idle')
        setLogoutError('Your session is still active on the server. Retry sign out to end it.')
      }
      return user
    } catch (error) {
      if (!ownsRead()) return null
      if (error instanceof ApiError && error.status === 401) {
        publish({ status: 'anonymous', user: null, error: null, explicitLogout: kind === 'recheck' })
        if (kind === 'recheck') {
          setLogoutError(null)
          setLogoutPhase('idle')
          navigateRef.current('/signin', { replace: true })
        }
      } else if (error instanceof ApiError && error.status === 403) {
        const identity = await api.identitySession(controller.signal).catch(() => null)
        if (!ownsRead()) return null
        publish(identity === 'verification_required'
          ? { status: identity, user: null, error: 'Email verification is required for this account.' }
          : restricted(error))
        if (kind === 'recheck') {
          setLogoutPhase('idle')
          setLogoutError('Sign-out could not be confirmed. Retry sign out.')
        }
      } else if (kind === 'recheck') {
        setLogoutError('Still unable to reach the server to verify whether sign-out completed.')
      } else if (kind !== 'refresh') {
        publish({ status: 'anonymous', user: null, error: error instanceof ApiError ? error.message : null })
      }
      return null
    } finally {
      if (latestRead.current === controller) latestRead.current = null
    }
  }, [cancelRead, publish, setLogoutPhase])

  useEffect(() => {
    if (current.current.status !== 'idle') return
    void checkSession('initial')
    return cancelRead
  }, [checkSession, cancelRead])

  // A completion from an earlier render cannot use a later session's authority.
  const refresh = async () => {
    if (ownerVersion !== generation.current || state.status !== 'authenticated' ||
        logoutPhase.current !== 'idle') return null
    return checkSession('refresh')
  }

  const authenticate = async (submit: () => Promise<void>) => {
    if (logoutPhase.current !== 'idle' || authenticationInFlight.current) return null
    authenticationInFlight.current = true
    changeOwner()
    const owner = generation.current
    try {
      await submit()
      if (generation.current !== owner) return null
      setLogoutError(null)
      return await checkSession('authentication')
    } catch (error) {
      if (generation.current === owner && current.current.status === 'idle') void checkSession('initial')
      throw error
    } finally {
      authenticationInFlight.current = false
    }
  }

  // Signup conflict also covers duplicate email. Inspect the session without adopting it or navigating.
  const hasExistingSession = async () => {
    if (logoutPhase.current !== 'idle') return false
    const owner = generation.current
    const ownsCheck = () => generation.current === owner && logoutPhase.current === 'idle'
    try {
      await api.currentUser()
      return ownsCheck()
    } catch (error) {
      return ownsCheck() && error instanceof ApiError && error.status === 403
    }
  }

  const logout = (): Promise<boolean> => {
    if (logoutInFlight.current) return logoutInFlight.current

    changeOwner()
    setLogoutPhase('pending')
    setLogoutError(null)

    function confirmLogout() {
      publish({ status: 'anonymous', user: null, error: null, explicitLogout: true })
      if (pathnameRef.current !== '/signin') navigateRef.current('/signin', { replace: true })
      return true
    }

    const operation = (async () => {
      try {
        await api.logout()
        return confirmLogout()
      } catch (logoutFailure) {
        try {
          const user = await api.currentUser()
          publish({ status: 'authenticated', user, error: null })
          const reason = logoutFailure instanceof ApiError ? logoutFailure.serverMessage : null
          setLogoutError(reason
            ? `Sign out failed (${reason}). Your session is still active — retry sign out.`
            : 'Sign out failed. Your session is still active on the server — retry sign out.')
        } catch (verificationFailure) {
          if (verificationFailure instanceof ApiError && verificationFailure.status === 401) {
            return confirmLogout()
          } else if (verificationFailure instanceof ApiError && verificationFailure.status === 403) {
            publish(restricted(verificationFailure))
            setLogoutError('Sign-out could not be confirmed. Retry sign out.')
          } else {
            setLogoutPhase('uncertain')
            setLogoutError('Unable to confirm whether your session signed out. Protected controls remain locked until verified.')
          }
        }
        return false
      } finally {
        if (logoutPhase.current === 'pending') setLogoutPhase('idle')
        logoutInFlight.current = null
      }
    })()
    logoutInFlight.current = operation
    return operation
  }

  function completeRevocation(action: AccountRevocationAction) {
    if (generation.current !== ownerVersion || current.current.status !== 'authenticated') return
    publish({ status: 'anonymous', user: null, error: null, explicitLogout: true, revocation: action })
  }

  return (
    <SessionContext.Provider value={{
      ...state, identityMode, retryIdentityCheck: () => {
        setIdentityMode('checking')
        setIdentityCheck(attempt => attempt + 1)
      },
      logoutError, clearLogoutError: () => setLogoutError(null), refresh, authenticate, hasExistingSession, logout,
      completeRevocation,
    }}>
      <AuroraCurrent
        pathname={phase === 'idle' ? pathname : ''}
        location={location}
        owner={phase === 'idle' && state.status === 'authenticated' ? state.user.userId : null}
      >
        {publicForm ? <div hidden={phase !== 'idle'}>{children}</div> : phase === 'idle' ? children : null}
        {phase === 'pending' ? (
          <div className="app-loading" role="status" aria-live="polite">
            <div className="app-loading-card">
              <p className="app-eyebrow">Session security</p>
              <p className="app-muted">Signing out and verifying server session state…</p>
            </div>
          </div>
        ) : phase === 'uncertain' ? (
          <div className="auth-shell">
            <main id="main-content" className="auth-main" tabIndex={-1}>
              <section className="auth-card" aria-labelledby="logout-uncertain-heading">
                <p className="app-eyebrow">Session verification</p>
                <h1 id="logout-uncertain-heading" className="auth-title">Sign-out unconfirmed</h1>
                <div className="banner banner--danger" role="alert"><p>{logoutError}</p></div>
                <p className="app-muted">Workspace features stay paused until the server confirms your session state.</p>
                <div className="btn-row">
                  <button type="button" className="btn btn--primary" onClick={() => void logout()}>Retry sign out</button>
                  <button type="button" className="btn btn--secondary" onClick={() => void checkSession('recheck')}>
                    Recheck session
                  </button>
                </div>
              </section>
            </main>
          </div>
        ) : null}
      </AuroraCurrent>
    </SessionContext.Provider>
  )
}

export function useSession(): SessionContextValue {
  const session = useContext(SessionContext)
  if (!session) throw new Error('useSession must be used inside <SessionProvider>')
  return session
}

export function LogoutFeedback({ dismissible = false }: { dismissible?: boolean }) {
  const session = useSession()
  if (!session.logoutError) return null
  return (
    <div className="banner banner--danger" role="alert">
      <div className="app-stack-sm">
        <p>{session.logoutError}</p>
        <div className="btn-row">
          <button type="button" className="btn btn--secondary btn--sm" onClick={() => void session.logout()}>
            Retry sign out
          </button>
          {dismissible && (
            <button type="button" className="btn btn--ghost btn--sm" onClick={session.clearLogoutError}>Dismiss</button>
          )}
        </div>
      </div>
    </div>
  )
}

export function RequireAuth({ children }: { children: ReactNode }) {
  const session = useSession()
  const location = useLocation()

  if (session.status === 'idle' || session.status === 'loading') {
    return (
      <div className="app-loading" role="status" aria-live="polite">
        <div className="app-loading-card">
          <div className="skeleton skeleton-title" />
          <div className="skeleton skeleton-line" />
          <div className="skeleton skeleton-line short" />
        </div>
      </div>
    )
  }

  if (session.status === 'anonymous') {
    if (session.explicitLogout) {
      return <Navigate to="/signin" replace state={session.revocation ? { revocation: session.revocation } : null} />
    }
    const nextPath = `${location.pathname}${location.search}`
    const target = nextPath && nextPath !== '/' && nextPath !== '/signin'
      ? `/signin?next=${encodeURIComponent(nextPath)}`
      : '/signin'
    return <Navigate to={target} replace />
  }

  if (session.status === 'restricted' || session.status === 'verification_required') {
    const needsVerification = session.status === 'verification_required'
    return (
      <div className="auth-shell">
        <main id="main-content" className="auth-main" tabIndex={-1}>
          <section className="auth-card" aria-labelledby="restricted-heading">
            <p className="app-eyebrow">Account access</p>
            <h1 id="restricted-heading" className="auth-title">{needsVerification ? 'Email verification required' : 'Account restricted'}</h1>
            <div className="banner banner--danger" role="alert">
              <p>{session.error}</p>
            </div>
            <LogoutFeedback />
            {!needsVerification && <p className="app-muted">
              This session cannot open protected student features while your account status is inactive.
            </p>}
            <div className="btn-row">
              <button
                type="button"
                className="btn btn--secondary"
                onClick={() => void session.logout()}
              >
                Sign out
              </button>
              <a className="btn btn--ghost" href="/welcome/">
                Back to home
              </a>
            </div>
          </section>
        </main>
      </div>
    )
  }

  return <>{children}</>
}
