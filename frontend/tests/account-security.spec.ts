import { devices, expect, test, type Page } from '@playwright/test'
import { join } from 'node:path'

const browserAccount = 'account-security-browser@example.invalid'
const previewAccount = 'account-security-preview@example.invalid'
const originalPassword = 'Coastal-fixture-2026!'
const replacement = 'Coastal-replacement-2026!'

async function signIn(page: Page, email: string, password: string) {
  await page.goto(`/welcome/signin?next=${encodeURIComponent('/safety')}`)
  await page.getByLabel('Email', { exact: true }).fill(email)
  await page.getByLabel('Password', { exact: true }).fill(password)
  await page.getByRole('button', { name: 'Sign in', exact: true }).click()
  await expect(page).toHaveURL(/\/welcome\/safety/)
  await expect(page.getByRole('heading', { name: 'Account security' })).toBeVisible()
}

async function enterPasswordChange(page: Page, current: string, next: string, confirm = next) {
  await page.getByLabel('Current password', { exact: true }).fill(current)
  await page.getByLabel('New password', { exact: true }).fill(next)
  await page.getByLabel('Confirm new password', { exact: true }).fill(confirm)
  await page.getByRole('button', { name: 'Change password' }).click()
}

test.describe('account security with the real application', () => {
  test.skip(process.env.UNIMATELK_ACCOUNT_SECURITY_BROWSER !== 'true', 'Requires the task-owned enforcing preview and synthetic accounts')

  test('changes the password and revokes two independent browser sessions', async ({ page, browser, baseURL }) => {
    const peer = await browser.newPage({ baseURL })
    let changeCommitted = false
    try {
      await signIn(page, browserAccount, originalPassword)
      await signIn(peer, browserAccount, originalPassword)
      const original = await (await page.request.get('/api/me')).json()
      await page.getByRole('link', { name: 'Account security' }).click()
      await page.getByRole('button', { name: 'Show current password' }).click()
      await expect(page.getByLabel('Current password', { exact: true })).toHaveAttribute('type', 'text')
      await page.getByRole('button', { name: 'Hide current password' }).click()

      await enterPasswordChange(page, originalPassword, replacement, 'Mismatched-password!')
      await expect(page.getByText('Passwords do not match.', { exact: true })).toBeVisible()
      await enterPasswordChange(page, 'Incorrect-current-password!', replacement)
      await expect(page.getByText('Current password is incorrect.', { exact: true })).toBeVisible()

      await peer.getByRole('button', { name: 'Account menu' }).click()
      await peer.getByRole('button', { name: 'Sign out', exact: true }).click()
      await expect(peer).toHaveURL(/\/welcome\/signin/)
      expect((await page.request.get('/api/my/prefs')).status()).toBe(200)
      await signIn(peer, browserAccount, originalPassword)

      const changed = page.waitForResponse(response => response.url().endsWith('/api/auth/change-password') && response.status() === 204)
      await enterPasswordChange(page, originalPassword, replacement)
      await changed
      changeCommitted = true
      await expect(page.getByText('Password changed. You’re signed out on all devices. Sign in with your new password.')).toBeVisible()
      expect((await page.request.get('/api/me')).status()).toBe(401)
      expect((await peer.request.get('/api/my/prefs')).status()).toBe(401)

      await signIn(page, browserAccount, replacement)
      await signIn(peer, browserAccount, replacement)
      await page.getByRole('button', { name: 'Sign out from all devices' }).click()
      const confirmation = page.getByRole('dialog', { name: 'Sign out from all devices?' })
      await confirmation.getByRole('button', { name: 'Cancel' }).click()
      await expect(confirmation).toBeHidden()
      expect((await page.request.get('/api/me')).status()).toBe(200)
      expect((await peer.request.get('/api/me')).status()).toBe(200)
      await page.getByRole('button', { name: 'Sign out from all devices' }).click()
      await confirmation.getByRole('button', { name: 'Confirm sign out' }).click()
      await expect(page.getByText('You’re signed out of UniMateLK on all devices.')).toBeVisible()
      expect((await page.request.get('/api/me')).status()).toBe(401)
      expect((await peer.request.get('/api/my/prefs')).status()).toBe(401)
      await signIn(page, browserAccount, replacement)
      const fresh = await (await page.request.get('/api/me')).json()
      expect(fresh.id).toBe(original.id)
    } finally {
      await peer.close()
      if (changeCommitted) {
        if ((await page.request.get('/api/me')).status() !== 200) await signIn(page, browserAccount, replacement)
        await enterPasswordChange(page, replacement, originalPassword)
        await expect(page.getByText('Password changed. You’re signed out on all devices. Sign in with your new password.')).toBeVisible()
      }
    }
  })

  for (const theme of ['light', 'dark'] as const) {
    for (const layout of ['desktop', 'mobile'] as const) {
      test(`${layout} ${theme} settings and confirmation`, async ({ browser, baseURL }) => {
        const page = await browser.newPage({
          ...(layout === 'mobile' ? devices['iPhone 15'] : { viewport: { width: 1440, height: 1000 } }),
          baseURL, colorScheme: theme, reducedMotion: 'reduce',
        })
        try {
          await page.addInitScript(value => localStorage.setItem('unimatelk-theme', value), theme)
          await signIn(page, previewAccount, originalPassword)
          await page.getByRole('link', { name: 'Account security' }).click()
          await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
          const panel = page.getByRole('region', { name: 'Account security' })
          await expect(panel.getByLabel('Confirm new password', { exact: true })).toBeEditable()
          expect(await panel.evaluate(element => element.scrollWidth <= element.clientWidth)).toBe(true)
          const screenshots = process.env.ACCOUNT_SECURITY_SCREENSHOTS
          if (screenshots) {
            const surface = layout === 'mobile' ? page : panel
            await surface.screenshot({ path: join(screenshots, `${layout}-${theme}.png`), animations: 'disabled' })
          }
          await panel.getByRole('button', { name: 'Sign out from all devices' }).click()
          const dialog = page.getByRole('dialog')
          await expect(dialog).toBeVisible()
          expect(await dialog.evaluate(element => {
            const { left, right } = element.getBoundingClientRect()
            return Math.abs(left - (window.innerWidth - right))
          })).toBeLessThan(2)
          if (screenshots) await page.screenshot({ path: join(screenshots, `${layout}-${theme}-confirmation.png`), animations: 'disabled' })
          await page.keyboard.press('Escape')
          await expect(dialog).toBeHidden()
        } finally {
          await page.close()
        }
      })
    }
  }
})

test('Google-only settings fixture hides the local password form', async ({ page }) => {
  await page.route('**/api/me', route => route.fulfill({ json: {
    authenticated: true, id: 1, userId: 1, name: 'Synthetic Google student', email: 'google@example.invalid',
    picture: null, role: 'STUDENT', status: 'ACTIVE', approvedAdmin: false, accountSecurity: 'GOOGLE',
  } }))
  await page.route('**/api/safety/blocks', route => route.fulfill({ json: [] }))
  await page.route('**/api/auth/email-change', route => route.fulfill({ json: {
    currentEmail: 'google@example.invalid', verified: true, changeAvailable: false, pending: null, retryAt: null,
  } }))
  await page.goto('/welcome/safety')
  await expect(page.getByText('You sign in with Google. This account has no UniMateLK password.')).toBeVisible()
  const emailSettings = page.getByRole('region', { name: 'Sign-in email' })
  await expect(emailSettings.getByText('google@example.invalid', { exact: true })).toBeVisible()
  await expect(emailSettings.getByText('Verified', { exact: true })).toBeVisible()
  await expect(emailSettings.getByText('Email changes are unavailable for Google accounts.', { exact: false })).toBeVisible()
  await expect(emailSettings.getByRole('button', { name: 'Change email address' })).toHaveCount(0)
  await expect(page.getByLabel('Current password', { exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: 'Sign out from all devices' }).click()
  await expect(page.getByRole('dialog')).toBeVisible()
})
