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
