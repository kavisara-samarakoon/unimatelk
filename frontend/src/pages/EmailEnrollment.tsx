import { useEffect, useRef, useState, type FormEvent } from 'react'
import { Link, Navigate } from 'react-router'
import { EnrollmentPanel } from '../components/EnrollmentPanel'
import { GoogleHandoff } from '../components/EntryLayout'
import { Button, Field, StatusBanner } from '../components/ui'
import { api, ApiError } from '../lib/api'
import { LogoutFeedback, useSession } from '../lib/session'

const issuanceIntervalMs = 60_000
const dotAtom = "[a-z0-9!#$%&'*+/=?^_`{|}~-]+"
const domainLabel = '[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?'
const mailbox = new RegExp(`^${dotAtom}(?:\\.${dotAtom})*@${domainLabel}(?:\\.${domainLabel})*$`)

function normalizeEmail(raw: string) {
  if (raw.length > 320 || /[^ -~]/.test(raw)) return null
  const email = raw.trim().toLowerCase()
  return email.length <= 254 && email.indexOf('@') <= 64 && mailbox.test(email) ? email : null
}

export function EmailEnrollment() {
  const session = useSession()
  const [email, setEmail] = useState('')
  const [requested, setRequested] = useState<string | null>(null)
  const [cooldown, setCooldown] = useState(0)
  const [pending, setPending] = useState(false)
  const [failure, setFailure] = useState<string | null>(null)
  const [fieldError, setFieldError] = useState(false)
  const [signedInConflict, setSignedInConflict] = useState(false)
  const [resent, setResent] = useState(false)
  const inFlight = useRef(false)
  const deadlines = useRef(new Map<string, number>())

  useEffect(() => {
    if (!cooldown) return
    const timer = window.setTimeout(() => setCooldown(0), Math.max(0, cooldown - Date.now()))
    return () => window.clearTimeout(timer)
  }, [cooldown])

  if (session.status === 'authenticated' && !session.logoutError && !signedInConflict) {
    return <Navigate to="/dashboard" replace />
  }

  const signOutRequired = signedInConflict || session.status === 'restricted' || session.status === 'verification_required'

  async function requestLink(address: string, resend: boolean) {
    if (inFlight.current || signOutRequired) return
    const expires = deadlines.current.get(address) ?? 0
    if (expires > Date.now()) {
      setRequested(address)
      setCooldown(expires)
      setFailure(null)
      return
    }

    inFlight.current = true
    setPending(true)
    setFailure(null)
    setResent(false)
    try {
      if (resend) await api.resendEnrollment(address)
      else await api.startEnrollment(address)
      const deadline = Date.now() + issuanceIntervalMs
      for (const [key, until] of deadlines.current) {
        if (until <= Date.now()) deadlines.current.delete(key)
      }
      deadlines.current.set(address, deadline)
      setRequested(address)
      setCooldown(deadline)
      setResent(resend)
    } catch (error) {
      if (error instanceof ApiError && error.status === 409) setSignedInConflict(true)
      else setFailure(error instanceof ApiError && error.status === 429
        ? 'Too many requests. Wait a while before trying again.'
        : 'Couldn’t request a verification link. Please try again.')
    } finally {
      setPending(false)
      inFlight.current = false
    }
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const address = normalizeEmail(email)
    setFieldError(!address)
    if (address) void requestLink(address, false)
  }

  return (
    <EnrollmentPanel title={requested ? 'Check your inbox' : 'Create your account'}>
      <LogoutFeedback />
      {signOutRequired ? <>
        <StatusBanner kind="warning"><p>Sign out of this session before requesting a verification link.</p></StatusBanner>
        <Button kind="secondary" onClick={() => void session.logout()}>Sign out</Button>
      </> : requested ? <>
        <p className="entry-muted">
          If a link is available, it will be sent to <strong>{requested}</strong>. Open the link in that email to verify your address and create your account.
        </p>
        <p className="entry-muted">Email can take a few minutes to arrive. Check your spam or junk folder, or request another link.</p>
        {failure && <StatusBanner kind="danger"><p>{failure}</p></StatusBanner>}
        {resent && <StatusBanner kind="info"><p>If another link is available, it will be sent to the same address.</p></StatusBanner>}
        <div className="entry-form">
          <Button kind="secondary" fullWidth loading={pending} disabled={cooldown > 0}
            onClick={() => void requestLink(requested, true)}>
            {pending ? 'Requesting…' : 'Resend verification link'}
          </Button>
          <p className="entry-muted" role="status">{cooldown > 0 ? 'Please wait up to a minute before resending.' : 'You can request another link now.'}</p>
          <Button kind="ghost" fullWidth disabled={pending} onClick={() => {
            setEmail(requested)
            setRequested(null)
            setFailure(null)
            setFieldError(false)
            setResent(false)
          }}>Change email address</Button>
        </div>
      </> : <>
        <p className="entry-muted">Enter your email address to request a verification link.</p>
        {failure && <StatusBanner kind="danger"><p>{failure}</p></StatusBanner>}
        <form className="entry-form" onSubmit={submit} noValidate>
          <Field label="Email" htmlFor="enrollment-email" error={fieldError ? 'Enter a valid email address.' : undefined}>
            <input id="enrollment-email" name="email" type="email" autoComplete="email" autoCapitalize="none"
              className="input" required disabled={pending} value={email}
              aria-invalid={fieldError || undefined} aria-describedby={fieldError ? 'enrollment-email-error' : undefined}
              onChange={event => setEmail(event.target.value)} />
          </Field>
          <Button type="submit" fullWidth loading={pending}>{pending ? 'Requesting…' : 'Continue with email'}</Button>
        </form>
        {(session.status === 'anonymous' || session.status === 'idle' || session.status === 'loading') &&
          !session.error && !session.logoutError && <GoogleHandoff pending={session.status !== 'anonymous' || pending} />}
      </>}
      <p className="entry-switch">Already have an account? <Link to="/signin">Sign in</Link></p>
    </EnrollmentPanel>
  )
}
