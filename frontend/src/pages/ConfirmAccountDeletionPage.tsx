import { useRef, useState, type FormEvent } from 'react'
import { Link } from 'react-router'
import { DeletionAcknowledgement, DeletionConsequences } from '../components/DeletionDetails'
import { EnrollmentPanel } from '../components/EnrollmentPanel'
import { Button, StatusBanner } from '../components/ui'
import { api, ApiError } from '../lib/api'
import type { EnrollmentGrant } from './VerifyEmailPage'

export function ConfirmAccountDeletionPage({ grant }: { grant: EnrollmentGrant }) {
  const [result, setResult] = useState<'pending' | 'invalid' | 'complete'>(grant.token ? 'pending' : 'invalid')
  const [acknowledged, setAcknowledged] = useState(false)
  const [busy, setBusy] = useState(false)
  const [failure, setFailure] = useState<string | null>(null)
  const pending = useRef(false)

  async function confirm(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const { token, signal } = grant
    if (!token || signal.aborted || pending.current || !acknowledged) return
    pending.current = true
    setBusy(true)
    setFailure(null)
    try {
      await api.confirmGoogleDeletion(token, 'DELETE', signal)
      if (!signal.aborted) {
        grant.clear()
        setResult('complete')
      }
    } catch (error) {
      if (signal.aborted) return
      const status = error instanceof ApiError ? error.status : null
      if (status === 400 || status === 401 || status === 403) {
        grant.clear()
        setResult('invalid')
      } else {
        setFailure(status === 429 ? 'Too many attempts. Wait before trying again.'
          : 'Couldn’t confirm closure. Check your account before trying again.')
      }
    } finally {
      pending.current = false
      if (!signal.aborted) setBusy(false)
    }
  }

  const title = result === 'complete' ? 'Your account is closed'
    : result === 'invalid' ? 'Deletion link unavailable' : 'Confirm account deletion'
  return <EnrollmentPanel title={title} standalone brandOnly headingClassName="entry-verification-heading">
    {result === 'complete' ? <>
      <StatusBanner kind="success" confirmed><p>Your UniMateLK account is permanently closed. All sessions were signed out.</p></StatusBanner>
      <Link to="/" reloadDocument className="btn btn--secondary btn--full">Return to UniMateLK</Link>
    </> : result === 'invalid' ? <>
      <StatusBanner kind="warning"><p>Open the latest link within 10 minutes in the signed-in browser where you requested it.</p></StatusBanner>
      <Link to="/safety" reloadDocument className="btn btn--secondary btn--full">Return to Privacy &amp; safety</Link>
    </> : <form className="entry-form" onSubmit={event => void confirm(event)}>
      <DeletionConsequences />
      <p className="entry-muted">Confirm in the browser where you requested this link.</p>
      {failure && <StatusBanner kind="danger"><p>{failure}</p></StatusBanner>}
      <DeletionAcknowledgement id="confirm-deletion-acknowledgement" disabled={busy} checked={acknowledged} onChange={setAcknowledged} />
      <Button type="submit" kind="danger" fullWidth disabled={!acknowledged || busy} loading={busy}>Permanently delete account</Button>
      <Link to="/safety" reloadDocument className="btn btn--secondary btn--full">Cancel</Link>
    </form>}
  </EnrollmentPanel>
}
