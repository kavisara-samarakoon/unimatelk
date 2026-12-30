import assert from 'node:assert/strict'
import test from 'node:test'
import type { ChatMessageDto, ChatRoomCard } from '../src/lib/api.ts'
import {
  appendFloatingMessages, eligibleFloatingRoom, eligibleUnreadRoom, floatingMessage, FloatingInboxBaseline,
  TOAST_DURATION_MS, TOAST_LIMIT, type FloatingMessage,
} from '../src/lib/floatingMessages.ts'

const peer: ChatRoomCard = {
  roomId: 12, otherUserId: 32, otherName: 'Noah Silva', otherPicture: '/uploads/profiles/32/u32-fixture.png',
  unreadCount: 1, recentUnreadMessageIds: [80],
}
const text: ChatMessageDto = {
  id: 80, roomId: 12, senderUserId: 32, senderName: 'Old display name', type: 'TEXT',
  content: 'Check \n the room', createdAt: '2026-12-27T00:00:00Z',
}
const signal = (messageId: number, roomId = 12) => ({ event: 'INBOX_MESSAGE' as const, roomId, messageId })

test('preview uses the authorized current portrait and name, not frame identity or quote', () => {
  assert.deepEqual(floatingMessage(peer, signal(80), { ...text, quote: { senderName: 'Isha', excerpt: 'Private quote' } }, 31), {
    id: 80, roomId: 12, name: 'Noah Silva', picture: peer.otherPicture, preview: 'Check the room', createdAt: text.createdAt,
  })
  assert.equal(floatingMessage(peer, signal(80), { ...text, type: 'IMAGE' }, 31)?.preview, 'Image attachment')
  const preview = floatingMessage(peer, signal(80), { ...text, content: '🙂'.repeat(130) }, 31)?.preview
  assert.equal(Array.from(preview ?? '').length, 110)
  assert.ok(preview?.endsWith('…'))
  assert.equal(floatingMessage(peer, signal(80), { ...text, senderUserId: 31 }, 31), null)
  assert.equal(floatingMessage(peer, signal(80), { ...text, senderUserId: 99 }, 31), null)
  assert.equal(floatingMessage(peer, signal(81), text, 31), null)
  assert.equal(floatingMessage(peer, signal(80), { ...text, type: 'DELETED' }, 31), null)
})

test('active, muted, unavailable, archived and already-read rooms are suppressed', () => {
  assert.equal(eligibleFloatingRoom(peer, 11, 80), true)
  assert.equal(eligibleFloatingRoom(peer, null, 80), true)
  assert.equal(eligibleFloatingRoom(peer, 12, 80), false)
  assert.equal(eligibleFloatingRoom({ ...peer, muted: true }, null, 80), false)
  assert.equal(eligibleUnreadRoom({ ...peer, muted: true }, null, 80), true)
  assert.equal(eligibleFloatingRoom({ ...peer, archived: true }, null, 80), false)
  assert.equal(eligibleFloatingRoom(undefined, null, 80), false)
  assert.equal(eligibleFloatingRoom(peer, null, 81), false)
})

test('baseline suppresses historical replay, including after reconnect, but allows new rooms', () => {
  const baseline = new FloatingInboxBaseline()
  baseline.reset([{ ...peer, recentUnreadMessageIds: [80, 74] }])
  assert.equal(baseline.accept(signal(80)), false)
  assert.equal(baseline.accept(signal(74)), false)
  assert.equal(baseline.accept(signal(83)), true)
  assert.equal(baseline.accept(signal(81)), true)
  assert.equal(baseline.accept(signal(83)), false)
  baseline.reset([{ ...peer, recentUnreadMessageIds: [90, 83, 81] }])
  assert.equal(baseline.accept(signal(90)), false)
  assert.equal(baseline.accept(signal(91)), true)
  assert.equal(baseline.accept(signal(92, 13)), true)
})

test('the six-second queue bounds bursts without replacing the currently visible notice', () => {
  const base = floatingMessage(peer, signal(80), text, 31)!
  const create = (id: number): FloatingMessage => ({ ...base, id })
  assert.equal(TOAST_DURATION_MS, 6000)
  const queue = appendFloatingMessages([base], [create(81), create(82), create(83), create(83), create(84)])
  assert.equal(queue.length, TOAST_LIMIT)
  assert.deepEqual(queue.map(message => message.id), [80, 83, 84])
  assert.equal(appendFloatingMessages(queue, [create(80), create(84)]), queue)
})
