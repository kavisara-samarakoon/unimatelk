import { expect, test, type Page } from '@playwright/test'

test.skip(process.env.UNIMATELK_P06_BROWSER !== 'true', 'Requires the disposable P06 fixture')

const noahRoom = 7601
const kavyaRoom = 7602
const roomPath = (room: number) => '/welcome/messages/' + room
const toast = (page: Page) => page.getByRole('complementary', { name: 'Incoming message notification' })
const mute = (page: Page) => page.getByRole('button', { name: 'Mute conversation', exact: true })
const unmute = (page: Page) => page.getByRole('button', { name: 'Unmute conversation', exact: true })

async function signIn(page: Page, name: 'isha' | 'noah' | 'kavya') {
  await page.goto('/welcome/signin')
  await page.getByLabel('Email', { exact: true }).fill(name + '@unimatelk.test')
  await page.getByLabel('Password', { exact: true }).fill('UniMateLK-Manual-Only!2026')
  await page.getByRole('button', { name: 'Sign in', exact: true }).click()
  await expect(page).toHaveURL(/\/welcome\/dashboard$/)
}

async function csrf(page: Page) {
  const res = await page.request.get('/api/csrf')
  expect(res.ok()).toBe(true)
  const { headerName, token } = await res.json()
  return { [headerName]: token }
}

async function send(page: Page, room: number, content: string) {
  const res = await page.request.post('/api/chat/rooms/' + room + '/messages', {
    headers: await csrf(page), data: { content },
  })
  expect(res.status()).toBe(201)
}

function snapshot(page: Page) {
  return page.waitForResponse(response => response.ok() && new URL(response.url()).pathname === '/api/chat/rooms')
}

test('P06 persistent per-member mute, unread and realtime consistency with real authenticated sessions', async ({ browser, baseURL }) => {
  test.setTimeout(95_000)
  expect(baseURL).toBe('http://127.0.0.1:4193')
  const desk = await browser.newPage({ baseURL, viewport: { width: 1440, height: 900 } })
  const phone = await browser.newPage({ baseURL, viewport: { width: 375, height: 812 }, isMobile: true, hasTouch: true })
  const noah = await browser.newPage({ baseURL })
  const kavya = await browser.newPage({ baseURL })
  await desk.addInitScript(() => localStorage.setItem('unimatelk-theme', 'light'))
  await phone.addInitScript(() => localStorage.setItem('unimatelk-theme', 'dark'))
  const events: string[] = []
  let receipts = 0
  let connections = 0
  await desk.addInitScript(() => {
    const sendFrame = WebSocket.prototype.send
    WebSocket.prototype.send = function (data) {
      if (typeof data === 'string' && data.includes('/topic/chat-inbox/501')) {
        Reflect.set(window, 'closeP06Inbox', () => this.close())
      }
      sendFrame.call(this, data)
    }
  })
  desk.on('websocket', socket => {
    connections++
    socket.on('framereceived', frame => {
      const payload = frame.payload.toString()
      if (/^receipt-id:inbox-501-/m.test(payload)) receipts++
      if (payload.includes('INBOX_')) events.push(payload)
    })
  })

  try {
    await signIn(desk, 'isha')
    await signIn(phone, 'isha')
    await signIn(noah, 'noah')
    await signIn(kavya, 'kavya')
    await expect(desk.locator('html')).toHaveAttribute('data-theme', 'light')
    await expect(phone.locator('html')).toHaveAttribute('data-theme', 'dark')

    await desk.goto('/welcome/discover?view=friends')
    await desk.getByRole('textbox', { name: 'Name or keyword', exact: true }).fill('Noah')
    await desk.getByRole('button', { name: 'Search', exact: true }).click()
    await expect(desk.getByText('No matching student profiles found.')).toBeVisible()
    await desk.getByRole('textbox', { name: 'Name or keyword', exact: true }).fill('Kavya')
    await desk.getByRole('button', { name: 'Search', exact: true }).click()
    await expect(desk.getByRole('link', { name: 'Open profile for Kavya Fernando' })).toBeVisible()
    const { publicId } = await (await noah.request.get('/api/users/me/public-id')).json()
    await desk.getByRole('combobox', { name: /^Search by/ }).selectOption('publicId')
    await desk.getByLabel('UniMateLK ID', { exact: true }).fill(publicId)
    await desk.getByRole('button', { name: 'Search', exact: true }).click()
    await expect(desk.getByRole('link', { name: 'Open profile for Noah Silva' })).toBeVisible()

    await desk.goto(roomPath(noahRoom))
    await phone.goto(roomPath(noahRoom))
    await expect(mute(desk)).toBeVisible()
    await expect(mute(phone)).toBeVisible()
    const mobileButton = (await mute(phone).boundingBox())!
    expect(mobileButton.x + mobileButton.width).toBeLessThanOrEqual(375)
    expect(mobileButton.height).toBeGreaterThanOrEqual(44)
    await expect(desk.getByText('Live', { exact: true })).toBeVisible()
    await expect(phone.getByText('Live', { exact: true })).toBeVisible()
    const synced = snapshot(desk)
    await mute(phone).click()
    await synced
    await expect(unmute(phone)).toBeVisible()
    await expect(unmute(desk)).toBeVisible()
    expect(events.some(event => event.includes('{"event":"INBOX_REFRESH"}'))).toBe(true)
    const noahRooms = await (await noah.request.get('/api/chat/rooms')).json()
    expect(noahRooms.find((room: { roomId: number }) => room.roomId === noahRoom).muted).toBe(false)

    await phone.reload()
    await expect(unmute(phone)).toBeVisible()
    await phone.goto('/welcome/messages')
    const signedInAgain = await browser.newPage({ baseURL })
    try {
      await signIn(signedInAgain, 'isha')
      await signedInAgain.goto(roomPath(noahRoom))
      await expect(unmute(signedInAgain)).toBeVisible()
    } finally {
      await signedInAgain.close()
    }
    await desk.bringToFront()
    // SPA navigation preserves the authenticated STOMP connection.
    const beforeSockets = connections
    await desk.getByRole('link', { name: 'Home', exact: true }).click()
    await expect(desk).toHaveURL(/\/welcome\/dashboard$/)
    const mutedReceipt = desk.waitForResponse(async response => {
      if (!response.ok() || new URL(response.url()).pathname !== '/api/chat/rooms') return false
      const rooms = await response.json() as { roomId: number; unreadCount: number; muted: boolean }[]
      return rooms.some(room => room.roomId === noahRoom && room.muted && room.unreadCount === 1)
    })
    await send(noah, noahRoom, 'P06 muted and still unread')
    await mutedReceipt
    const phoneUnread = phone.getByRole('link', { name: /Noah Silva.*1 unread message/ })
    await expect(phoneUnread).toBeVisible()
    await expect(toast(desk)).toHaveCount(0)

    await send(kavya, kavyaRoom, 'P06 other room still notifies')
    await expect(toast(desk)).toContainText('P06 other room still notifies')
    await toast(desk).getByRole('link', { name: 'Open conversation with Kavya Fernando' }).click()
    await expect(desk.getByRole('log').getByText('P06 other room still notifies')).toBeVisible()
    const noahConversation = desk.getByRole('link', { name: /Noah Silva.*1 unread message/ })
    await expect(noahConversation).toBeVisible()
    await noahConversation.click()
    await expect(desk.getByRole('log').getByText('P06 muted and still unread')).toBeVisible()
    await expect(noahConversation).toHaveCount(0)
    await expect(phoneUnread).toHaveCount(0)
    await unmute(desk).click()
    await expect(mute(desk)).toBeVisible()
    await send(noah, noahRoom, 'P06 active thread delivery')
    await expect(desk.getByRole('log').getByText('P06 active thread delivery')).toBeVisible()
    await expect(toast(desk)).toHaveCount(0)
    expect(connections).toBe(beforeSockets)

    await desk.getByRole('link', { name: 'Home', exact: true }).click()
    await expect(desk).toHaveURL(/\/welcome\/dashboard$/)
    await send(noah, noahRoom, 'P06 live again before block')
    await expect(toast(desk)).toContainText('P06 live again before block')
    const block = await desk.request.post('/api/safety/block/502', { headers: await csrf(desk) })
    expect(block.status()).toBe(200)
    await expect(toast(desk)).toHaveCount(0)
    const denied = await noah.request.post('/api/chat/rooms/' + noahRoom + '/messages', {
      headers: await csrf(noah), data: { content: 'P06 must not arrive while blocked' },
    })
    expect([400, 403]).toContain(denied.status())
    expect((await desk.request.get('/api/chat/rooms/' + noahRoom + '/messages')).status()).toBe(403)
    const unblock = await desk.request.delete('/api/safety/block/502', { headers: await csrf(desk) })
    expect(unblock.status()).toBe(200)
    await expect(toast(desk)).toHaveCount(0)

    const beforeReconnect = receipts
    await desk.context().setOffline(true)
    await desk.evaluate(() => Reflect.get(window, 'closeP06Inbox')())
    await send(noah, noahRoom, 'P06 history while disconnected')
    await desk.context().setOffline(false)
    const firstReconciled = desk.waitForResponse(response => receipts > beforeReconnect
      && response.ok() && new URL(response.url()).pathname === '/api/chat/rooms')
    await expect.poll(() => receipts, { timeout: 15_000 }).toBe(beforeReconnect + 1)
    await (await firstReconciled).finished()
    await expect(toast(desk)).toHaveCount(0)
    await send(noah, noahRoom, 'P06 new after reconnect')
    await expect(toast(desk)).toContainText('P06 new after reconnect')
    await expect(toast(desk)).not.toContainText('P06 history while disconnected')
    expect(connections).toBe(beforeSockets + 1)
  } finally {
    await Promise.all([desk.close(), phone.close(), noah.close(), kavya.close()])
  }
})

