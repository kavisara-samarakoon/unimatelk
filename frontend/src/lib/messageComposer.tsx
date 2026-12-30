import { createContext, useContext, useLayoutEffect, useState, useSyncExternalStore, type ReactNode } from 'react'
import type { ChatMessageDto } from './api'
import { useSession } from './session'

type ImageUpload =
  | { status: 'pending'; controller: AbortController }
  | { status: 'saved'; message: ChatMessageDto }
  | { status: 'failed'; warning: string }

export type TextSubmission = {
  status: 'pending' | 'unconfirmed' | 'rejected'
  content: string
}

type RoomComposer = {
  draft?: string
  replyToId?: number
  submission?: TextSubmission
  confirmedText?: ChatMessageDto
  upload?: ImageUpload
}

const emptyRoom: RoomComposer = {}

function createComposerStore() {
  let rooms = new Map<number, RoomComposer>()
  const listeners = new Set<() => void>()

  function publish(next: Map<number, RoomComposer>) {
    rooms = next
    listeners.forEach(listener => listener())
  }

  return {
    snapshot: () => rooms,
    subscribe(listener: () => void) {
      listeners.add(listener)
      return () => { listeners.delete(listener) }
    },
    get: (roomId: number) => rooms.get(roomId) ?? emptyRoom,
    update(roomId: number, patch: Partial<RoomComposer>) {
      const next = new Map(rooms)
      const room = { ...rooms.get(roomId), ...patch }
      if (room.draft || room.replyToId || room.submission || room.confirmedText || room.upload) next.set(roomId, room)
      else next.delete(roomId)
      publish(next)
    },
    revoke(roomId: number) {
      const upload = rooms.get(roomId)?.upload
      if (upload?.status === 'pending') upload.controller.abort()
      if (!rooms.has(roomId)) return
      const next = new Map(rooms)
      next.delete(roomId)
      publish(next)
    },
    clear() {
      for (const { upload } of rooms.values()) {
        if (upload?.status === 'pending') upload.controller.abort()
      }
      if (rooms.size) publish(new Map())
    },
  }
}

const ComposerContext = createContext<ReturnType<typeof createComposerStore> | null>(null)

export function MessageComposerProvider({ children }: { children: ReactNode }) {
  const session = useSession()
  const owner = session.status === 'authenticated' ? session.user.userId : null
  const [account, setAccount] = useState(() => ({ owner, store: createComposerStore() }))
  if (account.owner !== owner) setAccount({ owner, store: createComposerStore() })
  useLayoutEffect(() => () => account.store.clear(), [account])
  return <ComposerContext.Provider value={account.store}>{children}</ComposerContext.Provider>
}

export function useMessageComposer(roomId: number | null) {
  const store = useContext(ComposerContext)
  if (!store) throw new Error('Missing message composer provider')
  const rooms = useSyncExternalStore(store.subscribe, store.snapshot)
  return { store, room: rooms.get(roomId ?? 0) ?? emptyRoom }
}
