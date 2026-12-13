import { useState, type FormEvent } from 'react'
import { api, ApiError, checkPasswordPolicy } from '../lib/api'
import { useSession } from '../lib/session'
import { PasswordInput } from './EntryLayout'
import { EmailChangeSettings } from './EmailChangeSettings'
import { AccountDeletionSettings } from './AccountDeletionSettings'
import { Button, Field, ModalDialog, StatusBanner } from './ui'

function passwordError(error: unknown) {
  if (error instanceof ApiError) {
    switch (error.status) {
      case 400: return 'Check the new password and its confirmation.'
      case 409: return 'Choose a password different from your current password.'
      case 422: return 'Current password is incorrect.'
      case 429: return 'Too many password attempts. Try again later.'
    }
  }
  return 'Couldn’t confirm the password change. Please try again.'
}

function validatePasswordChange(current: string, replacement: string, confirmation: string) {
  if (!current) return 'Enter your current password.'
  const policy = checkPasswordPolicy(replacement)
  if (!policy.valid) return policy.reason ?? 'Enter a valid new password.'
  if (replacement === current) return 'Choose a password different from your current password.'
  if (replacement !== confirmation) return 'Passwords do not match.'
  return null
}

export function AccountSecurityPanel({ provider }: { provider: 'LOCAL' | 'GOOGLE' }) {
  const session = useSession()
  const [busy, setBusy] = useState<'password' | 'sessions' | null>(null)
  const [passwordFailure, setPasswordFailure] = useState<string | null>(null)
  const [signOutFailure, setSignOutFailure] = useState<string | null>(null)
  const [confirmSignOut, setConfirmSignOut] = useState(false)

  async function changePassword(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (busy) return
    const fields = new FormData(event.currentTarget)
    const currentPassword = String(fields.get('currentPassword') ?? '')
    const newPassword = String(fields.get('newPassword') ?? '')
    const confirmPassword = String(fields.get('confirmPassword') ?? '')
    const failure = validatePasswordChange(currentPassword, newPassword, confirmPassword)
    setPasswordFailure(failure)
    if (failure) return
    setBusy('password')
    try {
      await api.changePassword({ currentPassword, newPassword, confirmPassword })
      session.completeRevocation('password')
    } catch (error) {
      setPasswordFailure(passwordError(error))
    } finally {
      setBusy(null)
    }
  }

  async function signOutAll() {
    if (busy) return
    setSignOutFailure(null)
    setBusy('sessions')
    try {
      await api.signOutAll()
      session.completeRevocation('sessions')
    } catch {
      setSignOutFailure('Couldn’t confirm sign-out from all devices. Please try again.')
    } finally {
      setBusy(null)
    }
  }

  return (
    <section id="account-security" className="guardian-deck guardian-security" aria-labelledby="account-security-title">
      <h2 id="account-security-title">Account security</h2>
      <section className="guardian-blocked app-stack-sm" aria-labelledby="change-password-title">
        <h3 id="change-password-title" className="app-h3">Change password</h3>
        {provider === 'LOCAL' ? <>
          <p>Changing your password signs you out of UniMateLK on all devices.</p>
          <form className="app-stack-sm" onSubmit={(event) => void changePassword(event)}>
            <Field label="Current password" htmlFor="account-current-password">
              <PasswordInput label="current password" id="account-current-password" name="currentPassword"
                className="input" autoComplete="current-password" spellCheck={false} required disabled={busy !== null} />
            </Field>
            <Field label="New password" htmlFor="account-new-password" hint="Use at least 8 characters and at most 72 UTF-8 bytes.">
              <PasswordInput label="new password" id="account-new-password" name="newPassword" className="input"
                aria-describedby="account-new-password-hint" autoComplete="new-password" spellCheck={false}
                required disabled={busy !== null} />
            </Field>
            <Field label="Confirm new password" htmlFor="account-confirm-password">
              <PasswordInput label="new password confirmation" id="account-confirm-password" name="confirmPassword"
                className="input" autoComplete="new-password" spellCheck={false} required disabled={busy !== null} />
            </Field>
            {passwordFailure && <StatusBanner kind="danger"><p>{passwordFailure}</p></StatusBanner>}
            <div className="btn-row">
              <Button type="submit" kind="secondary" loading={busy === 'password'} disabled={busy !== null}>
                {busy === 'password' ? 'Changing password…' : 'Change password'}
              </Button>
            </div>
          </form>
        </> : <p>You sign in with Google. This account has no UniMateLK password.</p>}
      </section>
      <section className="guardian-guidance app-stack-sm" aria-labelledby="account-sessions-title">
        <h3 id="account-sessions-title" className="app-h3">Sign-in sessions</h3>
        <p>Use Sign out in the account menu to leave this browser. To end every UniMateLK session, including this one, sign out from all devices.</p>
        {!confirmSignOut && signOutFailure && <StatusBanner kind="danger"><p>{signOutFailure}</p></StatusBanner>}
        <div className="btn-row">
          <Button type="button" kind="secondary" disabled={busy !== null} onClick={() => setConfirmSignOut(true)}>
            Sign out from all devices
          </Button>
        </div>
      </section>
      <EmailChangeSettings provider={provider} />
      <AccountDeletionSettings provider={provider} />
      <ModalDialog open={confirmSignOut} title="Sign out from all devices?" className="guardian-security-dialog"
        onClose={() => setConfirmSignOut(false)}>
        <div className="app-stack-sm">
          <p>This ends every UniMateLK session, including this browser. You can sign in again as usual.</p>
          {signOutFailure && <StatusBanner kind="danger"><p>{signOutFailure}</p></StatusBanner>}
          <div className="btn-row">
            <Button type="button" kind="secondary" onClick={() => setConfirmSignOut(false)}>Cancel</Button>
            <Button type="button" kind="danger" loading={busy === 'sessions'} disabled={busy !== null}
              onClick={() => void signOutAll()}>
              {busy === 'sessions' ? 'Signing out…' : 'Confirm sign out'}
            </Button>
          </div>
        </div>
      </ModalDialog>
    </section>
  )
}
