import { fileURLToPath } from 'node:url'
import { expect, test, type Page } from '@playwright/test'

const legacyAssets = new URL('../../src/main/resources/static/', import.meta.url)
const validLink = '/welcome/verify-email#token=' + 'A'.repeat(43)
const json = 'application/json'
const anonymous = '{"state":"anonymous"}'

type SessionReply = { status: number; contentType?: string; body?: string } | 'offline'

async function sessionReply(page: Page, reply: SessionReply) {
  await page.route('**/api/auth/session', route =>
    reply === 'offline' ? route.abort('internetdisconnected') : route.fulfill(reply))
}

async function legacyEntry(page: Page) {
  for (const [file, contentType] of [
    ['index.html', 'text/html'],
    ['js/auth.js', 'text/javascript'],
    ['js/api.js', 'text/javascript'],
  ]) {
    await page.route('**/' + file, route => route.fulfill({
      path: fileURLToPath(new URL(file!, legacyAssets)),
      contentType,
    }))
  }
  await page.route('**/api/csrf', route => route.fulfill({
    json: { headerName: 'X-XSRF-TOKEN', token: 'synthetic-csrf' },
  }))
}

async function submitLegacySignup(page: Page) {
  await page.locator('#signupForm').evaluate((form: HTMLFormElement) => {
    form.querySelector<HTMLInputElement>('#signupName')!.value = 'Synthetic Student'
    form.querySelector<HTMLInputElement>('#signupEmail')!.value = 'student@example.invalid'
    form.querySelector<HTMLInputElement>('#signupPassword')!.value = 'synthetic password'
    form.requestSubmit()
  })
}

test.beforeEach(async ({ page }) => {
  await page.route('**/api/me', route => route.fulfill({ status: 401 }))
  await legacyEntry(page)
})

const rejected = [
  ['HTTP 201', { status: 201, contentType: json, body: anonymous }],
  ['text/plain', { status: 200, contentType: 'text/plain', body: anonymous }],
  ['missing media type', { status: 200, body: anonymous }],
  ['invalid JSON media-type parameter', { status: 200, contentType: 'application/json; charset', body: anonymous }],
  ['malformed JSON', { status: 200, contentType: json, body: '{"state":' }],
  ['JSON null', { status: 200, contentType: json, body: 'null' }],
  ['JSON array', { status: 200, contentType: json, body: '[{"state":"anonymous"}]' }],
  ['missing state', { status: 200, contentType: json, body: '{}' }],
  ['state of the wrong type', { status: 200, contentType: json, body: '{"state":false}' }],
  ['non-contract fields', { status: 200, contentType: json, body: '{"state":"anonymous","email":"student@example.invalid"}' }],
  ['unknown state', { status: 200, contentType: json, body: '{"state":"pending"}' }],
  ['empty body', { status: 200, contentType: json, body: '' }],
  ['HTTP 204', { status: 204 }],
  ['server failure', { status: 503, contentType: json, body: anonymous }],
  ['network failure', 'offline'],
] as const satisfies readonly (readonly [string, SessionReply])[]

for (const [label, reply] of rejected) {
  test(`session discovery rejects ${label} in React and legacy auth`, async ({ page }) => {
    const writes: string[] = []
    await page.route(/\/api\/auth\/(?:signup|verification\/confirm)$/, route => {
      writes.push(route.request().method())
      return route.fulfill({ status: 500 })
    })
    await sessionReply(page, reply)

    await page.goto('/welcome/register')
    await expect(page.getByRole('alert')).toContainText('Registration is unavailable right now.')
    await expect(page.locator('form')).toHaveCount(0)

    await page.goto(validLink)
    await expect(page.getByRole('button', { name: 'Try again' })).toBeVisible()
    await expect(page.locator('form')).toHaveCount(0)

    const legacyFallback = page.waitForResponse('**/api/me')
    await page.goto('/index.html')
    await legacyFallback
    await submitLegacySignup(page)
    await expect(page.locator('#toast')).toContainText('Registration is unavailable right now. Please try again.')
    await expect(page).toHaveURL(/\/index\.html$/)
    expect(writes).toEqual([])
  })
}

for (const state of ['anonymous', 'verification_required', 'restricted', 'authenticated'] as const) {
  test(`HTTP 200 JSON accepts ${state} in React and legacy auth`, async ({ page }) => {
    await sessionReply(page, {
      status: 200,
      contentType: state === 'anonymous' ? json : 'Application/JSON; charset=UTF-8; profile="session; v=1"',
      body: JSON.stringify({ state }),
    })

    await page.goto('/welcome/register')
    await expect(page.getByRole('button', { name: 'Continue with email' })).toBeVisible()
    await expect(page.getByLabel('Password', { exact: true })).toHaveCount(0)

    await page.goto(validLink)
    if (state === 'anonymous') await expect(page.getByLabel('Full name', { exact: true })).toBeVisible()
    else await expect(page.getByRole('button', { name: 'Sign out and continue' })).toBeVisible()

    await page.goto('/index.html')
    await expect(page).toHaveURL(/\/welcome\/signin$/)
  })
}

for (const status of [401, 404]) {
  test(`HTTP ${status} preserves compatibility registration in React and legacy auth`, async ({ page }) => {
    await sessionReply(page, { status })
    await page.goto('/welcome/register')
    await expect(page.getByRole('button', { name: 'Create account' })).toBeVisible()
    await expect(page.getByLabel('Password', { exact: true })).toBeVisible()

    await page.goto(validLink)
    await expect(page.getByRole('alert')).toContainText('Email verification is unavailable on this server.')
    await expect(page.locator('form')).toHaveCount(0)

    await page.route('**/profile.html', route => route.fulfill({ contentType: 'text/html', body: '<title>Profile fixture</title>' }))
    await page.route('**/api/auth/signup', route => {
      expect(route.request().postDataJSON()).toEqual({
        name: 'Synthetic Student', email: 'student@example.invalid', password: 'synthetic password',
      })
      expect(route.request().headers()['x-xsrf-token']).toBe('synthetic-csrf')
      return route.fulfill({ json: { ok: true } })
    })
    await page.goto('/index.html')
    await submitLegacySignup(page)
    await expect(page).toHaveURL(/\/profile\.html$/)
  })
}
