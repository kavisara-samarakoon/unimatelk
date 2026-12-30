import { deferred } from './deferred.ts'
import { expect, test, type Page } from '@playwright/test'
import AxeBuilder from '@axe-core/playwright'
import type { ChatMessageDto } from '../src/lib/api'

const ONE_BY_ONE_PNG = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==',
  'base64',
)

const PORTRAIT_PNG = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAHgAAADwCAAAAADu7P+7AAAAfUlEQVR4nO3NMQEAAAwCIKMb3QL790AB0icRi8VisVgsFovFYrFYLBaLxWKxWCwWi8VisVgsFovFYrFYLBaLxWKxWCwWi8VisVgsFovFYrFYLBaLxWKxWCwWi8VisVgsFovFYrFYLBaLxWKxWCwWi8VisVgsFovFYrFYLL4NbNdDSc3pkKYAAAAASUVORK5CYII=', 'base64')

function stompFrame(command: string, headers: Record<string, string>, body = ''): string {
  const lines = [command, ...Object.entries(headers).map(([k, v]) => `${k}:${v}`), '', body]
  return `${lines.join('\n')}\u0000`
}

function mockMessagePage<T extends { id: number }>(url: URL, newestFirst: readonly T[]) {
  const page = Number(url.searchParams.get('page') ?? '0')
  const size = Number(url.searchParams.get('size') ?? '30')
  const afterId = url.searchParams.get('afterId')
  if (afterId === null) {
    return { items: newestFirst.slice(page * size, (page + 1) * size), page, size, total: newestFirst.length }
  }
  const throughId = Number(url.searchParams.get('throughId') ?? Math.max(0, ...newestFirst.map(row => row.id)))
  const snapshot = newestFirst.filter(row => row.id <= throughId)
  return {
    items: snapshot.slice(page * size, (page + 1) * size), page, size, total: snapshot.length,
    throughId, newerCount: snapshot.filter(row => row.id > Number(afterId)).length,
  }
}

async function setupFullMockStack(
  page: Page,
  opts: {
    approvedAdmin?: boolean
    mainAdmin?: boolean
    staffMfa?: boolean
    sessionStatus?: 200 | 401
    rejectNextWs?: boolean
    holdMessagesFetch?: Promise<void>
    holdConnected?: Promise<void>
    manualReceipts?: boolean
    loseTextConfirmation?: boolean
    holdTextConfirmation?: Promise<void>
  } = {},
) {
  let authed = (opts.sessionStatus ?? 200) === 200
  const approvedAdmin = opts.approvedAdmin ?? false

  const me = {
    authenticated: true as const,
    id: opts.mainAdmin ? 5 : 11,
    userId: opts.mainAdmin ? 5 : 11,
    name: approvedAdmin ? 'Moderator Admin' : 'Kavindu Jayawardena',
    email: approvedAdmin ? 'admin@campus.invalid' : 'kavindu@campus.invalid',
    picture: null,
    role: approvedAdmin ? (opts.mainAdmin ? 'MAIN_ADMIN' : 'ADMIN') : 'STUDENT',
    status: 'ACTIVE' as const,
    approvedAdmin,
    staffMfa: opts.staffMfa ?? false,
  }

  let incoming = [
    {
      id: 101,
      fromUserId: 24,
      fromName: 'Achini Jayawardena',
      fromPicture: null,
      toUserId: 11,
      toName: me.name,
      purpose: 'ROOMMATE',
      status: 'PENDING' as const,
      createdAt: '2026-11-26T10:00:00Z',
    },
    {
      id: 102,
      fromUserId: 25,
      fromName: 'Dinithi Perera',
      fromPicture: null,
      toUserId: 11,
      toName: me.name,
      purpose: 'SOCIAL',
      status: 'PENDING' as const,
      createdAt: '2026-11-26T11:00:00Z',
    },
    {
      id: 103,
      fromUserId: 27,
      fromName: 'Historical Sender',
      fromPicture: null,
      toUserId: 11,
      toName: me.name,
      purpose: null,
      status: 'PENDING' as const,
      createdAt: '2026-11-25T11:00:00Z',
    },
  ]

  let outgoing = [
    {
      id: 201,
      fromUserId: 11,
      fromName: me.name,
      fromPicture: null,
      toUserId: 26,
      toName: 'Sahan Silva',
      purpose: 'ROOMMATE',
      status: 'PENDING' as const,
      createdAt: '2026-11-26T12:00:00Z',
    },
  ]

  let friends = [
    { id: 30, name: 'Nimali Fernando', picture: null, role: 'STUDENT', status: 'ACTIVE' },
  ]

  let rooms: {
    roomId: number
    otherUserId: number
    otherName: string
    otherPicture: string | null
    lastMessage: string | null
    lastAt: string | null
  }[] = [
    {
      roomId: 501,
      otherUserId: 30,
      otherName: 'Nimali Fernando',
      otherPicture: null,
      lastMessage: 'See you at Reid Avenue',
      lastAt: '2026-11-27T09:30:00Z',
    },
  ]

  const messagesByRoom: Record<number, {
    id: number
    roomId: number
    senderUserId: number
    senderName: string
    type: string
    content?: string | null
    attachmentUrl?: string | null
    createdAt: string
  }[]> = {
    501: [
      { id: 1, roomId: 501, senderUserId: 30, senderName: 'Nimali Fernando', type: 'TEXT', content: 'Older message one', createdAt: '2026-11-27T08:00:00Z' },
      { id: 2, roomId: 501, senderUserId: 11, senderName: me.name, type: 'TEXT', content: 'See you at Reid Avenue', createdAt: '2026-11-27T09:30:00Z' },
    ],
  }

  let blocks = [
    { blockedUserId: 40, blockedName: 'Blocked Student', createdAt: '2026-11-25T10:00:00Z' },
  ]

  const reports: {
    id: number
    reporterUserId: number
    reporterEmail: string
    reportedUserId: number
    reportedEmail: string
    reason: string
    details: string | null
    status: string
    createdAt: string
    resolvedAt: string | null
    resolvedByUserId: number | null
  }[] = [
    {
      id: 701,
      reporterUserId: 30,
      reporterEmail: 'nimali@campus.invalid',
      reportedUserId: 41,
      reportedEmail: 'spammer@campus.invalid',
      reason: 'Unsolicited spam messages',
      details: 'Repeated commercial links sent after decline.',
      status: 'OPEN',
      createdAt: '2026-11-27T07:00:00Z',
      resolvedAt: null,
      resolvedByUserId: null,
    },
  ]

  const cases: {
    id: number
    reportedUserId: number
    reportedEmail: string
    reportedName: string
    userStatus: string
    caseStatus: string
    action: string | null
    resolutionNote: string | null
    createdAt: string
    resolvedAt: string | null
    resolvedBy: string | null
  }[] = [
    {
      id: 801,
      reportedUserId: 41,
      reportedEmail: 'spammer@campus.invalid',
      reportedName: 'Spam Account',
      userStatus: 'ACTIVE',
      caseStatus: 'OPEN',
      action: null,
      resolutionNote: null,
      createdAt: '2026-11-27T07:05:00Z',
      resolvedAt: null,
      resolvedBy: null,
    },
  ]

  const users = [
    { id: 11, name: me.name, email: me.email, role: me.role, status: 'ACTIVE', authProvider: 'LOCAL', createdAt: '2026-11-20T00:00:00Z', lastActiveAt: '2026-11-27T12:00:00Z' },
    { id: 41, name: 'Spam Account', email: 'spammer@campus.invalid', role: 'STUDENT', status: 'ACTIVE', authProvider: 'LOCAL', createdAt: '2026-11-22T00:00:00Z', lastActiveAt: '2026-11-27T06:00:00Z' },
  ]

  let wsConnections = 0
  let wsClosedCleanly = 0
  let activeWs: { send: (data: string | Buffer) => void; close: (opts?: { code?: number; reason?: string }) => void } | null = null
  const subscriptions = new Map<string, string>()
  const subscribedDestinations: string[] = []
  const unsubscribedIds: string[] = []
  const textWrites: number[] = []
  let nextTextId = 1000

  function broadcast(message: ChatMessageDto) {
    const destination = '/topic/rooms/' + message.roomId
    const roomSubscription = subscriptions.get(destination)
    if (roomSubscription) activeWs?.send(stompFrame('MESSAGE', {
      subscription: roomSubscription,
      destination,
      'message-id': 'm-' + message.id,
      'content-type': 'application/json',
    }, JSON.stringify(message)))
    const inbox = [...subscriptions].find(([topic]) => topic.startsWith('/topic/chat-inbox/'))
    if (inbox) activeWs?.send(stompFrame('MESSAGE', {
      subscription: inbox[1],
      destination: inbox[0],
      'message-id': 'inbox-' + message.id,
      'content-type': 'application/json',
    }, JSON.stringify({ event: 'INBOX_MESSAGE', roomId: message.roomId, messageId: message.id })))
  }

  await page.routeWebSocket(/\/ws\/websocket$/, (ws) => {
    wsConnections += 1
    activeWs = ws
    subscriptions.clear()
    if (opts.rejectNextWs) {
      ws.close({ code: 1008, reason: 'Policy Violation' })
      return
    }
    ws.onMessage((raw) => {
      const text = typeof raw === 'string' ? raw : raw.toString('utf8')
      if (text.startsWith('CONNECT') || text.startsWith('STOMP')) {
        void Promise.resolve(opts.holdConnected).then(() => {
          ws.send(stompFrame('CONNECTED', { version: '1.2', 'heart-beat': '0,0' }))
        })
      } else if (text.startsWith('SUBSCRIBE')) {
        const destMatch = /destination:([^\n]+)/.exec(text)
        const idMatch = /id:([^\n]+)/.exec(text)
        if (idMatch?.[1] && destMatch?.[1]) subscriptions.set(destMatch[1], idMatch[1])
        if (destMatch?.[1]) subscribedDestinations.push(destMatch[1])
        const receipt = /^receipt:([^\n]+)/m.exec(text)?.[1]
        if (receipt && receipt === idMatch?.[1] && (!opts.manualReceipts || receipt.startsWith('inbox-'))) {
          ws.send(stompFrame('RECEIPT', { 'receipt-id': receipt }))
        }
      } else if (text.startsWith('UNSUBSCRIBE')) {
        const id = /id:([^\n]+)/.exec(text)?.[1]
        if (id) {
          unsubscribedIds.push(id)
          for (const [destination, subscription] of subscriptions) {
            if (subscription === id) subscriptions.delete(destination)
          }
        }
      } else if (text.startsWith('DISCONNECT')) {
        wsClosedCleanly += 1
        ws.close()
      }
    })
  })

  await page.route('**/*', async (route) => {
    const req = route.request()
    const url = new URL(req.url())
    const p = url.pathname

    if (p === '/api/csrf') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ headerName: 'X-XSRF-TOKEN', token: 'tok' }) })
    }
    if (p === '/api/me') {
      if (!authed) {
        return route.fulfill({ status: 401, contentType: 'application/json', body: JSON.stringify({ message: 'Unauthorized' }) })
      }
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(me) })
    }
    if (p === '/logout' && req.method() === 'POST') {
      authed = false
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ ok: true }) })
    }
    if (p.startsWith('/api/') && !authed) {
      return route.fulfill({ status: 401, contentType: 'application/json', body: JSON.stringify({ message: 'Unauthorized' }) })
    }

    if (p === '/api/friends') return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(friends) })
    if (p === '/api/requests/incoming') return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(incoming) })
    if (p === '/api/requests/outgoing') return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(outgoing) })

    if (/^\/api\/requests\/\d+\/accept$/.test(p) && req.method() === 'POST') {
      const rid = Number(p.split('/')[3])
      const target = incoming.find((r) => r.id === rid)
      incoming = incoming.filter((r) => r.id !== rid)
      if (target) {
        friends = [...friends, { id: target.fromUserId, name: target.fromName, picture: null, role: 'STUDENT', status: 'ACTIVE' }]
        rooms = [...rooms, { roomId: 502, otherUserId: target.fromUserId, otherName: target.fromName, otherPicture: null, lastMessage: null, lastAt: null }]
        messagesByRoom[502] = []
      }
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ ...(target ?? {}), status: 'ACCEPTED' }) })
    }

    if (/^\/api\/requests\/\d+\/reject$/.test(p) && req.method() === 'POST') {
      const rid = Number(p.split('/')[3])
      const target = incoming.find((r) => r.id === rid)
      incoming = incoming.filter((r) => r.id !== rid)
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ ...(target ?? {}), status: 'REJECTED' }) })
    }

    if (/^\/api\/requests\/\d+$/.test(p) && req.method() === 'DELETE') {
      const rid = Number(p.split('/')[3])
      const target = outgoing.find((r) => r.id === rid)
      outgoing = outgoing.filter((r) => r.id !== rid)
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ ...(target ?? {}), status: 'CANCELLED' }) })
    }

    if (p === '/api/chat/rooms') return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(rooms) })

    if (/^\/api\/chat\/rooms\/\d+\/messages$/.test(p)) {
      if (req.method() === 'POST') {
        const roomId = Number(p.split('/')[4])
        textWrites.push(roomId)
        if (opts.loseTextConfirmation) return route.abort('failed')
        const body: { content: string } = req.postDataJSON()
        const created = {
          id: nextTextId++, roomId, senderUserId: me.userId, senderName: me.name, type: 'TEXT',
          content: body.content, attachmentUrl: null, createdAt: new Date().toISOString(),
        }
        messagesByRoom[roomId] = [...(messagesByRoom[roomId] ?? []), created]
        broadcast(created)
        await opts.holdTextConfirmation
        return route.fulfill({ status: 201, json: created })
      }
      if (opts.holdMessagesFetch) {
        await opts.holdMessagesFetch
      }
      const roomId = Number(p.split('/')[4])
      const allDesc = [...(messagesByRoom[roomId] ?? [])].reverse()
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify(mockMessagePage(url, allDesc)),
      })
    }

    if (/^\/api\/chat\/rooms\/\d+\/image$/.test(p) && req.method() === 'POST') {
      const roomId = Number(p.split('/')[4])
      const created = {
        id: 999,
        roomId,
        senderUserId: me.userId,
        senderName: me.name,
        type: 'IMAGE',
        content: null,
        attachmentUrl: `/uploads/chat/${roomId}/u11-999.png`,
        createdAt: new Date().toISOString(),
      }
      messagesByRoom[roomId] = [...(messagesByRoom[roomId] ?? []), created]
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(created) })
    }

    if (p.startsWith('/uploads/chat/')) {
      return route.fulfill({ status: 200, contentType: 'image/png', body: ONE_BY_ONE_PNG })
    }

    if (p === '/api/safety/blocks') return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(blocks) })
    if (/^\/api\/safety\/block\/\d+$/.test(p) && req.method() === 'POST') {
      const uid = Number(p.split('/')[4])
      const card = { blockedUserId: uid, blockedName: 'Nimali Fernando', createdAt: new Date().toISOString() }
      blocks = [card, ...blocks]
      rooms = rooms.filter((r) => r.otherUserId !== uid)
      friends = friends.filter((f) => f.id !== uid)
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(card) })
    }
    if (/^\/api\/safety\/block\/\d+$/.test(p) && req.method() === 'DELETE') {
      const uid = Number(p.split('/')[4])
      blocks = blocks.filter((b) => b.blockedUserId !== uid)
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ ok: true }) })
    }
    if (/^\/api\/safety\/report\/\d+$/.test(p) && req.method() === 'POST') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ ok: true, reportId: 88 }) })
    }

    if (p.startsWith('/api/profiles/')) {
      const uid = Number(p.split('/').pop())
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          userId: uid, name: 'Nimali Fernando', campus: 'University of Colombo', degree: 'CS',
          yearOfStudy: 2, gender: 'FEMALE', genderPreference: 'ANY', contactVisible: false,
        }),
      })
    }
    if (p.startsWith('/api/matches/explain/')) {
      return route.fulfill({ json: {
        userId: 30, matchPercent: 88, comparablePreferenceCount: 7, totalPreferenceCount: 7, whyMatched: [],
      } })
    }

    if (p.startsWith('/api/admin/')) {
      if (!approvedAdmin) {
        return route.fulfill({ status: 403, contentType: 'application/json', body: JSON.stringify({ message: 'Forbidden' }) })
      }
      if (p === '/api/admin/cases') {
        const st = url.searchParams.get('status') ?? 'OPEN'
        const filtered = cases.filter((c) => c.caseStatus === st)
        return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ items: filtered, page: 0, size: 15, totalItems: filtered.length, totalPages: 1 }) })
      }
      if (p === '/api/admin/reports') {
        const st = url.searchParams.get('status') ?? 'OPEN'
        const filtered = reports.filter((r) => r.status === st)
        return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ items: filtered, page: 0, size: 15, totalItems: filtered.length, totalPages: 1 }) })
      }
      if (/^\/api\/admin\/reports\/\d+\/resolve$/.test(p) && req.method() === 'POST') {
        const id = Number(p.split('/')[4])
        const body = req.postDataJSON() as { action: string; note?: string }
        const rep = reports.find((r) => r.id === id)
        if (rep) {
          rep.status = 'RESOLVED'
          rep.resolvedAt = new Date().toISOString()
          const c = cases.find((x) => x.reportedUserId === rep.reportedUserId)
          if (c) {
            c.caseStatus = 'RESOLVED'
            c.action = body.action
            c.resolutionNote = body.note ?? null
            if (body.action === 'TEMP_BLOCK') c.userStatus = 'TEMP_BLOCKED'
          }
          const u = users.find((x) => x.id === rep.reportedUserId)
          if (u && body.action === 'TEMP_BLOCK') u.status = 'TEMP_BLOCKED'
        }
        return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ ok: true }) })
      }
      if (p === '/api/admin/users') {
        const page = Number(url.searchParams.get('page') ?? 0)
        const size = Number(url.searchParams.get('size') ?? 20)
        return route.fulfill({ json: {
          items: users.slice(page * size, (page + 1) * size),
          page, size, totalItems: users.length, totalPages: Math.ceil(users.length / size),
        } })
      }
      if (/^\/api\/admin\/users\/\d+$/.test(p)) {
        const id = Number(p.split('/').pop())
        return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(users.find((u) => u.id === id) ?? users[0]) })
      }
      if (/^\/api\/admin\/users\/\d+\/status$/.test(p) && req.method() === 'PATCH') {
        const id = Number(p.split('/')[4])
        const body = req.postDataJSON() as { status: string }
        if (id === me.userId && body.status !== 'ACTIVE') {
          return route.fulfill({ status: 400, contentType: 'application/json', body: JSON.stringify({ message: 'Cannot restrict self' }) })
        }
        const u = users.find((x) => x.id === id)
        if (u) u.status = body.status
        return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ ok: true }) })
      }
      if (/^\/api\/admin\/users\/\d+\/role$/.test(p) && req.method() === 'PATCH') {
        const id = Number(p.split('/')[4])
        const body = req.postDataJSON() as { role: string }
        const u = users.find((x) => x.id === id)
        if (u) u.role = body.role
        return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ ok: true }) })
      }
    }

    return route.continue()
  })

  return {
    expireSession: () => { authed = false },
    closeActiveWs: () => { activeWs?.close({ code: 1008, reason: 'Session expired' }) },
    pushServerMessage: (roomId: number, content: string, id = 8888, senderUserId = 24,
      createdAt = new Date().toISOString()) => {
      const dto = {
        id,
        roomId,
        senderUserId,
        senderName: senderUserId === me.userId ? me.name : 'Achini Jayawardena',
        type: 'TEXT',
        content,
        attachmentUrl: null,
        createdAt,
      }
      broadcast(dto)
    },
    repeatMessage: (roomId: number, id: number) => {
      const saved = messagesByRoom[roomId]?.find(message => message.id === id)
      if (!saved) throw new Error('Expected a fixture message to rebroadcast')
      broadcast(saved)
    },
    isSubscribed: (roomId: number) => subscriptions.has('/topic/rooms/' + roomId),
    subscription: (roomId: number) => subscriptions.get('/topic/rooms/' + roomId),
    receipt: (id: string) => activeWs?.send(stompFrame('RECEIPT', { 'receipt-id': id })),
    getWsStats: () => ({ wsConnections, wsClosedCleanly,
      subscribedDestinations: subscribedDestinations.filter(topic => topic.startsWith('/topic/rooms/')),
      inboxSubscriptions: subscribedDestinations.filter(topic => topic.startsWith('/topic/chat-inbox/')),
      unsubscribedIds: unsubscribedIds.filter(id => id.startsWith('room-')),
    }),
    getTextWrites: () => [...textWrites],
  }
}

test('F09 friends list, request accept/reject/cancel, and chat shortcut without unfriend', async ({ page }) => {
  await setupFullMockStack(page)
  await page.goto('/welcome/requests')

  await expect(page.getByRole('heading', { name: 'Achini Jayawardena' })).toBeVisible()
  const social = page.getByRole('article').filter({ hasText: 'Dinithi Perera' })
  await expect(social.getByText('Friend request', { exact: true })).toBeVisible()
  await expect(social).toHaveAccessibleDescription(/Friend request.*Sent /)
  const historical = page.locator('article').filter({ hasText: 'Historical Sender' })
  await expect(historical.getByText('Older request', { exact: true })).toBeVisible()
  await expect(historical).toHaveAccessibleDescription(/Older request.*Sent /)
  await expect(historical.getByRole('button', { name: 'Accept' })).toHaveCount(0)
  await expect(historical.getByRole('button', { name: 'Decline' })).toBeVisible()
  await page.getByRole('button', { name: 'Accept' }).first().click()
  await expect(page.getByText('Accepted roommate request from Achini Jayawardena.')).toBeVisible()
  await expect(page.getByRole('link', { name: 'Message Achini Jayawardena' })).toHaveAttribute('href', '/welcome/messages/502')

  await social.getByRole('button', { name: 'Decline' }).click()
  await expect(page.getByText('Declined friend request from Dinithi Perera.')).toBeVisible()

  await page.getByRole('navigation', { name: 'Connections pages' }).getByRole('link', { name: 'Sent', exact: true }).click()
  await page.getByRole('button', { name: 'Cancel request' }).first().click()
  await expect(page.getByText('Cancelled your request to Sahan Silva.')).toBeVisible()

  await page.getByRole('navigation', { name: 'Connections pages' }).getByRole('link', { name: 'Friends', exact: true }).click()
  await expect(page).toHaveURL(/\/welcome\/friends$/)
  await expect(page.getByRole('heading', { name: 'Nimali Fernando' })).toBeVisible()
  await expect(page.getByRole('button', { name: /Unfriend/i })).toHaveCount(0)
})

test('F10 confirmed text with STOMP updates, private image sharing, mobile stack, and expired session stop', async ({ page }) => {
  const stack = await setupFullMockStack(page)
  await page.goto('/welcome/messages')
  await expect(page).toHaveURL(/\/welcome\/messages\/501$/)
  await expect(page.getByText('Live', { exact: true })).toBeVisible()
  await expect(page.getByText('Older message one')).toBeVisible()
  const thread = page.getByRole('region', { name: 'Message thread' })
  await expect(thread).toHaveCSS('background-color', 'rgba(0, 0, 0, 0)')
  await expect(thread).toHaveCSS('background-image', 'none')
  await expect(thread).toHaveCSS('backdrop-filter', 'blur(5px)')
  await expect(thread).toHaveCSS('filter', 'none')
  await expect(thread).toHaveCSS('opacity', '1')
  expect(await thread.evaluate(element => parseFloat(getComputedStyle(element).paddingBlockStart))).toBeGreaterThanOrEqual(12)

  // Send through the text API while the room receives live STOMP updates.
  await page.getByLabel('Message text').fill('Hello via STOMP')
  await page.getByRole('button', { name: 'Send', exact: true }).click()
  await expect(page.getByRole('log', { name: 'Chat messages' }).getByText('Hello via STOMP')).toBeVisible()
  expect(stack.getWsStats().subscribedDestinations).toEqual(['/topic/rooms/501'])

  // Upload private PNG image
  await page.locator('#chat-image-input').setInputFiles({
    name: 'room-photo.png',
    mimeType: 'image/png',
    buffer: ONE_BY_ONE_PNG,
  })
  await expect(page.getByAltText('Selected upload preview')).toBeVisible()
  await page.getByRole('button', { name: /^Send(?: image)?$/ }).click()
  await expect(page.getByAltText('Shared attachment from you')).toBeVisible()

  // Mobile conversation list -> thread -> back
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/welcome/messages')
  await expect(page.getByRole('heading', { name: 'Conversations (1)' })).toBeVisible()
  await page.getByRole('link', { name: /Nimali Fernando/ }).click()
  await expect(page).toHaveURL(/\/welcome\/messages\/501$/)
  await expect(page.getByRole('link', { name: 'Back to conversations' })).toBeVisible()
  await expect(thread).toHaveCSS('backdrop-filter', 'blur(5px)')
  await expect(thread).toHaveCSS('padding', '8px')
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(390)

  // Logout cleanly closes STOMP connection without reconnect storm
  await page.setViewportSize({ width: 1280, height: 800 })
  await page.getByRole('button', { name: 'Account menu' }).click()
  await page.getByRole('button', { name: 'Sign out', exact: true }).click()
  await expect(page).toHaveURL(/\/welcome\/signin$/)
  expect(stack.getWsStats().wsClosedCleanly).toBeGreaterThanOrEqual(1)
})

test('F11 safety block/unblock/report workflows and admin moderation vs student 403 gate', async ({ page }) => {
  // Student cannot access /admin
  await setupFullMockStack(page, { approvedAdmin: false })
  await page.goto('/welcome/admin')
  await expect(page.getByRole('heading', { name: 'Administrator access required' })).toBeVisible()

  // Student blocks & reports from profile, then unblocks on /safety
  await page.goto('/welcome/people/30')
  await page.getByRole('button', { name: 'Report', exact: true }).click()
  await page.getByLabel('Reason').fill('Misleading listing')
  await page.getByRole('button', { name: 'Submit report' }).click()
  await expect(page.getByText(/Report submitted for Nimali Fernando/)).toBeVisible()

  await page.getByRole('button', { name: 'Block', exact: true }).click()
  await page.getByRole('button', { name: 'Confirm block' }).click()
  await expect(page.getByRole('heading', { name: 'Student blocked' })).toBeVisible()
  await expect(page.getByText('Nimali Fernando', { exact: true })).toHaveCount(0)

  await page.goto('/welcome/safety')
  await expect(page.getByRole('heading', { name: 'Nimali Fernando' })).toBeVisible()
  await page.getByRole('button', { name: 'Unblock Nimali Fernando', exact: true }).click()
  await expect(page.getByText(/Unblocked Nimali Fernando/)).toBeVisible()

  // Approved admin manages cases, resolves reports, and changes user status
  await setupFullMockStack(page, { approvedAdmin: true })
  await page.goto('/welcome/admin')
  await expect(page.getByText('Spam Account')).toBeVisible()

  await page.getByRole('navigation', { name: 'Workspace sections' }).getByRole('button', { name: /Reports/ }).click()
  await page.getByRole('button', { name: 'Resolve', exact: true }).click()
  await page.getByLabel('Moderation action').selectOption('TEMP_BLOCK')
  await page.getByLabel('Resolution note (optional)').fill('Verified repeated unsolicited links')
  await page.getByRole('button', { name: 'Confirm resolution' }).click()
  await expect(page.getByText(/Report #701 resolved \(TEMP_BLOCK\)/)).toBeVisible()

  await page.getByRole('navigation', { name: 'Workspace sections' }).getByRole('button', { name: 'Users', exact: true }).click()
  await expect(page.getByLabel('Status for admin@campus.invalid')).toBeDisabled()
  await page.getByLabel('Status for spammer@campus.invalid').selectOption('ACTIVE')
  await expect(page.getByText('Updated spammer@campus.invalid status to ACTIVE.')).toBeVisible()
})

test('Administrative user pagination resets to the first page when filters change', async ({ page }) => {
  await setupFullMockStack(page, { approvedAdmin: true })
  const seen: Array<{ page: string | null; status: string | null }> = []
  await page.route('**/api/admin/users?*', route => {
    const params = new URL(route.request().url()).searchParams
    seen.push({ page: params.get('page'), status: params.get('status') })
    const current = Number(params.get('page'))
    const tombstones = Array.from({ length: 20 }, (_, id) => ({
      id: id + 50, name: 'Closed account', email: null, role: 'STUDENT', status: 'DELETED',
      authProvider: null, meetsAdminMembershipRequirements: false,
    }))
    const banned = {
      id: 80, name: 'Restricted account', email: 'restricted@example.invalid', role: 'STUDENT', status: 'BANNED',
      authProvider: 'LOCAL', meetsAdminMembershipRequirements: false,
    }
    const accounts = params.has('status') ? [banned] : [...tombstones, banned]
    return route.fulfill({ json: {
      items: accounts.slice(current * 20, (current + 1) * 20), page: current, size: 20,
      totalItems: accounts.length, totalPages: Math.ceil(accounts.length / 20),
    } })
  })
  await page.goto('/welcome/admin?tab=users')
  await expect(page.getByRole('heading', { name: 'No visible accounts on this page' })).toBeVisible()
  await expect(page.getByText('Page 1', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: 'Next' }).click()
  await expect(page.getByText('Page 2', { exact: true })).toBeVisible()
  await expect(page.getByText('Restricted account', { exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Next' })).toBeDisabled()
  await page.getByLabel('Filter by status').selectOption('BANNED')
  await expect(page.getByText('Restricted account', { exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Next' })).toHaveCount(0)
  expect(seen).toEqual([
    { page: '0', status: null },
    { page: '1', status: null },
    { page: '0', status: 'BANNED' },
  ])
})

test('Administrative directory refreshes filtered pagination after status and role changes', async ({ page }) => {
  await setupFullMockStack(page, { approvedAdmin: true, mainAdmin: true })
  const directory = Array.from({ length: 21 }, (_, i) => ({
    id: 100 + i, name: `Fixture account ${i + 1}`, email: `fixture${i + 1}@example.invalid`,
    role: 'STUDENT', status: 'ACTIVE', authProvider: 'LOCAL', eligibleForAdminAccess: false,
    meetsAdminMembershipRequirements: true,
  }))
  const requests: Array<[string, string, number, number]> = []
  await page.route('**/api/admin/users?*', route => {
    const params = new URL(route.request().url()).searchParams
    const status = params.get('status') ?? ''
    const role = params.get('role') ?? ''
    const index = Number(params.get('page'))
    const entries = directory.filter(account => (!status || account.status === status) && (!role || account.role === role))
    requests.push([status, role, index, entries.length])
    return route.fulfill({ json: {
      items: entries.slice(index * 20, (index + 1) * 20), page: index, size: 20,
      totalItems: entries.length, totalPages: Math.ceil(entries.length / 20),
    } })
  })
  await page.route('**/api/admin/users/120/*', route => {
    const last = directory[20]
    if (!last) throw new Error('Missing final-page fixture account')
    const body = route.request().postDataJSON()
    if (new URL(route.request().url()).pathname.endsWith('/status')) last.status = body.status
    else last.role = body.role
    return route.fulfill({ json: {
      ok: true, eligibleForAdminAccess: false, meetsAdminMembershipRequirements: last.status === 'ACTIVE',
    } })
  })

  await page.goto('/welcome/admin?tab=users')
  await page.getByLabel('Filter by status').selectOption('ACTIVE')
  await expect(page.getByText('Page 1 (21 total)')).toBeVisible()
  await page.getByRole('button', { name: 'Next' }).click()
  await expect(page.getByText('Page 2 (21 total)')).toBeVisible()
  await page.getByLabel('Status for fixture21@example.invalid').selectOption('BANNED')
  await expect(page.getByText('Fixture account 1', { exact: true })).toBeVisible()
  await expect(page.getByText('Fixture account 21', { exact: true })).toHaveCount(0)
  expect(requests.slice(-2)).toEqual([['ACTIVE', '', 1, 20], ['ACTIVE', '', 0, 20]])
  await expect(page.getByRole('button', { name: 'Next' })).toHaveCount(0)

  await page.getByLabel('Filter by status').selectOption('BANNED')
  await page.getByLabel('Filter by role').selectOption('STUDENT')
  await expect(page.getByText('Fixture account 21', { exact: true })).toBeVisible()
  await page.getByLabel('Status for fixture21@example.invalid').selectOption('ACTIVE')
  await expect(page.getByRole('heading', { name: 'No matching accounts' })).toBeVisible()
  await page.getByLabel('Filter by status').selectOption('ACTIVE')
  await page.getByRole('button', { name: 'Next' }).click()
  await page.getByLabel('Role for fixture21@example.invalid').selectOption('ADMIN')
  await expect(page.getByText('Fixture account 1', { exact: true })).toBeVisible()
  await expect(page.getByText('Fixture account 21', { exact: true })).toHaveCount(0)
  expect(requests.at(-1)).toEqual(['ACTIVE', 'STUDENT', 0, 20])
})

test('Administrative mutation refresh uses the latest filters and offers retry on failure', async ({ page }) => {
  await setupFullMockStack(page, { approvedAdmin: true, mainAdmin: true })
  const began = deferred<void>()
  const finish = deferred<void>()
  let committed = false
  let failRefresh = true
  let bannedReads = 0
  const target = { id: 120, name: 'Original filter account', email: 'original@example.invalid',
    role: 'STUDENT', status: 'ACTIVE', authProvider: 'LOCAL', eligibleForAdminAccess: false,
    meetsAdminMembershipRequirements: true }
  const other = { ...target, id: 121, name: 'Current filter account', email: 'current@example.invalid', status: 'BANNED' }
  await page.route('**/api/admin/users?*', route => {
    const status = new URL(route.request().url()).searchParams.get('status')
    if (status === 'BANNED') {
      bannedReads++
      if (committed && failRefresh) {
        failRefresh = false
        return route.fulfill({ status: 503, json: { message: 'Directory temporarily unavailable' } })
      }
    }
    const items = status === 'BANNED' ? [other] : [target]
    return route.fulfill({ json: { items, page: 0, size: 20, totalItems: 1, totalPages: 1 } })
  })
  await page.route('**/api/admin/users/120/role', async route => {
    began.resolve()
    await finish.promise
    committed = true
    await route.fulfill({ json: { ok: true, eligibleForAdminAccess: false, meetsAdminMembershipRequirements: true } })
  })

  await page.goto('/welcome/admin?tab=users')
  await page.getByLabel('Role for original@example.invalid').selectOption('ADMIN')
  await began.promise
  await page.getByLabel('Filter by status').selectOption('BANNED')
  await expect(page.getByText(other.name, { exact: true })).toBeVisible()
  finish.resolve()
  await expect(page.getByRole('alert')).toContainText('Directory temporarily unavailable')
  await expect(page.getByText(target.name, { exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: 'Retry', exact: true }).click()
  await expect(page.getByText(other.name, { exact: true })).toBeVisible()
  await expect(page.getByLabel('Filter by status')).toHaveValue('BANNED')
  expect(bannedReads).toBe(3)
})

for (const mainAdmin of [false, true]) {
  test(`Only MAIN_ADMIN can change membership in the staff directory (mainAdmin=${mainAdmin})`, async ({ page }) => {
    await setupFullMockStack(page, { approvedAdmin: true, mainAdmin })
    await page.route('**/api/admin/users?*', route => route.fulfill({ json: {
      items: [
        { id: 5, name: 'Project owner', email: 'owner@example.invalid', role: 'MAIN_ADMIN', status: 'ACTIVE', authProvider: 'LOCAL', meetsAdminMembershipRequirements: true },
        { id: 41, name: 'Moderator', email: 'staff@example.invalid', role: 'ADMIN', status: 'ACTIVE', authProvider: 'LOCAL', meetsAdminMembershipRequirements: true },
        { id: 42, name: 'Student', email: 'student@example.invalid', role: 'STUDENT', status: 'ACTIVE', authProvider: 'LOCAL', meetsAdminMembershipRequirements: true },
      ], page: 0, size: 20, totalItems: 3, totalPages: 1,
    } }))
    await page.goto('/welcome/admin?tab=users')
    await expect(page.getByRole('row', { name: /Project owner/ })).toContainText('MAIN_ADMIN')
    await expect(page.getByLabel('Role for owner@example.invalid')).toHaveCount(0)
    await expect(page.getByLabel('Status for owner@example.invalid')).toBeDisabled()
    if (mainAdmin) {
      await expect(page.getByLabel('Role for staff@example.invalid')).toBeEnabled()
      await expect(page.getByLabel('Role for student@example.invalid')).toBeEnabled()
    } else {
      await expect(page.getByLabel('Role for staff@example.invalid')).toHaveCount(0)
      await expect(page.getByLabel('Role for student@example.invalid')).toHaveCount(0)
      await expect(page.getByLabel('Status for staff@example.invalid')).toBeDisabled()
      await expect(page.getByLabel('Status for student@example.invalid')).toBeEnabled()
    }
  })
}

test('User directory hides tombstones by default and disables Google administrator grants', async ({ page }) => {
  await setupFullMockStack(page, { approvedAdmin: true, mainAdmin: true })
  const tombstone = {
    id: 6, name: 'Deleted account', email: null, role: 'STUDENT', status: 'DELETED',
    authProvider: null, meetsAdminMembershipRequirements: false,
  }
  const google = {
    id: 9, name: 'Google student', email: 'google@example.invalid', role: 'STUDENT',
    status: 'ACTIVE', authProvider: 'GOOGLE', meetsAdminMembershipRequirements: false,
  }
  await page.route('**/api/admin/users?*', route => {
    const status = new URL(route.request().url()).searchParams.get('status')
    const items = [tombstone, google].filter(account => !status || account.status === status)
    return route.fulfill({ json: { items, page: 0, size: 20, totalItems: items.length, totalPages: 1 } })
  })
  await page.route('**/api/admin/users/6', route => route.fulfill({ json: tombstone }))

  await page.goto('/welcome/admin?tab=users')
  const deleted = page.getByRole('row', { name: /Deleted account/ })
  const googleRow = page.getByRole('row', { name: /Google student/ })
  await expect(googleRow.getByLabel('Role for google@example.invalid')).toBeDisabled()
  await expect(googleRow.getByLabel('Role for google@example.invalid')).toHaveAccessibleDescription('Admin access requires a verified LOCAL account.')
  await expect(googleRow.getByLabel('Status for google@example.invalid')).toBeEnabled()
  await expect(deleted).toHaveCount(0)

  await page.getByLabel('Filter by status').selectOption('DELETED')
  await expect(googleRow).toHaveCount(0)
  await expect(deleted.getByText('Deleted', { exact: true })).toBeVisible()
  await expect(deleted.getByRole('combobox')).toHaveCount(0)
  await deleted.getByRole('button', { name: 'Details' }).click()
  const details = page.getByRole('dialog')
  await expect(details.getByText(/Status: Deleted/)).toBeVisible()
  await expect(details.getByRole('button', { name: 'Restore ACTIVE' })).toHaveCount(0)
  await expect(details.getByRole('button', { name: 'Temp block' })).toHaveCount(0)
})

test('User update success dismisses after ten seconds and a replacement resets the timer', async ({ page }) => {
  await setupFullMockStack(page, { approvedAdmin: true, mainAdmin: true })
  await page.clock.install()
  const account = { id: 42, name: 'Student', email: 'student@example.invalid', role: 'STUDENT', status: 'ACTIVE',
    authProvider: 'LOCAL', meetsAdminMembershipRequirements: true }
  await page.route('**/api/admin/users?*', route => route.fulfill({ json: {
    items: [account], page: 0, size: 20, totalItems: 1, totalPages: 1,
  } }))
  await page.route('**/api/admin/users/42/role', route => {
    account.role = route.request().postDataJSON().role
    return route.fulfill({ json: { ok: true, meetsAdminMembershipRequirements: true } })
  })
  await page.route('**/api/admin/users/42/status', route => {
    const status = route.request().postDataJSON().status
    if (status === 'ACTIVE') return route.fulfill({ status: 409, json: { code: 'ACCOUNT_DELETED' } })
    account.status = status
    account.meetsAdminMembershipRequirements = false
    return route.fulfill({ json: { ok: true, meetsAdminMembershipRequirements: false } })
  })

  await page.goto('/welcome/admin?tab=users')
  await page.getByLabel('Role for student@example.invalid').selectOption('ADMIN')
  const roleSuccess = page.getByRole('status').filter({ hasText: 'Updated student@example.invalid role to ADMIN.' })
  await expect(roleSuccess).toBeVisible()
  await page.clock.runFor(6_000)
  await expect(roleSuccess).toBeVisible()

  await page.getByLabel('Status for student@example.invalid').selectOption('BANNED')
  const statusSuccess = page.getByRole('status').filter({ hasText: 'Updated student@example.invalid status to BANNED.' })
  await expect(statusSuccess).toBeVisible()
  await expect(roleSuccess).toHaveCount(0)
  await page.clock.runFor(4_500)
  await expect(statusSuccess).toBeVisible()
  await page.clock.runFor(6_000)
  await expect(statusSuccess).toHaveCount(0)

  await page.getByLabel('Status for student@example.invalid').selectOption('ACTIVE')
  const error = page.getByRole('alert').filter({ hasText: 'This account has been deleted.' })
  await expect(error).toBeVisible()
  await page.clock.runFor(10_500)
  await expect(error).toBeVisible()
})

test('User role errors explain step-up and render only known conflict messages without retry', async ({ page }) => {
  await setupFullMockStack(page, { approvedAdmin: true, mainAdmin: true, staffMfa: true })
  const target = { id: 42, name: 'Student', email: 'student@example.invalid', role: 'STUDENT',
    status: 'ACTIVE', authProvider: 'LOCAL', meetsAdminMembershipRequirements: true }
  await page.route('**/api/admin/users?*', route => route.fulfill({ json: {
    items: [target], page: 0, size: 20, totalItems: 1, totalPages: 1,
  } }))
  await page.route('**/api/auth/staff', route => route.fulfill({ json: {
    configured: true, available: true, active: true, fresh: false, keys: [],
  } }))
  const responses = [
    { status: 428, code: undefined },
    { status: 409, code: 'ADMIN_MEMBERSHIP_INELIGIBLE' },
    { status: 409, code: 'ACCOUNT_DELETED' },
  ]
  let submissions = 0
  await page.route('**/api/admin/users/42/role', route => {
    const response = responses[submissions++]
    if (!response) throw new Error('Unexpected automatic retry')
    return route.fulfill({ status: response.status, json: { code: response.code, message: 'Internal diagnostic' } })
  })

  await page.goto('/welcome/admin?tab=users')
  const role = page.getByLabel('Role for student@example.invalid')
  await role.selectOption('ADMIN')
  await expect(page).toHaveURL(/\/welcome\/staff-security$/)
  await expect(page.getByRole('alert')).toContainText('Sensitive-action verification is required.')
  expect(submissions).toBe(1)

  await page.goto('/welcome/admin?tab=users')
  await role.selectOption('ADMIN')
  await expect(page.getByRole('alert')).toContainText('Administrator membership requires an active, verified LOCAL account.')
  await role.selectOption('ADMIN')
  await expect(page.getByRole('alert')).toContainText('This account has been deleted.')
  await expect(page.getByText('Internal diagnostic')).toHaveCount(0)
  expect(submissions).toBe(3)
})

test('Command Nexus uses one route-backed section navigation on desktop and mobile', async ({ page }) => {
  await setupFullMockStack(page, { approvedAdmin: true })
  await page.goto('/welcome/admin?tab=reports')
  const rail = page.getByRole('navigation', { name: 'Workspace sections' })
  const reports = rail.getByRole('button', { name: /Reports/ })
  await expect(reports).toHaveAttribute('aria-current', 'page')
  await expect(page.getByRole('tablist')).toHaveCount(0)
  const users = rail.getByRole('button', { name: 'Users', exact: true })
  await users.focus()
  await users.press('Enter')
  await expect(page).toHaveURL(/tab=users/)
  await page.goBack()
  await expect(reports).toHaveAttribute('aria-current', 'page')
  await expect(page.getByRole('table')).toHaveCount(1)
  await page.setViewportSize({ width: 390, height: 844 })
  await expect(rail).toBeVisible()
  const region = page.getByRole('region', { name: 'Reports table' })
  await region.focus()
  await expect(region).toBeFocused()
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(390)
})

test('Command Nexus desktop scroll keeps headings, filters and pagination visible', async ({ page }) => {
  await setupFullMockStack(page, { approvedAdmin: true })
  await page.setViewportSize({ width: 1366, height: 768 })
  await page.route('**/api/admin/reports?*', route => route.fulfill({
    json: { page: 0, size: 15, totalItems: 27, totalPages: 2,
      items: Array.from({ length: 15 }, (_, index) => ({
        id: index + 1, status: 'OPEN', reportedUserId: 15, reporterUserId: 14,
        reportedEmail: 'long-administration-test-account@example.invalid',
        reporterEmail: 'reporter@example.invalid', reason: 'Synthetic evidence',
        details: 'Long reported details remain visible in the independently scrollable table.',
        createdAt: '2026-12-07T00:00:00Z',
      })) },
  }))
  await page.goto('/welcome/admin?tab=reports')
  const region = page.getByRole('region', { name: 'Reports table' })
  const before = await page.getByRole('columnheader', { name: 'ID', exact: true }).boundingBox()
  await region.focus()
  await region.press('PageDown')
  await expect.poll(() => region.evaluate(el => el.scrollTop)).toBeGreaterThan(0)
  const after = await page.getByRole('columnheader', { name: 'ID', exact: true }).boundingBox()
  expect(after?.y).toBeCloseTo(before?.y ?? -1, 0)
  await expect(page.getByRole('button', { name: 'Filter', exact: true })).toBeInViewport()
  await expect(page.getByRole('button', { name: 'Next', exact: true })).toBeInViewport()
  expect(await page.evaluate(() => window.scrollY)).toBe(0)
})

test('Command Nexus retries failed reads and removes records when server access is denied', async ({ page }) => {
  await setupFullMockStack(page, { approvedAdmin: true })
  await page.route('**/api/admin/reports?*', route => route.fulfill({
    status: 503, json: { message: 'Reports are temporarily unavailable.' },
  }), { times: 1 })
  await page.goto('/welcome/admin?tab=reports')
  await expect(page.getByRole('alert')).toContainText('Reports are temporarily unavailable.')
  await page.getByRole('button', { name: 'Retry', exact: true }).click()
  await expect(page.getByRole('table')).toBeVisible()
  await page.route('**/api/admin/users?*', route => route.fulfill({
    status: 403, json: { message: 'Forbidden' },
  }), { times: 1 })
  await page.getByRole('navigation', { name: 'Workspace sections' }).getByRole('button', { name: 'Users', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Administrator access required' })).toBeVisible()
  await expect(page.getByRole('table')).toHaveCount(0)
})

test('Guardian Deck distinguishes loading, failed fetch and a confirmed empty list', async ({ page }) => {
  await setupFullMockStack(page)
  const initial = deferred<void>()
  await page.route('**/api/safety/blocks', async (route) => {
    await initial.promise
    await route.fulfill({ status: 503, json: { message: 'Blocked accounts could not be loaded.' } })
  }, { times: 1 })
  await page.goto('/welcome/safety')
  await expect(page.getByText('Loading blocked accounts…')).toBeVisible()
  await expect(page.getByText('0 blocked', { exact: true })).toHaveCount(0)
  initial.resolve()
  await expect(page.getByRole('alert')).toContainText('Blocked accounts could not be loaded.')
  await expect(page.getByRole('heading', { name: 'No blocked accounts' })).toHaveCount(0)

  await page.route('**/api/safety/blocks', route => route.fulfill({ json: [] }))
  await page.getByRole('button', { name: 'Retry', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'No blocked accounts' })).toBeVisible()
  await expect(page.getByRole('status').filter({ hasText: '0 blocked' })).toBeVisible()
  await page.getByRole('link', { name: 'Back to Discovery' }).click()
  await expect(page).toHaveURL(/\/welcome\/discover$/)
})

test('Guardian Deck keeps unblock errors visible and ignores stale refresh results', async ({ page }) => {
  await setupFullMockStack(page)
  const cards = [
    { blockedUserId: 40, blockedName: 'Blocked Student', createdAt: '2026-11-25T10:00:00Z' },
    { blockedUserId: 41, blockedName: 'Second Student', createdAt: '2026-11-24T10:00:00Z' },
  ]
  const refreshStarted = deferred<void>()
  const refresh = deferred<void>()
  const fail = deferred<void>()
  let gets = 0
  await page.route('**/api/safety/blocks', async (route) => {
    if (gets++ > 0) {
      refreshStarted.resolve()
      await refresh.promise
    }
    await route.fulfill({ json: cards })
  })
  await page.route('**/api/safety/block/40', async (route) => {
    await fail.promise
    await route.fulfill({ status: 503, json: { message: 'This account could not be unblocked.' } })
  })
  await page.route('**/api/safety/block/41', route => route.fulfill({ json: { ok: true } }))

  await page.goto('/welcome/safety')
  await expect(page.getByText('2 blocked', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: 'Unblock Blocked Student', exact: true }).click()
  await expect(page.getByRole('button', { name: 'Unblocking Blocked Student' })).toBeDisabled()
  fail.resolve()
  await refreshStarted.promise
  await expect(page.getByRole('alert')).toContainText('This account could not be unblocked.')
  await page.getByRole('button', { name: 'Unblock Second Student', exact: true }).click()
  await expect(page.getByText('1 blocked', { exact: true })).toBeVisible()
  refresh.resolve()
  await expect(page.getByRole('button', { name: 'Unblock Blocked Student', exact: true })).toBeEnabled()
  await expect(page.getByRole('heading', { name: 'Second Student' })).toHaveCount(0)
})

test('Guardian Deck gives keyboard access to privacy guidance and every row on mobile', async ({ page }) => {
  await setupFullMockStack(page)
  await page.setViewportSize({ width: 390, height: 844 })
  await page.route('**/api/safety/blocks', route => route.fulfill({
    json: Array.from({ length: 12 }, (_, index) => ({
      blockedUserId: 50 + index,
      blockedName: index === 11 ? 'LongUnbrokenSyntheticStudentNameForWrapping' : `Blocked Student ${index + 1}`,
      createdAt: '2026-11-25T10:00:00Z',
    })),
  }))
  await page.goto('/welcome/safety')
  await expect(page.getByText('12 blocked')).toBeVisible()
  const lastAction = page.getByRole('button', { name: 'Unblock LongUnbrokenSyntheticStudentNameForWrapping' })
  await lastAction.focus()
  await expect(lastAction).toBeFocused()
  await expect(lastAction).toHaveCSS('outline-width', '2px')
  const disclosure = page.getByText('Contact information and consent', { exact: true })
  await disclosure.focus()
  await disclosure.press('Enter')
  await expect(page.getByText(/Your sign-in email is never a peer contact field/)).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(390)
  for (const mode of ['light', 'dark']) {
    if (await page.locator('html').getAttribute('data-theme') !== mode) {
      await page.getByRole('button', { name: `Switch to ${mode} theme` }).click()
    }
    const axe = await new AxeBuilder({ page }).include('.guardian')
      .withTags(['wcag2a', 'wcag2aa', 'wcag21aa', 'wcag22aa']).analyze()
    expect(axe.violations, mode).toEqual([])
  }
})

for (const mode of ['light', 'dark'] as const) {
  test(`F09-F12 accessibility and 1366x600 chat reachability in ${mode} mode`, async ({ page }) => {
    await setupFullMockStack(page, { approvedAdmin: true })
    await page.addInitScript(value => localStorage.setItem('unimatelk-theme', value), mode)
    await page.emulateMedia({ colorScheme: mode, reducedMotion: 'reduce' })
    await page.setViewportSize({ width: 1366, height: 600 })

    for (const route of ['/welcome/friends', '/welcome/requests', '/welcome/messages/501', '/welcome/safety', '/welcome/admin']) {
      await page.goto(route)
      await expect(page.getByRole('heading', { level: 1 })).toBeVisible()
      const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)
      expect(overflow).toBe(0)
      const axe = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21aa', 'wcag22aa']).analyze()
      expect(axe.violations, `Axe violations on ${route} (${mode})`).toEqual([])
    }
    await page.goto('/welcome/messages/501')
    await expect(page.getByLabel('Message text')).toBeInViewport()
  })
}

test('F10 handles 401 session expiry on STOMP interruption without infinite reconnects', async ({ page }) => {
  const stack = await setupFullMockStack(page)
  await page.addInitScript(() => {
    const writes: string[] = []
    Object.assign(window, { sessionRoutes: writes })
    const original = history.replaceState.bind(history)
    history.replaceState = (...args) => {
      original(...args)
      if (location.pathname === '/welcome/signin') writes.push(location.pathname)
    }
  })
  await page.goto('/welcome/messages/501')
  await expect(page.getByText('Live', { exact: true })).toBeVisible()
  const connectionsBefore = stack.getWsStats().wsConnections
  stack.expireSession()
  stack.closeActiveWs()
  await expect(page.getByText(/Your session expired/i)).toBeVisible({ timeout: 5000 })
  await expect(page).toHaveURL(/\/welcome\/signin\?next=%2Fmessages%2F501$/)
  await expect(page.getByRole('log', { name: 'Chat messages' })).toHaveCount(0)
  await page.waitForTimeout(300)
  expect(stack.getWsStats().wsConnections).toBe(connectionsBefore)
  expect(await page.evaluate(() => Reflect.get(window, 'sessionRoutes'))).toEqual(['/welcome/signin'])
})

const MOBILE_THREAD_VIEWPORTS = [
  [320, 568],
  [375, 667],
  [390, 844],
  [393, 852],
  [667, 375],
  [768, 1024],
] as const

for (const [width, height] of MOBILE_THREAD_VIEWPORTS) {
  test(`F12-FU01 mobile conversation thread keeps full composer reachable at ${width} × ${height}`, async ({ page }) => {
    await setupFullMockStack(page)
    await page.setViewportSize({ width, height })
    await page.goto('/welcome/messages/501')

    await expect(page.getByRole('link', { name: 'Back to conversations' })).toBeVisible()
    await expect(page.getByText('Live', { exact: true })).toBeVisible()
    await expect(page.getByRole('log', { name: 'Chat messages' }).getByText('Older message one')).toBeVisible()

    const composer = page.locator('.chat-composer')
    await expect(composer).toBeVisible()
    await expect(page.getByLabel('Message text')).toBeVisible()
    await expect(page.getByRole('button', { name: 'Send', exact: true })).toBeVisible()

    const dock = page.getByRole('navigation', { name: 'Application navigation' })
    await expect(dock.getByRole('link', { name: 'Messages' })).toHaveAttribute('aria-current', 'page')
    const box = await composer.boundingBox()
    const dockBox = await dock.boundingBox()
    expect(box).not.toBeNull()
    expect(dockBox).not.toBeNull()
    expect((box?.y ?? 0) + (box?.height ?? 0)).toBeLessThanOrEqual(dockBox?.y ?? 0)

    const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)
    expect(overflow).toBe(0)

    await page.getByRole('link', { name: 'Back to conversations' }).click()
    await expect(page).toHaveURL(/\/welcome\/messages$/)
    await expect(page.getByRole('heading', { name: 'Conversations (1)' })).toBeVisible()
  })
}

test('F01 retry restores live delivery after a subscribed history read fails', async ({ page }) => {
  const stack = await setupFullMockStack(page)
  const failure = deferred<void>()
  await page.route('**/api/chat/rooms/501/messages?*', async route => {
    await failure.promise
    await route.fulfill({ status: 503, json: {} })
  }, { times: 1 })
  try {
    await page.goto('/welcome/messages/501')
    await expect.poll(() => stack.isSubscribed(501)).toBe(true)
    failure.resolve()
    const retry = page.getByRole('button', { name: 'Retry history' })
    await expect(retry).toBeVisible()
    await expect.poll(() => stack.isSubscribed(501)).toBe(false)
    await retry.click()
    const log = page.getByRole('log')
    await expect(log.getByText('Older message one')).toBeVisible()
    await expect.poll(() => stack.isSubscribed(501)).toBe(true)
    stack.pushServerMessage(501, 'Live after retry', 101, 30)
    await expect(log.getByText('Live after retry')).toBeVisible()
    expect(stack.getWsStats().wsConnections).toBe(1)
  } finally {
    failure.resolve()
  }
})

for (const failCatchUp of [false, true]) {
  test(`F01 delayed room list reconciles missed messages ${failCatchUp ? 'after a failed catch-up' : 'with concurrent delivery'}`, async ({ page }) => {
    const stack = await setupFullMockStack(page)
    const list = deferred<void>()
    const catchUp = deferred<void>()
    const createdAt = '2026-12-12T09:00:00Z'
    const peer = { roomId: 501, senderUserId: 30, senderName: 'Nimali Fernando', type: 'TEXT', createdAt }
    const items = [{ ...peer, id: 1, content: 'First' }]
    let reads = 0
    await page.route('**/api/chat/rooms', async route => {
      await list.promise
      await route.fallback()
    })
    await page.route('**/api/chat/rooms/501/messages?*', async route => {
      if (++reads === 2) {
        await catchUp.promise
        if (failCatchUp) return route.fulfill({ status: 503, json: {} })
      }
      await route.fulfill({ json: mockMessagePage(new URL(route.request().url()), [...items].reverse()) })
    })
    try {
      const initial = page.waitForResponse('**/api/chat/rooms/501/messages?*')
      await page.goto('/welcome/messages/501')
      await (await initial).finished()
      expect(stack.isSubscribed(501)).toBe(false)
      items.push({ ...peer, id: 2, content: 'Before subscription' })
      list.resolve()
      await expect.poll(() => stack.isSubscribed(501)).toBe(true)
      await expect.poll(() => reads).toBe(2)
      stack.pushServerMessage(501, 'Live only', 4, 30, createdAt)
      items.push({ ...peer, id: 3, content: 'Concurrent' })
      stack.pushServerMessage(501, 'Concurrent', 3, 30, createdAt)
      stack.pushServerMessage(501, 'Concurrent', 3, 30, createdAt)
      const log = page.getByRole('log')
      await expect(log.getByText('Concurrent')).toBeVisible()
      catchUp.resolve()
      if (failCatchUp) {
        const retry = page.getByRole('button', { name: 'Retry history' })
        await expect(retry).toBeVisible()
        await expect(page.getByLabel('Message text')).toBeDisabled()
        await retry.click()
      }
      await expect(log.locator('.chat-bubble-text')).toHaveText(['First', 'Before subscription', 'Concurrent', 'Live only'])
      expect(stack.getWsStats().wsConnections).toBe(1)
    } finally {
      list.resolve()
      catchUp.resolve()
    }
  })
}

test('F01 only the current room receipt starts recovery once per connection', async ({ page }) => {
  const stack = await setupFullMockStack(page, { manualReceipts: true })
  const live = page.getByText('Live', { exact: true })
  let reads = 0
  await page.route('**/api/chat/rooms/501/messages?*', route => {
    reads++
    return route.fallback()
  })
  await page.goto('/welcome/messages/501')
  await expect(page.getByText('Older message one')).toBeVisible()
  await expect.poll(() => stack.isSubscribed(501)).toBe(true)
  const first = stack.subscription(501)!
  stack.receipt('room-502-1')
  stack.pushServerMessage(501, 'Before registration', 20)
  await expect(page.getByRole('log').getByText('Before registration')).toBeVisible()
  await expect(live).toHaveCount(0)
  expect(reads).toBe(1)
  stack.receipt(first)
  await expect(live).toBeVisible()
  stack.closeActiveWs()
  await expect.poll(() => stack.getWsStats().subscribedDestinations.length).toBe(2)
  const second = stack.subscription(501)!
  expect(second).not.toBe(first)
  stack.receipt(first)
  stack.pushServerMessage(501, 'Stale receipt', 21)
  await expect(page.getByRole('log').getByText('Stale receipt')).toBeVisible()
  await expect(live).toHaveCount(0)
  expect(reads).toBe(2)
  stack.receipt(second)
  stack.receipt(second)
  await expect(live).toBeVisible()
  expect(reads).toBe(3)
})

test('F01 switching rooms cancels the pending recovery page', async ({ page }) => {
  await setupFullMockStack(page)
  await page.route('**/api/chat/rooms', route => route.fulfill({ json: REMEDIATION_ROOMS }))
  const started = deferred<void>()
  const release = deferred<void>()
  const settled = deferred<void>()
  let reads = 0
  await page.route('**/api/chat/rooms/501/messages?*', async route => {
    if (++reads === 1) return route.fallback()
    const url = new URL(route.request().url())
    const index = Number(url.searchParams.get('page'))
    const items = Array.from({ length: 61 }, (_, i) => ({
      roomId: 501, id: 61 - i, senderUserId: 30, senderName: 'Nimali Fernando',
      createdAt: '2026-12-12T09:00:00Z', type: 'TEXT', content: 'First room page ' + index,
    }))
    if (index === 1) {
      started.resolve()
      await release.promise
    }
    try {
      await route.fulfill({ json: mockMessagePage(url, items) })
    } finally {
      if (index === 1) settled.resolve()
    }
  })
  try {
    await page.goto('/welcome/messages/501')
    await started.promise
    await page.locator('.chat-room-list').getByRole('link', { name: /Avery Silva/ }).click()
    await expect(page).toHaveURL(/messages\/502$/)
    await expect(page.getByText('Live', { exact: true })).toBeVisible()
    release.resolve()
    await settled.promise
    await expect(page.getByRole('log').getByText(/No messages yet/)).toBeVisible()
    await expect(page.getByRole('log').getByText(/First room/)).toHaveCount(0)
    expect(reads).toBe(3)
  } finally { release.resolve() }
})

test('F01-R03-A a delayed oldest publication already belongs to the history total', async ({ page }) => {
  const stack = await setupFullMockStack(page)
  const rows = Array.from({ length: 31 }, (_, i) => ({
    id: (i + 1) * 7, content: 'R03 row ' + (i + 1), roomId: 501, senderUserId: 30,
    senderName: 'Nimali Fernando', createdAt: '2026-12-12T09:00:00Z', type: 'TEXT',
  }))
  const reads: number[] = []
  await page.route('**/api/chat/rooms/501/messages?*', route => {
    const url = new URL(route.request().url())
    const index = Number(url.searchParams.get('page'))
    reads.push(index)
    return route.fulfill({ json: mockMessagePage(url, [...rows].reverse()) })
  })
  await page.goto('/welcome/messages/501')
  await expect(page.getByText('Live', { exact: true })).toBeVisible()
  const older = page.getByRole('button', { name: 'Load older messages' })
  const log = page.getByRole('log')
  await expect(older).toBeVisible()
  const oldest = rows[0]!
  stack.pushServerMessage(501, oldest.content, oldest.id, 30, oldest.createdAt)
  await expect(log.locator('.chat-bubble-text')).toHaveText(rows.map(row => row.content))
  await expect(older).toHaveCount(0)
  expect(reads).toEqual([0, 0, 0])
})

async function paginationFixture(page: Page, count: number) {
  const stack = await setupFullMockStack(page)
  const rows = Array.from({ length: count }, (_, i) => ({
    // Higher IDs can sort below lower IDs when their persisted seconds differ.
    id: (count - Math.floor(i / 3) * 3 + (i % 3)) * 7,
    content: 'Pagination row ' + (i + 1), roomId: 501, senderUserId: 30,
    senderName: 'Nimali Fernando', createdAt: new Date(Date.UTC(2026, 11, 12, 9, 0, Math.floor(i / 3))).toISOString(),
    type: 'TEXT',
  }))
  const reads: [number, number][] = []
  const responses: [number, number, number][] = []
  let hold: { index: number; started: ReturnType<typeof deferred<void>>; release: ReturnType<typeof deferred<void>> } | null = null
  await page.route('**/api/chat/rooms/501/messages?*', async route => {
    const url = new URL(route.request().url())
    const index = Number(url.searchParams.get('page'))
    const size = Number(url.searchParams.get('size'))
    reads.push([index, size])
    const snapshot = mockMessagePage(url, [...rows].reverse())
    responses.push([index, snapshot.total, snapshot.items.length])
    if (index === hold?.index && size === 30) {
      hold.started.resolve()
      await hold.release.promise
    }
    return route.fulfill({ json: snapshot })
  })
  const older = page.getByRole('button', { name: 'Load older messages' })
  const bubbles = page.getByRole('log').locator('.chat-bubble-text')
  await page.goto('/welcome/messages/501')
  await expect(page.getByText('Live', { exact: true })).toBeVisible()
  const publish = (row: typeof rows[number]) => stack.pushServerMessage(501, row.content, row.id, 30, row.createdAt)
  const append = (number: number) => {
    const row = {
      ...rows.at(-1)!, id: 4001 + 13 * number, content: 'New pagination row ' + number,
      createdAt: '2026-12-12T09:01:00Z',
    }
    rows.push(row)
    publish(row)
    return row
  }
  return {
    rows, reads, responses, older, bubbles, append, publish,
    holdPage: (index: number) => (hold = { index, started: deferred<void>(), release: deferred<void>() }),
    assertComplete: async () => {
      await expect(bubbles).toHaveText(rows.map(row => row.content))
      await expect(older).toHaveCount(0)
    },
  }
}

test('F01-R03-B new commits and duplicate deliveries preserve older history', async ({ page }) => {
  const fixture = await paginationFixture(page, 31)
  const first = fixture.append(1)
  fixture.append(2)
  fixture.publish(first)
  await expect.poll(() => fixture.responses).toEqual([[0, 31, 30], [0, 31, 30], [0, 33, 1]])
  await expect(fixture.bubbles).toHaveCount(32)
  await fixture.older.click()
  await fixture.assertComplete()
  expect(fixture.reads).toEqual([[0, 30], [0, 30], [0, 1], [1, 30]])
})

test('F01-R03-C out-of-order old messages do not advance the history cursor', async ({ page }) => {
  const fixture = await paginationFixture(page, 126)
  for (const i of [64, ...Array.from({ length: 31 }, (_, j) => 31 - j), 95, 1]) {
    fixture.publish(fixture.rows[i]!)
  }
  await expect(fixture.bubbles).toHaveCount(63)
  for (const count of [92, 121, 125, 126]) {
    await fixture.older.click()
    await expect(fixture.bubbles).toHaveCount(count)
  }
  await fixture.assertComplete()
  expect(fixture.reads).toEqual([[0, 30], [0, 30], [1, 30], [2, 30], [3, 30], [4, 30]])
})

test('F01-R03-D live arrivals while an older page is pending preserve its cursor', async ({ page }) => {
  const fixture = await paginationFixture(page, 83)
  const hold = fixture.holdPage(1)
  try {
    await fixture.older.click()
    await hold.started.promise
    for (let n = 1; n <= 5; n++) fixture.append(n)
    await expect(fixture.bubbles).toHaveCount(35)
  } finally { hold.release.resolve() }
  await expect(fixture.bubbles).toHaveCount(65)
  await fixture.older.click()
  await fixture.assertComplete()
  expect(fixture.responses).toEqual([[0, 83, 30], [0, 83, 30], [1, 83, 30], [2, 88, 28]])
})

for (const empty of [false, true]) {
  test(`F01-R03-E retires the older-history action on a ${empty ? 'terminal empty' : 'final short'} page`, async ({ page }) => {
    const fixture = await paginationFixture(page, 61)
    await fixture.older.click()
    await expect(fixture.bubbles).toHaveCount(60)
    if (empty) fixture.rows.shift()
    await fixture.older.click()
    await fixture.assertComplete()
    expect(fixture.responses.at(-1)).toEqual(empty ? [2, 60, 0] : [2, 61, 1])
    expect(fixture.reads).toEqual([[0, 30], [0, 30], [1, 30], [2, 30]])
  })
}

test('F01 manual history still reaches the oldest row after recovery and a live echo', async ({ page }) => {
  const stack = await setupFullMockStack(page)
  const createdAt = '2026-12-12T09:00:00Z'
  const recoveryPages: [number, number, number, number | null][] = []
  const countChecks: [number, number][] = []
  const manualPages: [number, number][] = []
  let total = 31
  let failOlder = true
  await page.route('**/api/chat/rooms/501/messages?*', route => {
    const url = new URL(route.request().url())
    const { searchParams } = url
    const rows = Array.from({ length: total }, (_, i) => ({
      id: total - i, roomId: 501, senderUserId: 30, senderName: 'Nimali Fernando',
      createdAt, type: 'TEXT', content: 'Stored ' + (total - i),
    }))
    const result = mockMessagePage(url, rows)
    if (searchParams.has('afterId')) {
      recoveryPages.push([result.page, result.size, Number(searchParams.get('afterId')),
        searchParams.has('throughId') ? Number(searchParams.get('throughId')) : null])
    } else if (result.size === 1) {
      countChecks.push([result.page, result.size])
    } else {
      manualPages.push([result.page, result.size])
      if (failOlder) {
        failOlder = false
        return route.fulfill({ status: 503, json: {} })
      }
    }
    return route.fulfill({ json: result })
  })
  const waitForHistory = (matches: (query: URLSearchParams) => boolean) => page.waitForResponse(response => {
    const url = new URL(response.url())
    return url.pathname === '/api/chat/rooms/501/messages' && response.request().method() === 'GET' && matches(url.searchParams)
  })
  await page.goto('/welcome/messages/501')
  const live = page.getByText('Live', { exact: true })
  await expect(live).toBeVisible()
  const lastRecovery = waitForHistory(query => query.get('page') === '1' &&
    query.get('size') === '30' && query.get('throughId') === '66')
  total += 35
  stack.closeActiveWs()
  const recovered = await (await lastRecovery).json()
  expect(recovered.newerCount).toBe(35)
  await expect(live).toBeVisible()
  expect(recoveryPages).toEqual([[0, 30, 0, null], [0, 30, 31, null], [0, 30, 31, null], [1, 30, 31, 66]])

  const countCheck = waitForHistory(query => query.get('page') === '0' && query.get('size') === '1')
  total++
  stack.pushServerMessage(501, 'Stored 67', 67, 30, createdAt)
  stack.pushServerMessage(501, 'Stored 67', 67, 30, createdAt)
  const log = page.getByRole('log')
  await expect(log.getByText('Stored 67')).toHaveCount(1)
  expect(await (await countCheck).json()).toMatchObject({ page: 0, size: 1, total: 67 })
  expect(countChecks).toEqual([[0, 1]])

  const older = log.getByRole('button', { name: 'Load older messages' })
  await expect(older).toBeEnabled()
  const failed = waitForHistory(query => query.get('page') === '2' && query.get('size') === '30')
  await older.click()
  expect((await failed).status()).toBe(503)
  await expect(page.getByText('Could not load older messages.')).toBeVisible()
  await expect(older).toBeEnabled()
  const retry = waitForHistory(query => query.get('page') === '2' && query.get('size') === '30')
  await older.click()
  expect((await retry).ok()).toBe(true)
  await expect(log.locator('.chat-bubble-text')).toHaveText(Array.from({ length: total }, (_, i) => 'Stored ' + (i + 1)))
  await expect(older).toHaveCount(0)
  expect(manualPages).toEqual([[2, 30], [2, 30]])
})

test('F01 archived history stays read-only and never subscribes', async ({ page }) => {
  const stack = await setupFullMockStack(page)
  await page.route('**/api/chat/rooms', route => route.fulfill({ json: [
    { ...REMEDIATION_ROOMS[0], archived: true, unreadCount: 0 },
    { ...REMEDIATION_ROOMS[1], unreadCount: 0 },
  ] }))
  await page.goto('/welcome/messages/501')
  await expect(page.getByText('Read-only conversation')).toBeVisible()
  await expect(page.getByRole('log').getByText('Older message one')).toBeVisible()
  await expect(page.getByLabel('Message text')).toHaveCount(0)
  expect(stack.getWsStats().subscribedDestinations).toEqual([])
  await expect.poll(() => stack.getWsStats().inboxSubscriptions).toEqual(['/topic/chat-inbox/11'])
})

test('F01 blocking the active peer detaches the room despite stale inbox data', async ({ page }) => {
  const stack = await setupFullMockStack(page)
  await page.route('**/api/chat/rooms', route => route.fulfill({ json: [{ ...REMEDIATION_ROOMS[0], unreadCount: 0 }] }))
  await page.goto('/welcome/messages/501')
  await expect.poll(() => stack.isSubscribed(501)).toBe(true)
  await page.getByRole('button', { name: 'Block', exact: true }).click()
  await page.getByRole('button', { name: 'Confirm block' }).click()
  await expect.poll(() => stack.isSubscribed(501)).toBe(false)
  await expect(page.getByRole('log')).toHaveCount(0)
  await expect(page.getByLabel('Message text')).toHaveCount(0)
})

test('T05-01 buffers and merges STOMP frames arriving during delayed initial room history load', async ({ page }) => {
  let releaseHistory!: () => void
  const holdMessagesFetch = new Promise<void>((resolve) => {
    releaseHistory = resolve
  })
  const stack = await setupFullMockStack(page, { holdMessagesFetch })

  await page.goto('/welcome/messages/501')
  await expect.poll(() => stack.getWsStats().subscribedDestinations).toContain('/topic/rooms/501')
  stack.pushServerMessage(501, 'Arrived before initial HTTP resolved!', 8888)
  releaseHistory()

  const log = page.getByRole('log', { name: 'Chat messages' })
  await expect(log.getByText('Older message one')).toBeVisible()
  await expect(log.getByText('Arrived before initial HTTP resolved!')).toBeVisible()
  expect(await log.getByText('Arrived before initial HTTP resolved!').count()).toBe(1)
})

for (const mode of ['light', 'dark'] as const) {
  test(`T06-01 320x568 composer keeps concise placeholder unclipped in ${mode} mode`, async ({ page }) => {
    await setupFullMockStack(page)
    await page.addInitScript(value => localStorage.setItem('unimatelk-theme', value), mode)
    await page.emulateMedia({ colorScheme: mode, reducedMotion: 'reduce' })
    await page.setViewportSize({ width: 320, height: 568 })
    await page.goto('/welcome/messages/501')

    const textarea = page.locator('#chat-message-input')
    await expect(textarea).toBeVisible()
    await expect(textarea).toHaveAttribute('aria-label', 'Message text')
    await expect(textarea).toHaveAttribute('placeholder', 'Message...')

    const metrics = await textarea.evaluate((el) => ({
      scrollHeight: el.scrollHeight,
      clientHeight: el.clientHeight,
      scrollWidth: el.scrollWidth,
      clientWidth: el.clientWidth,
      overflowDoc: document.documentElement.scrollWidth - document.documentElement.clientWidth,
    }))
    expect(metrics.scrollHeight).toBeLessThanOrEqual(metrics.clientHeight)
    expect(metrics.scrollWidth).toBeLessThanOrEqual(metrics.clientWidth)
    expect(metrics.overflowDoc).toBe(0)
  })
}

test('mobile inbox releases its subscription across Back, Forward, and reconnect', async ({ page }) => {
  const stack = await setupFullMockStack(page)
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/welcome/messages')
  await page.getByRole('link', { name: /Nimali Fernando/ }).click()
  await expect.poll(() => stack.getWsStats().subscribedDestinations.length).toBe(1)
  await page.goBack()
  await expect.poll(() => stack.getWsStats().unsubscribedIds.length).toBe(1)
  await page.goForward()
  await expect.poll(() => stack.getWsStats().subscribedDestinations.length).toBe(2)
  await page.getByRole('link', { name: 'Back to conversations' }).click()
  await expect.poll(() => stack.getWsStats().unsubscribedIds.length).toBe(2)
  const count = stack.getWsStats().wsConnections
  stack.closeActiveWs()
  await expect.poll(() => stack.getWsStats().wsConnections).toBe(count + 1)
  expect(stack.getWsStats().subscribedDestinations).toEqual(['/topic/rooms/501', '/topic/rooms/501'])
})

test('a delayed STOMP connection does not subscribe to a room already left', async ({ page }) => {
  const connected = deferred<void>()
  const stack = await setupFullMockStack(page, { holdConnected: connected.promise })
  await page.addInitScript(() => {
    const NativeWebSocket = window.WebSocket
    window.WebSocket = class extends NativeWebSocket {
      constructor(url: string | URL, protocols?: string | string[]) {
        super(url, protocols)
        this.addEventListener('message', event => {
          if (typeof event.data === 'string' && event.data.startsWith('CONNECTED\n')) {
            queueMicrotask(() => { document.documentElement.dataset.stompConnected = 'true' })
          }
        })
      }
    }
  })
  try {
    await page.setViewportSize({ width: 390, height: 844 })
    await page.goto('/welcome/messages/501')
    await page.getByRole('link', { name: 'Back to conversations' }).click()
    await expect(page).toHaveURL(/\/welcome\/messages$/)
    await expect(page.locator('[data-mobile-mode]')).toHaveAttribute('data-mobile-mode', 'list')
    connected.resolve()
    await expect(page.locator('html')).toHaveAttribute('data-stomp-connected', 'true')
    expect(stack.getWsStats().subscribedDestinations).toEqual([])
    await page.getByRole('link', { name: /Nimali Fernando/ }).click()
    await expect(page.getByText('Live', { exact: true })).toBeVisible()
    await expect.poll(() => stack.getWsStats().subscribedDestinations.length).toBe(1)
    expect(stack.getWsStats().unsubscribedIds).toHaveLength(0)
  } finally {
    connected.resolve()
  }
})

test('Messages pins use only authorized rooms and search leaves the active thread intact', async ({ page }) => {
  await setupFullMockStack(page)
  await page.addInitScript(() => {
    if (!sessionStorage.getItem('pins-probed')) {
      localStorage.setItem('unimatelk:message-pins:11', JSON.stringify({ version: 1, rooms: [502, 909, 502, '501'] }))
      sessionStorage.setItem('pins-probed', 'true')
    }
  })
  await page.route('**/api/chat/rooms', route => route.fulfill({ json: [
    { roomId: 501, otherUserId: 30, otherName: 'Nimali Fernando' },
    { roomId: 502, otherUserId: 31, otherName: 'Avery Silva' },
  ] }))
  await page.goto('/welcome/messages/501')
  const strip = page.getByRole('region', { name: 'Current and pinned conversations' })
  await expect(strip.getByRole('link')).toHaveCount(2)
  await expect(strip.getByRole('link').first()).toHaveAccessibleName('Nimali Fernando')
  await page.getByRole('button', { name: 'Pin chat', exact: true }).click()
  await page.reload()
  await expect(page.getByRole('button', { name: 'Unpin chat' })).toBeVisible()
  await expect(strip.getByRole('link')).toHaveCount(2)

  const search = page.getByRole('textbox', { name: 'Search conversations' })
  const rail = page.locator('.chat-room-list')
  await search.fill('  SiLv  ')
  await expect(rail.getByRole('link')).toHaveCount(1)
  await expect(rail.getByRole('link', { name: /Avery Silva/ })).toBeVisible()
  await expect(page.getByRole('log').getByText('Older message one')).toBeVisible()
  await expect(page).toHaveURL(/\/501$/)
  await search.fill('Nobody matches')
  await expect(page.getByText('No matching conversations.')).toBeVisible()
  await page.getByRole('button', { name: 'Clear conversation search' }).click()
  await expect(search).toBeFocused()
  await expect(rail.getByRole('link')).toHaveCount(2)
  await page.getByRole('button', { name: 'Unpin chat' }).click()
  await expect(page.getByRole('button', { name: 'Pin chat', exact: true })).toBeVisible()
})

test('R02 preserves unresolved submitted text independently of the editor', async ({ page }) => {
  const stack = await setupFullMockStack(page, { loseTextConfirmation: true })
  await page.route('**/api/chat/rooms', route => route.fulfill({ json: [
    { roomId: 501, otherUserId: 30, otherName: 'Nimali Fernando' },
    { roomId: 502, otherUserId: 31, otherName: 'Avery Silva' },
  ] }))
  await page.goto('/welcome/messages/501')
  const draft = page.getByRole('textbox', { name: 'Message text' })
  const send = page.getByRole('button', { name: 'Send', exact: true })
  await draft.fill('Keep this in the first room.')
  await send.click()
  await expect(page.getByText('Message status unconfirmed.')).toBeVisible()
  await draft.fill('Replacement in the first room.')
  await expect(send).toBeDisabled({ timeout: 3500 })
  await draft.press('Enter')
  await page.getByRole('button', { name: 'Check history' }).click()
  await expect(page.getByText('History checked. Message status is still unconfirmed.')).toBeVisible()
  stack.pushServerMessage(501, 'Keep this in the first room.', 8888, 11)
  await expect(page.getByRole('log').getByText('Keep this in the first room.', { exact: true })).toBeVisible()
  await expect(send).toBeDisabled()
  const connections = stack.getWsStats().wsConnections
  stack.closeActiveWs()
  await expect.poll(() => stack.getWsStats().wsConnections).toBe(connections + 1)
  await expect(page.getByText('Live', { exact: true })).toBeVisible()
  await expect(draft).toHaveValue('Replacement in the first room.')
  await expect(send).toBeDisabled()
  expect(stack.getTextWrites()).toEqual([501])
  const rail = page.locator('.chat-room-list')
  const historyStarted = deferred<void>()
  const historyRelease = deferred<void>()
  await page.route('**/api/chat/rooms/501/messages?*', async route => {
    historyStarted.resolve()
    await historyRelease.promise
    await route.fulfill({ json: { items: [], total: 0 } })
  }, { times: 1 })
  await page.getByRole('button', { name: 'Check history' }).click()
  await historyStarted.promise
  const pendingRead = page.waitForResponse('**/api/chat/rooms/501/messages?*')
  await rail.getByRole('link', { name: /Avery Silva/ }).click()
  historyRelease.resolve()
  await pendingRead
  await expect(page.getByText('History checked. Message status is still unconfirmed.')).toHaveCount(0)
  await expect(draft).toHaveValue('')
  await draft.fill('A separate unsent draft.')
  await rail.getByRole('link', { name: /Nimali Fernando/ }).click()
  await expect(draft).toHaveValue('Replacement in the first room.')
  await expect(send).toBeDisabled()
  await page.getByText('Review unconfirmed text').click()
  await expect(page.locator('details').getByText('Keep this in the first room.', { exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Copy to empty draft' })).toBeDisabled()
  await draft.clear()
  await page.getByRole('button', { name: 'Copy to empty draft' }).click()
  await expect(draft).toHaveValue('Keep this in the first room.')
  await expect(send).toBeDisabled()
  await page.getByRole('button', { name: 'Discard unconfirmed text' }).click()
  await page.getByRole('dialog', { name: 'Discard unconfirmed text?' }).getByRole('button', { name: 'Confirm discard' }).click()
  await expect(draft).toHaveValue('Keep this in the first room.')
  await expect(send).toBeEnabled()
  await rail.getByRole('link', { name: /Avery Silva/ }).click()
  await expect(draft).toHaveValue('A separate unsent draft.')
  expect(stack.getTextWrites()).toEqual([501])
})

test('Messages separates a failed history read from an empty history and fails closed on denial', async ({ page }) => {
  await setupFullMockStack(page)
  let status = 503
  await page.route('**/api/chat/rooms/501/messages?*', route => route.fulfill({
    status,
    json: status === 200 ? mockMessagePage(new URL(route.request().url()), []) : {},
  }))
  await page.goto('/welcome/messages/501')
  const composer = page.getByRole('textbox', { name: 'Message text' })
  await expect(page.getByText('Could not load message history')).toBeVisible()
  await expect(composer).toBeDisabled()
  await expect(page.getByText(/Say hello/)).toHaveCount(0)
  status = 200
  await page.getByRole('button', { name: 'Retry history' }).click()
  await expect(page.getByText(/Say hello/)).toBeVisible()
  await expect(composer).toBeEnabled()
  status = 403
  await page.reload()
  await expect(page.getByText('Conversation unavailable')).toBeVisible()
  await expect(composer).toHaveCount(0)
  await expect(page.locator('.chat-room-list')).not.toContainText('Nimali Fernando')
})

test('Messages hides malformed and other-account pins and works when storage writes fail', async ({ page }) => {
  await setupFullMockStack(page)
  await page.addInitScript(() => {
    localStorage.setItem('unimatelk:message-pins:11', '{broken')
    localStorage.setItem('unimatelk:message-pins:30', '{"version":1,"rooms":[502]}')
    const native = Storage.prototype.setItem
    Storage.prototype.setItem = function (key, value) {
      if (key.startsWith('unimatelk:message-pins:')) throw new DOMException('Storage blocked', 'SecurityError')
      native.call(this, key, value)
    }
  })
  await page.route('**/api/chat/rooms', route => route.fulfill({ json: [
    { roomId: 501, otherUserId: 30, otherName: 'Nimali Fernando' },
    { roomId: 502, otherUserId: 31, otherName: 'Avery Silva' },
  ] }))
  await page.goto('/welcome/messages/501')
  const strip = page.getByRole('region', { name: 'Current and pinned conversations' })
  await expect(strip.getByRole('link')).toHaveCount(1)
  await page.getByRole('button', { name: 'Pin chat', exact: true }).click()
  await expect(page.getByText('Pins are available until you leave this workspace.')).toBeVisible()
  await expect(page.getByRole('button', { name: 'Unpin chat' })).toBeVisible()
})

test('Messages never transfers delayed image or accompanying text into a switched room', async ({ page }) => {
  const stack = await setupFullMockStack(page)
  const entered = deferred<void>()
  const release = deferred<void>()
  await page.route('**/api/chat/rooms', route => route.fulfill({ json: [
    { roomId: 501, otherUserId: 30, otherName: 'Nimali Fernando' },
    { roomId: 502, otherUserId: 31, otherName: 'Avery Silva' },
  ] }))
  await page.route('**/api/chat/rooms/501/image', async route => {
    entered.resolve()
    await release.promise
    await route.fulfill({ json: { id: 444, roomId: 501, senderUserId: 11, senderName: 'Synthetic user',
      type: 'IMAGE', attachmentUrl: '/uploads/chat/501/u11-444.png', createdAt: '2026-11-27T11:00:00Z' } })
  })
  try {
    await page.goto('/welcome/messages/501')
    const draft = page.getByRole('textbox', { name: 'Message text' })
    await draft.fill('Stay in the first room.')
    await page.locator('#chat-image-input').setInputFiles({ name: 'review.png', mimeType: 'image/png', buffer: ONE_BY_ONE_PNG })
    await page.getByRole('button', { name: /^Send(?: image)?$/ }).click()
    await entered.promise
    await page.locator('.chat-room-list').getByRole('link', { name: /Avery Silva/ }).click()
    await expect(draft).toHaveValue('')
    await draft.fill('Keep the second room draft.')
    const upload = page.waitForResponse(response => response.url().endsWith('/501/image'))
    release.resolve()
    await upload
    await expect(draft).toHaveValue('Keep the second room draft.')
    await expect(page.getByRole('log').getByRole('img')).toHaveCount(0)
    await expect(page.getByText('Image sent.', { exact: true })).toHaveCount(0)
    await page.locator('.chat-room-list').getByRole('link', { name: /Nimali Fernando/ }).click()
    await expect(draft).toHaveValue('Stay in the first room.')
    await expect(page.getByText('Image sent.', { exact: true })).toBeVisible()
    await expect(page.getByRole('link', { name: 'Open full image from you' })).toHaveAttribute('href', '/uploads/chat/501/u11-444.png')
    await page.getByRole('button', { name: 'Dismiss upload notice' }).click()
    await expect(page.getByText('Image sent.', { exact: true })).toHaveCount(0)
    expect(stack.getTextWrites()).toEqual([])
  } finally {
    release.resolve()
  }
})

test('Messages transport status does not resize the narrow conversation header', async ({ page }) => {
  const connected = deferred<void>()
  await setupFullMockStack(page, { holdConnected: connected.promise })
  try {
    await page.setViewportSize({ width: 320, height: 568 })
    await page.goto('/welcome/messages/501')
    await expect(page.getByText('Connecting…', { exact: true })).toBeVisible()
    await expect(page.getByRole('log').getByText('Older message one')).toBeVisible()
    await page.evaluate(() => document.fonts.ready)
    const history = page.getByRole('log', { name: 'Chat messages' })
    const pending = await history.boundingBox()
    connected.resolve()
    await expect(page.getByText('Live', { exact: true })).toBeVisible()
    const live = await history.boundingBox()
    expect(Math.abs(live!.y - pending!.y)).toBeLessThanOrEqual(1)
    expect(Math.abs(live!.height - pending!.height)).toBeLessThanOrEqual(1)
    await expect(page.getByRole('button', { name: 'Block', exact: true })).toBeInViewport()
  } finally {
    connected.resolve()
  }
})

const REMEDIATION_ROOMS = [
  { roomId: 501, otherUserId: 30, otherName: 'Nimali Fernando' },
  { roomId: 502, otherUserId: 31, otherName: 'Avery Silva' },
] as const

test('FU01 confirms each text from its own response across room switches and repeated echoes', async ({ page }) => {
  const confirmation = deferred<void>()
  const stack = await setupFullMockStack(page, { holdTextConfirmation: confirmation.promise })
  await page.route('**/api/chat/rooms', route => route.fulfill({ json: REMEDIATION_ROOMS }))
  try {
    await page.goto('/welcome/messages/501')
    await expect(page.getByText('Live', { exact: true })).toBeVisible()
    const rail = page.locator('.chat-room-list')
    const draft = page.getByRole('textbox', { name: 'Message text' })
    const send = page.getByRole('button', { name: 'Send', exact: true })
    const log = page.getByRole('log', { name: 'Chat messages' })
    const message = log.getByText('Identical deliberate text', { exact: true })
    await draft.fill('Identical deliberate text')
    await send.click()
    await expect(page.getByRole('status').filter({ hasText: 'Submitting message…' })).toBeVisible()
    await expect(message).toHaveCount(1)
    stack.repeatMessage(501, 1000)
    await expect(message).toHaveCount(1)
    await draft.fill('Newer first-room draft')
    await expect(send).toBeDisabled()
    await rail.getByRole('link', { name: /Avery Silva/ }).click()
    await expect(page).toHaveURL(/messages\/502$/)
    await expect(page.getByRole('heading', { name: 'Avery Silva' })).toBeVisible()
    await expect(draft).toBeEnabled()
    await draft.fill('Independent second-room draft')
    await expect(draft).toHaveValue('Independent second-room draft')
    const first = page.waitForResponse(response => response.request().method() === 'POST'
      && response.url().endsWith('/api/chat/rooms/501/messages'))
    confirmation.resolve()
    expect(await (await first).json()).toMatchObject({ id: 1000, roomId: 501, senderUserId: 11 })
    await expect(draft).toHaveValue('Independent second-room draft')
    await expect(message).toHaveCount(0)
    await rail.getByRole('link', { name: /Nimali Fernando/ }).click()
    await expect(draft).toHaveValue('Newer first-room draft')
    await expect(message).toHaveCount(1)
    await expect(send).toBeEnabled()
    await draft.fill('Identical deliberate text')
    const second = page.waitForResponse(response => response.request().method() === 'POST'
      && response.url().endsWith('/api/chat/rooms/501/messages'))
    await send.click()
    expect(await (await second).json()).toMatchObject({ id: 1001, roomId: 501, senderUserId: 11 })
    await expect(message).toHaveCount(2)
    await expect(page.getByText('Message status unconfirmed.')).toHaveCount(0)
    await page.reload()
    await expect(message).toHaveCount(2)
    expect(stack.getTextWrites()).toEqual([501, 501])
  } finally { confirmation.resolve() }
})

test('FU01 restores a definitively rejected text and keeps an independently edited draft', async ({ page }) => {
  await setupFullMockStack(page)
  const started = deferred<void>()
  const reject = deferred<void>()
  await page.route('**/api/chat/rooms/501/messages', async route => {
    if (route.request().method() !== 'POST') return route.fallback()
    started.resolve()
    await reject.promise
    return route.fulfill({ status: 400, json: { message: 'Synthetic validation rejection' } })
  })
  try {
    await page.goto('/welcome/messages/501')
    const draft = page.getByRole('textbox', { name: 'Message text' })
    const send = page.getByRole('button', { name: 'Send', exact: true })
    await draft.fill('Rejected text')
    await send.click()
    await started.promise
    await draft.fill('Keep the newer draft')
    reject.resolve()
    await expect(page.getByText('Message rejected.', { exact: true })).toBeVisible()
    await expect(draft).toHaveValue('Keep the newer draft')
    await page.getByText('Review rejected text', { exact: true }).click()
    await expect(page.locator('details').getByText('Rejected text', { exact: true })).toBeVisible()
    await expect(page.getByRole('button', { name: 'Copy to empty draft' })).toBeDisabled()
    await draft.clear()
    await page.getByRole('button', { name: 'Copy to empty draft' }).click()
    await expect(draft).toHaveValue('Rejected text')
    await expect(page.getByRole('log').getByText('Rejected text', { exact: true })).toHaveCount(0)
  } finally { reject.resolve() }
})

for (const navigation of ['stay', 'return before failure', 'return after failure', 'leave workspace'] as const) {
  test(`R01 upload failure belongs to its room when users ${navigation}`, async ({ page }) => {
    const stack = await setupFullMockStack(page)
    const started = deferred<void>()
    const release = deferred<void>()
    let requests = 0
    await page.route('**/api/chat/rooms', route => route.fulfill({ json: REMEDIATION_ROOMS }))
    await page.route('**/api/chat/rooms/501/image', async route => {
      requests++
      started.resolve()
      await release.promise
      await route.fulfill({ status: 503, json: {} })
    })
    try {
      await page.goto('/welcome/messages/501')
      const draft = page.getByRole('textbox', { name: 'Message text' })
      const warning = page.getByText('The image upload could not be confirmed. Check the conversation before sending again.')
      const rail = page.locator('.chat-room-list')
      const openA = () => rail.getByRole('link', { name: /Nimali Fernando/ }).click()
      const openB = () => rail.getByRole('link', { name: /Avery Silva/ }).click()
      await draft.fill('Draft for first room')
      await page.locator('#chat-image-input').setInputFiles({ name: 'test.png', mimeType: 'image/png', buffer: ONE_BY_ONE_PNG })
      await page.getByRole('button', { name: /^Send(?: image)?$/ }).click()
      await started.promise
      if (navigation !== 'stay') {
        await openB()
        await draft.fill('Draft for second room')
        if (navigation === 'return before failure') {
          await openA()
          await expect(page.getByRole('button', { name: 'Sending...' })).toBeDisabled()
        } else if (navigation === 'leave workspace') {
          await page.getByRole('navigation', { name: 'Application navigation' }).getByRole('link', { name: 'Connections' }).click()
        }
      }
      const response = page.waitForResponse('**/api/chat/rooms/501/image')
      release.resolve()
      await response
      if (navigation === 'leave workspace') {
        await page.getByRole('navigation', { name: 'Application navigation' }).getByRole('link', { name: 'Messages' }).click()
        await expect(page).toHaveURL(/messages\/501$/)
      } else if (navigation === 'return after failure') {
        await expect(warning).toHaveCount(0)
        await expect(draft).toHaveValue('Draft for second room')
        await openA()
      }
      await expect(warning).toBeVisible({ timeout: 3500 })
      await expect(draft).toHaveValue('Draft for first room')
      await expect(page.getByRole('button', { name: 'Sending...' })).toHaveCount(0)
      await openB()
      await expect(warning).toHaveCount(0)
      await openA()
      await expect(warning).toBeVisible()
      expect(requests).toBe(1)
      expect(stack.getTextWrites()).toEqual([])
    } finally {
      release.resolve()
    }
  })
}

test('F03 mobile inbox recovers automatically on connection without a retry click', async ({ page }) => {
  const connected = deferred<void>()
  await setupFullMockStack(page, { holdConnected: connected.promise })
  let requests = 0
  await page.route('**/api/chat/rooms', route => ++requests === 1
    ? route.fulfill({ status: 503, json: {} })
    : route.fallback())
  try {
    await page.setViewportSize({ width: 320, height: 568 })
    await page.goto('/welcome/messages/501')
    const retry = page.getByRole('button', { name: 'Retry conversations' })
    await expect(retry).toBeVisible()
    expect(requests).toBe(1)
    connected.resolve()
    await expect(page.getByRole('log').getByText('Older message one')).toBeVisible()
    await expect(retry).toHaveCount(0)
    await expect(page.getByLabel('Message text')).toBeEnabled()
    expect(requests).toBe(2)
  } finally {
    connected.resolve()
  }
})

for (const initial of ['success', 'delay', 'failure', 'denied'] as const) {
  test(`R03 mobile deep link can reach and recover the inbox after ${initial}`, async ({ page }) => {
    const stack = await setupFullMockStack(page)
    const roomsRelease = deferred<void>()
    const historyRelease = deferred<void>()
    const staleHistorySettled = deferred<void>()
    const [room, otherRoom] = REMEDIATION_ROOMS
    let listRequests = 0
    let listStatus = initial === 'failure' ? 503 : 200
    let unread = 1
    let failHistory = initial === 'failure'
    let holdHistory = initial === 'delay'
    const reads: unknown[] = []
    await page.route('**/api/chat/rooms', async route => {
      listRequests++
      if (initial === 'delay') await roomsRelease.promise
      await route.fulfill({ status: listStatus, json: listStatus === 200
        ? [{ ...room, unreadCount: unread }, otherRoom] : {} })
    })
    await page.route('**/api/chat/rooms/501/messages?*', async route => {
      if (initial === 'denied') return route.fulfill({ status: 403, json: {} })
      if (failHistory) return route.fulfill({ status: 503, json: {} })
      if (holdHistory) {
        await historyRelease.promise
        try {
          await route.fulfill({ json: { items: [], total: 0 } })
        } finally {
          staleHistorySettled.resolve()
        }
        return
      }
      return route.fallback()
    })
    await page.route('**/api/chat/rooms/*/read', async route => {
      reads.push({ path: new URL(route.request().url()).pathname, body: route.request().postDataJSON() })
      unread = 0
      await route.fulfill({ status: 204 })
    })
    const back = page.getByRole('link', { name: 'Back to conversations' })
    const dock = page.getByRole('navigation', { name: 'Application navigation' })
    const messages = dock.getByRole('link', { name: 'Messages' })
    const log = page.getByRole('log', { name: 'Chat messages' })
    const composer = page.getByRole('textbox', { name: 'Message text' })
    const send = page.getByRole('button', { name: 'Send', exact: true })
    const inbox = page.getByRole('heading', { name: /^Conversations/ })
    const roomLink = page.locator('.chat-room-list').getByRole('link', { name: /Nimali Fernando/ })

    async function aboveDock(control: typeof back) {
      await expect(control).toBeInViewport({ ratio: 1 })
      await expect.poll(() => control.evaluate((element) => {
        const navigation = document.querySelector('.flow-nav')
        if (!navigation) throw new Error('Expected the application dock')
        return navigation.getBoundingClientRect().top - element.getBoundingClientRect().bottom
      })).toBeGreaterThanOrEqual(0)
    }

    try {
      await page.setViewportSize(initial === 'success' ? { width: 390, height: 844 } : { width: 320, height: 568 })
      if (initial === 'failure') {
        // Control the shared inbox debounce without advancing periodic reconciliation.
        await page.clock.install({ time: new Date('2026-12-12T09:00:00Z') })
        await page.clock.pauseAt(new Date('2026-12-12T09:00:01Z'))
      }
      await page.goto('/welcome/messages/501')
      await expect(dock).toBeInViewport({ ratio: 1 })
      await expect(messages).toHaveAttribute('aria-current', 'page')
      await expect(dock.getByRole('link')).toHaveCount(4)
      await expect(dock.getByRole('button', { name: 'You' })).toBeVisible()
      await aboveDock(back)

      if (initial === 'denied') {
        await expect(page.getByText('Conversation unavailable')).toBeVisible()
        await expect(log).toHaveCount(0)
        await expect(composer).toHaveCount(0)
        await expect(send).toHaveCount(0)
        await aboveDock(back)
        await back.click()
        await expect(page).toHaveURL(/messages$/)
        await expect(inbox).toBeVisible()
        await expect(messages).toHaveAttribute('aria-current', 'page')
        expect(reads).toEqual([])
        expect(stack.getTextWrites()).toEqual([])
        return
      }

      if (initial === 'delay') {
        await expect(page.locator('.open-conversation .skeleton')).not.toHaveCount(0)
        await expect(composer).toHaveCount(0)
        expect(reads).toEqual([])
        roomsRelease.resolve()
        await expect(log.locator('.skeleton')).not.toHaveCount(0)
        await expect(composer).toBeDisabled()
        await messages.click()
        await expect(page).toHaveURL(/messages$/)
        await expect(inbox).toBeVisible()
        await expect(roomLink).toContainText('1 unread message')
        holdHistory = false
        historyRelease.resolve()
        await staleHistorySettled.promise
        await expect(log).toHaveCount(0)
        expect(reads).toEqual([])
        await roomLink.click()
      }
      if (initial === 'failure') {
        await page.clock.runFor(100)
        await expect(page.getByText('Could not load conversations')).toBeVisible()
        await expect(page.getByRole('heading', { level: 1, name: 'Messages' })).toHaveCount(1)
        const retryInbox = page.getByRole('button', { name: 'Retry conversations' })
        await expect(retryInbox).toBeVisible()
        await expect(retryInbox).toBeEnabled()
        await aboveDock(retryInbox)
        expect(listRequests).toBe(1)
        listStatus = 200
        await retryInbox.click()
        await page.clock.runFor(100)
        await expect(page.getByText('Could not load message history')).toBeVisible()
        await expect(retryInbox).toHaveCount(0)
        expect(listRequests).toBe(2)
        await page.clock.resume()
        await expect(composer).toBeDisabled()
        const retry = page.getByRole('button', { name: 'Retry history' })
        await aboveDock(retry)
        await aboveDock(back)
        expect(reads).toEqual([])
        failHistory = false
        await retry.click()
      }

      await expect(page.getByRole('heading', { name: room.otherName })).toBeVisible()
      const incoming = log.getByText('Older message one')
      await expect(incoming).toBeVisible()
      await expect(composer).toBeEnabled()
      await aboveDock(composer)
      await aboveDock(send)
      await aboveDock(log)
      await composer.focus()
      await expect(composer).toBeFocused()
      await incoming.scrollIntoViewIfNeeded()
      await expect.poll(() => reads).toEqual([{ path: '/api/chat/rooms/501/read', body: { messageIds: [1] } }])
      await aboveDock(back)
      await back.click()
      await expect(page).toHaveURL(/messages$/)
      await expect(inbox).toBeVisible()
      await expect(roomLink).not.toContainText('unread message')
      await roomLink.click()
      await expect(page).toHaveURL(/messages\/501$/)
      await expect(incoming).toBeVisible()
      await expect(messages).toHaveAttribute('aria-current', 'page')
    } finally {
      roomsRelease.resolve()
      historyRelease.resolve()
    }
  })
}

test('R04 delayed image dimensions cannot shift nearby history rows', async ({ page }) => {
  await setupFullMockStack(page)
  const release = deferred<void>()
  const imageUrl = '/uploads/chat/501/u11-300.png'
  const image = { id: 300, roomId: 501, senderUserId: 11, senderName: 'Synthetic Owner', type: 'IMAGE',
    attachmentUrl: imageUrl, createdAt: '2026-11-27T08:00:00Z' }
  const text = { ...image, id: 301, type: 'TEXT', content: 'Stable neighboring row', createdAt: '2026-11-27T08:01:00Z' }
  await page.route('**/api/chat/rooms/501/messages?*', route => route.fulfill({
    json: mockMessagePage(new URL(route.request().url()), [text, image]),
  }))
  await page.route(`**${imageUrl}`, async route => {
    await release.promise
    await route.fulfill({ contentType: 'image/png', body: PORTRAIT_PNG })
  })
  try {
    await page.setViewportSize({ width: 390, height: 844 })
    await page.goto('/welcome/messages/501', { waitUntil: 'domcontentloaded' })
    const neighbor = page.getByText(text.content)
    const imageRow = page.locator('.chat-bubble-row').first()
    await expect(neighbor).toBeVisible()
    await expect(page.getByText('Live', { exact: true })).toBeVisible()
    await page.evaluate(() => document.fonts.ready)
    const before = [await imageRow.boundingBox(), await neighbor.boundingBox()]
    release.resolve()
    const attachment = page.getByAltText('Shared attachment from you')
    await expect.poll(() => attachment.evaluate((el: HTMLImageElement) => el.naturalHeight)).toBe(240)
    const after = [await imageRow.boundingBox(), await neighbor.boundingBox()]
    const maxMovement = Math.max(...after.flatMap((item, index) =>
      (['x', 'y', 'width', 'height'] as const).map(key => Math.abs(item![key] - before[index]![key]))))
    console.log(JSON.stringify({ check: 'delayed portrait', before, after, maxMovement }))
    expect(maxMovement).toBeLessThanOrEqual(1)
  } finally {
    release.resolve()
  }
})

for (const scenario of ['confirm', 'switch rooms', 'sign out'] as const) {
  test(`R02 discard safeguard handles ${scenario}`, async ({ page, browserName }, testInfo) => {
    const stack = await setupFullMockStack(page, { loseTextConfirmation: true })
    await page.route('**/api/chat/rooms', route => route.fulfill({ json: REMEDIATION_ROOMS }))
    await page.emulateMedia({ reducedMotion: 'reduce' })
    await page.goto('/welcome/messages/502')
    const rail = page.locator('.chat-room-list')
    const draft = page.getByRole('textbox', { name: 'Message text' })
    const send = page.getByRole('button', { name: 'Send', exact: true })
    await draft.fill('Separate room draft')
    await rail.getByRole('link', { name: /Nimali Fernando/ }).click()
    await expect(page.getByRole('log').getByText('Older message one')).toBeVisible()
    await draft.fill('Original unconfirmed text')
    await send.click()
    await expect(page.getByText('Message status unconfirmed.', { exact: true })).toBeVisible()
    await draft.fill('Replacement draft')
    await page.getByText('Review unconfirmed text').click()
    const status = page.getByText('Message status unconfirmed.', { exact: true })
    const original = page.locator('details').getByText('Original unconfirmed text', { exact: true })
    const trigger = page.getByRole('button', { name: 'Discard unconfirmed text', exact: true })
    const dialog = page.getByRole('dialog', { name: 'Discard unconfirmed text?' })
    const cancel = dialog.getByRole('button', { name: 'Cancel', exact: true })
    const confirm = dialog.getByRole('button', { name: 'Confirm discard' })
    await trigger.focus()
    await page.keyboard.press('Enter')
    if (process.env.DISCARD_SCREENSHOTS) {
      await page.screenshot({ path: `${process.env.DISCARD_SCREENSHOTS}/${process.env.DISCARD_STAGE}-${browserName}-${scenario.replaceAll(' ', '-')}.png` })
    }
    await expect(status).toBeVisible()
    await expect(original).toBeVisible()
    await expect(dialog).toBeVisible()
    await expect(dialog).toHaveAccessibleDescription(/may already have saved your original message.*does not delete a message from the server/i)
    await expect(cancel).toBeFocused()
    await expect(draft).toHaveValue('Replacement draft')
    const staleConfirm = await confirm.elementHandle()

    if (scenario === 'switch rooms') {
      await page.goBack()
      await expect(dialog).toHaveCount(0)
      await expect(draft).toHaveValue('Separate room draft')
      await staleConfirm!.evaluate((button: HTMLButtonElement) => button.click())
      await rail.getByRole('link', { name: /Nimali Fernando/ }).click()
      await page.getByText('Review unconfirmed text').click()
      await expect(original).toBeVisible()
      await expect(draft).toHaveValue('Replacement draft')
    } else if (scenario === 'sign out') {
      // Invoke the workspace's existing logout action while the native modal makes the background inert.
      await page.getByRole('button', { name: 'Account menu', includeHidden: true }).evaluate((button: HTMLButtonElement) => button.click())
      await page.getByRole('button', { name: 'Sign out', includeHidden: true }).evaluate((button: HTMLButtonElement) => button.click())
      await expect(page).toHaveURL(/\/welcome\/signin/)
      await expect(dialog).toHaveCount(0)
      await staleConfirm!.evaluate((button: HTMLButtonElement) => button.click())
      await expect(status).toHaveCount(0)
    } else {
      await page.keyboard.press('Enter')
      await expect(dialog).toHaveCount(0)
      await expect(trigger).toBeFocused()
      await expect(original).toBeVisible()
      await expect(draft).toHaveValue('Replacement draft')
      await trigger.press('Enter')
      await page.keyboard.press('Escape')
      await expect(dialog).toHaveCount(0)
      await expect(trigger).toBeFocused()
      await expect(original).toBeVisible()
      await expect(draft).toHaveValue('Replacement draft')
      await trigger.press('Enter')
      const completedConfirm = await confirm.elementHandle()
      await confirm.press('Enter')
      await expect(dialog).toHaveCount(0)
      await expect(status).toHaveCount(0)
      await expect(draft).toBeFocused()
      await expect(draft).toHaveValue('Replacement draft')
      await draft.fill('Original unconfirmed text')
      await send.click()
      await expect(status).toBeVisible()
      await completedConfirm!.evaluate((button: HTMLButtonElement) => button.click())
      await staleConfirm!.evaluate((button: HTMLButtonElement) => button.click())
      await expect(status).toBeVisible()
      await page.getByText('Review unconfirmed text').click()
      await expect(original).toBeVisible()
    }
    expect(stack.getTextWrites()).toEqual(scenario === 'confirm' ? [501, 501] : [501])
    await testInfo.attach('discard-scenario', { body: scenario, contentType: 'text/plain' })
  })
}

test('live unread pulse waits for its persisted message through stale inbox reads and reconnect', async ({ page }) => {
  const stack = await setupFullMockStack(page)
  await page.addInitScript(() => {
    const animate = Element.prototype.animate
    Element.prototype.animate = function (...args: Parameters<Element['animate']>) {
      const animation = animate.apply(this, args)
      if (this.matches('.chat-room-unread') && animation.effect?.getTiming().duration === 600) {
        const root = document.documentElement
        root.dataset.testUnreadPulses = String(Number(root.dataset.testUnreadPulses ?? 0) + 1)
      }
      return animation
    }
  })
  const active = { roomId: 501, otherUserId: 30, otherName: 'Nimali Fernando', unreadCount: 0,
    recentUnreadMessageIds: [] }
  const other = { roomId: 502, otherUserId: 24, otherName: 'Achini Jayawardena', unreadCount: 0,
    recentUnreadMessageIds: [] as number[], lastAt: '2026-12-10T10:15:58Z' }
  let inboxResponses = 0
  const gate = deferred<void>()
  let delayInbox = false
  await page.route('**/api/chat/rooms', async route => {
    const snapshot = [active, { ...other }]
    if (delayInbox) await gate.promise
    await route.fulfill({ json: snapshot })
    inboxResponses++
  })

  const badge = page.locator('.chat-room-item').filter({ hasText: other.otherName }).locator('.chat-room-unread')
  const pulses = () => page.locator('html').getAttribute('data-test-unread-pulses')
  const at = '2026-12-10T10:15:58.460727Z'
  try {
    await page.goto('/welcome/messages/501')
    await expect(page.getByText('Live', { exact: true })).toBeVisible()
    await expect.poll(() => stack.getWsStats().inboxSubscriptions).toContain('/topic/chat-inbox/11')
    await expect.poll(() => inboxResponses).toBeGreaterThanOrEqual(1)

    delayInbox = true
    const stale = page.waitForRequest(request => new URL(request.url()).pathname === '/api/chat/rooms')
    stack.pushServerMessage(502, 'seen in STOMP first', 11, 24, at)
    await stale
    stack.pushServerMessage(502, 'duplicate', 11, 24, at)
    delayInbox = false
    gate.resolve()
    await expect(badge).toHaveCount(0)
    expect(await pulses()).toBeNull()

    other.unreadCount = 1
    other.recentUnreadMessageIds = [12]
    await page.evaluate(() => window.dispatchEvent(new Event('focus')))
    await expect(badge).toHaveAttribute('title', '1 unread')
    expect(await pulses()).toBeNull()

    other.unreadCount = 3
    other.recentUnreadMessageIds = [13, 12, 11]
    stack.pushServerMessage(502, 'newer concurrent arrival', 13, 24, at)
    stack.pushServerMessage(502, 'earlier duplicate arrives out of order', 11, 24, at)
    await expect(badge).toHaveAttribute('title', '3 unread')
    await expect.poll(pulses).toBe('1')

    const subscribed = stack.getWsStats().subscribedDestinations.length
    stack.closeActiveWs()
    await expect.poll(() => stack.getWsStats().subscribedDestinations.length).toBeGreaterThan(subscribed)
    await expect(page.getByText('Live', { exact: true })).toBeVisible()
    stack.pushServerMessage(502, 'reconnected replay', 13, 24, at)
    const count = inboxResponses
    await expect.poll(() => inboxResponses).toBeGreaterThan(count)
    expect(await pulses()).toBe('1')
    await expect(badge).toHaveAttribute('title', '3 unread')
  } finally {
    gate.resolve()
  }
})

const pinLimitRooms = Array.from({ length: 6 }, (_, i) => ({
  roomId: 501 + i, otherUserId: 30 + i, otherName: 'Pin Student ' + (i + 1),
}))

test('Messages limits pins to four, preserves the current shortcut, and saves a replacement', async ({ page }) => {
  await setupFullMockStack(page)
  await page.route('**/api/chat/rooms', route => route.fulfill({ json: pinLimitRooms }))
  await page.goto('/welcome/messages/501')
  const rail = page.locator('.chat-room-list')
  const quick = page.getByRole('region', { name: 'Current and pinned conversations' })
  const pin = page.getByRole('button', { name: 'Pin chat', exact: true })
  const unpin = page.getByRole('button', { name: 'Unpin chat', exact: true })
  const saved = () => page.evaluate(() => JSON.parse(localStorage.getItem('unimatelk:message-pins:11') ?? 'null'))
  const openChat = (name: string) => rail.getByRole('link', { name }).click()

  for (const { otherName } of pinLimitRooms.slice(0, 4)) {
    await openChat(otherName)
    await pin.click()
    await expect(unpin).toBeVisible()
  }
  const initial = { version: 1, rooms: [501, 502, 503, 504] }
  expect(await saved()).toEqual(initial)
  await openChat('Pin Student 5')
  await expect(quick.getByRole('link').first()).toHaveAccessibleName('Pin Student 5')
  await expect(quick.getByRole('link')).toHaveCount(5)
  await pin.evaluate(control => {
    const button = control as HTMLButtonElement
    button.click()
    button.click()
  })
  await expect(page.getByRole('status').filter({
    hasText: 'You can pin up to 4 chats. Unpin a chat to pin another.',
  })).toBeVisible()
  await expect(pin).toHaveAttribute('aria-pressed', 'false')
  expect(await saved()).toEqual(initial)

  await openChat('Pin Student 2')
  await unpin.click()
  await expect(pin).toBeVisible()
  await openChat('Pin Student 5')
  // Two same-turn toggles should cancel each other even before a render.
  await pin.evaluate(control => {
    const button = control as HTMLButtonElement
    button.click()
    button.click()
  })
  expect(await saved()).toEqual({ version: 1, rooms: [501, 503, 504] })
  await pin.click()
  await expect(unpin).toBeVisible()
  await page.reload()
  await expect(unpin).toBeVisible()
  await openChat('Pin Student 6')
  await expect(quick.getByRole('link')).toHaveCount(5)
  const shortcuts = quick.getByRole('link')
  for (const [index, name] of ['Pin Student 6', 'Pin Student 1', 'Pin Student 3', 'Pin Student 4', 'Pin Student 5'].entries()) {
    await expect(shortcuts.nth(index)).toHaveAccessibleName(name)
  }
  expect(await saved()).toEqual({ version: 1, rooms: [501, 503, 504, 505] })
})

test('Messages restores only the first four valid unique pins for the signed-in account', async ({ page }) => {
  await setupFullMockStack(page)
  await page.route('**/api/chat/rooms', route => route.fulfill({ json: pinLimitRooms }))
  await page.addInitScript(() => {
    localStorage.setItem('unimatelk:message-pins:11', JSON.stringify({
      version: 1, rooms: [504, 504, '501', -1, 502, 0, 501, 503, 505, 506],
    }))
    localStorage.setItem('unimatelk:message-pins:30', JSON.stringify({ version: 1, rooms: [505] }))
  })
  await page.goto('/welcome/messages/506')
  const shortcuts = page.getByRole('region', { name: 'Current and pinned conversations' }).getByRole('link')
  await expect(shortcuts).toHaveCount(5)
  for (const [index, name] of ['Pin Student 6', 'Pin Student 4', 'Pin Student 2', 'Pin Student 1', 'Pin Student 3'].entries()) {
    await expect(shortcuts.nth(index)).toHaveAccessibleName(name)
  }
  await expect(page.getByRole('button', { name: 'Pin chat', exact: true })).toHaveAttribute('aria-pressed', 'false')
})

for (const width of [1440, 390]) {
  test(`P02 chat reuses the current inbox portrait across rooms at ${width}px`, async ({ page }) => {
    await page.setViewportSize({ width, height: 900 })
    await setupFullMockStack(page)
    const first = '/uploads/profiles/30/profile-101.png'
    const replacement = '/uploads/profiles/30/profile-102.png'
    const unavailable = '/uploads/profiles/32/profile-103.png'
    const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==', 'base64')
    let portrait = first
    await page.route('**/uploads/profiles/*/*.png', route => {
      return new URL(route.request().url()).pathname === unavailable
        ? route.fulfill({ status: 404 })
        : route.fulfill({ contentType: 'image/png', body: png })
    })
    await page.route('**/api/chat/rooms', route => route.fulfill({ json: [
      { roomId: 501, otherUserId: 30, otherName: 'Isha Perera', otherPicture: portrait },
      { roomId: 502, otherUserId: 31, otherName: 'Kavya Fernando', otherPicture: null },
      { roomId: 503, otherUserId: 32, otherName: 'Noah Silva', otherPicture: unavailable },
    ] }))
    await page.goto('/welcome/messages')
    const row = (name: string) => page.locator('.chat-room-item').filter({ hasText: name })
    const avatar = page.locator('.chat-thread-head .message-avatar')
    await expect(row('Isha Perera').locator('img')).toHaveJSProperty('naturalWidth', 1)
    await expect(row('Kavya Fernando').locator('.message-avatar')).toHaveText('KF')
    await expect(row('Noah Silva').locator('.message-avatar')).toHaveText('NS')
    await row('Isha Perera').click()
    await expect(avatar.locator('img')).toHaveAttribute('src', first)

    portrait = replacement
    await page.evaluate(() => window.dispatchEvent(new Event('focus')))
    await expect(avatar.locator('img')).toHaveAttribute('src', replacement)
    await expect(avatar.locator('img')).toHaveJSProperty('naturalWidth', 1)
    await page.reload()
    await expect(avatar.locator('img')).toHaveAttribute('src', replacement)

    if (width === 390) await page.getByRole('link', { name: 'Back to conversations' }).click()
    await expect(row('Isha Perera').locator('img')).toHaveAttribute('src', replacement)
    await row('Kavya Fernando').click()
    await expect(avatar).toHaveText('KF')
    if (width === 390) await page.getByRole('link', { name: 'Back to conversations' }).click()
    await row('Noah Silva').click()
    await expect(avatar).toHaveText('NS')
    if (width === 390) await page.getByRole('link', { name: 'Back to conversations' }).click()
    await row('Isha Perera').click()
    await expect(avatar.locator('img')).toHaveAttribute('src', replacement)
  })
}

test('P07 narrow glass header and five full dock labels keep separate touch targets', async ({ page }) => {
  await setupFullMockStack(page)
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await page.setViewportSize({ width: 320, height: 568 })
  await page.goto('/welcome/messages/501')
  const dock = page.getByRole('navigation', { name: 'Application navigation' })
  await expect(dock.getByRole('link')).toHaveText(['Home', 'Discover', 'Connections', 'Messages'])
  await expect(dock.getByRole('button', { name: 'You' })).toBeVisible()
  for (const width of [320, 360, 390, 430, 768]) {
    await page.setViewportSize({ width, height: 800 })
    await page.evaluate(() => document.fonts.ready)
    const header = page.locator('.flow-header')
    expect((await header.boundingBox())!.x).toBeGreaterThan(0)
    expect(await header.evaluate(el => parseFloat(getComputedStyle(el, '::before').borderRadius))).toBeGreaterThan(24)
    const labels = dock.locator(':is(a, button) > span:last-child')
    let right = 0
    for (const label of await labels.all()) {
      const box = (await label.boundingBox())!
      expect(box.x - right).toBeGreaterThanOrEqual(6)
      right = box.x + box.width
      const target = (await label.locator('..').boundingBox())!
      expect(Math.min(target.width, target.height)).toBeGreaterThanOrEqual(44)
    }
    const active = (await dock.locator('[aria-current]').boundingBox())!
    const indicator = (await dock.locator('.flow-nav-indicator').boundingBox())!
    expect(Math.abs(indicator.x - active.x)).toBeLessThan(1)
    expect(Math.abs(indicator.width - active.width)).toBeLessThan(1)
  }
})

for (const [width, height, visible, offset] of [[320, 568, 246, 61], [390, 844, 432, 0], [844, 390, 191, 24]] as const) {
  test(`P07 message viewport follows keyboard resize and pan at ${width}px`, async ({ page }) => {
    await setupFullMockStack(page)
    await page.setViewportSize({ width, height })
    await page.goto('/welcome/messages/501')
    const input = page.getByLabel('Message text')
    const dock = page.locator('.flow-nav')
    await expect(page.getByText('Live', { exact: true })).toBeVisible()
    if (width === 844) {
      await page.getByRole('log').getByRole('button', { name: 'Message actions' }).first().click()
      await page.getByRole('dialog').getByRole('button', { name: 'Reply', exact: true }).click()
      await expect(input).toBeFocused()
    }
    await input.fill('Keep my draft')
    await page.evaluate(h => {
      const viewport = window.visualViewport!
      Object.defineProperty(viewport, 'height', { configurable: true, value: h })
      viewport.dispatchEvent(new Event('resize'))
    }, visible)
    await expect(dock).toBeHidden()
    await page.evaluate(y => {
      const viewport = window.visualViewport!
      Object.defineProperty(viewport, 'offsetTop', { configurable: true, value: y })
      viewport.dispatchEvent(new Event('scroll'))
    }, offset)
    const log = (await page.getByRole('log').boundingBox())!
    const composer = (await page.locator('.chat-composer-row').boundingBox())!
    expect(log.y).toBeGreaterThanOrEqual(offset)
    expect(log.height).toBeGreaterThan(55)
    expect(log.y + log.height).toBeLessThanOrEqual(composer.y)
    const gap = offset + visible - composer.y - composer.height
    expect(gap).toBeGreaterThanOrEqual(0)
    expect(gap).toBeLessThan(20)
    if (width === 844) {
      const reply = (await page.locator('.chat-draft-quote').boundingBox())!
      expect(reply.x + reply.width).toBeLessThanOrEqual(composer.x)
      expect(reply.y + reply.height).toBeLessThanOrEqual(offset + visible)
    }
    await expect(input).toBeFocused()
    await expect(input).toHaveValue('Keep my draft')
    await page.evaluate(() => {
      const viewport = window.visualViewport!
      Reflect.deleteProperty(viewport, 'height')
      Reflect.deleteProperty(viewport, 'offsetTop')
      viewport.dispatchEvent(new Event('resize'))
    })
    await expect(dock).toBeInViewport({ ratio: 1 })
    await page.getByRole('link', { name: 'Back to conversations' }).click()
    await expect(page.locator('.chat-sidebar')).toBeVisible()
    expect(await page.locator('.flow-shell').evaluate(el => el.style.getPropertyValue('--message-viewport'))).toBe('')
  })
}
