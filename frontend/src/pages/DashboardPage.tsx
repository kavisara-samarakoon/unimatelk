import { useEffect, useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { AppShell } from '../components/AppShell'
import { Avatar, EmptyState, SkeletonCard, StatusBanner } from '../components/ui'
import {
  api,
  ApiError,
  countConfiguredPreferences,
  isProfileOnboardingComplete,
  type ChatRoomCard,
  type MatchCard,
  type MatchRequestDto,
  type MyProfile,
  type PreferencesDto,
} from '../lib/api'
import { useSession } from '../lib/session'

function computeProfilePercent(profile: MyProfile | null): number {
  if (!profile) return 0
  const checks = [
    profile.name,
    profile.campus,
    profile.faculty,
    profile.degree,
    profile.yearOfStudy ? String(profile.yearOfStudy) : '',
    profile.gender,
    profile.genderPreference,
    profile.moveInMonth,
    profile.bio,
    profile.profilePhotoPath,
  ]
  const filled = checks.filter((item) => Boolean(item && String(item).trim())).length
  return Math.round((filled / checks.length) * 100)
}

type DashboardData = {
  profile: MyProfile
  prefs: PreferencesDto
  matches: MatchCard[]
  matchTotal: number
  incoming: MatchRequestDto[]
  outgoing: MatchRequestDto[]
  rooms: ChatRoomCard[]
}

export function DashboardPage() {
  const session = useSession()
  const navigate = useNavigate()
  const [data, setData] = useState<DashboardData | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<string | null>(null)

  const user = session.status === 'authenticated' ? session.user : null

  useEffect(() => {
    const controller = new AbortController()
    async function load() {
      try {
        const [profile, prefs, feed, incoming, outgoing, rooms] = await Promise.all([
          api.myProfile(controller.signal),
          api.myPreferences(controller.signal),
          api.matchFeed({ page: 0, size: 3 }, controller.signal),
          api.incomingRequests(controller.signal),
          api.outgoingRequests(controller.signal),
          api.chatRooms(controller.signal),
        ])
        if (controller.signal.aborted) return
        setData({
          profile,
          prefs,
          matches: feed.items,
          matchTotal: feed.total,
          incoming,
          outgoing,
          rooms,
        })
      } catch (err) {
        if (err instanceof DOMException && err.name === 'AbortError') return
        if (err instanceof ApiError && err.status === 401) {
          navigate('/signin', { replace: true })
          return
        }
        setError(err instanceof Error ? err.message : 'Unable to load dashboard summary.')
      } finally {
        if (!controller.signal.aborted) setLoading(false)
      }
    }
    void load()
    return () => controller.abort()
  }, [navigate])

  const profilePct = computeProfilePercent(data?.profile ?? null)
  const prefsCount = countConfiguredPreferences(data?.prefs)
  const onboardingReady = isProfileOnboardingComplete(data?.profile)

  return (
    <AppShell
      eyebrow="Student Workspace"
      title={user ? `Welcome back, ${user.name}` : 'Dashboard'}
      subtitle="Track profile readiness, lifestyle preferences, and your top roommate matches."
      actions={
        <>
          <Link to="/discover" className="btn btn--primary btn--sm">Discover matches</Link>
          <Link to="/profile" className="btn btn--secondary btn--sm">Edit profile</Link>
        </>
      }
    >
      {loading ? (
        <div className="app-stack">
          <SkeletonCard />
          <SkeletonCard />
        </div>
      ) : error || !data ? (
        <StatusBanner kind="danger" title="Could not load dashboard">
          <p>{error ?? 'Unexpected empty response.'}</p>
        </StatusBanner>
      ) : (
        <div className="app-stack">
          {!onboardingReady && (
            <StatusBanner kind="warning" title="Complete your profile for accurate matching">
              <p>
                Add your campus, degree, and gender so UniMateLK can show compatible roommates in your area.
              </p>
              <div className="btn-row" style={{ marginTop: '0.35rem' }}>
                <Link to="/onboarding" className="btn btn--primary btn--sm">Complete setup</Link>
                <Link to="/profile" className="btn btn--secondary btn--sm">Open full profile</Link>
              </div>
            </StatusBanner>
          )}

          <section aria-label="Workspace summary" className="app-grid-stats">
            <div className="stat-card">
              <span className="stat-label">Profile completion</span>
              <span className="stat-value">{profilePct}%</span>
              <div className="progress-track" aria-hidden="true">
                <div className="progress-fill" style={{ width: `${profilePct}%` }} />
              </div>
            </div>

            <div className="stat-card">
              <span className="stat-label">Lifestyle habits</span>
              <span className="stat-value">{prefsCount}/7</span>
              <span className="stat-meta">Preferences configured</span>
            </div>

            <div className="stat-card">
              <span className="stat-label">Pending requests</span>
              <span className="stat-value">{data.incoming.length + data.outgoing.length}</span>
              <span className="stat-meta">
                {data.incoming.length} incoming, {data.outgoing.length} outgoing
              </span>
            </div>

            <div className="stat-card">
              <span className="stat-label">Active chats</span>
              <span className="stat-value">{data.rooms.length}</span>
              <span className="stat-meta">{data.matchTotal} potential matches</span>
            </div>
          </section>

          <div className="app-split">
            <section className="app-card app-stack-sm" aria-labelledby="dash-matches-heading">
              <div className="app-page-head" style={{ marginBottom: '0.25rem' }}>
                <div>
                  <h2 id="dash-matches-heading" className="app-h2">Top roommate matches</h2>
                  <p className="app-muted">
                    {data.matchTotal > 0
                      ? `Showing top ${data.matches.length} of ${data.matchTotal} compatible students.`
                      : 'No compatible matches found with your current filters yet.'}
                  </p>
                </div>
                <Link to="/discover" className="btn btn--ghost btn--sm">View all</Link>
              </div>

              {data.matches.length === 0 ? (
                <EmptyState
                  title="No match previews yet"
                  description={
                    onboardingReady
                      ? 'Update your lifestyle preferences or broaden filters on Discover.'
                      : 'Finish your campus and gender details first to unlock your feed.'
                  }
                  action={
                    <Link to={onboardingReady ? '/discover' : '/onboarding'} className="btn btn--primary btn--sm">
                      {onboardingReady ? 'Browse Discovery' : 'Complete setup'}
                    </Link>
                  }
                />
              ) : (
                <div className="app-stack-sm">
                  {data.matches.map((candidate) => (
                    <article key={candidate.userId} className="app-card app-card--muted app-stack-sm" style={{ padding: '0.85rem' }}>
                      <div className="match-card-head">
                        <div className="match-card-person">
                          <Avatar src={candidate.profilePhotoPath} name={candidate.name} size="md" />
                          <div>
                            <h3 className="match-card-name">{candidate.name}</h3>
                            <p className="app-muted">
                              {[
                                candidate.campus,
                                candidate.degree,
                                candidate.yearOfStudy ? `Year ${candidate.yearOfStudy}` : null,
                              ]
                                .filter(Boolean)
                                .join(' · ') || 'Campus details pending'}
                            </p>
                          </div>
                        </div>
                        <span className="badge badge--accent">{candidate.matchPercent}% match</span>
                      </div>
                      {candidate.whyMatched.length > 0 && (
                        <ul className="match-reasons">
                          {candidate.whyMatched.slice(0, 3).map((reason) => (
                            <li key={reason}>{reason}</li>
                          ))}
                        </ul>
                      )}
                      <div className="btn-row">
                        <Link to={`/people/${candidate.userId}`} className="btn btn--secondary btn--sm">
                          View profile
                        </Link>
                      </div>
                    </article>
                  ))}
                </div>
              )}
            </section>

            <aside className="app-stack" aria-label="Shortcuts and conversations">
              <section className="app-card app-stack-sm" aria-labelledby="dash-actions-heading">
                <h2 id="dash-actions-heading" className="app-h2">Quick actions</h2>
                <div className="app-stack-sm">
                  <Link to="/profile" className="btn btn--secondary btn--full" style={{ justifyContent: 'space-between' }}>
                    <span>Edit profile &amp; photos</span>
                    <span className="badge">{profilePct}%</span>
                  </Link>
                  <Link to="/preferences" className="btn btn--secondary btn--full" style={{ justifyContent: 'space-between' }}>
                    <span>Tune roommate preferences</span>
                    <span className="badge">{prefsCount}/7</span>
                  </Link>
                  <Link to="/requests" className="btn btn--secondary btn--full" style={{ justifyContent: 'space-between' }}>
                    <span>Review roommate requests</span>
                    <span className="badge">{data.incoming.length} incoming</span>
                  </Link>
                  <Link to="/friends" className="btn btn--secondary btn--full" style={{ justifyContent: 'space-between' }}>
                    <span>Friends directory</span>
                    <span className="badge">View</span>
                  </Link>
                  <Link to="/messages" className="btn btn--secondary btn--full" style={{ justifyContent: 'space-between' }}>
                    <span>Open roommate chat</span>
                    <span className="badge">{data.rooms.length} rooms</span>
                  </Link>
                  <Link to="/safety" className="btn btn--secondary btn--full" style={{ justifyContent: 'space-between' }}>
                    <span>Safety &amp; blocked users</span>
                    <span className="badge">Manage</span>
                  </Link>
                  {user?.approvedAdmin && (
                    <Link to="/admin" className="btn btn--secondary btn--full" style={{ justifyContent: 'space-between' }}>
                      <span>Moderation &amp; Admin</span>
                      <span className="badge badge--warm">Admin</span>
                    </Link>
                  )}
                </div>
              </section>

              <section className="app-card app-stack-sm" aria-labelledby="dash-inbox-heading">
                <h2 id="dash-inbox-heading" className="app-h2">Recent conversations</h2>
                {data.rooms.length === 0 ? (
                  <p className="app-muted">Accepted roommate requests create private chat rooms automatically.</p>
                ) : (
                  <ul className="app-stack-sm" style={{ listStyle: 'none', margin: 0, padding: 0 }}>
                    {data.rooms.slice(0, 4).map((room) => (
                      <li key={room.roomId}>
                        <Link to={`/messages/${room.roomId}`} className="match-card-person" style={{ textDecoration: 'none' }}>
                          <Avatar src={room.otherPicture} name={room.otherName} size="sm" />
                          <div style={{ minWidth: 0 }}>
                            <div className="field-label">{room.otherName}</div>
                            <div className="app-caption">{room.lastMessage ?? 'No messages yet'}</div>
                          </div>
                        </Link>
                      </li>
                    ))}
                  </ul>
                )}
              </section>
            </aside>
          </div>
        </div>
      )}
    </AppShell>
  )
}
