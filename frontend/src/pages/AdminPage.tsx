import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react'
import { Link, Navigate, useNavigate, useSearchParams } from 'react-router'
import { FlowIcon } from '../components/FlowIcon'
import { AppShell } from '../components/AppShell'
import { Button, EmptyState, Field, ModalDialog, SkeletonCard, StatusBanner } from '../components/ui'
import {
  api,
  ApiError,
  type AdminPagedResponse,
  type AdminReportItem,
  type AdminReportStatus,
  type AdminResolveAction,
  type AdminUserItem,
  type AdminUserRole,
  type AdminUserStatus,
  type ModerationCaseCard,
} from '../lib/api'
import { useSession } from '../lib/session'
import '../styles/command-nexus.css'

type AdminTab = 'cases' | 'reports' | 'users'

const sections = [
  { id: 'cases', label: 'Moderation cases', icon: 'activity' },
  { id: 'reports', label: 'Reports', icon: 'flag' },
  { id: 'users', label: 'Users', icon: 'people' },
] as const

const adminMembershipRequirement = 'Administrator membership requires an active, verified LOCAL account.'
const manualRestoration = 'Access remains restricted until an authorized administrator restores it.'

const resolutionDescriptions: Record<AdminResolveAction, string> = {
  NO_ACTION: 'Close the report without changing the account status.',
  TEMP_BLOCK: `Temporarily block the reported account. ${manualRestoration}`,
  BAN: 'Ban the reported account.',
  UNBLOCK: 'Restore the reported account to active status.',
}

function NexusIcon({ name }: { name: 'flag' | 'grid' | 'shield' }) {
  return (
    <svg aria-hidden="true" focusable="false" viewBox="0 0 24 24" fill="none" stroke="currentColor"
      strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round">
      {name === 'flag' && <path d="M4 22V3c5-4 10 4 16 0v11c-6 4-11-4-16 0" />}
      {name === 'grid' && <path d="M3 3h7v7H3zM14 3h7v7h-7zM3 14h7v7H3zM14 14h7v7h-7z" />}
      {name === 'shield' && <path d="M12 22s8-4 8-11V5l-8-3-8 3v6c0 7 8 11 8 11Z M8.5 12l2.5 2.5 4.5-5" />}
    </svg>
  )
}

function formatDateTime(iso?: string | null): string {
  if (!iso) return '—'
  const ts = Date.parse(iso)
  return Number.isNaN(ts) ? iso : new Date(ts).toLocaleString()
}

function statusBadgeClass(status: string): string {
  if (status === 'ACTIVE' || status === 'RESOLVED') return 'badge badge--ok'
  if (status === 'TEMP_BLOCKED' || status === 'OPEN') return 'badge badge--warm'
  return 'badge badge--accent'
}

function userStatusLabel(status: AdminUserItem['status']): string {
  switch (status) {
    case 'ACTIVE': return 'Active'
    case 'TEMP_BLOCKED': return 'Temporarily blocked'
    case 'BANNED': return 'Banned'
    case 'DELETED': return 'Deleted'
  }
}

function membershipRestriction(account: AdminUserItem): string | null {
  if (account.status === 'DELETED' || account.role === 'MAIN_ADMIN' || account.meetsAdminMembershipRequirements) return null
  return account.authProvider === 'GOOGLE'
    ? 'Admin access requires a verified LOCAL account.'
    : adminMembershipRequirement
}

function adminAccessLabel(eligible?: boolean): string {
  if (eligible === true) return 'Eligible for admin access after staff verification'
  if (eligible === false) return 'Ineligible for admin access'
  return 'Admin access eligibility unavailable'
}

export function AdminPage() {
  const session = useSession()
  const user = session.status === 'authenticated' ? session.user : null
  const [deniedUserId, setDeniedUserId] = useState<number | null>(null)

  if (user?.approvedAdmin && user.userId !== deniedUserId) {
    return <AdminWorkspace key={user.userId} userId={user.userId} isMainAdmin={user.role === 'MAIN_ADMIN'}
      onForbidden={setDeniedUserId} />
  }

  if (user?.staffMfa) return <Navigate to="/staff-security" replace />

  return (
    <AppShell title="Administrator access required" hidePageHeading>
      <section className="nexus nexus-restricted">
        <div className="nexus-denied nexus-glass">
          <NexusIcon name="shield" />
          <p className="nexus-eyebrow">403 — Forbidden</p>
          <h1>Administrator access required</h1>
          <p>This workspace is available to approved administrators only.</p>
          <Link to="/dashboard" className="btn btn--primary">Back to Dashboard</Link>
        </div>
      </section>
    </AppShell>
  )
}

function AdminWorkspace({ userId, isMainAdmin, onForbidden }: {
  userId: number; isMainAdmin: boolean; onForbidden: (id: number) => void
}) {
  const navigate = useNavigate()
  const [searchParams, setSearchParams] = useSearchParams()

  const rawTab = searchParams.get('tab')
  const activeTab: AdminTab = rawTab === 'reports' || rawTab === 'users' ? rawTab : 'cases'

  // Shared banners
  const [errorBanner, setErrorBanner] = useState<string | null>(null)
  const [successBanner, setSuccessBanner] = useState<{ message: string; autoDismiss?: boolean } | null>(null)
  const [loadError, setLoadError] = useState<{ key: string; message: string } | null>(null)
  const [loadAttempt, setLoadAttempt] = useState(0)

  // Cases tab state
  const [caseStatus, setCaseStatus] = useState<AdminReportStatus>('OPEN')
  const [casePage, setCasePage] = useState(0)
  const [casesState, setCasesState] = useState<{
    key: string
    data: AdminPagedResponse<ModerationCaseCard> | null
  } | null>(null)

  // Reports tab state
  const [reportStatus, setReportStatus] = useState<AdminReportStatus>('OPEN')
  const [reportQueryInput, setReportQueryInput] = useState('')
  const [reportQuery, setReportQuery] = useState('')
  const [reportPage, setReportPage] = useState(0)
  const [reportsState, setReportsState] = useState<{
    key: string
    data: AdminPagedResponse<AdminReportItem> | null
  } | null>(null)

  // Users tab state
  const [userQueryInput, setUserQueryInput] = useState('')
  const [userQuery, setUserQuery] = useState('')
  const [userStatusFilter, setUserStatusFilter] = useState('')
  const [userPage, setUserPage] = useState(0)
  const [userRefresh, setUserRefresh] = useState(0)
  const [userRoleFilter, setUserRoleFilter] = useState('')
  const [usersState, setUsersState] = useState<{
    key: string
    data: AdminPagedResponse<AdminUserItem>
  } | null>(null)

  const casesKey = `${caseStatus}:${casePage}`
  const reportsKey = `${reportStatus}:${reportQuery}:${reportPage}`
  const usersKey = `${userQuery}:${userStatusFilter}:${userRoleFilter}:${userPage}:${userRefresh}`

  // Inspect / Resolve modals
  const [selectedReport, setSelectedReport] = useState<AdminReportItem | null>(null)
  const [resolveAction, setResolveAction] = useState<AdminResolveAction>('NO_ACTION')
  const [resolveNote, setResolveNote] = useState('')
  const [resolving, setResolving] = useState(false)
  const [resolveError, setResolveError] = useState<string | null>(null)

  const [inspectedUser, setInspectedUser] = useState<AdminUserItem | null>(null)
  const [temporaryRestriction, setTemporaryRestriction] = useState<AdminUserItem | null>(null)
  const [inspectLoading, setInspectLoading] = useState(false)
  const inspectRequest = useRef<AbortController | null>(null)
  const [mutatingUserId, setMutatingUserId] = useState<number | null>(null)

  const handleApiFailure = useCallback((err: unknown, fallback: string, showError: (message: string) => void = setErrorBanner,
    userMutation = false) => {
    if (err instanceof DOMException && err.name === 'AbortError') return
    if (err instanceof ApiError && err.status === 401) {
      navigate('/signin?next=%2Fadmin', { replace: true })
      return
    }
    if (err instanceof ApiError && err.status === 428) {
      navigate('/staff-security', { state: { sensitiveActionVerificationRequired: true } })
      return
    }
    if (userMutation && err instanceof ApiError && err.status === 409) {
      switch (err.code) {
        case 'ACCOUNT_DELETED':
          showError('This account has been deleted. Its role and status cannot be changed.')
          return
        case 'ADMIN_MEMBERSHIP_INELIGIBLE':
          showError(adminMembershipRequirement)
          return
        default:
          showError('The account’s current state conflicts with this change. Refresh the user list before trying again.')
          return
      }
    }
    if (err instanceof ApiError && err.status === 403) {
      onForbidden(userId)
      return
    }
    showError(!userMutation && err instanceof Error ? err.message : fallback)
  }, [navigate, onForbidden, userId])

  const loadCases = useCallback(async (signal?: AbortSignal) => {
    try {
      const res = await api.adminCases({ status: caseStatus, page: casePage, size: 15 }, signal)
      if (!signal?.aborted) setCasesState({ key: casesKey, data: res })
    } catch (err) {
      handleApiFailure(err, 'Could not load moderation cases.')
    }
  }, [caseStatus, casePage, casesKey, handleApiFailure])

  const loadReports = useCallback(async (signal?: AbortSignal) => {
    try {
      const res = await api.adminReports(
        { status: reportStatus, query: reportQuery || undefined, page: reportPage, size: 15 },
        signal,
      )
      if (!signal?.aborted) setReportsState({ key: reportsKey, data: res })
    } catch (err) {
      handleApiFailure(err, 'Could not load reports.')
    }
  }, [reportStatus, reportQuery, reportPage, reportsKey, handleApiFailure])

  useEffect(() => {
    const controller = new AbortController()
    const fail = (err: unknown, key: string, fallback: string) => {
      if (!controller.signal.aborted) handleApiFailure(err, fallback, (message) => {
        if (message) setLoadError({ key: activeTab + key, message })
      })
    }
    if (activeTab === 'cases') {
      api.adminCases({ status: caseStatus, page: casePage, size: 15 }, controller.signal).then(
        (res) => { if (!controller.signal.aborted) setCasesState({ key: casesKey, data: res }) },
        (err) => fail(err, casesKey, 'Could not load moderation cases.'),
      )
    } else if (activeTab === 'reports') {
      api.adminReports(
        { status: reportStatus, query: reportQuery || undefined, page: reportPage, size: 15 },
        controller.signal,
      ).then(
        (res) => { if (!controller.signal.aborted) setReportsState({ key: reportsKey, data: res }) },
        (err) => fail(err, reportsKey, 'Could not load reports.'),
      )
    } else {
      api.adminUsers(
        {
          query: userQuery || undefined,
          status: userStatusFilter || undefined,
          role: userRoleFilter || undefined,
          page: userPage,
          size: 20,
        },
        controller.signal,
      ).then(
        (res) => {
          if (controller.signal.aborted) return
          const lastPage = Math.max(0, res.totalPages - 1)
          if (userPage > lastPage) {
            setUserPage(page => page === userPage ? lastPage : page)
            return
          }
          setUsersState({ key: usersKey, data: res })
        },
        (err) => fail(err, usersKey, 'Could not load user directory.'),
      )
    }
    return () => controller.abort()
  }, [
    loadAttempt,
    activeTab,
    caseStatus,
    casePage,
    casesKey,
    reportStatus,
    reportQuery,
    reportPage,
    reportsKey,
    userQuery,
    userStatusFilter,
    userRoleFilter,
    userPage,
    usersKey,
    handleApiFailure,
  ])

  const casesLoading = activeTab === 'cases' && casesState?.key !== casesKey
  const casesData = casesState?.key === casesKey ? casesState.data : null
  const reportsLoading = activeTab === 'reports' && reportsState?.key !== reportsKey
  const reportsData = reportsState?.key === reportsKey ? reportsState.data : null
  const usersLoading = activeTab === 'users' && usersState?.key !== usersKey
  const usersData = usersState?.key === usersKey ? usersState.data : null
  const usersList = usersData?.items.filter(account =>
    userStatusFilter === 'DELETED' || account.status !== 'DELETED',
  ) ?? []

  function switchTab(tab: AdminTab) {
    setErrorBanner(null)
    setSuccessBanner(null)
    setLoadError(null)
    setResolveError(null)
    const next = new URLSearchParams(searchParams)
    if (tab === 'cases') next.delete('tab')
    else next.set('tab', tab)
    setSearchParams(next)
  }

  useEffect(() => {
    if (!successBanner?.autoDismiss) return
    const timer = window.setTimeout(() => {
      setSuccessBanner(current => current === successBanner ? null : current)
    }, 10_000)
    return () => window.clearTimeout(timer)
  }, [successBanner])

  useEffect(() => () => inspectRequest.current?.abort(), [])

  function closeInspector() {
    inspectRequest.current?.abort()
    setInspectLoading(false)
    setInspectedUser(null)
  }

  async function openUserInspector(id: number) {
    inspectRequest.current?.abort()
    const controller = new AbortController()
    inspectRequest.current = controller
    setInspectLoading(true)
    setErrorBanner(null)
    try {
      const item = await api.adminUser(id, controller.signal)
      if (!controller.signal.aborted) setInspectedUser(item)
    } catch (err) {
      if (!controller.signal.aborted) handleApiFailure(err, 'Could not fetch user details.')
    } finally {
      if (!controller.signal.aborted) setInspectLoading(false)
    }
  }

  async function handleResolveSubmit(event: FormEvent) {
    event.preventDefault()
    if (!selectedReport || resolving) return
    if (resolveNote.trim().length > 1000) {
      setResolveError('Resolution note must be 1,000 characters or fewer.')
      return
    }
    setResolving(true)
    setResolveError(null)
    setErrorBanner(null)
    setSuccessBanner(null)
    try {
      await api.adminResolveReport(selectedReport.id, {
        action: resolveAction,
        note: resolveNote.trim() || undefined,
      })
      setSuccessBanner({ message: `Report #${selectedReport.id} resolved (${resolveAction}).` })
      setSelectedReport(null)
      setResolveNote('')
      setResolveAction('NO_ACTION')
      await Promise.all([loadReports(), loadCases()])
    } catch (err) {
      handleApiFailure(err, 'Failed to resolve report.', setResolveError)
    } finally {
      setResolving(false)
    }
  }

  async function handleStatusChange(target: AdminUserItem, nextStatus: AdminUserStatus) {
    if (mutatingUserId !== null || target.id === userId || target.status === 'DELETED') return
    setMutatingUserId(target.id)
    setErrorBanner(null)
    setSuccessBanner(null)
    try {
      const result = await api.adminUpdateUserStatus(target.id, nextStatus)
      if (!result?.ok) throw new Error('Could not confirm account status update.')
      const update = {
        status: nextStatus,
        eligibleForAdminAccess: result.eligibleForAdminAccess,
        meetsAdminMembershipRequirements: result.meetsAdminMembershipRequirements,
      }
      setSuccessBanner({ message: `Updated ${target.email} status to ${nextStatus}.`, autoDismiss: true })
      setUserRefresh(refresh => refresh + 1)
      setInspectedUser(previous => previous?.id === target.id ? { ...previous, ...update } : previous)
    } catch (err) {
      handleApiFailure(err, 'Could not update user status.', setErrorBanner, true)
    } finally {
      setMutatingUserId(null)
    }
  }

  async function handleRoleChange(target: AdminUserItem, nextRole: Exclude<AdminUserRole, 'MAIN_ADMIN'>) {
    if (!isMainAdmin || mutatingUserId !== null || target.role === 'MAIN_ADMIN' || target.id === userId
      || target.status === 'DELETED' || (nextRole === 'ADMIN' && !target.meetsAdminMembershipRequirements)) return
    setMutatingUserId(target.id)
    setErrorBanner(null)
    setSuccessBanner(null)
    try {
      const result = await api.adminUpdateUserRole(target.id, nextRole)
      if (!result?.ok) throw new Error('Could not confirm account role update.')
      const update = {
        role: nextRole,
        eligibleForAdminAccess: result.eligibleForAdminAccess,
        meetsAdminMembershipRequirements: result.meetsAdminMembershipRequirements,
      }
      setSuccessBanner({ message: `Updated ${target.email} role to ${nextRole}.`, autoDismiss: true })
      setUserRefresh(refresh => refresh + 1)
      setInspectedUser(previous => previous?.id === target.id ? { ...previous, ...update } : previous)
    } catch (err) {
      handleApiFailure(err, 'Could not update user role.', setErrorBanner, true)
    } finally {
      setMutatingUserId(null)
    }
  }

  const counts = { cases: casesData?.totalItems, reports: reportsData?.totalItems, users: undefined }
  const activeKey = activeTab + { cases: casesKey, reports: reportsKey, users: usersKey }[activeTab]
  const activeError = loadError?.key === activeKey ? loadError.message : null
  const icon = (section: typeof sections[number]) => section.icon === 'flag'
    ? <NexusIcon name="flag" />
    : section.id === 'cases' ? <NexusIcon name="shield" /> : <FlowIcon name={section.icon} />

  return (
    <AppShell title="Moderation workspace" hidePageHeading>
      <div className="nexus nexus-console">
        <header className="nexus-header">
          <div>
            <p className="nexus-eyebrow">Administration</p>
            <h1>Moderation workspace<span>.</span></h1>
            <p>Review safety cases, reports and student accounts.</p>
          </div>
          <Link to="/dashboard" className="btn btn--secondary"><NexusIcon name="grid" /> Workspace overview</Link>
        </header>
        {successBanner && (
          <StatusBanner kind="success" confirmed>
            <p>{successBanner.message}</p>
          </StatusBanner>
        )}
        {!selectedReport && resolveError && <StatusBanner kind="danger"><p>{resolveError}</p></StatusBanner>}
        {errorBanner && (
          <StatusBanner kind="danger">
            <p>{errorBanner}</p>
          </StatusBanner>
        )}

        <div className="nexus-layout">
          <nav className="nexus-rail nexus-glass" aria-label="Workspace sections">
            <p className="nexus-rail-heading">Workspace</p>
            {sections.map((section) => (
              <button key={section.id} type="button" aria-current={activeTab === section.id ? 'page' : undefined}
                className="btn btn--ghost" onClick={() => switchTab(section.id)}>
                {icon(section)} <span>{section.label}</span>
                {counts[section.id] !== undefined && <span className="nexus-count">{counts[section.id]}</span>}
              </button>
            ))}
            <div className="nexus-identity">
              <NexusIcon name="grid" />
              <div><strong>Command Nexus</strong><p>Moderation, reports and user management.</p></div>
            </div>
          </nav>
          <div className="nexus-workspace nexus-glass">
            {activeError && (
              <div className="nexus-load-error">
                <StatusBanner kind="danger"><p>{activeError}</p></StatusBanner>
                <Button kind="secondary" onClick={() => { setLoadError(null); setLoadAttempt((value) => value + 1) }}>Retry</Button>
              </div>
            )}
            {!activeError && activeTab === 'cases' && (
              <section className="nexus-section" aria-label="Moderation cases">
                <div className="nexus-toolbar">
                  <h2 className="nexus-heading"><NexusIcon name="shield" /> Moderation cases</h2>
                  <div className="btn-row">
                    <Button
                      type="button"
                      aria-pressed={caseStatus === 'OPEN'}
                      kind={caseStatus === 'OPEN' ? 'primary' : 'secondary'}
                      size="sm"
                      onClick={() => { setCaseStatus('OPEN'); setCasePage(0) }}
                    >
                      Open
                    </Button>
                    <Button
                      type="button"
                      aria-pressed={caseStatus === 'RESOLVED'}
                      kind={caseStatus === 'RESOLVED' ? 'primary' : 'secondary'}
                      size="sm"
                      onClick={() => { setCaseStatus('RESOLVED'); setCasePage(0) }}
                    >
                      Resolved
                    </Button>
                  </div>
                </div>

                {casesLoading ? (
                  <div role="status" aria-label="Loading"><SkeletonCard /></div>
                ) : !casesData || casesData.items.length === 0 ? (
                  <EmptyState
                    title={`No ${caseStatus.toLowerCase()} moderation cases`}
                    description="Cases created automatically by threshold rules or resolved from reports appear here."
                  />
                ) : (
                  <>
                    <div className="table-scroll" role="region" aria-label="Moderation cases table" tabIndex={0}>
                      <table className="admin-table">
                        <thead>
                          <tr>
                            <th scope="col">Case</th>
                            <th scope="col">Reported student</th>
                            <th scope="col">Account status</th>
                            <th scope="col">Resolution</th>
                            <th scope="col">Created</th>
                            <th scope="col">Actions</th>
                          </tr>
                        </thead>
                        <tbody>
                          {casesData.items.map((item) => (
                            <tr key={item.id}>
                              <td>#{item.id} <span className={statusBadgeClass(item.caseStatus)}>{item.caseStatus}</span></td>
                              <td>
                                <div className="field-label">{item.reportedName || 'Unknown'}</div>
                                <div className="app-caption">{item.reportedEmail || `User #${item.reportedUserId}`}</div>
                              </td>
                              <td>
                                <span className={statusBadgeClass(item.userStatus)}>
                                  {item.userStatus === 'TEMP_BLOCKED' ? 'Temporarily blocked' : item.userStatus}
                                </span>
                                {item.userStatus === 'TEMP_BLOCKED' && <div className="app-caption">{manualRestoration}</div>}
                              </td>
                              <td>
                                <div>{item.action || 'Pending'}</div>
                                {item.resolutionNote && <div className="app-caption">{item.resolutionNote}</div>}
                              </td>
                              <td>{formatDateTime(item.createdAt)}</td>
                              <td>
                                <Button
                                  type="button"
                                  kind="secondary"
                                  size="sm"
                                  onClick={() => void openUserInspector(item.reportedUserId)}
                                >
                                  Inspect user
                                </Button>
                              </td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>

                    {casesData.totalPages > 1 && (
                      <div className="nexus-pagination">
                        <Button
                          type="button"
                          kind="secondary"
                          size="sm"
                          disabled={casePage <= 0}
                          onClick={() => setCasePage((p) => Math.max(0, p - 1))}
                        >
                          Previous
                        </Button>
                        <span className="app-caption">
                          Page {casesData.page + 1} of {casesData.totalPages} ({casesData.totalItems} total)
                        </span>
                        <Button
                          type="button"
                          kind="secondary"
                          size="sm"
                          disabled={casePage + 1 >= casesData.totalPages}
                          onClick={() => setCasePage((p) => p + 1)}
                        >
                          Next
                        </Button>
                      </div>
                    )}
                  </>
                )}
              </section>
            )}

            {!activeError && activeTab === 'reports' && (
              <section className="nexus-section" aria-label="Student reports">
                <h2 className="nexus-heading"><NexusIcon name="flag" /> Reports</h2>
                <form
                  className="nexus-toolbar"
                  onSubmit={(event) => {
                    event.preventDefault()
                    setReportQuery(reportQueryInput.trim())
                    setReportPage(0)
                  }}
                >
                  <div className="btn-row">
                    <Button
                      type="button"
                      aria-pressed={reportStatus === 'OPEN'}
                      kind={reportStatus === 'OPEN' ? 'primary' : 'secondary'}
                      size="sm"
                      onClick={() => { setReportStatus('OPEN'); setReportPage(0) }}
                    >
                      Open
                    </Button>
                    <Button
                      type="button"
                      aria-pressed={reportStatus === 'RESOLVED'}
                      kind={reportStatus === 'RESOLVED' ? 'primary' : 'secondary'}
                      size="sm"
                      onClick={() => { setReportStatus('RESOLVED'); setReportPage(0) }}
                    >
                      Resolved
                    </Button>
                  </div>
                  <div className="btn-row">
                    <input
                      aria-label="Search reports"
                      className="input"

                      placeholder="Search reason/details"
                      value={reportQueryInput}
                      onChange={(event) => setReportQueryInput(event.target.value)}
                    />
                    <Button type="submit" kind="secondary" size="sm">Filter</Button>
                  </div>
                </form>

                {reportsLoading ? (
                  <div role="status" aria-label="Loading"><SkeletonCard /></div>
                ) : !reportsData || reportsData.items.length === 0 ? (
                  <EmptyState
                    title={`No ${reportStatus.toLowerCase()} reports`}
                    description="Student safety reports matching your filter will appear here."
                  />
                ) : (
                  <>
                    <div className="table-scroll" role="region" aria-label="Reports table" tabIndex={0}>
                      <table className="admin-table">
                        <thead>
                          <tr>
                            <th scope="col">ID</th>
                            <th scope="col">Reported account</th>
                            <th scope="col">Reporter</th>
                            <th scope="col">Reason</th>
                            <th scope="col">Submitted</th>
                            <th scope="col">Action</th>
                          </tr>
                        </thead>
                        <tbody>
                          {reportsData.items.map((rep) => (
                            <tr key={rep.id}>
                              <td>#{rep.id} <span className={statusBadgeClass(rep.status)}>{rep.status}</span></td>
                              <td>{rep.reportedEmail || `User #${rep.reportedUserId}`}</td>
                              <td>{rep.reporterEmail || `User #${rep.reporterUserId}`}</td>
                              <td>
                                <div className="field-label">{rep.reason}</div>
                                {rep.details && <div className="app-caption">{rep.details}</div>}
                              </td>
                              <td>{formatDateTime(rep.createdAt)}</td>
                              <td>
                                {rep.status === 'OPEN' ? (
                                  <Button
                                    type="button"
                                    size="sm"
                                    disabled={resolving}
                                    onClick={() => {
                                      setSelectedReport(rep)
                                      setResolveError(null)
                                      setResolveAction('NO_ACTION')
                                      setResolveNote('')
                                    }}
                                  >
                                    Resolve
                                  </Button>
                                ) : (
                                  <span className="app-caption">{formatDateTime(rep.resolvedAt)}</span>
                                )}
                              </td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>

                    {reportsData.totalPages > 1 && (
                      <div className="nexus-pagination">
                        <Button
                          type="button"
                          kind="secondary"
                          size="sm"
                          disabled={reportPage <= 0}
                          onClick={() => setReportPage((p) => Math.max(0, p - 1))}
                        >
                          Previous
                        </Button>
                        <span className="app-caption">
                          Page {reportsData.page + 1} of {reportsData.totalPages} ({reportsData.totalItems} total)
                        </span>
                        <Button
                          type="button"
                          kind="secondary"
                          size="sm"
                          disabled={reportPage + 1 >= reportsData.totalPages}
                          onClick={() => setReportPage((p) => p + 1)}
                        >
                          Next
                        </Button>
                      </div>
                    )}
                  </>
                )}
              </section>
            )}

            {!activeError && activeTab === 'users' && (
              <section className="nexus-section" aria-label="User management">
                <h2 className="nexus-heading"><FlowIcon name="people" /> Users</h2>
                {isMainAdmin && <p className="app-caption">Grant administrator membership to an active verified LOCAL account. Staff access begins after supervised passkey verification.</p>}
                <form
                  className="btn-row"
                  onSubmit={(event) => {
                    event.preventDefault()
                    setUserPage(0)
                    setUserQuery(userQueryInput.trim())
                  }}
                >
                  <input
                    aria-label="Search users"
                    className="input"
                    placeholder="Search name or email"
                    value={userQueryInput}
                    onChange={(event) => setUserQueryInput(event.target.value)}
                  />
                  <select
                    aria-label="Filter by status"
                    className="select"
                    value={userStatusFilter}
                    onChange={(event) => {
                      setUserPage(0)
                      setUserStatusFilter(event.target.value)
                    }}
                  >
                    <option value="">All non-deleted</option>
                    <option value="ACTIVE">Active</option>
                    <option value="TEMP_BLOCKED">Temporarily blocked</option>
                    <option value="BANNED">Banned</option>
                    <option value="DELETED">Deleted</option>
                  </select>
                  <select
                    aria-label="Filter by role"
                    className="select"
                    value={userRoleFilter}
                    onChange={(event) => {
                      setUserPage(0)
                      setUserRoleFilter(event.target.value)
                    }}
                  >
                    <option value="">All roles</option>
                  <option value="MAIN_ADMIN">MAIN_ADMIN</option>
                    <option value="STUDENT">STUDENT</option>
                    <option value="ADMIN">ADMIN</option>
                  </select>
                  <Button type="submit" kind="secondary" size="sm">Apply</Button>
                </form>

                {usersLoading ? (
                  <div role="status" aria-label="Loading"><SkeletonCard /></div>
                ) : usersList.length === 0 ? (
                  <EmptyState
                    title={usersData?.items.length ? 'No visible accounts on this page' : 'No matching accounts'}
                    description={usersData?.items.length ? 'Select Deleted to inspect closed accounts.' : 'Try clearing search or filter criteria.'}
                  />
                ) : (
                  <div className="table-scroll" role="region" aria-label="Users table" tabIndex={0}>
                    <table className="admin-table">
                      <thead>
                        <tr>
                          <th scope="col">Account</th>
                          <th scope="col">Provider</th>
                          <th scope="col">Stored role</th>
                          <th scope="col">Status</th>
                          <th scope="col">Actions</th>
                        </tr>
                      </thead>
                      <tbody>
                        {usersList.map((account) => {
                          const isSelf = account.id === userId
                          const busy = mutatingUserId !== null
                          const deleted = account.status === 'DELETED'
                          const restriction = membershipRestriction(account)
                          return (
                            <tr key={account.id}>
                              <td>
                                <div className="field-label">{account.name}</div>
                                <div className="app-caption">{account.email ? `${account.email} (#${account.id})` : `#${account.id}`}</div>
                              </td>
                              <td><span className="badge">{account.authProvider ?? '—'}</span></td>
                              <td>
                                {isMainAdmin && !isSelf && !deleted && account.role !== 'MAIN_ADMIN' ? (
                                  <select
                                    aria-label={`Role for ${account.email ?? `account #${account.id}`}`}
                                    aria-describedby={restriction ? `membership-restriction-${account.id}` : undefined}
                                    className="select"
                                    disabled={busy || (account.role === 'STUDENT' && !account.meetsAdminMembershipRequirements)}
                                    value={account.role}
                                    onChange={(event) => void handleRoleChange(account, event.target.value === 'ADMIN' ? 'ADMIN' : 'STUDENT')}
                                  >
                                    <option value="STUDENT">STUDENT</option>
                                    <option value="ADMIN" disabled={!account.meetsAdminMembershipRequirements}>ADMIN</option>
                                  </select>
                                ) : <span>{account.role}</span>}
                                {restriction && <div id={`membership-restriction-${account.id}`} className="app-caption">{restriction}</div>}
                                {account.role !== 'STUDENT' && <div className="app-caption">{adminAccessLabel(account.eligibleForAdminAccess)}</div>}
                              </td>
                              <td>
                                {deleted ? (
                                  <span className={statusBadgeClass(account.status)}>Deleted</span>
                                ) : (
                                  <select
                                    aria-label={`Status for ${account.email}`}
                                    className="select"
                                    disabled={busy || isSelf || account.role === 'MAIN_ADMIN' || (!isMainAdmin && account.role === 'ADMIN')}
                                    value={account.status}
                                    onChange={(event) => {
                                      const nextStatus = event.target.value as AdminUserStatus
                                      if (nextStatus === 'TEMP_BLOCKED') setTemporaryRestriction(account)
                                      else void handleStatusChange(account, nextStatus)
                                    }}
                                  >
                                    <option value="ACTIVE">Active</option>
                                    <option value="TEMP_BLOCKED">Temporarily blocked</option>
                                    <option value="BANNED">Banned</option>
                                  </select>
                                )}
                                {account.status === 'TEMP_BLOCKED' && <div className="app-caption">{manualRestoration}</div>}
                              </td>
                              <td>
                                <Button
                                  type="button"
                                  kind="secondary"
                                  size="sm"
                                  onClick={() => void openUserInspector(account.id)}
                                >
                                  Details
                                </Button>
                              </td>
                            </tr>
                          )
                        })}
                      </tbody>
                    </table>
                  </div>
                )}
                {usersData && (usersData.totalPages > 1 || userPage > 0) && (
                  <div className="btn-row" aria-label="User directory pagination">
                    <Button kind="secondary" size="sm" disabled={userPage === 0}
                      onClick={() => setUserPage(page => page - 1)}>Previous</Button>
                    <span className="app-caption">Page {userPage + 1}{userStatusFilter && ` (${usersData.totalItems} total)`}</span>
                    <Button kind="secondary" size="sm" disabled={userPage + 1 >= usersData.totalPages}
                      onClick={() => setUserPage(page => page + 1)}>Next</Button>
                  </div>
                )}
              </section>
            )}
          </div>
        </div>

        <ModalDialog
          open={selectedReport !== null}
          title={selectedReport ? `Resolve report #${selectedReport.id}` : 'Resolve report'}
          onClose={() => setSelectedReport(null)}
        >
          {selectedReport && (
            <form className="app-stack-sm" onSubmit={(event) => void handleResolveSubmit(event)}>
              <p className="app-muted">
                Reported account: <strong>{selectedReport.reportedEmail || `User #${selectedReport.reportedUserId}`}</strong>
              </p>
              <div className="app-card app-card--muted" style={{ padding: '0.75rem' }}>
                <div className="field-label">{selectedReport.reason}</div>
                {selectedReport.details && <p className="app-muted">{selectedReport.details}</p>}
              </div>

              <Field label="Moderation action" htmlFor="resolve-action">
                <select
                  id="resolve-action"
                  className="select"
                  value={resolveAction}
                  onChange={(event) => setResolveAction(event.target.value as AdminResolveAction)}
                >
                  <option value="NO_ACTION">NO_ACTION (Dismiss report)</option>
                  {selectedReport.reportedUserId !== userId && selectedReport.reportedRole !== 'MAIN_ADMIN'
                    && (isMainAdmin || selectedReport.reportedRole !== 'ADMIN') && (
                    <>
                      <option value="TEMP_BLOCK">TEMP_BLOCK (Temporarily block account)</option>
                      <option value="BAN">BAN (Ban account)</option>
                      <option value="UNBLOCK">UNBLOCK (Restore to ACTIVE)</option>
                    </>
                  )}
                </select>
              </Field>

              <p className="nexus-consequence">{resolutionDescriptions[resolveAction]}</p>
              {resolveError && <StatusBanner kind="danger"><p>{resolveError}</p></StatusBanner>}

              <Field
                label="Resolution note (optional)"
                htmlFor="resolve-note"
                rightLabel={<span className="app-caption">{resolveNote.length}/1000</span>}
              >
                <textarea
                  id="resolve-note"
                  className="textarea"
                  maxLength={1000}
                  placeholder="Document reasoning for audit history."
                  value={resolveNote}
                  onChange={(event) => setResolveNote(event.target.value)}
                />
              </Field>

              <div className="btn-row" style={{ justifyContent: 'flex-end', marginTop: '0.4rem' }}>
                <Button type="button" kind="secondary" size="sm" onClick={() => setSelectedReport(null)} disabled={resolving}>
                  Cancel
                </Button>
                <Button type="submit" size="sm" loading={resolving}>
                  {resolving ? 'Saving...' : 'Confirm resolution'}
                </Button>
              </div>
            </form>
          )}
        </ModalDialog>

        <ModalDialog
          open={inspectedUser !== null || inspectLoading}
          title={inspectedUser ? `User #${inspectedUser.id} — ${inspectedUser.name}` : 'Account details'}
          onClose={closeInspector}
        >
          {inspectLoading ? (
            <div role="status" aria-label="Loading"><SkeletonCard /></div>
          ) : inspectedUser && (
            <div className="app-stack-sm">
              {errorBanner && <StatusBanner kind="danger"><p>{errorBanner}</p></StatusBanner>}
              <p className="app-muted">Email: {inspectedUser.email ?? '—'}</p>
              <p className="app-muted">Provider: {inspectedUser.authProvider ?? '—'}</p>
              <p className="app-muted">Stored role: {inspectedUser.role} · Status: {userStatusLabel(inspectedUser.status)}</p>
              {inspectedUser.status === 'DELETED' ? (
                <p className="app-caption">Deleted accounts are read-only.</p>
              ) : (
                <p className="app-caption">{membershipRestriction(inspectedUser) ?? adminAccessLabel(inspectedUser.eligibleForAdminAccess)}</p>
              )}
              {inspectedUser.status === 'TEMP_BLOCKED' && <p className="app-muted">{manualRestoration}</p>}
              <p className="app-caption">Created: {formatDateTime(inspectedUser.createdAt)}</p>
              <p className="app-caption">Last active: {formatDateTime(inspectedUser.lastActiveAt)}</p>

              {inspectedUser.id !== userId && inspectedUser.status !== 'DELETED' && (
                <div className="btn-row" style={{ marginTop: '0.5rem' }}>
                  <Button
                    type="button"
                    kind="secondary"
                    size="sm"
                    disabled={mutatingUserId !== null || inspectedUser.status === 'ACTIVE'}
                    onClick={() => void handleStatusChange(inspectedUser, 'ACTIVE')}
                  >
                    Restore ACTIVE
                  </Button>
                  <Button
                    type="button"
                    kind="danger"
                    size="sm"
                    disabled={mutatingUserId !== null || inspectedUser.status === 'TEMP_BLOCKED'}
                    onClick={() => setTemporaryRestriction(inspectedUser)}
                  >
                    Temp block
                  </Button>
                </div>
              )}
            </div>
          )}
        </ModalDialog>

        <ModalDialog open={temporaryRestriction !== null} title="Temporarily block account" onClose={() => setTemporaryRestriction(null)}>
          {temporaryRestriction && (
            <div className="app-stack-sm">
              <p>Temporarily block {temporaryRestriction.name}? {manualRestoration}</p>
              <div className="btn-row">
                <Button type="button" kind="secondary" size="sm" onClick={() => setTemporaryRestriction(null)}>Cancel</Button>
                <Button type="button" kind="danger" size="sm" onClick={() => {
                  void handleStatusChange(temporaryRestriction, 'TEMP_BLOCKED')
                  setTemporaryRestriction(null)
                }}>Confirm temporary block</Button>
              </div>
            </div>
          )}
        </ModalDialog>
      </div>
    </AppShell>
  )
}
