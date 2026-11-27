import assert from 'node:assert/strict'
import test from 'node:test'
import { ApiError, createApiClient } from '../src/lib/api.ts'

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
