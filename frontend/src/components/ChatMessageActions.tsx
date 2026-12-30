import { useEffect, useRef, useState, type PointerEvent, type ReactNode } from 'react'
import { api, ApiError, type ChatMessageDto } from '../lib/api'
import { Button, ModalDialog, StatusBanner } from './ui'

type OpenActions = (message: ChatMessageDto, trigger: HTMLElement) => void

export function ActionableMessage({ message, incoming, enabled, onOpen, children }: {
  message: ChatMessageDto
  incoming: boolean
  enabled: boolean
  onOpen: OpenActions
  children: ReactNode
}) {
  const timer = useRef<number | undefined>(undefined)
  const start = useRef<{ id: number; x: number; y: number } | null>(null)
  const trigger = useRef<HTMLButtonElement>(null)
  const armed = useRef(false)
  const [holding, setHolding] = useState(false)

  function cancel() {
    window.clearTimeout(timer.current)
    start.current = null
    armed.current = false
    setHolding(false)
  }

  useEffect(() => () => window.clearTimeout(timer.current), [])

  function begin(event: PointerEvent<HTMLDivElement>) {
    if (!enabled || event.pointerType !== 'touch' || !event.isPrimary ||
        (event.target instanceof Element && event.target.closest('button, a'))) return
    cancel()
    start.current = { id: event.pointerId, x: event.clientX, y: event.clientY }
    timer.current = window.setTimeout(() => {
      armed.current = true
      setHolding(true)
    }, 520)
  }

  function release(event: PointerEvent<HTMLDivElement>) {
    if (start.current?.id !== event.pointerId) return
    const open = armed.current
    cancel()
    // Wait for the touch's synthesized click before having a dialog backdrop.
    if (open) requestAnimationFrame(() => {
      if (trigger.current) onOpen(message, trigger.current)
    })
  }

  return (
    <div
      className={incoming ? 'chat-bubble-row' : 'chat-bubble-row chat-bubble-row--mine'}
      data-chat-message-id={message.id} data-incoming-message-id={incoming && message.type !== 'DELETED' ? message.id : undefined}
      tabIndex={-1} data-action-hold={holding || undefined}
      onContextMenu={(event) => {
        if (!enabled || !trigger.current) return
        event.preventDefault()
        if (start.current || (event.nativeEvent instanceof window.PointerEvent && event.nativeEvent.pointerType === 'touch')) return
        cancel()
        onOpen(message, trigger.current)
      }}
      onPointerDown={begin}
      onPointerMove={(event) => {
        const origin = start.current
        if (origin?.id === event.pointerId && Math.hypot(event.clientX - origin.x, event.clientY - origin.y) > 10) cancel()
      }}
      onPointerUp={release} onPointerCancel={cancel} onPointerLeave={cancel}
    >
      {children}
      {enabled && <button ref={trigger} type="button" className="chat-message-action"
        aria-label="Message actions" aria-haspopup="dialog" onClick={() => onOpen(message, trigger.current!)}>
        <span aria-hidden="true">⋯</span>
      </button>}
    </div>
  )
}

export function ChatMessageActions({ message, mine, archived, onClose, onReply, onDelete }: {
  message: ChatMessageDto
  mine: boolean
  archived: boolean
  onClose: () => void
  onReply: () => void
  onDelete: (everyone: boolean, signal: AbortSignal) => Promise<void>
}) {
  const [scope, setScope] = useState<'self' | 'everyone' | null>(null)
  const [error, setError] = useState('')
  const request = useRef<AbortController | null>(null)
  const [busy, setBusy] = useState(false)
  const [now, setNow] = useState(Date.now)
  const confirmation = useRef<HTMLButtonElement>(null)
  const deadline = Date.parse(message.createdAt) + 15 * 60_000
  const canRemoveForEveryone = mine && message.type !== 'DELETED' && now < deadline

  useEffect(() => {
    if (!canRemoveForEveryone) return
    const timer = window.setTimeout(() => setNow(Date.now()), Math.max(0, deadline - now) + 10)
    return () => window.clearTimeout(timer)
  }, [canRemoveForEveryone, deadline, now])
  useEffect(() => () => request.current?.abort(), [])
  useEffect(() => { if (scope) confirmation.current?.focus() }, [scope])

  async function submit() {
    if (!scope || request.current) return
    const controller = new AbortController()
    request.current = controller
    setBusy(true)
    setError('')
    try {
      await onDelete(scope === 'everyone', controller.signal)
    } catch (failure) {
      if (controller.signal.aborted) return
      setError(failure instanceof ApiError && failure.status === 409
        ? 'This message was already removed or the 15-minute window has ended.'
        : 'Removal could not be confirmed. Check the conversation before trying again.')
    } finally {
      request.current = null
      if (!controller.signal.aborted) setBusy(false)
    }
  }

  return (
    <ModalDialog open title={scope ? 'Confirm message removal' : 'Message actions'} onClose={onClose}
      dismissible={!busy} className="chat-message-dialog">
      {error && <StatusBanner kind="danger"><p>{error}</p></StatusBanner>}
      {scope ? <>
        <p>{scope === 'everyone'
          ? 'The original message will be replaced with a deleted-message notice for both participants.'
          : 'This removes the message from your conversation view. It does not remove it from the other participant’s view.'}</p>
        <div className="chat-message-dialog-buttons">
          <button className="btn btn--secondary btn--sm" type="button" ref={confirmation} disabled={busy}
            onClick={() => { setScope(null); setError('') }}>Cancel</button>
          <Button type="button" kind="danger" loading={busy} onClick={() => void submit()}>
            {scope === 'everyone' ? 'Delete for everyone' : 'Delete for me'}
          </Button>
        </div>
      </> : <div className="chat-message-dialog-buttons">
        {!archived && message.type !== 'DELETED' && <Button kind="secondary" onClick={onReply}>Reply</Button>}
        <Button kind="secondary" onClick={() => setScope('self')}>Delete for me</Button>
        {canRemoveForEveryone && <Button kind="secondary" onClick={() => setScope('everyone')}>Delete for everyone</Button>}
      </div>}
    </ModalDialog>
  )
}

function excerpt(message: ChatMessageDto) {
  if (message.type === 'IMAGE') return 'Image attachment'
  if (message.type === 'DELETED') return 'Original message unavailable'
  const text = Array.from(message.content ?? '')
  return text.length > 160 ? text.slice(0, 160).join('') + '…' : text.join('')
}

export function MessageQuote({ message, original, onNavigate }: {
  message: ChatMessageDto
  original?: ChatMessageDto
  onNavigate: (id: number) => void
}) {
  const id = message.replyToMessageId
  const [found, setFound] = useState<ChatMessageDto | null>(null)
  const needsPreview = id !== undefined && !original && !message.quote
  useEffect(() => {
    if (!needsPreview || id === undefined) return
    const controller = new AbortController()
    void api.chatOriginal(message.roomId, id, controller.signal)
      .then(value => { if (!controller.signal.aborted) setFound(value) })
      .catch(() => { /* An inaccessible original remains unavailable. */ })
    return () => controller.abort()
  }, [id, message.roomId, needsPreview])
  if (id === undefined) return null

  const selected = original ?? found
  const quote = selected
    ? selected.type === 'DELETED' ? null : { senderName: selected.senderName, excerpt: excerpt(selected) }
    : message.quote
  return quote ? (
    <button type="button" className="chat-quote" onClick={() => onNavigate(id)}
      aria-label={`Go to original message from ${quote.senderName}`}>
      <strong>{quote.senderName}</strong><span>{quote.excerpt}</span>
    </button>
  ) : <p className="chat-quote chat-quote--unavailable">Original message unavailable</p>
}

export function DraftQuote({ message, onClear }: { message: ChatMessageDto; onClear: () => void }) {
  return <div className="chat-draft-quote">
    <div className="chat-quote"><strong>Replying to {message.senderName}</strong><span>{excerpt(message)}</span></div>
    <Button kind="ghost" size="sm" type="button" onClick={onClear}>Cancel reply</Button>
  </div>
}
