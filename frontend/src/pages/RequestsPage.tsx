import { useCallback, useEffect, useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { AppShell } from '../components/AppShell'
import { Avatar, Button, EmptyState, SkeletonCard, StatusBanner } from '../components/ui'
import { api, ApiError, type MatchRequestDto } from '../lib/api'
import { safeAvatarUrl } from '../lib/media'

function requestLabel(purpose: MatchRequestDto['purpose']) {
  if (purpose === 'ROOMMATE') return 'Roommate request'
  if (purpose === 'SOCIAL') return 'Friend request'
  return 'Older request'
}
type AcceptedShortcut = {
  peerId: number
  peerName: string
  roomId: number | null
}

function formatDate(raw: string): string {
  const ts = Date.parse(raw)
  return Number.isNaN(ts) ? raw : new Date(ts).toLocaleDateString(undefined, {
    month: 'short',
    day: 'numeric',
    year: 'numeric',
  })
}

export function RequestsPage() {
  const navigate = useNavigate()
  const [incoming, setIncoming] = useState<MatchRequestDto[]>([])
  const [outgoing, setOutgoing] = useState<MatchRequestDto[]>([])
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<string | null>(null)
  const [feedback, setFeedback] = useState<string | null>(null)
  const [acceptedShortcut, setAcceptedShortcut] = useState<AcceptedShortcut | null>(null)
  const [busyIds, setBusyIds] = useState<Record<number, boolean>>({})

  const loadAll = useCallback(async (signal?: AbortSignal) => {
    try {
      const [inc, out] = await Promise.all([
        api.incomingRequests(signal),
        api.outgoingRequests(signal),
      ])
      if (signal?.aborted) return
      setIncoming(inc)
      setOutgoing(out)
    } catch (err) {
      if (signal?.aborted || (err instanceof DOMException && err.name === 'AbortError')) return
      if (err instanceof ApiError && err.status === 401) {
        navigate('/signin?next=%2Frequests', { replace: true })
        return
      }
      setError(err instanceof Error ? err.message : 'Unable to load connection requests.')
    } finally {
      if (!signal?.aborted) setLoading(false)
    }
  }, [navigate])

  useEffect(() => {
    const controller = new AbortController()
    Promise.all([
      api.incomingRequests(controller.signal),
      api.outgoingRequests(controller.signal),
    ]).then(
      ([inc, out]) => {
        if (controller.signal.aborted) return
        setIncoming(inc)
        setOutgoing(out)
        setLoading(false)
      },
      (err: unknown) => {
        if (controller.signal.aborted || (err instanceof DOMException && err.name === 'AbortError')) return
        if (err instanceof ApiError && err.status === 401) {
          navigate('/signin?next=%2Frequests', { replace: true })
          return
        }
        setError(err instanceof Error ? err.message : 'Unable to load connection requests.')
        setLoading(false)
      },
    )
    return () => controller.abort()
  }, [navigate])

  async function handleAccept(req: MatchRequestDto) {
    if (busyIds[req.id]) return
    setBusyIds((prev) => ({ ...prev, [req.id]: true }))
    setError(null)
    setFeedback(null)
    setAcceptedShortcut(null)
    try {
      await api.acceptMatchRequest(req.id)
      const [inc, out, rooms] = await Promise.all([
        api.incomingRequests(),
        api.outgoingRequests(),
        api.chatRooms().catch(() => []),
      ])
      setIncoming(inc)
      setOutgoing(out)
      const room = rooms.find((r) => r.otherUserId === req.fromUserId)
      setAcceptedShortcut({
        peerId: req.fromUserId,
        peerName: req.fromName,
        roomId: room ? room.roomId : null,
      })
      setFeedback(`Accepted ${requestLabel(req.purpose).toLowerCase()} from ${req.fromName}.`)
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Could not accept request.')
      await loadAll()
    } finally {
      setBusyIds((prev) => ({ ...prev, [req.id]: false }))
    }
  }

  async function handleReject(req: MatchRequestDto) {
    if (busyIds[req.id]) return
    setBusyIds((prev) => ({ ...prev, [req.id]: true }))
    setError(null)
    setFeedback(null)
    setAcceptedShortcut(null)
    try {
      await api.rejectMatchRequest(req.id)
      setIncoming((prev) => prev.filter((item) => item.id !== req.id))
      setFeedback(`Declined ${requestLabel(req.purpose).toLowerCase()} from ${req.fromName}.`)
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Could not reject request.')
      await loadAll()
    } finally {
      setBusyIds((prev) => ({ ...prev, [req.id]: false }))
    }
  }

  async function handleCancel(req: MatchRequestDto) {
    if (busyIds[req.id]) return
    setBusyIds((prev) => ({ ...prev, [req.id]: true }))
    setError(null)
    setFeedback(null)
    setAcceptedShortcut(null)
    try {
      await api.cancelMatchRequest(req.id)
      setOutgoing((prev) => prev.filter((item) => item.id !== req.id))
      setFeedback(`Cancelled your request to ${req.toName}.`)
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Could not cancel request.')
      await loadAll()
    } finally {
      setBusyIds((prev) => ({ ...prev, [req.id]: false }))
    }
  }

  return (
    <AppShell
      eyebrow="Connections"
      title="Connection requests"
      subtitle="Accept or decline incoming requests and manage your pending invitations."
      actions={
        <>
          <Link to="/friends" className="btn btn--secondary btn--sm">Friends</Link>
          <Link to="/discover" className="btn btn--primary btn--sm">Find matches</Link>
        </>
      }
    >
      <div className="app-stack">
        {feedback && (
          <StatusBanner kind="success">
            <p>{feedback}</p>
            {acceptedShortcut && (
              <div className="btn-row" style={{ marginTop: '0.35rem' }}>
                <Link
                  to={acceptedShortcut.roomId ? `/messages/${acceptedShortcut.roomId}` : '/messages'}
                  className="btn btn--primary btn--sm"
                >
                  Message {acceptedShortcut.peerName}
                </Link>
                <Link to={`/people/${acceptedShortcut.peerId}`} className="btn btn--secondary btn--sm">
                  View profile
                </Link>
              </div>
            )}
          </StatusBanner>
        )}

        {error && (
          <StatusBanner kind="danger">
            <p>{error}</p>
          </StatusBanner>
        )}

        {loading ? (
          <div className="app-grid-2">
            <SkeletonCard />
            <SkeletonCard />
          </div>
        ) : (
          <div className="app-grid-2">
            <section className="app-card app-stack-sm" aria-labelledby="incoming-heading">
              <div className="app-page-head" style={{ marginBottom: '0.2rem' }}>
                <div>
                  <h2 id="incoming-heading" className="app-h2">Incoming requests</h2>
                  <p className="app-muted">Only the recipient can accept or decline.</p>
                </div>
                <span className="badge badge--accent">{incoming.length}</span>
              </div>

              {incoming.length === 0 ? (
                <EmptyState
                  title="No incoming requests"
                  description="New roommate and friend requests will appear here."
                />
              ) : (
                <div className="app-stack-sm">
                  {incoming.map((req) => {
                    const busy = Boolean(busyIds[req.id])
                    const avatar = safeAvatarUrl(req.fromPicture)
                    return (
                      <article key={req.id} className="app-card app-card--muted app-stack-sm" style={{ padding: '0.85rem' }}>
                        <div className="match-card-head">
                          <div className="match-card-person">
                            <Avatar src={avatar} name={req.fromName} size="md" />
                            <div>
                              <h3 className="match-card-name">{req.fromName}</h3>
                              <p className="app-caption">{requestLabel(req.purpose)} · Sent {formatDate(req.createdAt)}</p>
                            </div>
                          </div>
                          <span className="badge badge--warm">{req.status}</span>
                        </div>
                        {!req.purpose && <p className="app-muted">Decline this older request and ask the sender to send a new one.</p>}
                        <div className="btn-row">
                          {req.purpose && (
                            <Button type="button" size="sm" loading={busy} onClick={() => void handleAccept(req)}>
                              Accept
                            </Button>
                          )}
                          <Button
                            type="button"
                            kind="secondary"
                            size="sm"
                            disabled={busy}
                            onClick={() => void handleReject(req)}
                          >
                            Reject
                          </Button>
                          <Link to={`/people/${req.fromUserId}`} className="btn btn--ghost btn--sm">
                            Profile
                          </Link>
                        </div>
                      </article>
                    )
                  })}
                </div>
              )}
            </section>

            <section className="app-card app-stack-sm" aria-labelledby="outgoing-heading">
              <div className="app-page-head" style={{ marginBottom: '0.2rem' }}>
                <div>
                  <h2 id="outgoing-heading" className="app-h2">Outgoing requests</h2>
                  <p className="app-muted">Pending requests you sent.</p>
                </div>
                <span className="badge">{outgoing.length}</span>
              </div>

              {outgoing.length === 0 ? (
                <EmptyState
                  title="No pending sent requests"
                  description="Send roommate requests from Discovery or friend requests from a student profile."
                  action={<Link to="/discover" className="btn btn--primary btn--sm">Discover matches</Link>}
                />
              ) : (
                <div className="app-stack-sm">
                  {outgoing.map((req) => {
                    const busy = Boolean(busyIds[req.id])
                    return (
                      <article key={req.id} className="app-card app-card--muted app-stack-sm" style={{ padding: '0.85rem' }}>
                        <div className="match-card-head">
                          <div className="match-card-person">
                            <Avatar name={req.toName} size="md" />
                            <div>
                              <h3 className="match-card-name">{req.toName}</h3>
                              <p className="app-caption">{requestLabel(req.purpose)} · Sent {formatDate(req.createdAt)}</p>
                            </div>
                          </div>
                          <span className="badge badge--warm">{req.status}</span>
                        </div>
                        {!req.purpose && <p className="app-muted">Cancel this older request before sending a new one.</p>}
                        <div className="btn-row">
                          <Button
                            type="button"
                            kind="danger"
                            size="sm"
                            loading={busy}
                            onClick={() => void handleCancel(req)}
                          >
                            Cancel request
                          </Button>
                          <Link to={`/people/${req.toUserId}`} className="btn btn--ghost btn--sm">
                            Profile
                          </Link>
                        </div>
                      </article>
                    )
                  })}
                </div>
              )}
            </section>
          </div>
        )}
      </div>
    </AppShell>
  )
}
