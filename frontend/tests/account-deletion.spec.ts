import { devices, expect, test, type Page } from '@playwright/test'
import { join } from 'node:path'

const password = 'Coastal-fixture-2026!'
const mailbox = process.env.ACC_C_SMTP_INBOX
const viewer = process.env.ACC_C_VIEWER_EMAIL ?? 'account-deletion-viewer@example.invalid'
const closing = process.env.ACC_C_BROWSER_EMAIL ?? 'account-deletion-browser@example.invalid'
const visual = 'account-deletion-visual@example.invalid'
const googleBrowser = 'account-deletion-google-browser@example.invalid'
const googleVisual = 'account-deletion-google-visual@example.invalid'

async function localSignIn(page: Page, email: string) {
  await page.goto('/welcome/signin?next=%2Fsafety')
  await page.getByLabel('Email', { exact: true }).fill(email)
  await page.getByLabel('Password', { exact: true }).fill(password)
  await page.getByRole('button', { name: 'Sign in', exact: true }).click()
  await expect(page).toHaveURL(/\/welcome\/safety/)
}

async function googleSignIn(page: Page, fixture: string) {
  await page.goto('/welcome/signin')
  await page.getByRole('link', { name: 'Continue with Google' }).click()
  await page.getByRole('button', { name: fixture }).click()
  await expect(page).toHaveURL(/\/welcome\/(?:onboarding|dashboard)/)
  await page.goto('/welcome/safety')
}

async function openDeletion(page: Page) {
  await page.getByRole('button', { name: 'Delete account', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: 'Delete your account?' })
  await expect(dialog).toBeVisible()
  return dialog
}

async function requestProof(page: Page, recipient: string) {
  const inbox = mailbox + '/messages?to=' + encodeURIComponent(recipient)
  async function messages() {
    return await (await fetch(inbox)).json() as { subject: string; text: string }[]
  }
  const prior = new Set((await messages()).map(message => message.text))
  const dialog = await openDeletion(page)
  await dialog.getByRole('checkbox').check()
  await dialog.getByRole('button', { name: 'Send confirmation link' }).click()
  await expect(dialog.getByText('Confirmation link requested.', { exact: false })).toBeVisible()
  let link = ''
  await expect.poll(async () => {
    const delivered = (await messages()).find(message =>
      !prior.has(message.text) && message.subject === 'Confirm permanent UniMateLK account deletion')
    link = delivered?.text.match(/https:\/\/[^\s]+#token=dc1\.[A-Za-z0-9_-]{43}/)?.[0] ?? ''
    return Boolean(link)
  }, { timeout: 10000 }).toBe(true)
  return link
}

test.describe('account deletion on the synthetic HTTPS preview', () => {
  test.skip(process.env.UNIMATELK_ACCC_BROWSER !== 'true', 'Requires the isolated deletion fixtures')

  test('closes a local account, revokes a second session and preserves read-only peer history', async ({ page, browser, baseURL }) => {
    const peer = await browser.newPage({ baseURL })
    const secondSession = await browser.newPage({ baseURL })
    try {
      await localSignIn(page, closing)
      await localSignIn(secondSession, closing)
      await localSignIn(peer, viewer)
      const roomId = (await (await peer.request.get('/api/chat/rooms')).json())[0].roomId
      await peer.goto('/welcome/messages/' + roomId)
      await expect(peer.getByText('Synthetic shared message', { exact: true }).last()).toBeVisible()
      let dialog = await openDeletion(page)
      await expect(dialog.getByRole('button', { name: 'Permanently delete account' })).toBeDisabled()
      await dialog.getByRole('button', { name: 'Cancel', exact: true }).click()
      await expect(dialog).toBeHidden()
      expect((await page.request.get('/api/me')).status()).toBe(200)
      dialog = await openDeletion(page)
      await dialog.getByRole('checkbox').check()
      await dialog.getByLabel('Current password', { exact: true }).fill('wrong-password!')
      await dialog.getByRole('button', { name: 'Permanently delete account' }).click()
      await expect(dialog.getByText('Current password is incorrect.')).toBeVisible()
      await dialog.getByLabel('Current password', { exact: true }).fill(password)
      await dialog.getByRole('button', { name: 'Permanently delete account' }).click()
      await expect(page.getByText('Your UniMateLK account is permanently closed. All sessions were signed out.')).toBeVisible()
      expect((await secondSession.request.get('/api/me')).status()).toBe(401)
      await peer.reload()
      await expect(peer.getByRole('heading', { name: 'Deleted account' })).toBeVisible()
      await expect(peer.getByText('Read-only conversation')).toBeVisible()
      await expect(peer.getByRole('button', { name: 'Send', exact: true })).toHaveCount(0)
      await expect(peer.locator('a[href*="/people/"]')).toHaveCount(0)
      await expect(peer.getByText('Synthetic shared message', { exact: true }).last()).toBeVisible()
    } finally {
      await Promise.all([peer.close(), secondSession.close()])
    }
  })

  test('closes a synthetic Google account only with mailbox proof in the initiating browser', async ({ page, browser, baseURL }) => {
    await googleSignIn(page, 'Synthetic Google browser')
    const link = await requestProof(page, googleBrowser)
    const other = await browser.newPage({ baseURL })
    try {
      await googleSignIn(other, 'Synthetic Google browser')
      await other.goto(link)
      await other.getByRole('checkbox').check()
      await other.getByRole('button', { name: 'Permanently delete account' }).click()
      await expect(other.getByRole('heading', { name: 'Deletion link unavailable' })).toBeVisible()
      expect((await other.request.get('/api/me')).status()).toBe(200)
      const document = await page.goto(link)
      expect(document?.headers()['cache-control']).toBe('no-store')
      expect(document?.headers()['referrer-policy']).toBe('no-referrer')
      expect(document?.headers()['content-security-policy']).toContain("script-src 'self' 'sha256-")
      await expect(page).toHaveURL(/\/welcome\/confirm-account-deletion$/)
      expect((await page.request.get('/api/me')).status()).toBe(200)
      await page.getByRole('checkbox').check()
      await page.getByRole('button', { name: 'Permanently delete account' }).click()
      await expect(page.getByRole('heading', { name: 'Your account is closed' })).toBeVisible()
      expect((await other.request.get('/api/me')).status()).toBe(401)
    } finally {
      await other.close()
    }
  })

  for (const theme of ['light', 'dark'] as const) {
    for (const layout of ['desktop', 'mobile'] as const) {
      test(layout + ' ' + theme + ' deletion dialog', async ({ browser, baseURL }) => {
        const page = await browser.newPage({
          ...(layout === 'mobile' ? devices['iPhone 15'] : { viewport: { width: 1440, height: 1000 } }),
          baseURL, reducedMotion: 'reduce',
        })
        try {
          await page.addInitScript(value => localStorage.setItem('unimatelk-theme', value), theme)
          await localSignIn(page, visual)
          const dialog = await openDeletion(page)
          await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
          expect(await dialog.evaluate(element => element.scrollWidth <= element.clientWidth)).toBe(true)
          const screenshots = process.env.ACC_C_SCREENSHOTS
          if (screenshots) await page.screenshot({ path: join(screenshots, layout + '-' + theme + '-local.png'), animations: 'disabled' })
          await page.keyboard.press('Escape')
          await expect(dialog).toBeHidden()
        } finally {
          await page.close()
        }
      })
    }
  }

  test('captures the Google mailbox confirmation page', async ({ page }) => {
    await googleSignIn(page, 'Synthetic Google screenshots')
    await page.goto(await requestProof(page, googleVisual))
    await expect(page.getByRole('heading', { name: 'Confirm account deletion' })).toBeVisible()
    const screenshots = process.env.ACC_C_SCREENSHOTS
    if (screenshots) await page.screenshot({ path: join(screenshots, 'google-mailbox-confirmation.png'), animations: 'disabled' })
  })
})

test('deletion document discards an email-change grant before rendering', async ({ page }) => {
  await page.goto('/welcome/confirm-account-deletion#token=ec1.' + 'A'.repeat(43))
  await expect(page).toHaveURL(/\/welcome\/confirm-account-deletion$/)
  await expect(page.getByRole('heading', { name: 'Deletion link unavailable' })).toBeVisible()
})
