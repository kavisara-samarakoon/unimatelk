import { useEffect, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { AppShell } from '../components/AppShell'
import { Avatar, Button, SkeletonCard, StatusBanner } from '../components/ui'
import {
  api,
  ApiError,
  type ExplainMatchResponse,
  type PublicProfile,
} from '../lib/api'
import { useSession } from '../lib/session'

type LoadedPeerState = {
  id: number
  profile: PublicProfile | null
  explain: ExplainMatchResponse | null
  error: string | null
  relation: string | null
}

export function PublicProfilePage() {
  const { userId: rawUserId } = useParams()
  const navigate = useNavigate()
  const session = useSession()
  const selfUserId = session.status === 'authenticated' ? session.user.userId : null

  const numericId = Number(rawUserId)
  const validId = Number.isInteger(numericId) && numericId > 0

  const [loaded, setLoaded] = useState<LoadedPeerState | null>(null)
  const [relationOverride, setRelationOverride] = useState<Record<number, string>>({})
  const [actionError, setActionError] = useState<string | null>(null)
  const [sendingRequest, setSendingRequest] = useState(false)

  useEffect(() => {
    if (!validId) return

    const controller = new AbortController()
    const isSelf = selfUserId === numericId

    api.publicProfile(numericId, controller.signal).then(
      async (profileData) => {
        if (controller.signal.aborted) return
        let explain: ExplainMatchResponse | null = null
        let relation: string | null = null

        if (!isSelf) {
          const [explainData, outgoing, incoming, friends] = await Promise.all([
            api.explainMatch(numericId, controller.signal).catch(() => null),
            api.outgoingRequests(controller.signal).catch(() => []),
            api.incomingRequests(controller.signal).catch(() => []),
            api.friends(controller.signal).catch(() => []),
          ])
          if (controller.signal.aborted) return
          explain = explainData
          if (friends.some((f) => f.id === numericId)) {
            relation = 'CONNECTED'
          } else if (outgoing.some((req) => req.toUserId === numericId && req.status === 'PENDING')) {
            relation = 'OUTGOING_PENDING'
          } else if (incoming.some((req) => req.fromUserId === numericId && req.status === 'PENDING')) {
            relation = 'INCOMING_PENDING'
          }
        }

        setLoaded({ id: numericId, profile: profileData, explain, error: null, relation })
      },
      (err: unknown) => {
        if (controller.signal.aborted || (err instanceof DOMException && err.name === 'AbortError')) return
        if (err instanceof ApiError && err.status === 401) {
          navigate('/signin', { replace: true })
          return
        }
        setLoaded({
          id: numericId,
          profile: null,
          explain: null,
          error: err instanceof Error ? err.message : 'Student profile unavailable.',
          relation: null,
        })
      },
    )

    return () => controller.abort()
  }, [numericId, validId, selfUserId, navigate])

  const loading = validId && loaded?.id !== numericId
  const profile = loaded?.id === numericId ? loaded.profile : null
  const explain = loaded?.id === numericId ? loaded.explain : null
  const error = !validId
    ? 'Invalid student identifier.'
    : (actionError ?? (loaded?.id === numericId ? loaded.error : null))
  const requestStatus = relationOverride[numericId] ?? (loaded?.id === numericId ? loaded.relation : null)

  async function handleSendRequest() {
    if (!profile || sendingRequest) return
    setSendingRequest(true)
    setActionError(null)
    try {
      const result = await api.sendMatchRequest(profile.userId)
      setRelationOverride((prev) => ({
        ...prev,
        [profile.userId]: result?.status === 'ACCEPTED' ? 'CONNECTED' : 'OUTGOING_PENDING',
      }))
    } catch (err) {
      setActionError(err instanceof Error ? err.message : 'Could not send roommate request.')
    } finally {
      setSendingRequest(false)
    }
  }

  const isSelf = profile !== null && selfUserId === profile.userId

  return (
    <AppShell
      eyebrow="Student Profile"
      title={profile ? profile.name : 'Student Profile'}
      subtitle={profile
        ? [profile.campus, profile.degree, profile.yearOfStudy ? `Year ${profile.yearOfStudy}` : null]
          .filter(Boolean)
          .join(' · ') || 'Campus profile'
        : undefined}
      actions={
        <Link to="/discover" className="btn btn--secondary btn--sm">Back to Discovery</Link>
      }
    >
      {loading ? (
        <SkeletonCard />
      ) : error || !profile ? (
        <StatusBanner kind="danger" title="Profile unavailable">
          <p>{error ?? 'Profile not found.'}</p>
        </StatusBanner>
      ) : (
        <div className="app-stack">
          <section className="app-card app-stack">
            <div className="profile-cover">
              {profile.coverPhotoPath && (
                <img src={profile.coverPhotoPath} alt={`${profile.name} cover banner`} />
              )}
            </div>

            <div className="match-card-head" style={{ flexWrap: 'wrap', alignItems: 'center' }}>
              <div className="match-card-person">
                <Avatar src={profile.profilePhotoPath} name={profile.name} size="lg" />
                <div>
                  <h2 className="app-h2">{profile.name}</h2>
                  <p className="app-muted">
                    {[
                      profile.campus,
                      profile.faculty,
                      profile.degree,
                      profile.yearOfStudy ? `Year ${profile.yearOfStudy}` : null,
                    ]
                      .filter(Boolean)
                      .join(' · ') || 'Details not listed'}
                  </p>
                </div>
              </div>

              <div className="btn-row">
                {explain && <span className="badge badge--accent">{explain.matchPercent}% compatible</span>}
                {isSelf ? (
                  <Link to="/profile" className="btn btn--primary btn--sm">Edit my profile</Link>
                ) : requestStatus === 'CONNECTED' ? (
                  <a href="/chat.html" className="btn btn--primary btn--sm">Open chat</a>
                ) : requestStatus === 'INCOMING_PENDING' ? (
                  <a href="/requests.html" className="btn btn--primary btn--sm">Respond to request</a>
                ) : requestStatus === 'OUTGOING_PENDING' ? (
                  <span className="badge badge--ok">Request pending</span>
                ) : (
                  <Button
                    type="button"
                    size="sm"
                    loading={sendingRequest}
                    onClick={() => void handleSendRequest()}
                  >
                    {sendingRequest ? 'Sending...' : 'Send roommate request'}
                  </Button>
                )}
              </div>
            </div>

            {profile.bio && (
              <div>
                <h3 className="app-h3">About</h3>
                <p className="app-muted" style={{ color: 'var(--app-ink)', whiteSpace: 'pre-line' }}>
                  {profile.bio}
                </p>
              </div>
            )}

            <div className="app-grid-3">
              <div className="stat-card">
                <span className="stat-label">Gender</span>
                <span className="field-label">{profile.gender || 'Not specified'}</span>
              </div>
              <div className="stat-card">
                <span className="stat-label">Preferred roommate gender</span>
                <span className="field-label">{profile.genderPreference || 'ANY'}</span>
              </div>
              <div className="stat-card">
                <span className="stat-label">Target move-in</span>
                <span className="field-label">{profile.moveInMonth || 'Flexible'}</span>
              </div>
            </div>
          </section>

          {explain && (
            <section className="app-card app-stack-sm" aria-labelledby="compat-heading">
              <h2 id="compat-heading" className="app-h2">Compatibility breakdown</h2>
              {explain.whyMatched.length === 0 ? (
                <p className="app-muted">Configure lifestyle preferences on both profiles for detailed signals.</p>
              ) : (
                <ul className="match-reasons">
                  {explain.whyMatched.map((reason) => (
                    <li key={reason}>{reason}</li>
                  ))}
                </ul>
              )}
            </section>
          )}

          <section className="app-card app-stack-sm" aria-labelledby="contact-heading">
            <h2 id="contact-heading" className="app-h2">Contact information</h2>
            {profile.contactVisible ? (
              <div className="app-stack-sm">
                <p className="app-muted">Phone: {profile.phone || 'Not shared'}</p>
                {profile.facebookUrl && (
                  <p className="app-muted">
                    Facebook: <a href={profile.facebookUrl} target="_blank" rel="noopener noreferrer">{profile.facebookUrl}</a>
                  </p>
                )}
                {profile.instagramUrl && (
                  <p className="app-muted">
                    Instagram: <a href={profile.instagramUrl} target="_blank" rel="noopener noreferrer">{profile.instagramUrl}</a>
                  </p>
                )}
              </div>
            ) : (
              <p className="app-muted">
                Contact details are hidden until you share an accepted roommate connection and the student enables sharing.
              </p>
            )}
          </section>
        </div>
      )}
    </AppShell>
  )
}
