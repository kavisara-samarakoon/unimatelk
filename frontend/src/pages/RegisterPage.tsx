import { useEffect, useState, type FormEvent } from 'react'
import { Link, Navigate, useNavigate } from 'react-router'
import { EntryLayout, GoogleHandoff, PasswordInput } from '../components/EntryLayout'
import { Button, Field, StatusBanner } from '../components/ui'
import { api, ApiError, checkPasswordPolicy } from '../lib/api'
import { LogoutFeedback, useSession } from '../lib/session'
import { EmailEnrollment } from './EmailEnrollment'
import { EnrollmentPanel } from '../components/EnrollmentPanel'

export function RegisterPage() {
  const session = useSession()

  if (session.identityMode === 'compatibility') return <CompatibilityRegistration />
  if (session.identityMode === 'enforcing') return <EmailEnrollment />

  return <EnrollmentPanel title="Create your account">
    {session.identityMode === 'checking' ? <p role="status">Checking registration availability…</p> : <>
      <StatusBanner kind="warning"><p>Registration is unavailable right now.</p></StatusBanner>
      <Button kind="secondary" onClick={session.retryIdentityCheck}>Try again</Button>
    </>}
    <p className="entry-switch">Already have an account? <Link to="/signin">Sign in</Link></p>
  </EnrollmentPanel>
}

function CompatibilityRegistration() {
  const session = useSession()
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

  if (session.status === 'authenticated' && !session.logoutError && !completingSignup) {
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
      nextErrors.email = 'Enter a valid email.'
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
      setCompletingSignup(true)
      const user = await session.authenticate(() => api.signup({ name: cleanName, email: cleanEmail, password }))
      if (user) navigate('/onboarding', { replace: true })
      else setCompletingSignup(false)
    } catch (error) {
      setCompletingSignup(false)
      if (error instanceof ApiError) {
        if (error.fieldErrors) setFieldErrors(error.fieldErrors)
        if (error.status === 409) {
          const msg = error.serverMessage ?? 'Email already registered or another session is active.'
          setErrorBanner(msg)
          setConflictSession(await session.hasExistingSession())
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


  return (
    <EntryLayout kind="register">
      <section className="entry-panel" aria-labelledby="register-title">
        <div className="entry-panel-heading">
          <h1 id="register-title" className="entry-title">Create your account</h1>
          <p className="entry-muted">Create your login, then set up your profile.</p>
        </div>

        <LogoutFeedback />

        {errorBanner && (
          <StatusBanner kind={conflictSession ? 'warning' : 'danger'}>
            <p>{errorBanner}</p>
            {conflictSession && (
              <div className="entry-error-actions">
                <Button
                  type="button"
                  kind="secondary"
                  size="sm"
                  onClick={() => void session.logout()}
                  loading={submitting}
                >
                  Sign out active session
                </Button>
              </div>
            )}
          </StatusBanner>
        )}

        <form className="entry-form" onSubmit={(event) => void handleSubmit(event)} noValidate>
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
              aria-describedby={fieldErrors.name ? 'register-name-error' : undefined}
              value={name}
              onChange={(event) => setName(event.target.value)}
            />
          </Field>

          <Field label="Email" htmlFor="register-email" error={fieldErrors.email}>
            <input
              id="register-email"
              name="email"
              type="email"
              placeholder="Enter your email"
              autoComplete="email"
              required
              className="input"
              aria-invalid={Boolean(fieldErrors.email) || undefined}
              aria-describedby={fieldErrors.email ? 'register-email-error' : undefined}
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
            <PasswordInput
              label="password"
              id="register-password"
              name="password"
              autoComplete="new-password"
              required
              className="input"
              aria-invalid={Boolean(fieldErrors.password) || undefined}
              aria-describedby={fieldErrors.password ? 'register-password-error register-password-hint' : 'register-password-hint'}
              value={password}
              onChange={(event) => setPassword(event.target.value)}
            />
          </Field>

          <Field label="Confirm password" htmlFor="register-confirm" error={fieldErrors.confirmPassword}>
            <PasswordInput
              label="password confirmation"
              id="register-confirm"
              name="confirmPassword"
              autoComplete="new-password"
              required
              className="input"
              aria-invalid={Boolean(fieldErrors.confirmPassword) || undefined}
              aria-describedby={fieldErrors.confirmPassword ? 'register-confirm-error' : undefined}
              value={confirmPassword}
              onChange={(event) => setConfirmPassword(event.target.value)}
            />
          </Field>

          <Button type="submit" fullWidth loading={submitting}>
            {submitting ? 'Creating account...' : 'Create account'}
          </Button>
        </form>

        {(session.status === 'anonymous' || session.status === 'idle' || session.status === 'loading') &&
          !session.error && !session.logoutError && !conflictSession &&
          <GoogleHandoff pending={session.status !== 'anonymous' || submitting} />}

        <p className="entry-switch">
          Already have an account?{' '}
          <Link to="/signin">
            Sign in
          </Link>
        </p>
      </section>
    </EntryLayout>
  )
}
