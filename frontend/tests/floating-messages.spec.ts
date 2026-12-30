import { expect, test, type Page, type WebSocketRoute } from '@playwright/test'
import type { ChatMessageDto, ChatRoomCard } from '../src/lib/api'
import { TOAST_DURATION_MS } from '../src/lib/floatingMessages'

function frame(command: string, headers: Record<string, string>, body = '') {
  return `${command}\n${Object.entries(headers).map(([name, value]) => `${name}:${value}\n`).join('')}\n${body}\0`
}

async function fixture(page: Page) {
  const account = 31
  const other = 32
  const room: ChatRoomCard = { roomId: 71, otherUserId: other, otherName: 'Noah Silva', unreadCount: 0, recentUnreadMessageIds: [] }
  const muted: ChatRoomCard = { roomId: 72, otherUserId: 33, otherName: 'Kavya Fernando', muted: true,
    unreadCount: 0, recentUnreadMessageIds: [] }
  const rooms = [room, muted]
  const messages = new Map<number, ChatMessageDto>()
  const writes: string[] = []
  let active: { socket: WebSocketRoute; id: string } | undefined
  let reads = 0
  await page.routeWebSocket('**/ws/websocket', socket => {
    socket.onMessage(raw => {
      const data = raw.toString()
      if (data.startsWith('CONNECT') || data.startsWith('STOMP')) {
        socket.send(frame('CONNECTED', { version: '1.2', 'heart-beat': '0,0' }))
      } else if (data.startsWith('SUBSCRIBE')) {
        const id = /^id:(.+)$/m.exec(data)?.[1]
        const destination = /^destination:(.+)$/m.exec(data)?.[1]
        if (id) socket.send(frame('RECEIPT', { 'receipt-id': id }))
        if (id && destination === '/topic/chat-inbox/31') active = { socket, id }
      } else if (data.startsWith('DISCONNECT')) {
        socket.close()
      }
    })
  })
  await page.route('**/api/**', async route => {
    const { pathname } = new URL(route.request().url())
    if (route.request().method() !== 'GET') writes.push(pathname)
    if (pathname === '/api/me') return route.fulfill({ json: { userId: account, name: 'Isha Perera' } })
    if (pathname === '/api/chat/rooms') {
      reads++
      return route.fulfill({ json: rooms })
    }
    const message = /\/api\/chat\/rooms\/(\d+)\/messages\/(\d+)$/.exec(pathname)
    if (message) {
      const value = messages.get(Number(message[2]))
      return value ? route.fulfill({ json: value }) : route.fulfill({ status: 404, json: {} })
    }
    if (pathname === '/api/notifications') return route.fulfill({ json: { items: [], unreadCount: 0 } })
    if (pathname === '/api/notifications/unread') return route.fulfill({ json: { unreadCount: 0 } })
    return route.fulfill({ json: {} })
  })

  return {
    async ready() { await expect.poll(() => Boolean(active) && reads > 0).toBe(true) },
    reads: () => reads,
    writes,
    room,
    publish(id: number, content: string, roomId = 71, senderUserId = other) {
      const message: ChatMessageDto = { id, roomId, senderUserId, senderName: 'Server name', type: 'TEXT',
        createdAt: new Date().toISOString(), content }
      messages.set(id, message)
      const authoritative = rooms.find(value => value.roomId === roomId)
      if (authoritative && senderUserId !== account && !authoritative.recentUnreadMessageIds?.includes(id)) {
        authoritative.unreadCount = (authoritative.unreadCount ?? 0) + 1
        authoritative.recentUnreadMessageIds = [id, ...(authoritative.recentUnreadMessageIds ?? [])]
      }
      active!.socket.send(frame('MESSAGE', {
        subscription: active!.id, destination: '/topic/chat-inbox/31', 'message-id': 'msg-' + id,
        'content-type': 'application/json',
      }, JSON.stringify({ event: 'INBOX_MESSAGE', roomId, messageId: id })))
    },
  }
}

for (const mode of ['light', 'dark']) {
  test(`P05 bounded toast, suppression, dismissal and appearance in ${mode}`, async ({ page }) => {
    await page.setViewportSize({ width: mode === 'light' ? 1440 : 390, height: 850 })
    await page.emulateMedia({ reducedMotion: mode === 'dark' ? 'reduce' : 'no-preference' })
    await page.addInitScript(theme => localStorage.setItem('unimatelk-theme', theme), mode)
    const stack = await fixture(page)
    await page.goto('/welcome/notifications')
    await stack.ready()
    await expect(page.locator('html')).toHaveAttribute('data-theme', mode)
    const notice = page.getByRole('complementary', { name: 'Incoming message notification' })
    // A stale receipt must not add another fetch or a new notification until room eligibility is known.
    const before = stack.reads()
    stack.publish(101, 'Muted candidate', 72, 33)
    stack.publish(102, 'Unauthorized candidate', 73, 35)
    stack.publish(103, 'Own candidate', 71, 31)
    await expect.poll(stack.reads).toBeGreaterThan(before)
    await expect(notice).toHaveCount(0)

    stack.publish(104, 'Visible candidate')
    await expect(notice).toContainText('Visible candidate')
    stack.publish(104, 'Duplicate candidate')
    await expect(notice).not.toContainText('Duplicate candidate')
    await expect(notice).toHaveCount(1)
    if (mode === 'dark') {
      await expect(notice).toHaveCSS('animation-name', 'none')
      const toastBox = await notice.boundingBox()
      const dock = await page.getByRole('navigation', { name: 'Application navigation' }).boundingBox()
      expect(toastBox!.width).toBeLessThan(390)
      expect(toastBox!.y + toastBox!.height).toBeLessThan(dock!.y)
    } else {
      await expect(notice).toHaveCSS('animation-name', 'floating-message-in, floating-message-out')
    }

    const previewReads = [106, 107, 108].map(id =>
      page.waitForResponse(response => new URL(response.url()).pathname === `/api/chat/rooms/71/messages/${id}`))
    stack.publish(105, 'Queued oldest')
    stack.publish(106, 'Queued middle')
    stack.publish(107, 'Queued newest')
    stack.publish(108, 'Queued latest')
    await Promise.all((await Promise.all(previewReads)).map(response => response.finished()))
    await page.evaluate(() => new Promise<void>(done => requestAnimationFrame(() => requestAnimationFrame(() => done()))))
    const dismiss = notice.getByRole('button', { name: 'Dismiss message notification' })
    await dismiss.focus()
    await dismiss.press('Enter')
    await expect(notice).toContainText('Queued newest')
    await notice.getByRole('button', { name: 'Dismiss message notification' }).click()
    await expect(notice).toContainText('Queued latest')
    expect(TOAST_DURATION_MS).toBe(6000)
    await expect(notice).toHaveCount(0, { timeout: 7000 })
    expect(stack.room.unreadCount).toBe(5)
    expect(stack.writes).toEqual([])
  })
}

test('FU02 scaled mobile preview and focus scrolling clear the measured capsule', async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 700 })
  await page.emulateMedia({ reducedMotion: 'reduce' })
  const inbox = await fixture(page)
  await page.goto('/welcome/notifications')
  await inbox.ready()
  await page.addStyleTag({ content: ':root { font-size: 125%; --flow-header-top: 30px }' })
  inbox.publish(121, 'Incoming message')
  const toast = page.locator('.floating-message')
  await expect(toast).toBeVisible()
  for (const height of ['auto', '90px']) {
    await page.locator('.flow-header').evaluate((header, size) => { header.style.height = size }, height)
    await expect.poll(() => toast.evaluate(element => {
      const header = document.querySelector('.flow-header')!.getBoundingClientRect()
      const preview = element.getBoundingClientRect()
      const start = parseFloat(getComputedStyle(document.documentElement).scrollPaddingBlockStart)
      return preview.top >= header.bottom + 8 && Math.abs(preview.top - start) < 1
    })).toBe(true)
  }
  for (const width of [320, 355, 390, 430]) {
    await page.setViewportSize({ width, height: 700 })
    await expect.poll(() => toast.evaluate(element => {
      const bounds = element.getBoundingClientRect()
      const tools = document.querySelector('.flow-tools')!.getBoundingClientRect()
      const header = document.querySelector('.flow-header')!.getBoundingClientRect()
      const last = document.querySelector('.flow-you')!.getBoundingClientRect()
      return {
        dock: last.right <= document.querySelector('.flow-nav')!.getBoundingClientRect().right,
        fits: bounds.left >= 0 && bounds.right <= innerWidth && document.documentElement.scrollWidth <= innerWidth,
        controls: tools.right <= header.right - 4 && document.querySelector('.flow-brand')!.getBoundingClientRect().right <= tools.left,
      }
    })).toEqual({ dock: true, fits: true, controls: true })
  }
})

test('FU02 mobile keyboard hides the shared capsule and dock until viewport recovery', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await fixture(page)
  await page.route('**/api/chat/rooms/71/messages*', route => route.fulfill({ json: { items: [], page: 0, size: 30, total: 0, throughId: 0, newerCount: 0, messageRevision: 0 } }))
  await page.goto('/welcome/messages/71')
  const header = page.locator('.flow-header')
  const dock = page.locator('.flow-nav')
  await expect(dock).toBeVisible()
  await expect(page.locator('#chat-message-input')).toBeEnabled()
  await page.locator('#chat-message-input').focus()
  await expect(page.locator('#chat-message-input')).toBeFocused()
  await page.setViewportSize({ width: 390, height: 510 })
  await expect(header).toBeHidden()
  await expect(dock).toBeHidden()
  await expect(page.locator('.chat-thread-head')).toBeVisible()
  await expect(page.locator('html')).toHaveCSS('scroll-padding-block-start', '0px')
  await page.setViewportSize({ width: 390, height: 844 })
  await expect(header).toBeVisible()
  await expect(dock).toBeVisible()
})
