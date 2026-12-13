import { useEffect, useRef, useState, type FormEvent } from 'react'
import { Link } from 'react-router'
import { EnrollmentPanel } from '../components/EnrollmentPanel'
import { PasswordInput } from '../components/EntryLayout'
import { Button, Field, StatusBanner } from '../components/ui'
import { api, ApiError, type EmailChangeSettings } from '../lib/api'
import type { EnrollmentGrant } from './VerifyEmailPage'

type Access = 'checking' | 'sign-in' | 'unavailable' | 'retry'

export function ConfirmEmailChangePage({ grant }: { grant: EnrollmentGrant }) {
  const [result, setResult] = useState<'pending' | 'unavailable' | 'complete'>(grant.token ? 'pending' : 'unavailable')
  const [access, setAccess] = useState<Access | EmailChangeSettings>('checking')
  const [check, setCheck] = useState(0)
  const [busy, setBusy] = useState(false)
  const [failure, setFailure] = useState<string | null>(null)
  const inFlight = useRef(false)
  const { signal } = grant

  useEffect(() => {
    if (!grant.token) return
    void api.emailChangeSettings(signal).then(
      settings => { if (!signal.aborted) setAccess(settings.changeAvailable ? settings : 'unavailable') },
      error => {
        if (signal.aborted) return
        if (error instanceof ApiError && error.status === 401) setAccess('sign-in')
        else if (error instanceof ApiError && error.status === 403) setAccess('unavailable')
        else setAccess('retry')
      },
    )
  }, [check, grant, signal])

  async function confirm(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const token = grant.token
    if (!token || signal.aborted || inFlight.current || typeof access === 'string') return
    const data = new FormData(event.currentTarget)
    const currentPassword = String(data.get('currentPassword') ?? '')
    inFlight.current = true
    setBusy(true)
    setFailure(null)
    try {
      await api.confirmEmailChange(token, currentPassword, signal)
      if (!signal.aborted) {
        grant.clear()
        setResult('complete')
      }
    } catch (error) {
      if (signal.aborted) return
      const status = error instanceof ApiError ? error.status : undefined
      switch (status) {
        case 400: grant.clear(); setResult('unavailable'); break
        case 401: setAccess('sign-in'); break
        case 403: setAccess('unavailable'); break
        case 409: setFailure('This email address is unavailable. Return to Account security to request a different address.'); break
        case 422: setFailure('Current password is incorrect.'); break
        case 429: setFailure('Too many attempts. Wait before trying again.'); break
        default: setFailure('Couldn’t confirm the change. If you already finished, try signing in with the new email.')
      }
    } finally {
      inFlight.current = false
      if (!signal.aborted) setBusy(false)
    }
  }

  const title = result === 'complete' ? 'Sign-in email changed'
    : result === 'unavailable' ? 'Verification link unavailable' : 'Confirm your email change'

  return (
    <EnrollmentPanel title={title} standalone brandOnly headingClassName="entry-verification-heading">
      {result === 'complete' ? <>
        <StatusBanner kind="success" confirmed><p>You’re signed out of UniMateLK on all devices. Sign in with your new email and existing password.</p></StatusBanner>
        <Link to="/signin" reloadDocument className="btn btn--primary btn--full">Continue to sign in</Link>
      </> : result === 'unavailable' ? <>
        <StatusBanner kind="warning"><p>This link is missing, expired or no longer valid.</p></StatusBanner>
        <p className="entry-muted">Reopen the latest verification link from your inbox or request another in Account security.</p>
        <Link to="/safety" reloadDocument className="btn btn--secondary btn--full">Return to Privacy &amp; safety</Link>
      </> : <>
        {failure && <StatusBanner kind="danger"><p>{failure}</p></StatusBanner>}
        {access === 'checking' && <p role="status">Checking your session…</p>}
        {access === 'retry' && <Button kind="secondary" onClick={() => { setAccess('checking'); setCheck(value => value + 1) }}>Retry session check</Button>}
        {access === 'unavailable' && <StatusBanner kind="warning"><p>Open this link in a browser signed in to the local student account that requested the change.</p></StatusBanner>}
        {access === 'sign-in' && <>
          <p className="entry-muted">Sign in with your current email, then reopen the same link from your inbox.</p>
          <Link to="/signin" reloadDocument className="btn btn--primary btn--full">Sign in with your current email</Link>
        </>}
        {typeof access !== 'string' && <>
          <p className="entry-muted">Enter the current password for <strong>{access.currentEmail}</strong> to confirm the address change and sign out all UniMateLK sessions.</p>
          <form className="entry-form" onSubmit={(event) => void confirm(event)}>
            <Field label="Current password" htmlFor="email-change-confirm-password">
              <PasswordInput label="current password" id="email-change-confirm-password" name="currentPassword"
                className="input" autoComplete="current-password" spellCheck={false} required disabled={busy} />
            </Field>
            <Button type="submit" fullWidth loading={busy}>{busy ? 'Confirming…' : 'Confirm email change'}</Button>
          </form>
        </>}
      </>}
    </EnrollmentPanel>
  )
}
