import { expect, test, type Page } from '@playwright/test'
import { deferred } from './deferred.ts'

const grant = 'A'.repeat(43)
const confirmation = '**/api/auth/verification/confirm'
const documentPath = '/welcome/verify-email'
const emailLink = `${documentPath}#token=${grant}`
const passwordAtLimit = '😀'.repeat(18)

async function mockSession(page: Page, state: 'anonymous' | 'authenticated' | 'restricted' | 'verification_required' = 'anonymous') {
  await page.route('**/api/auth/session', route => route.fulfill({ json: { state } }))
  await page.route('**/api/csrf', route => route.fulfill({ json: { headerName: 'X-XSRF-TOKEN', token: 'synthetic-csrf' } }))
}

async function fillEnrollment(page: Page, password = 'synthetic password', confirmation = password) {
  await page.getByLabel('Full name', { exact: true }).fill('Synthetic Student')
  await page.getByLabel('Password', { exact: true }).fill(password)
  await page.getByLabel('Confirm password', { exact: true }).fill(confirmation)
}

test('email-only registration validates the mailbox and supports neutral resend after correction', async ({ page }) => {
  await page.clock.install()
  await mockSession(page)
  const signup: unknown[] = []
  const resend: unknown[] = []
  const firstRequest = deferred<void>()
  const release = deferred<void>()
  await page.route('**/api/auth/signup', async route => {
    signup.push(route.request().postDataJSON())
    expect(route.request().headers()['x-xsrf-token']).toBe('synthetic-csrf')
    if (signup.length === 1) {
      firstRequest.resolve()
      await release.promise
    }
    await route.fulfill({ status: 202, json: { ok: true } })
  })
  await page.route('**/api/auth/verification/resend', route => {
    resend.push(route.request().postDataJSON())
    return route.fulfill(resend.length === 1 ? { status: 429 } : { status: 202, json: { ok: true } })
  })

  await page.goto('/welcome/register')
  const address = page.getByRole('textbox', { name: 'Email' })
  const submit = page.getByRole('button', { name: 'Continue with email' })
  await expect(page.getByLabel('Password', { exact: true })).toHaveCount(0)
  await expect(page.getByRole('link', { name: 'Continue with Google' })).toHaveCount(0)
  await address.fill('first..student@example.invalid')
  await submit.click()
  await expect(page.getByRole('alert')).toContainText('Enter a valid email address.')
  expect(signup).toHaveLength(0)
  try {
    await address.fill('FIRST@EXAMPLE.INVALID')
    await submit.click()
    await firstRequest.promise
    await expect(page.getByRole('button', { name: 'Requesting…' })).toBeDisabled()
    await address.press('Enter')
    expect(signup).toEqual([{ email: 'first@example.invalid' }])
  } finally {
    release.resolve()
  }
  await expect(page.getByRole('heading', { name: 'Check your inbox' })).toBeFocused()
  await expect(page.getByText('first@example.invalid')).toBeVisible()
  const resendButton = page.getByRole('button', { name: 'Resend verification link' })
  await expect(resendButton).toBeDisabled()
  await page.getByRole('button', { name: 'Change email address' }).click()
  await expect(address).toHaveValue('first@example.invalid')
  await address.fill('second@example.invalid')
  await submit.click()
  await expect(page.getByText('second@example.invalid')).toBeVisible()
  await page.clock.fastForward(60_100)
  await resendButton.click()
  await expect(page.getByRole('alert')).toContainText('Too many requests')
  await resendButton.click()
  await expect(page.getByText('If another link is available')).toBeVisible()
  expect(signup).toEqual([{ email: 'first@example.invalid' }, { email: 'second@example.invalid' }])
  expect(resend).toEqual([{ email: 'second@example.invalid' }, { email: 'second@example.invalid' }])
})

test('registration retries a failed mode check and a failed signup request', async ({ page }) => {
  await page.route('**/api/auth/session', route => route.fulfill({ status: 503 }))
  await page.goto('/welcome/register')
  await expect(page.getByRole('alert')).toContainText('Registration is unavailable')
  await expect(page.getByRole('textbox', { name: 'Email' })).toHaveCount(0)
  await mockSession(page)
  await page.getByRole('button', { name: 'Try again' }).click()
  await page.route('**/api/auth/signup', route => route.fulfill({ status: 202, json: { ok: true } }))
  await page.route('**/api/auth/signup', route => route.abort(), { times: 1 })
  const address = page.getByRole('textbox', { name: 'Email' })
  await address.fill('student@example.invalid')
  await page.getByRole('button', { name: 'Continue with email' }).click()
  await expect(page.getByRole('alert')).toContainText('Couldn’t request a verification link')
  await expect(address).toHaveValue('student@example.invalid')
  await page.getByRole('button', { name: 'Continue with email' }).click()
  await expect(page.getByRole('heading', { name: 'Check your inbox' })).toBeVisible()
})

test('the isolated document scrubs before theme or app startup and submits the credential grant exactly once', async ({ page, context }) => {
  await mockSession(page)
  const releaseTheme = deferred<void>()
  const startedTheme = deferred<void>()
  const releaseConfirm = deferred<void>()
  const startedConfirm = deferred<void>()
  const tokenRequests: { method: string; path: string }[] = []
  const externalRequests: string[] = []
  const origin = new URL(test.info().project.use.baseURL!).origin
  page.on('request', request => {
    const url = new URL(request.url())
    if (url.origin !== origin) externalRequests.push(url.origin)
    expect(request.url().includes(grant)).toBe(false)
    expect(Object.values(request.headers()).some(value => value.includes(grant))).toBe(false)
    if (request.postData()?.includes(grant)) tokenRequests.push({ method: request.method(), path: url.pathname })
  })
  await page.route('**/theme-init.js', async route => {
    startedTheme.resolve()
    await releaseTheme.promise
    await route.continue()
  }, { times: 1 })
  await page.route(confirmation, async route => {
    expect(route.request().postDataJSON()).toEqual({ token: grant, name: 'Synthetic Student', password: passwordAtLimit })
    expect(route.request().headers()['x-xsrf-token']).toBe('synthetic-csrf')
    startedConfirm.resolve()
    await releaseConfirm.promise
    await route.fulfill({ status: 204 })
  })

  const response = await page.goto(emailLink, { waitUntil: 'commit' })
  expect(response?.headers()['cache-control']).toBe('no-store')
  expect(response?.headers()['referrer-policy']).toBe('no-referrer')
  expect(response?.headers()['content-security-policy']).toMatch(/script-src 'self' 'sha256-[^']+';/)
  try {
    await startedTheme.promise
    await expect.poll(() => page.evaluate(() => location.hash)).toBe('')
    expect(tokenRequests).toHaveLength(0)
  } finally {
    releaseTheme.resolve()
  }

  const heading = page.getByRole('heading', { name: 'Finish creating your account' })
  const password = page.getByLabel('Password', { exact: true })
  await expect(password).toHaveAccessibleDescription('Use at least 8 characters. Choose a strong, unique password.')
  await expect(heading).toBeFocused()
  await expect(heading).toHaveCSS('outline-style', 'none')
  await page.keyboard.press('Tab')
  await expect(page.getByLabel('Full name', { exact: true })).toBeFocused()
  await page.keyboard.press('Tab')
  await expect(password).toBeFocused()
  await page.keyboard.press('Tab')
  const showPassword = page.getByRole('button', { name: 'Show password', exact: true })
  await expect(showPassword).toBeFocused()
  await expect(showPassword).toHaveCSS('outline-style', 'solid')

  const tooLong = passwordAtLimit + 'a'
  await fillEnrollment(page, tooLong, 'different')
  const submit = page.getByRole('button', { name: 'Verify email and create account' })
  await submit.click()
  await expect(password).toHaveAccessibleDescription(/Your password is too long\. Please use a shorter password\./)
  await expect(password).toHaveValue(tooLong)
  await expect(page.getByText('Passwords do not match.')).toBeVisible()
  expect(tokenRequests).toHaveLength(0)
  await fillEnrollment(page, passwordAtLimit)
  await showPassword.press('Enter')
  await expect(password).toHaveAttribute('type', 'text')
  await page.getByRole('button', { name: 'Hide password', exact: true }).press('Enter')
  await expect(password).toHaveAttribute('type', 'password')
  try {
    await submit.press('Enter')
    await startedConfirm.promise
    await expect(page.getByRole('button', { name: 'Verifying…' })).toBeDisabled()
    await password.press('Enter')
    await expect(page.getByRole('heading', { name: 'Email verified' })).toHaveCount(0)
  } finally {
    releaseConfirm.resolve()
  }
  await expect(page.getByRole('heading', { name: 'Email verified' })).toBeFocused()
  await expect(page.locator('.coastal-check')).toHaveCSS('position', 'absolute')
  await expect(password).toHaveCount(0)
  expect(tokenRequests).toEqual([{ method: 'POST', path: '/api/auth/verification/confirm' }])
  expect(externalRequests).toEqual([])
  expect(JSON.stringify(await context.storageState({ indexedDB: true }))).not.toContain(grant)
  expect(await page.evaluate(() => JSON.stringify(sessionStorage))).not.toContain(grant)
  await page.getByRole('link', { name: 'Continue to sign in' }).click()
  await expect(page).toHaveURL(/\/welcome\/signin\?next=%2Fonboarding&verified=1$/)
  await expect(page.getByRole('heading', { name: 'Sign in to UniMateLK' })).toBeVisible()
  expect(tokenRequests).toHaveLength(1)
})

test('refresh and malformed links have the same outcome without a token request', async ({ page }) => {
  let posts = 0
  await mockSession(page)
  await page.route(confirmation, route => { posts++; return route.fulfill({ status: 400 }) })
  await page.goto(emailLink)
  await expect(page.getByLabel('Full name')).toBeVisible()
  await page.reload()
  await expect(page.getByRole('heading', { name: 'Verification link unavailable' })).toBeVisible()
  await page.goto(`${documentPath}#token=malformed`)
  await expect(page).toHaveURL(new RegExp(`${documentPath}$`))
  await expect(page.getByRole('heading', { name: 'Verification link unavailable' })).toBeVisible()
  expect(posts).toBe(0)
})

test('server rejection uses the neutral link outcome after a retryable failure', async ({ page }) => {
  await mockSession(page)
  await page.route(confirmation, route => route.fulfill({ status: 400, json: { message: 'Private echo' } }))
  await page.route(confirmation, route => route.fulfill({ status: 429 }), { times: 1 })
  await page.route(confirmation, route => route.abort(), { times: 1 })
  await page.goto(emailLink)
  await fillEnrollment(page)
  const submit = page.getByRole('button', { name: 'Verify email and create account' })
  await submit.click()
  await expect(page.getByRole('alert')).toContainText('Couldn’t complete verification')
  await submit.click()
  await expect(page.getByRole('alert')).toContainText('Too many attempts')
  await submit.click()
  await expect(page.getByRole('heading', { name: 'Verification link unavailable' })).toBeVisible()
  await expect(page.getByText('Private echo')).toHaveCount(0)
})

for (const state of ['authenticated', 'restricted', 'verification_required'] as const) {
  test(`a ${state} session must explicitly sign out before enrollment`, async ({ page }) => {
    let signouts = 0
    await mockSession(page, state)
    await page.route('**/logout', async route => {
      signouts++
      expect(route.request().headers()['x-xsrf-token']).toBe('synthetic-csrf')
      await mockSession(page)
      await route.fulfill({ status: 200 })
    })
    await page.goto(emailLink)
    const signOut = page.getByRole('button', { name: 'Sign out and continue' })
    await expect(signOut).toBeVisible()
    expect(signouts).toBe(0)
    await expect(page.getByLabel('Full name')).toHaveCount(0)
    await signOut.click()
    await expect(page.getByLabel('Full name')).toBeVisible()
    expect(signouts).toBe(1)
  })
}

test('migration fallback removes its fragment and makes no identity or migration requests', async ({ page }) => {
  const calls: string[] = []
  page.on('request', request => {
    if (new URL(request.url()).pathname.startsWith('/api/')) calls.push(request.method())
  })
  const response = await page.goto(`/welcome/migrate-account/#token=${grant}`)
  expect(response?.headers()['cache-control']).toBe('no-store')
  expect(response?.headers()['referrer-policy']).toBe('no-referrer')
  await expect(page).toHaveURL(/\/welcome\/migrate-account\/$/)
  await expect(page.getByRole('heading', { name: 'Account migration unavailable' })).toBeVisible()
  await page.getByRole('link', { name: 'Back to sign in' }).click()
  await expect(page).toHaveURL(/\/welcome\/signin$/)
  expect(calls.every(method => method === 'GET')).toBe(true)
})
