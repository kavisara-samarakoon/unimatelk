import { useEffect, useRef, useState, type FocusEvent, type ReactNode } from 'react'
import { Link, useParams } from 'react-router'
import { AppShell } from '../components/AppShell'
import { FlowIcon } from '../components/FlowIcon'
import { BlockUserDialog, ReportUserDialog } from '../components/SafetyModals'
import { Avatar, Button, StatusBanner } from '../components/ui'
import { api, ApiError, type ExplainMatchResponse, type PublicProfile } from '../lib/api'
import { safeAvatarUrl } from '../lib/media'
import { useSession } from '../lib/session'
import { useTheme } from '../lib/theme'
import '../styles/immersive-identity.css'

type ProfileState =
  | { kind: 'loading' }
  | { kind: 'unavailable' }
  | { kind: 'error' }
  | { kind: 'ready'; profile: PublicProfile }

type Relationship = 'none' | 'incoming' | 'outgoing' | 'connected'
type PeerState =
  | { kind: 'loading' | 'error' }
  | { kind: 'ready'; relation: Relationship; roomId?: number }

function clearMobileNavigation(event: FocusEvent<HTMLElement>) {
  const target = event.target
  if (target === event.currentTarget || target.closest('dialog') || !matchMedia('(max-width: 60rem)').matches) return
  const dock = event.currentTarget.closest('.flow-shell')?.querySelector('.flow-nav')
  if (dock && target.getBoundingClientRect().bottom > dock.getBoundingClientRect().top) {
    target.scrollIntoView({ block: 'center', inline: 'nearest' })
  }
}

function EditorialArtwork() {
  const theme = useTheme()
  const srcSet = (format: 'avif' | 'webp') =>
    [768, 1280, 1672].map(width =>
      `${import.meta.env.BASE_URL}personal-editorial/editorial-${theme}-${width}.${format} ${width}w`,
    ).join(', ')

  return (
    <picture key={theme} className="identity-artwork" aria-hidden="true">
      <source type="image/avif" srcSet={srcSet('avif')} sizes="100vw" />
      <source type="image/webp" srcSet={srcSet('webp')} sizes="100vw" />
      <img alt="" width={1672} height={941} fetchPriority="high" />
    </picture>
  )
}

function ProfileLayout({ children }: { children: ReactNode }) {
  return (
    <AppShell title="Student Profile" hidePageHeading>
      <div className="immersive-profile" onFocusCapture={clearMobileNavigation}>
        <EditorialArtwork />
        <div className="identity-top">
          <span className="app-eyebrow">Student profile</span>
          <Link to="/discover" className="identity-return"><FlowIcon name="arrow" />Back to Discovery</Link>
        </div>
        {children}
      </div>
    </AppShell>
  )
}

function ProfilePortrait({ src, name }: { src: string | null; name: string }) {
  const [failed, setFailed] = useState(false)
  return (
    <div className="identity-portrait" aria-hidden="true" onErrorCapture={() => setFailed(true)}>
      <Avatar src={failed ? null : src} name={name} size="lg" />
    </div>
  )
}

function ProfileCover({ src }: { src: string }) {
  const [failed, setFailed] = useState(false)
  return (
    <div className="identity-cover" aria-hidden="true">
      {!failed && <img src={src} alt="" decoding="async" onError={() => setFailed(true)} />}
    </div>
  )
}

function AcademicIcon() {
  return (
    <svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.6"
      strokeLinecap="round" strokeLinejoin="round">
      <path d="M3 5.5c3.5-1.5 6.5-1 9 1.5 2.5-2.5 5.5-3 9-1.5V19c-3.5-1.5-6.5-1-9 1-2.5-2-5.5-2.5-9-1zM12 7v13" />
    </svg>
  )
}

function PrivacyIcon() {
  return (
    <svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.6"
      strokeLinecap="round" strokeLinejoin="round">
      <rect x="5.5" y="10" width="13" height="10" rx="2" />
      <path d="M8.5 10V7a3.5 3.5 0 1 1 7 0v3M12 14v2" />
    </svg>
  )
}

function Fact({ label, children }: { label: string; children: ReactNode }) {
  return <div className="identity-fact"><dt>{label}</dt><dd>{children}</dd></div>
}

function contactUrl(value?: string | null) {
  if (!value) return null
  try {
    const url = new URL(value)
    return (url.protocol === 'https:' || url.protocol === 'http:') && !url.username && !url.password
      ? url.href
      : null
  } catch {
    return null
  }
}

function ContactInformation({ profile }: { profile: PublicProfile }) {
  const facebook = contactUrl(profile.facebookUrl)
  const instagram = contactUrl(profile.instagramUrl)
  return (
    <section className="identity-section identity-contact" aria-labelledby="identity-contact">
      <h2 className="identity-section-title" id="identity-contact"><PrivacyIcon />Contact information</h2>
      {profile.contactVisible ? (
        <dl>
          <Fact label="Phone">{profile.phone?.trim() || 'Not shared'}</Fact>
          {facebook && <Fact label="Facebook"><a href={facebook} target="_blank" rel="noopener noreferrer">{profile.facebookUrl}</a></Fact>}
          {instagram && <Fact label="Instagram"><a href={instagram} target="_blank" rel="noopener noreferrer">{profile.instagramUrl}</a></Fact>}
        </dl>
      ) : (
        <p className="identity-muted">Contact details are hidden until you have an accepted connection and the student enables sharing.</p>
      )}
    </section>
  )
}

function BlockConfirmation() {
  const heading = useRef<HTMLHeadingElement>(null)
  useEffect(() => { heading.current?.focus() }, [])

  return (
    <div className="identity-state">
      <h1 ref={heading} tabIndex={-1}>Student blocked</h1>
      <p role="status">This profile is no longer available to you.</p>
      <Link to="/safety" className="btn btn--secondary">Manage blocked users</Link>
    </div>
  )
}

function StudentProfile({ id, viewerId, onBlocked }: { id: number; viewerId: number; onBlocked: () => void }) {
  const self = id === viewerId
  const [state, setState] = useState<ProfileState>({ kind: 'loading' })
  const [profileAttempt, setProfileAttempt] = useState(0)
  const [peer, setPeer] = useState<PeerState>({ kind: 'loading' })
  const [peerAttempt, setPeerAttempt] = useState(0)
  const [explain, setExplain] = useState<ExplainMatchResponse | null>(null)
  const [actionError, setActionError] = useState<string | null>(null)
  const [reportSuccess, setReportSuccess] = useState(false)
  const [dialog, setDialog] = useState<'block' | 'report' | null>(null)
  const dialogTrigger = useRef<HTMLButtonElement>(null)
  const sending = useRef(false)
  const [sendingRequest, setSendingRequest] = useState(false)
  const profile = state.kind === 'ready' ? state.profile : null

  useEffect(() => {
    if (dialog === null && dialogTrigger.current) {
      dialogTrigger.current.focus()
      dialogTrigger.current = null
    }
  }, [dialog])

  useEffect(() => {
    const controller = new AbortController()
    void api.publicProfile(id, controller.signal).then(
      value => {
        if (!controller.signal.aborted) {
          setState(value?.userId === id ? { kind: 'ready', profile: value } : { kind: 'unavailable' })
        }
      },
      (error: unknown) => {
        if (controller.signal.aborted || (error instanceof DOMException && error.name === 'AbortError')) return
        const unavailable = error instanceof ApiError && [400, 401, 403, 404].includes(error.status)
        setState({ kind: unavailable ? 'unavailable' : 'error' })
      },
    )
    return () => controller.abort()
  }, [id, profileAttempt])

  const loaded = profile !== null
  useEffect(() => {
    if (self || !loaded) return
    const controller = new AbortController()
    const { signal } = controller
    void api.explainMatch(id, signal).then(value => {
      if (!signal.aborted) setExplain(value)
    }, () => {})
    return () => controller.abort()
  }, [self, loaded, id])

  useEffect(() => {
    if (self || !loaded) return
    const controller = new AbortController()
    const { signal } = controller
    const rooms = api.chatRooms(signal).catch(() => [])
    void Promise.all([api.friends(signal), api.outgoingRequests(signal), api.incomingRequests(signal)]).then(
      async ([friends, outgoing, incoming]) => {
        if (signal.aborted) return
        if (friends.some(friend => friend.id === id)) {
          const roomId = (await rooms).find(room => room.otherUserId === id)?.roomId
          if (!signal.aborted) setPeer({ kind: 'ready', relation: 'connected', roomId })
        } else if (outgoing.some(request => request.toUserId === id && request.status === 'PENDING')) {
          setPeer({ kind: 'ready', relation: 'outgoing' })
        } else if (incoming.some(request => request.fromUserId === id && request.status === 'PENDING')) {
          setPeer({ kind: 'ready', relation: 'incoming' })
        } else {
          setPeer({ kind: 'ready', relation: 'none' })
        }
      },
      () => { if (!signal.aborted) setPeer({ kind: 'error' }) },
    )
    return () => controller.abort()
  }, [self, loaded, id, peerAttempt])

  async function sendRequest() {
    if (sending.current) return
    sending.current = true
    setSendingRequest(true)
    setActionError(null)
    try {
      const result = await api.sendMatchRequest(id, 'SOCIAL')
      if (result?.status === 'PENDING') {
        setPeer({ kind: 'ready', relation: result.fromUserId === id ? 'incoming' : 'outgoing' })
      } else {
        // An accepted or ambiguous write needs a fresh relationship and room lookup.
        setPeer({ kind: 'loading' })
        setPeerAttempt(attempt => attempt + 1)
        if (!result) setActionError('The friend request could not be confirmed.')
      }
    } catch (error) {
      setActionError(error instanceof Error ? error.message : 'Could not send friend request.')
      setPeer({ kind: 'loading' })
      setPeerAttempt(attempt => attempt + 1)
    } finally {
      sending.current = false
      setSendingRequest(false)
    }
  }

  if (!profile) {
    return (
      <div className="identity-state" aria-busy={state.kind === 'loading'}>
        {state.kind === 'loading' ? (
          <div className="identity-hero">
            <div className="identity-portrait identity-portrait--placeholder" aria-hidden="true" />
            <div className="identity-hero-text">
              <h1>Student profile</h1>
              <p role="status">Loading student profile…</p>
            </div>
          </div>
        ) : (
          <>
            <h1>Profile unavailable</h1>
            <p role="alert">{state.kind === 'error' ? 'The profile could not be loaded.' : 'This profile is unavailable.'}</p>
            {state.kind === 'error' && (
              <Button onClick={() => {
                setState({ kind: 'loading' })
                setProfileAttempt(attempt => attempt + 1)
              }}>Retry</Button>
            )}
          </>
        )}
      </div>
    )
  }

  const portrait = safeAvatarUrl(profile.profilePhotoPath)
  const cover = safeAvatarUrl(profile.coverPhotoPath)
  const campus = profile.campus?.trim()
  const degree = profile.degree?.trim()
  const year = profile.yearOfStudy ? `Year ${profile.yearOfStudy}` : null
  const bio = profile.bio?.trim()
  const sparse = !bio && !campus && !degree && !cover
  const name = profile.name.trim()
  const emphasisStart = name.search(/\S+$/)
  const emphasizedName = emphasisStart > 0

  return (
    <>
      <div className="identity-intro" data-covered={!!cover} data-sparse={sparse}>
        {cover && <ProfileCover key={cover} src={cover} />}
        <div className="identity-hero">
          <ProfilePortrait key={portrait} src={portrait} name={profile.name} />
          <div className="identity-hero-text">
            <h1>{emphasizedName ? <>
              {name.slice(0, emphasisStart)}<span className="identity-name-accent">{name.slice(emphasisStart)}</span>
            </> : name}</h1>
            {year && <p className="identity-year"><AcademicIcon />{year}</p>}
            <div className="identity-actions">
              {self ? <Link to="/profile" className="btn identity-primary">Edit my profile</Link> : (
                <>
                  {peer.kind === 'loading' && <span role="status" className="identity-muted">Checking connection…</span>}
                  {peer.kind === 'error' && <Button kind="secondary" onClick={() => {
                    setPeer({ kind: 'loading' })
                    setPeerAttempt(attempt => attempt + 1)
                  }}>Retry connection status</Button>}
                  {peer.kind === 'ready' && (
                    peer.relation === 'connected' ? (
                      <Link to={peer.roomId ? `/messages/${peer.roomId}` : '/messages'} className="btn identity-primary">Open chat</Link>
                    ) : peer.relation === 'incoming' ? (
                      <Link to="/requests" className="btn identity-primary">Respond to request</Link>
                    ) : peer.relation === 'outgoing' ? (
                      <span role="status" className="identity-match">Request pending</span>
                    ) : (
                      <Button className="identity-primary" loading={sendingRequest} onClick={() => void sendRequest()}>
                        {sendingRequest ? 'Sending…' : 'Send friend request'}
                      </Button>
                    )
                  )}
                  <Button kind="secondary" onClick={event => {
                    dialogTrigger.current = event.currentTarget
                    setDialog('report')
                  }}>Report</Button>
                  <Button kind="danger" onClick={event => {
                    dialogTrigger.current = event.currentTarget
                    setDialog('block')
                  }}>Block</Button>
                </>
              )}
            </div>
          </div>
          {bio && (
            <section className="identity-about" aria-labelledby="identity-about">
              <h2 id="identity-about">About</h2>
              <p className="identity-bio">{bio}</p>
            </section>
          )}
        </div>
      </div>

      {actionError && <StatusBanner kind="danger"><p>{actionError}</p></StatusBanner>}
      {reportSuccess && <StatusBanner kind="success"><p>Report submitted for {profile.name}. Moderators will review it shortly.</p></StatusBanner>}

      <div className="identity-facts">
        {(campus || degree) && (
          <section aria-labelledby="identity-academics">
            <h2 className="identity-section-title" id="identity-academics"><AcademicIcon />Academic details</h2>
            <dl>
              {campus && <Fact label="Campus / University">{campus}</Fact>}
              {degree && <Fact label="Degree / Programme">{degree}</Fact>}
            </dl>
          </section>
        )}
        <section aria-labelledby="identity-roommate">
          <h2 className="identity-section-title" id="identity-roommate"><FlowIcon name="people" />Roommate details</h2>
          <dl>
            <Fact label="Target move-in">{profile.moveInMonth?.trim() || 'Flexible'}</Fact>
            <Fact label="Gender">{profile.gender?.trim() || 'Not specified'}</Fact>
          </dl>
        </section>
        <ContactInformation profile={profile} />
      </div>

      {!self && explain && (
        <section className="identity-section" aria-labelledby="identity-compatibility">
          <h2 id="identity-compatibility">Compatibility breakdown</h2>
          <p className="identity-match">{explain.matchPercent}% compatible</p>
          {explain.whyMatched.length ? (
            <ul>{explain.whyMatched.map((reason, index) => <li key={index}>{reason}</li>)}</ul>
          ) : <p className="identity-muted">Configure lifestyle preferences on both profiles for detailed signals.</p>}
        </section>
      )}

      {!self && (
        <>
          <BlockUserDialog open={dialog === 'block'} userId={id} userName={profile.name}
            onClose={() => setDialog(null)} onBlocked={onBlocked} />
          <ReportUserDialog open={dialog === 'report'} userId={id} userName={profile.name}
            onClose={() => setDialog(null)} onReported={() => setReportSuccess(true)} />
        </>
      )}
    </>
  )
}

function ViewerProfile({ id, viewerId }: { id: number; viewerId: number }) {
  const [blockedIds, setBlockedIds] = useState<ReadonlySet<number>>(() => new Set())

  return (
    <ProfileLayout>
      {!Number.isSafeInteger(id) || id < 1 ? (
        <div className="identity-state"><h1>Profile unavailable</h1><p>Invalid student identifier.</p></div>
      ) : blockedIds.has(id) ? (
        <BlockConfirmation key={id} />
      ) : (
        <StudentProfile key={id} id={id} viewerId={viewerId}
          onBlocked={() => setBlockedIds(previous => new Set(previous).add(id))} />
      )}
    </ProfileLayout>
  )
}

export function PublicProfilePage() {
  const { userId } = useParams()
  const session = useSession()
  if (session.status !== 'authenticated') return null
  const id = userId && /^[1-9]\d*$/.test(userId) ? Number(userId) : NaN
  return <ViewerProfile key={session.user.userId} id={id} viewerId={session.user.userId} />
}
