import { useEffect, type RefObject } from 'react'
import { api, ApiError } from './api'

// Only acknowledge incoming bubbles intersecting the visible thread in the active document.
export function useChatRead(
  roomId: number | null,
  enabled: boolean,
  scrollBox: RefObject<HTMLDivElement | null>,
  refreshInbox: () => void,
) {
  useEffect(() => {
    const box = scrollBox.current
    if (!roomId || !enabled || !box) return
    const controller = new AbortController()
    const acknowledged = new Set<number>()
    let timer: number | undefined
    let writing = false

    function queue(delay = 120) {
      if (controller.signal.aborted || timer !== undefined || writing) return
      timer = window.setTimeout(() => {
        timer = undefined
        void flush()
      }, delay)
    }

    async function flush() {
      if (!box?.isConnected || !roomId || document.visibilityState !== 'visible' || !document.hasFocus()) return
      const viewport = box.getBoundingClientRect()
      const top = Math.max(viewport.top, 0)
      const bottom = Math.min(viewport.bottom, window.innerHeight)
      const ids: number[] = []
      for (const element of box.querySelectorAll<HTMLElement>('[data-incoming-message-id]')) {
        const id = Number(element.dataset.incomingMessageId)
        if (!Number.isSafeInteger(id) || acknowledged.has(id)) continue
        const bubble = element.getBoundingClientRect()
        if (bubble.height > 0 && bubble.bottom > top && bubble.top < bottom) ids.push(id)
        if (ids.length === 100) break
      }
      if (!ids.length) return

      writing = true
      let retry = false
      try {
        await api.acknowledgeChatRead(roomId, ids, controller.signal)
        if (controller.signal.aborted) return
        ids.forEach(id => acknowledged.add(id))
        refreshInbox()
        retry = true
      } catch (error) {
        retry = !(error instanceof ApiError && error.status >= 400 && error.status < 500)
      } finally {
        writing = false
        if (retry) queue(ids.every(id => acknowledged.has(id)) ? 120 : 3000)
      }
    }

    const changed = () => queue()
    const content = new MutationObserver(changed)
    const size = new ResizeObserver(changed)
    content.observe(box, { childList: true, subtree: true, attributes: true, attributeFilter: ['hidden'] })
    size.observe(box)
    box.addEventListener('scroll', changed, { passive: true })
    window.addEventListener('focus', changed)
    document.addEventListener('visibilitychange', changed)
    queue()
    return () => {
      controller.abort()
      window.clearTimeout(timer)
      content.disconnect()
      size.disconnect()
      box.removeEventListener('scroll', changed)
      window.removeEventListener('focus', changed)
      document.removeEventListener('visibilitychange', changed)
    }
  }, [roomId, enabled, scrollBox, refreshInbox])
}
