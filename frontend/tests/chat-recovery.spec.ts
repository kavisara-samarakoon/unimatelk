import { expect, test, type Page } from '@playwright/test'
import { writeFile } from 'node:fs/promises'
import type { ChatMessageDto } from '../src/lib/api'
import { PAGE_SIZE, RECOVERY_PAGE_LIMIT } from '../src/lib/chatRecovery'

test.skip(process.env.UNIMATELK_R02_BROWSER !== 'true', 'Requires the disposable two-participant MySQL fixture')

const room = '/welcome/messages/100'
const endpoint = '/api/chat/rooms/100/messages'

async function signIn(page: Page, user: 'viewer' | 'browser') {
  await page.goto('/welcome/signin?next=%2Fsafety')
  await page.getByLabel('Email', { exact: true }).fill('account-deletion-' + user + '@example.invalid')
  await page.getByLabel('Password', { exact: true }).fill('Coastal-fixture-2026!')
  await page.getByRole('button', { name: 'Sign in', exact: true }).click()
  await expect(page).toHaveURL(/\/welcome\/safety/)
}

// Keep the native socket, handshake, cookies, broker and incoming frames real.
// Only withhold the viewer's room SUBSCRIBE, before it reaches the wire.
function installGate(hold: boolean) {
  const send = WebSocket.prototype.send
  let closeSocket: () => void
  let release: (() => void) | undefined
  WebSocket.prototype.send = function (data) {
    if (typeof data === 'string' && data.startsWith('SUBSCRIBE') && data.includes('/topic/rooms/100')) {
      closeSocket = () => this.close()
      if (hold) {
        release = () => send.call(this, data)
        return
      }
    }
    send.call(this, data)
  }
  Object.assign(window, {
    interrupt() { hold = true; closeSocket() },
    held() { return !!release },
    resume() { hold = false; release?.(); release = undefined },
  })
}

test('F01-R04 exact 31 persisted messages before Live', async ({ browser, page, baseURL }) => {
  expect(baseURL).toMatch(/^https:\/\/127\.0\.0\.1:\d+$/)
  const peer = await browser.newPage({ baseURL })
  let releasePage!: () => void
  const heldPage = new Promise<void>(resolve => { releasePage = resolve })
  try {
    await signIn(page, 'viewer')
    await signIn(peer, 'browser')
    await page.addInitScript(installGate, true)
    const requests: string[] = []
    let secondPage = false
    const history = '**' + endpoint + '?*'
    await page.route(history, async route => {
      const query = new URL(route.request().url()).searchParams
      requests.push(query.toString())
      if (query.get('page') === '1') {
        secondPage = true
        await heldPage
      }
      await route.continue()
    })
    const first = page.waitForResponse(history)
    await page.goto(room)
    const initial = await (await first).json()
    expect(initial.total).toBe(2)
    await page.waitForFunction(() => Reflect.get(window, 'held')())
    const csrf = await (await peer.request.get('/api/csrf')).json()
    for (let index = 1; index <= 29; index++) {
      const response = await peer.request.post(endpoint, {
        headers: { [csrf.headerName]: csrf.token }, data: { content: 'R04 gap ' + index },
      })
      expect(response.status()).toBe(201)
    }
    const persisted = await (await peer.request.get(endpoint + '?size=100')).json()
    expect(persisted.total).toBe(31)
    expect(persisted.items.slice(0, 2)).toEqual(initial.items)
    const expected = (persisted.items as ChatMessageDto[]).reverse()
    expect(new Set(expected.map(row => row.id)).size).toBe(31)

    await page.evaluate(() => {
      const observer = new MutationObserver(() => {
        if (![...document.querySelectorAll('span')].some(element => element.textContent === 'Live')) return
        observer.disconnect()
        Reflect.set(window, 'rowsAtLive',
          [...document.querySelectorAll('.chat-bubble-text')].map(element => element.textContent))
      })
      observer.observe(document.body, { childList: true, subtree: true, characterData: true })
    })
    await page.evaluate(() => Reflect.get(window, 'resume')())
    const live = page.getByText('Live', { exact: true })
    await expect.poll(async () => secondPage || await live.isVisible()).toBe(true)
    const before = await page.getByRole('log').locator('.chat-bubble-text').allTextContents()
    const liveBeforeSecondPage = await live.isVisible()
    const evidence = process.env.R02_EVIDENCE
    if (evidence) await writeFile(evidence + '/exact-before.json', JSON.stringify({
      requests, secondPage, liveBeforeSecondPage, rendered: before, persisted: expected,
    }, null, 2))
    expect(liveBeforeSecondPage, `Displayed ${before.length} of 31 persisted rows`).toBe(false)
    expect(secondPage).toBe(true)
    releasePage()
    await expect(live).toBeVisible()
    const rendered = await page.evaluate(() => Reflect.get(window, 'rowsAtLive'))
    expect(rendered).toEqual(expected.map(row => row.content))
    if (evidence) {
      await page.screenshot({ path: evidence + '/exact.png' })
      await writeFile(evidence + '/exact.json', JSON.stringify({ requests, rendered, persisted: expected }, null, 2))
    }
  } finally {
    releasePage()
    await peer.close()
  }
})

for (const [scenario, count] of [
  ['A', 1], ['B', 35], ['C', 35], ['D', 35], ['E', RECOVERY_PAGE_LIMIT * PAGE_SIZE + 5],
] as const) {
  test('F01-R02-' + scenario + ' real peer recovery', async ({ browser, page, baseURL }) => {
    expect(baseURL).toMatch(/^https:\/\/127\.0\.0\.1:\d+$/)
    const peer = await browser.newPage({ baseURL })
    try {
      await signIn(page, 'viewer')
      await signIn(peer, 'browser')
      await peer.goto(room)
      const live = page.getByText('Live', { exact: true })
      await expect(peer.getByText('Live', { exact: true })).toBeVisible()
      const csrf = await (await peer.request.get('/api/csrf')).json()
      const prefix = 'R02-' + scenario + ' message '
      const sent: string[] = []
      const events: string[] = []
      const send = async () => {
        const content = prefix + String(sent.length + 1).padStart(3, '0')
        if (scenario === 'A') {
          await peer.getByLabel('Message text').fill(content)
          await peer.getByRole('button', { name: 'Send', exact: true }).click()
          await expect(peer.getByRole('log').getByText(content, { exact: true })).toBeVisible()
        } else {
          const response = await peer.request.post(endpoint, {
            headers: { [csrf.headerName]: csrf.token }, data: { content },
          })
          expect(response.status()).toBe(201)
        }
        sent.push(content)
      }
      const receipts: string[] = []
      page.on('websocket', ws => {
        ws.on('framesent', ({ payload }) => {
          if (payload.toString().startsWith('SUBSCRIBE')) events.push('sent ' + /^id:(.+)$/m.exec(payload.toString())?.[1])
        })
        ws.on('framereceived', ({ payload }) => {
          const id = /^receipt-id:(room-100-\d+)/m.exec(payload.toString())?.[1]
          if (id) { receipts.push(id); events.push('receipt ' + id) }
        })
      })
      const pages: number[] = []
      let failOnce = scenario === 'D'
      let releasePage!: () => void
      const pause = new Promise<void>(resolve => { releasePage = resolve })
      const history = '**' + endpoint + '?*'
      await page.route(history, async route => {
        const index = Number(new URL(route.request().url()).searchParams.get('page'))
        pages.push(index)
        events.push('history ' + index)
        if (index === 1 && scenario === 'C') await pause
        if (index === 1 && failOnce) {
          failOnce = false
          events.push('503')
          return route.fulfill({ status: 503, json: {} })
        }
        await route.continue()
      })
      await page.addInitScript(installGate, scenario === 'A')
      const initial = page.waitForResponse(history)
      const inbox = page.waitForResponse('**/api/chat/rooms')
      await page.goto(room)
      for (const response of await Promise.all([initial, inbox])) {
        expect(response.ok()).toBe(true)
        await response.finished()
      }
      const log = page.getByRole('log')
      const bubbles = log.locator('.chat-bubble-text').filter({ hasText: prefix })
      await expect(log.locator('.chat-bubble-text').first()).toBeVisible()
      events.push('inbox and initial history loaded')
      if (scenario !== 'A') {
        await expect(live).toBeVisible()
        await page.evaluate(() => Reflect.get(window, 'interrupt')())
        events.push('viewer socket closed')
      }
      await page.waitForFunction(() => Reflect.get(window, 'held')())
      events.push('SUBSCRIBE held before registration')
      await expect(live).toHaveCount(0)
      expect(receipts).toHaveLength(scenario === 'A' ? 0 : 1)
      for (let i = 0; i < count; i++) await send()
      await expect(bubbles).toHaveCount(0)
      events.push(count + ' sent while held')
      expect(pages).toEqual(scenario === 'A' ? [0] : [0, 0])
      pages.length = 0
      await page.evaluate(() => Reflect.get(window, 'resume')())
      if (scenario === 'C') {
        await expect.poll(() => pages.includes(1)).toBe(true)
        await send()
        await send()
        await expect(log.getByText(sent.at(-1)!, { exact: true })).toBeVisible()
        events.push('two more delivered live during page 1')
        releasePage()
      }
      const evidence = process.env.R02_EVIDENCE
      if (scenario === 'D' || scenario === 'E') {
        await expect(page.getByText('Some messages may be missing.')).toBeVisible()
        await expect(live).toHaveCount(0)
        expect(pages).toEqual(scenario === 'D' ? [0, 1] : Array.from({ length: RECOVERY_PAGE_LIMIT }, (_, i) => i))
        expect(await bubbles.count()).toBeGreaterThan(0)
        if (evidence) await page.screenshot({ path: evidence + '/' + scenario + '-partial.png' })
        events.push('visible incomplete state, retry clicked')
        await page.getByRole('button', { name: 'Retry history' }).click()
      }
      await expect(live).toBeVisible()
      expect(new Set(receipts).size).toBe(scenario === 'A' ? 1 : 2)
      if (scenario === 'A') {
        await expect(bubbles).toHaveText(sent)
        await send()
        events.push('second sent after receipt and catch-up')
      }
      if (scenario === 'D') expect(pages).toEqual([0, 1, 1])
      if (scenario === 'E') expect(pages.at(-1)).toBe(RECOVERY_PAGE_LIMIT)
      await expect(bubbles).toHaveText(sent)
      const stored: ChatMessageDto[] = []
      for (let index = 0; index <= Math.ceil(sent.length / PAGE_SIZE); index++) {
        const response = await peer.request.get(endpoint + '?size=30&page=' + index)
        expect(response.ok()).toBe(true)
        const result = await response.json()
        stored.push(...result.items)
        if (stored.length >= result.total) break
      }
      const rows = stored.reverse().filter(m => m.content?.startsWith(prefix))
      expect(new Set(rows.map(m => m.id)).size).toBe(sent.length)
      const rendered = await bubbles.allTextContents()
      expect(rendered).toEqual(rows.map(m => m.content))
      events.push('exactly once in persisted order')
      if (evidence) {
        await page.screenshot({ path: evidence + '/' + scenario + '-complete.png' })
        await writeFile(evidence + '/' + scenario + '.json', JSON.stringify({
          events, pages, rendered, stored: rows.map(({ id, createdAt, content }) => ({ id, createdAt, content })),
        }, null, 2))
      }
    } finally {
      await peer.close()
    }
  })
}
