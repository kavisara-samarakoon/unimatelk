import { Client, type IMessage, type StompSubscription } from '@stomp/stompjs'
import type { ChatMessageDto } from './api'

export type StompConnectionState =
  | 'idle'
  | 'connecting'
  | 'connected'
  | 'reconnecting'
  | 'disconnected'
  | 'session_expired'
  | 'forbidden'

const MAX_AUTO_RECONNECTS = 4
const BASE_RETRY_MS = 1500

// History stores whole seconds. Compare live timestamps at the same precision
// so a later frame cannot sort before a rounded-up history row.
export function compareChatMessages(a: ChatMessageDto, b: ChatMessageDto): number {
  const timeA = Math.round((Date.parse(a.createdAt) || 0) / 1000)
  const timeB = Math.round((Date.parse(b.createdAt) || 0) / 1000)
  return timeA - timeB || a.id - b.id
}

export function mergeChatMessages(
  existing: readonly ChatMessageDto[],
  incoming: readonly ChatMessageDto[],
): ChatMessageDto[] {
  const byId = new Map<number, ChatMessageDto>()
  for (const msg of existing) {
    if (typeof msg.id === 'number' && Number.isFinite(msg.id)) {
      byId.set(msg.id, msg)
    }
  }
  for (const msg of incoming) {
    if (typeof msg.id === 'number' && Number.isFinite(msg.id)) {
      const previous = byId.get(msg.id)
      if (previous?.type === 'DELETED' && msg.type !== 'DELETED') continue
      byId.set(msg.id, msg)
    }
  }
  return [...byId.values()].sort(compareChatMessages)
}

export function buildSameOriginWsUrl(): string {
  if (typeof window === 'undefined') return 'ws://127.0.0.1/ws/websocket'
  const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:'
  return `${protocol}//${window.location.host}/ws/websocket`
}

export function computeReconnectDelay(attempt: number): number {
  return BASE_RETRY_MS * Math.pow(2, Math.max(0, attempt - 1))
}

export type ChatInboxSignal =
  | { event: 'INBOX_CHANGED' }
  | { event: 'INBOX_REFRESH' }
  | { event: 'INBOX_MESSAGE'; roomId: number; messageId: number }

export type RoomSubscription = { roomId: number; id: string }

export type ChatTransportCallbacks = {
  userId: number
  onRoomReady: (subscription: RoomSubscription | null) => void
  onStateChange: (state: StompConnectionState, detail?: string) => void
  onMessage: (message: ChatMessageDto) => void
  onHistoryChanged?: (roomId: number) => void
  onInboxReady?: (ready: boolean) => void
  onInboxSignal?: (signal: ChatInboxSignal) => void
  verifySession: () => Promise<200 | 401 | 403 | null>
  webSocketFactory?: () => WebSocket
}

export type ChatTransportHandle = {
  setRoom: (roomId: number | null) => void
  reconnect: () => void
  disconnect: () => Promise<void>
}

export function createChatTransport(callbacks: ChatTransportCallbacks): ChatTransportHandle {
  let disposed = false
  let activeRoomId: number | null = null
  let inbox: StompSubscription | null = null
  let inboxConfirmed = false
  const subscriptions = new Map<number, StompSubscription>()
  const confirmed = new Map<number, RoomSubscription>()
  let subscriptionSequence = 0
  let interruptedClient: Client | null = null
  let reconnectAttempts = 0
  let reconnectTimer: ReturnType<typeof setTimeout> | null = null
  let client: Client | null = null

  function clearRetryTimer() {
    if (reconnectTimer !== null) {
      clearTimeout(reconnectTimer)
      reconnectTimer = null
    }
  }

  function unsubscribe(roomId: number, subscription: StompSubscription) {
    subscriptions.delete(roomId)
    confirmed.delete(roomId)
    if (activeRoomId === roomId) callbacks.onRoomReady(null)
    try {
      subscription.unsubscribe()
    } catch {
      // Ignore already-closed transport during teardown.
    }
  }

  function clearSubscriptions() {
    const prior = inbox
    inbox = null
    inboxConfirmed = false
    if (prior) {
      callbacks.onInboxReady?.(false)
      try { prior.unsubscribe() } catch { /* The old transport may already be closed. */ }
    }
    subscriptions.forEach((subscription, roomId) => unsubscribe(roomId, subscription))
  }

  function bindInbox(stompClient: Client) {
    const id = `inbox-${callbacks.userId}-${++subscriptionSequence}`
    const subscription = stompClient.subscribe(`/topic/chat-inbox/${callbacks.userId}`, frame => {
      if (disposed || client !== stompClient || interruptedClient === stompClient || inbox !== subscription) return
      try {
        const parsed = JSON.parse(frame.body) as ChatInboxSignal
        if (parsed?.event === 'INBOX_CHANGED' || parsed?.event === 'INBOX_REFRESH') {
          callbacks.onInboxSignal?.({ event: parsed.event })
        }
        if (parsed?.event === 'INBOX_MESSAGE' && Number.isSafeInteger(parsed.roomId) && parsed.roomId > 0
            && Number.isSafeInteger(parsed.messageId) && parsed.messageId > 0) callbacks.onInboxSignal?.(parsed)
      } catch {
        // An invalid signal cannot add a notification or change the active chat.
      }
    }, { id, receipt: id })
    inbox = subscription
  }

  function bindSubscription(stompClient: Client, roomId: number) {
    // Never reuse a subscription token, including across reconnects and room switches.
    const id = `room-${roomId}-${++subscriptionSequence}`
    const subscription = stompClient.subscribe(`/topic/rooms/${roomId}`, (frame: IMessage) => {
      if (disposed || client !== stompClient || subscriptions.get(roomId) !== subscription) return
      try {
        const parsed = JSON.parse(frame.body) as ChatMessageDto & { event?: string }
        if (parsed?.roomId === roomId && parsed.event === 'HISTORY_CHANGED') {
          callbacks.onHistoryChanged?.(roomId)
          return
        }
        if (parsed && typeof parsed.id === 'number' && parsed.roomId === roomId) {
          callbacks.onMessage(parsed)
        }
      } catch {
        // Ignore malformed payloads instead of breaking live listener.
      }
    }, { id, receipt: id })
    subscriptions.set(roomId, subscription)
  }

  function syncSubscriptions() {
    if (!client?.connected || interruptedClient === client) return
    const desired = new Set<number>()
    if (activeRoomId !== null) desired.add(activeRoomId)
    subscriptions.forEach((subscription, roomId) => {
      if (!desired.has(roomId)) unsubscribe(roomId, subscription)
    })
    for (const roomId of desired) {
      if (!subscriptions.has(roomId)) bindSubscription(client, roomId)
    }
  }

  function buildAndActivateClient() {
    if (disposed) return
    clearRetryTimer()
    callbacks.onStateChange(reconnectAttempts > 0 ? 'reconnecting' : 'connecting')

    const nextClient = new Client({
      webSocketFactory: callbacks.webSocketFactory ?? (() => new WebSocket(buildSameOriginWsUrl())),
      reconnectDelay: 0, // Managed explicitly so retries remain strictly bounded.
      heartbeatIncoming: 10000,
      heartbeatOutgoing: 10000,
      onConnect: () => {
        if (disposed || client !== nextClient) return
        reconnectAttempts = 0
        if (callbacks.onInboxSignal) bindInbox(nextClient)
        syncSubscriptions()
        callbacks.onStateChange('connected')
      },
      onUnhandledReceipt: frame => {
        if (disposed || client !== nextClient || interruptedClient === nextClient) return
        const id = frame.headers['receipt-id']
        if (id && inbox?.id === id) {
          if (!inboxConfirmed) {
            inboxConfirmed = true
            callbacks.onInboxReady?.(true)
          }
          return
        }
        const roomId = Number(id?.split('-')[1])
        if (!id || subscriptions.get(roomId)?.id !== id || confirmed.has(roomId)) return
        const ready = { roomId, id }
        confirmed.set(roomId, ready)
        if (activeRoomId === roomId) callbacks.onRoomReady(ready)
      },
      onStompError: (frame) => {
        if (disposed || client !== nextClient) return
        const msg = frame.headers['message'] || 'Messaging access denied or unavailable.'
        void handleConnectionInterruption(nextClient, msg)
      },
      onWebSocketClose: () => {
        if (disposed || client !== nextClient) return
        void handleConnectionInterruption(nextClient)
      },
    })

    client = nextClient
    interruptedClient = null
    nextClient.activate()
  }

  async function handleConnectionInterruption(source: Client, reason?: string) {
    if (disposed || client !== source || interruptedClient === source) return
    interruptedClient = source
    clearSubscriptions()
    const authStatus = await callbacks.verifySession()
    if (disposed || client !== source) return
    void source.deactivate()

    if (authStatus === 401) {
      callbacks.onStateChange('session_expired', 'Your session expired. Sign in again to resume chat.')
      return
    }
    if (authStatus === 403) {
      callbacks.onStateChange('forbidden', 'Account restricted from messaging.')
      return
    }

    if (reconnectAttempts >= MAX_AUTO_RECONNECTS) {
      callbacks.onStateChange(
        'disconnected',
        reason ?? 'Live connection closed. Select Reconnect to try again.',
      )
      return
    }

    reconnectAttempts += 1
    const delay = computeReconnectDelay(reconnectAttempts)
    callbacks.onStateChange('reconnecting', `Reconnecting (${reconnectAttempts}/${MAX_AUTO_RECONNECTS})...`)
    clearRetryTimer()
    reconnectTimer = setTimeout(() => {
      if (!disposed) buildAndActivateClient()
    }, delay)
  }

  buildAndActivateClient()

  return {
    setRoom(roomId: number | null) {
      if (disposed || roomId === activeRoomId) return
      if (roomId !== null && (!Number.isSafeInteger(roomId) || roomId <= 0)) {
        throw new Error('Select a valid conversation room.')
      }
      activeRoomId = roomId
      syncSubscriptions()
      callbacks.onRoomReady(roomId === null ? null : confirmed.get(roomId) ?? null)
    },
    reconnect() {
      if (disposed) return
      reconnectAttempts = 0
      const oldClient = client
      client = null
      clearSubscriptions()
      if (oldClient) {
        void oldClient.deactivate()
      }
      buildAndActivateClient()
    },
    async disconnect() {
      disposed = true
      activeRoomId = null
      clearRetryTimer()
      clearSubscriptions()
      const current = client
      client = null
      if (current) {
        await current.deactivate()
      }
    },
  }
}
