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

/**
 * Deduplicate messages by server ID and sort chronologically (oldest -> newest)
 * by createdAt ascending, breaking ties by message id ascending.
 */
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
      byId.set(msg.id, msg)
    }
  }
  return [...byId.values()].sort((a, b) => {
    const timeA = Date.parse(a.createdAt || '') || 0
    const timeB = Date.parse(b.createdAt || '') || 0
    if (timeA !== timeB) return timeA - timeB
    return a.id - b.id
  })
}

export function buildSameOriginWsUrl(): string {
  if (typeof window === 'undefined') return 'ws://127.0.0.1/ws/websocket'
  const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:'
  return `${protocol}//${window.location.host}/ws/websocket`
}

export function computeReconnectDelay(attempt: number): number {
  return BASE_RETRY_MS * Math.pow(2, Math.max(0, attempt - 1))
}

export type ChatTransportCallbacks = {
  userId: number
  onStateChange: (state: StompConnectionState, detail?: string) => void
  onMessage: (message: ChatMessageDto) => void
  verifySession: () => Promise<200 | 401 | 403 | null>
  webSocketFactory?: () => WebSocket
}

export type ChatTransportHandle = {
  setRoom: (roomId: number | null) => void
  setInboxRooms: (roomIds: readonly number[]) => void
  sendText: (roomId: number, content: string) => void
  reconnect: () => void
  disconnect: () => Promise<void>
}

export function createChatTransport(callbacks: ChatTransportCallbacks): ChatTransportHandle {
  let disposed = false
  let activeRoomId: number | null = null
  let inboxRoomIds: readonly number[] = []
  const subscriptions = new Map<number, StompSubscription>()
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
    try {
      subscription.unsubscribe()
    } catch {
      // Ignore already-closed transport during teardown.
    }
  }

  function clearSubscriptions() {
    subscriptions.forEach((subscription, roomId) => unsubscribe(roomId, subscription))
  }

  function bindSubscription(stompClient: Client, roomId: number) {
    const subscription = stompClient.subscribe(`/topic/rooms/${roomId}`, (frame: IMessage) => {
      if (disposed || client !== stompClient || subscriptions.get(roomId) !== subscription) return
      try {
        const parsed = JSON.parse(frame.body) as ChatMessageDto
        if (parsed && typeof parsed.id === 'number' && parsed.roomId === roomId) {
          callbacks.onMessage(parsed)
        }
      } catch {
        // Ignore malformed payloads instead of breaking live listener.
      }
    })
    subscriptions.set(roomId, subscription)
  }

  function syncSubscriptions() {
    if (!client?.connected || interruptedClient === client) return
    const desired = new Set(inboxRoomIds)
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
        syncSubscriptions()
        callbacks.onStateChange('connected')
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
    },
    setInboxRooms(roomIds: readonly number[]) {
      if (disposed) return
      inboxRoomIds = roomIds
      syncSubscriptions()
    },
    sendText(roomId: number, content: string) {
      if (disposed || !client || !client.connected || interruptedClient === client) {
        throw new Error('Live connection is not ready yet.')
      }
      if (activeRoomId !== roomId) {
        throw new Error('Select a valid conversation room.')
      }
      const trimmed = content.trim()
      if (!trimmed) {
        throw new Error('Enter a message before sending.')
      }
      if (trimmed.length > 2000) {
        throw new Error('Messages may contain at most 2,000 characters.')
      }
      client.publish({
        destination: `/app/chat.send/${roomId}`,
        body: JSON.stringify({ content: trimmed }),
      })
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
