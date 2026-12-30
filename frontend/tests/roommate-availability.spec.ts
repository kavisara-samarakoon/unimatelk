import { devices, expect, test, type Page } from '@playwright/test'
import { join } from 'node:path'

const password = 'Coastal-fixture-2026!'
const screenshotDirectory = process.env.ACC_D_SCREENSHOTS
const settings = '/welcome/preferences#roommate-availability'
const studentAccount = process.env.ACC_D_STUDENT_ACCOUNT ?? 'roommate-availability-browser'
const peerAccount = process.env.ACC_D_PEER_ACCOUNT ?? 'roommate-availability-peer'

async function signIn(page: Page, localPart: string) {
  await page.goto('/welcome/signin?next=%2Fpreferences')
  await page.getByLabel('Email', { exact: true }).fill(localPart + '@example.invalid')
  await page.getByLabel('Password', { exact: true }).fill(password)
  await page.getByRole('button', { name: 'Sign in', exact: true }).click()
  await expect(page).toHaveURL(/\/welcome\/preferences$/)
}

async function save(page: Page, state: 'Seeking roommate' | 'Paused') {
  const control = page.getByRole('form', { name: 'Roommate availability' })
  await control.getByText(state, { exact: true }).click()
  await control.getByRole('button', { name: 'Save availability' }).click()
  await expect(control.getByText(state === 'Paused' ? 'Roommate search paused.' : 'Roommate search resumed.', { exact: true })).toBeVisible()
}

test.describe('roommate availability against the enforcing preview', () => {
  test.skip(process.env.UNIMATELK_ACCD_BROWSER !== 'true', 'Requires the dedicated synthetic availability fixtures')

  test('pause persists, suspends discovery and incoming acceptance, and resume restores the pending request', async ({ page, browser, baseURL }) => {
    await page.setViewportSize({ width: 1440, height: 1000 })
    const peer = await browser.newPage({ baseURL })
    const fresh = await browser.newPage({ baseURL })
    try {
      await signIn(page, studentAccount)
      await expect(page.getByRole('radio', { name: 'Seeking roommate' })).toBeChecked()
      await signIn(peer, peerAccount)
      await peer.goto('/welcome/discover')
      await peer.getByRole('article', { name: 'Synthetic Browser Student' }).getByRole('button', { name: 'Send request to be roommates' }).click()
      await expect(peer.getByText('Roommate request sent to Synthetic Browser Student.')).toBeVisible()

      await page.goto(settings)
      await save(page, 'Paused')
      await page.reload()
      await expect(page.getByRole('radio', { name: 'Paused' })).toBeChecked()
      await signIn(fresh, studentAccount)
      await expect(fresh.getByRole('radio', { name: 'Paused' })).toBeChecked()
      await page.goto('/welcome/dashboard')
      await expect(page.getByText('Roommate search is paused.', { exact: false })).toBeVisible()
      await expect(page.getByRole('heading', { name: 'Synthetic Browser Peer' })).toHaveCount(0)
      await page.goto('/welcome/discover?keyword=Browser')
      await expect(page.getByRole('heading', { name: 'Roommate search is paused' })).toBeVisible()
      await expect(page.getByRole('button', { name: 'Search roommates', exact: true })).toHaveCount(0)
      if (screenshotDirectory) await page.screenshot({ path: join(screenshotDirectory, 'paused-discovery.png'), animations: 'disabled' })

      await peer.reload()
      await expect(peer.getByRole('heading', { name: 'No compatible roommates found right now.' })).toBeVisible()
      await expect(peer.getByRole('article', { name: 'Synthetic Browser Student' })).toHaveCount(0)
      await page.goto('/welcome/requests')
      let request = page.getByRole('article', { name: 'Synthetic Browser Peer' })
      await expect(request.getByText('This roommate request can’t be accepted while roommate search is paused.')).toBeVisible()
      await expect(request.getByRole('button', { name: 'Accept', exact: true })).toBeDisabled()
      await expect(request.getByRole('button', { name: 'Decline', exact: true })).toBeEnabled()
      if (screenshotDirectory) await page.screenshot({ path: join(screenshotDirectory, 'pending-roommate-request.png'), animations: 'disabled' })
      await page.goto('/requests.html')
      await expect(page.getByRole('button', { name: 'Accept', exact: true })).toBeDisabled()
      await expect(page.getByRole('button', { name: 'Reject', exact: true })).toBeEnabled()
      await page.goto('/welcome/discover')
      await page.getByRole('link', { name: 'Manage availability' }).click()
      await expect(page.getByRole('heading', { name: 'Roommate availability' })).toBeFocused()
      await save(page, 'Seeking roommate')
      await page.goto('/welcome/requests')
      request = page.getByRole('article', { name: 'Synthetic Browser Peer' })
      await request.getByRole('button', { name: 'Accept', exact: true }).click()
      await expect(page.getByText('Accepted roommate request from Synthetic Browser Peer.')).toBeVisible()
      await page.goto('/welcome/friends')
      await expect(page.getByRole('article', { name: 'Synthetic Browser Peer' })).toBeVisible()
    } finally {
      await Promise.all([peer.close(), fresh.close()])
    }
  })

  test('legacy preferences and matches share the same persisted setting', async ({ page }) => {
    await signIn(page, 'roommate-availability-legacy')
    await page.goto('/preferences.html')
    const control = page.getByRole('form', { name: 'Roommate availability' })
    const choice = control.getByLabel('Roommate search status')
    await expect(choice).toBeEnabled()
    await choice.selectOption('PAUSED')
    await control.getByRole('button', { name: 'Save availability' }).click()
    await expect(control.getByText('Roommate search paused.')).toBeVisible()
    await page.goto('/matches.html')
    await expect(page.getByText('Roommate search is paused.', { exact: false })).toBeVisible()
    await page.getByRole('link', { name: 'Manage availability' }).click()
    await expect(choice).toHaveValue('PAUSED')
    await choice.selectOption('SEEKING')
    await control.getByRole('button', { name: 'Save availability' }).click()
    await expect(control.getByText('Roommate search resumed.')).toBeVisible()
    await page.goto(settings)
    await expect(page.getByRole('radio', { name: 'Seeking roommate' })).toBeChecked()
  })

  for (const theme of ['light', 'dark'] as const) {
    for (const layout of ['desktop', 'mobile'] as const) {
      test(layout + ' ' + theme + ' availability control', async ({ browser, baseURL }) => {
        const page = await browser.newPage({
          ...(layout === 'mobile' ? devices['iPhone 15'] : { viewport: { width: 1440, height: 1000 } }),
          baseURL, reducedMotion: 'reduce',
        })
        try {
          await page.addInitScript(value => localStorage.setItem('unimatelk-theme', value), theme)
          await signIn(page, theme === 'light' ? 'roommate-availability-visual' : 'roommate-availability-visual-paused')
          if (layout === 'mobile') await page.goto(settings)
          const form = page.getByRole('form', { name: 'Roommate availability' })
          const active = form.getByRole('radio', { name: theme === 'light' ? 'Seeking roommate' : 'Paused' })
          const other = form.getByRole('radio', { name: theme === 'dark' ? 'Seeking roommate' : 'Paused' })
          await expect(active).toBeChecked()
          await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
          expect(await form.evaluate(element => element.scrollWidth <= element.clientWidth)).toBe(true)
          await form.scrollIntoViewIfNeeded()
          if (screenshotDirectory) await page.screenshot({ path: join(screenshotDirectory, layout + '-' + theme + '.png'), animations: 'disabled' })
          await active.press(theme === 'light' ? 'ArrowRight' : 'ArrowLeft')
          await expect(other).toBeChecked()
          await expect(form.getByRole('button', { name: 'Save availability' })).toBeEnabled()
        } finally {
          await page.close()
        }
      })
    }
  }
})
