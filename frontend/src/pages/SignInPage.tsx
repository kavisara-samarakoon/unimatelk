import { useEffect, useState, type FormEvent } from 'react'
import { Link, Navigate, useLocation, useNavigate, useSearchParams } from 'react-router'
import { EntryLayout, GoogleHandoff, PasswordInput } from '../components/EntryLayout'
import { Button, Field, StatusBanner } from '../components/ui'
import { api, ApiError, isProfileOnboardingComplete } from '../lib/api'
import { LogoutFeedback, useSession } from '../lib/session'
import { RecoveryEntry } from './PasswordRecoveryPages'

function sanitizeNextPath(raw: string | null): string {
  if (!raw?.startsWith('/') || raw.startsWith('//') || raw.includes('\\') ||
      Array.from(raw).some(char => char.charCodeAt(0) < 32 || char.charCodeAt(0) === 127)) return '/dashboard'
  const origin = 'https://unimatelk.invalid'
  const { pathname, search, origin: targetOrigin } = new URL(raw, origin)
  if (targetOrigin !== origin || pathname.startsWith('//')) return '/dashboard'
  if (/^\/(?:signin|register|verify-email|migrate-account)\/?$/i.test(pathname)) {
    return '/dashboard'
  }
  return pathname + search
}

function googleFeedback(outcome: string | null) {
  switch (outcome) {
    case 'cancelled': return 'Google sign-in was cancelled. Try again or sign in with email.'
    case 'existing': return 'If you already have a UniMateLK account, use your existing sign-in method.'
    case 'mailbox': return 'UniMateLK can’t confirm ownership of this address through Google. Create an account with email and follow the verification link we send you.'
    case 'unavailable': return 'Google sign-in is unavailable right now. You can still sign in with email.'
    case 'failed':
    case 'success': return 'Google sign-in could not be completed. Try again or use your existing sign-in method.'
    default: return null
  }
}

function GoogleSignInContinuation({ next }: { next: string }) {
  const [destination, setDestination] = useState<string | null>(null)
  const [error, setError] = useState(false)
  const [attempt, setAttempt] = useState(0)

  useEffect(() => {
    const controller = new AbortController()
    void api.myProfile(controller.signal).then(
      profile => {
        if (!controller.signal.aborted) setDestination(isProfileOnboardingComplete(profile) ? next : '/onboarding')
      },
      () => { if (!controller.signal.aborted) setError(true) },
    )
    return () => controller.abort()
  }, [attempt, next])

  if (destination) return <Navigate to={destination} replace />
  return (
    <EntryLayout kind="signin">
      <section className="entry-panel" aria-labelledby="google-signin-title">
        <h1 id="google-signin-title" className="entry-title">Sign in to UniMateLK</h1>
        {error ? <>
          <StatusBanner kind="warning"><p>Couldn’t load your profile. Try again to continue.</p></StatusBanner>
          <Button kind="secondary" onClick={() => {
            setError(false)
            setAttempt(current => current + 1)
          }}>Try again</Button>
        </> : <p role="status">Loading your profile…</p>}
      </section>
    </EntryLayout>
  )
}

export function SignInPage() {
  const session = useSession()
  const navigate = useNavigate()
  const revocation: unknown = useLocation().state?.revocation
  const [searchParams] = useSearchParams()
  const google = searchParams.get('google')
  const freshSignIn = searchParams.get('verified') === '1' && searchParams.get('next') === '/onboarding'
  const nextPath = sanitizeNextPath(searchParams.get('next'))

  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [submitting, setSubmitting] = useState(false)
  const [errorBanner, setErrorBanner] = useState<string | null>(null)
  const [conflictSession, setConflictSession] = useState(false)

  useEffect(() => {
    document.title = 'Sign in — UniMateLK'
  }, [])

  if (session.status === 'authenticated' && !session.logoutError && !freshSignIn && google !== 'conflict') {
    if (google === 'success') return <GoogleSignInContinuation key={session.user.userId} next={nextPath} />
    return <Navigate to={nextPath} replace />
  }

  const needsSignOut = google === 'conflict' || session.status === 'verification_required' ||
    session.status === 'restricted' || (freshSignIn && session.status === 'authenticated')
  const providerFeedback = google === 'success' && session.status !== 'anonymous' ? null : googleFeedback(google)

  async function handleSubmit(event: FormEvent) {
    event.preventDefault()
    if (submitting || needsSignOut || (freshSignIn && session.status !== 'anonymous')) return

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

        {needsSignOut && <StatusBanner kind="warning">
          <p>{session.status === 'verification_required' ? session.error : 'Sign out of the active session before continuing.'}</p>
          <Button type="button" kind="secondary" size="sm" onClick={() => void session.logout().then(confirmed => {
            if (confirmed && google === 'conflict') {
              const params = new URLSearchParams(searchParams)
              params.delete('google')
              navigate({ search: params.toString() }, { replace: true })
            }
          })}>Sign out</Button>
        </StatusBanner>}

        <LogoutFeedback />
        {session.status === 'anonymous' && revocation === 'deletion' && (
          <StatusBanner kind="success" confirmed><p>Your UniMateLK account is permanently closed. All sessions were signed out.</p></StatusBanner>
        )}
        {session.status === 'anonymous' && (revocation === 'password' || revocation === 'sessions') && (
          <StatusBanner kind="success" confirmed><p>{revocation === 'password'
            ? 'Password changed. You’re signed out on all devices. Sign in with your new password.'
            : 'You’re signed out of UniMateLK on all devices.'}</p></StatusBanner>
        )}
        {providerFeedback && <StatusBanner kind="warning"><p>{providerFeedback}</p></StatusBanner>}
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

          <RecoveryEntry />

          <Button type="submit" fullWidth loading={submitting}
            disabled={needsSignOut || (freshSignIn && session.status !== 'anonymous')}>
            {submitting ? 'Signing in...' : 'Sign in'}
          </Button>
        </form>

        {!freshSignIn && session.identityMode !== 'unavailable' &&
          (session.status === 'anonymous' || session.status === 'idle' || session.status === 'loading') &&
          !session.error && !session.logoutError && !needsSignOut && !conflictSession &&
          <GoogleHandoff next={nextPath === '/dashboard' ? undefined : nextPath}
            pending={session.status !== 'anonymous' || session.identityMode === 'checking' || submitting} />}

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
