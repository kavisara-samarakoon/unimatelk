import { useCallback, useEffect, useState, type FormEvent } from 'react'
import { Link, useNavigate, useSearchParams } from 'react-router'
import { AppShell } from '../components/AppShell'
import { Avatar, Button, EmptyState, Field, ModalDialog, SkeletonCard, StatusBanner } from '../components/ui'
import {
  api,
  ApiError,
  type ExplainMatchResponse,
  type MatchCard,
  type MatchFeedResponse,
} from '../lib/api'

const PAGE_SIZE = 9

type PeerRelation = 'CONNECTED' | 'OUTGOING_PENDING' | 'INCOMING_PENDING'

function FilterBar({
  initialCampus,
  initialDegree,
  initialYear,
  initialGenderPref,
  initialKeyword,
  myCampus,
  onApply,
  onReset,
}: {
  initialCampus: string
  initialDegree: string
  initialYear: string
  initialGenderPref: string
  initialKeyword: string
  myCampus: string | null
  onApply: (next: {
    campus: string
    degree: string
    year: string
    genderPref: string
    keyword: string
  }) => void
  onReset: () => void
}) {
  const [campusInput, setCampusInput] = useState(initialCampus)
  const [degreeInput, setDegreeInput] = useState(initialDegree)
  const [yearInput, setYearInput] = useState(initialYear)
  const [genderPrefInput, setGenderPrefInput] = useState(initialGenderPref)
  const [keywordInput, setKeywordInput] = useState(initialKeyword)
  const [mobileOpen, setMobileOpen] = useState(false)

  const activeCount = [
    initialCampus,
    initialDegree,
    initialYear,
    initialGenderPref,
    initialKeyword,
  ].filter((value) => value.trim() !== '').length

  function handleSubmit(event: FormEvent) {
    event.preventDefault()
    setMobileOpen(false)
    onApply({
      campus: campusInput,
      degree: degreeInput,
      year: yearInput,
      genderPref: genderPrefInput,
      keyword: keywordInput,
    })
  }

  return (
    <form className="app-card app-stack-sm" onSubmit={handleSubmit} aria-label="Filter roommate matches">
      <div className="filter-mobile-bar">
        <div className="btn-row">
          <Button
            type="button"
            kind="secondary"
            size="sm"
            aria-expanded={mobileOpen}
            aria-controls="discover-filter-fields"
            onClick={() => setMobileOpen((prev) => !prev)}
          >
            {mobileOpen ? 'Hide filters' : 'Filters'}
            {activeCount > 0 ? ` (${activeCount})` : ''}
          </Button>
          {activeCount > 0 && (
            <Button type="button" kind="ghost" size="sm" onClick={onReset}>
              Reset
            </Button>
          )}
        </div>
        <span className="app-caption">
          {activeCount > 0 ? `${activeCount} active` : myCampus ? `Default: ${myCampus}` : 'All campuses'}
        </span>
      </div>

      <div id="discover-filter-fields" className={mobileOpen ? 'filter-bar' : 'filter-bar filter-bar--collapsed'}>
        <Field label="Keyword" htmlFor="disc-keyword">
          <input
            id="disc-keyword"
            className="input"
            placeholder="Name, bio, degree"
            value={keywordInput}
            onChange={(event) => setKeywordInput(event.target.value)}
          />
        </Field>

        <Field label="Campus" htmlFor="disc-campus">
          <input
            id="disc-campus"
            className="input"
            placeholder={myCampus ?? 'Any saved campus'}
            value={campusInput}
            onChange={(event) => setCampusInput(event.target.value)}
          />
        </Field>

        <Field label="Degree" htmlFor="disc-degree">
          <input
            id="disc-degree"
            className="input"
            placeholder="e.g. Computing"
            value={degreeInput}
            onChange={(event) => setDegreeInput(event.target.value)}
          />
        </Field>

        <Field label="Study year" htmlFor="disc-year">
          <select
            id="disc-year"
            className="select"
            value={yearInput}
            onChange={(event) => setYearInput(event.target.value)}
          >
            <option value="">Any year</option>
            {[1, 2, 3, 4, 5, 6].map((yr) => (
              <option key={yr} value={String(yr)}>Year {yr}</option>
            ))}
          </select>
        </Field>

        <Field label="Gender filter" htmlFor="disc-gender">
          <select
            id="disc-gender"
            className="select"
            value={genderPrefInput}
            onChange={(event) => setGenderPrefInput(event.target.value)}
          >
            <option value="">Profile default</option>
            <option value="ANY">Any gender</option>
            <option value="MALE">Male</option>
            <option value="FEMALE">Female</option>
            <option value="OTHER">Other</option>
          </select>
        </Field>

        <div className="btn-row">
          <Button type="submit" size="sm">Apply</Button>
          <Button type="button" kind="ghost" size="sm" onClick={onReset}>
            Reset
          </Button>
        </div>
      </div>
    </form>
  )
}

export function DiscoverPage() {
  const navigate = useNavigate()
  const [searchParams, setSearchParams] = useSearchParams()

  const activeCampus = searchParams.get('campus') ?? ''
  const activeDegree = searchParams.get('degree') ?? ''
  const activeYear = searchParams.get('year') ?? ''
  const activeGenderPref = searchParams.get('genderPref') ?? ''
  const activeKeyword = searchParams.get('keyword') ?? ''
  const activePage = Math.max(0, Number.parseInt(searchParams.get('page') ?? '0', 10) || 0)
  const queryKey = searchParams.toString()

  const [myCampus, setMyCampus] = useState<string | null>(null)
  const [feedState, setFeedState] = useState<{
    queryKey: string
    feed: MatchFeedResponse | null
    error: string | null
  } | null>(null)
  const [relations, setRelations] = useState<Record<number, PeerRelation>>({})

  const [sendingIds, setSendingIds] = useState<Record<number, boolean>>({})
  const [actionMessage, setActionMessage] = useState<string | null>(null)
  const [actionError, setActionError] = useState<string | null>(null)

  const [explainTarget, setExplainTarget] = useState<MatchCard | null>(null)
  const [explainData, setExplainData] = useState<ExplainMatchResponse | null>(null)
  const [explainLoading, setExplainLoading] = useState(false)
  const [explainError, setExplainError] = useState<string | null>(null)

  useEffect(() => {
    const controller = new AbortController()
    Promise.all([
      api.myProfile(controller.signal).catch(() => null),
      api.outgoingRequests(controller.signal).catch(() => []),
      api.incomingRequests(controller.signal).catch(() => []),
      api.friends(controller.signal).catch(() => []),
    ]).then(([profile, outgoing, incoming, friends]) => {
      if (controller.signal.aborted) return
      if (profile?.campus?.trim()) setMyCampus(profile.campus.trim())
      const nextRelations: Record<number, PeerRelation> = {}
      for (const req of outgoing) {
        if (req.status === 'PENDING') nextRelations[req.toUserId] = 'OUTGOING_PENDING'
      }
      for (const req of incoming) {
        if (req.status === 'PENDING') nextRelations[req.fromUserId] = 'INCOMING_PENDING'
      }
      for (const friend of friends) {
        nextRelations[friend.id] = 'CONNECTED'
      }
      setRelations(nextRelations)
    }).catch(() => undefined)
    return () => controller.abort()
  }, [])

  useEffect(() => {
    const controller = new AbortController()
    api.matchFeed(
      {
        campus: activeCampus || undefined,
        degree: activeDegree || undefined,
        year: activeYear ? Number(activeYear) : undefined,
        genderPref: activeGenderPref || undefined,
        keyword: activeKeyword || undefined,
        page: activePage,
        size: PAGE_SIZE,
      },
      controller.signal,
    ).then(
      (data) => {
        if (!controller.signal.aborted) {
          setFeedState({ queryKey, feed: data, error: null })
        }
      },
      (err: unknown) => {
        if (controller.signal.aborted || (err instanceof DOMException && err.name === 'AbortError')) return
        if (err instanceof ApiError && err.status === 401) {
          navigate('/signin', { replace: true })
          return
        }
        setFeedState({
          queryKey,
          feed: null,
          error: err instanceof Error ? err.message : 'Unable to load roommate matches.',
        })
      },
    )
    return () => controller.abort()
  }, [activeCampus, activeDegree, activeYear, activeGenderPref, activeKeyword, activePage, queryKey, navigate])

  const applyParams = useCallback(
    (next: {
      campus?: string
      degree?: string
      year?: string
      genderPref?: string
      keyword?: string
      page?: number
    }) => {
      const params = new URLSearchParams()
      if (next.campus?.trim()) params.set('campus', next.campus.trim())
      if (next.degree?.trim()) params.set('degree', next.degree.trim())
      if (next.year?.trim()) params.set('year', next.year.trim())
      if (next.genderPref?.trim()) params.set('genderPref', next.genderPref.trim())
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
    if (sendingIds[candidate.userId]) return
    setSendingIds((prev) => ({ ...prev, [candidate.userId]: true }))
    setActionMessage(null)
    setActionError(null)
    try {
      const res = await api.sendMatchRequest(candidate.userId)
      const nextRel: PeerRelation = res?.status === 'ACCEPTED' ? 'CONNECTED' : 'OUTGOING_PENDING'
      setRelations((prev) => ({ ...prev, [candidate.userId]: nextRel }))
      setActionMessage(
        nextRel === 'CONNECTED'
          ? `Connected with ${candidate.name}. Open Chat to start messaging.`
          : `Roommate request sent to ${candidate.name}.`,
      )
    } catch (err) {
      setActionError(err instanceof Error ? err.message : 'Unable to send roommate request.')
    } finally {
      setSendingIds((prev) => ({ ...prev, [candidate.userId]: false }))
    }
  }

  async function handleOpenExplain(candidate: MatchCard) {
    setExplainTarget(candidate)
    setExplainData({
      userId: candidate.userId,
      matchPercent: candidate.matchPercent,
      whyMatched: candidate.whyMatched,
    })
    setExplainError(null)
    setExplainLoading(true)
    try {
      const fresh = await api.explainMatch(candidate.userId)
      setExplainData(fresh)
    } catch (err) {
      setExplainError(err instanceof Error ? err.message : 'Could not refresh explanation.')
    } finally {
      setExplainLoading(false)
    }
  }

  const loading = feedState?.queryKey !== queryKey
  const feed = loading ? null : feedState.feed
  const loadError = loading ? null : feedState.error
  const totalPages = feed ? Math.max(1, Math.ceil(feed.total / Math.max(1, feed.size))) : 1
  const currentPage = feed?.page ?? activePage

  return (
    <AppShell
      eyebrow="Discovery"
      title="Find compatible roommates"
      subtitle={
        myCampus && !activeCampus
          ? `Filtering within ${myCampus} by default. Enter a campus or adjust filters anytime.`
          : 'Search verified active students ranked deterministically by lifestyle compatibility.'
      }
      actions={
        <Link to="/preferences" className="btn btn--secondary btn--sm">Adjust preferences</Link>
      }
    >
      <div className="app-stack">
        <FilterBar
          key={queryKey}
          initialCampus={activeCampus}
          initialDegree={activeDegree}
          initialYear={activeYear}
          initialGenderPref={activeGenderPref}
          initialKeyword={activeKeyword}
          myCampus={myCampus}
          onApply={(next) => applyParams({ ...next, page: 0 })}
          onReset={handleClearFilters}
        />

        {actionMessage && (
          <StatusBanner kind="success">
            <p>{actionMessage}</p>
          </StatusBanner>
        )}

        {(loadError || actionError) && (
          <StatusBanner kind="danger">
            <p>{actionError ?? loadError}</p>
          </StatusBanner>
        )}

        {loading ? (
          <div className="app-grid-3">
            <SkeletonCard />
            <SkeletonCard />
            <SkeletonCard />
          </div>
        ) : !feed || feed.items.length === 0 ? (
          <EmptyState
            title="No matching students found"
            description="Try clearing a filter, broadening gender preference to Any, or updating your campus in Profile."
            action={
              <div className="btn-row">
                <Button type="button" kind="secondary" size="sm" onClick={handleClearFilters}>
                  Clear filters
                </Button>
                <Link to="/profile" className="btn btn--primary btn--sm">Review profile</Link>
              </div>
            }
          />
        ) : (
          <>
            <div className="app-page-head" style={{ marginBottom: 0 }}>
              <p className="app-muted">
                Showing {feed.items.length} of {feed.total} compatible students (Page {currentPage + 1} of {totalPages})
              </p>
            </div>

            <section className="app-grid-3" aria-label="Match results">
              {feed.items.map((candidate) => {
                const rel = relations[candidate.userId]
                const busy = Boolean(sendingIds[candidate.userId])

                return (
                  <article key={candidate.userId} className="match-card">
                    <div className="match-card-head">
                      <div className="match-card-person">
                        <Avatar src={candidate.profilePhotoPath} name={candidate.name} size="md" />
                        <div style={{ minWidth: 0 }}>
                          <h2 className="match-card-name">{candidate.name}</h2>
                          <p className="app-muted">
                            {[
                              candidate.campus,
                              candidate.degree,
                              candidate.yearOfStudy ? `Year ${candidate.yearOfStudy}` : null,
                            ]
                              .filter(Boolean)
                              .join(' · ') || 'Student profile'}
                          </p>
                        </div>
                      </div>
                      <span className="badge badge--accent">{candidate.matchPercent}%</span>
                    </div>

                    {candidate.whyMatched.length > 0 && (
                      <ul className="match-reasons">
                        {candidate.whyMatched.slice(0, 3).map((reason) => (
                          <li key={reason}>{reason}</li>
                        ))}
                      </ul>
                    )}

                    <div className="btn-row" style={{ marginTop: 'auto' }}>
                      <Link to={`/people/${candidate.userId}`} className="btn btn--secondary btn--sm">
                        View profile
                      </Link>
                      <Button
                        type="button"
                        kind="ghost"
                        size="sm"
                        onClick={() => void handleOpenExplain(candidate)}
                      >
                        Why matched
                      </Button>

                      {rel === 'CONNECTED' ? (
                        <Link to="/messages" className="btn btn--primary btn--sm">Open chat</Link>
                      ) : rel === 'INCOMING_PENDING' ? (
                        <Link to="/requests" className="btn btn--primary btn--sm">Respond</Link>
                      ) : rel === 'OUTGOING_PENDING' ? (
                        <span className="badge badge--ok">Requested</span>
                      ) : (
                        <Button
                          type="button"
                          size="sm"
                          loading={busy}
                          onClick={() => void handleSendRequest(candidate)}
                        >
                          {busy ? 'Sending...' : 'Send request'}
                        </Button>
                      )}
                    </div>
                  </article>
                )
              })}
            </section>

            {totalPages > 1 && (
              <nav className="btn-row" aria-label="Pagination" style={{ justifyContent: 'space-between' }}>
                <Button
                  type="button"
                  kind="secondary"
                  size="sm"
                  disabled={currentPage <= 0}
                  onClick={() =>
                    applyParams({
                      campus: activeCampus,
                      degree: activeDegree,
                      year: activeYear,
                      genderPref: activeGenderPref,
                      keyword: activeKeyword,
                      page: Math.max(0, currentPage - 1),
                    })
                  }
                >
                  Previous page
                </Button>
                <span className="app-muted">Page {currentPage + 1} of {totalPages}</span>
                <Button
                  type="button"
                  kind="secondary"
                  size="sm"
                  disabled={currentPage + 1 >= totalPages}
                  onClick={() =>
                    applyParams({
                      campus: activeCampus,
                      degree: activeDegree,
                      year: activeYear,
                      genderPref: activeGenderPref,
                      keyword: activeKeyword,
                      page: currentPage + 1,
                    })
                  }
                >
                  Next page
                </Button>
              </nav>
            )}
          </>
        )}
      </div>

      <ModalDialog
        open={explainTarget !== null}
        title={explainTarget ? `Why you matched with ${explainTarget.name}` : 'Match breakdown'}
        onClose={() => setExplainTarget(null)}
      >
        {explainTarget && (
          <div className="app-stack-sm">
            <div className="btn-row">
              <span className="badge badge--accent">
                {explainData?.matchPercent ?? explainTarget.matchPercent}% compatibility score
              </span>
              {explainLoading && <span className="app-caption">Refreshing breakdown...</span>}
            </div>

            {explainError && (
              <StatusBanner kind="warning">
                <p>{explainError}</p>
              </StatusBanner>
            )}

            {explainData && explainData.whyMatched.length > 0 ? (
              <ul className="match-reasons">
                {explainData.whyMatched.map((item) => (
                  <li key={item}>{item}</li>
                ))}
              </ul>
            ) : (
              <p className="app-muted">
                No detailed lifestyle overlaps were listed. Both students may still have matching campus or gender filters.
              </p>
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
