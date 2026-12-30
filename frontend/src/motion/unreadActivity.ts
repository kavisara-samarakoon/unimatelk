import type { ChatMessageDto, ChatRoomCard } from '../lib/api'

export class UnreadActivity {
  private rooms = new Map<number, Pick<ChatRoomCard, 'unreadCount' | 'recentUnreadMessageIds'>>()
  private seen = new Map<number, Set<number>>()
  private pending = new Map<number, Set<number>>()

  receive(message: Pick<ChatMessageDto, 'roomId' | 'id'>) {
    const room = this.rooms.get(message.roomId)
    const id = message.id
    if (!room?.recentUnreadMessageIds || !Number.isSafeInteger(id) || id <= 0) return
    const seen = this.seen.get(message.roomId) ?? new Set<number>()
    if (seen.has(id)) return
    seen.add(id)
    this.seen.set(message.roomId, seen)
    if (room.recentUnreadMessageIds.includes(id)) return

    const pending = this.pending.get(message.roomId) ?? new Set<number>()
    pending.add(id)
    this.pending.set(message.roomId, pending)
  }

  reconcile(rooms: ChatRoomCard[]) {
    const previous = this.rooms
    this.rooms = new Map(rooms.map(({ roomId, unreadCount, recentUnreadMessageIds }) =>
      [roomId, { unreadCount, recentUnreadMessageIds }]))
    const pulses: number[] = []
    for (const [roomId, events] of this.pending) {
      const room = this.rooms.get(roomId)
      if (!room?.recentUnreadMessageIds) {
        this.pending.delete(roomId)
        continue
      }
      // Neither a newer event nor a larger total proves that this message is unread.
      let confirmed = false
      for (const id of room.recentUnreadMessageIds) {
        if (events.delete(id)) confirmed = true
      }
      if (!events.size) this.pending.delete(roomId)
      const before = previous.get(roomId)?.unreadCount
      if (confirmed && before !== undefined && room.unreadCount !== undefined && room.unreadCount > before) {
        pulses.push(roomId)
      }
    }
    for (const id of this.seen.keys()) {
      if (!this.rooms.has(id)) this.seen.delete(id)
    }
    return pulses
  }

  discard(roomId?: number) {
    if (roomId === undefined) this.pending.clear()
    else this.pending.delete(roomId)
  }

  resetBaseline() {
    this.rooms.clear()
    this.pending.clear()
    this.seen.clear()
  }
}
