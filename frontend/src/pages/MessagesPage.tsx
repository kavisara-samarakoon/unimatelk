import {
  useCallback,
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
  type ChangeEvent,
  type FormEvent,
  type KeyboardEvent,
} from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { AppShell } from '../components/AppShell'
import { BlockUserDialog, ReportUserDialog } from '../components/SafetyModals'
import { Avatar, Button, EmptyState, SkeletonCard, StatusBanner } from '../components/ui'
import {
  api,
  ApiError,
  type ChatMessageDto,
  type ChatRoomCard,
} from '../lib/api'
import {
  createChatTransport,
  mergeChatMessages,
  type ChatTransportHandle,
  type StompConnectionState,
} from '../lib/chatStomp'
import { safeAvatarUrl, safeChatAttachmentUrl } from '../lib/media'
import { useSession } from '../lib/session'

const PAGE_SIZE = 30
const MAX_UPLOAD_BYTES = 5 * 1024 * 1024
const ACCEPTED_TYPES = new Set(['image/png', 'image/jpeg', 'image/webp'])
const COMPACT_QUERY = '(max-width: 960px)'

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

export function MessagesPage() {
  const { roomId: rawRoomId } = useParams()
  const navigate = useNavigate()
  const session = useSession()
  const currentUserId = session.status === 'authenticated' ? session.user.userId : 0

  const parsedRoomId = rawRoomId ? Number(rawRoomId) : null
  const activeRoomId = parsedRoomId && Number.isInteger(parsedRoomId) && parsedRoomId > 0 ? parsedRoomId : null

  const [isMobile, setIsMobile] = useState(() =>
    typeof window !== 'undefined' ? window.matchMedia(COMPACT_QUERY).matches : false,
  )

  const [rooms, setRooms] = useState<ChatRoomCard[]>([])
  const [roomsLoading, setRoomsLoading] = useState(true)
  const [roomsError, setRoomsError] = useState<string | null>(null)

  const [threadState, setThreadState] = useState<{
    roomId: number
    messages: ChatMessageDto[]
    error: string | null
    nextPage: number
    total: number
  } | null>(null)
  const [loadingOlder, setLoadingOlder] = useState(false)

  const [connState, setConnState] = useState<StompConnectionState>('idle')
  const [connDetail, setConnDetail] = useState<string | null>(null)

  const [draft, setDraft] = useState('')
  const [attachment, setAttachment] = useState<{ roomId: number; file: File; url: string } | null>(null)
  const [uploadingImage, setUploadingImage] = useState(false)
  const [sendErrorState, setSendErrorState] = useState<{ roomId: number; message: string } | null>(null)
  const [safetyBanner, setSafetyBanner] = useState<string | null>(null)

  const [blockOpen, setBlockOpen] = useState(false)
  const [reportOpen, setReportOpen] = useState(false)
  const [unreadBelowRoomId, setUnreadBelowRoomId] = useState<number | null>(null)

  const selectedFile = attachment && attachment.roomId === activeRoomId ? attachment.file : null
  const previewUrl = attachment && attachment.roomId === activeRoomId ? attachment.url : null
  const sendError = sendErrorState && sendErrorState.roomId === activeRoomId ? sendErrorState.message : null
  const unreadBelow = activeRoomId !== null && unreadBelowRoomId === activeRoomId

  const historyLoading = activeRoomId !== null && threadState?.roomId !== activeRoomId
  const messages = threadState?.roomId === activeRoomId ? threadState.messages : []
  const historyError = threadState?.roomId === activeRoomId ? threadState.error : null
  const nextPage = threadState?.roomId === activeRoomId ? threadState.nextPage : 1
  const totalMessages = threadState?.roomId === activeRoomId ? threadState.total : 0

  const transportRef = useRef<ChatTransportHandle | null>(null)
  const scrollBoxRef = useRef<HTMLDivElement>(null)
  const activeRoomIdRef = useRef<number | null>(activeRoomId)
  const stickToBottomRef = useRef(true)
  const prevScrollSnapshotRef = useRef<{ height: number; top: number } | null>(null)
  const prevConnStateRef = useRef<StompConnectionState>('idle')
  const fileInputRef = useRef<HTMLInputElement>(null)

  useEffect(() => {
    activeRoomIdRef.current = activeRoomId
    stickToBottomRef.current = true
  }, [activeRoomId])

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

  const clearSelectedFile = useCallback(() => {
    setAttachment((prev) => {
      if (prev?.url) URL.revokeObjectURL(prev.url)
      return null
    })
    if (fileInputRef.current) fileInputRef.current.value = ''
  }, [])

  // Load room inbox and auto-select first room only on desktop when visiting bare /messages.
  useEffect(() => {
    const controller = new AbortController()
    api.chatRooms(controller.signal).then(
      (list) => {
        if (controller.signal.aborted) return
        setRooms(list)
        setRoomsError(null)
        setRoomsLoading(false)
        if (!activeRoomIdRef.current && !isMobile && list[0]) {
          navigate(`/messages/${list[0].roomId}`, { replace: true })
        }
      },
      (err: unknown) => {
        if (controller.signal.aborted || (err instanceof DOMException && err.name === 'AbortError')) return
        if (err instanceof ApiError && err.status === 401) {
          navigate('/signin?next=%2Fmessages', { replace: true })
          return
        }
        setRoomsError(err instanceof Error ? err.message : 'Unable to load conversations.')
        setRoomsLoading(false)
      },
    )
    return () => controller.abort()
  }, [isMobile, navigate])

  // Manage STOMP connection lifecycle bound to authenticated currentUserId.
  useEffect(() => {
    if (!currentUserId) return

    const transport = createChatTransport({
      userId: currentUserId,
      onStateChange: (nextState, detail) => {
        const previous = prevConnStateRef.current
        prevConnStateRef.current = nextState
        setConnState(nextState)
        setConnDetail(detail ?? null)

        // Reconcile latest page after a reconnect in case messages arrived offline.
        if (nextState === 'connected' && (previous === 'reconnecting' || previous === 'disconnected')) {
          const rid = activeRoomIdRef.current
          if (rid) {
            void api.chatMessages(rid, 0, PAGE_SIZE).then((page) => {
              if (activeRoomIdRef.current === rid) {
                setThreadState((prev) => prev && prev.roomId === rid
                  ? { ...prev, messages: mergeChatMessages(prev.messages, page.items), total: page.total }
                  : prev)
              }
            }).catch(() => undefined)
          }
        }
      },
      onMessage: (incoming) => {
        if (activeRoomIdRef.current === incoming.roomId) {
          setThreadState((prev) => prev && prev.roomId === incoming.roomId
            ? { ...prev, messages: mergeChatMessages(prev.messages, [incoming]) }
            : prev)
          if (!stickToBottomRef.current) setUnreadBelowRoomId(incoming.roomId)
        }
        setRooms((prev) => prev.map((room) => (
          room.roomId === incoming.roomId
            ? {
                ...room,
                lastMessage: incoming.type === 'IMAGE' ? '[Image]' : (incoming.content ?? ''),
                lastAt: incoming.createdAt,
              }
            : room
        )))
      },
      verifySession: async () => {
        try {
          await api.currentUser()
          return 200
        } catch (err) {
          if (err instanceof ApiError && err.status === 403) return 403
          return 401
        }
      },
    })

    transportRef.current = transport
    if (activeRoomIdRef.current) {
      transport.subscribeRoom(activeRoomIdRef.current)
    }

    return () => {
      transportRef.current = null
      void transport.disconnect()
    }
  }, [currentUserId])

  // Load initial message page + subscribe STOMP when activeRoomId changes.
  useEffect(() => {
    if (!activeRoomId) return

    const controller = new AbortController()
    api.chatMessages(activeRoomId, 0, PAGE_SIZE, controller.signal).then(
      (page) => {
        if (controller.signal.aborted) return
        setThreadState({
          roomId: activeRoomId,
          messages: mergeChatMessages([], page.items),
          error: null,
          nextPage: 1,
          total: page.total,
        })
        transportRef.current?.subscribeRoom(activeRoomId)
      },
      (err: unknown) => {
        if (controller.signal.aborted || (err instanceof DOMException && err.name === 'AbortError')) return
        if (err instanceof ApiError && err.status === 401) {
          navigate('/signin?next=%2Fmessages', { replace: true })
          return
        }
        setThreadState({
          roomId: activeRoomId,
          messages: [],
          error: err instanceof Error ? err.message : 'Unable to open this conversation.',
          nextPage: 1,
          total: 0,
        })
      },
    )

    return () => controller.abort()
  }, [activeRoomId, navigate])

  // Scroll stabilization: restore scroll position when prepending older history,
  // otherwise keep scrolled to bottom only if reader was near bottom.
  useLayoutEffect(() => {
    const el = scrollBoxRef.current
    if (!el) return
    if (prevScrollSnapshotRef.current) {
      const { height, top } = prevScrollSnapshotRef.current
      prevScrollSnapshotRef.current = null
      el.scrollTop = top + (el.scrollHeight - height)
      return
    }
    if (stickToBottomRef.current) {
      el.scrollTop = el.scrollHeight
    }
  }, [threadState])

  function handleMessagesScroll() {
    const el = scrollBoxRef.current
    if (!el) return
    const distanceFromBottom = el.scrollHeight - el.scrollTop - el.clientHeight
    const nearBottom = distanceFromBottom < 100
    stickToBottomRef.current = nearBottom
    if (nearBottom) setUnreadBelowRoomId(null)
  }

  async function handleLoadOlder() {
    if (!activeRoomId || loadingOlder || messages.length >= totalMessages) return
    const el = scrollBoxRef.current
    if (el) {
      prevScrollSnapshotRef.current = { height: el.scrollHeight, top: el.scrollTop }
    }
    setLoadingOlder(true)
    try {
      const page = await api.chatMessages(activeRoomId, nextPage, PAGE_SIZE)
      setThreadState((prev) => prev && prev.roomId === activeRoomId
        ? {
            ...prev,
            messages: mergeChatMessages(prev.messages, page.items),
            nextPage: prev.nextPage + 1,
            total: page.total,
          }
        : prev)
    } catch (err) {
      prevScrollSnapshotRef.current = null
      setSendErrorState({ roomId: activeRoomId, message: err instanceof Error ? err.message : 'Could not load older messages.' })
    } finally {
      setLoadingOlder(false)
    }
  }

  function handleFileChange(event: ChangeEvent<HTMLInputElement>) {
    if (!activeRoomId) return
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
    setAttachment((prev) => {
      if (prev?.url) URL.revokeObjectURL(prev.url)
      return { roomId: activeRoomId, file, url: nextUrl }
    })
  }

  async function handleSend(event?: FormEvent) {
    event?.preventDefault()
    if (!activeRoomId || uploadingImage) return
    setSendErrorState(null)

    if (connState === 'session_expired' || connState === 'forbidden') {
      setSendErrorState({ roomId: activeRoomId, message: connDetail ?? 'Active session is no longer valid for chat.' })
      return
    }

    // Send attached image if present.
    if (selectedFile) {
      setUploadingImage(true)
      try {
        const dto = await api.uploadChatImage(activeRoomId, selectedFile)
        if (dto) {
          stickToBottomRef.current = true
          setThreadState((prev) => prev && prev.roomId === activeRoomId
            ? {
                ...prev,
                messages: mergeChatMessages(prev.messages, [dto]),
                total: prev.total + 1,
              }
            : prev)
          setRooms((prev) => prev.map((room) => (
            room.roomId === activeRoomId
              ? { ...room, lastMessage: '[Image]', lastAt: dto.createdAt }
              : room
          )))
        }
        clearSelectedFile()
      } catch (err) {
        setSendErrorState({ roomId: activeRoomId, message: err instanceof Error ? err.message : 'Image upload failed.' })
        return
      } finally {
        setUploadingImage(false)
      }
    }

    const trimmed = draft.trim()
    if (!trimmed) return

    if (!transportRef.current) {
      setSendErrorState({ roomId: activeRoomId, message: 'Live messaging transport is not initialized.' })
      return
    }

    try {
      stickToBottomRef.current = true
      transportRef.current.sendText(activeRoomId, trimmed)
      setDraft('')
    } catch (err) {
      // Preserve draft when send fails so user can retry deliberately; never replay automatically.
      setSendErrorState({ roomId: activeRoomId, message: err instanceof Error ? err.message : 'Message send failed.' })
    }
  }

  function handleComposerKeyDown(event: KeyboardEvent<HTMLTextAreaElement>) {
    if (event.key === 'Enter' && !event.shiftKey) {
      event.preventDefault()
      void handleSend()
    }
  }

  function handleBlockedPeer(blockedUserId: number, blockedName: string) {
    setSafetyBanner(`Blocked ${blockedName}. Future messages and discovery visibility are suppressed.`)
    setRooms((prev) => prev.filter((r) => r.otherUserId !== blockedUserId))
    if (activeRoom?.otherUserId === blockedUserId) {
      setThreadState(null)
      navigate('/messages', { replace: true })
    }
  }

  const activeRoom = rooms.find((r) => r.roomId === activeRoomId) ?? null
  const isMobileThread = isMobile && Boolean(activeRoomId)
  const showSidebar = !isMobile || !activeRoomId
  const showThread = !isMobile || Boolean(activeRoomId)
  const badge = connectionBadge(connState)
  const hasOlder = messages.length < totalMessages

  return (
    <AppShell
      eyebrow="Messaging"
      title="Messages"
      subtitle="Real-time private chat with connected roommates."
      compactHeader
      mobileThreadMode={isMobileThread}
      actions={
        <div className="btn-row">
          <Link to="/friends" className="btn btn--secondary btn--sm">Friends</Link>
          <Link to="/safety" className="btn btn--ghost btn--sm">Safety</Link>
        </div>
      }
    >
      <div className={isMobileThread ? 'app-stack-sm app-stack-sm--fill' : 'app-stack-sm'}>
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

        {roomsLoading ? (
          <SkeletonCard />
        ) : roomsError ? (
          <StatusBanner kind="danger" title="Could not load conversations">
            <p>{roomsError}</p>
          </StatusBanner>
        ) : rooms.length === 0 ? (
          <EmptyState
            title="No conversations yet"
            description="Accept a roommate request or send a request from Discovery to start messaging."
            action={
              <div className="btn-row">
                <Link to="/requests" className="btn btn--secondary btn--sm">View requests</Link>
                <Link to="/discover" className="btn btn--primary btn--sm">Discover roommates</Link>
              </div>
            }
          />
        ) : (
          <div
            className={isMobileThread ? 'chat-workspace chat-workspace--mobile-thread' : 'chat-workspace'}
            data-mobile-mode={activeRoomId ? 'thread' : 'list'}
          >
            {showSidebar && (
              <aside className="chat-sidebar" aria-label="Conversations">
                <div className="chat-sidebar-head">
                  <h2 className="app-h3">Conversations ({rooms.length})</h2>
                </div>
                <ul className="chat-room-list">
                  {rooms.map((room) => {
                    const selected = room.roomId === activeRoomId
                    const avatar = safeAvatarUrl(room.otherPicture)
                    return (
                      <li key={room.roomId}>
                        <Link
                          to={`/messages/${room.roomId}`}
                          className="chat-room-item"
                          aria-current={selected ? 'true' : undefined}
                        >
                          <Avatar src={avatar} name={room.otherName} size="md" />
                          <div className="chat-room-meta">
                            <div className="chat-room-top">
                              <span className="chat-room-name">{room.otherName}</span>
                              {room.lastAt && (
                                <span className="app-caption">{formatRoomTime(room.lastAt)}</span>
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
              </aside>
            )}

            {showThread && (
              <section className="chat-thread" aria-label="Message thread">
                {!activeRoomId || (!activeRoom && !historyLoading && historyError) ? (
                  <div className="chat-empty-thread">
                    {historyError ? (
                      <StatusBanner kind="danger" title="Conversation unavailable">
                        <p>{historyError}</p>
                        {isMobile && (
                          <div className="btn-row" style={{ marginTop: '0.35rem' }}>
                            <Link to="/messages" className="btn btn--secondary btn--sm">Back to conversations</Link>
                          </div>
                        )}
                      </StatusBanner>
                    ) : (
                      <EmptyState
                        title="Select a conversation"
                        description="Choose a roommate from the list to view history and chat in real time."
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
                        <Avatar
                          src={safeAvatarUrl(activeRoom?.otherPicture)}
                          name={activeRoom?.otherName ?? `Room ${activeRoomId}`}
                          size="sm"
                        />
                        <div style={{ minWidth: 0 }}>
                          <h2 className="app-h3" style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                            {activeRoom ? (
                              <Link to={`/people/${activeRoom.otherUserId}`} style={{ textDecoration: 'none' }}>
                                {activeRoom.otherName}
                              </Link>
                            ) : (
                              `Room #${activeRoomId}`
                            )}
                          </h2>
                          {connDetail && (connState === 'reconnecting' || connState === 'disconnected') && (
                            <p className="app-caption">{connDetail}</p>
                          )}
                        </div>
                      </div>

                      <div className="btn-row">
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
                            onClick={() => transportRef.current?.reconnect()}
                          >
                            Reconnect
                          </Button>
                        )}
                        {activeRoom && (
                          <>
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
                      </div>
                    </header>

                    <div
                      ref={scrollBoxRef}
                      className="chat-scroll-area"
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
                      ) : messages.length === 0 ? (
                        <div className="chat-empty-inline">
                          <p className="app-muted">No messages yet. Say hello to start planning together.</p>
                        </div>
                      ) : (
                        messages.map((msg) => {
                          const mine = msg.senderUserId === currentUserId
                          const imgSrc = msg.type.toUpperCase() === 'IMAGE'
                            ? safeChatAttachmentUrl(msg.attachmentUrl)
                            : null

                          return (
                            <div
                              key={msg.id}
                              className={mine ? 'chat-bubble-row chat-bubble-row--mine' : 'chat-bubble-row'}
                            >
                              <div className={mine ? 'chat-bubble chat-bubble--mine' : 'chat-bubble'}>
                                <div className="chat-bubble-meta">
                                  <span>{mine ? 'You' : msg.senderName}</span>
                                  <span>{formatMessageTime(msg.createdAt)}</span>
                                </div>
                                {imgSrc ? (
                                  <a href={imgSrc} target="_blank" rel="noopener noreferrer" className="chat-image-link">
                                    <img
                                      src={imgSrc}
                                      alt={`Shared attachment from ${mine ? 'you' : msg.senderName}`}
                                      className="chat-image-attachment"
                                    />
                                  </a>
                                ) : msg.type.toUpperCase() === 'IMAGE' ? (
                                  <p className="chat-bubble-text">[Unavailable image attachment]</p>
                                ) : (
                                  <p className="chat-bubble-text">{msg.content}</p>
                                )}
                              </div>
                            </div>
                          )
                        })
                      )}
                    </div>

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

                    <form className="chat-composer" onSubmit={(event) => void handleSend(event)}>
                      {sendError && (
                        <StatusBanner kind="danger">
                          <p>{sendError}</p>
                        </StatusBanner>
                      )}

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

                      <div className="chat-composer-row">
                        <label className="btn btn--secondary btn--sm chat-attach-btn" htmlFor="chat-image-input">
                          Image
                          <input
                            ref={fileInputRef}
                            id="chat-image-input"
                            type="file"
                            accept="image/png,image/jpeg,image/webp"
                            disabled={uploadingImage || connState === 'session_expired' || connState === 'forbidden'}
                            onChange={handleFileChange}
                          />
                        </label>

                        <textarea
                          id="chat-message-input"
                          aria-label="Message text"
                          className="input chat-composer-input"
                          rows={1}
                          maxLength={2000}
                          placeholder="Write a message..."
                          disabled={connState === 'session_expired' || connState === 'forbidden'}
                          value={draft}
                          onChange={(event) => setDraft(event.target.value)}
                          onKeyDown={handleComposerKeyDown}
                        />

                        <Button
                          type="submit"
                          size="sm"
                          loading={uploadingImage}
                          disabled={
                            (!draft.trim() && !selectedFile)
                            || connState === 'session_expired'
                            || connState === 'forbidden'
                          }
                        >
                          {uploadingImage ? 'Sending...' : 'Send'}
                        </Button>
                      </div>
                    </form>

                    {activeRoom && (
                      <>
                        <BlockUserDialog
                          open={blockOpen}
                          userId={activeRoom.otherUserId}
                          userName={activeRoom.otherName}
                          onClose={() => setBlockOpen(false)}
                          onBlocked={() => handleBlockedPeer(activeRoom.otherUserId, activeRoom.otherName)}
                        />
                        <ReportUserDialog
                          open={reportOpen}
                          userId={activeRoom.otherUserId}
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
