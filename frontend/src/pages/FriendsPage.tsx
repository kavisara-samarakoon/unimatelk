import { useEffect, useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { AppShell } from '../components/AppShell'
import { Avatar, EmptyState, SkeletonCard, StatusBanner } from '../components/ui'
import { api, ApiError, type ChatRoomCard, type FriendDto } from '../lib/api'
import { safeAvatarUrl } from '../lib/media'

export function FriendsPage() {
  const navigate = useNavigate()
  const [friends, setFriends] = useState<FriendDto[]>([])
  const [rooms, setRooms] = useState<ChatRoomCard[]>([])
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    const controller = new AbortController()
    Promise.all([
      api.friends(controller.signal),
      api.chatRooms(controller.signal).catch(() => [] as ChatRoomCard[]),
    ]).then(
      ([friendList, roomList]) => {
        if (controller.signal.aborted) return
        setFriends(friendList)
        setRooms(roomList)
        setLoading(false)
      },
      (err: unknown) => {
        if (controller.signal.aborted || (err instanceof DOMException && err.name === 'AbortError')) return
        if (err instanceof ApiError && err.status === 401) {
          navigate('/signin?next=%2Ffriends', { replace: true })
          return
        }
        setError(err instanceof Error ? err.message : 'Unable to load friends list.')
        setLoading(false)
      },
    )
    return () => controller.abort()
  }, [navigate])

  const roomByUserId = new Map<number, number>()
  for (const room of rooms) {
    roomByUserId.set(room.otherUserId, room.roomId)
  }

  return (
    <AppShell
      eyebrow="Connections"
      title="Friends"
      subtitle="Connected roommates you have accepted requests with. Blocked or inactive peers are hidden automatically."
      actions={
        <>
          <Link to="/requests" className="btn btn--secondary btn--sm">Manage requests</Link>
          <Link to="/discover" className="btn btn--primary btn--sm">Discover roommates</Link>
        </>
      }
    >
      {loading ? (
        <div className="app-grid-3">
          <SkeletonCard />
          <SkeletonCard />
        </div>
      ) : error ? (
        <StatusBanner kind="danger" title="Could not load friends">
          <p>{error}</p>
        </StatusBanner>
      ) : friends.length === 0 ? (
        <EmptyState
          title="No connected friends yet"
          description="Send a roommate request on Discovery or accept an incoming request to unlock direct messaging."
          action={
            <div className="btn-row">
              <Link to="/requests" className="btn btn--secondary btn--sm">View requests</Link>
              <Link to="/discover" className="btn btn--primary btn--sm">Browse matches</Link>
            </div>
          }
        />
      ) : (
        <section className="app-grid-3" aria-label="Connected friends">
          {friends.map((friend) => {
            const roomId = roomByUserId.get(friend.id)
            const avatar = safeAvatarUrl(friend.picture)
            return (
              <article key={friend.id} className="match-card">
                <div className="match-card-head">
                  <div className="match-card-person">
                    <Avatar src={avatar} name={friend.name} size="md" />
                    <div style={{ minWidth: 0 }}>
                      <h2 className="match-card-name">{friend.name}</h2>
                      {friend.email && <p className="app-caption">{friend.email}</p>}
                    </div>
                  </div>
                  <span className="badge badge--ok">Connected</span>
                </div>

                <div className="btn-row" style={{ marginTop: 'auto' }}>
                  <Link to={`/people/${friend.id}`} className="btn btn--secondary btn--sm">
                    View profile
                  </Link>
                  <Link
                    to={roomId ? `/messages/${roomId}` : '/messages'}
                    className="btn btn--primary btn--sm"
                  >
                    Open chat
                  </Link>
                </div>
              </article>
            )
          })}
        </section>
      )}
    </AppShell>
  )
}
