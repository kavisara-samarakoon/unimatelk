import { useEffect, useState } from 'react'
import { Link } from 'react-router'
import { AppShell } from '../components/AppShell'
import { Button, StatusBanner } from '../components/ui'
import { api, notificationChanged, type NotificationItem } from '../lib/api'

const text: Record<NotificationItem['kind'], string> = {
  ROOMMATE_REQUEST: 'You received a roommate request.',
  SOCIAL_REQUEST: 'You received a social request.',
  ROOMMATE_REOPENED: 'A roommate request was sent again.',
  SOCIAL_REOPENED: 'A social request was sent again.',
  REQUEST_ACCEPTED: 'Your connection request was accepted.',
  REQUEST_DECLINED: 'Your connection request was declined.',
  REPORT_RESOLVED: 'A report you submitted was resolved.',
  ACCOUNT_RESTRICTED: 'Access to your account was restricted.',
  ACCOUNT_RESTORED: 'Access to your account was restored.',
}

type Page = Awaited<ReturnType<typeof api.notifications>>

export function NotificationsPage() {
  const [cursors, setCursors] = useState<(string | null)[]>([null])
  const cursor = cursors.at(-1) ?? null
  const [view, setView] = useState<{ cursor: string | null; page: Page | null }>()
  const [reload, setReload] = useState(0)
  const [saving, setSaving] = useState<string | null>(null)
  const [writeError, setWriteError] = useState('')
  const current = view?.cursor === cursor ? view : undefined

  useEffect(() => {
    let active: AbortController | undefined
    function refresh() {
      active?.abort()
      const controller = new AbortController()
      active = controller
      void api.notifications(cursor, controller.signal).then(page => {
        if (!controller.signal.aborted) setView({ cursor, page })
      }, () => {
        if (!controller.signal.aborted) setView({ cursor, page: null })
      })
    }
    refresh()
    window.addEventListener('focus', refresh)
    window.addEventListener(notificationChanged, refresh)
    return () => {
      active?.abort()
      window.removeEventListener('focus', refresh)
      window.removeEventListener(notificationChanged, refresh)
    }
  }, [cursor, reload])

  async function markRead(id: string) {
    setSaving(id)
    setWriteError('')
    try {
      await api.markNotificationRead(id)
      setReload(value => value + 1)
    } catch {
      setWriteError('The notification could not be marked as read.')
    } finally {
      setSaving(null)
    }
  }

  return (
    <AppShell title="Notifications" notificationUnread={view?.page?.unreadCount}>
      <section className="app-card app-stack-sm" aria-label="Notification inbox" aria-busy={current === undefined}>
        {current === undefined && <p role="status">Loading notifications…</p>}
        {current?.page === null && (
          <>
            <StatusBanner kind="danger">Notifications could not be loaded.</StatusBanner>
            <Button kind="secondary" onClick={() => setReload(n => n + 1)}>Retry</Button>
          </>
        )}
        {writeError && <StatusBanner kind="danger">{writeError}</StatusBanner>}
        {current?.page?.items.length === 0 && <p>You have no notifications on this page.</p>}
        {!!current?.page?.items.length && (
          <ul className="notification-list">
            {current.page.items.map(item => {
              const safety = item.kind === 'REPORT_RESOLVED' || item.kind.startsWith('ACCOUNT_')
              return (
                <li key={item.id} className="notification-item app-stack-sm">
                  <div className="notification-heading">
                    <strong>{text[item.kind]}</strong>
                    {!item.read && <span className="badge badge--accent">Unread</span>}
                  </div>
                  <time className="app-caption" dateTime={item.createdAt}>
                    {new Date(item.createdAt).toLocaleString()}
                  </time>
                  <div className="btn-row">
                    <Link className="btn btn--secondary btn--sm" to={safety ? '/safety' : '/requests'}>
                      {safety ? 'Open privacy & safety' : 'Open requests'}
                    </Link>
                    {!item.read && <Button kind="ghost" size="sm" disabled={saving !== null}
                      loading={saving === item.id} onClick={() => void markRead(item.id)}>Mark as read</Button>}
                  </div>
                </li>
              )
            })}
          </ul>
        )}
        <div className="btn-row">
          {cursors.length > 1 && <Button kind="secondary" size="sm"
            onClick={() => setCursors(c => c.slice(0, -1))}>Newer</Button>}
          {current?.page?.nextBefore && <Button kind="secondary" size="sm"
            onClick={() => setCursors(c => [...c, current.page!.nextBefore])}>Older</Button>}
        </div>
      </section>
    </AppShell>
  )
}
