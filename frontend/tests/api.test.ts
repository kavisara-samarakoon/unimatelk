import { deferred } from './deferred.ts'
import assert from 'node:assert/strict'
import test from 'node:test'
import {
  ApiError,
  buildQuery,
  checkPasswordPolicy,
  countConfiguredPreferences,
  createApiClient,
  isProfileOnboardingComplete,
  isSafeProfileUrl,
} from '../src/lib/api.ts'
import { computeReconnectDelay, mergeChatMessages } from '../src/lib/chatStomp.ts'
import { safeAvatarUrl, safeChatAttachmentUrl } from '../src/lib/media.ts'

function scenario(status = 200) {
  const seen: { path: string; options?: RequestInit }[] = []
  const client = createApiClient(async (path, options) => {
    seen.push({ path: String(path), options })
    return path === '/api/csrf'
      ? Response.json({ headerName: 'X-XSRF-TOKEN', token: 'synthetic' + seen.length })
      : Response.json({ ok: status === 200 }, { status })
  })
  return { client, seen }
}

test('session changes use same-origin cookies, refresh CSRF and submit once', async () => {
  const { client, seen } = scenario()
  await client.login({ email: 'student@example.invalid', password: 'synthetic' })
  assert.deepEqual(seen.map(({ path }) => path), ['/api/csrf', '/api/auth/login', '/api/csrf'])
  assert.equal(new Headers(seen[1]?.options?.headers).get('X-XSRF-TOKEN'), 'synthetic1')
  assert.ok(seen.every(({ options }) => options?.credentials === 'same-origin'))
})

test('401 and 403 remain distinguishable and unsafe requests are never replayed', async () => {
  for (const status of [401, 403]) {
    const { client, seen } = scenario(status)
    await assert.rejects(client.mutate('/api/requests/1', 'POST'),
      (error) => error instanceof ApiError && error.status === status)
    assert.equal(seen.length, 2)
  }
})

test('account security posts once with fresh CSRF and requires an explicit 204', async () => {
  const seen: { path: string; options?: RequestInit }[] = []
  let status = 204
  const client = createApiClient(async (path, options) => {
    seen.push({ path: String(path), options })
    return path === '/api/csrf'
      ? Response.json({ headerName: 'X-XSRF-TOKEN', token: `synthetic-${seen.length}` })
      : new Response(null, { status })
  })
  const change = { currentPassword: 'Synthetic-1', newPassword: 'Synthetic-2', confirmPassword: 'Synthetic-2' }
  await client.changePassword(change)
  await client.signOutAll()
  assert.deepEqual(seen.map(({ path }) => path), ['/api/csrf', '/api/auth/change-password', '/api/csrf', '/api/auth/logout-all'])
  assert.deepEqual(JSON.parse(String(seen[1]?.options?.body)), change)
  assert.equal(seen[3]?.options?.body, undefined)
  assert.equal(new Headers(seen[1]?.options?.headers).get('X-XSRF-TOKEN'), 'synthetic-1')
  assert.equal(new Headers(seen[3]?.options?.headers).get('X-XSRF-TOKEN'), 'synthetic-3')
  assert.ok(seen.every(({ options }) => options?.credentials === 'same-origin'))
  status = 200
  await assert.rejects(client.signOutAll(), /could not be confirmed/)
  status = 422
  await assert.rejects(client.changePassword(change), (error) => error instanceof ApiError && error.status === 422)
  assert.equal(seen.length, 8)
})

test('email change confirms with fresh CSRF and private errors', async () => {
  const seen: { path: string; options?: RequestInit }[] = []
  let accepted = false
  const client = createApiClient(async (path, options) => {
    seen.push({ path: String(path), options })
    if (path === '/api/csrf') return Response.json({ headerName: 'X-XSRF-TOKEN', token: 'synthetic' })
    return accepted ? new Response(null, { status: 204 }) : Response.json({ message: 'private response' }, { status: 422 })
  })
  const signal = new AbortController().signal
  const token = 'ec1.' + 'A'.repeat(43)
  await assert.rejects(client.confirmEmailChange(token, 'wrong-password', signal),
    (error) => error instanceof ApiError && error.status === 422 && !error.serverMessage)
  accepted = true
  await client.confirmEmailChange(token, 'current-password', signal)
  assert.deepEqual(seen.map(({ path }) => path), ['/api/csrf', '/api/auth/email-change/confirm', '/api/csrf', '/api/auth/email-change/confirm'])
  assert.deepEqual(JSON.parse(String(seen[3]?.options?.body)), { token, currentPassword: 'current-password' })
  assert.equal(new Headers(seen[3]?.options?.headers).get('X-XSRF-TOKEN'), 'synthetic')
  assert.equal(seen[3]?.options?.referrerPolicy, 'no-referrer')
  assert.equal(seen[3]?.options?.cache, 'no-store')
  assert.equal(seen[3]?.options?.signal, signal)
})

test('rejects cross-origin and normalized paths outside the API', async () => {
  const { client, seen } = scenario()
  await assert.rejects(client.read('//elsewhere.invalid/api/me'), TypeError)
  await assert.rejects(client.mutate('/api/../logout', 'POST'), TypeError)
  assert.equal(seen.length, 0)
})

test('uploads use browser-generated multipart headers and acquire fresh CSRF per mutation', async () => {
  const { client, seen } = scenario()
  const image = new FormData()
  image.append('file', new Blob(['synthetic']), 'sample.png')
  await client.mutate('/api/chat/rooms/1/image', 'POST', image)
  await client.mutate('/api/requests/1', 'POST')
  assert.equal(seen[1]?.options?.body, image)
  assert.equal(new Headers(seen[1]?.options?.headers).has('Content-Type'), false)
  assert.equal(new Headers(seen[3]?.options?.headers).get('X-XSRF-TOKEN'), 'synthetic3')
})

test('parses server message and fieldErrors into ApiError', async () => {
  const client = createApiClient(async (path) => {
    if (path === '/api/csrf') {
      return Response.json({ headerName: 'X-XSRF-TOKEN', token: 'csrf-tok' })
    }
    return Response.json(
      { message: 'Validation failed', errors: { yearOfStudy: 'must be <= 10', campus: 'too long' } },
      { status: 400 },
    )
  })
  await assert.rejects(
    client.updateMyProfile({ campus: 'Colombo', yearOfStudy: 15 }),
    (error) => error instanceof ApiError
      && error.status === 400
      && error.serverMessage === 'Validation failed'
      && error.fieldErrors?.yearOfStudy === 'must be <= 10',
  )
})

test('matchFeed encodes non-empty filter parameters and defaults page=0 size=10', async () => {
  const seen: string[] = []
  const client = createApiClient(async (path) => {
    seen.push(String(path))
    return Response.json({ items: [], page: 0, size: 10, total: 0 })
  })
  await client.matchFeed({ campus: 'Colombo', degree: 'CS', year: 2, keyword: 'quiet', page: 1, size: 12 })
  assert.equal(
    seen[0],
    '/api/matches/feed?campus=Colombo&degree=CS&year=2&keyword=quiet&page=1&size=12',
  )
  assert.equal(buildQuery({ empty: '   ', num: 3 }), '?num=3')
})

test('password policy checks UTF-8 72-byte limit and minimum 8 code points', () => {
  assert.equal(checkPasswordPolicy('short7').valid, false)
  assert.equal(checkPasswordPolicy('validpass8').valid, true)
  const overBytes = 'ස'.repeat(25) // 25 Sinhala code points = 75 UTF-8 bytes
  const res = checkPasswordPolicy(overBytes)
  assert.equal(res.valid, false)
  assert.equal(res.codePoints, 25)
  assert.equal(res.utf8Bytes, 75)
})

test('profile completion, preference counting, and safe URL checks enforce backend rules', () => {
  assert.equal(isProfileOnboardingComplete({ userId: 1, name: 'A', campus: '', degree: 'CS', gender: 'ANY' }), false)
  assert.equal(isProfileOnboardingComplete({ userId: 1, name: 'A', campus: 'Colombo', degree: 'CS', gender: 'FEMALE' }), true)
  assert.equal(countConfiguredPreferences({
    sleepSchedule: 3, cleanliness: null, noiseTolerance: 4, guests: null,
    smokingOk: false, drinkingOk: null, introvert: 2,
  }), 4)
  assert.equal(isSafeProfileUrl('https://facebook.com/unimate'), true)
  assert.equal(isSafeProfileUrl('javascript:alert(1)'), false)
  assert.equal(isSafeProfileUrl('DATA:text/html,hi'), false)
})

test('safeChatAttachmentUrl and safeAvatarUrl enforce strict origin and media path contracts', () => {
  const origin = 'https://chat.example.invalid'
  assert.equal(safeChatAttachmentUrl('/uploads/chat/1/u11-123.png', origin), '/uploads/chat/1/u11-123.png')
  assert.equal(safeChatAttachmentUrl('https://chat.example.invalid/uploads/chat/1/u11-12345678-abcd-abcd-abcd-123456789abc.webp', origin),
    '/uploads/chat/1/u11-12345678-abcd-abcd-abcd-123456789abc.webp')
  assert.equal(safeChatAttachmentUrl('/uploads/chat/0/u11-123.png', origin), null)
  assert.equal(safeChatAttachmentUrl('/uploads/chat/9223372036854775808/u11-123.png', origin), null)
  assert.equal(safeChatAttachmentUrl('/uploads/chat/1/u11-123.svg', origin), null)
  assert.equal(safeChatAttachmentUrl('/uploads/chat/1/%7511-123.png', origin), null)
  assert.equal(safeChatAttachmentUrl('/uploads/chat/1/u11-123.png?x=1', origin), null)
  assert.equal(safeChatAttachmentUrl('https://elsewhere.invalid/uploads/chat/1/u11-123.png', origin), null)
  assert.equal(safeAvatarUrl('https://lh3.googleusercontent.com/avatar.jpg', origin), 'https://lh3.googleusercontent.com/avatar.jpg')
  assert.equal(safeAvatarUrl('http://elsewhere.invalid/avatar.jpg', origin), null)
  assert.equal(safeAvatarUrl('/uploads/profiles/11/profile-123.jpg', origin), '/uploads/profiles/11/profile-123.jpg')
})

test('mergeChatMessages deduplicates by ID and orders chronologically', () => {
  const m1 = { id: 2, roomId: 5, senderUserId: 11, senderName: 'A', type: 'TEXT', content: 'second', createdAt: '2026-11-28T00:00:02Z' }
  const m2 = { id: 1, roomId: 5, senderUserId: 12, senderName: 'B', type: 'TEXT', content: 'first', createdAt: '2026-11-28T00:00:01Z' }
  const dup = { id: 2, roomId: 5, senderUserId: 11, senderName: 'A', type: 'TEXT', content: 'second', createdAt: '2026-11-28T00:00:02Z' }
  const merged = mergeChatMessages([m1], [m2, dup])
  assert.deepEqual(merged.map((m) => m.id), [1, 2])
  assert.equal(computeReconnectDelay(1), 1500)
  assert.equal(computeReconnectDelay(3), 6000)
})

test('F01 live and persisted copies keep the same order across a rounded second', () => {
  const saved = { id: 5, roomId: 1, senderUserId: 12, senderName: 'Peer', type: 'TEXT', createdAt: '2026-12-12T09:00:01Z' }
  const live = { ...saved, id: 6, createdAt: '2026-12-12T09:00:00.830Z' }
  const earlier = { ...saved, id: 4, createdAt: '2026-12-12T09:00:00.710Z' }
  const merged = mergeChatMessages([saved], [live, earlier])
  assert.deepEqual(merged.map(m => m.id), [4, 5, 6])
  assert.deepEqual(mergeChatMessages(merged, [{ ...saved, id: 6 }]).map(m => m.id), [4, 5, 6])
})

test('request, safety, and admin API client helpers encode CSRF and payloads accurately', async () => {
  const calls: { path: string; method?: string; body?: string }[] = []
  const client = createApiClient(async (path, options) => {
    calls.push({
      path: String(path),
      method: options?.method,
      body: typeof options?.body === 'string' ? options.body : undefined,
    })
    if (path === '/api/csrf') return Response.json({ headerName: 'X-XSRF-TOKEN', token: 'tok' })
    return Response.json({ ok: true })
  })
  await client.sendMatchRequest(18, 'ROOMMATE')
  await client.sendMatchRequest(19, 'SOCIAL')
  await client.acceptMatchRequest(44)
  await client.cancelMatchRequest(45)
  await client.reportUser(19, { reason: 'Harassment', details: 'Repeated spam' })
  await client.adminUpdateUserStatus(19, 'TEMP_BLOCKED')
  const writes = calls.filter((c) => c.path !== '/api/csrf')
  assert.deepEqual(
    writes.map((w) => [w.method, w.path]),
    [
      ['POST', '/api/requests/18'],
      ['POST', '/api/requests/19'],
      ['POST', '/api/requests/44/accept'],
      ['DELETE', '/api/requests/45'],
      ['POST', '/api/safety/report/19'],
      ['PATCH', '/api/admin/users/19/status'],
    ],
  )
  assert.deepEqual(JSON.parse(writes[0]?.body ?? '{}'), { purpose: 'ROOMMATE' })
  assert.deepEqual(JSON.parse(writes[1]?.body ?? '{}'), { purpose: 'SOCIAL' })
  assert.equal(writes[2]?.body, undefined)
  assert.equal(JSON.parse(writes[5]?.body ?? '{}').status, 'TEMP_BLOCKED')
})

test('confirmed logout leaves fresh CSRF acquisition to the next mutation', async () => {
  const calls: string[] = []
  const submittedTokens: Array<string | null> = []
  let csrfReads = 0
  const client = createApiClient(async (path, init) => {
    calls.push(String(path))
    if (path === '/api/csrf') {
      csrfReads += 1
      return Response.json({ headerName: 'X-XSRF-TOKEN', token: 'tok-' + csrfReads })
    }
    submittedTokens.push(new Headers(init?.headers).get('X-XSRF-TOKEN'))
    return Response.json({ ok: true }, { status: 200 })
  })
  await client.logout()
  assert.deepEqual(calls, ['/api/csrf', '/logout'])

  await client.login({ email: 'next@example.invalid', password: 'synthetic' })
  await client.signup({ name: 'Synthetic', email: 'other@example.invalid', password: 'synthetic' })
  assert.deepEqual(calls.slice(2), [
    '/api/csrf', '/api/auth/login', '/api/csrf',
    '/api/csrf', '/api/auth/signup', '/api/csrf',
  ])
  assert.deepEqual(submittedTokens, ['tok-1', 'tok-2', 'tok-4'])
})

test('logout rejects a failed server response without replay', async () => {
  const failedCalls: string[] = []
  const clientFail = createApiClient(async (path) => {
    failedCalls.push(String(path))
    if (path === '/api/csrf') return Response.json({ headerName: 'X-XSRF-TOKEN', token: 'tok' })
    return Response.json({ message: 'Logout error' }, { status: 500 })
  })
  await assert.rejects(
    clientFail.logout(),
    (err) => err instanceof ApiError && err.status === 500,
  )
  assert.deepEqual(failedCalls, ['/api/csrf', '/logout'])
})

test('only the owning protected request can expire the session', async () => {
  const response = deferred<Response>()
  let generation = 1
  let invalidations = 0
  const client = createApiClient(async () => response.promise, () => {
    const owner = generation
    return { isCurrent: () => generation === owner, expire: () => { invalidations += 1 } }
  })
  const old = client.chatRooms()
  generation += 1
  response.resolve(Response.json({}, { status: 401 }))
  await assert.rejects(old, { name: 'AbortError' })
  assert.equal(invalidations, 0)
  await assert.rejects(client.currentUser(), (error) => error instanceof ApiError && error.status === 401)
  assert.equal(invalidations, 0)
  await assert.rejects(client.chatRooms(), (error) => error instanceof ApiError && error.status === 401)
  assert.equal(invalidations, 1)
})

test('a pending CSRF read cannot send an older mutation with the new session', async () => {
  const csrf = deferred<Response>()
  const sent: string[] = []
  let current = true
  const client = createApiClient(async path => {
    sent.push(String(path))
    return csrf.promise
  }, () => ({ isCurrent: () => current, expire: () => assert.fail('Unexpected expiry') }))
  const update = client.updateMyProfile({ phone: '0770000000' })
  current = false
  csrf.resolve(Response.json({ headerName: 'X-XSRF-TOKEN', token: 'fixture' }))
  await assert.rejects(update, { name: 'AbortError' })
  assert.deepEqual(sent, ['/api/csrf'])
})
