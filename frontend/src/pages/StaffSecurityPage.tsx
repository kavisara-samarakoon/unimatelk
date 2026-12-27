import { useEffect, useRef, useState } from 'react'
import { Link, useLocation } from 'react-router'
import { AppShell } from '../components/AppShell'
import { FlowIcon } from '../components/FlowIcon'
import { Button, ModalDialog, StatusBanner } from '../components/ui'
import { ApiError } from '../lib/api'
import { useSession } from '../lib/session'
import {
  assertStaffKey, registerStaffKey, removeStaffKey, staffError, staffState,
  type StaffRegistrationMethod, type StaffState,
} from '../lib/staffWebAuthn'

export function StaffSecurityPage() {
  const session = useSession()
  const location = useLocation()
  const stepUpRequired = location.state?.sensitiveActionVerificationRequired === true
  const staff = session.status === 'authenticated' && session.user.staffMfa
  const isMainAdmin = session.status === 'authenticated' && session.user.role === 'MAIN_ADMIN'
  const [state, setState] = useState<StaffState | null>(null)
  const [code, setCode] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')
  const [removal, setRemoval] = useState<{ id: string; lost: boolean } | null>(null)
  const panel = useRef<HTMLElement>(null)
  const supported = typeof PublicKeyCredential !== 'undefined' && window.isSecureContext
  const registrationDisabled = !state || busy || !code.trim() || (!state.fresh && state.keys.some(key => key.verified))

  useEffect(() => { panel.current?.focus() }, [])

  useEffect(() => {
    if (!staff) return
    const controller = new AbortController()
    staffState(controller.signal).then(setState, () => {
      if (!controller.signal.aborted) setError('Staff verification status is unavailable.')
    })
    return () => controller.abort()
  }, [staff])

  async function run(action: () => Promise<void>, message: string) {
    setBusy(true)
    setError('')
    setNotice('')
    try {
      await action()
      await session.refresh()
      setState(await staffState())
      setNotice(message)
    } catch (failure) {
      setError(staffError(failure))
      if (failure instanceof ApiError && failure.status === 403) {
        const updated = await staffState().catch(() => null)
        if (updated) setState(updated)
      }
    } finally {
      setBusy(false)
    }
  }

  async function revoke(id: string, lost: boolean) {
    setBusy(true)
    setError('')
    setNotice('')
    setRemoval(null)
    try {
      await removeStaffKey(id, lost)
      await session.logout()
    } catch (failure) {
      setError(staffError(failure))
    } finally {
      setBusy(false)
    }
  }

  function register(method: StaffRegistrationMethod) {
    if (registrationDisabled) return
    void run(() => registerStaffKey(code.trim(), () => setCode(''), method),
      'Authenticator registered. Contact your operator for verification.')
  }

  return (
    <AppShell title="Staff security">
      <section className="app-card app-stack-sm" aria-label="Staff authentication" tabIndex={-1} ref={panel}>
        {!staff && <p>Staff access is unavailable for this account.</p>}
        {error && <StatusBanner kind="danger">{error}</StatusBanner>}
        {notice && <StatusBanner kind="success">{notice}</StatusBanner>}
        {staff && stepUpRequired && !state?.fresh && (
          <StatusBanner kind="warning">
            Sensitive-action verification is required. Select “Verify again for sensitive actions,” then return to administration and submit the change again.
          </StatusBanner>
        )}
        {staff && !supported && <p>This browser or connection does not support WebAuthn. Use a supported browser over HTTPS.</p>}
        {staff && state && !state.configured && <p>Staff authentication has not been configured.</p>}
        {staff && state?.configured && !state.available && (
          <>
            <p>Your staff verification session has expired. Sign in again to continue.</p>
            <Button kind="secondary" onClick={() => void session.logout()}>Sign out to verify again</Button>
          </>
        )}
        {staff && supported && state?.configured && state.available && (
          <>
            {state.active && (
              <Link to="/admin" className="btn btn--primary staff-admin-action">
                Open administration
                <FlowIcon name="arrow" />
              </Link>
            )}
            {isMainAdmin
              ? <p>Main administrator access requires your designated Apple Passwords passkey.</p>
              : !state.active && <p>Staff access requires one independently enrolled passkey verified by your operator.</p>}
            {state.keys.some(key => key.verified && (!isMainAdmin || key.pinned)) && (
              <Button kind={state.active ? 'secondary' : 'primary'} disabled={busy} onClick={() => void run(
                () => assertStaffKey(state.active ? 'step-up' : 'sign-in'), 'Authenticator verified.',
              )}>{state.active ? 'Verify again for sensitive actions' : 'Verify with an authenticator'}</Button>
            )}
            <ul>
              {state.keys.map((key, index) => (
                <li key={key.id}>
                  Authenticator {index + 1}{key.verified ? '' : ' — waiting for operator verification'}
                  {key.pinned && ' — designated Apple Passwords passkey'}
                  {key.backupEligible && ' — backup eligible'}
                  {state.fresh && !key.pinned && state.keys.some(other => other.id !== key.id && other.verified) && (
                    <div className="btn-row">
                      <Button kind="secondary" size="sm" disabled={busy} onClick={() => setRemoval({ id: key.id, lost: false })}>
                        Remove authenticator {index + 1}
                      </Button>
                      <Button kind="secondary" size="sm" disabled={busy || !key.verified}
                        onClick={() => setRemoval({ id: key.id, lost: true })}>
                        Report authenticator {index + 1} lost
                      </Button>
                    </div>
                  )}
                </li>
              ))}
            </ul>
            <form onSubmit={(event) => {
              event.preventDefault()
              register('default')
            }}>
              <label htmlFor="staff-enrollment">Operator enrollment code</label>
              <input id="staff-enrollment" className="input" type="password" autoComplete="off" value={code}
                onChange={(event) => setCode(event.target.value)} />
              <div className="btn-row">
                <Button type="submit" kind="secondary" disabled={registrationDisabled}>Register authenticator</Button>
                <Button type="button" kind="secondary" disabled={registrationDisabled}
                  onClick={() => register('android')}>Register using Android</Button>
              </div>
            </form>
            <p>If every authenticator is lost, contact your authorized staff operator for supervised recovery.</p>
          </>
        )}
      </section>
      <ModalDialog open={removal !== null} title={removal?.lost ? 'Revoke lost authenticator?' : 'Remove authenticator?'}
        onClose={() => setRemoval(null)}>
        <p>You’ll be signed out. Use your remaining authenticator when you sign in again.</p>
        <div className="btn-row">
          <Button kind="secondary" onClick={() => setRemoval(null)}>Cancel</Button>
          {removal && <Button onClick={() => void revoke(removal.id, removal.lost)}>
            {removal.lost ? 'Revoke lost authenticator' : 'Remove authenticator'}
          </Button>}
        </div>
      </ModalDialog>
    </AppShell>
  )
}
