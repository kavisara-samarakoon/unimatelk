import type { ChatMessageDto, ChatRoomCard } from './api'
import type { ChatInboxSignal } from './chatStomp'

export const TOAST_DURATION_MS = 6000
export const TOAST_LIMIT = 3
const RECENT_EVENT_LIMIT = 512

type Incoming = Extract<ChatInboxSignal, { event: 'INBOX_MESSAGE' }>

export type FloatingMessage = {
  id: number
  roomId: number
  name: string
  picture?: string | null
  preview: string
  createdAt: string
}

export function eligibleUnreadRoom(room: ChatRoomCard | undefined, activeRoom: number | null, id: number) {
  return Boolean(room && room.roomId !== activeRoom && !room.archived
    && room.otherUserId !== null && room.recentUnreadMessageIds?.includes(id))
}

export function eligibleFloatingRoom(room: ChatRoomCard | undefined, activeRoom: number | null, id: number) {
  return !room?.muted && eligibleUnreadRoom(room, activeRoom, id)
}

export function floatingMessage(
  room: ChatRoomCard, incoming: Incoming, message: ChatMessageDto, userId: number,
): FloatingMessage | null {
  if (room.roomId !== incoming.roomId || message.roomId !== incoming.roomId || message.id !== incoming.messageId
      || message.senderUserId === null || message.senderUserId === userId || message.senderUserId !== room.otherUserId
      || (message.type !== 'TEXT' && message.type !== 'IMAGE') || !Number.isFinite(Date.parse(message.createdAt))) return null
  const content = message.type === 'IMAGE' ? 'Image attachment' : message.content?.replace(/\s+/g, ' ').trim() ?? ''
  if (!content) return null
  const characters = Array.from(content)
  const preview = characters.length > 110 ? characters.slice(0, 109).join('') + '…' : content
  return { id: message.id, roomId: room.roomId, name: room.otherName, picture: room.otherPicture, preview, createdAt: message.createdAt }
}

export function appendFloatingMessages(queue: readonly FloatingMessage[], incoming: FloatingMessage[]) {
  const ids = new Set(queue.map(item => item.id))
  const additions = incoming.filter(item => {
    if (ids.has(item.id)) return false
    ids.add(item.id)
    return true
  })
  if (!additions.length) return queue
  // Keep the currently visible notification stable. When busy, keep the newest waiting messages.
  const [visible, ...waiting] = queue
  const next = [...waiting, ...additions].sort((a, b) => a.id - b.id)
  return visible ? [visible, ...next.slice(-(TOAST_LIMIT - 1))] : next.slice(-TOAST_LIMIT)
}

export class FloatingInboxBaseline {
  private floorByRoom = new Map<number, number>()
  private seen = new Map<number, number>()

  reset(rooms: readonly ChatRoomCard[]) {
    for (const room of rooms) {
      this.floorByRoom.set(room.roomId, Math.max(this.floorByRoom.get(room.roomId) ?? 0,
        ...(room.recentUnreadMessageIds ?? [])))
    }
  }

  accept(incoming: Incoming) {
    const { messageId, roomId } = incoming
    if (this.seen.has(messageId) || messageId <= (this.floorByRoom.get(roomId) ?? 0)) return false
    this.seen.set(messageId, roomId)
    if (this.seen.size > RECENT_EVENT_LIMIT) {
      const oldest = this.seen.entries().next().value
      if (oldest) {
        const [id, room] = oldest
        this.seen.delete(id)
        this.floorByRoom.set(room, Math.max(id, this.floorByRoom.get(room) ?? 0))
      }
    }
    return true
  }
}
