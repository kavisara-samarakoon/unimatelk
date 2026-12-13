import { devices, expect, test, type Page } from '@playwright/test'
import { join } from 'node:path'

const oldEmail = process.env.ACC_B_BROWSER_EMAIL ?? 'email-change-browser@example.invalid'
const newEmail = process.env.ACC_B_BROWSER_TARGET ?? 'email-change-updated@example.invalid'
const visualEmail = 'email-change-visual@example.invalid'
const visualTarget = 'email-change-visual-next@example.invalid'
const password = 'Coastal-fixture-2026!'
const inbox = process.env.ACC_B_SMTP_INBOX

type CapturedMail = { to: string[]; subject: string; text: string }

async function capture(to: string, subject: string) {
  let message: CapturedMail | undefined
  await expect.poll(async () => {
    const response = await fetch(inbox + '/messages?to=' + encodeURIComponent(to))
    const messages = await response.json() as CapturedMail[]
    message = messages.find(candidate => candidate.subject === subject)
    return Boolean(message)
  }, { timeout: 10000 }).toBe(true)
  if (!message) throw new Error('Expected a captured synthetic message.')
  return message
}

async function linkTo(to: string) {
  const mail = await capture(to, 'Confirm your UniMateLK email change')
  const link = mail.text.match(/https:\/\/[^\s]+#token=ec1\.[A-Za-z0-9_-]{43}/)?.[0]
  if (!link) throw new Error('Expected a purpose-specific HTTPS link.')
  return link
}

async function signIn(page: Page, email: string) {
  await page.goto('/welcome/signin?next=%2Fsafety')
  await page.getByLabel('Email', { exact: true }).fill(email)
  await page.getByLabel('Password', { exact: true }).fill(password)
  await page.getByRole('button', { name: 'Sign in', exact: true }).click()
  await expect(page).toHaveURL(/\/welcome\/safety/)
}

async function openEmailForm(page: Page) {
  const panel = page.getByRole('region', { name: 'Sign-in email' })
  await panel.getByRole('button', { name: 'Change email address' }).click()
  return panel
}

test.describe('email change against real HTTPS, MySQL and SMTP capture', () => {
  test.skip(!inbox || process.env.UNIMATELK_ACCB_BROWSER !== 'true', 'Requires a task-owned enforcing preview and SMTP capture')

  test('confirms using the delivered link and revokes two real browser sessions', async ({ page, browser, baseURL }) => {
    const other = await browser.newPage({ baseURL })
    const signedOut = await browser.newPage({ baseURL })
    try {
      await signIn(page, oldEmail)
      const id = (await (await page.request.get('/api/me')).json()).id
      const panel = await openEmailForm(page)
      await expect(panel.getByText(oldEmail, { exact: true })).toBeVisible()
      await expect(panel.getByText('Verified', { exact: true })).toBeVisible()
      await panel.getByLabel('New email address').fill(newEmail)
      await panel.getByLabel('Current password', { exact: true }).fill(password)
      await panel.getByRole('button', { name: 'Show current password' }).click()
      await expect(panel.getByLabel('Current password', { exact: true })).toHaveAttribute('type', 'text')
      await panel.getByRole('button', { name: 'Hide current password' }).click()
      await panel.getByRole('button', { name: 'Send verification link' }).click()
      await expect(panel.getByText(newEmail, { exact: true })).toBeVisible()
      await expect(panel.getByText('Requesting another verification link invalidates the previous link.')).toBeVisible()
      await expect(panel.getByRole('button', { name: 'Request another link' })).toBeDisabled()
      const link = await linkTo(newEmail)
      expect(new URL(link).origin).toBe(new URL(baseURL!).origin)

      await signedOut.goto(link)
      await expect(signedOut.getByRole('link', { name: 'Sign in with your current email' })).toBeVisible()
      await expect(signedOut).toHaveURL(/\/welcome\/confirm-email-change$/)
      expect((await (await page.request.get('/api/me')).json()).email).toBe(oldEmail)

      // Sign in after issuance to exercise a newer ordinary account row version.
      await signIn(other, oldEmail)
      const document = await page.goto(link)
      expect(document?.headers()['cache-control']).toBe('no-store')
      expect(document?.headers()['referrer-policy']).toBe('no-referrer')
      expect(document?.headers()['content-security-policy']).toContain("script-src 'self' 'sha256-")
      await expect(page).toHaveURL(/\/welcome\/confirm-email-change$/)
      const proof = page.getByLabel('Current password', { exact: true })
      await proof.fill('incorrect-password!')
      await page.getByRole('button', { name: 'Confirm email change' }).click()
      await expect(page.getByText('Current password is incorrect.', { exact: true })).toBeVisible()
      await proof.fill(password)
      await page.getByRole('button', { name: 'Confirm email change' }).click()
      await expect(page.getByRole('heading', { name: 'Sign-in email changed' })).toBeVisible()
      expect((await page.request.get('/api/me')).status()).toBe(401)
      expect((await other.request.get('/api/my/prefs')).status()).toBe(401)
      const notice = await capture(oldEmail, 'Your UniMateLK sign-in email changed')
      expect(notice.text).not.toContain(newEmail)
      expect(notice.text).not.toContain('#token')
      await signIn(page, newEmail)
      expect((await (await page.request.get('/api/me')).json()).id).toBe(id)
    } finally {
      await Promise.all([other.close(), signedOut.close()])
    }
  })

  for (const theme of ['light', 'dark'] as const) {
    for (const layout of ['desktop', 'mobile'] as const) {
      test(layout + ' ' + theme + ' settings and secure confirmation', async ({ browser, baseURL }) => {
        const page = await browser.newPage({
          ...(layout === 'mobile' ? devices['iPhone 15'] : { viewport: { width: 1440, height: 1000 } }),
          baseURL, reducedMotion: 'reduce',
        })
        try {
          await page.addInitScript(value => localStorage.setItem('unimatelk-theme', value), theme)
          await signIn(page, visualEmail)
          const panel = page.getByRole('region', { name: 'Sign-in email' })
          await expect(panel.getByText(visualEmail, { exact: true })).toBeVisible()
          const current = await (await page.request.get('/api/auth/email-change')).json()
          if (!current.pending) {
            await openEmailForm(page)
            const directory = process.env.ACC_B_SCREENSHOTS
            if (directory && theme === 'light' && layout === 'desktop') {
              await panel.screenshot({ path: join(directory, 'desktop-light-request.png'), animations: 'disabled' })
            }
            await panel.getByLabel('New email address').fill(visualTarget)
            await panel.getByLabel('Current password', { exact: true }).fill(password)
            await panel.getByRole('button', { name: 'Send verification link' }).click()
          }
          await expect(panel.getByText(visualTarget, { exact: true })).toBeVisible()
          expect(await panel.evaluate(element => element.scrollWidth <= element.clientWidth)).toBe(true)
          await panel.evaluate(element => element.scrollIntoView({ block: 'center', behavior: 'instant' }))
          const directory = process.env.ACC_B_SCREENSHOTS
          if (directory) await page.screenshot({ path: join(directory, layout + '-' + theme + '-settings.png'), animations: 'disabled' })
          await page.goto(await linkTo(visualTarget))
          await expect(page.getByLabel('Current password', { exact: true })).toBeEditable()
          await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
          if (directory) await page.screenshot({ path: join(directory, layout + '-' + theme + '-confirmation.png'), animations: 'disabled' })
        } finally {
          await page.close()
        }
      })
    }
  }
})

test('new confirmation document rejects the enrollment token syntax', async ({ page }) => {
  await page.goto('/welcome/confirm-email-change#token=' + 'A'.repeat(43))
  await expect(page).toHaveURL(/\/welcome\/confirm-email-change$/)
  await expect(page.getByRole('heading', { name: 'Verification link unavailable' })).toBeVisible()
  await expect(page.getByLabel('Current password', { exact: true })).toHaveCount(0)
})
