import { useEffect, useState, type FormEvent } from 'react'
import { Link, Navigate, useNavigate } from 'react-router'
import { BrandWordmark, Button, Field, StatusBanner } from '../components/ui'
import { api, ApiError, checkPasswordPolicy } from '../lib/api'
import { useSession } from '../lib/session'
import { useTheme, type ThemePreference } from '../lib/theme'

export function RegisterPage() {
  const session = useSession()
  const { preference, choose } = useTheme()
  const navigate = useNavigate()

  const [name, setName] = useState('')
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [confirmPassword, setConfirmPassword] = useState('')
  const [submitting, setSubmitting] = useState(false)
  const [errorBanner, setErrorBanner] = useState<string | null>(null)
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({})
  const [conflictSession, setConflictSession] = useState(false)
  const [completingSignup, setCompletingSignup] = useState(false)

  useEffect(() => {
    document.title = 'Create account — UniMateLK'
  }, [])

  if (session.status === 'authenticated' && !completingSignup) {
    return <Navigate to="/dashboard" replace />
  }

  const policy = checkPasswordPolicy(password)

  async function handleSubmit(event: FormEvent) {
    event.preventDefault()
    if (submitting) return

    const nextErrors: Record<string, string> = {}
    const cleanName = name.trim()
    const cleanEmail = email.trim()

    if (!cleanName) nextErrors.name = 'Enter your full name.'
    else if (cleanName.length > 200) nextErrors.name = 'Name must be 200 characters or fewer.'

    if (!cleanEmail || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(cleanEmail)) {
      nextErrors.email = 'Enter a valid email address.'
    }

    if (!policy.valid && policy.reason) {
      nextErrors.password = policy.reason
    }

    if (password !== confirmPassword) {
      nextErrors.confirmPassword = 'Passwords do not match.'
    }

    setFieldErrors(nextErrors)
    if (Object.keys(nextErrors).length > 0) {
      setErrorBanner('Fix the highlighted fields before creating your account.')
      return
    }

    setSubmitting(true)
    setErrorBanner(null)
    setConflictSession(false)

    try {
      await api.signup({ name: cleanName, email: cleanEmail, password })
      setCompletingSignup(true)
      await session.refresh()
      navigate('/onboarding', { replace: true })
    } catch (error) {
      if (error instanceof ApiError) {
        if (error.fieldErrors) setFieldErrors(error.fieldErrors)
        if (error.status === 409) {
          const msg = error.serverMessage ?? 'Email already registered or another session is active.'
          setErrorBanner(msg)
          if (msg.toLowerCase().includes('session')) {
            setConflictSession(true)
          }
        } else {
          setErrorBanner(error.message)
        }
      } else {
        setErrorBanner('Could not create your account right now.')
      }
    } finally {
      setSubmitting(false)
    }
  }

  async function handleSignOutConflict() {
    setSubmitting(true)
    try {
      await session.logout()
      setConflictSession(false)
      setErrorBanner(null)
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
        <section className="auth-card" aria-labelledby="register-title">
          <div>
            <p className="app-eyebrow">New student</p>
            <h1 id="register-title" className="auth-title">Create your account</h1>
            <p className="app-lead">Set up your login first, then add campus details in seconds.</p>
          </div>

          {errorBanner && (
            <StatusBanner kind={conflictSession ? 'warning' : 'danger'}>
              <p>{errorBanner}</p>
              {conflictSession && (
                <div className="btn-row" style={{ marginTop: '0.35rem' }}>
                  <Button
                    type="button"
                    kind="secondary"
                    size="sm"
                    onClick={() => void handleSignOutConflict()}
                    loading={submitting}
                  >
                    Sign out active session
                  </Button>
                </div>
              )}
            </StatusBanner>
          )}

          <form className="app-stack-sm" onSubmit={(event) => void handleSubmit(event)} noValidate>
            <Field label="Full name" htmlFor="register-name" error={fieldErrors.name}>
              <input
                id="register-name"
                name="name"
                type="text"
                autoComplete="name"
                maxLength={200}
                required
                className="input"
                aria-invalid={Boolean(fieldErrors.name) || undefined}
                value={name}
                onChange={(event) => setName(event.target.value)}
              />
            </Field>

            <Field label="Email address" htmlFor="register-email" error={fieldErrors.email}>
              <input
                id="register-email"
                name="email"
                type="email"
                autoComplete="email"
                required
                className="input"
                aria-invalid={Boolean(fieldErrors.email) || undefined}
                value={email}
                onChange={(event) => setEmail(event.target.value)}
              />
            </Field>

            <Field
              label="Password"
              htmlFor="register-password"
              error={fieldErrors.password}
              hint={`At least 8 characters and at most 72 UTF-8 bytes (${policy.utf8Bytes}/72 used).`}
            >
              <input
                id="register-password"
                name="password"
                type="password"
                autoComplete="new-password"
                required
                className="input"
                aria-invalid={Boolean(fieldErrors.password) || undefined}
                value={password}
                onChange={(event) => setPassword(event.target.value)}
              />
            </Field>

            <Field label="Confirm password" htmlFor="register-confirm" error={fieldErrors.confirmPassword}>
              <input
                id="register-confirm"
                name="confirmPassword"
                type="password"
                autoComplete="new-password"
                required
                className="input"
                aria-invalid={Boolean(fieldErrors.confirmPassword) || undefined}
                value={confirmPassword}
                onChange={(event) => setConfirmPassword(event.target.value)}
              />
            </Field>

            <Button type="submit" fullWidth loading={submitting}>
              {submitting ? 'Creating account...' : 'Create account'}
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

          <p className="app-muted">
            Already have an account?{' '}
            <Link to="/signin" style={{ color: 'var(--app-peach)', fontWeight: 650 }}>
              Sign in
            </Link>
          </p>
        </section>
      </main>
    </div>
  )
}
