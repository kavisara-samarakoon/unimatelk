import { expect, test, type Page } from '@playwright/test'

test.skip(process.env.UNIMATELK_P04_BROWSER !== 'true', 'Requires the disposable P04 Isha, Noah and Kavya fixture')

const conversation = '/welcome/messages/7401'
const endpoint = '/api/chat/rooms/7401/messages'
const row = (page: Page, id: number) => page.locator('[data-chat-message-id="' + id + '"]')
const log = (page: Page) => page.getByRole('log')
const text = (page: Page, content: string) => log(page).getByText(content, { exact: true })

async function signIn(page: Page, name: 'isha' | 'noah' | 'kavya') {
  await page.goto('/welcome/signin')
  await page.getByLabel('Email', { exact: true }).fill(name + '@unimatelk.test')
  await page.getByLabel('Password', { exact: true }).fill('UniMateLK-Manual-Only!2026')
  await page.getByRole('button', { name: 'Sign in', exact: true }).click()
  await expect(page).toHaveURL(/\/welcome\/dashboard$/)
}

async function send(page: Page, content: string): Promise<number> {
  await page.getByLabel('Message text').fill(content)
  const pending = page.waitForResponse(response =>
    new URL(response.url()).pathname === endpoint && response.request().method() === 'POST')
  await page.getByRole('button', { name: 'Send', exact: true }).click()
  const response = await pending
  expect(response.status()).toBe(201)
  return (await response.json()).id
}

async function remove(page: Page, id: number, everyone: boolean) {
  const csrfResponse = await page.request.get('/api/csrf')
  const { headerName, token } = await csrfResponse.json()
  return (await page.request.delete(endpoint + '/' + id + '?everyone=' + everyone, {
    headers: { [headerName]: token },
  })).status()
}

async function confirmation(page: Page, action: string) {
  await page.getByRole('dialog', { name: 'Message actions' }).getByRole('button', { name: action }).click()
  const dialog = page.getByRole('dialog', { name: 'Confirm message removal' })
  await expect(dialog.getByRole('button', { name: 'Cancel' })).toBeFocused()
  return dialog
}

async function live(page: Page) {
  await expect(page.getByText('Live', { exact: true })).toBeVisible({ timeout: 15_000 })
}

test('P04 real reply, accessible actions, private hide, synchronized deletion and reconnect', async ({ browser, baseURL }) => {
  test.setTimeout(90_000)
  expect(baseURL).toMatch(/^http:\/\/127\.0\.0\.1:4191$/)
  const desktop = await browser.newPage({ baseURL, viewport: { width: 1440, height: 900 } })
  const phone = await browser.newPage({ baseURL, viewport: { width: 390, height: 844 }, hasTouch: true, isMobile: true })
  const outsider = await browser.newPage({ baseURL })
  const run = String(Date.now())
  try {
    // Record the actual native socket so the test can simulate a dropped connection.
    await phone.addInitScript(() => {
      const send = WebSocket.prototype.send
      WebSocket.prototype.send = function (data) {
        if (typeof data === 'string' && data.includes('/topic/rooms/7401')) {
          Reflect.set(window, 'closeP04Socket', () => this.close())
        }
        send.call(this, data)
      }
    })
    // The enforcing fixture bounds concurrent password checks per source.
    await signIn(desktop, 'isha')
    await signIn(phone, 'noah')
    await signIn(outsider, 'kavya')
    await Promise.all([desktop.goto(conversation), phone.goto(conversation)])
    await Promise.all([live(desktop), live(phone)])

    const expired = log(desktop).getByText('P04 expired fixture message', { exact: true })
    await expect(expired).toBeVisible()
    const expiredId = Number(await expired.locator('xpath=ancestor::*[@data-chat-message-id]').getAttribute('data-chat-message-id'))
    expect(await remove(desktop, expiredId, true)).toBe(409)

    const originalText = 'P04 original ' + run
    const original = await send(desktop, originalText)
    await expect(row(phone, original)).toContainText(originalText)
    const hiddenText = 'P04 hidden from Noah ' + run
    const hidden = await send(desktop, hiddenText)
    await expect(text(phone, hiddenText)).toBeVisible()
    expect(await remove(outsider, original, true)).toBe(403)
    expect(await remove(phone, original, true)).toBe(403)

    await row(desktop, original).getByText(originalText, { exact: true }).click({ button: 'right' })
    await desktop.getByRole('dialog', { name: 'Message actions' }).getByRole('button', { name: 'Reply' }).click()
    await expect(desktop.getByLabel('Message text')).toBeFocused()
    const reply = await send(desktop, 'P04 quoted reply ' + run)
    const navigation = row(phone, reply).getByRole('button', { name: 'Go to original message from Isha Perera' })
    await expect(navigation).toContainText(originalText)
    await navigation.click()
    await expect(row(phone, original)).toBeFocused()

    const touch = await phone.context().newCDPSession(phone)
    const bubble = row(phone, hidden).getByText(hiddenText, { exact: true })
    await bubble.scrollIntoViewIfNeeded()
    const bounds = await bubble.boundingBox()
    expect(bounds).not.toBeNull()
    const x = bounds!.x + bounds!.width / 2
    const y = bounds!.y + bounds!.height / 2
    await touch.send('Input.dispatchTouchEvent', { type: 'touchStart', touchPoints: [{ x, y }] })
    try {
      await expect(row(phone, hidden)).toHaveAttribute('data-action-hold', 'true')
    } finally {
      await touch.send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] })
      await touch.detach()
    }

    await expect(phone.getByRole('dialog', { name: 'Message actions' })).toBeVisible()
    const canceled = await confirmation(phone, 'Delete for me')
    await canceled.getByRole('button', { name: 'Cancel' }).click()
    await phone.keyboard.press('Escape')
    await expect(bubble).toBeVisible()
    const action = row(phone, hidden).getByRole('button', { name: 'Message actions' })
    await expect(phone.locator('dialog.chat-message-dialog')).toHaveCount(0)
    await expect(action).toBeFocused()
    await action.press('Enter')
    await (await confirmation(phone, 'Delete for me')).getByRole('button', { name: 'Delete for me' }).click()
    await expect(text(phone, hiddenText)).toHaveCount(0)
    await expect(text(desktop, hiddenText)).toBeVisible()
    await phone.reload()
    await live(phone)
    await expect(text(phone, hiddenText)).toHaveCount(0)
    expect(await remove(phone, hidden, false)).toBe(409)

    await row(desktop, original).getByRole('button', { name: 'Message actions' }).click()
    await (await confirmation(desktop, 'Delete for everyone')).getByRole('button', { name: 'Delete for everyone' }).click()
    await Promise.all([desktop, phone].map(async page => {
      await expect(row(page, original)).toContainText('Message deleted')
      await expect(row(page, reply)).toContainText('Original message unavailable')
      await expect(text(page, originalText)).toHaveCount(0)
    }))
    expect(await remove(desktop, original, true)).toBe(409)

    await desktop.locator('#chat-image-input').setInputFiles({
      name: 'synthetic.png', mimeType: 'image/png',
      buffer: Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAgAAAAICAIAAABLbSncAAAAEUlEQVR4nGO45J2AFTEMLQkAVHNfQUXBGlMAAAAASUVORK5CYII=', 'base64'),
    })
    const uploaded = desktop.waitForResponse(response => new URL(response.url()).pathname === '/api/chat/rooms/7401/image')
    await desktop.getByRole('button', { name: 'Send image', exact: true }).click()
    const upload = await uploaded
    expect(upload.status()).toBe(200)
    const image = await upload.json()
    await expect(row(phone, image.id).locator('img')).toHaveJSProperty('naturalWidth', 8)
    await row(phone, image.id).getByRole('button', { name: 'Message actions' }).click()
    await phone.getByRole('dialog', { name: 'Message actions' }).getByRole('button', { name: 'Reply' }).click()
    const imageReply = await send(phone, 'P04 image reply ' + run)
    await expect(row(desktop, imageReply).getByRole('button', { name: 'Go to original message from Isha Perera' }))
      .toContainText('Image attachment')

    await phone.context().setOffline(true)
    await phone.evaluate(() => Reflect.get(window, 'closeP04Socket')())
    expect(await remove(desktop, image.id, true)).toBe(204)
    await phone.context().setOffline(false)
    await expect(row(phone, image.id)).toContainText('Message deleted', { timeout: 20_000 })
    await expect(row(phone, imageReply)).toContainText('Original message unavailable')
    expect((await phone.request.get(image.attachmentUrl)).status()).toBe(404)
    await phone.setViewportSize({ width: 844, height: 390 })
    await row(phone, imageReply).getByRole('button', { name: 'Message actions' }).click()
    await expect(phone.getByRole('dialog', { name: 'Message actions' })).toBeVisible()
    await phone.keyboard.press('Escape')

    await Promise.all([desktop.reload(), phone.reload()])
    await Promise.all([live(desktop), live(phone)])
    await expect(row(desktop, original)).toContainText('Message deleted')
    await expect(row(phone, image.id)).toContainText('Message deleted')
    await expect(text(phone, hiddenText)).toHaveCount(0)
  } finally {
    await Promise.all([desktop.close(), phone.close(), outsider.close()])
  }
})
