import { useCallback, useEffect, useState, type FormEvent } from 'react'
import { Link, useNavigate, useSearchParams } from 'react-router'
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

type AdminTab = 'cases' | 'reports' | 'users'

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

export function AdminPage() {
  const session = useSession()
  const navigate = useNavigate()
  const [searchParams, setSearchParams] = useSearchParams()

  const user = session.status === 'authenticated' ? session.user : null
  const isApprovedAdmin = Boolean(user?.approvedAdmin)

  const rawTab = searchParams.get('tab')
  const activeTab: AdminTab = rawTab === 'reports' || rawTab === 'users' ? rawTab : 'cases'

  // Shared banners
  const [errorBanner, setErrorBanner] = useState<string | null>(null)
  const [successBanner, setSuccessBanner] = useState<string | null>(null)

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
  const [userRoleFilter, setUserRoleFilter] = useState('')
  const [usersState, setUsersState] = useState<{
    key: string
    items: AdminUserItem[]
  } | null>(null)

  const casesKey = `${caseStatus}:${casePage}`
  const reportsKey = `${reportStatus}:${reportQuery}:${reportPage}`
  const usersKey = `${userQuery}:${userStatusFilter}:${userRoleFilter}`

  // Inspect / Resolve modals
  const [selectedReport, setSelectedReport] = useState<AdminReportItem | null>(null)
  const [resolveAction, setResolveAction] = useState<AdminResolveAction>('NO_ACTION')
  const [resolveNote, setResolveNote] = useState('')
  const [resolving, setResolving] = useState(false)

  const [inspectedUser, setInspectedUser] = useState<AdminUserItem | null>(null)
  const [inspectLoading, setInspectLoading] = useState(false)
  const [mutatingUserId, setMutatingUserId] = useState<number | null>(null)

  const handleApiFailure = useCallback((err: unknown, fallback: string) => {
    if (err instanceof DOMException && err.name === 'AbortError') return
    if (err instanceof ApiError && err.status === 401) {
      navigate('/signin?next=%2Fadmin', { replace: true })
      return
    }
    setErrorBanner(err instanceof Error ? err.message : fallback)
  }, [navigate])

  const loadCases = useCallback(async (signal?: AbortSignal) => {
    if (!isApprovedAdmin) return
    try {
      const res = await api.adminCases({ status: caseStatus, page: casePage, size: 15 }, signal)
      if (!signal?.aborted) setCasesState({ key: casesKey, data: res })
    } catch (err) {
      handleApiFailure(err, 'Could not load moderation cases.')
    }
  }, [isApprovedAdmin, caseStatus, casePage, casesKey, handleApiFailure])

  const loadReports = useCallback(async (signal?: AbortSignal) => {
    if (!isApprovedAdmin) return
    try {
      const res = await api.adminReports(
        { status: reportStatus, query: reportQuery || undefined, page: reportPage, size: 15 },
        signal,
      )
      if (!signal?.aborted) setReportsState({ key: reportsKey, data: res })
    } catch (err) {
      handleApiFailure(err, 'Could not load reports.')
    }
  }, [isApprovedAdmin, reportStatus, reportQuery, reportPage, reportsKey, handleApiFailure])

  useEffect(() => {
    if (!isApprovedAdmin) return
    const controller = new AbortController()
    if (activeTab === 'cases') {
      api.adminCases({ status: caseStatus, page: casePage, size: 15 }, controller.signal).then(
        (res) => { if (!controller.signal.aborted) setCasesState({ key: casesKey, data: res }) },
        (err) => handleApiFailure(err, 'Could not load moderation cases.'),
      )
    } else if (activeTab === 'reports') {
      api.adminReports(
        { status: reportStatus, query: reportQuery || undefined, page: reportPage, size: 15 },
        controller.signal,
      ).then(
        (res) => { if (!controller.signal.aborted) setReportsState({ key: reportsKey, data: res }) },
        (err) => handleApiFailure(err, 'Could not load reports.'),
      )
    } else {
      api.adminUsers(
        {
          query: userQuery || undefined,
          status: userStatusFilter || undefined,
          role: userRoleFilter || undefined,
        },
        controller.signal,
      ).then(
        (res) => { if (!controller.signal.aborted) setUsersState({ key: usersKey, items: res.items }) },
        (err) => handleApiFailure(err, 'Could not load user directory.'),
      )
    }
    return () => controller.abort()
  }, [
    isApprovedAdmin,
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
    usersKey,
    handleApiFailure,
  ])

  const casesLoading = activeTab === 'cases' && casesState?.key !== casesKey
  const casesData = casesState?.key === casesKey ? casesState.data : null
  const reportsLoading = activeTab === 'reports' && reportsState?.key !== reportsKey
  const reportsData = reportsState?.key === reportsKey ? reportsState.data : null
  const usersLoading = activeTab === 'users' && usersState?.key !== usersKey
  const usersList = usersState?.key === usersKey ? usersState.items : []

  function switchTab(tab: AdminTab) {
    setErrorBanner(null)
    setSuccessBanner(null)
    const next = new URLSearchParams()
    if (tab !== 'cases') next.set('tab', tab)
    setSearchParams(next)
  }

  async function openUserInspector(userId: number) {
    setInspectLoading(true)
    setErrorBanner(null)
    try {
      const item = await api.adminUser(userId)
      setInspectedUser(item)
    } catch (err) {
      handleApiFailure(err, 'Could not fetch user details.')
    } finally {
      setInspectLoading(false)
    }
  }

  async function handleResolveSubmit(event: FormEvent) {
    event.preventDefault()
    if (!selectedReport || resolving) return
    if (resolveNote.trim().length > 1000) {
      setErrorBanner('Resolution note must be 1,000 characters or fewer.')
      return
    }
    setResolving(true)
    setErrorBanner(null)
    setSuccessBanner(null)
    try {
      await api.adminResolveReport(selectedReport.id, {
        action: resolveAction,
        note: resolveNote.trim() || undefined,
      })
      setSuccessBanner(`Report #${selectedReport.id} resolved (${resolveAction}).`)
      setSelectedReport(null)
      setResolveNote('')
      setResolveAction('NO_ACTION')
      await Promise.all([loadReports(), loadCases()])
    } catch (err) {
      handleApiFailure(err, 'Failed to resolve report.')
    } finally {
      setResolving(false)
    }
  }

  async function handleStatusChange(target: AdminUserItem, nextStatus: AdminUserStatus) {
    if (mutatingUserId === target.id) return
    setMutatingUserId(target.id)
    setErrorBanner(null)
    setSuccessBanner(null)
    try {
      await api.adminUpdateUserStatus(target.id, nextStatus)
      setSuccessBanner(`Updated ${target.email} status to ${nextStatus}.`)
      setUsersState((prev) => prev
        ? { ...prev, items: prev.items.map((u) => (u.id === target.id ? { ...u, status: nextStatus } : u)) }
        : prev)
      if (inspectedUser?.id === target.id) {
        setInspectedUser({ ...inspectedUser, status: nextStatus })
      }
      if (activeTab === 'cases') void loadCases()
    } catch (err) {
      handleApiFailure(err, 'Could not update user status.')
    } finally {
      setMutatingUserId(null)
    }
  }

  async function handleRoleChange(target: AdminUserItem, nextRole: AdminUserRole) {
    if (mutatingUserId === target.id) return
    setMutatingUserId(target.id)
    setErrorBanner(null)
    setSuccessBanner(null)
    try {
      await api.adminUpdateUserRole(target.id, nextRole)
      setSuccessBanner(`Updated ${target.email} role to ${nextRole}.`)
      setUsersState((prev) => prev
        ? { ...prev, items: prev.items.map((u) => (u.id === target.id ? { ...u, role: nextRole } : u)) }
        : prev)
      if (inspectedUser?.id === target.id) {
        setInspectedUser({ ...inspectedUser, role: nextRole })
      }
    } catch (err) {
      handleApiFailure(err, 'Could not update user role.')
    } finally {
      setMutatingUserId(null)
    }
  }

  if (!isApprovedAdmin) {
    return (
      <AppShell
        eyebrow="Restricted"
        title="Administrator access required"
        subtitle="Only approved local administrators can view moderation tools or user accounts."
        actions={<Link to="/dashboard" className="btn btn--primary btn--sm">Back to Dashboard</Link>}
      >
        <StatusBanner kind="danger" title="403 — Forbidden">
          <p>
            Your account does not have approved administrator clearance on this environment. Server authorization enforces the same restriction across all administration APIs.
          </p>
        </StatusBanner>
      </AppShell>
    )
  }

  return (
    <AppShell
      eyebrow="Administration"
      title="Moderation & user administration"
      subtitle="Review safety cases, resolve student reports, and manage account status or roles."
      actions={
        <Link to="/dashboard" className="btn btn--secondary btn--sm">Workspace overview</Link>
      }
    >
      <div className="app-stack">
        {successBanner && (
          <StatusBanner kind="success">
            <p>{successBanner}</p>
          </StatusBanner>
        )}
        {errorBanner && (
          <StatusBanner kind="danger">
            <p>{errorBanner}</p>
          </StatusBanner>
        )}

        <div className="admin-tabs" role="tablist" aria-label="Administration sections">
          <button
            type="button"
            role="tab"
            aria-selected={activeTab === 'cases'}
            className={activeTab === 'cases' ? 'btn btn--primary btn--sm' : 'btn btn--secondary btn--sm'}
            onClick={() => switchTab('cases')}
          >
            Moderation cases {casesData ? `(${casesData.totalItems})` : ''}
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={activeTab === 'reports'}
            className={activeTab === 'reports' ? 'btn btn--primary btn--sm' : 'btn btn--secondary btn--sm'}
            onClick={() => switchTab('reports')}
          >
            Reports {reportsData ? `(${reportsData.totalItems})` : ''}
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={activeTab === 'users'}
            className={activeTab === 'users' ? 'btn btn--primary btn--sm' : 'btn btn--secondary btn--sm'}
            onClick={() => switchTab('users')}
          >
            Users
          </button>
        </div>

        {activeTab === 'cases' && (
          <section className="app-card app-stack-sm" aria-label="Moderation cases">
            <div className="app-page-head" style={{ marginBottom: 0 }}>
              <h2 className="app-h2">Moderation cases</h2>
              <div className="btn-row">
                <Button
                  type="button"
                  kind={caseStatus === 'OPEN' ? 'primary' : 'secondary'}
                  size="sm"
                  onClick={() => { setCaseStatus('OPEN'); setCasePage(0) }}
                >
                  Open
                </Button>
                <Button
                  type="button"
                  kind={caseStatus === 'RESOLVED' ? 'primary' : 'secondary'}
                  size="sm"
                  onClick={() => { setCaseStatus('RESOLVED'); setCasePage(0) }}
                >
                  Resolved
                </Button>
              </div>
            </div>

            {casesLoading ? (
              <SkeletonCard />
            ) : !casesData || casesData.items.length === 0 ? (
              <EmptyState
                title={`No ${caseStatus.toLowerCase()} moderation cases`}
                description="Cases created automatically by threshold rules or resolved from reports appear here."
              />
            ) : (
              <>
                <div className="table-scroll">
                  <table className="admin-table">
                    <thead>
                      <tr>
                        <th>Case</th>
                        <th>Reported student</th>
                        <th>Account status</th>
                        <th>Resolution</th>
                        <th>Created</th>
                        <th>Actions</th>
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
                          <td><span className={statusBadgeClass(item.userStatus)}>{item.userStatus}</span></td>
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
                  <div className="btn-row" style={{ justifyContent: 'space-between' }}>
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

        {activeTab === 'reports' && (
          <section className="app-card app-stack-sm" aria-label="Student reports">
            <form
              className="btn-row"
              style={{ justifyContent: 'space-between' }}
              onSubmit={(event) => {
                event.preventDefault()
                setReportQuery(reportQueryInput.trim())
                setReportPage(0)
              }}
            >
              <div className="btn-row">
                <Button
                  type="button"
                  kind={reportStatus === 'OPEN' ? 'primary' : 'secondary'}
                  size="sm"
                  onClick={() => { setReportStatus('OPEN'); setReportPage(0) }}
                >
                  Open
                </Button>
                <Button
                  type="button"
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
                  style={{ width: '210px' }}
                  placeholder="Search reason/details"
                  value={reportQueryInput}
                  onChange={(event) => setReportQueryInput(event.target.value)}
                />
                <Button type="submit" kind="secondary" size="sm">Filter</Button>
              </div>
            </form>

            {reportsLoading ? (
              <SkeletonCard />
            ) : !reportsData || reportsData.items.length === 0 ? (
              <EmptyState
                title={`No ${reportStatus.toLowerCase()} reports`}
                description="Student safety reports matching your filter will appear here."
              />
            ) : (
              <>
                <div className="table-scroll">
                  <table className="admin-table">
                    <thead>
                      <tr>
                        <th>ID</th>
                        <th>Reported</th>
                        <th>Reporter</th>
                        <th>Reason</th>
                        <th>Submitted</th>
                        <th>Action</th>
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
                                onClick={() => {
                                  setSelectedReport(rep)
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
                  <div className="btn-row" style={{ justifyContent: 'space-between' }}>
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

        {activeTab === 'users' && (
          <section className="app-card app-stack-sm" aria-label="User management">
            <form
              className="btn-row"
              onSubmit={(event) => {
                event.preventDefault()
                setUserQuery(userQueryInput.trim())
              }}
            >
              <input
                aria-label="Search users"
                className="input"
                style={{ width: '220px' }}
                placeholder="Search name or email"
                value={userQueryInput}
                onChange={(event) => setUserQueryInput(event.target.value)}
              />
              <select
                aria-label="Filter by status"
                className="select"
                style={{ width: '160px' }}
                value={userStatusFilter}
                onChange={(event) => setUserStatusFilter(event.target.value)}
              >
                <option value="">All statuses</option>
                <option value="ACTIVE">ACTIVE</option>
                <option value="TEMP_BLOCKED">TEMP_BLOCKED</option>
                <option value="BANNED">BANNED</option>
              </select>
              <select
                aria-label="Filter by role"
                className="select"
                style={{ width: '140px' }}
                value={userRoleFilter}
                onChange={(event) => setUserRoleFilter(event.target.value)}
              >
                <option value="">All roles</option>
                <option value="STUDENT">STUDENT</option>
                <option value="ADMIN">ADMIN</option>
              </select>
              <Button type="submit" kind="secondary" size="sm">Apply</Button>
            </form>

            {usersLoading ? (
              <SkeletonCard />
            ) : usersList.length === 0 ? (
              <EmptyState
                title="No matching accounts"
                description="Try clearing search or filter criteria."
              />
            ) : (
              <div className="table-scroll">
                <table className="admin-table">
                  <thead>
                    <tr>
                      <th>Account</th>
                      <th>Provider</th>
                      <th>Role</th>
                      <th>Status</th>
                      <th>Actions</th>
                    </tr>
                  </thead>
                  <tbody>
                    {usersList.map((account) => {
                      const isSelf = account.id === user?.userId
                      const busy = mutatingUserId === account.id
                      return (
                        <tr key={account.id}>
                          <td>
                            <div className="field-label">{account.name}</div>
                            <div className="app-caption">{account.email} (#{account.id})</div>
                          </td>
                          <td><span className="badge">{account.authProvider}</span></td>
                          <td>
                            <select
                              aria-label={`Role for ${account.email}`}
                              className="select"
                              style={{ width: '120px', minHeight: '36px' }}
                              disabled={busy || isSelf}
                              value={account.role}
                              onChange={(event) => void handleRoleChange(account, event.target.value as AdminUserRole)}
                            >
                              <option value="STUDENT">STUDENT</option>
                              <option value="ADMIN">ADMIN</option>
                            </select>
                          </td>
                          <td>
                            <select
                              aria-label={`Status for ${account.email}`}
                              className="select"
                              style={{ width: '148px', minHeight: '36px' }}
                              disabled={busy || isSelf}
                              value={account.status}
                              onChange={(event) => void handleStatusChange(account, event.target.value as AdminUserStatus)}
                            >
                              <option value="ACTIVE">ACTIVE</option>
                              <option value="TEMP_BLOCKED">TEMP_BLOCKED</option>
                              <option value="BANNED">BANNED</option>
                            </select>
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
          </section>
        )}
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
                <option value="TEMP_BLOCK">TEMP_BLOCK (Temporarily block account)</option>
                <option value="BAN">BAN (Ban account)</option>
                <option value="UNBLOCK">UNBLOCK (Restore to ACTIVE)</option>
              </select>
            </Field>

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
        onClose={() => setInspectedUser(null)}
      >
        {inspectLoading ? (
          <SkeletonCard />
        ) : inspectedUser && (
          <div className="app-stack-sm">
            <p className="app-muted">Email: {inspectedUser.email}</p>
            <p className="app-muted">Provider: {inspectedUser.authProvider}</p>
            <p className="app-muted">Role: {inspectedUser.role} · Status: {inspectedUser.status}</p>
            <p className="app-caption">Created: {formatDateTime(inspectedUser.createdAt)}</p>
            <p className="app-caption">Last active: {formatDateTime(inspectedUser.lastActiveAt)}</p>

            {inspectedUser.id !== user?.userId && (
              <div className="btn-row" style={{ marginTop: '0.5rem' }}>
                <Button
                  type="button"
                  kind="secondary"
                  size="sm"
                  disabled={mutatingUserId === inspectedUser.id || inspectedUser.status === 'ACTIVE'}
                  onClick={() => void handleStatusChange(inspectedUser, 'ACTIVE')}
                >
                  Restore ACTIVE
                </Button>
                <Button
                  type="button"
                  kind="danger"
                  size="sm"
                  disabled={mutatingUserId === inspectedUser.id || inspectedUser.status === 'TEMP_BLOCKED'}
                  onClick={() => void handleStatusChange(inspectedUser, 'TEMP_BLOCKED')}
                >
                  Temp block
                </Button>
              </div>
            )}
          </div>
        )}
      </ModalDialog>
    </AppShell>
  )
}
