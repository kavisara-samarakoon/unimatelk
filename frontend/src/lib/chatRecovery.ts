import type { ChatHistoryWindow, ChatMessagePage } from './api'

export const PAGE_SIZE = 30
export const RECOVERY_PAGE_LIMIT = 5

export type HistoryProgress = {
  total: number
  nextPage: number
  latestRead: number
  pending: ReadonlySet<number>
}

export type HistoryRead = { sequence: number; observed: ReadonlySet<number> }

export const emptyHistoryProgress: HistoryProgress = {
  total: 0,
  nextPage: 0,
  latestRead: 0,
  pending: new Set(),
}

export function recordLiveRows(progress: HistoryProgress, ids: readonly number[]): HistoryProgress {
  if (!ids.length) return progress
  return { ...progress, pending: new Set([...progress.pending, ...ids]) }
}

export function recordHistoryPage(
  progress: HistoryProgress,
  page: ChatMessagePage,
  read: HistoryRead,
  requestedPage?: number,
): HistoryProgress {
  // Rows observed before the GET were already committed. Rows received while
  // it was in flight are only confirmed if they appear in the response.
  const pending = new Set(progress.pending)
  for (const id of read.observed) {
    if (page.throughId === undefined || id <= page.throughId) pending.delete(id)
  }
  for (const item of page.items) pending.delete(item.id)
  return {
    pending,
    total: read.sequence >= progress.latestRead ? page.total : progress.total,
    latestRead: Math.max(progress.latestRead, read.sequence),
    nextPage: requestedPage === undefined ? progress.nextPage : Math.max(progress.nextPage, requestedPage + 1),
  }
}

export function hasOlderHistory(progress: HistoryProgress, displayed: number): boolean {
  return progress.nextPage * PAGE_SIZE < progress.total && displayed - progress.pending.size < progress.total
}

export function historyBoundary(page: ChatMessagePage): number {
  const { throughId, total } = page
  if (throughId === undefined || !Number.isSafeInteger(throughId) || throughId < 0 ||
      !Number.isSafeInteger(total) || total < 0 || (total === 0) !== (throughId === 0) ||
      page.newerCount !== total || page.items.length !== Math.min(total, PAGE_SIZE) ||
      page.items.some(item => !Number.isSafeInteger(item.id) || item.id <= 0 || item.id > throughId)) {
    throw new Error('Unable to verify the conversation history boundary')
  }
  return throughId
}

export class ChatRecovery {
  private nextPage = 0
  private snapshot?: { throughId: number; total: number; newerCount: number }
  private readonly recovered = new Set<number>()
  private readonly afterId: number

  constructor(afterId: number) {
    this.afterId = afterId
  }

  // Retries reuse the same window and page. Reconnection creates a fresh scan
  // because another subscription gap may have opened.
  async run(
    roomId: number,
    read: (page: number, window: ChatHistoryWindow) => Promise<ChatMessagePage>,
    merge: (page: ChatMessagePage, index: number) => void,
    signal: AbortSignal,
  ): Promise<number | null> {
    for (let request = 0; request < RECOVERY_PAGE_LIMIT; request++) {
      signal.throwIfAborted()
      const index = this.nextPage
      const page = await read(index, { afterId: this.afterId, throughId: this.snapshot?.throughId })
      signal.throwIfAborted()
      const { total, throughId, newerCount } = page
      const offset = index * PAGE_SIZE
      if (!Number.isSafeInteger(total) || total < 0 || page.page !== index || page.size !== PAGE_SIZE ||
          throughId === undefined || !Number.isSafeInteger(throughId) || throughId < this.afterId ||
          newerCount === undefined || !Number.isSafeInteger(newerCount) || newerCount < 0 || newerCount > total ||
          (newerCount === 0) !== (throughId === this.afterId) ||
          page.items.length !== Math.min(PAGE_SIZE, Math.max(0, total - offset)) ||
          page.items.some(item => item.roomId !== roomId || !Number.isSafeInteger(item.id) ||
            item.id <= 0 || item.id > throughId)) {
        throw new Error('Invalid conversation history page')
      }
      if (this.snapshot && (this.snapshot.throughId !== throughId || this.snapshot.total !== total ||
          this.snapshot.newerCount !== newerCount)) {
        this.reset()
        return null
      }
      this.snapshot ??= { throughId, total, newerCount }
      merge(page, index)
      for (const item of page.items) {
        if (item.id > this.afterId) this.recovered.add(item.id)
      }
      // Only distinct REST rows inside the committed ID window prove coverage.
      // Previously loaded rows, offset progression and live arrivals cannot prove it.
      if (this.recovered.size === newerCount &&
          (throughId === this.afterId || this.recovered.has(throughId))) return throughId
      if (this.recovered.size > newerCount || offset + page.items.length >= total) {
        this.reset()
        return null
      }
      this.nextPage++
    }
    return null
  }

  private reset() {
    this.nextPage = 0
    this.snapshot = undefined
    this.recovered.clear()
  }
}
