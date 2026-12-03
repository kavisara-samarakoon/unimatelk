import { useEffect, useState, type FormEvent } from 'react'
import { Link, Navigate, useNavigate, useSearchParams } from 'react-router'
import { EntryLayout, GoogleHandoff, PasswordInput } from '../components/EntryLayout'
import { Button, Field, StatusBanner } from '../components/ui'
import { api, ApiError } from '../lib/api'
import { LogoutFeedback, useSession } from '../lib/session'

function sanitizeNextPath(raw: string | null): string {
  if (!raw) return '/dashboard'
  if (!raw.startsWith('/') || raw.startsWith('//') || raw === '/signin' || raw === '/register') {
    return '/dashboard'
  }
  return raw
}

export function SignInPage() {
  const session = useSession()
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
      setErrorBanner('Enter your email and password.')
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
    <EntryLayout kind="signin">
      <section className="entry-panel" aria-labelledby="signin-title">
        <div className="entry-panel-heading">
          <h1 id="signin-title" className="entry-title">Sign in to UniMateLK</h1>
          <p className="entry-muted">Access your roommate matches and messages.</p>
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
              <div className="entry-error-actions">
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

        <form className="entry-form" onSubmit={(event) => void handleSubmit(event)} noValidate>
          <Field label="Email" htmlFor="signin-email">
            <input
              id="signin-email"
              name="email"
              type="email"
              placeholder="Enter your email"
              autoComplete="email"
              required
              className="input"
              value={email}
              onChange={(event) => setEmail(event.target.value)}
            />
          </Field>

          <Field label="Password" htmlFor="signin-password">
            <PasswordInput
              label="password"
              id="signin-password"
              name="password"
              autoComplete="current-password"
              required
              className="input"
              value={password}
              onChange={(event) => setPassword(event.target.value)}
            />
          </Field>

          <details className="entry-recovery">
            <summary>Forgot password?</summary>
            <p>Automated email password reset is disabled by default on this server until mail delivery is enabled for deployment. Contact your UniMateLK administrator if you lose access to a local account.</p>
          </details>

          <Button type="submit" fullWidth loading={submitting}>
            {submitting ? 'Signing in...' : 'Sign in'}
          </Button>
        </form>

        {(session.status === 'anonymous' || session.status === 'idle' || session.status === 'loading') && (
          <GoogleHandoff pending={session.status !== 'anonymous'} />
        )}

        <p className="entry-switch">
          New to UniMateLK?{' '}
          <Link to="/register">
            Create a student account
          </Link>
        </p>
      </section>
    </EntryLayout>
  )
}
