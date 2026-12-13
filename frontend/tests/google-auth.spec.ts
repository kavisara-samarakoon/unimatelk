import { join } from 'node:path'
import { expect, test, type Page } from '@playwright/test'

const availability = '**/api/auth/google-availability'
const user = {
  authenticated: true, userId: 41, id: 41, name: 'Synthetic Google student',
  email: 'synthetic@example.invalid', picture: null, role: 'STUDENT', status: 'ACTIVE', approvedAdmin: false,
}

async function mockApp(page: Page, options: { available?: boolean; signedIn?: boolean; complete?: boolean } = {}) {
  let signedIn = options.signedIn ?? false
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname
    switch (path) {
      case '/api/auth/session':
        return route.fulfill({ json: { state: signedIn ? 'authenticated' : 'anonymous' } })
      case '/api/auth/google-availability':
        return route.fulfill({ json: { enabled: options.available ?? true } })
      case '/api/auth/recovery-availability':
        return route.fulfill({ json: { enabled: false } })
      case '/api/csrf':
        return route.fulfill({ json: { headerName: 'X-XSRF-TOKEN', token: 'synthetic-csrf' } })
      case '/api/me':
        return signedIn ? route.fulfill({ json: user }) : route.fulfill({ status: 401 })
      case '/api/my/profile':
        return route.fulfill({ json: options.complete
          ? { campus: 'Synthetic campus', degree: 'Synthetic degree', gender: 'FEMALE' } : {} })
      case '/api/my/prefs':
        return route.fulfill({ json: {} })
      default:
        return route.fulfill({ json: [] })
    }
  })
  await page.route('**/logout', route => {
    signedIn = false
    return route.fulfill({ status: 200 })
  })
}

test('enforcing entry forms show Google only when availability is confirmed', async ({ page }) => {
  await mockApp(page)
  await page.goto('/welcome/signin?next=%2Fprofile')
  const google = page.getByRole('link', { name: 'Continue with Google' })
  await expect(google).toHaveAttribute('href', '/oauth2/authorization/google?next=%2Fprofile')
  await page.goto('/welcome/register')
  await expect(google).toHaveAttribute('href', '/oauth2/authorization/google')
  await expect(page.getByRole('button', { name: 'Continue with email' })).toBeVisible()

  for (const json of [{ enabled: false }, { enabled: 'true' }, { enabled: true, unexpected: true }]) {
    const response = page.waitForResponse(reply => new URL(reply.url()).pathname === '/api/auth/google-availability')
    await page.route(availability, async route => {
      await route.fulfill({ json })
    }, { times: 1 })
    await page.reload()
    await response
    await expect(google).toHaveCount(0)
    await expect(page.getByRole('button', { name: 'Continue with email' })).toBeVisible()
  }
})

test('a Google session with an incomplete profile enters onboarding and can skip', async ({ page }) => {
  await mockApp(page)
  await page.route('**/oauth2/authorization/google', async route => {
    await mockApp(page, { signedIn: true })
    await route.fulfill({
      contentType: 'text/html',
      body: '<!doctype html><meta http-equiv="refresh" content="0;url=/welcome/signin?google=success">',
    })
  })
  await page.goto('/welcome/register')
  await page.getByRole('link', { name: 'Continue with Google' }).click()
  await expect(page).toHaveURL(/\/welcome\/onboarding$/)
  await page.getByRole('link', { name: 'Skip to dashboard' }).click()
  await expect(page).toHaveURL(/\/welcome\/dashboard$/)
})

test('a completed profile returns to the requested route, with an origin-safe fallback', async ({ page }) => {
  await mockApp(page, { signedIn: true, complete: true })
  await page.goto('/welcome/signin?google=success&next=%2Fprofile')
  await expect(page).toHaveURL(/\/welcome\/profile$/)
  await page.goto('/welcome/signin?google=success&next=%2F.%2F%2Foutside.example.invalid')
  await expect(page).toHaveURL(/\/welcome\/dashboard$/)
})

test('a new Google session can complete the existing onboarding form', async ({ page }) => {
  await mockApp(page, { signedIn: true })
  await page.goto('/welcome/signin?google=success')
  await expect(page).toHaveURL(/\/welcome\/onboarding$/)
  await page.getByLabel('Campus / University').fill('Synthetic campus')
  await page.getByLabel('Degree / Programme').fill('Synthetic degree')
  await page.getByLabel('Gender', { exact: true }).selectOption('FEMALE')
  await page.getByRole('button', { name: 'Continue', exact: true }).click()
  const save = page.waitForRequest(request => request.method() === 'PUT' &&
    new URL(request.url()).pathname === '/api/my/profile')
  await page.getByRole('button', { name: 'Save and continue' }).click()
  expect((await save).postDataJSON()).toMatchObject({ campus: 'Synthetic campus', degree: 'Synthetic degree', gender: 'FEMALE' })
  await expect(page).toHaveURL(/\/welcome\/dashboard$/)
})

test('Google account conflicts require explicit sign-out', async ({ page }) => {
  await mockApp(page, { signedIn: true })
  await page.goto('/welcome/signin?google=conflict')
  await expect(page.getByRole('button', { name: 'Sign in', exact: true })).toBeDisabled()
  await expect(page.getByRole('link', { name: 'Continue with Google' })).toHaveCount(0)
  const logout = page.waitForRequest(request => new URL(request.url()).pathname === '/logout')
  await page.getByRole('button', { name: 'Sign out' }).click()
  expect((await logout).method()).toBe('POST')
  await expect(page).toHaveURL(/\/welcome\/signin$/)
  await expect(page.getByRole('link', { name: 'Continue with Google' })).toBeVisible()
})

const sizes = [
  { name: 'desktop', width: 1440, height: 1000 },
  { name: 'mobile', width: 390, height: 844 },
]

for (const { name, width, height } of sizes) {
  test.describe(name, () => {
    test.use({ viewport: { width, height }, isMobile: name === 'mobile', hasTouch: name === 'mobile' })
    for (const theme of ['light', 'dark'] as const) {
      test(`Google controls and feedback in ${theme} mode`, async ({ page }) => {
        await mockApp(page)
        const output = process.env.AUTH_E_VISUAL_OUTPUT

        async function visit(path: string, screenshot: string, verify: () => Promise<void>) {
          await page.goto(path)
          if (await page.locator('html').getAttribute('data-theme') !== theme) {
            await page.getByRole('button', { name: `Switch to ${theme} theme` }).click()
          }
          await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
          await verify()
          expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(width)
          if (output) await page.screenshot({ path: join(output, `${name}-${theme}-${screenshot}.png`),
            fullPage: true, animations: 'disabled' })
        }

        const google = page.getByRole('link', { name: 'Continue with Google', exact: true })
        for (const entry of ['signin', 'register']) {
          await visit(`/welcome/${entry}`, entry, async () => {
            await expect(google).toBeVisible()
            await expect(google.locator('img')).toHaveAttribute('alt', '')
            if (name === 'desktop') {
              await page.getByRole('textbox', { name: 'Email', exact: true }).focus()
              for (let step = 0; step < 8; step++) {
                if (await google.evaluate(link => document.activeElement === link)) break
                await page.keyboard.press('Tab')
              }
              await expect(google).toBeFocused()
              expect(await google.evaluate(link => link.matches(':focus-visible'))).toBe(true)
            }
          })
        }
        for (const [outcome, message] of [
          ['cancelled', 'Google sign-in was cancelled'],
          ['failed', 'Google sign-in could not be completed'],
          ['existing', 'use your existing sign-in method'],
          ['mailbox', 'Create an account with email and follow the verification link'],
        ]) {
          await visit(`/welcome/signin?google=${outcome}`, outcome!, async () => {
            await expect(page.getByRole('alert')).toContainText(message!)
            await expect(google).toBeVisible()
          })
        }
        await mockApp(page, { available: false })
        await visit('/welcome/signin?google=unavailable', 'unavailable', async () => {
          await expect(page.getByRole('alert')).toContainText('Google sign-in is unavailable')
          await expect(google).toHaveCount(0)
        })
      })
    }
  })
}
