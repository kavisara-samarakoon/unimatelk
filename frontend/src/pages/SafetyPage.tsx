import { useCallback, useEffect, useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { AppShell } from '../components/AppShell'
import { Avatar, Button, EmptyState, SkeletonCard, StatusBanner } from '../components/ui'
import { api, ApiError, type BlockedUserCard } from '../lib/api'

function formatDate(iso: string): string {
  const ts = Date.parse(iso)
  return Number.isNaN(ts) ? iso : new Date(ts).toLocaleDateString(undefined, {
    month: 'short',
    day: 'numeric',
    year: 'numeric',
  })
}

export function SafetyPage() {
  const navigate = useNavigate()
  const [blocks, setBlocks] = useState<BlockedUserCard[]>([])
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<string | null>(null)
  const [feedback, setFeedback] = useState<string | null>(null)
  const [unblockingIds, setUnblockingIds] = useState<Record<number, boolean>>({})

  const loadBlocks = useCallback(async (signal?: AbortSignal) => {
    try {
      const list = await api.blockedUsers(signal)
      if (!signal?.aborted) {
        setBlocks(list)
        setError(null)
      }
    } catch (err) {
      if (signal?.aborted || (err instanceof DOMException && err.name === 'AbortError')) return
      if (err instanceof ApiError && err.status === 401) {
        navigate('/signin?next=%2Fsafety', { replace: true })
        return
      }
      setError(err instanceof Error ? err.message : 'Unable to load blocked accounts.')
    } finally {
      if (!signal?.aborted) setLoading(false)
    }
  }, [navigate])

  useEffect(() => {
    const controller = new AbortController()
    api.blockedUsers(controller.signal).then(
      (list) => {
        if (controller.signal.aborted) return
        setBlocks(list)
        setError(null)
        setLoading(false)
      },
      (err: unknown) => {
        if (controller.signal.aborted || (err instanceof DOMException && err.name === 'AbortError')) return
        if (err instanceof ApiError && err.status === 401) {
          navigate('/signin?next=%2Fsafety', { replace: true })
          return
        }
        setError(err instanceof Error ? err.message : 'Unable to load blocked accounts.')
        setLoading(false)
      },
    )
    return () => controller.abort()
  }, [navigate])

  async function handleUnblock(card: BlockedUserCard) {
    if (unblockingIds[card.blockedUserId]) return
    setUnblockingIds((prev) => ({ ...prev, [card.blockedUserId]: true }))
    setError(null)
    setFeedback(null)
    try {
      await api.unblockUser(card.blockedUserId)
      setBlocks((prev) => prev.filter((item) => item.blockedUserId !== card.blockedUserId))
      setFeedback(`Unblocked ${card.blockedName}. Any previously declined or cancelled requests are not recreated automatically.`)
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Could not unblock user.')
      await loadBlocks()
    } finally {
      setUnblockingIds((prev) => ({ ...prev, [card.blockedUserId]: false }))
    }
  }

  return (
    <AppShell
      eyebrow="Trust & Safety"
      title="Safety & blocked accounts"
      subtitle="Manage students you have blocked. Blocking suppresses discovery, profile access, requests, and messaging."
      actions={
        <Link to="/discover" className="btn btn--secondary btn--sm">Back to Discovery</Link>
      }
    >
      <div className="app-stack">
        {feedback && (
          <StatusBanner kind="success">
            <p>{feedback}</p>
          </StatusBanner>
        )}

        {error && (
          <StatusBanner kind="danger">
            <p>{error}</p>
          </StatusBanner>
        )}

        <section className="app-card app-stack-sm" aria-labelledby="blocked-heading">
          <div className="app-page-head" style={{ marginBottom: '0.2rem' }}>
            <div>
              <h2 id="blocked-heading" className="app-h2">Blocked accounts</h2>
              <p className="app-muted">
                You can block or report peers directly from their student profile or conversation header.
              </p>
            </div>
            <span className="badge">{blocks.length} blocked</span>
          </div>

          {loading ? (
            <SkeletonCard />
          ) : blocks.length === 0 ? (
            <EmptyState
              title="No blocked accounts"
              description="Students you block will appear here so you can review or lift your block anytime."
            />
          ) : (
            <div className="app-stack-sm">
              {blocks.map((item) => {
                const busy = Boolean(unblockingIds[item.blockedUserId])
                return (
                  <article
                    key={item.blockedUserId}
                    className="app-card app-card--muted match-card-head"
                    style={{ padding: '0.85rem', alignItems: 'center', flexWrap: 'wrap' }}
                  >
                    <div className="match-card-person">
                      <Avatar name={item.blockedName} size="md" />
                      <div>
                        <h3 className="match-card-name">{item.blockedName}</h3>
                        <p className="app-caption">Blocked on {formatDate(item.createdAt)}</p>
                      </div>
                    </div>

                    <Button
                      type="button"
                      kind="secondary"
                      size="sm"
                      loading={busy}
                      onClick={() => void handleUnblock(item)}
                    >
                      {busy ? 'Unblocking...' : 'Unblock'}
                    </Button>
                  </article>
                )
              })}
            </div>
          )}
        </section>

        <section className="app-card app-stack-sm" aria-labelledby="privacy-guidance-heading">
          <h2 id="privacy-guidance-heading" className="app-h2">How privacy &amp; safety enforcement works</h2>
          <p className="app-muted">
            Contact details (phone and social links) are only shared with accepted matches when contact visibility is enabled in Profile. Blocking works both ways across search, requests, chat rooms, and private image attachments, and reporting alerts approved moderators for review.
          </p>
        </section>
      </div>
    </AppShell>
  )
}
