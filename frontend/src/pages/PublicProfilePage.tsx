import { useCoastalScroll } from '../motion/useCoastalScroll'
import { useEffect, useRef, useState, type FocusEvent, type ReactNode } from 'react'
import { Link, useParams } from 'react-router'
import { AppShell } from '../components/AppShell'
import { FlowIcon } from '../components/FlowIcon'
import { BlockUserDialog, ReportUserDialog } from '../components/SafetyModals'
import { Avatar, Button, StatusBanner } from '../components/ui'
import { api, ApiError, type ExplainMatchResponse, type PublicProfile } from '../lib/api'
import { contactEmailLink, normalizeWhatsapp, normalizeXProfile, phoneLink, socialProfileLink } from '../lib/contactLinks'
import { matchCoverageLabel, matchScoreLabel } from '../lib/matchComparison'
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

function revealProfileFocus(event: FocusEvent<HTMLElement>) {
  const target = event.target
  if (target === event.currentTarget || target.closest('dialog')) return
  const shell = event.currentTarget.closest('.flow-shell')
  const header = shell?.querySelector('.flow-header')
  const dock = matchMedia('(max-width: 60rem)').matches ? shell?.querySelector('.flow-nav') : null
  requestAnimationFrame(() => {
    if (document.activeElement !== target) return
    const bounds = target.getBoundingClientRect()
    const top = header?.getBoundingClientRect().bottom ?? 0
    const bottom = dock?.getBoundingClientRect().top ?? window.innerHeight
    if (bounds.bottom + 6 > bottom || bounds.top - 6 < top) {
      target.scrollIntoView({ block: 'center', inline: 'nearest', behavior: 'instant' })
    }
  })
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
      <div className="immersive-profile" onFocusCapture={revealProfileFocus}>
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

function ProfilePortrait({ id, src, name }: { id: number; src: string | null; name: string }) {
  return (
    <div className="identity-portrait" data-portrait-profile={id} aria-hidden="true">
      <Avatar src={src} name={name} size="lg" />
    </div>
  )
}

function ProfileCover({ src }: { src: string | null }) {
  const [failed, setFailed] = useState(false)
  const visible = src && !failed
  return (
    <div className="identity-cover" data-has-photo={Boolean(visible)} aria-hidden="true">
      {visible && <img src={src} alt="" decoding="async" onError={() => setFailed(true)} />}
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

const detailIcons = {
  campus: <path d="m2 9 10-5 10 5-10 5L2 9Zm4 2v5c3 3 9 3 12 0v-5m4-2v7" />,
  degree: <path d="M6 4h12v16l-6-4-6 4V4Z" />,
  social: <><circle cx="5" cy="12" r="2.5" /><circle cx="18" cy="5" r="2.5" /><circle cx="18" cy="19" r="2.5" /><path d="m7.2 10.8 8.6-4.6m-8.6 7 8.6 4.6" /></>,
  phone: <path d="m7 3-3 1c-3 3 2 10 4.5 12.5S18 24 21 21l1-3-5-3-2 2a14 14 0 0 1-8-8l2-2-2-4Z" />,
  whatsapp: <><path d="M20.6 17a9.5 9.5 0 1 0-16.8 0l-1.3 4.6 4.7-1.2a9.5 9.5 0 0 0 13.4-3.4Z" /><path d="M8.4 7.5c-.9.1-1.3 1-1.2 1.9.4 3.2 3.3 6 6.5 6.7.9.2 1.9-.3 2.1-1.2l.1-.7-2.7-1.3-1 1a7 7 0 0 1-2.8-2.8l.9-1.1-1.2-2.5Z" /></>,
  mail: <><rect x="3" y="5" width="18" height="14" rx="2" /><path d="m4 7 8 6 8-6" /></>,
  Instagram: <><rect x="3" y="3" width="18" height="18" rx="5" /><circle cx="12" cy="12" r="4" /><path d="M17.5 6.5h.01" /></>,
  Facebook: <path d="M14 21v-8h3l.5-3H14V8c0-1 .3-2 2-2h2V3.4a18 18 0 0 0-2.6-.2C12.6 3.2 11 5 11 8v2H8v3h3v8" />,
  X: <><path d="M4 4h4l12 16h-4L4 4Z" /><path d="m20 4-7 8m-2 2-7 6" /></>,
} satisfies Record<string, ReactNode>

function DetailIcon({ name }: { name: keyof typeof detailIcons }) {
  return <svg aria-hidden="true" focusable="false" viewBox="0 0 24 24" fill="none" stroke="currentColor"
    strokeWidth="1.75" strokeLinecap="round" strokeLinejoin="round">{detailIcons[name]}</svg>
}

function Fact({ label, children }: { label: string; children: ReactNode }) {
  return <div className="identity-fact"><dt>{label}</dt><dd>{children}</dd></div>
}

function SocialMedia({ profile }: { profile: PublicProfile }) {
  const instagram = profile.contactVisible === true ? socialProfileLink('instagram', profile.instagramUrl) : null
  const facebook = profile.contactVisible === true ? socialProfileLink('facebook', profile.facebookUrl) : null
  const x = profile.contactVisible === true && profile.xUrl ? normalizeXProfile(profile.xUrl) : null
  const links = [['Instagram', instagram], ['Facebook', facebook], ['X', x]] as const
  return (
    <section aria-labelledby="identity-social">
      <h2 className="identity-section-title" id="identity-social"><DetailIcon name="social" />Social media</h2>
      {links.some(([, href]) => href) ? (
        <ul className="identity-social-links">
          {links.map(([platform, href]) => href && (
            <li key={platform}><a href={href} target="_blank" rel="noopener noreferrer" aria-label={platform}>
              <DetailIcon name={platform} />
            </a></li>
          ))}
        </ul>
      ) : <p className="identity-muted">No social links shared</p>}
    </section>
  )
}

function ContactInformation({ profile }: { profile: PublicProfile }) {
  const visible = profile.contactVisible === true
  const phone = visible ? profile.phone?.trim() : null
  const phoneHref = phone ? phoneLink(phone) : null
  const whatsapp = visible && profile.whatsappNumber ? normalizeWhatsapp(profile.whatsappNumber) : null
  const emailHref = visible && profile.contactEmail ? contactEmailLink(profile.contactEmail) : null
  return (
    <section className="identity-contact" aria-labelledby="identity-contact">
      <h2 className="identity-section-title" id="identity-contact"><DetailIcon name="phone" />Contact information</h2>
      {phone || whatsapp || emailHref ? (
        <div className="identity-contact-row">
          {phone && <span className="identity-contact-phone identity-fact">
            <DetailIcon name="phone" />{phoneHref ? <a href={phoneHref}>{phone}</a> : <span>{phone}</span>}
          </span>}
          {whatsapp && <a className="identity-contact-action" href={`https://wa.me/${whatsapp.slice(1)}`}
            aria-label="Contact via WhatsApp" target="_blank" rel="noopener noreferrer"><DetailIcon name="whatsapp" /></a>}
          {emailHref && <a className="identity-contact-action" href={emailHref}
            aria-label="Send contact email"><DetailIcon name="mail" /></a>}
        </div>
      ) : <p className="identity-muted">{visible ? 'Not shared'
        : 'Contact details are hidden until you have an accepted connection and the student enables sharing.'}</p>}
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
  const [reportResult, setReportResult] = useState<number | null>(null)
  const [dialog, setDialog] = useState<'block' | 'report' | null>(null)
  const dialogTrigger = useRef<HTMLButtonElement>(null)
  const sending = useRef(false)
  const [sendingRequest, setSendingRequest] = useState(false)
  const profile = state.kind === 'ready' ? state.profile : null
  const facts = useRef<HTMLDivElement>(null)
  const compatibility = useRef<HTMLElement>(null)
  useCoastalScroll(facts, Boolean(profile))
  useCoastalScroll(compatibility, Boolean(profile && !self && explain))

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
          <><h1>Student profile</h1><p role="status">Loading student profile…</p></>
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
  const name = profile.name.trim()
  const emphasisStart = name.search(/\S+$/)
  const emphasizedName = emphasisStart > 0
  const gender = profile.gender?.trim()
  const genderLabel = gender === 'MALE' ? 'Male' : gender === 'FEMALE' ? 'Female' : gender

  return (
    <>
      <div className="identity-intro">
        <ProfileCover key={cover} src={cover} />
        <div className="identity-hero">
          <ProfilePortrait id={profile.userId} src={portrait} name={profile.name} />
          <div className="identity-hero-text identity-reader">
            <h1>{emphasizedName ? <>
              {name.slice(0, emphasisStart)}<span className="identity-name-accent">{name.slice(emphasisStart)}</span>
            </> : name}</h1>
            {(campus || year || degree) && (
              <div className="identity-academics">
                {(campus || year) && <div className="identity-academic-row">
                  {campus && <p><DetailIcon name="campus" />{campus}</p>}
                  {year && <p><AcademicIcon />{year}</p>}
                </div>}
                {degree && <p><DetailIcon name="degree" />{degree}</p>}
              </div>
            )}
            {bio && (
              <section className="identity-about" aria-labelledby="identity-about">
                <h2 id="identity-about">About me</h2>
                <p className="identity-bio">{bio}</p>
              </section>
            )}
          </div>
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
      </div>

      {actionError && <StatusBanner kind="danger"><p>{actionError}</p></StatusBanner>}
      {reportResult !== null && <StatusBanner kind="success" confirmed={Number.isSafeInteger(reportResult) && reportResult > 0}>
        <p>Report submitted for {profile.name}. Moderators will review it shortly.</p>
      </StatusBanner>}

      <div className="identity-facts" ref={facts}>
        <section data-coastal-scroll aria-labelledby="identity-roommate">
          <h2 className="identity-section-title" id="identity-roommate"><FlowIcon name="people" />Roommate details</h2>
          <dl>
            <Fact label="Target move-in">{profile.moveInMonth?.trim() || 'Flexible'}</Fact>
            <Fact label="Gender">{genderLabel || 'Not specified'}</Fact>
          </dl>
        </section>
        <SocialMedia profile={profile} />
        <ContactInformation profile={profile} />
      </div>

      {!self && explain && (
        <section className="identity-compatibility" ref={compatibility} data-coastal-scroll aria-labelledby="identity-compatibility">
          <h2 id="identity-compatibility">Compatibility breakdown</h2>
          <p className="identity-match">{matchScoreLabel(explain, 'compatible')}</p>
          <p className="identity-muted">{matchCoverageLabel(explain)}</p>
          {explain.whyMatched.length ? (
            <ul>{explain.whyMatched.map((reason, index) => <li key={index}>{reason}</li>)}</ul>
          ) : null}
        </section>
      )}

      {!self && (
        <>
          <BlockUserDialog open={dialog === 'block'} userId={id} userName={profile.name}
            onClose={() => setDialog(null)} onBlocked={onBlocked} />
          <ReportUserDialog open={dialog === 'report'} userId={id} userName={profile.name}
            onClose={() => setDialog(null)} onReported={setReportResult} />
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
