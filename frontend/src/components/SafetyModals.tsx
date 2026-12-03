import { useState, type FormEvent } from 'react'
import { api } from '../lib/api'
import { Button, Field, ModalDialog, StatusBanner } from './ui'

export function BlockUserDialog({
  open,
  userId,
  userName,
  onClose,
  onBlocked,
}: {
  open: boolean
  userId: number
  userName: string
  onClose: () => void
  onBlocked: () => void
}) {
  const [submitting, setSubmitting] = useState(false)
  const [error, setError] = useState<string | null>(null)

  async function handleConfirm() {
    if (submitting) return
    setSubmitting(true)
    setError(null)
    try {
      await api.blockUser(userId)
      onBlocked()
      onClose()
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Unable to block user.')
    } finally {
      setSubmitting(false)
    }
  }

  return (
    <ModalDialog open={open} title={`Block ${userName}?`} onClose={onClose}>
      <div className="app-stack-sm">
        <p className="app-muted">
          Blocking hides {userName} from your discovery feed, profiles, friend list, connection requests, and chat rooms. You can unblock them anytime on the Safety page.
        </p>
        {error && (
          <StatusBanner kind="danger">
            <p>{error}</p>
          </StatusBanner>
        )}
        <div className="btn-row" style={{ justifyContent: 'flex-end', marginTop: '0.5rem' }}>
          <Button type="button" kind="secondary" size="sm" onClick={onClose} disabled={submitting}>
            Cancel
          </Button>
          <Button
            type="button"
            kind="danger"
            size="sm"
            loading={submitting}
            onClick={() => void handleConfirm()}
          >
            {submitting ? 'Blocking...' : 'Confirm block'}
          </Button>
        </div>
      </div>
    </ModalDialog>
  )
}

export function ReportUserDialog({
  open,
  userId,
  userName,
  onClose,
  onReported,
}: {
  open: boolean
  userId: number
  userName: string
  onClose: () => void
  onReported: (reportId: number) => void
}) {
  const [reason, setReason] = useState('')
  const [details, setDetails] = useState('')
  const [submitting, setSubmitting] = useState(false)
  const [error, setError] = useState<string | null>(null)

  async function handleSubmit(event: FormEvent) {
    event.preventDefault()
    if (submitting) return
    const cleanReason = reason.trim()
    if (!cleanReason) {
      setError('Enter a clear reason for this report.')
      return
    }
    if (cleanReason.length > 500) {
      setError('Reason must be 500 characters or fewer.')
      return
    }
    if (details.trim().length > 4000) {
      setError('Details must be 4,000 characters or fewer.')
      return
    }

    setSubmitting(true)
    setError(null)
    try {
      const res = await api.reportUser(userId, {
        reason: cleanReason,
        details: details.trim() || undefined,
      })
      setReason('')
      setDetails('')
      onReported(res?.reportId ?? 0)
      onClose()
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Unable to submit report.')
    } finally {
      setSubmitting(false)
    }
  }

  return (
    <ModalDialog open={open} title={`Report ${userName}`} onClose={onClose}>
      <form className="app-stack-sm" onSubmit={(event) => void handleSubmit(event)} noValidate>
        <p className="app-muted">
          Reports are reviewed by UniMateLK administrators. Each student may file one report per peer.
        </p>

        {error && (
          <StatusBanner kind="danger">
            <p>{error}</p>
          </StatusBanner>
        )}

        <Field
          label="Reason"
          htmlFor={`report-reason-${userId}`}
          rightLabel={<span className="app-caption">{reason.length}/500</span>}
        >
          <input
            id={`report-reason-${userId}`}
            className="input"
            maxLength={500}
            required
            placeholder="e.g. Harassment or spam"
            value={reason}
            onChange={(event) => setReason(event.target.value)}
          />
        </Field>

        <Field
          label="Additional details (optional)"
          htmlFor={`report-details-${userId}`}
          rightLabel={<span className="app-caption">{details.length}/4000</span>}
        >
          <textarea
            id={`report-details-${userId}`}
            className="textarea"
            maxLength={4000}
            placeholder="Share helpful context for moderation review."
            value={details}
            onChange={(event) => setDetails(event.target.value)}
          />
        </Field>

        <div className="btn-row" style={{ justifyContent: 'flex-end', marginTop: '0.35rem' }}>
          <Button type="button" kind="secondary" size="sm" onClick={onClose} disabled={submitting}>
            Cancel
          </Button>
          <Button type="submit" kind="danger" size="sm" loading={submitting}>
            {submitting ? 'Submitting...' : 'Submit report'}
          </Button>
        </div>
      </form>
    </ModalDialog>
  )
}
