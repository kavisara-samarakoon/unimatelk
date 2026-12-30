import assert from 'node:assert/strict'
import test from 'node:test'
import type { ChatMessageDto, ChatMessagePage } from '../src/lib/api.ts'
import { mergeChatMessages } from '../src/lib/chatStomp.ts'
import {
  ChatRecovery, emptyHistoryProgress, hasOlderHistory, historyBoundary, PAGE_SIZE, recordHistoryPage, recordLiveRows,
} from '../src/lib/chatRecovery.ts'

function history(ids: number[], page = 0): ChatMessagePage {
  return {
    size: PAGE_SIZE, page, total: ids.length,
    items: ids.slice(page * PAGE_SIZE, (page + 1) * PAGE_SIZE).map(id => ({
      id, roomId: 1, senderUserId: 7, senderName: 'Peer', createdAt: '2026-12-12T00:00:00Z', type: 'TEXT',
    })),
  }
}

function windowPage(ids: number[], index: number, afterId: number, throughId = Math.max(0, ...ids)): ChatMessagePage {
  const snapshot = ids.filter(id => id <= throughId)
  return { ...history(snapshot, index), throughId, newerCount: snapshot.filter(id => id > afterId).length }
}

test('initial snapshot takes the server boundary even if that ID is outside the rendered history page', () => {
  const items = Array.from({ length: 31 }, (_, index) => index + 1)
  assert.equal(historyBoundary(windowPage(items, 0, 0)), 31)
  assert.throws(() => historyBoundary(history(items)), /boundary/)
})

test('31 rows with two future-dated seeds require two pages before completion', async () => {
  const ids = [7, 14, ...Array.from({ length: 29 }, (_, index) => 700 - index * 7)]
  const scan = new ChatRecovery(14)
  const merged: number[] = []
  const reads: unknown[] = []
  const result = await scan.run(1, async (index, window) => {
    reads.push([index, window.afterId, window.throughId])
    // A later live publication can have a smaller timestamp and still land beyond the frozen ID.
    return windowPage(index === 0 ? ids : [997, ...ids], index, window.afterId, window.throughId)
  }, page => merged.push(...page.items.map(row => row.id)), new AbortController().signal)
  assert.equal(result, 700)
  assert.deepEqual(merged, ids)
  assert.deepEqual(reads, [[0, 14, undefined], [1, 14, 700]])
})

test('an empty starting history requires all sparse IDs, and zero is a successful empty boundary', async () => {
  const ids = Array.from({ length: 32 }, (_, i) => (32 - i) * 100)
  const scan = new ChatRecovery(0)
  const signal = new AbortController().signal
  const seen: number[] = []
  const result = await scan.run(1, async page => windowPage(ids, page, 0),
    page => seen.push(...page.items.map(m => m.id)), signal)
  assert.deepEqual(seen, ids)
  assert.equal(result, 3200)
  assert.equal(await new ChatRecovery(0).run(1, async () => windowPage([], 0, 0), () => {}, signal), 0)
})

test('a repeated row cannot fill a missing ID and a retry starts a fresh window', async () => {
  const scan = new ChatRecovery(0)
  const signal = new AbortController().signal
  const reads: number[] = []
  const ids = Array.from({ length: 31 }, (_, i) => 100 - i)
  let incomplete = true
  const read = async (index: number) => {
    reads.push(index)
    const result = windowPage(ids, index, 0)
    return incomplete && index === 1
      ? { ...result, items: windowPage(ids, 0, 0).items.slice(0, 1) }
      : result
  }
  assert.equal(await scan.run(1, read, () => {}, signal), null)
  incomplete = false
  assert.equal(await scan.run(1, read, () => {}, signal), 100)
  assert.deepEqual(reads, [0, 1, 0, 1])
})

test('missing or changed metadata, wrong room and cancellation fail closed', async () => {
  const scan = new ChatRecovery(0)
  const controller = new AbortController()
  const merge = () => assert.fail('Unexpected merge')
  await assert.rejects(scan.run(2, async () => windowPage([7], 0, 0), merge, controller.signal), /Invalid/)
  await assert.rejects(scan.run(1, async () => history([7]), merge, controller.signal), /Invalid/)
  await assert.rejects(scan.run(1, async () => windowPage([7], 1, 0), merge, controller.signal), /Invalid/)
  const ids = Array.from({ length: 31 }, (_, index) => index + 1)
  assert.equal(await scan.run(1, async index => windowPage(index ? ids.slice(1) : ids, index, 0),
    () => {}, controller.signal), null)
  await assert.rejects(scan.run(1, async () => {
    controller.abort()
    return windowPage([7], 0, 0)
  }, merge, controller.signal), { name: 'AbortError' })
})

const newest = Array.from({ length: 31 }, (_, i) => 217 - i * 7)

test('one live row cannot consume the last unseen history slot until the server count confirms it', () => {
  const first = recordHistoryPage(emptyHistoryProgress, history(newest), { sequence: 1, observed: new Set() }, 0)
  const observed = recordLiveRows(first, [7])
  assert.equal(observed.total, 31)
  assert.equal(observed.nextPage, 1)
  assert.equal(hasOlderHistory(observed, 31), true)
  const verified = recordHistoryPage(observed, history(newest), { sequence: 2, observed: observed.pending })
  assert.equal(verified.total, 31)
  assert.equal(verified.nextPage, 1)
  assert.deepEqual([...verified.pending], [])
  assert.equal(hasOlderHistory(verified, 31), false)
})

test('the same number of live rows can represent new commits when the next snapshot has grown', () => {
  const first = recordHistoryPage(emptyHistoryProgress, history(newest), { sequence: 1, observed: new Set() }, 0)
  const observed = recordLiveRows(first, [541, 541])
  assert.equal(observed.pending.size, 1)
  const verified = recordHistoryPage(observed, history([541, ...newest]), { sequence: 2, observed: observed.pending })
  assert.equal(verified.total, 32)
  assert.equal(verified.nextPage, 1)
  assert.equal(hasOlderHistory(verified, 31), true)
})

test('a slow page advances only its offset and cannot confirm later live rows or replace a newer total', () => {
  const ids = [...Array.from({ length: 30 }, (_, i) => 1001 - 13 * i), ...newest]
  const first = recordHistoryPage(emptyHistoryProgress, history(ids), { sequence: 1, observed: new Set() }, 0)
  const slowRead = { sequence: 2, observed: first.pending }
  const observed = recordLiveRows(first, [3001, 2999])
  const newer = recordHistoryPage(observed, history([2999, ...ids, 77]), { sequence: 3, observed: new Set() })
  const merged = recordHistoryPage(newer, history(ids, 1), slowRead, 1)
  assert.equal(merged.total, 63)
  assert.equal(merged.nextPage, 2)
  assert.deepEqual([...merged.pending], [3001])
  assert.equal(hasOlderHistory(merged, 62), true)
  const exhausted = recordHistoryPage(merged, history(ids.slice(0, 60), 2),
    { sequence: 4, observed: merged.pending }, 2)
  assert.equal(exhausted.nextPage, 3)
  assert.equal(exhausted.total, 60)
  assert.equal(hasOlderHistory(exhausted, 60), false)
})


test('frozen history leaves concurrently observed rows beyond its ceiling pending', () => {
  const progress = recordLiveRows(emptyHistoryProgress, [7, 999])
  const read = { sequence: 1, observed: progress.pending }
  const result = recordHistoryPage(progress, windowPage(newest, 0, 0), read, 0)
  assert.deepEqual([...result.pending], [999])
  assert.equal(result.total, 31)
})

test('duplicate tombstones and delayed original messages cannot restore deleted content', () => {
  const original: ChatMessageDto = {
    id: 20, roomId: 1, senderUserId: 7, senderName: 'Peer',
    createdAt: '2026-12-12T00:00:00Z', type: 'IMAGE', attachmentUrl: '/uploads/chat/1/u7-20.png',
  }
  const tombstone: ChatMessageDto = { ...original, type: 'DELETED', attachmentUrl: null, content: null }
  assert.deepEqual(mergeChatMessages([original], [tombstone, tombstone, original]), [tombstone])
  assert.deepEqual(mergeChatMessages([tombstone], [original]), [tombstone])
})
