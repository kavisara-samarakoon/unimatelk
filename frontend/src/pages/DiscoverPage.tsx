import { closeDecorativeDialog, usePortraitCascade } from '../motion/fluidComponents'
import { CoastalRipple, coastalRipple } from '../components/PremiumMotion'
import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react'
import { Link, useNavigate, useSearchParams } from 'react-router'
import { AppShell } from '../components/AppShell'
import { FlowIcon } from '../components/FlowIcon'
import { matchCoverageLabel, matchScoreLabel } from '../lib/matchComparison'
import { safeAvatarUrl } from '../lib/media'
import { useProfileDraftStore } from '../lib/profileDraft'
import { useTheme } from '../lib/theme'
import { FindFriendsPanel } from './FindFriendsPanel'
import '../styles/social-gallery.css'
import { ModalDialog, StatusBanner } from '../components/ui'
import {
  api,
  ApiError,
  type ExplainMatchResponse,
  type MatchCard,
  type MatchFeedResponse,
  type MyProfile,
} from '../lib/api'

const PAGE_SIZE = 9

type PeerRelation = 'CONNECTED' | 'OUTGOING_PENDING' | 'INCOMING_PENDING'
type RelationshipSource = 'friends' | 'incoming' | 'outgoing'
// Undefined is still loading, null is unavailable, and a set can be confirmed empty.
type RelationshipReads = Partial<Record<RelationshipSource, ReadonlySet<number> | null>>

function candidateRelation({ friends, incoming, outgoing }: RelationshipReads, id: number) {
  if (!friends) return friends === null ? 'UNAVAILABLE' : 'LOADING'
  if (friends.has(id)) return 'CONNECTED'
  if (!incoming) return incoming === null ? 'UNAVAILABLE' : 'LOADING'
  if (incoming.has(id)) return 'INCOMING_PENDING'
  if (!outgoing) return outgoing === null ? 'UNAVAILABLE' : 'LOADING'
  return outgoing.has(id) ? 'OUTGOING_PENDING' : 'NONE'
}

const loadingRelationships: RelationshipReads = {}

type Filters = { campus: string; degree: string; year: string; keyword: string }
const emptyFilters: Filters = { campus: '', degree: '', year: '', keyword: '' }

function GalleryIcon({ name }: { name: 'search' | 'filters' | 'campus' | 'degree' | 'year' }) {
  const paths = {
    search: <><circle cx="10.5" cy="10.5" r="6.5"/><path d="m16 16 4 4"/></>,
    filters: <path d="M3 6h10m4 0h4M3 12h4m4 0h10M3 18h10m4 0h4M13 4v4m-6 2v4m6 2v4"/>,
    campus: <path d="M3 21h18M6 21V4h12v17M9 8h1m4 0h1m-6 4h1m4 0h1m-6 4h1m4 0h1"/>,
    degree: <path d="m2 9 10-5 10 5-10 5-10-5Zm4 2v5c3 3 9 3 12 0v-5m4-2v6"/>,
    year: <path d="m3 7 9-4 9 4-9 4-9-4Zm0 5 9 4 9-4M3 17l9 4 9-4"/>,
  }
  return <svg aria-hidden="true" focusable="false" width="24" height="24" viewBox="0 0 24 24" fill="none"
    stroke="currentColor" strokeWidth="1.55" strokeLinecap="round" strokeLinejoin="round">{paths[name]}</svg>
}

function Courtyard() {
  const theme = useTheme()
  const file = import.meta.env.BASE_URL + 'coastal-courtyard/courtyard-' + theme
  const sources = (format: string) => [768, 1280, 1672].map(w => `${file}-${w}.${format} ${w}w`).join(', ')
  return <div className="gallery-art" aria-hidden="true">
    <picture>
      <source type="image/avif" srcSet={sources('avif')} sizes="100vw" />
      <source type="image/webp" srcSet={sources('webp')} sizes="100vw" />
      <img alt="" width={1672} height={941} fetchPriority="high" decoding="async" />
    </picture>
  </div>
}

function FilterFields({ draft, campus, onChange, keyword = false }: {
  draft: Filters; campus: string | null; onChange: (draft: Filters) => void; keyword?: boolean
}) {
  return <>
    {keyword && <label className="gallery-field">
      <GalleryIcon name="search" /><span><strong>Keyword</strong><input placeholder="Name, bio or degree" value={draft.keyword}
        onChange={e => onChange({ ...draft, keyword: e.target.value })} /></span>
    </label>}
    <label className="gallery-field">
      <GalleryIcon name="campus" /><span><strong>Campus</strong><input placeholder={draft.keyword.trim() ? 'Any campus' : campus ?? 'Any campus'} value={draft.campus}
        onChange={e => onChange({ ...draft, campus: e.target.value })} /></span>
    </label>
    <label className="gallery-field">
      <GalleryIcon name="degree" /><span><strong>Degree</strong><input placeholder="Any degree" value={draft.degree}
        onChange={e => onChange({ ...draft, degree: e.target.value })} /></span>
    </label>
    <label className="gallery-field">
      <GalleryIcon name="year" /><span><strong>Study year</strong><select value={draft.year}
        onChange={e => onChange({ ...draft, year: e.target.value })}>
        <option value="">Any year</option>
        {[1, 2, 3, 4, 5, 6].map(year => <option key={year} value={year}>Year {year}</option>)}
      </select></span>
    </label>
  </>
}

function FilterBar({ applied, campus, onApply, onReset }: {
  applied: Filters; campus: string | null; onApply: (draft: Filters) => void; onReset: () => void
}) {
  const [draft, setDraft] = useState(applied)
  const [sheet, setSheet] = useState<Filters | null>(null)
  const dialog = useRef<HTMLDialogElement>(null)
  const trigger = useRef<HTMLButtonElement>(null)
  const activeCount = Object.values(applied).filter(Boolean).length

  useEffect(() => {
    if (sheet && dialog.current && !dialog.current.open) {
      dialog.current.returnValue = ''
      dialog.current.showModal()
    }
  }, [sheet])

  function closeSheet(applied = false) {
    closeDecorativeDialog(dialog.current, applied ? 'apply' : '')
    setSheet(null)
  }

  function reset() {
    setDraft(emptyFilters)
    closeSheet(true)
    onReset()
  }

  function submit(event: FormEvent, values: Filters) {
    event.preventDefault()
    closeSheet(true)
    onApply(values)
  }

  // A URL update remounts the drafts with the applied values. Keep focus on a persistent result anchor.
  return <>
    <form className="gallery-search gallery-search--desktop" aria-label="Filter roommate matches" onSubmit={e => submit(e, draft)}>
      <FilterFields draft={draft} campus={campus} onChange={setDraft} keyword />
      <button type="submit" className="gallery-primary" {...coastalRipple}><GalleryIcon name="search" />Search roommates<CoastalRipple /></button>
    </form>
    <form className="gallery-search gallery-search--mobile" aria-label="Search roommate matches"
      onSubmit={e => submit(e, { ...applied, keyword: draft.keyword })}>
      <label className="gallery-mobile-keyword">
        <GalleryIcon name="search" /><span className="app-sr-only">Search keyword</span>
        <input placeholder="Search roommates" value={draft.keyword} onChange={e => setDraft({ ...draft, keyword: e.target.value })} />
      </label>
      <button type="submit" className="gallery-icon-button" aria-label="Search roommates" {...coastalRipple}><FlowIcon name="arrow" /><CoastalRipple /></button>
      <button type="button" ref={trigger} className="gallery-icon-button" aria-label={activeCount ? `Filters (${activeCount})` : 'Filters'}
        aria-haspopup="dialog" aria-expanded={sheet !== null} aria-controls="gallery-filter-sheet"
        onClick={() => setSheet({ ...applied, keyword: draft.keyword })}><GalleryIcon name="filters" /></button>
    </form>

    <dialog className="gallery-sheet" ref={dialog} id="gallery-filter-sheet" aria-hidden={sheet === null} aria-labelledby="gallery-filter-heading"
      onCancel={e => { e.preventDefault(); closeSheet() }}
      onClose={e => {
        if (e.currentTarget.open) return
        setSheet(null)
        if (e.currentTarget.returnValue !== 'apply') trigger.current?.focus()
      }}
      onClick={e => { if (e.target === e.currentTarget) closeSheet() }}>
      {sheet && <form onSubmit={e => submit(e, sheet)}>
        <div className="gallery-sheet-heading">
          <h2 id="gallery-filter-heading">Filter students</h2>
          <button type="button" className="gallery-quiet" onClick={() => closeSheet()}>Close</button>
        </div>
        <FilterFields draft={sheet} campus={campus} onChange={setSheet} keyword />
        <div className="gallery-sheet-actions">
          <button type="button" className="gallery-quiet" onClick={reset}>Reset</button>
          <button type="submit" className="gallery-primary"><GalleryIcon name="search" />Apply filters</button>
        </div>
      </form>}
    </dialog>

    {activeCount > 0 && <div className="gallery-applied">
      <span>{[applied.keyword && `Keyword: ${applied.keyword}`, applied.campus && `Campus: ${applied.campus}`,
        applied.degree && `Degree: ${applied.degree}`, applied.year && `Year ${applied.year}`].filter(Boolean).join(' · ')}</span>
      <button type="button" className="gallery-quiet" onClick={reset}>Clear filters</button>
    </div>}
  </>
}

function GalleryPortrait({ candidate }: { candidate: MatchCard }) {
  const photo = safeAvatarUrl(candidate.profilePhotoPath)
  const [failed, setFailed] = useState(false)
  const initials = candidate.name.trim().split(/\s+/).slice(0, 2).map(part => part.charAt(0).toUpperCase()).join('')
  return <div className="gallery-portrait" data-portrait-source={candidate.userId}>
    {photo && !failed
      ? <img src={photo} alt="" loading="lazy" decoding="async" onError={() => setFailed(true)} />
      : <span className="gallery-initials" aria-hidden="true">{initials || '–'}</span>}
  </div>
}

export function DiscoverPage() {
  const [params] = useSearchParams()
  return params.get('view') === 'friends' ? <FindFriendsPage /> : <RoommateDiscovery />
}

function FindFriendsPage() {
  return <AppShell title="Find friends" hidePageHeading>
    <div className="social-gallery">
      <Courtyard />
      <div className="gallery-content">
        <header className="gallery-hero">
          <div className="gallery-hero-copy">
            <p>Discover</p>
            <h1>Find friends<span>.</span></h1>
            <div>Find someone by name, keyword or their UniMateLK ID.</div>
          </div>
          <Link to="/discover" className="gallery-preferences">Discover roommates</Link>
        </header>
        <FindFriendsPanel />
      </div>
    </div>
  </AppShell>
}

function RoommateDiscovery() {
  const profileStore = useProfileDraftStore()
  const navigate = useNavigate()
  const [searchParams, setSearchParams] = useSearchParams()

  const activeCampus = searchParams.get('campus') ?? ''
  const activeDegree = searchParams.get('degree') ?? ''
  const activeYear = searchParams.get('year') ?? ''
  const activeKeyword = searchParams.get('keyword') ?? ''
  const activePage = Math.max(0, Number.parseInt(searchParams.get('page') ?? '0', 10) || 0)
  const queryKey = searchParams.toString()

  const [profile, setProfile] = useState<MyProfile | null | undefined>(undefined)
  const [retry, setRetry] = useState(0)
  const resultHeading = useRef<HTMLHeadingElement>(null)
  const results = useRef<HTMLElement>(null)
  usePortraitCascade(results)
  const inFlight = useRef(new Set<number>())
  const explanation = useRef<AbortController | null>(null)
  const requestKey = queryKey + '\0' + retry
  const [feedState, setFeedState] = useState<{
    queryKey: string
    feed: MatchFeedResponse | null
    error: string | null
  } | null>(null)
  const [relationshipAttempt, setRelationshipAttempt] = useState(0)
  const [relationshipReads, setRelationshipReads] = useState<{ attempt: number; reads: RelationshipReads }>()
  const [sentRelations, setSentRelations] = useState<Partial<Record<number, PeerRelation>>>({})
  const relationships = relationshipReads?.attempt === relationshipAttempt ? relationshipReads.reads : loadingRelationships
  const relationshipUnavailable = Object.values(relationships).includes(null)

  const [sendingIds, setSendingIds] = useState<Record<number, boolean>>({})
  const [actionMessage, setActionMessage] = useState<{ text: string; confirmed: boolean } | null>(null)
  const [actionError, setActionError] = useState<string | null>(null)

  const [explainTarget, setExplainTarget] = useState<MatchCard | null>(null)
  const [explainData, setExplainData] = useState<ExplainMatchResponse | null>(null)
  const [explainLoading, setExplainLoading] = useState(false)
  const [explainError, setExplainError] = useState<string | null>(null)

  useEffect(() => {
    const controller = new AbortController()
    profileStore.loadProfile().then(
      data => { if (!controller.signal.aborted) setProfile(data) },
      () => { if (!controller.signal.aborted) setProfile(null) },
    )
    return () => controller.abort()
  }, [profileStore])

  useEffect(() => {
    const controller = new AbortController()
    const { signal } = controller
    function publish(source: RelationshipSource, ids: number[] | null) {
      if (signal.aborted) return
      const result = ids === null ? null : new Set(ids)
      setRelationshipReads(previous => ({
        attempt: relationshipAttempt,
        reads: { ...(previous?.attempt === relationshipAttempt ? previous.reads : {}), [source]: result },
      }))
    }
    function read(source: RelationshipSource, result: Promise<number[]>) {
      void result.then(ids => publish(source, ids), reason => {
        if (!(reason instanceof DOMException && reason.name === 'AbortError')) publish(source, null)
      })
    }
    read('friends', api.friends(signal).then(rows => rows.map(friend => friend.id)))
    read('incoming', api.incomingRequests(signal).then(rows =>
      rows.filter(request => request.status === 'PENDING').map(request => request.fromUserId)))
    read('outgoing', api.outgoingRequests(signal).then(rows =>
      rows.filter(request => request.status === 'PENDING').map(request => request.toUserId)))
    return () => controller.abort()
  }, [relationshipAttempt])

  useEffect(() => {
    const controller = new AbortController()
    api.matchFeed(
      {
        campus: activeCampus || undefined,
        degree: activeDegree || undefined,
        year: activeYear ? Number(activeYear) : undefined,
        keyword: activeKeyword || undefined,
        page: activePage,
        size: PAGE_SIZE,
      },
      controller.signal,
    ).then(
      (data) => {
        if (!controller.signal.aborted) {
          setFeedState({ queryKey: requestKey, feed: data, error: null })
        }
      },
      (err: unknown) => {
        if (controller.signal.aborted || (err instanceof DOMException && err.name === 'AbortError')) return
        if (err instanceof ApiError && err.status === 401) {
          navigate('/signin', { replace: true })
          return
        }
        setFeedState({
          queryKey: requestKey,
          feed: null,
          error: err instanceof Error ? err.message : 'Unable to load roommate matches.',
        })
      },
    )
    return () => controller.abort()
  }, [activeCampus, activeDegree, activeYear, activeKeyword, activePage, requestKey, navigate])

  const applyParams = useCallback(
    (next: {
      campus?: string
      degree?: string
      year?: string
      keyword?: string
      page?: number
    }) => {
      const params = new URLSearchParams()
      if (next.campus?.trim()) params.set('campus', next.campus.trim())
      if (next.degree?.trim()) params.set('degree', next.degree.trim())
      if (next.year?.trim()) params.set('year', next.year.trim())
      if (next.keyword?.trim()) params.set('keyword', next.keyword.trim())
      if (next.page && next.page > 0) params.set('page', String(next.page))
      setSearchParams(params)
    },
    [setSearchParams],
  )

  const handleClearFilters = useCallback(() => {
    setSearchParams(new URLSearchParams())
  }, [setSearchParams])

  async function handleSendRequest(candidate: MatchCard) {
    if (inFlight.current.has(candidate.userId) || sentRelations[candidate.userId] ||
        candidateRelation(relationships, candidate.userId) !== 'NONE') return
    inFlight.current.add(candidate.userId)
    setSendingIds((prev) => ({ ...prev, [candidate.userId]: true }))
    setActionMessage(null)
    setActionError(null)
    try {
      const res = await api.sendMatchRequest(candidate.userId, 'ROOMMATE')
      if (!res) throw new Error('Could not confirm the roommate request. Refresh Requests to check its status.')
      const nextRel: PeerRelation = res.status === 'ACCEPTED'
        ? 'CONNECTED'
        : res.fromUserId === candidate.userId ? 'INCOMING_PENDING' : 'OUTGOING_PENDING'
      setSentRelations((prev) => ({ ...prev, [candidate.userId]: nextRel }))
      setActionMessage({
        confirmed: res.status === 'ACCEPTED' || (res.status === 'PENDING' && nextRel === 'OUTGOING_PENDING'),
        text: nextRel === 'CONNECTED'
          ? `Connected with ${candidate.name}. Open Chat to start messaging.`
          : nextRel === 'INCOMING_PENDING'
            ? `${candidate.name} already sent you a roommate request.`
            : `Roommate request sent to ${candidate.name}.`,
      })
    } catch (err) {
      if (err instanceof ApiError && err.status === 409) {
        setActionError('This roommate request is currently unavailable.')
        setRetry(n => n + 1)
      } else {
        setActionError(err instanceof Error ? err.message : 'Unable to send roommate request.')
      }
    } finally {
      inFlight.current.delete(candidate.userId)
      setSendingIds((prev) => ({ ...prev, [candidate.userId]: false }))
    }
  }

  async function handleOpenExplain(candidate: MatchCard) {
    explanation.current?.abort()
    const controller = new AbortController()
    explanation.current = controller
    setExplainTarget(candidate)
    setExplainData(candidate)
    setExplainError(null)
    setExplainLoading(true)
    try {
      const fresh = await api.explainMatch(candidate.userId, controller.signal)
      if (!controller.signal.aborted) setExplainData(fresh)
    } catch (err) {
      if (!controller.signal.aborted) setExplainError(err instanceof Error ? err.message : 'Could not refresh explanation.')
    } finally {
      if (!controller.signal.aborted) setExplainLoading(false)
    }
  }

  useEffect(() => () => explanation.current?.abort(), [])

  const applied = { campus: activeCampus, degree: activeDegree, year: activeYear, keyword: activeKeyword }
  const hasFilters = Object.values(applied).some(value => value.trim())
  const gender = profile?.gender?.trim().toUpperCase()
  const eligibilityMissing = !!profile && gender !== 'MALE' && gender !== 'FEMALE'
  const loading = feedState?.queryKey !== requestKey
  const feed = loading ? null : feedState.feed
  const loadError = loading ? null : feedState.error
  const totalPages = feed ? Math.max(1, Math.ceil(feed.total / Math.max(1, feed.size))) : 1
  const currentPage = feed?.page ?? activePage
  const breakdown = explainData ?? explainTarget

  return (
    <AppShell title="Discover roommates" hidePageHeading>
      <div className="social-gallery">
        <Courtyard />
        <div className="gallery-content">
          <header className="gallery-hero">
            <div className="gallery-hero-copy">
              <p>Discover</p>
              <h1>Find your<br />kind of people<span>.</span></h1>
              <div>Discover compatible roommates for university life.</div>
            </div>
            <div className="gallery-discovery-actions">
              <Link to="/discover?view=friends" className="gallery-preferences">Find friends</Link>
              <Link to="/preferences" className="gallery-preferences"><GalleryIcon name="filters" />Adjust preferences</Link>
            </div>
          </header>

          {!feed?.roommateSearchPaused && <FilterBar key={queryKey} applied={applied} campus={profile?.campus?.trim() || null}
            onApply={next => { applyParams({ ...next, page: 0 }); resultHeading.current?.focus() }}
            onReset={() => { handleClearFilters(); resultHeading.current?.focus() }} />}

          <section className="gallery-results" ref={results} aria-labelledby="gallery-results-heading">
            <div className="gallery-results-heading">
              <div className="gallery-results-copy">
                <h2 id="gallery-results-heading" ref={resultHeading} tabIndex={-1}>Potential roommates</h2>
                {!feed?.roommateSearchPaused && <p>Roommate recommendations are limited to students of the same gender.</p>}
              </div>
              {!!feed?.items.length && <span className="gallery-order">Best match first</span>}
            </div>

            {actionMessage && <StatusBanner kind="success" confirmed={actionMessage.confirmed}><p>{actionMessage.text}</p></StatusBanner>}
            {actionError && <StatusBanner kind="danger"><p>{actionError}</p></StatusBanner>}

            {loading ? <>
              <p role="status" className="app-sr-only">{feedState ? 'Refreshing roommate results' : 'Loading roommate results'}</p>
              <div key="skeletons" className="gallery-grid gallery-skeletons" aria-hidden="true">
                {Array.from({ length: 4 }, (_, i) => <div className="gallery-tile gallery-skeleton" key={i}>
                  <div className="gallery-portrait" />
                </div>)}
              </div>
            </> : loadError || !feed ? <div className="gallery-state">
              <GalleryIcon name="search" />
              <h3>Could not load roommate recommendations.</h3>
              <p role="alert">{loadError ?? 'Please try again.'}</p>
              <button type="button" className="gallery-primary" onClick={() => setRetry(n => n + 1)}>Retry</button>
            </div> : feed.roommateSearchPaused ? <div className="gallery-state">
              <FlowIcon name="home" />
              <h3>Roommate search is paused</h3>
              <p>Set your availability to Seeking roommate to see suggestions and send roommate requests.</p>
              <Link to="/preferences#roommate-availability" className="gallery-primary">Manage availability <FlowIcon name="arrow" /></Link>
            </div> : feed.items.length === 0 ? <div className="gallery-state" role="status">
              {eligibilityMissing ? <FlowIcon name="people" /> : <GalleryIcon name="search" />}
              <h3>{eligibilityMissing ? 'Review your profile to find roommates.'
                : hasFilters ? 'No matching students found.' : 'No compatible roommates found right now.'}</h3>
              <p>{eligibilityMissing ? 'Roommate discovery requires a supported declared gender.'
                : hasFilters ? 'Try a broader keyword or clear your current filters.'
                  : profile === null ? 'Your profile details could not be checked.' : 'You can update your profile or try a broader search.'}</p>
              {eligibilityMissing || !hasFilters ? <Link to="/profile" className="gallery-primary">Review profile <FlowIcon name="arrow" /></Link>
                : <button type="button" className="gallery-primary" onClick={() => { handleClearFilters(); resultHeading.current?.focus() }}>Clear filters</button>}
            </div> : <>
              {relationshipUnavailable && <StatusBanner kind="danger">
                <p>Some relationship details are unavailable.</p>
                <button type="button" className="gallery-quiet" onClick={() => {
                  resultHeading.current?.focus()
                  setRelationshipAttempt(attempt => attempt + 1)
                }}>Retry relationship check</button>
              </StatusBanner>}
              <div key="matches" className="gallery-grid" aria-label="Match results">
                {feed.items.map(candidate => {
                  const relation = sentRelations[candidate.userId] ?? candidateRelation(relationships, candidate.userId)
                  const sending = Boolean(sendingIds[candidate.userId])
                  const year = candidate.yearOfStudy ? `Year ${candidate.yearOfStudy}` : null
                  const score = matchScoreLabel(candidate)
                  const previewScore = candidate.matchPercent !== null ? score
                    : candidate.comparablePreferenceCount === 0 ? 'Insufficient data' : 'Limited data'
                  const identityId = `gallery-student-${candidate.userId}`
                  const matchId = `${identityId}-match`
                  const campusId = candidate.campus ? `${identityId}-campus` : undefined
                  return <article className="gallery-tile" key={candidate.userId} data-portrait-card={candidate.userId} aria-labelledby={identityId}
                    aria-describedby={[campusId, matchId].filter(Boolean).join(' ')}>
                    <GalleryPortrait key={candidate.profilePhotoPath} candidate={candidate} />
                    <Link to={`/people/${candidate.userId}`} className="gallery-profile-link" data-portrait-link={candidate.userId}
                      aria-label={`View profile: ${candidate.name}`} aria-describedby={campusId}>
                      <span aria-hidden="true"><FlowIcon name="arrow" /></span>
                    </Link>
                    <div className="gallery-tile-copy">
                      <h3 id={identityId} title={candidate.name}>{candidate.name}</h3>
                      {(candidate.degree || year) && <p className="gallery-details">
                        {candidate.degree && <span className="gallery-degree" title={candidate.degree}>{candidate.degree}</span>}
                        {candidate.degree && year && <span aria-hidden="true">•</span>}
                        {year && <span>{year}</span>}
                      </p>}
                      <p className="gallery-score" aria-hidden="true">{previewScore}</p>
                      {campusId && <span hidden id={campusId}>{candidate.campus}</span>}
                      <span hidden id={matchId}>{score}. {matchCoverageLabel(candidate)}</span>
                      <div className="gallery-tile-actions">
                        <button type="button" className="gallery-quiet gallery-why" aria-label="Why matched" title="Why matched"
                          aria-describedby={matchId} onClick={() => void handleOpenExplain(candidate)}>
                          <span aria-hidden="true">?</span>
                        </button>
                        {relation === 'LOADING' ? <span>Checking relationship…</span>
                          : relation === 'UNAVAILABLE' ? <span>Relationship unavailable</span>
                            : relation === 'CONNECTED' ? <Link className="gallery-quiet" to="/messages">Open chat</Link>
                              : relation === 'INCOMING_PENDING' ? <Link className="gallery-quiet" to="/requests">Respond</Link>
                                : relation === 'OUTGOING_PENDING' ? <span>Requested</span>
                                  : <button type="button" className="gallery-quiet gallery-request" disabled={sending}
                                    aria-label={sending ? 'Sending… Roommate request' : 'Send request to be roommates'}
                                    onClick={() => void handleSendRequest(candidate)}>{sending ? 'Sending…' : 'Send request'}</button>}
                      </div>
                    </div>
                  </article>
                })}
              </div>
              <div key="count" className="gallery-count">
                <p>Showing {feed.items.length} of {feed.total} eligible students (Page {currentPage + 1} of {totalPages})</p>
              </div>
              {totalPages > 1 && <nav className="gallery-pagination" aria-label="Pagination">
                <button type="button" className="gallery-quiet" disabled={currentPage <= 0}
                  onClick={() => applyParams({ ...applied, page: currentPage - 1 })}>Previous page</button>
                <span>Page {currentPage + 1} of {totalPages}</span>
                <button type="button" className="gallery-quiet" disabled={currentPage + 1 >= totalPages}
                  onClick={() => applyParams({ ...applied, page: currentPage + 1 })}>Next page</button>
              </nav>}
            </>}
          </section>
        </div>
      </div>

      <ModalDialog
        open={explainTarget !== null}
        title={explainTarget ? `Compatibility with ${explainTarget.name}` : 'Match breakdown'}
        onClose={() => { explanation.current?.abort(); setExplainTarget(null) }}
      >
        {explainTarget && breakdown && (
          <div className="app-stack-sm">
            <div className="btn-row">
              <span className="badge badge--accent">
                {matchScoreLabel(breakdown, 'compatibility score')}
              </span>
              {explainLoading && <span className="app-caption">Refreshing breakdown...</span>}
            </div>
            <p className="app-muted">{matchCoverageLabel(breakdown)}</p>

            {explainError && (
              <StatusBanner kind="warning">
                <p>{explainError}</p>
              </StatusBanner>
            )}

            {breakdown.whyMatched.length > 0 && (
              <ul className="match-reasons">
                {breakdown.whyMatched.map((item) => (
                  <li key={item}>{item}</li>
                ))}
              </ul>
            )}

            <div className="btn-row" style={{ justifyContent: 'flex-end', marginTop: '0.5rem' }}>
              <Link to={`/people/${explainTarget.userId}`} className="btn btn--primary btn--sm">
                Open full profile
              </Link>
            </div>
          </div>
        )}
      </ModalDialog>
    </AppShell>
  )
}
