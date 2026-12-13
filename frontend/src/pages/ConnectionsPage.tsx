import { usePortraitCascade } from '../motion/fluidComponents'
import { useEffect, useId, useLayoutEffect, useRef, useState, type CSSProperties, type MouseEvent, type ReactNode, type RefObject } from 'react'
import { Link, useLocation, useNavigate, useSearchParams } from 'react-router'
import { AppShell } from '../components/AppShell'
import { CoastalCheck } from '../components/CoastalSuccess'
import { LivingNumbers } from '../components/LivingNumbers'
import { FlowIcon } from '../components/FlowIcon'
import { api, ApiError, type ChatRoomCard, type ConnectionPurpose, type FriendDto, type MatchRequestDto, type PublicProfile } from '../lib/api'
import { safeAvatarUrl } from '../lib/media'
import { useTheme } from '../lib/theme'
import '../styles/social-circle.css'

const views = {
  friends: { tab: 'Friends', heading: 'Friends', path: '/friends', empty: 'No connections yet.', detail: 'Start building your circle. Discover compatible roommates.' },
  incoming: { tab: 'Incoming', heading: 'Incoming requests', path: '/requests', empty: 'You’re all caught up.', detail: 'No incoming connection requests right now.' },
  sent: { tab: 'Sent', heading: 'Sent requests', path: '/requests?view=sent', empty: 'No pending requests.', detail: 'Your sent requests will appear here while awaiting a response.' },
} as const

const rimPath = 'M0 80C138 26 205 42 320 57S507 26 625 35 810 54 950 25 1102 4 1220 28 1370 41 1440 23'
const rimMask = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1440 100" preserveAspectRatio="none"><path d="${rimPath}V100H0Z"/></svg>`
const surfaceStyle = { '--circle-rim-mask': `url("data:image/svg+xml,${encodeURIComponent(rimMask)}")` } as CSSProperties

type View = keyof typeof views
const formatConnectionCount = (count: number) => String(count)
type Snapshot =
  | { view: 'friends'; friends: FriendDto[]; rooms: ChatRoomCard[] }
  | { view: 'incoming' | 'sent'; requests: MatchRequestDto[] }

const actions = {
  accept: { run: api.acceptMatchRequest, status: 'ACCEPTED', busy: 'Accepting…' },
  decline: { run: api.rejectMatchRequest, status: 'REJECTED', busy: 'Declining…' },
  cancel: { run: api.cancelMatchRequest, status: 'CANCELLED', busy: 'Cancelling…' },
} as const

type Action = keyof typeof actions
type Feedback = {
  view: View
  message: string
  error?: boolean
  peer?: { id: number; name: string; roomId?: number }
}

function Terrace({ photo }: { photo: RefObject<HTMLImageElement | null> }) {
  const theme = useTheme()
  const prefix = `${import.meta.env.BASE_URL}coastal-terrace/sky-terrace-${theme}`
  const sources = (format: string) => [768, 1280, 1448].map(width => `${prefix}-${width}.${format} ${width}w`).join(', ')
  const sizes = '(max-width: 42rem) max(100vw, 29rem), (max-width: 60rem) 92vw, 84vw'
  return <div className="circle-art" aria-hidden="true">
    <picture>
      <source type="image/avif" srcSet={sources('avif')} sizes={sizes} />
      <source type="image/webp" srcSet={sources('webp')} sizes={sizes} />
      <img ref={photo} alt="" width={1448} height={1086} fetchPriority="high" decoding="async" />
    </picture>
  </div>
}

function CirclePortrait({ id, name, src }: { id?: number; name: string; src?: string | null }) {
  const [failed, setFailed] = useState(false)
  const initials = name.trim().split(/\s+/).slice(0, 2).map(part => part.charAt(0).toUpperCase()).join('') || '?'
  return <>
    <span className="circle-portrait" data-portrait-source={id} aria-hidden="true">
      {src && !failed && <img src={src} alt="" loading="lazy" decoding="async" onError={() => setFailed(true)} />}
    </span>
    {(!src || failed) && <span className="circle-initials" aria-hidden="true">{initials}</span>}
  </>
}

function requestLabel(purpose: ConnectionPurpose | null) {
  return purpose === 'ROOMMATE' ? 'Roommate request' : purpose === 'SOCIAL' ? 'Friend request' : 'Older request'
}

function Purpose({ purpose }: { purpose: ConnectionPurpose | null }) {
  return <span className="circle-purpose" data-purpose={purpose ?? 'neutral'}>
    <FlowIcon name={purpose === 'ROOMMATE' ? 'home' : purpose === 'SOCIAL' ? 'people' : 'person'} />
    {requestLabel(purpose)}
  </span>
}

function CircleCard({ id, name, picture, context, details, busy, children }: {
  id: number; name: string; picture?: string | null; context: string; details?: ReactNode
  busy?: boolean; children: ReactNode
}) {
  const element = useRef<HTMLElement>(null)
  const nameId = useId()
  const descriptionId = useId()
  const [profile, setProfile] = useState<PublicProfile | null>()
  useEffect(() => {
    const node = element.current
    if (!node) return
    const controller = new AbortController()
    const observer = new IntersectionObserver(entries => {
      if (!entries.some(entry => entry.isIntersecting) || controller.signal.aborted) return
      observer.disconnect()
      void api.publicProfile(id, controller.signal).then(data => {
        if (!controller.signal.aborted) setProfile(data.userId === id ? data : null)
      }).catch(() => { if (!controller.signal.aborted) setProfile(null) })
    }, { rootMargin: '150px' })
    observer.observe(node)
    return () => { observer.disconnect(); controller.abort() }
  }, [id])
  const src = profile === undefined ? null : safeAvatarUrl(profile?.profilePhotoPath) ?? safeAvatarUrl(picture)
  const degree = profile?.degree
  const year = profile?.yearOfStudy ? `Year ${profile.yearOfStudy}` : null
  const description = [profile?.campus, context].filter(Boolean).join('. ')
  return <article className="circle-card" ref={element} data-portrait-card={id} aria-labelledby={nameId} aria-describedby={descriptionId} aria-busy={busy}>
    <CirclePortrait key={src} id={profile === undefined ? undefined : id} name={name} src={src} />
    <Link to={`/people/${id}`} className="circle-profile-link" data-portrait-link={id} aria-labelledby={nameId} aria-describedby={descriptionId}>
      <span aria-hidden="true"><FlowIcon name="arrow" /></span>
    </Link>
    <div className="circle-card-copy">
      <h3 id={nameId} title={name}>{name}</h3>
      {(degree || year) && <p className="circle-academic">
        {degree && <span className="circle-degree" title={degree}>{degree}</span>}
        {degree && year && <span aria-hidden="true">•</span>}
        {year && <span>{year}</span>}
      </p>}
      <span hidden id={descriptionId}>{description}</span>
      {details}
      <div className="circle-actions">{children}</div>
    </div>
  </article>
}

function RequestCard({ request, view, busy, checking, onAction }: {
  request: MatchRequestDto; view: 'incoming' | 'sent'; busy?: Action; checking: boolean
  onAction: (event: MouseEvent<HTMLButtonElement>, request: MatchRequestDto, action: Action) => void
}) {
  const incoming = view === 'incoming'
  const acceptancePaused = incoming && request.purpose === 'ROOMMATE' && request.roommateAcceptancePaused === true
  const time = Date.parse(request.createdAt)
  const locked = Boolean(busy) || checking
  const sentDate = Number.isFinite(time) ? `Sent ${new Date(time).toLocaleDateString(undefined, {
    month: 'short', day: 'numeric', year: 'numeric',
  })}` : null
  return <CircleCard id={incoming ? request.fromUserId : request.toUserId} name={incoming ? request.fromName : request.toName}
    picture={incoming ? request.fromPicture : null} busy={locked}
    context={[requestLabel(request.purpose), incoming ? null : 'Awaiting response', sentDate].filter(Boolean).join('. ')}
    details={<>
      <Purpose purpose={request.purpose} />
      {!request.purpose && <p className="circle-older">{incoming
        ? 'Decline and ask for a new request.'
        : 'Cancel before sending a new request.'}</p>}
      {acceptancePaused && <p className="circle-older">This roommate request can’t be accepted while roommate search is paused.</p>}
      {!incoming && <p className="circle-awaiting">Awaiting response</p>}
    </>}>
    {incoming ? <>
      {request.purpose && <button type="button" className="circle-button circle-primary" aria-disabled={locked || acceptancePaused}
        onClick={event => onAction(event, request, 'accept')}>{busy === 'accept' ? actions.accept.busy : 'Accept'}</button>}
      <button type="button" className="circle-button" aria-disabled={locked}
        onClick={event => onAction(event, request, 'decline')}>{busy === 'decline' ? actions.decline.busy : 'Decline'}</button>
    </> : <button type="button" className="circle-button" aria-disabled={locked}
      onClick={event => onAction(event, request, 'cancel')}>{busy === 'cancel' ? actions.cancel.busy : 'Cancel request'}</button>}
  </CircleCard>
}

export function ConnectionsPage() {
  const theme = useTheme()
  const photo = useRef<HTMLImageElement>(null)
  const glass = useRef<HTMLCanvasElement>(null)
  const { pathname } = useLocation()
  const [params] = useSearchParams()
  const view = pathname === '/friends' ? 'friends' : params.get('view') === 'sent' ? 'sent' : 'incoming'
  const navigate = useNavigate()
  const title = views[view]
  const [snapshot, setSnapshot] = useState<Snapshot | null>(null)
  const [revision, setRevision] = useState(0)
  const [settled, setSettled] = useState<{ view: View; revision: number; error: boolean } | null>(null)
  const [feedback, setFeedback] = useState<Feedback | null>(null)
  const [busy, setBusy] = useState<Partial<Record<number, Action>>>({})
  const [checking, setChecking] = useState<Partial<Record<number, View>>>({})
  const inFlight = useRef(new Set<number>())
  const reader = useRef<AbortController | null>(null)
  const heading = useRef<HTMLHeadingElement>(null)
  const results = useRef<HTMLElement>(null)
  usePortraitCascade(results)
  const lifetime = useRef<AbortController | null>(null)

  useLayoutEffect(() => {
    const image = photo.current
    const raster = glass.current
    const artwork = image?.closest('.circle-art')
    const pane = raster?.parentElement
    if (theme !== 'light' || !image || !raster || !artwork || !pane) return
    const context = raster.getContext('2d')
    if (!context) return

    const draw = () => {
      const art = artwork.getBoundingClientRect()
      const clip = pane.getBoundingClientRect()
      if (!clip.width || !clip.height || !image.naturalWidth || !image.currentSrc.includes('/sky-terrace-light-')) return
      const bleed = 24
      const fade = Number.parseFloat(getComputedStyle(document.documentElement).fontSize) * 1.75
      const width = clip.width + 2 * bleed
      const height = Math.max(1, Math.min(clip.bottom, art.bottom) - clip.top + 2 * bleed)
      const density = Math.min(devicePixelRatio, 1.5)
      raster.width = Math.ceil(width * density)
      raster.height = Math.ceil(height * density)
      raster.style.height = `${height}px`
      context.scale(raster.width / width, raster.height / height)

      // Repaint the decoded terrace crop. Its position and lower fade match the original artwork.
      const scale = Math.max(art.width / image.naturalWidth, art.height / image.naturalHeight)
      const photoWidth = image.naturalWidth * scale
      const photoHeight = image.naturalHeight * scale
      const [x = 1, y = .52] = getComputedStyle(image).objectPosition.split(' ').map(value => Number.parseFloat(value) / 100)
      const left = art.left - clip.left + bleed
      const top = art.top - clip.top + bleed
      context.save()
      context.beginPath()
      context.rect(left, top, art.width, art.height)
      context.clip()
      context.drawImage(image, left + (art.width - photoWidth) * x, top + (art.height - photoHeight) * y, photoWidth, photoHeight)
      context.restore()

      const artworkEnd = top + art.height
      const fadeOut = context.createLinearGradient(0, artworkEnd - fade, 0, artworkEnd)
      fadeOut.addColorStop(0, 'rgb(0 0 0 / 0%)')
      fadeOut.addColorStop(1, '#000')
      context.globalCompositeOperation = 'destination-out'
      context.fillStyle = fadeOut
      context.fillRect(0, artworkEnd - fade, width, fade)
      context.globalCompositeOperation = 'destination-over'
      context.fillStyle = getComputedStyle(artwork).getPropertyValue('--circle-ground')
      context.fillRect(0, 0, width, height)
      raster.dataset.ready = ''
    }

    const resize = new ResizeObserver(draw)
    resize.observe(artwork)
    resize.observe(pane)
    image.addEventListener('load', draw)
    draw()
    return () => {
      resize.disconnect()
      image.removeEventListener('load', draw)
      raster.removeAttribute('data-ready')
    }
  }, [theme])

  useEffect(() => {
    const controller = new AbortController()
    lifetime.current = controller
    return () => controller.abort()
  }, [])

  useEffect(() => {
    const controller = new AbortController()
    reader.current = controller
    const signal = controller.signal
    async function load(): Promise<Snapshot> {
      if (view === 'friends') {
        const [friends, rooms] = await Promise.all([
          api.friends(signal),
          api.chatRooms(signal).catch(() => [] as ChatRoomCard[]),
        ])
        return { view, friends, rooms }
      }
      const requests = await (view === 'incoming' ? api.incomingRequests(signal) : api.outgoingRequests(signal))
      return { view, requests: requests.filter(request => request.status === 'PENDING') }
    }
    void load().then(data => {
      if (signal.aborted) return
      setSnapshot(data)
      setSettled({ view, revision, error: false })
      setChecking(previous => Object.fromEntries(Object.entries(previous).filter(([, source]) => source !== view)))
    }, (error: unknown) => {
      if (signal.aborted) return
      if (error instanceof ApiError && error.status === 401) {
        navigate(`/signin?next=${encodeURIComponent(views[view].path)}`, { replace: true })
      } else {
        setSettled({ view, revision, error: true })
      }
    })
    return () => controller.abort()
  }, [navigate, revision, view])

  function retry() {
    reader.current?.abort()
    setRevision(value => value + 1)
  }

  async function handleAction(event: MouseEvent<HTMLButtonElement>, request: MatchRequestDto, action: Action) {
    if (inFlight.current.has(request.id) || checking[request.id]) return
    if (action === 'accept' && (!request.purpose || request.roommateAcceptancePaused)) return
    const card = event.currentTarget.closest('article')
    const signal = lifetime.current?.signal
    const command = actions[action]
    inFlight.current.add(request.id)
    setBusy(previous => ({ ...previous, [request.id]: action }))
    setFeedback(null)
    try {
      const confirmed = await command.run(request.id, signal)
      if (signal?.aborted) return
      if (confirmed?.status !== command.status) throw new Error('Unexpected request status')
      if (card?.contains(document.activeElement)) heading.current?.focus({ preventScroll: true })
      setSnapshot(previous => previous && previous.view !== 'friends'
        ? { ...previous, requests: previous.requests.filter(row => row.id !== request.id) } : previous)
      retry()
      if (action === 'accept') {
        const peer = { id: request.fromUserId, name: request.fromName }
        const message = `Accepted ${requestLabel(confirmed.purpose).toLowerCase()} from ${peer.name}.`
        setFeedback({ view, message, peer })
        void api.chatRooms(signal).then(rooms => {
          if (signal?.aborted) return
          const roomId = rooms.find(room => room.otherUserId === peer.id)?.roomId
          setFeedback(previous => previous?.peer === peer ? { ...previous, peer: { ...peer, roomId } } : previous)
        }).catch(() => undefined)
      } else {
        setFeedback({ view, message: action === 'decline'
          ? `Declined ${requestLabel(request.purpose).toLowerCase()} from ${request.fromName}.`
          : `Cancelled your request to ${request.toName}.` })
      }
    } catch (error) {
      if (signal?.aborted) return
      if (error instanceof ApiError && error.status === 401) {
        navigate(`/signin?next=${encodeURIComponent(title.path)}`, { replace: true })
        return
      }
      const refused = error instanceof ApiError && [400, 403, 404, 409].includes(error.status)
      if (card?.contains(document.activeElement)) heading.current?.focus({ preventScroll: true })
      setChecking(previous => ({ ...previous, [request.id]: view }))
      setFeedback({ view, error: true, message: refused
        ? 'The request could not be updated. Check its current status below.'
        : 'We couldn’t confirm the update. Check the refreshed list before trying again.' })
      retry()
    } finally {
      inFlight.current.delete(request.id)
      if (!signal?.aborted) setBusy(previous => {
        const next = { ...previous }
        delete next[request.id]
        return next
      })
    }
  }

  const current = snapshot?.view === view ? snapshot : null
  const waiting = settled?.view !== view || settled.revision !== revision
  const failed = !waiting && settled.error
  const count = current?.view === 'friends' ? current.friends.length : current?.requests.length
  const notice = feedback?.view === view ? feedback : null

  return <AppShell title={title.heading} hidePageHeading>
    <div className="social-circle">
      <Terrace photo={photo} />
      <header className="circle-hero circle-width">
        <div><p>Connections</p><h1>Better<br />together<span>.</span></h1>
          <div>Meaningful connections for your university journey.</div>
        </div>
      </header>
      <div className="circle-surface" style={surfaceStyle}>
        {theme === 'light' && <div className="circle-glass-paint" aria-hidden="true"><canvas ref={glass} /></div>}
        <svg className="circle-rim" viewBox="0 0 1440 100" preserveAspectRatio="none" aria-hidden="true">
          <defs><linearGradient id="circle-edge"><stop stopColor="var(--circle-rim-end)" /><stop offset=".43" stopColor="var(--circle-rim)" /><stop offset="1" stopColor="var(--circle-rim-end)" /></linearGradient></defs>
          <path d={rimPath + 'V100H0Z'} fill="var(--circle-wave)" />
          <path d={rimPath} fill="none" stroke="url(#circle-edge)" vectorEffect="non-scaling-stroke" strokeWidth="1.5" />
        </svg>
        <div className="circle-width">
          <div className="circle-toolbar">
            <nav aria-label="Connections pages" className="circle-tabs" style={{ '--circle-tab': Object.keys(views).indexOf(view) } as CSSProperties}>
              {(Object.entries(views) as [View, typeof views[View]][]).map(([key, item]) =>
                <Link key={key} to={item.path} aria-current={key === view ? 'page' : undefined}>{item.tab}</Link>)}
            </nav>
            <Link className="circle-discover" to="/discover">Discover roommates <FlowIcon name="arrow" /></Link>
          </div>
          <section className="circle-results" ref={results} aria-labelledby="circle-heading">
            <h2 ref={heading} tabIndex={-1} id="circle-heading">{title.heading}
              {count !== undefined && !failed && <span className="circle-count"> · <LivingNumbers key={view} count={count} format={formatConnectionCount} /></span>}
            </h2>
            <div role="status" className={notice?.peer ? 'circle-feedback circle-feedback--confirmed'
              : notice && !notice.error ? 'circle-feedback' : 'app-sr-only'}>
              {notice && !notice.error ? <>
                {notice.peer && <CoastalCheck key={notice.peer.id} />}
                <p>{notice.message}</p>
                {notice.peer && <div className="circle-shortcuts">
                  <Link to={notice.peer.roomId ? `/messages/${notice.peer.roomId}` : '/messages'}>Message {notice.peer.name}</Link>
                  <Link to={`/people/${notice.peer.id}`}>View profile</Link>
                </div>}
              </> : waiting ? current ? 'Refreshing connections…' : 'Loading connections…'
                : Object.values(busy).flatMap(action => action ? [actions[action].busy] : []).join(' ')}
            </div>
            {notice?.error && <p className="circle-feedback" role="alert">{notice.message}</p>}
            {failed && <div className="circle-state">
              <FlowIcon name="activity" />
              <h3>Couldn’t load your connections.</h3>
              <p role="alert">The list couldn’t be updated. Try loading it again.</p>
              <button type="button" className="circle-button circle-primary" onClick={() => { heading.current?.focus(); retry() }}>Retry</button>
            </div>}
            <div aria-busy={waiting}>
              {waiting && !current && <div key="loading" className="circle-grid" data-view={view} aria-hidden="true">
                {Array.from({ length: view === 'friends' ? 3 : 2 }, (_, index) => <div key={index} className="circle-card circle-skeleton">
                  <span className="circle-portrait" />
                </div>)}
              </div>}
              {!failed && current && (count ? <div key="results" className="circle-grid" data-view={view}>
                {current.view === 'friends' ? current.friends.map(friend => {
                  const roomId = current.rooms.find(room => room.otherUserId === friend.id)?.roomId
                  return <CircleCard key={friend.id} id={friend.id} name={friend.name} picture={friend.picture} context="Connection">
                    <Link className="circle-chat circle-button" to={roomId ? `/messages/${roomId}` : '/messages'} aria-label={`Open chat with ${friend.name}`}>
                      <FlowIcon name="chat" />Message
                    </Link>
                  </CircleCard>
                }) : current.requests.map(request => <RequestCard key={request.id} request={request} view={current.view}
                  busy={busy[request.id]} checking={Boolean(checking[request.id])} onAction={handleAction} />)}
              </div> : !waiting && <div className="circle-state">
                <FlowIcon name={view === 'friends' ? 'people' : 'activity'} />
                <h3>{title.empty}</h3><p>{title.detail}</p>
                {view !== 'incoming' && <Link to="/discover" className="circle-button circle-primary">Discover roommates <FlowIcon name="arrow" /></Link>}
              </div>)}
            </div>
          </section>
        </div>
      </div>
    </div>
  </AppShell>
}
