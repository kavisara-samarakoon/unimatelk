import { useEffect, useRef, useState, type FormEvent } from 'react'
import { api, ApiError, type EmailChangeSettings as Settings } from '../lib/api'
import { PasswordInput } from './EntryLayout'
import { Button, Field, StatusBanner } from './ui'

function updateError(error: unknown) {
  if (error instanceof ApiError) {
    switch (error.status) {
      case 400: return 'Check the email address or refresh your pending request.'
      case 409: return 'This email address is unavailable.'
      case 422: return 'Current password is incorrect.'
      case 429: return 'Please wait before requesting another link or trying again.'
    }
  }
  return 'Couldn’t confirm the request. Check your inbox or try again later.'
}

export function EmailChangeSettings({ provider }: { provider: 'LOCAL' | 'GOOGLE' }) {
  const [settings, setSettings] = useState<Settings | null>(null)
  const [loadError, setLoadError] = useState(false)
  const [loadAttempt, setLoadAttempt] = useState(0)
  const [form, setForm] = useState<'request' | 'resend' | null>(null)
  const [busy, setBusy] = useState(false)
  const [failure, setFailure] = useState<string | null>(null)
  const [feedback, setFeedback] = useState<string | null>(null)
  const [time, setTime] = useState(Date.now)
  const mutation = useRef<AbortController | null>(null)
  const retryAt = settings?.retryAt
  const waitSeconds = retryAt ? Math.max(0, Math.ceil((Date.parse(retryAt) - time) / 1000)) : 0

  useEffect(() => {
    const controller = new AbortController()
    void api.emailChangeSettings(controller.signal).then(
      value => { if (!controller.signal.aborted) setSettings(value) },
      () => { if (!controller.signal.aborted) setLoadError(true) },
    )
    return () => controller.abort()
  }, [loadAttempt])

  useEffect(() => () => mutation.current?.abort(), [])

  useEffect(() => {
    if (!retryAt) return
    const interval = window.setInterval(() => {
      const now = Date.now()
      setTime(now)
      if (now >= Date.parse(retryAt)) window.clearInterval(interval)
    }, 1000)
    return () => window.clearInterval(interval)
  }, [retryAt])

  async function update(run: (signal: AbortSignal) => Promise<Settings>, message: string) {
    if (mutation.current) return
    const controller = new AbortController()
    mutation.current = controller
    const { signal } = controller
    setBusy(true)
    setFailure(null)
    setFeedback(null)
    try {
      const value = await run(signal)
      if (signal.aborted) return
      setSettings(value)
      setTime(Date.now())
      setFeedback(message)
      setForm(null)
    } catch (error) {
      if (signal.aborted) return
      setFailure(updateError(error))
      if (error instanceof ApiError && (error.status === 429 || error.status === 400)) {
        const value = await api.emailChangeSettings(signal).catch(() => null)
        if (value && !signal.aborted) {
          setSettings(value)
          setTime(Date.now())
          if (!value.pending && form === 'resend') setForm(null)
        }
      }
    } finally {
      if (!signal.aborted) setBusy(false)
      mutation.current = null
    }
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (waitSeconds > 0 || busy) return
    const data = new FormData(event.currentTarget)
    const currentPassword = String(data.get('currentPassword') ?? '')
    const pending = settings?.pending
    if (form === 'resend' && pending) {
      void update(signal => api.resendEmailChange({ issuedAt: pending.issuedAt, currentPassword }, signal),
        'Replacement link requested. Only the latest link can be used.')
    } else if (form === 'request') {
      const newEmail = String(data.get('newEmail') ?? '').trim()
      void update(signal => api.requestEmailChange({ newEmail, currentPassword }, signal),
        'Verification link requested. Check the inbox for your new address.')
    }
  }

  function openForm(next: 'request' | 'resend') {
    setFeedback(null)
    setFailure(null)
    setForm(next)
  }

  return (
    <section className="guardian-email-settings app-stack-sm" aria-labelledby="account-email-title">
      <h3 className="app-h3" id="account-email-title">Sign-in email</h3>
      {settings ? (
        <p className="guardian-email-address">
          <strong>{settings.currentEmail}</strong>
          <span className="app-muted">{settings.verified ? 'Verified' : 'Unverified'}</span>
        </p>
      ) : loadError ? (
        <div className="app-stack-sm">
          <p role="alert">Couldn’t load your sign-in email.</p>
          <div className="btn-row">
            <Button kind="secondary" size="sm" onClick={() => { setLoadError(false); setLoadAttempt(attempt => attempt + 1) }}>Retry</Button>
          </div>
        </div>
      ) : <p role="status">Loading your sign-in email…</p>}
      {provider === 'GOOGLE' && <p>UniMateLK uses the email associated with your Google sign-in. Email changes are unavailable for Google accounts.</p>}
      {settings?.changeAvailable && <>
        <p>Your current email stays active until you confirm the new address.</p>
        {settings.pending && <div className="app-stack-sm">
          <p className="guardian-email-address">Awaiting verification for <strong>{settings.pending.newEmail}</strong></p>
          <p className="app-muted">Requesting another verification link invalidates the previous link.</p>
        </div>}
        {failure && <StatusBanner kind="danger"><p>{failure}</p></StatusBanner>}
        {feedback && <StatusBanner kind="success" confirmed><p>{feedback}</p></StatusBanner>}
        {waitSeconds > 0 && <p className="app-caption">Another link can be requested in {waitSeconds}s.</p>}
        {form ? (
          <form key={form} className="app-stack-sm" onSubmit={submit}>
            {form === 'request' && <Field label="New email address" htmlFor="account-new-email">
              <input className="input" type="email" name="newEmail" id="account-new-email" autoComplete="email"
                autoCapitalize="none" spellCheck={false} maxLength={254} required disabled={busy} />
            </Field>}
            <Field label="Current password" htmlFor="account-email-password">
              <PasswordInput label="current password" id="account-email-password" name="currentPassword"
                className="input" autoComplete="current-password" spellCheck={false} required disabled={busy} />
            </Field>
            <div className="btn-row">
              <Button type="submit" kind="secondary" loading={busy} disabled={busy || waitSeconds > 0}>
                {form === 'resend' ? 'Resend verification link' : 'Send verification link'}
              </Button>
              <Button type="button" kind="secondary" disabled={busy} onClick={() => { setForm(null); setFailure(null) }}>Close form</Button>
            </div>
          </form>
        ) : <div className="btn-row">
          {settings.pending ? <>
            <Button type="button" kind="secondary" disabled={busy || waitSeconds > 0} onClick={() => openForm('resend')}>
              Request another link
            </Button>
            <Button type="button" kind="secondary" loading={busy} onClick={() => {
              const pending = settings.pending
              if (pending) void update(signal => api.cancelEmailChange(pending.issuedAt, signal), 'Email change cancelled.')
            }}>Cancel email change</Button>
          </> : <Button type="button" kind="secondary" disabled={busy || waitSeconds > 0} onClick={() => openForm('request')}>
            Change email address
          </Button>}
        </div>}
      </>}
    </section>
  )
}
