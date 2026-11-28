import { createContext, useCallback, useContext, useEffect, useState, type ReactNode } from 'react'
import { Navigate, useLocation } from 'react-router'
import { api, ApiError, type CurrentUser } from './api'

export type SessionState =
  | { status: 'idle' | 'loading'; user: null; error: null }
  | { status: 'authenticated'; user: CurrentUser; error: null }
  | { status: 'anonymous'; user: null; error: string | null; explicitLogout?: boolean }
  | { status: 'restricted'; user: null; error: string }

type SessionContextValue = SessionState & {
  refresh: () => Promise<CurrentUser | null>
  logout: () => Promise<void>
}

const SessionContext = createContext<SessionContextValue | null>(null)

export function SessionProvider({ children }: { children: ReactNode }) {
  const location = useLocation()
  const isLandingRoute = location.pathname === '/'

  const [state, setState] = useState<SessionState>({
    status: 'idle',
    user: null,
    error: null,
  })

  const refresh = useCallback(async (): Promise<CurrentUser | null> => {
    try {
      const user = await api.currentUser()
      setState({ status: 'authenticated', user, error: null })
      return user
    } catch (error) {
      if (error instanceof ApiError && error.status === 403) {
        setState({
          status: 'restricted',
          user: null,
          error: error.serverMessage ?? 'Your account is restricted from signing in right now.',
        })
        return null
      }
      setState({
        status: 'anonymous',
        user: null,
        error: error instanceof ApiError && error.status !== 401 ? error.message : null,
      })
      return null
    }
  }, [])

  useEffect(() => {
    // Public landing page stays completely isolated from backend API calls.
    if (isLandingRoute || state.status !== 'idle') return

    const controller = new AbortController()
    api.currentUser(controller.signal).then(
      (user) => {
        if (!controller.signal.aborted) {
          setState({ status: 'authenticated', user, error: null })
        }
      },
      (error: unknown) => {
        if (controller.signal.aborted || (error instanceof DOMException && error.name === 'AbortError')) {
          return
        }
        if (error instanceof ApiError && error.status === 403) {
          setState({
            status: 'restricted',
            user: null,
            error: error.serverMessage ?? 'Your account is restricted from signing in right now.',
          })
          return
        }
        setState({
          status: 'anonymous',
          user: null,
          error: error instanceof ApiError && error.status !== 401 ? error.message : null,
        })
      },
    )
    return () => controller.abort()
  }, [isLandingRoute, state.status])

  const logout = useCallback(async () => {
    try {
      await api.logout()
    } finally {
      setState({ status: 'anonymous', user: null, error: null, explicitLogout: true })
    }
  }, [])

  return (
    <SessionContext.Provider value={{ ...state, refresh, logout }}>
      {children}
    </SessionContext.Provider>
  )
}

export function useSession(): SessionContextValue {
  const ctx = useContext(SessionContext)
  if (!ctx) {
    throw new Error('useSession must be used inside <SessionProvider>')
  }
  return ctx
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
      return <Navigate to="/signin" replace />
    }
    const nextPath = `${location.pathname}${location.search}`
    const target = nextPath && nextPath !== '/' && nextPath !== '/signin'
      ? `/signin?next=${encodeURIComponent(nextPath)}`
      : '/signin'
    return <Navigate to={target} replace />
  }

  if (session.status === 'restricted') {
    return (
      <div className="auth-shell">
        <main id="main-content" className="auth-main" tabIndex={-1}>
          <section className="auth-card" aria-labelledby="restricted-heading">
            <p className="app-eyebrow">Account access</p>
            <h1 id="restricted-heading" className="auth-title">Account restricted</h1>
            <div className="banner banner--danger" role="alert">
              <p>{session.error}</p>
            </div>
            <p className="app-muted">
              This session cannot open protected student features while your account status is inactive.
            </p>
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
