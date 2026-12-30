import { useCallback, useEffect, useId, useLayoutEffect, useRef, useState, useSyncExternalStore, type CSSProperties, type ReactNode } from 'react'
import { AuroraReflection } from './PremiumMotion'
import { InterfaceMotionSwitch } from './InterfaceMotionSwitch'
import { Link, NavLink, useLocation } from 'react-router'
import { LogoutFeedback, useSession } from '../lib/session'
import { api, notificationChanged } from '../lib/api'
import { safeAvatarUrl } from '../lib/media'
import { useProfileDraftStore } from '../lib/profileDraft'
import { playLivingMotion } from '../motion/livingInterface'
import { ThemeToggle } from './ThemeToggle'
import { Avatar, BrandWordmark } from './ui'
import { FlowIcon } from './FlowIcon'
import '../styles/flow-shell.css'

const primary = [
  { to: '/dashboard', label: 'Home', icon: 'home' },
  { to: '/discover', label: 'Discover', icon: 'discover' },
  { to: '/friends', label: 'Connections', icon: 'people' },
  { to: '/messages', label: 'Messages', icon: 'chat' },
] as const

const account = [
  { to: '/profile', label: 'My profile' },
  { to: '/preferences', label: 'Living preferences' },
  { to: '/safety', label: 'Privacy & safety' },
] as const

export function AppShell({ title, eyebrow, subtitle, actions, compactHeader = false, mobileThreadMode = false, dashboard = false, hidePageHeading = false, notificationUnread, children }: {
  title: string
  eyebrow?: string
  subtitle?: string
  actions?: ReactNode
  compactHeader?: boolean
  mobileThreadMode?: boolean
  dashboard?: boolean
  hidePageHeading?: boolean
  notificationUnread?: number
  children: ReactNode
}) {
  const session = useSession()
  const user = session.status === 'authenticated' ? session.user : null
  const userId = user?.userId
  const profileStore = useProfileDraftStore()
  const portrait = useSyncExternalStore(profileStore.subscribe, profileStore.getPortrait)
  const avatar = user ? safeAvatarUrl(portrait === undefined ? user.picture : portrait) : null
  const { pathname, key } = useLocation()
  const path = pathname.split('/')[1] ?? ''
  const index = path === 'dashboard' ? 0 : path === 'discover' || path === 'people' ? 1
    : path === 'friends' || path === 'requests' ? 2 : path === 'messages' ? 3
      : ['profile', 'preferences', 'safety', 'admin'].includes(path) ? 4 : -1
  const [menuState, setMenuState] = useState({ key, open: false })
  const stopMenuItems = useRef<() => void>(undefined)
  const open = menuState.key === key && menuState.open
  if (menuState.key !== key) setMenuState({ key, open: false })
  const setOpen = useCallback((next: boolean) => {
    // Route links release the outgoing menu in the same activation as navigation.
    if (!next) stopMenuItems.current?.()
    setMenuState(previous => previous.key === key && previous.open === next ? previous : { key, open: next })
  }, [key])
  // Scroll padding and incoming notices live outside the shell. Measure the
  // capsule itself so text scaling and minimum touch targets can grow it.
  const header = useRef<HTMLElement>(null)
  useLayoutEffect(() => {
    const element = header.current
    if (!element) return
    const root = document.documentElement.style
    const observer = new ResizeObserver(() => {
      const height = element.getBoundingClientRect().height
      if (height > 0) root.setProperty('--flow-header-height', Math.ceil(height) + 'px')
      else root.removeProperty('--flow-header-height')
    })
    observer.observe(element, { box: 'border-box' })
    return () => {
      observer.disconnect()
      root.removeProperty('--flow-header-height')
    }
  }, [])
  const menu = useRef<HTMLDivElement>(null)
  const trigger = useRef<HTMLButtonElement>(null)
  const you = useRef<HTMLButtonElement>(null)
  const returnFocus = useRef<HTMLButtonElement | null>(null)
  const menuId = useId()
  const [noticeCount, setNoticeCount] = useState<{ owner: number; value: number }>()
  const unread = notificationUnread ?? (noticeCount?.owner === userId ? noticeCount?.value : undefined)

  useEffect(() => { document.title = `${title} — UniMateLK` }, [title])

  useEffect(() => {
    if (userId === undefined || profileStore.getPortrait() !== undefined) return
    void profileStore.loadProfile().catch(() => {})
  }, [profileStore, userId])

  useEffect(() => {
    if (userId === undefined || path === 'notifications') return
    let controller: AbortController | undefined
    function refresh() {
      if (userId === undefined) return
      controller?.abort()
      const request = new AbortController()
      controller = request
      void api.unreadNotifications(request.signal).then(result => {
        if (!request.signal.aborted) setNoticeCount({ owner: userId, value: result.unreadCount })
      }, () => {})
    }
    refresh()
    window.addEventListener('focus', refresh)
    window.addEventListener(notificationChanged, refresh)
    return () => {
      controller?.abort()
      window.removeEventListener('focus', refresh)
      window.removeEventListener(notificationChanged, refresh)
    }
  }, [userId, path])

  useEffect(() => {
    const panel = menu.current
    if (!open || !panel) return
    panel.querySelector('a')?.focus()
    const items = new Map<HTMLElement, () => void>()
    const stop = () => {
      for (const cancel of items.values()) cancel()
      items.clear()
    }
    stopMenuItems.current = stop
    for (const [index, item] of [...panel.querySelectorAll<HTMLElement>(':scope > :is(a, button):not(.interface-motion-switch)')].entries()) {
      // The keyboard focus indicator must remain visible throughout the entrance.
      if (item.matches(':focus-visible')) continue
      const cancel = playLivingMotion(item, [{ opacity: 0, translate: '0 6px' }, { opacity: 1, translate: 'none' }],
        350, () => { items.delete(item) }, index * 45)
      if (cancel) items.set(item, cancel)
    }
    function revealItem(event: Event) {
      const item = event.target instanceof Element ? event.target.closest<HTMLElement>('a, button') : null
      if (item) items.get(item)?.()
    }
    function onKeyDown(event: KeyboardEvent) {
      if (event.key !== 'Escape') return
      event.preventDefault()
      setOpen(false)
      returnFocus.current?.focus()
    }
    function dismissOutside(event: PointerEvent | FocusEvent) {
      if (!(event.target instanceof Node)) return
      if (!menu.current?.contains(event.target) && !trigger.current?.contains(event.target) && !you.current?.contains(event.target)) {
        setOpen(false)
      }
    }
    document.addEventListener('keydown', onKeyDown)
    document.addEventListener('pointerdown', dismissOutside)
    document.addEventListener('focusin', dismissOutside)
    panel.addEventListener('focusin', revealItem)
    panel.addEventListener('pointerdown', revealItem)
    return () => {
      stop()
      stopMenuItems.current = undefined
      document.removeEventListener('keydown', onKeyDown)
      document.removeEventListener('pointerdown', dismissOutside)
      document.removeEventListener('focusin', dismissOutside)
      panel.removeEventListener('focusin', revealItem)
      panel.removeEventListener('pointerdown', revealItem)
    }
  }, [open, setOpen])

  function toggleAccount(button: HTMLButtonElement) {
    returnFocus.current = button
    if (open) button.focus()
    setOpen(!open)
  }

  return (
    <div className={`app-shell flow-shell${dashboard ? ' flow-shell--home' : ''}`}>
      <a className="app-skip" href="#main-content">Skip to main content</a>
      <header ref={header} className="flow-header">
        <AuroraReflection menuOpen={open} />
        <Link to="/" className="app-brand flow-brand" aria-label="UniMateLK home"><BrandWordmark /></Link>
        <nav className="flow-nav" aria-label="Application navigation" data-account-current={index === 4}
          style={{ '--nav-index': index } as CSSProperties}>
          {index >= 0 && <span className="flow-nav-indicator" aria-hidden="true" />}
          {primary.map(({ to, label, icon }, i) => (
            <Link key={to} to={to} aria-current={i === index ? 'page' : undefined} onClick={() => setOpen(false)}>
              <FlowIcon name={icon}/><span>{label}</span>
            </Link>
          ))}
          <button ref={you} className="flow-you" type="button" aria-current={index === 4 ? 'true' : undefined} aria-expanded={open} aria-controls={menuId}
            onClick={(event) => toggleAccount(event.currentTarget)}>
            <span aria-hidden="true"><Avatar src={avatar} name={user?.name ?? 'Account'} size="sm" loading="lazy" /></span>
            <span>You</span>
          </button>
        </nav>
        <div className="flow-tools">
          <Link to="/notifications" className="flow-notifications"
            aria-current={path === 'notifications' ? 'page' : undefined}>
            <span className="app-sr-only">{unread ? `Notifications (${unread} unread)` : 'Notifications'}</span>
            <FlowIcon name="bell" />
            {!!unread && <span className="flow-notifications-count" aria-hidden="true">{unread > 99 ? '99+' : unread}</span>}
          </Link>
          <ThemeToggle className="flow-theme" />
          <button ref={trigger} type="button" className="flow-account"
            aria-expanded={open} aria-controls={menuId} onClick={(event) => toggleAccount(event.currentTarget)}>
            <span className="app-sr-only">Account menu</span>
            <span aria-hidden="true"><Avatar src={avatar} name={user?.name ?? 'Account'} size="sm" /></span>
            <FlowIcon name="down" />
          </button>
        </div>
        <div id={menuId} className="flow-menu" ref={menu} role="group" aria-label="Account options" inert={!open} data-open={open}>
          {account.map(({ to, label }) => <NavLink key={to} to={to} onClick={() => setOpen(false)}>{label}</NavLink>)}
          <NavLink to="/notifications" onClick={() => setOpen(false)}>Notifications{unread ? ` (${unread} unread)` : ''}</NavLink>
          {user?.approvedAdmin && <NavLink to="/admin" onClick={() => setOpen(false)}>Administration</NavLink>}
          {user?.staffMfa && <NavLink to="/staff-security" onClick={() => setOpen(false)}>Staff security</NavLink>}
          <Link to="/" onClick={() => setOpen(false)}>Landing page</Link>
          <InterfaceMotionSwitch />
          <button type="button" onClick={() => { setOpen(false); returnFocus.current?.focus(); void session.logout() }}>Sign out</button>
        </div>
      </header>

      <main id="main-content" className={dashboard ? 'flow-main' : mobileThreadMode
        ? 'app-main app-main--mobile-thread' : compactHeader ? 'app-main app-main--compact' : 'app-main'} tabIndex={-1}>
        {mobileThreadMode ? <h1 className="app-sr-only">{title}</h1> : !dashboard && !hidePageHeading && (
          <div className={compactHeader ? 'app-page-head app-page-head--compact' : 'app-page-head'}>
            <div>
              {eyebrow && <p className="app-eyebrow">{eyebrow}</p>}
              <h1 className="app-h1">{title}</h1>
              {subtitle && <p className="app-lead">{subtitle}</p>}
            </div>
            {actions && <div className="btn-row">{actions}</div>}
          </div>
        )}
        <LogoutFeedback dismissible />
        {children}
      </main>
    </div>
  )
}
