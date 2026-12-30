import { expect, test, type Page } from '@playwright/test'

test.skip(process.env.UNIMATELK_P05_BROWSER !== 'true', 'Requires the disposable P05 Isha, Noah and Kavya fixture')

const roomNoah = 7501
const roomKavya = 7502
const notice = (page: Page) => page.getByRole('complementary', { name: 'Incoming message notification' })

async function signIn(page: Page, name: 'isha' | 'noah' | 'kavya') {
  await page.goto('/welcome/signin')
  await page.getByLabel('Email', { exact: true }).fill(name + '@unimatelk.test')
  await page.getByLabel('Password', { exact: true }).fill('UniMateLK-Manual-Only!2026')
  await page.getByRole('button', { name: 'Sign in', exact: true }).click()
  await expect(page).toHaveURL(/\/welcome\/dashboard$/)
}

async function headers(page: Page) {
  const result = await page.request.get('/api/csrf')
  const { headerName, token } = await result.json()
  return { [headerName]: token }
}

async function send(page: Page, roomId: number, content: string) {
  const response = await page.request.post(`/api/chat/rooms/${roomId}/messages`, {
    headers: await headers(page), data: { content },
  })
  expect(response.status()).toBe(201)
  return response.json()
}

async function unread(page: Page, id: number): Promise<number> {
  const response = await page.request.get('/api/chat/rooms')
  expect(response.status()).toBe(200)
  const rooms = await response.json() as { roomId: number; unreadCount: number }[]
  return rooms.find(room => room.roomId === id)?.unreadCount ?? 0
}

test('P05 real authenticated inbox works across routes, reconnect and blocking', async ({ browser, baseURL }) => {
  test.setTimeout(85_000)
  expect(baseURL).toBe('http://127.0.0.1:4192')
  const isha = await browser.newPage({ baseURL, viewport: { width: 1440, height: 900 } })
  const noah = await browser.newPage({ baseURL })
  const kavya = await browser.newPage({ baseURL })
  const sockets: string[] = []
  const subscriptions: string[] = []
  let receipts = 0
  let reconnectedSnapshots = 0
  await isha.addInitScript(() => {
    const sendFrame = WebSocket.prototype.send
    WebSocket.prototype.send = function (data) {
      if (typeof data === 'string' && data.includes('/topic/chat-inbox/501')) {
        Reflect.set(window, 'closeInboxFixture', () => this.close())
      }
      sendFrame.call(this, data)
    }
  })
  isha.on('response', response => {
    if (receipts >= 2 && response.ok() && new URL(response.url()).pathname === '/api/chat/rooms') reconnectedSnapshots++
  })
  isha.on('websocket', socket => {
    sockets.push(socket.url())
    socket.on('framesent', frame => {
      const data = frame.payload.toString()
      if (data.startsWith('SUBSCRIBE')) subscriptions.push(/^destination:(.+)$/m.exec(data)?.[1] ?? '')
    })
    socket.on('framereceived', frame => {
      if (/^receipt-id:inbox-501-/m.test(frame.payload.toString())) receipts++
    })
  })
  const marker = String(Date.now())
  try {
    await signIn(isha, 'isha')
    await signIn(noah, 'noah')
    await signIn(kavya, 'kavya')
    const existingBlocks = await (await isha.request.get('/api/safety/blocks')).json() as { blockedUserId: number }[]
    if (existingBlocks.some(block => block.blockedUserId === 503)) {
      const unblock = await isha.request.delete('/api/safety/block/503', { headers: await headers(isha) })
      expect(unblock.status()).toBe(200)
    }
    await expect.poll(() => receipts).toBe(1)
    const upload = await noah.request.post('/api/profile/me/profile-photo', {
      headers: await headers(noah),
      multipart: { file: { name: 'synthetic.png', mimeType: 'image/png',
        buffer: Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAgAAAAICAIAAABLbSncAAAAEUlEQVR4nGO45J2AFTEMLQkAVHNfQUXBGlMAAAAASUVORK5CYII=', 'base64') } },
    })
    expect(upload.status()).toBe(200)
    const portrait = (await upload.json()).url
    const before = await unread(isha, roomNoah)
    const first = 'New Noah message ' + marker
    await send(noah, roomNoah, first)
    const toast = notice(isha)
    await expect(toast).toContainText(first)
    await expect(toast).toContainText('Noah Silva')
    await expect(toast.locator('img')).toHaveAttribute('src', portrait)
    await expect(toast.locator('img')).toHaveJSProperty('naturalWidth', 8)
    await expect(toast.locator('time')).toHaveAttribute('datetime', /Z$/)
    const dismiss = toast.getByRole('button', { name: 'Dismiss message notification' })
    await dismiss.focus()
    await dismiss.press('Space')
    await expect(toast).toHaveCount(0)
    expect(await unread(isha, roomNoah)).toBe(before + 1)

    await isha.getByRole('link', { name: /^Notifications/ }).click()
    await expect(isha).toHaveURL(/\/welcome\/notifications$/)
    const next = 'Second Noah message ' + marker
    await send(noah, roomNoah, next)
    await expect(toast).toContainText(next)
    const open = toast.getByRole('link', { name: 'Open conversation with Noah Silva' })
    await open.focus()
    await open.press('Enter')
    await expect(isha).toHaveURL(new RegExp('/welcome/messages/' + roomNoah + '$'))
    await expect(isha.getByText('Live', { exact: true })).toBeVisible()
    const same = 'Already viewing ' + marker
    await send(noah, roomNoah, same)
    await expect(isha.getByRole('log').getByText(same)).toBeVisible()
    await expect(toast).toHaveCount(0)
    const another = 'Kavya in the other conversation ' + marker
    await send(kavya, roomKavya, another)
    await expect(toast).toContainText(another)
    await expect(toast).toContainText('Kavya Fernando')
    expect(sockets).toHaveLength(1)
    expect(subscriptions).toEqual(['/topic/chat-inbox/501', '/topic/rooms/7501'])

    // The phone-sized layout keeps the notice between the header and composer.
    await isha.setViewportSize({ width: 390, height: 844 })
    await isha.emulateMedia({ reducedMotion: 'reduce' })
    await expect(toast).toHaveCSS('animation-name', 'none')
    const toastBox = await toast.boundingBox()
    const composerBox = await isha.getByLabel('Message text').boundingBox()
    expect(toastBox!.y + toastBox!.height).toBeLessThan(composerBox!.y)
    const blocked = await isha.request.post('/api/safety/block/503', { headers: await headers(isha) })
    expect(blocked.status()).toBe(200)
    await expect(toast).toHaveCount(0)
    const denied = await kavya.request.post(`/api/chat/rooms/${roomKavya}/messages`, {
      headers: await headers(kavya), data: { content: 'Blocked synthetic message' },
    })
    expect([400, 403]).toContain(denied.status())
    await expect(toast).toHaveCount(0)

    await isha.getByRole('link', { name: 'Home', exact: true }).click()
    await expect(isha).toHaveURL(/\/welcome\/dashboard$/)
    const prior = await unread(isha, roomNoah)
    await isha.context().setOffline(true)
    await isha.evaluate(() => Reflect.get(window, 'closeInboxFixture')())
    const missed = 'Noah while disconnected ' + marker
    await send(noah, roomNoah, missed)
    await isha.context().setOffline(false)
    await expect.poll(() => receipts, { timeout: 15_000 }).toBe(2)
    await expect.poll(() => reconnectedSnapshots).toBeGreaterThan(0)
    await expect.poll(() => unread(isha, roomNoah)).toBe(prior + 1)
    await expect(toast).toHaveCount(0)
    const newest = 'Live again ' + marker
    await send(noah, roomNoah, newest)
    await expect(toast).toContainText(newest)
    await expect(toast).not.toContainText(missed)
    expect(sockets).toHaveLength(2)

    const deletionTarget = await send(noah, roomNoah, 'Noah will delete this ' + marker)
    const remove = await noah.request.delete(`/api/chat/rooms/${roomNoah}/messages/${deletionTarget.id}?everyone=true`, {
      headers: await headers(noah),
    })
    expect(remove.status()).toBe(204)
    await expect(toast).toHaveCount(0)
  } finally {
    await Promise.all([isha.close(), noah.close(), kavya.close()])
  }
})
