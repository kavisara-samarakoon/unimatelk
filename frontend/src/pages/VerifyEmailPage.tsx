import { useEffect, useRef, useState, type FormEvent } from 'react'
import { Link } from 'react-router'
import { EnrollmentPanel } from '../components/EnrollmentPanel'
import { PasswordInput } from '../components/EntryLayout'
import { Button, Field, StatusBanner } from '../components/ui'
import { api, ApiError, checkPasswordPolicy, MAX_PASSWORD_UTF8_BYTES, stripIdentityWhitespace } from '../lib/api'

export type EnrollmentGrant = { token: string | null; signal: AbortSignal; clear: () => void }
type Access = 'checking' | 'signed-out' | 'sign-out-required' | 'unavailable' | 'retry'
type Fields = { name?: string; password?: string; confirmation?: string }

function ceremonyAccess(state: Awaited<ReturnType<typeof api.identitySession>>): Access {
  if (state === null) return 'unavailable'
  return state === 'anonymous' ? 'signed-out' : 'sign-out-required'
}

export function VerifyEmailPage({ grant }: { grant: EnrollmentGrant }) {
  const [access, setAccess] = useState<Access>('checking')
  const [result, setResult] = useState<'pending' | 'invalid' | 'complete'>(grant.token ? 'pending' : 'invalid')
  const [busy, setBusy] = useState(false)
  const [failure, setFailure] = useState<string | null>(null)
  const [errors, setErrors] = useState<Fields>({})
  const inFlight = useRef(false)
  const { signal } = grant

  useEffect(() => {
    if (!grant.token) return
    void api.identitySession(signal).then(
      state => { if (!signal.aborted) setAccess(ceremonyAccess(state)) },
      () => { if (!signal.aborted) setAccess('retry') },
    )
  }, [grant, signal])

  async function checkAccess(signOut = false) {
    if (inFlight.current || signal.aborted) return
    inFlight.current = true
    setBusy(true)
    setFailure(null)
    try {
      if (signOut) await api.logout()
      const next = ceremonyAccess(await api.identitySession(signal))
      if (signal.aborted) return
      setAccess(next)
      if (signOut && next !== 'signed-out') setFailure('Couldn’t confirm sign-out. Please try again.')
    } catch {
      if (!signal.aborted) setFailure(signOut ? 'Couldn’t confirm sign-out. Please try again.' : 'Couldn’t check your session. Please try again.')
    } finally {
      inFlight.current = false
      setBusy(false)
    }
  }

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const token = grant.token
    if (!token || inFlight.current || signal.aborted || access !== 'signed-out') return
    const form = new FormData(event.currentTarget)
    const name = stripIdentityWhitespace(String(form.get('name') ?? ''))
    const password = String(form.get('password') ?? '')
    const policy = checkPasswordPolicy(password)
    const next: Fields = {}
    if (!name || name.length > 200) next.name = 'Enter a name of up to 200 characters.'
    if (!policy.valid) next.password = policy.utf8Bytes > MAX_PASSWORD_UTF8_BYTES
      ? 'Your password is too long. Please use a shorter password.'
      : policy.reason
    if (!form.get('confirmation') || password !== form.get('confirmation')) next.confirmation = 'Passwords do not match.'
    setErrors(next)
    setFailure(null)
    if (Object.keys(next).length) return

    inFlight.current = true
    setBusy(true)
    try {
      await api.confirmEnrollment({ token, name, password }, signal)
      if (!signal.aborted) {
        grant.clear()
        setResult('complete')
      }
    } catch (error) {
      if (signal.aborted) return
      const status = error instanceof ApiError ? error.status : undefined
      if (status === 400) {
        grant.clear()
        setResult('invalid')
      } else if (status === 409) {
        setAccess('sign-out-required')
      } else {
        setFailure(status === 429 ? 'Too many attempts. Wait a while before trying again.'
          : 'Couldn’t complete verification. Try again. If you already finished, try signing in.')
      }
    } finally {
      inFlight.current = false
      setBusy(false)
    }
  }

  const title = result === 'complete' ? 'Email verified' : result === 'invalid' ? 'Verification link unavailable' : 'Finish creating your account'

  return (
    <EnrollmentPanel title={title} standalone headingClassName={result === 'pending' ? 'entry-verification-heading' : undefined}>
      {failure && <StatusBanner kind="danger"><p>{failure}</p></StatusBanner>}
      {result === 'complete' ? <>
        <StatusBanner kind="success" confirmed><p>Your account is ready. Sign in with your new password to set up your profile.</p></StatusBanner>
        <Link reloadDocument replace to="/signin?next=%2Fonboarding&verified=1" className="btn btn--primary btn--full">Continue to sign in</Link>
      </> : result === 'invalid' ? <>
        <StatusBanner kind="warning"><p>This link is missing, invalid, expired or already used.</p></StatusBanner>
        <p className="entry-muted">If you refreshed this page, reopen the original email link. You can also request another verification email.</p>
        <Link reloadDocument to="/register" className="btn btn--primary btn--full">Request a verification link</Link>
        <p className="entry-switch"><Link reloadDocument to="/signin">Back to sign in</Link></p>
      </> : access === 'signed-out' ? <>
        <p className="entry-muted">Enter your name and choose a password to verify your email and create your account.</p>
        <form className="entry-form" method="post" autoComplete="on" onSubmit={event => void submit(event)} noValidate>
          <Field label="Full name" htmlFor="verify-name" error={errors.name}>
            <input id="verify-name" name="name" autoComplete="name" className="input" required readOnly={busy}
              aria-invalid={Boolean(errors.name) || undefined} aria-describedby={errors.name ? 'verify-name-error' : undefined} />
          </Field>
          <Field label="Password" htmlFor="verify-password" error={errors.password} hint="Use at least 8 characters. Choose a strong, unique password.">
            <PasswordInput label="password" id="verify-password" name="password" autoComplete="new-password" className="input"
              required readOnly={busy} aria-invalid={Boolean(errors.password) || undefined}
              aria-describedby={errors.password ? 'verify-password-error verify-password-hint' : 'verify-password-hint'} />
          </Field>
          <Field label="Confirm password" htmlFor="verify-confirm" error={errors.confirmation}>
            <PasswordInput label="password confirmation" id="verify-confirm" name="confirmation" autoComplete="new-password" className="input"
              required readOnly={busy} aria-invalid={Boolean(errors.confirmation) || undefined}
              aria-describedby={errors.confirmation ? 'verify-confirm-error' : undefined} />
          </Field>
          <Button type="submit" fullWidth loading={busy}>{busy ? 'Verifying…' : 'Verify email and create account'}</Button>
        </form>
      </> : access === 'checking' ? <p role="status">Checking your session…</p>
        : access === 'sign-out-required' ? <>
          <StatusBanner kind="warning"><p>Sign out of this browser’s active session to continue verifying this email.</p></StatusBanner>
          <Button kind="secondary" loading={busy} onClick={() => void checkAccess(true)}>{busy ? 'Signing out…' : 'Sign out and continue'}</Button>
        </> : access === 'retry' ? <>
          <p className="entry-muted">Unable to check whether verification is available right now.</p>
          <Button kind="secondary" loading={busy} onClick={() => void checkAccess()}>{busy ? 'Checking…' : 'Try again'}</Button>
        </> : <>
          <StatusBanner kind="warning"><p>Email verification is unavailable on this server.</p></StatusBanner>
          <p className="entry-switch"><Link reloadDocument to="/signin">Back to sign in</Link></p>
        </>}
    </EnrollmentPanel>
  )
}
