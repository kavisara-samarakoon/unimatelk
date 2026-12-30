import { motionChange, motionEnabled } from '../motion/interfaceMotion'
import { useCoastalScroll } from '../motion/useCoastalScroll'
import { usePortraitCascade } from '../motion/fluidComponents'
import { useEffect, useId, useLayoutEffect, useRef, useState, type CSSProperties, type RefObject } from 'react'
import { Link, useNavigate } from 'react-router'
import { AppShell } from '../components/AppShell'
import { LivingNumbers } from '../components/LivingNumbers'
import { FlowIcon } from '../components/FlowIcon'
import { Avatar } from '../components/ui'
import { api, ApiError, type ChatRoomCard, type MatchCard, type MyProfile } from '../lib/api'
import { matchScoreLabel } from '../lib/matchComparison'
import { safeAvatarUrl } from '../lib/media'
import { useSession } from '../lib/session'
import { useTheme } from '../lib/theme'
import { useProfileDraftStore } from '../lib/profileDraft'
import { livingEase } from '../motion/livingInterface'
import { sunriseStart } from '../lib/sunriseBloom'
import '../styles/flow-dashboard.css'

const RECOMMENDATION_LIMIT = 5
const desktopLayer = 'M-5 385C156 325 310 332 498 350c252 27 450-34 668-71 207-35 377-39 512 3'
const mobileLayer = 'M-4 348C430 260 782 387 1059 301c244-76 414-58 618-25'

function middleMask(edge: string) {
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1672 388" preserveAspectRatio="none"><path d="${edge}V390H-5Z"/></svg>`
  return `url("data:image/svg+xml,${encodeURIComponent(svg)}")`
}

const middleMasks = {
  '--flow-middle-desktop': middleMask(desktopLayer),
  '--flow-middle-mobile': middleMask(mobileLayer),
} as CSSProperties

const waveEdgeStops = <>
  <stop stopColor="var(--wave-edge)" stopOpacity=".26"/>
  <stop offset=".53" stopColor="var(--wave-glint)"/>
  <stop offset=".76" stopColor="var(--wave-edge)" stopOpacity=".58"/>
  <stop offset="1" stopColor="var(--wave-edge)" stopOpacity=".16"/>
</>

function profileCompletion(profile: MyProfile) {
  const fields = [profile.name, profile.campus, profile.faculty, profile.degree, profile.yearOfStudy,
    profile.gender, profile.moveInMonth, profile.bio, profile.profilePhotoPath]
  return Math.round(100 * fields.filter(value => value && String(value).trim()).length / fields.length)
}

type Summary = {
  profile?: MyProfile
  matches?: MatchCard[]
  roommateSearchPaused?: boolean
  incoming?: number
  outgoing?: number
  rooms?: ChatRoomCard[]
  failed: boolean
}

const formatRequests = (incoming: number, outgoing = 0) =>
  incoming || outgoing ? `${incoming} incoming · ${outgoing} sent` : 'No pending requests'
const formatConversations = (count: number) =>
  count === 0 ? 'No conversations yet' : `${count} ${count === 1 ? 'conversation' : 'conversations'}`

function LibraryArt({ photo }: { photo: RefObject<HTMLImageElement | null> }) {
  const theme = useTheme()
  const extension = useRef<HTMLCanvasElement>(null)
  const base = import.meta.env.BASE_URL + 'coastal-library/library-' + theme
  const wide = theme === 'light' ? 1671 : 1672
  const srcSet = (extension: string) => [768, 1280, wide].map(width => `${base}-${width}.${extension} ${width}w`).join(', ')

  useLayoutEffect(() => {
    const image = photo.current
    const canvas = extension.current
    if (theme !== 'light' || !image || !canvas) return
    const pixels = canvas.getContext('2d')
    if (!pixels) return

    const draw = () => {
      const { clientWidth: width, clientHeight: height } = canvas
      if (!width || !height || !image.complete || !image.naturalWidth || !image.currentSrc.includes('/library-light-')) return
      // Continue with the bottom crop of the decoded library photo at a uniform scale.
      // The original picture stays in place, with just its lower edge blending into this crop.
      const density = Math.min(1, 1440 / width, 900 / height)
      canvas.width = Math.max(1, Math.round(width * density))
      canvas.height = Math.max(1, Math.round(height * density))
      const lowerPhotoHeight = image.naturalHeight * .52
      const scale = Math.max(width / image.naturalWidth, height / lowerPhotoHeight,
        image.clientHeight / image.naturalHeight)
      const imageWidth = scale * image.naturalWidth
      const imageHeight = scale * image.naturalHeight
      const horizontal = Number.parseFloat(getComputedStyle(image).objectPosition) / 100
      pixels.setTransform(canvas.width / width, 0, 0, canvas.height / height, 0, 0)
      pixels.drawImage(image, (width - imageWidth) * horizontal, height - imageHeight, imageWidth, imageHeight)
      canvas.dataset.ready = ''
    }

    const observer = new ResizeObserver(draw)
    observer.observe(canvas)
    image.addEventListener('load', draw)
    draw()
    return () => {
      observer.disconnect()
      image.removeEventListener('load', draw)
      canvas.removeAttribute('data-ready')
    }
  }, [photo, theme])

  return <>
    {theme === 'light' && <canvas className="flow-library-extension" ref={extension} aria-hidden="true"/>}
    <div className="flow-library" aria-hidden="true">
      <picture>
        <source type="image/avif" srcSet={srcSet('avif')} sizes="100vw"/>
        <source type="image/webp" srcSet={srcSet('webp')} sizes="100vw"/>
        <img ref={photo} alt="" width={wide} height={941}
          fetchPriority="high" decoding="async"/>
      </picture>
    </div>
  </>
}

function GlassWave() {
  const id = useId()
  const desktop = 'M-3 374C143 277 272 276 408 310S666 372 817 343C942 318 956 200 1040 112 1122 33 1280 22 1406 34c109 6 199 40 272 109'
  const mobile = 'M-3 244C186 70 405 105 632 133S898 93 1095 49c191-43 373-24 582 74'
  return <div className="flow-wave" aria-hidden="true">
    <svg viewBox="0 0 1672 388" preserveAspectRatio="none" focusable="false">
      <defs>
        <linearGradient id={id + '-fill'} gradientUnits="userSpaceOnUse" x2="0" y2="388">
          <stop stopColor="var(--wave-crest)"/>
          <stop offset=".52" stopColor="var(--wave-mid)"/>
          <stop offset=".98" stopColor="var(--wave-base)"/>
        </linearGradient>
        <linearGradient id={id + '-layer'} gradientUnits="userSpaceOnUse" x1="0" y1="250" x2="0" y2="388">
          <stop stopColor="var(--wave-layer)"/><stop offset=".98" stopColor="var(--wave-layer)" stopOpacity="0"/>
        </linearGradient>
        <linearGradient id={id + '-edge'}>{waveEdgeStops}</linearGradient>
        <linearGradient id={id + '-glow'}>
          <stop stopColor="var(--wave-peach)" stopOpacity="0"/>
          <stop offset=".51" stopColor="var(--wave-peach)" stopOpacity=".25"/>
          <stop offset=".64" stopColor="var(--wave-peach)" stopOpacity=".11"/>
          <stop offset="1" stopColor="var(--wave-peach)" stopOpacity="0"/>
        </linearGradient>
        <radialGradient id={id + '-reflection'} cx=".68" cy=".55" r=".52" gradientTransform="translate(0 .15) scale(1 .66)">
          <stop stopColor="var(--wave-peach)" stopOpacity=".22"/>
          <stop offset=".46" stopColor="var(--wave-peach)" stopOpacity=".08"/>
          <stop offset="1" stopColor="var(--wave-peach)" stopOpacity="0"/>
        </radialGradient>
        <clipPath id={id + '-desktop-crest'}><path d={desktopLayer + 'V-1H-5Z'}/></clipPath>
        <clipPath id={id + '-mobile-crest'}><path d={mobileLayer + 'V-1H-5Z'}/></clipPath>
      </defs>
      {([[desktop, desktopLayer, 'flow-wave-desktop'], [mobile, mobileLayer, 'flow-wave-mobile']] as const).map(([rim, layer, className]) => (
        <g key={className} className={className}>
          <g className="flow-wave-crest-fill" style={{
            '--flow-crest-clip': `url(#${id}-${className === 'flow-wave-desktop' ? 'desktop' : 'mobile'}-crest)`,
          } as CSSProperties}>
            <path d={rim + 'V390H-5Z'} fill={`url(#${id}-fill)`}/>
            <path d={rim + 'V390H-5Z'} fill={`url(#${id}-reflection)`}/>
          </g>
          <path className="flow-wave-layer-fill" d={layer + 'V390H-5Z'} fill={`url(#${id}-layer)`}/>
          <path className="flow-wave-layer-edge" d={layer} fill="none" stroke={`url(#${id}-edge)`}
            strokeWidth="1.15" vectorEffect="non-scaling-stroke"/>
          <path d={rim} fill="none" stroke={`url(#${id}-glow)`} strokeWidth="7" vectorEffect="non-scaling-stroke"/>
          <path d={rim} fill="none" stroke={`url(#${id}-edge)`} strokeWidth="1.15" vectorEffect="non-scaling-stroke"/>
        </g>
      ))}
    </svg>
  </div>
}

function GlassUndercurrent() {
  const id = useId()
  const edge = 'M0 124C249 143 431 159 602 142c180-17 325-83 490-107 164-25 315 8 580 54'
  return <svg className="flow-undercurrent" aria-hidden="true" focusable="false" viewBox="0 0 1672 160" preserveAspectRatio="none">
    <defs>
      <linearGradient id={id}>
        <stop offset=".31" stopColor="var(--wave-peach)" stopOpacity="0"/>
        <stop offset=".64" stopColor="var(--wave-peach)" stopOpacity=".38"/>
        <stop offset=".78" stopColor="var(--wave-peach)" stopOpacity=".12"/>
        <stop offset="1" stopColor="var(--wave-peach)" stopOpacity="0"/>
      </linearGradient>
      <linearGradient id={id + '-glass'} x2="0" y2="1">
        <stop stopColor="var(--wave-crest)"/>
        <stop offset=".52" stopColor="var(--wave-mid)"/>
        <stop offset="1" stopColor="var(--wave-crest)"/>
      </linearGradient>
      <linearGradient id={id + '-edge'}>{waveEdgeStops}</linearGradient>
    </defs>
    <path d={edge + 'v75H0Z'} fill={`url(#${id})`} opacity=".44"/>
    <path d={edge} fill="none" stroke={`url(#${id})`} strokeWidth="5" opacity=".26" vectorEffect="non-scaling-stroke"/>
    <path d={edge} fill="none" stroke={`url(#${id})`} strokeWidth="1.1" vectorEffect="non-scaling-stroke"/>
    <g className="flow-undercurrent-glass">
      <path d={edge + 'v75H0Z'} fill={`url(#${id}-glass)`} opacity=".44"/>
      <path d={edge} fill="none" stroke={`url(#${id})`} strokeWidth="5" opacity=".26" vectorEffect="non-scaling-stroke"/>
      <path d={edge} fill="none" stroke={`url(#${id}-edge)`} strokeWidth="1.15" vectorEffect="non-scaling-stroke"/>
    </g>
  </svg>
}

// The draft store is scoped to the authenticated session. Keep only the last confirmed number.
const confirmedCompletion = new WeakMap<object, number>()

function ProfileReadiness({ profile, pending }: { profile?: MyProfile; pending: boolean }) {
  const owner = useProfileDraftStore()
  const progress = profile ? profileCompletion(profile) : undefined
  const arc = useRef<SVGCircleElement>(null)
  const label = useRef<HTMLSpanElement>(null)
  const visual = useRef<number>(undefined)

  useLayoutEffect(() => {
    const ring = arc.current
    const number = label.current
    if (progress === undefined || !ring || !number) {
      visual.current = undefined
      return
    }
    const start = visual.current ?? confirmedCompletion.get(owner) ?? progress
    confirmedCompletion.set(owner, progress)
    const paint = (value: number) => {
      visual.current = value
      number.textContent = `${Math.round(value)}%`
    }
    if (start === progress || !motionEnabled() || !ring.animate || document.hidden) {
      paint(progress)
      return
    }

    paint(start)
    const animation = ring.animate([
      { strokeDashoffset: String(100 - start) }, { strokeDashoffset: String(100 - progress) },
    ], { duration: 800, easing: livingEase, fill: 'backwards' })
    let frame = 0
    const listeners = new AbortController()
    const stop = () => {
      listeners.abort()
      cancelAnimationFrame(frame)
      animation.cancel()
    }
    const settle = () => {
      if (listeners.signal.aborted) return
      paint(progress)
      stop()
    }
    const sample = () => {
      const fraction = animation.effect?.getComputedTiming().progress ?? 0
      paint(start + (progress - start) * fraction)
      frame = requestAnimationFrame(sample)
    }
    frame = requestAnimationFrame(sample)
    const options = { signal: listeners.signal }
    document.addEventListener(motionChange, settle, options)
    document.addEventListener('visibilitychange', settle, options)
    document.addEventListener(sunriseStart, settle, options)
    void animation.finished.then(settle, settle)
    return stop
  }, [owner, progress])
  const complete = progress === 100
  return <section className="flow-readiness" aria-label="Profile readiness">
    <div className="flow-ring" role={progress === undefined ? undefined : 'progressbar'}
      aria-label={progress === undefined ? undefined : 'Profile completion'} aria-valuenow={progress}>
      <svg viewBox="0 0 112 112" aria-hidden="true" focusable="false">
        <circle cx="56" cy="56" r="48" className="flow-ring-track"/>
        {progress !== undefined && <circle cx="56" cy="56" r="48" pathLength="100"
          className="flow-ring-value" ref={arc} style={{ '--ring-left': 100 - progress } as CSSProperties}/>}
      </svg>
      <span ref={label} aria-hidden="true">{progress === undefined ? '—' : `${progress}%`}</span>
    </div>
    <div>
      <h2>{complete ? 'Profile complete' : 'Complete your profile'}</h2>
      <p>{pending ? 'Checking your profile…' : progress === undefined ? 'Profile completion is unavailable.'
        : complete ? 'Keep your details up to date.' : 'Add a few more details to get better roommate matches.'}</p>
    </div>
    {!pending && <Link className="flow-round-action" to="/profile" aria-label="Edit profile"><FlowIcon name="arrow"/></Link>}
  </section>
}

export function DashboardPage() {
  const session = useSession()
  const user = session.status === 'authenticated' ? session.user : null
  return <Dashboard key={user?.userId} firstName={user?.name.trim().split(/\s+/)[0]} />
}

function Dashboard({ firstName }: { firstName?: string }) {
  const profileStore = useProfileDraftStore()
  const libraryPhoto = useRef<HTMLImageElement>(null)
  const navigate = useNavigate()
  const [summary, setSummary] = useState<Summary | null>(null)
  const [attempt, setAttempt] = useState(0)
  const [settledAttempt, setSettledAttempt] = useState<number>()
  const [fittingCount, setFittingCount] = useState(1)
  const peers = useRef<HTMLUListElement>(null)
  const activity = useRef<HTMLDivElement>(null)
  useCoastalScroll(activity, Boolean(summary))
  usePortraitCascade(peers)
  const matches = summary?.matches

  useEffect(() => {
    const controller = new AbortController()
    const signal = controller.signal
    void Promise.allSettled([
      profileStore.loadProfile(), api.matchFeed({ page: 0, size: RECOMMENDATION_LIMIT }, signal),
      api.incomingRequests(signal), api.outgoingRequests(signal), api.chatRooms(signal),
    ] as const).then(results => {
      if (signal.aborted) return
      if (results.some(result => result.status === 'rejected' && result.reason instanceof ApiError && result.reason.status === 401)) {
        navigate('/signin', { replace: true })
        return
      }
      const [profile, matches, incoming, outgoing, rooms] = results
      setSummary({
        profile: profile.status === 'fulfilled' ? profile.value : undefined,
        matches: matches.status === 'fulfilled' ? matches.value.items.slice(0, RECOMMENDATION_LIMIT) : undefined,
        roommateSearchPaused: matches.status === 'fulfilled' && matches.value.roommateSearchPaused,
        incoming: incoming.status === 'fulfilled' ? incoming.value.length : undefined,
        outgoing: outgoing.status === 'fulfilled' ? outgoing.value.length : undefined,
        rooms: rooms.status === 'fulfilled' ? rooms.value : undefined,
        failed: results.some(result => result.status === 'rejected'),
      })
      setSettledAttempt(attempt)
    })
    return () => controller.abort()
  }, [attempt, navigate, profileStore])

  useEffect(() => {
    if (settledAttempt !== attempt) return
    const controller = new AbortController()
    const { signal } = controller
    let refreshing = false
    async function refreshActivity() {
      if (document.hidden || refreshing) return
      refreshing = true
      const [incoming, outgoing, rooms] = await Promise.allSettled([
        api.incomingRequests(signal), api.outgoingRequests(signal), api.chatRooms(signal),
      ] as const)
      refreshing = false
      if (signal.aborted) return
      setSummary(current => current && ({
        ...current,
        incoming: incoming.status === 'fulfilled' ? incoming.value.length : current.incoming,
        outgoing: outgoing.status === 'fulfilled' ? outgoing.value.length : current.outgoing,
        rooms: rooms.status === 'fulfilled' ? rooms.value : current.rooms,
      }))
    }
    window.addEventListener('focus', refreshActivity, { signal })
    document.addEventListener('visibilitychange', refreshActivity, { signal })
    return () => controller.abort()
  }, [settledAttempt, attempt])

  useLayoutEffect(() => {
    const list = peers.current
    const first = list?.firstElementChild
    const returnedCount = matches?.length ?? 0
    if (!list || !first || !returnedCount) return
    let previous: number | undefined

    const measure = () => {
      const style = getComputedStyle(list)
      const available = list.getBoundingClientRect().width - parseFloat(style.paddingLeft) - parseFloat(style.paddingRight)
        - parseFloat(style.borderLeftWidth) - parseFloat(style.borderRightWidth)
      const card = first.getBoundingClientRect().width
      if (available <= 0 || card <= 0) return
      const gap = parseFloat(style.columnGap)
      const limit = Number(style.getPropertyValue('--flow-peer-limit')) || RECOMMENDATION_LIMIT
      // Allow for subpixel layout quantization when a card ends exactly at the row edge.
      const fit = Math.floor((available + gap + .02) / (card + gap))
      const count = Math.min(returnedCount, limit, Math.max(1, fit))
      if (count === previous) return
      previous = count
      const active = document.activeElement
      if (active && [...list.children].slice(count).some(item => item.contains(active))) {
        list.children[count - 1]?.querySelector('a')?.focus({ preventScroll: true })
      }
      setFittingCount(count)
    }

    measure()
    const observer = new ResizeObserver(measure)
    observer.observe(list)
    observer.observe(first)
    return () => observer.disconnect()
  }, [matches])

  const requestText = summary?.incoming !== undefined && summary.outgoing !== undefined
    ? <LivingNumbers count={summary.incoming} secondary={summary.outgoing} format={formatRequests} />
    : summary ? 'Request counts unavailable' : 'Checking requests…'
  const roomCount = summary?.rooms?.length
  const roomText = roomCount === undefined ? (summary ? 'Conversation count unavailable' : 'Checking conversations…')
    : <LivingNumbers count={roomCount} format={formatConversations} />
  const gender = summary?.profile?.gender?.trim().toUpperCase()
  const hasMatchingGender = gender === 'MALE' || gender === 'FEMALE'

  return (
    <AppShell dashboard title={firstName ? `Welcome back, ${firstName}` : 'Dashboard'}>
      <LibraryArt photo={libraryPhoto} />
      <div className="flow-dashboard">
        <div className="flow-hero">
          <div className="flow-welcome-area">
            <div className="flow-welcome">
              <p>Welcome back{firstName ? ',' : ''}</p>
              <h1 aria-label={firstName ? `Welcome back, ${firstName}` : 'Dashboard'}>{firstName || 'Student'}<span aria-hidden="true">.</span></h1>
              <div className="flow-intro">Find compatible roommates, build new connections, and make campus life more enjoyable.</div>
              <Link to="/discover" className="flow-discover"><FlowIcon name="discover"/>Discover roommates<FlowIcon name="arrow"/></Link>
            </div>
          </div>
          <ProfileReadiness profile={summary?.profile} pending={!summary}/>
        </div>
        <div className="flow-lower" style={middleMasks}>
          <GlassWave />
          <GlassUndercurrent />
          <div className="flow-lower-inner">
            <section aria-labelledby="flow-suggestions-title" className="flow-recommendations">
              <div className="flow-section-title">
                <span className="flow-icon-tile"><FlowIcon name="people"/></span>
                <div><h2 id="flow-suggestions-title">Roommate suggestions</h2></div>
                {!!summary?.matches?.length && <Link to="/discover" className="flow-view-all">View all <FlowIcon name="arrow"/></Link>}
              </div>
              {matches?.length ? <ul className="flow-peers" ref={peers}>
                {matches.slice(0, fittingCount).map(peer => (
                  <li key={peer.userId} data-portrait-card={peer.userId}><Link className="flow-peer" to={`/people/${peer.userId}`} data-portrait-link={peer.userId}>
                    <span className="flow-peer-portrait" data-portrait-source={peer.userId} aria-hidden="true">
                      <Avatar src={safeAvatarUrl(peer.profilePhotoPath)} name={peer.name} size="md"/>
                    </span>
                    <div className="flow-peer-identity">
                      <h3>{peer.name}</h3>
                      <p className="flow-match" data-score={peer.matchPercent !== null} aria-hidden="true">
                        {peer.matchPercent !== null ? matchScoreLabel(peer)
                          : peer.comparablePreferenceCount === 0 ? 'Insufficient data' : 'Limited data'}
                      </p>
                      <span className="app-sr-only">
                        {[
                          peer.campus,
                          peer.yearOfStudy ? `Year ${peer.yearOfStudy}` : null,
                          matchScoreLabel(peer),
                          `${peer.comparablePreferenceCount} of ${peer.totalPreferenceCount} living preferences compared`,
                        ].filter(Boolean).join('. ')}
                      </span>
                    </div>
                  </Link></li>
                ))}
              </ul> : <div className="flow-suggestion-state">
                {!summary ? <p role="status">Loading roommate suggestions…</p>
                  : !summary.matches ? <p>Suggestions are unavailable right now.</p>
                  : summary.roommateSearchPaused ? <p>Roommate search is paused. <Link to="/preferences#roommate-availability">Manage availability</Link></p>
                  : summary.profile && !hasMatchingGender ? <p>Roommate suggestions require a supported declared gender. <Link to="/profile">Review your profile</Link></p>
                  : <p>No roommate suggestions yet.</p>}
              </div>}
            </section>
            <section className="flow-activity" aria-labelledby="flow-activity-title">
              <div className="flow-section-title">
                <span className="flow-icon-tile"><FlowIcon name="activity"/></span>
                <div><h2 id="flow-activity-title">Your activity</h2><p>Keep up with your connections and chats.</p></div>
              </div>
              <div className="flow-activity-list" ref={activity} data-coastal-scroll-group>
                <Link to="/requests" data-coastal-scroll><span className="flow-muted-tile"><FlowIcon name="people"/></span><span><strong>Connection requests</strong><small>{requestText}</small></span><FlowIcon name="chevron"/></Link>
                <Link to="/messages" data-coastal-scroll><span className="flow-muted-tile"><FlowIcon name="chat"/></span><span><strong>Recent conversations</strong><small>{roomText}</small></span><FlowIcon name="chevron"/></Link>
              </div>
            </section>
            {summary?.failed && <div className="flow-load-error" role="status">Some dashboard details could not load. <button type="button" onClick={() => setAttempt(n => n + 1)}>Retry</button></div>}
          </div>
        </div>
      </div>
    </AppShell>
  )
}
