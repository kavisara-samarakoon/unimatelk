import { expect, test } from '@playwright/test'

test.beforeEach(async ({ page }) => {
  await page.route('**/api/me', route => route.fulfill({ status: 401 }))
  await page.route('**/api/csrf', route => route.fulfill({ json: { headerName: 'X-XSRF-TOKEN', token: 'test' } }))
})

test('failed availability check can retry before exposing a recovery entry', async ({ page }) => {
  let enabled = false
  await page.route('**/api/auth/recovery-availability', route => enabled
    ? route.fulfill({ json: { enabled: true } })
    : route.abort())
  await page.goto('/welcome/signin')
  await page.getByText('Forgot password?').click()
  await expect(page.getByRole('alert')).toContainText('Couldn’t check whether recovery is available.')
  await expect(page.getByRole('link', { name: 'Request a password reset' })).toHaveCount(0)
  enabled = true
  await page.getByRole('button', { name: 'Try again' }).click()
  await page.getByRole('link', { name: 'Request a password reset' }).click()
  await expect(page.getByRole('heading', { name: 'Recover your password' })).toBeVisible()
})

test('request form retries failed transport and confirms without identifying the account', async ({ page }) => {
  await page.route('**/api/auth/recovery-availability', route => route.fulfill({ json: { enabled: true } }))
  let requests = 0
  await page.route('**/api/auth/forgot', async route => {
    ++requests
    expect(route.request().postDataJSON()).toEqual({ email: 'student@example.invalid', modern: true })
    if (requests === 1) await route.abort()
    else await route.fulfill({ status: 202 })
  })
  await page.goto('/welcome/forgot-password')
  await page.getByLabel('Email').fill('student@example.invalid')
  await page.getByRole('button', { name: 'Send reset link' }).click()
  await expect(page.getByRole('alert')).toContainText('Couldn’t submit the request.')
  await page.getByRole('button', { name: 'Send reset link' }).click()
  await expect(page.getByRole('status')).toContainText('If an eligible account exists')
  expect(requests).toBe(2)
})

test('reset removes link state, checks password confirmation and returns to sign in', async ({ page }) => {
  const syntheticToken = 'A'.repeat(43)
  await page.route('**/api/auth/recovery-availability', route => route.fulfill({ json: { enabled: true } }))
  let resets = 0
  await page.route('**/api/auth/reset', async route => {
    ++resets
    expect(route.request().postDataJSON()).toEqual({ token: syntheticToken, newPassword: 'synthetic-test' })
    await route.fulfill({ status: 204 })
  })
  const document = await page.goto(`/welcome/reset-password#token=${syntheticToken}`)
  expect(document?.headers()['referrer-policy']).toBe('no-referrer')
  expect(document?.headers()['cache-control']).toContain('no-store')
  await expect(page).toHaveURL(/\/welcome\/reset-password$/)
  await page.getByLabel('New password', { exact: true }).fill('synthetic-test')
  await page.getByLabel('Confirm password', { exact: true }).fill('mismatched-test')
  await page.getByRole('button', { name: 'Reset password' }).click()
  await expect(page.getByRole('alert')).toContainText('Passwords do not match.')
  expect(resets).toBe(0)
  await page.getByLabel('Confirm password', { exact: true }).fill('synthetic-test')
  await page.getByRole('button', { name: 'Reset password' }).click()
  await expect(page.getByRole('status')).toContainText('Password changed.')
  await page.getByRole('link', { name: 'Back to sign in' }).click()
  await expect(page).toHaveURL(/\/welcome\/signin$/)
  expect(resets).toBe(1)
})
