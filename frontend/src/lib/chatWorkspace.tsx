import { createContext, useContext, useEffect, useLayoutEffect, useState, useSyncExternalStore, type ReactNode } from 'react'
import { matchPath, useLocation } from 'react-router'
import { api, ApiError, type ChatRoomCard } from './api'
import { createChatTransport, type ChatInboxSignal, type ChatTransportCallbacks, type ChatTransportHandle, type RoomSubscription, type StompConnectionState } from './chatStomp'
import { appendFloatingMessages, eligibleFloatingRoom, eligibleUnreadRoom, floatingMessage, FloatingInboxBaseline, TOAST_LIMIT, type FloatingMessage } from './floatingMessages'
import { useSession } from './session'
import { FloatingMessageNotice } from '../components/FloatingMessageNotice'

type Incoming = Extract<ChatInboxSignal, { event: 'INBOX_MESSAGE' }>
type ThreadObserver = Pick<ChatTransportCallbacks, 'onRoomReady' | 'onStateChange' | 'onMessage' | 'onHistoryChanged'> & {
  onInboxMessage: (message: { roomId: number; id: number }) => void
}
type InboxSnapshot = { rooms: ChatRoomCard[]; loaded: boolean; error: string | null }
const INITIAL_INBOX: InboxSnapshot = { rooms: [], loaded: false, error: null }
const EMPTY_QUEUE: readonly FloatingMessage[] = []
const EVENT_BUFFER_LIMIT = 32

function createChatWorkspace(userId: number) {
  let transport: ChatTransportHandle | null = null
  let observer: ThreadObserver | null = null
  let connection: StompConnectionState = 'idle'
  let detail: string | undefined
  let readyRoom: RoomSubscription | null = null
  let viewedRoom: number | null = null
  let inbox: InboxSnapshot = INITIAL_INBOX
  let queue: readonly FloatingMessage[] = EMPTY_QUEUE
  let inboxReady = false
  let needsBaseline = true
  let scope = 0
  let running = false
  let pending = new Map<number, Incoming>()
  let refreshTimer: number | undefined
  let refreshAgain = false
  let fetchScope: AbortController | null = null
  const baseline = new FloatingInboxBaseline()
  const inboxListeners = new Set<() => void>()
  const noticesListeners = new Set<() => void>()

  function setNotices(next: readonly FloatingMessage[]) {
    if (queue === next || (queue.length === next.length && queue.every((item, index) => item === next[index]))) return
    queue = next
    noticesListeners.forEach(listener => listener())
  }

  function setInbox(next: InboxSnapshot) {
    inbox = next
    inboxListeners.forEach(listener => listener())
  }

  function invalidateFeed() {
    scope++
    needsBaseline = true
    pending.clear()
    setNotices(EMPTY_QUEUE)
    fetchScope?.abort()
  }

  function refreshInbox() {
    if (!running || connection === 'session_expired' || connection === 'forbidden'
        || refreshTimer !== undefined) return
    if (fetchScope) {
      refreshAgain = true
      return
    }
    refreshTimer = window.setTimeout(() => {
      refreshTimer = undefined
      void loadInbox()
    }, 100)
  }

  async function loadInbox() {
    const controller = new AbortController()
    fetchScope = controller
    const generation = scope
    const current = () => running && scope === generation && !controller.signal.aborted
    const takingBaseline = inboxReady && needsBaseline
    const events = [...pending.values()]
    pending = new Map()
    try {
      const rooms = await api.chatRooms(controller.signal)
      if (!current()) return
      if (takingBaseline) {
        baseline.reset(rooms)
        needsBaseline = false
      }
      const byRoom = new Map(rooms.map(room => [room.roomId, room]))
      setNotices(queue.filter(item => eligibleFloatingRoom(byRoom.get(item.roomId), viewedRoom, item.id)))
      const unreadEvents = events.filter(event => eligibleUnreadRoom(byRoom.get(event.roomId), viewedRoom, event.messageId))
      for (const event of unreadEvents) observer?.onInboxMessage({ roomId: event.roomId, id: event.messageId })
      const candidates = unreadEvents.filter(event => !byRoom.get(event.roomId)?.muted)
      setInbox({ rooms, loaded: true, error: null })
      if (!inboxReady || needsBaseline || takingBaseline || document.hidden || !candidates.length) return
      const latest = candidates.sort((a, b) => b.messageId - a.messageId).slice(0, TOAST_LIMIT)
      const notices = await Promise.all(latest.map(async event => {
        try {
          const message = await api.chatOriginal(event.roomId, event.messageId, controller.signal)
          const room = byRoom.get(event.roomId)
          if (!room || !eligibleFloatingRoom(room, viewedRoom, event.messageId)) return null
          return floatingMessage(room, event, message, userId)
        } catch {
          // The sender can be blocked, or the message removed, between inbox and preview reads.
          return null
        }
      }))
      if (current() && inboxReady && !document.hidden) {
        setNotices(appendFloatingMessages(queue, notices.filter((item): item is FloatingMessage => item !== null && item.roomId !== viewedRoom)))
      }
    } catch (failure) {
      if (!current()) return
      if (failure instanceof ApiError && failure.status === 401) return
      setNotices(EMPTY_QUEUE)
      setInbox({ ...inbox, loaded: true, error: failure instanceof Error ? failure.message : 'Unable to load conversations.' })
    } finally {
      if (fetchScope === controller) {
        if (!current() && running && inboxReady && !needsBaseline) {
          for (const event of events) {
            if (pending.size >= EVENT_BUFFER_LIMIT) break
            pending.set(event.messageId, event)
          }
        }
        fetchScope = null
        if (refreshAgain) {
          refreshAgain = false
          refreshInbox()
        }
      }
    }
  }

  function onSignal(signal: ChatInboxSignal) {
    if (!running) return
    if (signal.event === 'INBOX_CHANGED' || signal.event === 'INBOX_REFRESH') {
      // A change to visibility, preferences or read state can invalidate a preview in flight.
      scope++
      if (signal.event === 'INBOX_CHANGED') setNotices(EMPTY_QUEUE)
      fetchScope?.abort()
      refreshInbox()
      return
    }
    if (inboxReady && !needsBaseline && !document.hidden && baseline.accept(signal)
        && signal.roomId !== viewedRoom) {
      pending.set(signal.messageId, signal)
      if (pending.size > EVENT_BUFFER_LIMIT) {
        const oldest = pending.keys().next().value
        if (oldest !== undefined) pending.delete(oldest)
      }
    }
    refreshInbox()
  }

  function reconcileVisibility() {
    if (document.hidden) {
      invalidateFeed()
      return
    }
    refreshInbox()
  }

  return {
    start() {
      running = true
      scope++
      const handle = createChatTransport({
        userId,
        onRoomReady(value) {
          if (!running) return
          readyRoom = value
          observer?.onRoomReady(value)
        },
        onStateChange(state, reason) {
          if (!running) return
          connection = state
          detail = reason
          if (state === 'session_expired' || state === 'forbidden') {
            invalidateFeed()
            setInbox(INITIAL_INBOX)
          }
          observer?.onStateChange(state, reason)
          if (state === 'connected' || state === 'reconnecting' || state === 'disconnected') refreshInbox()
        },
        onMessage: (message) => { if (running) observer?.onMessage(message) },
        onHistoryChanged: (roomId) => {
          if (!running) return
          observer?.onHistoryChanged?.(roomId)
          refreshInbox()
        },
        onInboxReady(ready) {
          if (!running) return
          inboxReady = ready
          invalidateFeed()
          if (ready) refreshInbox()
        },
        onInboxSignal: onSignal,
        verifySession: async () => {
          try {
            await api.verifyWorkspaceSession()
            return 200
          } catch (failure) {
            if (failure instanceof ApiError && failure.status === 403) return 403
            return failure instanceof ApiError && failure.status === 401 ? 401 : null
          }
        },
      })
      transport = handle
      refreshInbox()
      const interval = window.setInterval(reconcileVisibility, 30_000)
      window.addEventListener('focus', reconcileVisibility)
      document.addEventListener('visibilitychange', reconcileVisibility)
      return () => {
        running = false
        inboxReady = false
        invalidateFeed()
        window.clearInterval(interval)
        window.clearTimeout(refreshTimer)
        refreshTimer = undefined
        fetchScope = null
        refreshAgain = false
        readyRoom = null
        transport = null
        window.removeEventListener('focus', reconcileVisibility)
        document.removeEventListener('visibilitychange', reconcileVisibility)
        void handle.disconnect()
      }
    },
    observation(listener: ThreadObserver) {
      observer = listener
      listener.onStateChange(connection, detail)
      listener.onRoomReady(readyRoom)
      return () => { if (observer === listener) observer = null }
    },
    selectRoom(roomId: number | null) { transport?.setRoom(roomId) },
    reconnect() { transport?.reconnect() },
    view(roomId: number | null) {
      viewedRoom = roomId
      setNotices(queue.filter(item => item.roomId !== viewedRoom))
    },
    refreshInbox,
    async setConversationMute(roomId: number, muted: boolean) {
      await api.setConversationMute(roomId, muted)
      if (!running) return
      if (muted) {
        pending.forEach((event, id) => { if (event.roomId === roomId) pending.delete(id) })
        setNotices(queue.filter(item => item.roomId !== roomId))
      }
      setInbox({ ...inbox, rooms: inbox.rooms.map(room => room.roomId === roomId ? { ...room, muted } : room) })
      onSignal({ event: 'INBOX_REFRESH' })
    },
    inbox: () => inbox,
    notices: () => queue,
    subscribeInbox(listener: () => void) {
      inboxListeners.add(listener)
      return () => { inboxListeners.delete(listener) }
    },
    subscribeNotices(listener: () => void) {
      noticesListeners.add(listener)
      return () => { noticesListeners.delete(listener) }
    },
    dismiss(id: number) { setNotices(queue.filter(item => item.id !== id)) },
  }
}

type Workspace = ReturnType<typeof createChatWorkspace>
const WorkspaceContext = createContext<Workspace | null>(null)

export function ChatWorkspaceProvider({ children }: { children: ReactNode }) {
  const session = useSession()
  const { pathname } = useLocation()
  // Authentication forms swap out the entry shell after sign-in. Start the
  // workspace transport on the destination route, not during that redirect.
  const entryForm = /^\/(?:signin|register|forgot-password|reset-password)\/?$/i.test(pathname)
  const owner = entryForm ? 0 : session.user?.userId ?? 0
  return <OwnedWorkspace key={owner} userId={owner}>
    {children}
  </OwnedWorkspace>
}

function OwnedWorkspace({ userId, children }: { userId: number; children: ReactNode }) {
  const { pathname } = useLocation()
  const [workspace] = useState(() => createChatWorkspace(userId))
  const raw = matchPath('/messages/:roomId', pathname)?.params.roomId
  const candidate = raw && /^[1-9]\d*$/.test(raw) ? Number(raw) : null
  const room = candidate && Number.isSafeInteger(candidate) ? candidate : null
  useLayoutEffect(() => workspace.view(room), [room, workspace])
  useEffect(() => userId ? workspace.start() : undefined, [userId, workspace])
  return <WorkspaceContext.Provider value={workspace}>
    {children}
    {userId > 0 && <WorkspaceNotices workspace={workspace} />}
  </WorkspaceContext.Provider>
}

function WorkspaceNotices({ workspace }: { workspace: Workspace }) {
  const notices = useSyncExternalStore(workspace.subscribeNotices, workspace.notices)
  return <FloatingMessageNotice notice={notices[0]} onDismiss={workspace.dismiss} />
}

export function useChatWorkspace() {
  const workspace = useContext(WorkspaceContext)
  if (!workspace) throw new Error('Missing chat workspace provider')
  return workspace
}
