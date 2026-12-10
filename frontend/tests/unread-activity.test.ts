import assert from 'node:assert/strict'
import test from 'node:test'
import type { ChatMessageDto, ChatRoomCard } from '../src/lib/api.ts'
import { UnreadActivity } from '../src/motion/unreadActivity.ts'

const room = (recentUnreadMessageIds: number[], unreadCount = recentUnreadMessageIds.length): ChatRoomCard =>
  ({ roomId: 1, otherUserId: 2, otherName: 'Synthetic', unreadCount, recentUnreadMessageIds,
    lastAt: '2026-12-10T10:15:58Z' })
const message = (id: number): ChatMessageDto =>
  ({ id, roomId: 1, senderUserId: 2, senderName: 'Synthetic', type: 'TEXT', content: 'Synthetic',
    createdAt: '2026-12-10T10:15:58.460727Z' })

test('fractional and same-second messages are confirmed by persisted identity only', () => {
  const activity = new UnreadActivity()
  activity.reconcile([room([1])])
  activity.receive(message(2))
  assert.deepEqual(activity.reconcile([room([2, 1])]), [1])
  activity.receive(message(3))
  assert.deepEqual(activity.reconcile([room([3, 2, 1])]), [1])
})

test('a larger ID and count cannot confirm a different event across delayed inbox responses', () => {
  const activity = new UnreadActivity()
  activity.reconcile([room([])])
  activity.receive(message(2))
  assert.deepEqual(activity.reconcile([room([])]), [])
  assert.deepEqual(activity.reconcile([room([3])]), [])
  assert.deepEqual(activity.reconcile([room([3, 2])]), [1])
  activity.receive(message(2))
  assert.deepEqual(activity.reconcile([room([4, 3, 2])]), [])
})

test('out-of-order and duplicate concurrent events coalesce into one pulse per snapshot', () => {
  const activity = new UnreadActivity()
  activity.reconcile([room([])])
  for (const id of [3, 2, 3, 2]) activity.receive(message(id))
  assert.deepEqual(activity.reconcile([room([3, 2])]), [1])
  activity.receive(message(2))
  activity.receive(message(3))
  assert.deepEqual(activity.reconcile([room([4, 3, 2])]), [])
})

test('a confirmed event without a net unread increase cannot pulse on a later unrelated increase', () => {
  const activity = new UnreadActivity()
  activity.reconcile([room([1])])
  activity.receive(message(2))
  assert.deepEqual(activity.reconcile([room([2])]), [])
  assert.deepEqual(activity.reconcile([room([3, 2])]), [])
})

test('active-room discard and reconnect suppress old and replayed events', () => {
  const activity = new UnreadActivity()
  activity.receive(message(2))
  assert.deepEqual(activity.reconcile([room([])]), [])
  activity.receive(message(2))
  activity.discard(1)
  assert.deepEqual(activity.reconcile([room([2])]), [])
  activity.receive(message(3))
  activity.resetBaseline()
  activity.receive(message(3))
  assert.deepEqual(activity.reconcile([room([3, 2])]), [])
  activity.receive(message(3))
  assert.deepEqual(activity.reconcile([room([4, 3, 2])]), [])
  activity.receive(message(5))
  assert.deepEqual(activity.reconcile([room([5, 4, 3, 2])]), [1])
})

test('older inbox responses without identities keep counts functional and cannot animate', () => {
  const activity = new UnreadActivity()
  const legacyRoom = { ...room([], 1), recentUnreadMessageIds: undefined }
  activity.reconcile([legacyRoom])
  activity.receive(message(2))
  assert.deepEqual(activity.reconcile([{ ...legacyRoom, unreadCount: 2 }]), [])
})
