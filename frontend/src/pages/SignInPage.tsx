import { useEffect, useState, type FormEvent } from 'react'
import { Link, Navigate, useNavigate, useSearchParams } from 'react-router'
import { BrandWordmark, Button, Field, StatusBanner } from '../components/ui'
import { api, ApiError } from '../lib/api'
import { LogoutFeedback, useSession } from '../lib/session'
import { useTheme, type ThemePreference } from '../lib/theme'

function sanitizeNextPath(raw: string | null): string {
  if (!raw) return '/dashboard'
  if (!raw.startsWith('/') || raw.startsWith('//') || raw === '/signin' || raw === '/register') {
    return '/dashboard'
  }
  return raw
}

export function SignInPage() {
  const session = useSession()
  const { preference, choose } = useTheme()
  const navigate = useNavigate()
  const [searchParams] = useSearchParams()
  const nextPath = sanitizeNextPath(searchParams.get('next'))

  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [submitting, setSubmitting] = useState(false)
  const [errorBanner, setErrorBanner] = useState<string | null>(null)
  const [conflictSession, setConflictSession] = useState(false)

  useEffect(() => {
    document.title = 'Sign in — UniMateLK'
  }, [])

  if (session.status === 'authenticated' && !session.logoutError) {
    return <Navigate to={nextPath} replace />
  }

  async function handleSubmit(event: FormEvent) {
    event.preventDefault()
    if (submitting) return

    const trimmedEmail = email.trim()
    if (!trimmedEmail || !password) {
      setErrorBanner('Enter both your email address and password.')
      return
    }

    setSubmitting(true)
    setErrorBanner(null)
    setConflictSession(false)

    try {
      const user = await session.authenticate(() => api.login({ email: trimmedEmail, password }))
      if (user) {
        navigate(nextPath, { replace: true })
      }
    } catch (error) {
      if (error instanceof ApiError) {
        if (error.status === 409) {
          setConflictSession(true)
          setErrorBanner(error.serverMessage ?? 'Another session is already signed in on this browser.')
        } else if (error.status === 403) {
          setErrorBanner(error.serverMessage ?? 'Your account is temporarily blocked or banned.')
        } else if (error.status === 401) {
          setErrorBanner(error.serverMessage ?? 'Invalid email or password.')
        } else {
          setErrorBanner(error.message)
        }
      } else {
        setErrorBanner('Unable to sign in right now. Please try again.')
      }
    } finally {
      setSubmitting(false)
    }
  }


  return (
    <div className="auth-shell">
      <a className="app-skip" href="#main-content">Skip to main content</a>

      <header className="auth-header">
        <Link to="/" className="app-brand">
          <BrandWordmark />
        </Link>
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
      </header>

      <main id="main-content" className="auth-main" tabIndex={-1}>
        <section className="auth-card" aria-labelledby="signin-title">
          <div>
            <p className="app-eyebrow">Student access</p>
            <h1 id="signin-title" className="auth-title">Sign in to UniMateLK</h1>
            <p className="app-lead">Continue to your roommate dashboard and matches.</p>
          </div>

          {session.status === 'restricted' && (
            <StatusBanner kind="danger" title="Account restricted">
              <p>{session.error}</p>
            </StatusBanner>
          )}

          <LogoutFeedback />
          {session.status === 'anonymous' && session.error && (
            <StatusBanner kind="warning"><p>{session.error}</p></StatusBanner>
          )}

          {errorBanner && (
            <StatusBanner kind={conflictSession ? 'warning' : 'danger'}>
              <p>{errorBanner}</p>
              {conflictSession && (
                <div className="btn-row" style={{ marginTop: '0.35rem' }}>
                  <Button
                    type="button"
                    kind="secondary"
                    size="sm"
                    onClick={() => void session.logout().then((confirmed) => {
                      if (confirmed) {
                        setConflictSession(false)
                        setErrorBanner(null)
                      }
                    })}
                    loading={submitting}
                  >
                    Sign out active session
                  </Button>
                </div>
              )}
            </StatusBanner>
          )}

          <form className="app-stack-sm" onSubmit={(event) => void handleSubmit(event)} noValidate>
            <Field label="University email" htmlFor="signin-email">
              <input
                id="signin-email"
                name="email"
                type="email"
                autoComplete="email"
                required
                className="input"
                value={email}
                onChange={(event) => setEmail(event.target.value)}
              />
            </Field>

            <Field label="Password" htmlFor="signin-password">
              <input
                id="signin-password"
                name="password"
                type="password"
                autoComplete="current-password"
                required
                className="input"
                value={password}
                onChange={(event) => setPassword(event.target.value)}
              />
            </Field>

            <Button type="submit" fullWidth loading={submitting}>
              {submitting ? 'Signing in...' : 'Sign in'}
            </Button>
          </form>

          {session.status === 'anonymous' && (
            <>
              <div className="auth-divider"><span>or</span></div>
              <a className="btn btn--secondary btn--full" href="/oauth2/authorization/google">
                Continue with Google
              </a>
            </>
          )}

          <details className="app-card app-card--muted">
            <summary className="field-label" style={{ cursor: 'pointer' }}>
              Forgot password?
            </summary>
            <p className="app-muted" style={{ marginTop: '0.45rem' }}>
              Automated email password reset is disabled by default on this server until mail delivery is enabled for deployment. Contact your UniMateLK administrator if you lose access to a local account.
            </p>
          </details>

          <p className="app-muted">
            New to UniMateLK?{' '}
            <Link to="/register" style={{ color: 'var(--app-peach)', fontWeight: 650 }}>
              Create a student account
            </Link>
          </p>
        </section>
      </main>
    </div>
  )
}
