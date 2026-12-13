import { useRef, useState, type FormEvent } from 'react'
import { api, ApiError } from '../lib/api'
import { useSession } from '../lib/session'
import { PasswordInput } from './EntryLayout'
import { Button, Field, ModalDialog, StatusBanner } from './ui'
import { DeletionAcknowledgement, DeletionConsequences } from './DeletionDetails'

export function AccountDeletionSettings({ provider }: { provider: 'LOCAL' | 'GOOGLE' }) {
  const session = useSession()
  const [open, setOpen] = useState(false)
  const [acknowledged, setAcknowledged] = useState(false)
  const [busy, setBusy] = useState(false)
  const [sent, setSent] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const pending = useRef(false)

  function close() {
    if (pending.current) return
    setOpen(false)
    setAcknowledged(false)
    setError(null)
  }

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (pending.current || !acknowledged) return
    const data = new FormData(event.currentTarget)
    pending.current = true
    setBusy(true)
    setError(null)
    try {
      if (provider === 'LOCAL') {
        await api.deleteLocalAccount(String(data.get('password') ?? ''), 'DELETE')
        session.completeRevocation('deletion')
      } else {
        await api.requestGoogleDeletion('DELETE')
        setSent(true)
        setAcknowledged(false)
      }
    } catch (failure) {
      const status = failure instanceof ApiError ? failure.status : null
      setError(status === 422 ? 'Current password is incorrect.'
        : status === 429 ? 'Please wait before trying again.'
          : 'Couldn’t confirm this request. Check your session before trying again.')
    } finally {
      pending.current = false
      setBusy(false)
    }
  }

  return <section className="guardian-email-settings app-stack-sm" aria-labelledby="account-deletion-title">
    <h3 className="app-h3" id="account-deletion-title">Account deletion</h3>
    <p>Permanently close your UniMateLK account.</p>
    <div className="btn-row">
      <Button type="button" kind="secondary" onClick={() => setOpen(true)}>Delete account</Button>
    </div>
    <ModalDialog open={open} title="Delete your account?" className="guardian-security-dialog" onClose={close} dismissible={!busy}>
      {open && <form className="app-stack-sm" onSubmit={event => void submit(event)}>
        <DeletionConsequences />
        {provider === 'LOCAL' ? (
          <Field label="Current password" htmlFor="account-deletion-password">
            <PasswordInput label="current password" id="account-deletion-password" name="password" className="input"
              autoComplete="current-password" required disabled={busy} />
          </Field>
        ) : (
          <p>We’ll send a link to your verified sign-in email. Open it in this browser within 10 minutes to confirm deletion.</p>
        )}
        {sent && <StatusBanner kind="success" confirmed><p>Confirmation link requested. Requesting another link invalidates the previous one.</p></StatusBanner>}
        {error && <StatusBanner kind="danger"><p>{error}</p></StatusBanner>}
        <DeletionAcknowledgement id="account-deletion-acknowledgement" disabled={busy} checked={acknowledged} onChange={setAcknowledged} />
        <div className="btn-row">
          <Button type="button" kind="secondary" disabled={busy} onClick={close}>Cancel</Button>
          <Button type="submit" kind="danger" disabled={busy || !acknowledged} loading={busy}>
            {provider === 'LOCAL' ? 'Permanently delete account' : sent ? 'Request another link' : 'Send confirmation link'}
          </Button>
        </div>
      </form>}
    </ModalDialog>
  </section>
}
