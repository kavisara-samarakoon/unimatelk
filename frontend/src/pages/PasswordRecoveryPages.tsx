import { FluidDetails } from '../components/FluidDetails'
import { useEffect, useLayoutEffect, useRef, useState, type FormEvent, type ReactNode } from 'react'
import { Link, useLocation, useNavigate } from 'react-router'
import { EntryLayout, PasswordInput } from '../components/EntryLayout'
import { Button, Field, StatusBanner } from '../components/ui'
import { api, ApiError, checkPasswordPolicy } from '../lib/api'

const unavailable = 'Email password recovery is unavailable right now.'
const invalidLink = 'This reset link is invalid or expired. Request a new link to continue.'
const confirmation = 'If an eligible account exists, password reset instructions will be sent to its registered email address.'

function useRecoveryAvailability(active: boolean) {
  const [availability, setAvailability] = useState<'loading' | 'enabled' | 'disabled' | 'failed'>('loading')
  const [attempt, setAttempt] = useState(0)

  useEffect(() => {
    if (!active) return
    const controller = new AbortController()
    void api.recoveryAvailability(controller.signal).then(
      response => {
        if (!controller.signal.aborted) {
          const enabled = response?.enabled
          setAvailability(enabled === true ? 'enabled' : enabled === false ? 'disabled' : 'failed')
        }
      },
      () => {
        if (!controller.signal.aborted) setAvailability('failed')
      },
    )
    return () => controller.abort()
  }, [active, attempt])

  return {
    availability,
    retry() {
      setAvailability('loading')
      setAttempt(value => value + 1)
    },
  }
}

function AvailabilityMessage({ availability, retry }: ReturnType<typeof useRecoveryAvailability>) {
  if (availability === 'loading') return <p role="status">Checking password recovery availability…</p>
  if (availability === 'disabled') return <p role="status">{unavailable}</p>
  if (availability !== 'failed') return null
  return (
    <StatusBanner kind="warning">
      <p>Couldn’t check whether recovery is available.</p>
      <Button type="button" kind="secondary" size="sm" onClick={retry}>Try again</Button>
    </StatusBanner>
  )
}

export function RecoveryEntry() {
  const [opened, setOpened] = useState(false)
  const recovery = useRecoveryAvailability(opened)
  return (
    <FluidDetails className="entry-recovery" onToggle={event => {
      if (event.currentTarget.open) setOpened(true)
    }}>
      <summary>Forgot password?</summary>
      <div>{recovery.availability === 'enabled'
        ? <p className="entry-switch"><Link to="/forgot-password">Request a password reset</Link></p>
        : <AvailabilityMessage {...recovery} />}</div>
    </FluidDetails>
  )
}

function RecoveryPanel({ title, children }: { title: string; children: ReactNode }) {
  return (
    <EntryLayout kind="signin">
      <section className="entry-panel" aria-labelledby="recovery-title">
        <div className="entry-panel-heading">
          <h1 className="entry-title" id="recovery-title">{title}</h1>
        </div>
        {children}
        <p className="entry-switch"><a href={import.meta.env.BASE_URL + 'signin'}>Back to sign in</a></p>
      </section>
    </EntryLayout>
  )
}

function recoveryError(error: unknown, fallback: string) {
  if (error instanceof ApiError && (error.status === 401 || error.status === 403)) return unavailable
  return fallback
}

export function ForgotPasswordPage() {
  const recovery = useRecoveryAvailability(true)
  const [email, setEmail] = useState('')
  const [failure, setFailure] = useState<string | null>(null)
  const [sent, setSent] = useState(false)
  const [pending, setPending] = useState(false)
  const submitting = useRef(false)

  useEffect(() => { document.title = 'Recover your password — UniMateLK' }, [])

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (submitting.current || recovery.availability !== 'enabled' || sent) return
    submitting.current = true
    setPending(true)
    setFailure(null)
    try {
      await api.requestPasswordReset(email.trim())
      setSent(true)
      setEmail('')
    } catch (error) {
      setFailure(error instanceof ApiError && error.status === 400
        ? 'Enter a valid email address.'
        : recoveryError(error, 'Couldn’t submit the request. Please try again.'))
    } finally {
      submitting.current = false
      setPending(false)
    }
  }

  return (
    <RecoveryPanel title="Recover your password">
      {sent ? <StatusBanner kind="success"><p>{confirmation}</p></StatusBanner>
        : recovery.availability === 'enabled' ? (
          <form className="entry-form" onSubmit={event => void submit(event)}>
            {failure && <StatusBanner kind="danger"><p>{failure}</p></StatusBanner>}
            <Field label="Email" htmlFor="recovery-email">
              <input id="recovery-email" name="email" type="email" autoComplete="email" autoCapitalize="none"
                className="input" maxLength={255} required disabled={pending} value={email}
                onChange={event => setEmail(event.target.value)} />
            </Field>
            <Button type="submit" fullWidth loading={pending}>{pending ? 'Sending…' : 'Send reset link'}</Button>
          </form>
        ) : <AvailabilityMessage {...recovery} />}
    </RecoveryPanel>
  )
}

export function ResetPasswordPage() {
  const location = useLocation()
  const navigate = useNavigate()
  const [token, setToken] = useState(() => {
    const supplied = new URLSearchParams(location.hash.slice(1)).get('token')
    return supplied && /^[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$/.test(supplied) ? supplied : null
  })
  const recovery = useRecoveryAvailability(token !== null)
  const [password, setPassword] = useState('')
  const [confirmPassword, setConfirmPassword] = useState('')
  const [failure, setFailure] = useState<string | null>(null)
  const [completed, setCompleted] = useState(false)
  const [pending, setPending] = useState(false)
  const submitting = useRef(false)

  useEffect(() => { document.title = 'Reset your password — UniMateLK' }, [])
  useLayoutEffect(() => {
    if (location.hash || location.search) void navigate('/reset-password', { replace: true })
  }, [location.hash, location.search, navigate])

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (!token || submitting.current || recovery.availability !== 'enabled') return
    const policy = checkPasswordPolicy(password)
    // Match Java's isBlank, which excludes nonbreaking spaces and includes the four separators.
    const blank = [...password].every(character => {
      const code = character.charCodeAt(0)
      return (code >= 0x1c && code <= 0x1f)
        || (/\s/u.test(character) && !'\u00a0\u2007\u202f\ufeff'.includes(character))
    })
    if (!policy.valid || blank || /[\uD800-\uDFFF]/u.test(password)) {
      setFailure(policy.reason ?? 'Enter a valid new password.')
      return
    }
    if (password !== confirmPassword) {
      setFailure('Passwords do not match.')
      return
    }
    submitting.current = true
    setPending(true)
    setFailure(null)
    try {
      await api.resetPassword(token, password)
      setCompleted(true)
      setToken(null)
      setPassword('')
      setConfirmPassword('')
    } catch (error) {
      if (error instanceof ApiError && error.status === 400) {
        setToken(null)
        setPassword('')
        setConfirmPassword('')
      } else {
        setFailure(error instanceof ApiError && error.status === 429
          ? 'Too many attempts. Try again later.'
          : recoveryError(error, 'Couldn’t reset your password. Please try again.'))
      }
    } finally {
      submitting.current = false
      setPending(false)
    }
  }

  return (
    <RecoveryPanel title="Reset your password">
      {completed ? <StatusBanner kind="success" confirmed><p>Password changed. Sign in with your new password.</p></StatusBanner>
        : !token ? (
          <>
            <StatusBanner kind="danger"><p>{invalidLink}</p></StatusBanner>
            <p className="entry-switch"><Link to="/forgot-password" replace>Request a new reset link</Link></p>
          </>
        ) : recovery.availability === 'enabled' ? (
          <form className="entry-form" onSubmit={event => void submit(event)}>
            {failure && <StatusBanner kind="danger"><p>{failure}</p></StatusBanner>}
            <Field label="New password" htmlFor="reset-password" hint="Use at least 8 characters and at most 72 UTF-8 bytes.">
              <PasswordInput label="new password" id="reset-password" name="newPassword" autoComplete="new-password"
                className="input" aria-describedby="reset-password-hint" required disabled={pending} value={password}
                onChange={event => setPassword(event.target.value)} />
            </Field>
            <Field label="Confirm password" htmlFor="reset-confirm">
              <PasswordInput label="password confirmation" id="reset-confirm" name="confirmPassword" autoComplete="new-password"
                className="input" required disabled={pending} value={confirmPassword}
                onChange={event => setConfirmPassword(event.target.value)} />
            </Field>
            <Button type="submit" fullWidth loading={pending}>{pending ? 'Resetting…' : 'Reset password'}</Button>
          </form>
        ) : <AvailabilityMessage {...recovery} />}
    </RecoveryPanel>
  )
}
