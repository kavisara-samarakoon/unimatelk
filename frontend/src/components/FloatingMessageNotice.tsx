import { useEffect, useRef, useState, type FocusEvent } from 'react'
import { Link } from 'react-router'
import { MessageAvatar } from './MessageAvatar'
import { TOAST_DURATION_MS, type FloatingMessage } from '../lib/floatingMessages'
import '../styles/floating-message.css'

const timeFormat = new Intl.DateTimeFormat(undefined, { hour: 'numeric', minute: '2-digit' })

export function FloatingMessageNotice({ notice, onDismiss }: {
  notice?: FloatingMessage
  onDismiss: (id: number) => void
}) {
  return <>
    <span className="app-sr-only" role="status" aria-atomic="true">
      {notice ? `New message from ${notice.name}: ${notice.preview}` : ''}
    </span>
    {notice && <MessageNotice key={notice.id} notice={notice} onDismiss={onDismiss} />}
  </>
}

function MessageNotice({ notice, onDismiss }: {
  notice: FloatingMessage
  onDismiss: (id: number) => void
}) {
  const panel = useRef<HTMLElement>(null)
  const focused = useRef(false)
  const closeAnimation = useRef<number | undefined>(undefined)
  const [closing, setClosing] = useState(false)
  useEffect(() => {
    const viewport = window.visualViewport
    const onResize = () => {
      if (panel.current) panel.current.dataset.compactViewport = String(
        Boolean(viewport && viewport.scale === 1 && viewport.height < 235),
      )
    }
    onResize()
    viewport?.addEventListener('resize', onResize)
    const timer = window.setTimeout(() => onDismiss(notice.id), TOAST_DURATION_MS)
    return () => {
      window.clearTimeout(timer)
      window.clearTimeout(closeAnimation.current)
      viewport?.removeEventListener('resize', onResize)
      if (focused.current) requestAnimationFrame(() => {
        if (document.activeElement === document.body) document.getElementById('main-content')?.focus()
      })
    }
  }, [notice.id, onDismiss])

  function dismiss() {
    if (closeAnimation.current !== undefined) return
    if (document.documentElement.dataset.interfaceMotion === 'off'
        || window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
      onDismiss(notice.id)
      return
    }
    setClosing(true)
    closeAnimation.current = window.setTimeout(() => onDismiss(notice.id), 150)
  }

  function trackBlur(event: FocusEvent<HTMLElement>) {
    if (!(event.relatedTarget instanceof Node && event.currentTarget.contains(event.relatedTarget))) focused.current = false
  }

  return <aside ref={panel} className="floating-message" aria-label="Incoming message notification" data-closing={closing || undefined}
    onFocus={() => { focused.current = true }} onBlur={trackBlur}>
    <Link className="floating-message-link" to={`/messages/${notice.roomId}`}
      aria-label={`Open conversation with ${notice.name}`} onClick={() => onDismiss(notice.id)}>
      <MessageAvatar key={notice.roomId} name={notice.name} picture={notice.picture} />
      <span className="floating-message-copy">
        <strong>{notice.name}</strong>
        <span className="floating-message-preview">{notice.preview}</span>
      </span>
      <time dateTime={notice.createdAt}>{timeFormat.format(new Date(notice.createdAt))}</time>
    </Link>
    <button type="button" className="floating-message-dismiss" aria-label="Dismiss message notification"
      aria-disabled={closing || undefined} onClick={dismiss}><span aria-hidden="true">×</span></button>
  </aside>
}
