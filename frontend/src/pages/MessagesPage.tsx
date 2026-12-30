import { FluidDetails } from '../components/FluidDetails'
import { playLivingMotion } from '../motion/livingInterface'
import { UnreadActivity } from '../motion/unreadActivity'
import {
  useCallback,
  useEffect,
  useId,
  useLayoutEffect,
  useRef,
  useState,
  useSyncExternalStore,
  type ChangeEvent,
  type FormEvent,
  type KeyboardEvent,
  type ReactNode,
} from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { AppShell } from '../components/AppShell'
import { BlockUserDialog, ReportUserDialog } from '../components/SafetyModals'
import { Button, EmptyState, SkeletonCard, StatusBanner } from '../components/ui'
import {
  api,
  ApiError,
  type ChatMessageDto,
  type ChatRoomCard,
} from '../lib/api'
import {
  compareChatMessages,
  mergeChatMessages,
  type RoomSubscription,
  type StompConnectionState,
} from '../lib/chatStomp'
import { safeChatAttachmentUrl } from '../lib/media'
import { useSession } from '../lib/session'
import { useChatWorkspace } from '../lib/chatWorkspace'
import { useTheme } from '../lib/theme'
import { FlowIcon } from '../components/FlowIcon'
import { MessageAvatar } from '../components/MessageAvatar'
import { ActionableMessage, ChatMessageActions, DraftQuote, MessageQuote } from '../components/ChatMessageActions'
import { useMessageComposer, type TextSubmission } from '../lib/messageComposer'
import { MAX_MESSAGE_PINS, readMessagePins, writeMessagePins } from '../lib/messagePins'
import {
  ChatRecovery, PAGE_SIZE, emptyHistoryProgress, hasOlderHistory, historyBoundary,
  recordHistoryPage, recordLiveRows, type HistoryProgress,
} from '../lib/chatRecovery'
import { useChatRead } from '../lib/chatRead'
import '../styles/open-conversation.css'

const RECEIPT_TIMEOUT = 10_000
const HISTORY_COUNT_DELAY = 120
const MAX_UPLOAD_BYTES = 5 * 1024 * 1024
const ACCEPTED_TYPES = new Set(['image/png', 'image/jpeg', 'image/webp'])
const COMPACT_QUERY = '(max-width: 60rem)'
const TEXT_CONFIRMATION_TIMEOUT = 10_000

type Thread = {
  roomId: number
  messages: ChatMessageDto[]
  loaded: boolean
  error: string | null
  history: HistoryProgress
  arrivals?: ReadonlySet<number>
}

function markArrival(thread: Thread | null, message: ChatMessageDto) {
  if (!thread?.loaded || thread.error || thread.roomId !== message.roomId ||
      !Number.isSafeInteger(message.id) || message.id <= 0 || thread.messages.some(item => item.id === message.id)) return thread
  const newest = thread.messages.at(-1)
  if (!Number.isFinite(Date.parse(message.createdAt)) || (newest && compareChatMessages(message, newest) < 0)) return thread
  return { ...thread, arrivals: new Set([...(thread.arrivals ?? []), message.id]) }
}

function ChatBubble({ mine, arrives, children }: { mine: boolean; arrives: boolean; children: ReactNode }) {
  const bubble = useRef<HTMLDivElement>(null)
  useLayoutEffect(() => {
    const element = bubble.current
    const row = element?.parentElement
    if (!arrives || !element || !row) return
    const stop = playLivingMotion(element, [
      { opacity: 0, translate: '0 14px', scale: '.97' },
      { opacity: 1, translate: 'none', scale: '1' },
    ], 420, () => {
      delete row.dataset.chatArriving
      if (stop) element.removeEventListener('focusin', stop)
    })
    if (!stop) return
    // Clip just the moving bubble so its translation cannot enlarge the conversation's scroll range.
    row.dataset.chatArriving = ''
    element.addEventListener('focusin', stop)
    return stop
  }, [arrives])
  return <div className={mine ? 'chat-bubble chat-bubble--mine' : 'chat-bubble'} ref={bubble}>{children}</div>
}

function Seaside() {
  const theme = useTheme()
  const prefix = import.meta.env.BASE_URL + 'seaside-gathering/seaside-' + theme
  const variations = (format: string) => [768, 1280, 1672].map(width => `${prefix}-${width}.${format} ${width}w`).join(', ')
  return <picture className="message-seaside" aria-hidden="true">
    <source type="image/avif" srcSet={variations('avif')} sizes="100vw" />
    <source type="image/webp" srcSet={variations('webp')} sizes="100vw" />
    <img alt="" width={1672} height={941} fetchPriority="high" decoding="async" />
  </picture>
}

function formatMessageTime(iso?: string | null): string {
  if (!iso) return ''
  const ts = Date.parse(iso)
  if (Number.isNaN(ts)) return ''
  return new Date(ts).toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit' })
}

function formatRoomTime(iso?: string | null): string {
  if (!iso) return ''
  const ts = Date.parse(iso)
  if (Number.isNaN(ts)) return ''
  return new Date(ts).toLocaleDateString(undefined, { month: 'short', day: 'numeric' })
}

function connectionBadge(state: StompConnectionState): { label: string; kind: 'ok' | 'warm' | 'neutral' } {
  if (state === 'connected') return { label: 'Live', kind: 'ok' }
  if (state === 'connecting' || state === 'reconnecting') return { label: 'Connecting…', kind: 'warm' }
  return { label: 'Offline', kind: 'neutral' }
}

function MessageImage({ src, sender }: { src: string; sender: string }) {
  const [status, setStatus] = useState<'loading' | 'ready' | 'failed'>('loading')
  return (
    <div className="message-image">
      {status === 'failed' ? (
        <span>Image unavailable</span>
      ) : (
        <>
          {status === 'loading' && <span>Loading image…</span>}
          <a href={src} target="_blank" rel="noopener noreferrer" className="chat-image-link"
            aria-label={`Open full image from ${sender}`} hidden={status !== 'ready'}>
            <img src={src} alt={`Shared attachment from ${sender}`} className="chat-image-attachment"
              decoding="async" onLoad={() => setStatus('ready')} onError={() => setStatus('failed')} />
          </a>
        </>
      )}
    </div>
  )
}

function DiscardSubmissionDialog({ rejected, onDecision }: { rejected: boolean; onDecision: (confirmed: boolean) => void }) {
  const dialogRef = useRef<HTMLDialogElement>(null)
  const cancelRef = useRef<HTMLButtonElement>(null)
  const titleId = useId()
  const descriptionId = useId()

  useLayoutEffect(() => {
    const dialog = dialogRef.current
    if (!dialog) return
    dialog.showModal()
    cancelRef.current?.focus()
    return () => dialog.close()
  }, [])

  function decide(confirmed: boolean) {
    const dialog = dialogRef.current
    if (!dialog?.open) return
    dialog.close()
    onDecision(confirmed)
  }

  return (
    <dialog ref={dialogRef} className="app-dialog" style={{ margin: 'auto' }} aria-labelledby={titleId} aria-describedby={descriptionId}
      onCancel={event => {
        event.preventDefault()
        decide(false)
      }}>
      <div className="app-dialog-head">
        <h2 id={titleId} className="app-h2">{rejected ? 'Discard rejected text?' : 'Discard unconfirmed text?'}</h2>
      </div>
      <div className="app-stack-sm">
        <p id={descriptionId} className="app-muted">
          {rejected
            ? 'This removes the local copy of the rejected text. Any separate draft is kept.'
            : 'The server may already have saved your original message. Discarding this local copy does not delete a message from the server.'}
        </p>
        <div className="btn-row" style={{ justifyContent: 'flex-end' }}>
          <button ref={cancelRef} type="button" className="btn btn--secondary btn--sm" onClick={() => decide(false)}>Cancel</button>
          <Button type="button" kind="danger" size="sm" onClick={() => decide(true)}>Confirm discard</Button>
        </div>
      </div>
    </dialog>
  )
}

export function MessagesPage() {
  const session = useSession()
  const currentUserId = session.status === 'authenticated' ? session.user.userId : 0
  return <MessagesThread key={currentUserId} currentUserId={currentUserId} />
}

function MessagesThread({ currentUserId }: { currentUserId: number }) {
  const { roomId: rawRoomId } = useParams()
  const navigate = useNavigate()
  const workspace = useChatWorkspace()
  const inboxSnapshot = useSyncExternalStore(workspace.subscribeInbox, workspace.inbox)
  const refreshInbox = workspace.refreshInbox

  const parsedRoomId = rawRoomId && /^[1-9]\d*$/.test(rawRoomId) ? Number(rawRoomId) : null
  const activeRoomId = parsedRoomId && Number.isSafeInteger(parsedRoomId) && parsedRoomId > 0 ? parsedRoomId : null

  const [isMobile, setIsMobile] = useState(() =>
    typeof window !== 'undefined' ? window.matchMedia(COMPACT_QUERY).matches : false,
  )

  const [rooms, setRooms] = useState<ChatRoomCard[]>([])
  const [roomsLoading, setRoomsLoading] = useState(true)
  const [roomsError, setRoomsError] = useState<string | null>(null)

  const [threadState, setThreadState] = useState<Thread | null>(null)
  const [loadingOlder, setLoadingOlder] = useState(false)

  const [connState, setConnState] = useState<StompConnectionState>('idle')
  const sessionEnded = connState === 'session_expired' || connState === 'forbidden'
  const [subscription, setSubscription] = useState<RoomSubscription | null>(null)
  const [receiptExpired, setReceiptExpired] = useState(false)
  const [recoveryRevision, setRecoveryRevision] = useState(0)
  const [recoveryResult, setRecoveryResult] = useState<{ subscription: RoomSubscription; complete: boolean } | null>(null)
  const [connDetail, setConnDetail] = useState<string | null>(null)

  const { store: composer, room: roomComposer } = useMessageComposer(activeRoomId)
  const [checkingHistory, setCheckingHistory] = useState(false)
  const [historyNotice, setHistoryNotice] = useState('')
  const [pins, setPins] = useState(() => readMessagePins(currentUserId))
  const latestPins = useRef(pins)
  const [pinNotice, setPinNotice] = useState('')
  const [query, setQuery] = useState('')
  const [historyRevision, setHistoryRevision] = useState(0)
  const [messageActions, setMessageActions] = useState<{ message: ChatMessageDto; trigger: HTMLElement } | null>(null)
  const [revoked, setRevoked] = useState<number[]>([])
  const [attachment, setAttachment] = useState<{ roomId: number; file: File; url: string } | null>(null)
  const [sendErrorState, setSendErrorState] = useState<{ roomId: number; message: string } | null>(null)
  const [mutePending, setMutePending] = useState(false)
  const [muteErrorRoom, setMuteErrorRoom] = useState<number | null>(null)
  const [safetyBanner, setSafetyBanner] = useState<string | null>(null)

  const [blockOpen, setBlockOpen] = useState(false)
  const [reportOpen, setReportOpen] = useState(false)
  const [discardRequest, setDiscardRequest] = useState<{
    roomId: number
    submission: TextSubmission
    trigger: HTMLButtonElement
  } | null>(null)
  const [unreadBelowRoomId, setUnreadBelowRoomId] = useState<number | null>(null)
  const [stateRoom, setStateRoom] = useState(activeRoomId)

  if (stateRoom !== activeRoomId) {
    setStateRoom(activeRoomId)
    setMessageActions(null)
    setSubscription(null)
    setRecoveryResult(null)
    setReceiptExpired(false)
    setThreadState(null)
    setUnreadBelowRoomId(null)
    setLoadingOlder(false)
    setBlockOpen(false)
    setReportOpen(false)
    setDiscardRequest(null)
    setCheckingHistory(false)
    setHistoryNotice('')
    setAttachment(null)
    setSendErrorState(null)
  }

  const activeRoom = rooms.find(room => room.roomId === activeRoomId && !revoked.includes(room.roomId)) ?? null
  const archived = activeRoom?.archived === true
  const peerId = archived ? null : activeRoom?.otherUserId ?? null
  const visibleRooms = rooms.filter(room => !revoked.includes(room.roomId))
  const needle = query.trim().toLocaleLowerCase()
  const visibleMatches = visibleRooms.filter(room => room.otherName.toLocaleLowerCase().includes(needle))
  const orderedPins = pins.flatMap(id => visibleRooms.find(room => room.roomId === id) ?? [])
  const quick = activeRoom ? [activeRoom, ...orderedPins.filter(room => room.roomId !== activeRoom.roomId)] : orderedPins
  const { draft = '', replyToId, submission, confirmedText, upload } = roomComposer
  const uploadingImage = upload?.status === 'pending'
  const selectedFile = attachment && attachment.roomId === activeRoomId ? attachment.file : null
  const previewUrl = attachment && attachment.roomId === activeRoomId ? attachment.url : null
  const sendError = sendErrorState && sendErrorState.roomId === activeRoomId ? sendErrorState.message : null
  const unreadBelow = activeRoomId !== null && unreadBelowRoomId === activeRoomId

  if (threadState?.roomId === activeRoomId && threadState) {
    const saved = [confirmedText, upload?.status === 'saved' ? upload.message : undefined]
      .filter((message): message is ChatMessageDto =>
        message !== undefined && !threadState.messages.some(existing => existing.id === message.id))
    if (saved.length) {
      const merged = mergeChatMessages(threadState.messages, saved)
      const history = recordLiveRows(threadState.history, saved.map(item => item.id))
      setThreadState({ ...threadState, messages: merged, history })
    }
  }

  const historyLoading = activeRoomId !== null && !(threadState?.roomId === activeRoomId && threadState.loaded)
  const messages = threadState?.roomId === activeRoomId ? threadState.messages : []
  const byMessageId = new Map(messages.map(message => [message.id, message]))
  const replyTarget = replyToId ? byMessageId.get(replyToId) : undefined
  const historyError = threadState?.roomId === activeRoomId ? threadState.error : null
  const liveRoomId = activeRoom && !archived && !historyError && !sessionEnded ? activeRoom.roomId : null
  const registered = connState === 'connected' && subscription?.roomId === liveRoomId ? subscription : null
  const synchronized = Boolean(registered && recoveryResult?.subscription === registered && recoveryResult.complete)
  const incomplete = Boolean(registered && recoveryResult?.subscription === registered && !recoveryResult.complete)
  const waitingForReceipt = connState === 'connected' && liveRoomId !== null && !registered
  const history = threadState?.roomId === activeRoomId ? threadState.history : emptyHistoryProgress
  const olderAvailable = hasOlderHistory(history, messages.length)
  const needsHistoryCount = synchronized && !loadingOlder && olderAvailable && messages.length >= history.total
  const ready = Boolean(activeRoom && !incomplete && !historyLoading && !historyError && !roomsError
    && connState !== 'session_expired' && connState !== 'forbidden')
  if (discardRequest && (!ready || discardRequest.submission !== submission)) {
    setDiscardRequest(null)
  }
  const canSendText = ready && synchronized && Boolean(draft.trim()) && !submission

  const scrollBoxRef = useRef<HTMLDivElement>(null)
  const activeRoomIdRef = useRef<number | null>(activeRoomId)
  const currentUserIdRef = useRef<number>(currentUserId)
  const roomLoadSeqRef = useRef(0)
  const inboxMessageRevisions = useRef(new Map<number, number>())
  const loadedMessageRevision = useRef<{ roomId: number; revision: number } | null>(null)
  const historyReadSequence = useRef(0)
  const observedRows = useRef<{ roomId: number | null; ids: ReadonlySet<number> } | null>(null)
  useLayoutEffect(() => {
    observedRows.current = { roomId: activeRoomId, ids: history.pending }
  }, [activeRoomId, history.pending])
  const beginHistoryRead = useCallback((roomId: number) => ({
    sequence: ++historyReadSequence.current,
    observed: observedRows.current?.roomId === roomId ? observedRows.current.ids : emptyHistoryProgress.pending,
  }), [])
  const pendingLiveByRoomRef = useRef<Map<number, { ownerUserId: number; items: ChatMessageDto[] }>>(new Map())
  const stickToBottomRef = useRef(true)
  const prevScrollSnapshotRef = useRef<{ row: Element; top: number } | null>(null)
  const prevConnStateRef = useRef<StompConnectionState>('idle')
  const boundary = useRef(0)
  const currentSubscription = useRef<RoomSubscription | null>(null)
  const recovery = useRef<ChatRecovery | null>(null)
  const caughtUp = useRef(false)
  const fileInputRef = useRef<HTMLInputElement>(null)
  const searchRef = useRef<HTMLInputElement>(null)
  const revokedRef = useRef(new Set<number>())
  const sessionEndedRef = useRef(false)
  const mounted = useRef(false)
  const viewportRef = useRef<HTMLDivElement>(null)
  const unreadActivity = useRef(new UnreadActivity())
  const badges = useRef(new Map<number, HTMLSpanElement>())
  const confirmedPulses = useRef(new Set<number>())
  const activePulses = useRef(new Map<number, () => void>())

  useLayoutEffect(() => {
    const running = activePulses.current
    return () => { for (const stop of running.values()) stop() }
  }, [])

  useLayoutEffect(() => {
    for (const [id, stop] of activePulses.current) {
      if (id === activeRoomId || !badges.current.has(id)) stop()
    }
    for (const id of confirmedPulses.current) {
      const badge = badges.current.get(id)
      if (!badge || id === activeRoomId || activePulses.current.has(id)) continue
      const stop = playLivingMotion(badge, [
        { transform: 'scale(1)' },
        { transform: 'scale(1.2)', offset: .45 },
        { transform: 'scale(1)' },
      ], 600, () => { activePulses.current.delete(id) })
      if (stop) activePulses.current.set(id, stop)
    }
    confirmedPulses.current.clear()
  })

  const invalidateMessageHistory = useCallback((roomId: number) => {
    if (activeRoomIdRef.current !== roomId || revokedRef.current.has(roomId) || sessionEndedRef.current) return
    ++roomLoadSeqRef.current
    loadedMessageRevision.current = null
    caughtUp.current = false
    recovery.current = null
    pendingLiveByRoomRef.current.delete(roomId)
    setRecoveryResult(null)
    setLoadingOlder(false)
    setThreadState(null)
    setMessageActions(null)
    const current = composer.get(roomId)
    composer.update(roomId, { confirmedText: undefined, upload: current.upload?.status === 'saved' ? undefined : current.upload })
    setHistoryRevision(value => value + 1)
  }, [composer])

  useEffect(() => {
    if (confirmedText) refreshInbox()
  }, [confirmedText, refreshInbox])

  useChatRead(activeRoomId, ready && (activeRoom?.unreadCount ?? 0) > 0
    && !blockOpen && !reportOpen && !discardRequest && !messageActions, scrollBoxRef, refreshInbox)

  const revokeRoom = useCallback((id: number) => {
    revokedRef.current.add(id)
    unreadActivity.current.discard(id)
    confirmedPulses.current.delete(id)
    activePulses.current.get(id)?.()
    pendingLiveByRoomRef.current.delete(id)
    if (activeRoomIdRef.current === id) workspace.selectRoom(null)
    setRevoked(previous => previous.includes(id) ? previous : [...previous, id])
    setRooms(previous => previous.filter(room => room.roomId !== id))
    setThreadState(previous => previous?.roomId === id ? null : previous)
    setAttachment(previous => previous?.roomId === id ? null : previous)
    composer.revoke(id)
    refreshInbox()
  }, [composer, refreshInbox, workspace])

  useEffect(() => {
    mounted.current = true
    return () => { mounted.current = false }
  }, [])

  useEffect(() => {
    function discardHiddenPulses() {
      if (!document.hidden) return
      unreadActivity.current.discard()
      confirmedPulses.current.clear()
    }
    document.addEventListener('visibilitychange', discardHiddenPulses)
    return () => document.removeEventListener('visibilitychange', discardHiddenPulses)
  }, [])

  useLayoutEffect(() => {
    if (!isMobile || !activeRoomId) return
    const shell = viewportRef.current?.closest<HTMLElement>('.flow-shell')
    if (!shell) return
    const viewport = window.visualViewport
    let width = window.innerWidth
    let restingHeight = window.innerHeight
    let lastHeight = restingHeight
    const resize = () => {
      // A soft keyboard may shrink the visual viewport, the layout viewport, or both.
      // A rotation starts a new baseline. Keep pinch zoom under browser control.
      if (width !== window.innerWidth) {
        width = window.innerWidth
        restingHeight = window.innerHeight
      }
      const editing = document.activeElement?.id === 'chat-message-input'
      if (!editing) restingHeight = window.innerHeight
      const visible = viewport?.scale === 1 ? viewport : null
      const height = visible?.height ?? window.innerHeight
      const keyboard = Math.max(restingHeight, window.innerHeight) - height > 96
      shell.style.setProperty('--message-viewport', `${height}px`)
      shell.style.setProperty('--message-offset', `${visible?.offsetTop ?? 0}px`)
      shell.toggleAttribute('data-chat-keyboard', keyboard)
      shell.toggleAttribute('data-chat-compact', keyboard && height < 320)
      // Focus changes alone must not move the message under a pointer or undo a quote jump.
      if (height !== lastHeight) {
        lastHeight = height
        const log = scrollBoxRef.current
        if (log && stickToBottomRef.current && !prevScrollSnapshotRef.current) log.scrollTop = log.scrollHeight
      }
    }
    resize()
    const events = new AbortController()
    const options = { signal: events.signal }
    viewport?.addEventListener('resize', resize, options)
    viewport?.addEventListener('scroll', resize, options)
    window.addEventListener('resize', resize, options)
    shell.addEventListener('focusin', resize, options)
    shell.addEventListener('focusout', resize, options)
    return () => {
      events.abort()
      shell.style.removeProperty('--message-viewport')
      shell.style.removeProperty('--message-offset')
      shell.removeAttribute('data-chat-keyboard')
      shell.removeAttribute('data-chat-compact')
    }
  }, [isMobile, activeRoomId])

  useEffect(() => {
    currentUserIdRef.current = currentUserId
  }, [currentUserId])

  const clearSelectedFile = useCallback(() => {
    setAttachment(null)
    if (fileInputRef.current) fileInputRef.current.value = ''
  }, [])

  useLayoutEffect(() => {
    activeRoomIdRef.current = activeRoomId
    if (activeRoomId !== null) unreadActivity.current.discard(activeRoomId)
    stickToBottomRef.current = true
    prevScrollSnapshotRef.current = null
    recovery.current = null
    if (fileInputRef.current) fileInputRef.current.value = ''
    // A broker callback can run before the new room's history effect starts.
    workspace.selectRoom(null)
  }, [activeRoomId, workspace])

  useEffect(() => {
    const mq = window.matchMedia(COMPACT_QUERY)
    const onChange = (e: MediaQueryListEvent) => setIsMobile(e.matches)
    mq.addEventListener('change', onChange)
    return () => mq.removeEventListener('change', onChange)
  }, [])

  // Revoke temporary object URLs on replacement or unmount.
  useEffect(() => {
    const currentUrl = attachment?.url
    return () => {
      if (currentUrl) URL.revokeObjectURL(currentUrl)
    }
  }, [attachment])

  // Consume the current account's shared authoritative inbox. Preserve the
  // conversation UI's optimistic view updates until the next snapshot.
  useEffect(() => {
    if (!currentUserId || !inboxSnapshot.loaded || sessionEndedRef.current) return
    setRoomsLoading(false)
    setRoomsError(inboxSnapshot.error)
    if (inboxSnapshot.error) return
    const permitted = inboxSnapshot.rooms.filter(room => !revokedRef.current.has(room.roomId))
    if (prevConnStateRef.current === 'connected') {
      for (const id of unreadActivity.current.reconcile(permitted)) confirmedPulses.current.add(id)
    }
    inboxMessageRevisions.current = new Map(permitted.flatMap(room =>
      room.messageRevision === undefined ? [] : [[room.roomId, room.messageRevision]]))
    const loaded = loadedMessageRevision.current
    const latest = loaded ? inboxMessageRevisions.current.get(loaded.roomId) : undefined
    if (loaded && latest !== undefined && latest > loaded.revision) invalidateMessageHistory(loaded.roomId)
    setRooms(permitted)
    const first = permitted[0]
    if (!activeRoomIdRef.current && !isMobile && first) navigate(`/messages/${first.roomId}`, { replace: true })
    const current = activeRoomIdRef.current
    if (current && !inboxSnapshot.rooms.some(room => room.roomId === current) && !revokedRef.current.has(current)) revokeRoom(current)
  }, [currentUserId, inboxSnapshot, invalidateMessageHistory, isMobile, navigate, revokeRoom])

  // The provider holds the socket across routes. The thread still controls receipts
  // and the bounded recovery window for its one active conversation.
  useEffect(() => {
    if (!currentUserId) return
    const ownerUserId = currentUserId
    unreadActivity.current = new UnreadActivity()

    return workspace.observation({
      onRoomReady: next => {
        caughtUp.current = false
        currentSubscription.current = next
        recovery.current = null
        setSubscription(next)
        setReceiptExpired(false)
        setRecoveryResult(null)
      },
      onStateChange: (nextState, detail) => {
        if (currentUserIdRef.current !== ownerUserId) return
        if (nextState !== 'connected' || prevConnStateRef.current !== 'connected') {
          unreadActivity.current.resetBaseline()
          confirmedPulses.current.clear()
        }
        const current = activeRoomIdRef.current
        if (nextState === 'session_expired' || nextState === 'forbidden') {
          sessionEndedRef.current = true
          if (current) workspace.selectRoom(null)
          pendingLiveByRoomRef.current.clear()
          setThreadState(null)
          setAttachment(null)
          setRooms([])
          composer.clear()
        }
        prevConnStateRef.current = nextState
        setConnState(nextState)
        setConnDetail(detail ?? null)
        if (nextState === 'connected' || nextState === 'reconnecting' || nextState === 'disconnected') {
          refreshInbox()
        }
      },
      onHistoryChanged: () => refreshInbox(),
      onInboxMessage: (incoming) => {
        if (activeRoomIdRef.current !== incoming.roomId && !revokedRef.current.has(incoming.roomId)
            && prevConnStateRef.current === 'connected' && !document.hidden) unreadActivity.current.receive(incoming)
      },
      onMessage: (incoming) => {
        if (sessionEndedRef.current || currentUserIdRef.current !== ownerUserId || revokedRef.current.has(incoming.roomId)) return
        if (activeRoomIdRef.current !== incoming.roomId && incoming.senderUserId !== ownerUserId &&
            prevConnStateRef.current === 'connected' && !document.hidden) unreadActivity.current.receive(incoming)
        refreshInbox()
        const pending = pendingLiveByRoomRef.current.get(incoming.roomId)
        if (pending && pending.ownerUserId === ownerUserId) {
          pending.items = mergeChatMessages(pending.items, [incoming])
        }
        if (activeRoomIdRef.current === incoming.roomId) {
          const live = !pending && currentSubscription.current?.roomId === incoming.roomId &&
            caughtUp.current && prevConnStateRef.current === 'connected'
          // A live frame can arrive out of order. Only completed history reads
          // may advance the contiguous recovery boundary.
          setThreadState((prev) => {
            const thread = prev?.roomId === incoming.roomId ? prev : null
            const base = thread?.messages ?? []
            const merged = mergeChatMessages(base, [incoming])
            return {
              roomId: incoming.roomId,
              messages: merged,
              arrivals: (live ? markArrival(thread, incoming) : thread)?.arrivals,
              loaded: thread?.loaded ?? false,
              error: thread?.error ?? null,
              history: recordLiveRows(thread?.history ?? emptyHistoryProgress,
                merged.length > base.length ? [incoming.id] : []),
            }
          })
          if (!stickToBottomRef.current) setUnreadBelowRoomId(incoming.roomId)
        }
        setRooms((prev) => prev.map((room) => (
          room.roomId === incoming.roomId && (!room.lastAt || Date.parse(incoming.createdAt) >= Date.parse(room.lastAt))
            ? {
                ...room,
                lastMessage: incoming.type === 'IMAGE' ? '[Image]' : (incoming.content ?? ''),
                lastAt: incoming.createdAt,
              }
            : room
        )))
      },
    })
  }, [composer, currentUserId, refreshInbox, workspace])

  useEffect(() => {
    workspace.selectRoom(liveRoomId)
    return () => workspace.selectRoom(null)
  }, [liveRoomId, workspace])

  // A timeout can expose retry, never grant readiness.
  useEffect(() => {
    if (!waitingForReceipt) return
    const timer = window.setTimeout(() => setReceiptExpired(true), RECEIPT_TIMEOUT)
    return () => window.clearTimeout(timer)
  }, [waitingForReceipt, liveRoomId])

  // Only the initial HTTP snapshot establishes the boundary, never buffered frames.
  useEffect(() => {
    if (!currentUserId) return
    if (!activeRoomId || sessionEndedRef.current || revokedRef.current.has(activeRoomId)) {
      workspace.selectRoom(null)
      return
    }
    const ownerUserId = currentUserId
    recovery.current = null
    const loadSeq = ++roomLoadSeqRef.current
    const pendingMap = pendingLiveByRoomRef.current
    pendingMap.set(activeRoomId, { ownerUserId, items: [] })

    const controller = new AbortController()
    const read = beginHistoryRead(activeRoomId)
    api.chatMessages(activeRoomId, 0, PAGE_SIZE, controller.signal, archived ? undefined : { afterId: 0 }).then(
      (page) => {
        if (
          controller.signal.aborted
          || sessionEndedRef.current || revokedRef.current.has(activeRoomId)
          || currentUserIdRef.current !== ownerUserId
          || activeRoomIdRef.current !== activeRoomId
          || roomLoadSeqRef.current !== loadSeq
        ) {
          return
        }
        if (page.messageRevision !== undefined) {
          if ((inboxMessageRevisions.current.get(activeRoomId) ?? 0) > page.messageRevision) {
            invalidateMessageHistory(activeRoomId)
            return
          }
          loadedMessageRevision.current = { roomId: activeRoomId, revision: page.messageRevision }
        }
        if (!archived) boundary.current = historyBoundary(page)
        const pending = pendingMap.get(activeRoomId)
        const earlyFrames = pending && pending.ownerUserId === ownerUserId ? pending.items : []
        pendingMap.delete(activeRoomId)
        setThreadState((prev) => {
          const thread = !archived && prev?.roomId === activeRoomId ? prev : null
          const prior = thread?.messages ?? []
          const merged = archived ? mergeChatMessages([], page.items) : mergeChatMessages(mergeChatMessages(prior, earlyFrames), page.items)
          return {
            roomId: activeRoomId,
            messages: merged,
            loaded: true,
            error: null,
            history: recordHistoryPage(thread?.history ?? emptyHistoryProgress, page, read, 0),
          }
        })
      },
    ).catch(
      (err: unknown) => {
        if (controller.signal.aborted || (err instanceof DOMException && err.name === 'AbortError')) return
        if (currentUserIdRef.current !== ownerUserId || roomLoadSeqRef.current !== loadSeq ||
            sessionEndedRef.current || revokedRef.current.has(activeRoomId) || activeRoomIdRef.current !== activeRoomId) return
        if (err instanceof ApiError && err.status === 401) return
        pendingMap.delete(activeRoomId)
        if (err instanceof ApiError && (err.status === 403 || err.status === 404)) {
          revokeRoom(activeRoomId)
          return
        }
        const error = err instanceof Error ? err.message : 'Unable to open this conversation.'
        setThreadState(prev => prev?.roomId === activeRoomId && !archived
          ? { ...prev, loaded: true, error }
          : { roomId: activeRoomId, messages: [], loaded: true, error, history: emptyHistoryProgress })
      },
    )

    return () => {
      controller.abort()
      pendingMap.delete(activeRoomId)
    }
  }, [activeRoomId, archived, beginHistoryRead, currentUserId, historyRevision, invalidateMessageHistory, revokeRoom, workspace])

  // The broker receipt and initial history can arrive in either order.
  useEffect(() => {
    if (!registered || historyLoading) return
    const rid = registered.roomId
    const controller = new AbortController()
    const { signal } = controller
    const scan = recovery.current ?? new ChatRecovery(boundary.current)
    recovery.current = scan
    const current = () => !signal.aborted && currentSubscription.current === registered &&
      recovery.current === scan && activeRoomIdRef.current === rid &&
      !sessionEndedRef.current && !revokedRef.current.has(rid)
    let pageRead: ReturnType<typeof beginHistoryRead>
    void scan.run(rid, (index, window) => {
      pageRead = beginHistoryRead(rid)
      return api.chatMessages(rid, index, PAGE_SIZE, signal, window)
    }, (page, index) => {
      if (!current()) return
      const read = pageRead
      setThreadState(prev => prev?.roomId === rid ? {
        ...prev,
        messages: mergeChatMessages(prev.messages, page.items),
        history: recordHistoryPage(prev.history, page, read, index),
      } : prev)
    }, signal).then(head => {
      if (!current()) return
      if (head !== null) {
        caughtUp.current = true
        boundary.current = head
        recovery.current = null
      }
      setRecoveryResult({ subscription: registered, complete: head !== null })
    }).catch(error => {
      if (!current()) return
      if (error instanceof ApiError && (error.status === 403 || error.status === 404)) revokeRoom(rid)
      else setRecoveryResult({ subscription: registered, complete: false })
    })
    return () => controller.abort()
  }, [beginHistoryRead, registered, historyLoading, recoveryRevision, revokeRoom])

  // Resolve ambiguity only when live rows could have filled the last unseen
  // history rows. One small read per transition coalesces bursts of frames.
  useEffect(() => {
    if (!needsHistoryCount || activeRoomId === null || !registered) return
    const roomId = activeRoomId
    const controller = new AbortController()
    const { signal } = controller
    const current = () => !signal.aborted && activeRoomIdRef.current === roomId &&
      currentSubscription.current === registered && !sessionEndedRef.current && !revokedRef.current.has(roomId)
    const timer = window.setTimeout(() => {
      if (!current()) return
      const read = beginHistoryRead(roomId)
      void api.chatMessages(roomId, 0, 1, signal).then(page => {
        if (!current()) return
        setThreadState(prev => prev?.roomId === roomId ? {
          ...prev,
          messages: mergeChatMessages(prev.messages, page.items),
          history: recordHistoryPage(prev.history, page, read),
        } : prev)
      }).catch(error => {
        if (current() && error instanceof ApiError && (error.status === 403 || error.status === 404)) revokeRoom(roomId)
        // Keep manual pagination available when an optional count read fails.
      })
    }, HISTORY_COUNT_DELAY)
    return () => {
      window.clearTimeout(timer)
      controller.abort()
    }
  }, [activeRoomId, beginHistoryRead, needsHistoryCount, registered, revokeRoom])

  // Scroll stabilization: restore scroll position when prepending older history,
  // otherwise keep scrolled to bottom only if reader was near bottom.
  useLayoutEffect(() => {
    const el = scrollBoxRef.current
    if (!el) return
    if (prevScrollSnapshotRef.current) {
      const { row, top } = prevScrollSnapshotRef.current
      prevScrollSnapshotRef.current = null
      if (el.contains(row)) {
        el.scrollTop += row.getBoundingClientRect().top - top
        return
      }
    }
    if (stickToBottomRef.current) {
      el.scrollTop = el.scrollHeight
    }
  }, [roomsLoading, threadState])

  function handleMessagesScroll() {
    const el = scrollBoxRef.current
    if (!el || historyLoading) return
    const distanceFromBottom = el.scrollHeight - el.scrollTop - el.clientHeight
    const nearBottom = distanceFromBottom < 100
    stickToBottomRef.current = nearBottom
    if (nearBottom) setUnreadBelowRoomId(null)
  }

  async function handleLoadOlder() {
    if (!activeRoomId || loadingOlder || !olderAvailable) return
    const rid = activeRoomId
    const ownerUserId = currentUserIdRef.current
    const seq = roomLoadSeqRef.current
    const read = beginHistoryRead(rid)
    const nextPage = history.nextPage
    setLoadingOlder(true)
    try {
      const page = await api.chatMessages(rid, nextPage, PAGE_SIZE)
      if (
        currentUserIdRef.current !== ownerUserId
        || activeRoomIdRef.current !== rid
        || roomLoadSeqRef.current !== seq
        || sessionEndedRef.current || revokedRef.current.has(rid)
      ) {
        return
      }
      const el = scrollBoxRef.current
      if (el) {
        const viewportTop = el.getBoundingClientRect().top
        const row = Array.from(el.children).find(child =>
          child.classList.contains('chat-bubble-row') && child.getBoundingClientRect().bottom > viewportTop)
        if (row) prevScrollSnapshotRef.current = { row, top: row.getBoundingClientRect().top }
      }
      setThreadState((prev) => prev && prev.roomId === rid
        ? {
            ...prev,
            messages: mergeChatMessages(prev.messages, page.items),
            history: recordHistoryPage(prev.history, page, read, nextPage),
          }
        : prev)
    } catch (err) {
      prevScrollSnapshotRef.current = null
      if (currentUserIdRef.current === ownerUserId && activeRoomIdRef.current === rid && roomLoadSeqRef.current === seq) {
        if (err instanceof ApiError && (err.status === 403 || err.status === 404)) revokeRoom(rid)
        else setSendErrorState({ roomId: rid, message: 'Could not load older messages.' })
      }
    } finally {
      if (roomLoadSeqRef.current === seq) setLoadingOlder(false)
    }
  }

  function closeMessageActions() {
    const trigger = messageActions?.trigger
    setMessageActions(null)
    if (trigger?.isConnected) requestAnimationFrame(() => trigger.focus())
  }

  async function goToOriginal(id: number) {
    if (activeRoomId === null || sessionEndedRef.current) return
    const roomId = activeRoomId
    const sequence = roomLoadSeqRef.current
    const jump = () => {
      const row = scrollBoxRef.current?.querySelector<HTMLElement>(`[data-chat-message-id="${id}"]`)
      row?.scrollIntoView({ block: 'center' })
      row?.focus({ preventScroll: true })
    }
    if (byMessageId.has(id)) {
      jump()
      return
    }
    try {
      const original = await api.chatOriginal(roomId, id)
      if (!original || !mounted.current || roomLoadSeqRef.current !== sequence ||
          activeRoomIdRef.current !== roomId || sessionEndedRef.current || revokedRef.current.has(roomId)) return
      stickToBottomRef.current = false
      setThreadState(previous => previous?.roomId === roomId ? {
        ...previous, messages: mergeChatMessages(previous.messages, [original]),
      } : previous)
      requestAnimationFrame(jump)
    } catch {
      if (roomLoadSeqRef.current === sequence) setSendErrorState({ roomId, message: 'Original message unavailable.' })
    }
  }

  function handleFileChange(event: ChangeEvent<HTMLInputElement>) {
    if (!activeRoomId || !ready || composer.get(activeRoomId).upload?.status === 'pending') return
    const file = event.target.files?.[0]
    setSendErrorState(null)
    if (!file) {
      clearSelectedFile()
      return
    }
    if (!ACCEPTED_TYPES.has(file.type)) {
      clearSelectedFile()
      setSendErrorState({ roomId: activeRoomId, message: 'Only PNG, JPEG, or WebP images are supported.' })
      return
    }
    if (file.size > MAX_UPLOAD_BYTES) {
      clearSelectedFile()
      setSendErrorState({ roomId: activeRoomId, message: 'Image must be 5 MB or smaller.' })
      return
    }
    const nextUrl = URL.createObjectURL(file)
    setAttachment({ roomId: activeRoomId, file, url: nextUrl })
  }

  function togglePin(roomId: number) {
    if (!visibleRooms.some(room => room.roomId === roomId)) return
    const previous = latestPins.current
    const wasPinned = previous.includes(roomId)
    if (!wasPinned && previous.length >= MAX_MESSAGE_PINS) {
      setPinNotice('You can pin up to 4 chats. Unpin a chat to pin another.')
      return
    }
    // Update synchronously so another click can see the latest pins before React renders.
    const next = wasPinned ? previous.filter(id => id !== roomId) : [...previous, roomId]
    latestPins.current = next
    setPins(next)
    setPinNotice(writeMessagePins(currentUserId, next) ? '' : 'Pins are available until you leave this workspace.')
  }

  async function checkHistory(roomId: number) {
    const sequence = roomLoadSeqRef.current
    const original = composer.get(roomId).submission
    const isCurrent = () => mounted.current && activeRoomIdRef.current === roomId
      && roomLoadSeqRef.current === sequence && !sessionEndedRef.current && !revokedRef.current.has(roomId)
      && composer.get(roomId).submission === original
    setCheckingHistory(true)
    setHistoryNotice('')
    const read = beginHistoryRead(roomId)
    try {
      const page = await api.chatMessages(roomId, 0, PAGE_SIZE)
      if (!isCurrent()) return
      setThreadState(previous => previous?.roomId === roomId
        ? {
            ...previous,
            messages: mergeChatMessages(previous.messages, page.items),
            history: recordHistoryPage(previous.history, page, read, 0),
          }
        : previous)
      setHistoryNotice('History checked. Message status is still unconfirmed.')
    } catch (error) {
      if (!isCurrent()) return
      if (error instanceof ApiError && (error.status === 403 || error.status === 404)) revokeRoom(roomId)
      else setHistoryNotice('Could not check history. Message status is still unconfirmed.')
    } finally {
      if (isCurrent()) setCheckingHistory(false)
    }
  }

  async function handleSend(event?: FormEvent) {
    event?.preventDefault()
    if (!activeRoomId || !ready || archived) return
    const roomId = activeRoomId
    const opening = roomLoadSeqRef.current
    const animateConfirmed = (message: ChatMessageDto) => {
      if (mounted.current && activeRoomIdRef.current === roomId && roomLoadSeqRef.current === opening &&
          !sessionEndedRef.current && !revokedRef.current.has(roomId) && message.senderUserId === currentUserId) {
        setThreadState(thread => markArrival(thread, message))
      }
    }
    const current = composer.get(roomId)
    if (current.upload?.status === 'pending') return

    if (selectedFile) {
      const controller = new AbortController()
      const pending = { status: 'pending', controller } as const
      composer.update(roomId, { upload: pending })
      clearSelectedFile()
      setSendErrorState(null)
      try {
        const dto = await api.uploadChatImage(roomId, selectedFile, controller.signal, current.replyToId)
        if (!dto || dto.roomId !== roomId) throw new Error('Image save could not be verified.')
        if (composer.get(roomId).upload === pending) {
          if (dto.type === 'IMAGE') animateConfirmed(dto)
          composer.update(roomId, { upload: { status: 'saved', message: dto }, replyToId: undefined })
          if (mounted.current) {
            setRooms(previous => previous.map(room => room.roomId === roomId
              && (!room.lastAt || Date.parse(dto.createdAt) >= Date.parse(room.lastAt))
              ? { ...room, lastMessage: '[Image]', lastAt: dto.createdAt } : room))
          }
        }
      } catch (error) {
        if (composer.get(roomId).upload !== pending) return
        if (error instanceof ApiError && (error.status === 403 || error.status === 404)) {
          if (mounted.current) revokeRoom(roomId)
          else composer.revoke(roomId)
          return
        }
        const rejected = error instanceof ApiError && error.status >= 400 && error.status < 500
        composer.update(roomId, { upload: { status: 'failed', warning: rejected
          ? 'The image upload was rejected.'
          : 'The image upload could not be confirmed. Check the conversation before sending again.' } })
      }
      return
    }

    const content = current.draft?.trim()
    if (!canSendText || !content || current.submission) return
    const pending: TextSubmission = { status: 'pending', content }
    setSendErrorState(null)
    setHistoryNotice('')
    setCheckingHistory(false)
    stickToBottomRef.current = true
    composer.update(roomId, { submission: pending, draft: '' })
    try {
      const saved = await api.sendChatText(roomId, content, AbortSignal.timeout(TEXT_CONFIRMATION_TIMEOUT), current.replyToId)
      if (!saved || !Number.isSafeInteger(saved.id) || saved.id <= 0 || saved.roomId !== roomId
        || saved.senderUserId !== currentUserId || saved.type !== 'TEXT') {
        throw new Error('Message save could not be verified.')
      }
      if (composer.get(roomId).submission !== pending) return
      animateConfirmed(saved)
      composer.update(roomId, { submission: undefined, confirmedText: saved, replyToId: undefined })
      if (mounted.current) refreshInbox()
    } catch (error) {
      const latest = composer.get(roomId)
      if (latest.submission !== pending) return
      if (error instanceof ApiError && (error.status === 403 || error.status === 404)) {
        if (mounted.current) revokeRoom(roomId)
        else composer.revoke(roomId)
      } else if (error instanceof ApiError && (error.status === 400 || error.status === 422)) {
        if (latest.draft) {
          composer.update(roomId, { submission: { ...pending, status: 'rejected' } })
        } else {
          composer.update(roomId, { submission: undefined, draft: current.draft })
          if (mounted.current) setSendErrorState({ roomId, message: 'Message rejected. Your draft was restored.' })
        }
      } else {
        composer.update(roomId, { submission: { ...pending, status: 'unconfirmed' } })
      }
    }
  }

  function handleComposerKeyDown(event: KeyboardEvent<HTMLTextAreaElement>) {
    if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing && !event.repeat) {
      event.preventDefault()
      void handleSend()
    }
  }

  function handleBlockedPeer(blockedUserId: number, blockedName: string) {
    setSafetyBanner(`Blocked ${blockedName}. Future messages and discovery visibility are suppressed.`)
    if (activeRoom?.otherUserId === blockedUserId) {
      revokeRoom(activeRoom.roomId)
      navigate('/messages', { replace: true })
    }
  }

  const unavailable = Boolean(rawRoomId) && (activeRoomId === null || revoked.includes(activeRoomId) || !activeRoom && !roomsLoading && !roomsError)
  const isMobileThread = isMobile && Boolean(activeRoomId)
  const showSidebar = !isMobile || !activeRoomId
  const showThread = !isMobile || Boolean(activeRoomId)
  const badge = connectionBadge(connState === 'connected' && !synchronized
    ? (incomplete || historyError || receiptExpired ? 'disconnected' : 'connecting')
    : connState)
  const hasOlder = olderAvailable && (archived || !registered || synchronized)

  return (
    <AppShell
      title="Messages"
      hidePageHeading
      mobileThreadMode={isMobileThread}
    >
      <div className="open-conversation" ref={viewportRef}>
        <Seaside />
        {!isMobileThread && (sessionEnded || roomsLoading || roomsError) && <h1 className="app-sr-only">Messages</h1>}
        {isMobileThread && (sessionEnded || roomsLoading || roomsError) && (
          <Link to="/messages" className="btn btn--secondary btn--sm message-inbox-recovery">Back to conversations</Link>
        )}
        {safetyBanner && (
          <StatusBanner kind="info">
            <p>{safetyBanner}</p>
          </StatusBanner>
        )}

        {(connState === 'session_expired' || connState === 'forbidden') && (
          <StatusBanner kind="danger" title="Chat session ended">
            <p>{connDetail}</p>
            {connState === 'session_expired' && (
              <div className="btn-row" style={{ marginTop: '0.35rem' }}>
                <Link to="/signin?next=%2Fmessages" className="btn btn--primary btn--sm">Sign in again</Link>
              </div>
            )}
          </StatusBanner>
        )}

        {sessionEnded ? null : roomsLoading ? (
          <SkeletonCard />
        ) : roomsError ? (
          <StatusBanner kind="danger" title="Could not load conversations">
            <p>The conversation list couldn’t be refreshed.</p>
            <Button type="button" kind="secondary" onClick={() => { setRoomsLoading(true); refreshInbox() }}>Retry conversations</Button>
          </StatusBanner>
        ) : visibleRooms.length === 0 && !activeRoomId ? (
          <section className="message-empty" aria-labelledby="message-empty-heading">
            <div className="message-rail-title">
              <p>Messaging</p>
              <h1 id="message-empty-heading">Keep in touch<span>.</span></h1>
              <p>A space for meaningful conversations.</p>
            </div>
            <h2>No conversations yet</h2>
            <p>Accept a roommate or friend request to start messaging.</p>
            <div className="btn-row">
              <Link to="/requests" className="btn btn--secondary btn--sm">View requests</Link>
              <Link to="/discover" className="btn btn--primary btn--sm">Discover roommates</Link>
            </div>
          </section>
        ) : (
          <div
            className={isMobileThread ? 'chat-workspace chat-workspace--mobile-thread' : 'chat-workspace'}
            data-mobile-mode={activeRoomId ? 'thread' : 'list'}
          >
            {showSidebar && (
              <aside className="chat-sidebar" aria-label="Conversations">
                <div className="message-rail-title">
                  <p>Messaging</p>
                  <h1>Keep in touch<span>.</span></h1>
                  <p>A space for meaningful conversations.</p>
                </div>
                {quick.length > 0 && <section className="message-quick" aria-label="Current and pinned conversations">
                  <h2>Current &amp; pinned</h2>
                  <ul>
                    {quick.map(room => <li key={room.roomId}>
                      <Link to={`/messages/${room.roomId}`} aria-label={room.otherName}
                        aria-current={room.roomId === activeRoomId ? 'page' : undefined}>
                        <MessageAvatar name={room.otherName} picture={room.otherPicture} />
                        <span>{room.otherName.split(/\s+/)[0]}</span>
                      </Link>
                      {pins.includes(room.roomId) && <span className="message-pin-mark" aria-hidden="true">◆</span>}
                    </li>)}
                  </ul>
                </section>}
                <div className="message-search">
                  <input ref={searchRef} type="text" aria-label="Search conversations" placeholder="Search conversations"
                    value={query} onChange={event => setQuery(event.target.value)} />
                  {query && <button type="button" aria-label="Clear conversation search" onClick={() => {
                    setQuery('');searchRef.current?.focus()
                  }}>×</button>}
                </div>
                <div className="chat-sidebar-head">
                  <h2 className="app-h3">Conversations ({visibleMatches.length})</h2>
                </div>
                {visibleMatches.length === 0 && <p className="message-no-results" role="status">No matching conversations.</p>}
                <ul className="chat-room-list">
                  {visibleMatches.map((room) => {
                    const selected = room.roomId === activeRoomId
                    const unreadCount = room.unreadCount ?? 0
                    return (
                      <li key={room.roomId}>
                        <Link
                          to={`/messages/${room.roomId}`}
                          className="chat-room-item"
                          aria-current={selected ? 'true' : undefined}
                        >
                          <MessageAvatar picture={room.otherPicture} name={room.otherName} />
                          <div className="chat-room-meta">
                            <div className="chat-room-top">
                              <span className="chat-room-name">{room.otherName}</span>
                              {room.lastAt && (
                                <span className="app-caption">{formatRoomTime(room.lastAt)}</span>
                              )}
                              {unreadCount > 0 && (
                                <span className="chat-room-unread" title={`${unreadCount} unread`} ref={element => {
                                  if (element) badges.current.set(room.roomId, element)
                                  else badges.current.delete(room.roomId)
                                }}>
                                  <span aria-hidden="true">{unreadCount > 99 ? '99+' : unreadCount}</span>
                                  <span className="chat-room-unread-label">{unreadCount} unread {unreadCount === 1 ? 'message' : 'messages'}</span>
                                </span>
                              )}
                            </div>
                            <span className="chat-room-snippet">
                              {room.lastMessage ?? 'No messages yet'}
                            </span>
                          </div>
                        </Link>
                      </li>
                    )
                  })}
                </ul>
                <div className="message-rail-links">
                  <Link to="/friends"><FlowIcon name="people" />Connections</Link>
                  <Link to="/safety">Safety</Link>
                </div>
              </aside>
            )}

            {showThread && (
              <section className="chat-thread" aria-label="Message thread">
                {!activeRoomId || unavailable ? (
                  <div className="chat-empty-thread">
                    {unavailable ? (
                      <StatusBanner kind="danger" title="Conversation unavailable">
                        <p>This conversation is no longer available.</p>
                        {isMobile && (
                          <div className="btn-row" style={{ marginTop: '0.35rem' }}>
                            <Link to="/messages" className="btn btn--secondary btn--sm">Back to conversations</Link>
                          </div>
                        )}
                      </StatusBanner>
                    ) : (
                      <EmptyState
                        title="Select a conversation"
                        description="Choose a conversation to view history and chat in real time."
                      />
                    )}
                  </div>
                ) : (
                  <>
                    <header className="chat-thread-head">
                      <div className="chat-thread-peer">
                        {isMobile && (
                          <Link
                            to="/messages"
                            className="btn btn--secondary btn--sm"
                            aria-label="Back to conversations"
                          >
                            Back
                          </Link>
                        )}
                        {activeRoom && <MessageAvatar picture={activeRoom.otherPicture} name={activeRoom.otherName} />}
                        <div style={{ minWidth: 0 }}>
                          <h2 className="app-h3" style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                            {peerId ? (
                              <Link to={`/people/${peerId}`} style={{ textDecoration: 'none' }}>
                                {activeRoom?.otherName}
                              </Link>
                            ) : (
                              activeRoom?.otherName ?? `Room #${activeRoomId}`
                            )}
                          </h2>
                          <p className="app-caption">{archived ? 'Read-only conversation' : 'Private conversation'}</p>
                          {!archived && connDetail && (connState === 'reconnecting' || connState === 'disconnected') && (
                            <p className="app-caption">{connDetail}</p>
                          )}
                        </div>
                      </div>

                      {!archived && <div className="btn-row">
                        <span
                          className={`badge ${badge.kind === 'ok' ? 'badge--ok' : badge.kind === 'warm' ? 'badge--warm' : ''}`}
                          aria-label={`Connection status: ${badge.label}`}
                        >
                          {badge.label}
                        </span>
                        {connState === 'disconnected' && (
                          <Button
                            type="button"
                            kind="secondary"
                            size="sm"
                            onClick={() => workspace.reconnect()}
                          >
                            Reconnect
                          </Button>
                        )}
                        {activeRoom && (
                          <>
                            <Button type="button" kind="secondary" size="sm" disabled={mutePending}
                              aria-label={activeRoom.muted ? 'Unmute conversation' : 'Mute conversation'}
                              onClick={async () => {
                                setMutePending(true)
                                setMuteErrorRoom(null)
                                try {
                                  await workspace.setConversationMute(activeRoom.roomId, !activeRoom.muted)
                                } catch {
                                  setMuteErrorRoom(activeRoom.roomId)
                                  workspace.refreshInbox()
                                } finally {
                                  setMutePending(false)
                                }
                              }}>
                              {activeRoom.muted ? 'Unmute' : 'Mute'}
                            </Button>
                            <Button type="button" kind="secondary" size="sm"
                              aria-pressed={pins.includes(activeRoom.roomId)} onClick={() => togglePin(activeRoom.roomId)}>
                              {pins.includes(activeRoom.roomId) ? 'Unpin chat' : 'Pin chat'}
                            </Button>
                            <Button
                              type="button"
                              kind="ghost"
                              size="sm"
                              onClick={() => setReportOpen(true)}
                            >
                              Report
                            </Button>
                            <Button
                              type="button"
                              kind="danger"
                              size="sm"
                              onClick={() => setBlockOpen(true)}
                            >
                              Block
                            </Button>
                          </>
                        )}
                      </div>}
                    </header>

                    {activeRoom && muteErrorRoom === activeRoom.roomId && (
                      <p role="alert" className="app-caption">Could not update conversation notifications.</p>
                    )}

                    <div
                      ref={scrollBoxRef}
                      className="chat-scroll-area"
                      tabIndex={0}
                      onScroll={handleMessagesScroll}
                      role="log"
                      aria-live="polite"
                      aria-label="Chat messages"
                    >
                      {hasOlder && (
                        <div className="chat-load-older">
                          <Button
                            type="button"
                            kind="secondary"
                            size="sm"
                            loading={loadingOlder}
                            onClick={() => void handleLoadOlder()}
                          >
                            {loadingOlder ? 'Loading older...' : 'Load older messages'}
                          </Button>
                        </div>
                      )}

                      {historyLoading ? (
                        <SkeletonCard />
                      ) : historyError ? (
                        <StatusBanner kind="danger" title="Could not load message history">
                          <p>Try loading this conversation again.</p>
                          <Button type="button" kind="secondary" onClick={() => {
                            setThreadState(prev => prev && { ...prev, loaded: false, error: null })
                            setHistoryRevision(value => value + 1)
                          }}>Retry history</Button>
                        </StatusBanner>
                      ) : messages.length === 0 ? (
                        <div className="chat-empty-inline">
                          <p className="app-muted">{archived ? 'There are no messages in this conversation.' : 'No messages yet. Say hello to start planning together.'}</p>
                        </div>
                      ) : (
                        messages.map((msg) => {
                          const mine = msg.senderUserId === currentUserId
                          const sender = mine ? 'You' : archived ? 'Deleted account' : msg.senderName
                          const imgSrc = msg.type.toUpperCase() === 'IMAGE'
                            ? safeChatAttachmentUrl(archived ? '/uploads/chat-history/' + msg.roomId + '/' + msg.id : msg.attachmentUrl)
                            : null

                          return (
                            <ActionableMessage key={msg.id} message={msg} incoming={!mine}
                              enabled={!sessionEnded && !historyLoading}
                              onOpen={(message, trigger) => setMessageActions({ message, trigger })}>
                              <ChatBubble mine={mine} arrives={Boolean(threadState?.arrivals?.has(msg.id))}>
                                <div className="chat-bubble-meta">
                                  <span>{sender}</span>
                                  <span>{formatMessageTime(msg.createdAt)}</span>
                                </div>
                                {msg.type !== 'DELETED' && msg.replyToMessageId !== undefined &&
                                  <MessageQuote message={msg} original={byMessageId.get(msg.replyToMessageId)}
                                    onNavigate={id => void goToOriginal(id)} />}
                                {msg.type === 'DELETED' ? (
                                  <p className="chat-bubble-text chat-message-deleted">Message deleted</p>
                                ) : imgSrc ? (
                                  <MessageImage key={imgSrc} src={imgSrc} sender={sender} />
                                ) : msg.type.toUpperCase() === 'IMAGE' ? (
                                  <p className="chat-bubble-text">[Unavailable image attachment]</p>
                                ) : (
                                  <p className="chat-bubble-text">{msg.content}</p>
                                )}
                              </ChatBubble>
                            </ActionableMessage>
                          )
                        })
                      )}
                    </div>

                    {(incomplete || (waitingForReceipt && receiptExpired)) && (
                      <StatusBanner kind="warning">
                        <p>{incomplete ? 'Some messages may be missing.' : 'Live delivery could not be confirmed.'}</p>
                        <Button type="button" kind="secondary" size="sm" onClick={() => {
                          if (incomplete) {
                            setRecoveryResult(null)
                            setRecoveryRevision(value => value + 1)
                          } else {
                            setReceiptExpired(false)
                            workspace.reconnect()
                          }
                        }}>{incomplete ? 'Retry history' : 'Reconnect'}</Button>
                      </StatusBanner>
                    )}

                    {unreadBelow && (
                      <div className="chat-jump-wrap">
                        <Button
                          type="button"
                          kind="secondary"
                          size="sm"
                          onClick={() => {
                            stickToBottomRef.current = true
                            setUnreadBelowRoomId(null)
                            if (scrollBoxRef.current) {
                              scrollBoxRef.current.scrollTop = scrollBoxRef.current.scrollHeight
                            }
                          }}
                        >
                          Jump to latest
                        </Button>
                      </div>
                    )}

                    {messageActions && activeRoomId === messageActions.message.roomId && (
                      <ChatMessageActions key={messageActions.message.id} message={messageActions.message}
                        mine={messageActions.message.senderUserId === currentUserId} archived={archived}
                        onClose={closeMessageActions} onReply={() => {
                          composer.update(messageActions.message.roomId, { replyToId: messageActions.message.id })
                          setMessageActions(null)
                          requestAnimationFrame(() => document.getElementById('chat-message-input')?.focus())
                        }}
                        onDelete={async (everyone, signal) => {
                          const { roomId, id } = messageActions.message
                          await api.deleteChatMessage(roomId, id, everyone, signal)
                          if (signal.aborted || !mounted.current) return
                          if (composer.get(roomId).replyToId === id) composer.update(roomId, { replyToId: undefined })
                          invalidateMessageHistory(roomId)
                          refreshInbox()
                          requestAnimationFrame(() => scrollBoxRef.current?.focus())
                        }} />
                    )}

                    {!archived && <form className="chat-composer" onSubmit={(event) => void handleSend(event)}>
                      {sendError && (
                        <StatusBanner kind="danger">
                          <p>{sendError}</p>
                        </StatusBanner>
                      )}

                      {pinNotice && <p className="app-caption" role="status">{pinNotice}</p>}
                      {upload && upload.status !== 'pending' && (
                        <div className="message-upload-notice">
                          <p role={upload.status === 'failed' ? 'alert' : 'status'}>
                            {upload.status === 'failed' ? upload.warning : 'Image sent.'}
                          </p>
                          <button type="button" onClick={() => {
                            composer.update(activeRoomId, { upload: undefined })
                            document.getElementById('chat-image-input')?.focus()
                          }}>Dismiss<span className="app-sr-only"> upload notice</span></button>
                        </div>
                      )}
                      {submission?.status === 'pending' && <p role="status" className="message-submission-pending">Submitting message…</p>}
                      {submission && submission.status !== 'pending' && <div className="message-submission">
                        <p role="status">{submission.status === 'rejected' ? 'Message rejected.' : 'Message status unconfirmed.'}</p>
                        {submission.status === 'unconfirmed' && <button type="button" disabled={!ready || checkingHistory}
                          onClick={() => void checkHistory(activeRoomId)}>
                          {checkingHistory ? 'Checking history…' : 'Check history'}
                        </button>}
                        {historyNotice && <p className="message-history-notice" role="status">{historyNotice}</p>}
                        <FluidDetails key={activeRoomId}>
                          <summary>{submission.status === 'rejected' ? 'Review rejected text' : 'Review unconfirmed text'}</summary>
                          <div className="message-submission-details">
                            <p className="message-submitted-text">{submission.content}</p>
                            <p>{submission.status === 'rejected'
                              ? 'The server rejected this attempt. Keep the text or discard the local copy before sending more.'
                              : 'The server may have saved this message. Sending it again may create a duplicate.'}</p>
                            <div className="btn-row">
                              <button type="button" disabled={Boolean(draft)}
                                onClick={() => composer.update(activeRoomId, { draft: submission.content })}>
                                Copy to empty draft
                              </button>
                              <button type="button" disabled={!ready} onClick={event => setDiscardRequest({
                                roomId: activeRoomId, submission, trigger: event.currentTarget,
                              })}>{submission.status === 'rejected' ? 'Discard rejected text' : 'Discard unconfirmed text'}</button>
                            </div>
                          </div>
                        </FluidDetails>
                      </div>}
                      {selectedFile && previewUrl && (
                        <div className="chat-preview-bar">
                          <img src={previewUrl} alt="Selected upload preview" className="chat-preview-thumb" />
                          <span className="app-caption" style={{ flex: 1, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                            {selectedFile.name}
                          </span>
                          <Button type="button" kind="ghost" size="sm" onClick={clearSelectedFile}>
                            Remove
                          </Button>
                        </div>
                      )}

                      {replyToId !== undefined && <div>
                        {replyTarget && replyTarget.type !== 'DELETED' ? <DraftQuote message={replyTarget}
                          onClear={() => composer.update(activeRoomId, { replyToId: undefined })} /> :
                          <Button type="button" kind="ghost" size="sm"
                            onClick={() => composer.update(activeRoomId, { replyToId: undefined })}>Cancel unavailable reply</Button>}
                      </div>}
                      <div className="chat-composer-row">
                        <label className="btn btn--secondary btn--sm chat-attach-btn" htmlFor="chat-image-input">
                          Image
                          <input
                            ref={fileInputRef}
                            id="chat-image-input"
                            type="file"
                            accept="image/png,image/jpeg,image/webp"
                            disabled={uploadingImage || !ready}
                            onChange={handleFileChange}
                          />
                        </label>

                        <textarea
                          id="chat-message-input"
                          aria-label="Message text"
                          className="input chat-composer-input"
                          rows={1}
                          maxLength={2000}
                          placeholder={isMobile ? 'Message...' : 'Write a message…'}
                          disabled={uploadingImage || !ready}
                          value={draft}
                          onChange={(event) => {
                            const text = event.currentTarget.value
                            composer.update(activeRoomId, { draft: text })
                          }}
                          onKeyDown={handleComposerKeyDown}
                        />

                        <Button
                          type="submit"
                          size="sm"
                          loading={uploadingImage}
                          disabled={!ready || uploadingImage || (!selectedFile && !canSendText)}
                        >
                          {uploadingImage ? 'Sending...' : selectedFile ? 'Send image' : 'Send'}
                        </Button>
                      </div>
                    </form>}

                    {!archived && discardRequest && (
                      <DiscardSubmissionDialog rejected={discardRequest.submission.status === 'rejected'} onDecision={confirmed => {
                        const { roomId, submission: original, trigger } = discardRequest
                        setDiscardRequest(null)
                        if (!mounted.current || sessionEndedRef.current || revokedRef.current.has(roomId)
                          || activeRoomIdRef.current !== roomId || composer.get(roomId).submission !== original) return
                        if (!confirmed) {
                          trigger.focus()
                          return
                        }
                        composer.update(roomId, { submission: undefined })
                        setHistoryNotice('')
                        setCheckingHistory(false)
                        document.getElementById('chat-message-input')?.focus()
                      }} />
                    )}
                    {activeRoom && peerId && (
                      <>
                        <BlockUserDialog
                          open={blockOpen}
                          userId={peerId}
                          userName={activeRoom.otherName}
                          onClose={() => setBlockOpen(false)}
                          onBlocked={() => handleBlockedPeer(peerId, activeRoom.otherName)}
                        />
                        <ReportUserDialog
                          open={reportOpen}
                          userId={peerId}
                          userName={activeRoom.otherName}
                          onClose={() => setReportOpen(false)}
                          onReported={() => setSafetyBanner(`Report submitted for ${activeRoom.otherName}.`)}
                        />
                      </>
                    )}
                  </>
                )}
              </section>
            )}
          </div>
        )}
      </div>
    </AppShell>
  )
}
