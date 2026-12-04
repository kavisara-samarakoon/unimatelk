import { expect, test, type Page } from '@playwright/test'
import { deferred } from './deferred.ts'

const alice = {
  userId: 24,
  name: 'Alex Studio Fixture',
  campus: 'Synthetic Campus',
  degree: 'Software Engineering',
  bio: 'A synthetic biography.',
  contactVisible: true,
  phone: '0700000024',
  profilePhotoPath: '/uploads/profiles/24/profile-123.png',
  coverPhotoPath: '/uploads/profiles/24/cover-123.png',
}
const samplePhoto = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==',
  'base64',
)
const viewer = { userId: 11, name: 'Studio Viewer', role: 'STUDENT', status: 'ACTIVE', approvedAdmin: false }

async function mockProfileApi(page: Page) {
  await page.route('**/uploads/profiles/24/*.png', route => route.fulfill({ contentType: 'image/png', body: samplePhoto }))
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/matches/feed') return route.fulfill({ json: {
      items: [{ userId: 25, name: 'Next Studio Fixture', matchPercent: 78, whyMatched: [] }],
      page: 0, size: 10, total: 1,
    } })
    if (path === '/api/me') return route.fulfill({ json: viewer })
    if (path === '/api/csrf') return route.fulfill({ json: { headerName: 'X-CSRF-TOKEN', token: 'test' } })
    if (path === '/api/profiles/24') return route.fulfill({ json: alice })
    if (path === '/api/profiles/25') return route.fulfill({ json: { userId: 25, name: 'Next Studio Fixture', contactVisible: false } })
    if (path === '/api/profiles/11') return route.fulfill({ json: { ...viewer, contactVisible: true } })
    if (path === '/api/matches/explain/24') return route.fulfill({ json: { matchPercent: 86, whyMatched: ['Similar routine'] } })
    if (path.startsWith('/api/matches/explain/')) return route.fulfill({ status: 400, json: { message: 'Profile not found' } })
    return route.fulfill({ json: [] })
  })
}

async function visitNextPeer(page: Page) {
  await page.getByRole('link', { name: 'Back to Discovery' }).click()
  await page.getByRole('link', { name: 'View profile: Next Studio Fixture' }).click()
}

test('Studio clears the peer and focuses the anonymous confirmation after a successful block', async ({ page }) => {
  await mockProfileApi(page)
  await page.route('**/api/safety/block/24', route => route.fulfill({ json: { blockedUserId: 24 } }))
  await page.goto('/welcome/people/24')
  await expect(page.getByText(alice.phone)).toBeVisible()
  await expect(page.locator('.identity-cover img')).toBeVisible()
  await expect(page.locator('.identity-portrait img')).toBeVisible()
  await page.getByRole('button', { name: 'Block', exact: true }).click()
  await page.getByRole('button', { name: 'Confirm block' }).click()

  const confirmation = page.getByRole('heading', { name: 'Student blocked' })
  await expect(confirmation).toBeFocused()
  await expect(page.getByText(alice.name)).toHaveCount(0)
  await expect(page.getByText(alice.bio)).toHaveCount(0)
  await expect(page.getByText(alice.phone)).toHaveCount(0)
  await expect(page.locator('.identity-cover, .identity-portrait')).toHaveCount(0)
  await expect(page.getByRole('button', { name: 'Block', exact: true })).toHaveCount(0)
  await expect(page.getByRole('link', { name: 'Manage blocked users' })).toHaveAttribute('href', '/welcome/safety')
  await expect(page.getByRole('link', { name: 'Back to Discovery' })).toHaveAttribute('href', '/welcome/discover')
})

test('Studio retains authorized content and dialog feedback when blocking fails', async ({ page }) => {
  await mockProfileApi(page)
  await page.route('**/api/safety/block/24', route => route.fulfill({ status: 503, json: { message: 'Please try again later' } }))
  await page.goto('/welcome/people/24')
  const block = page.getByRole('button', { name: 'Block', exact: true })
  await block.click()
  await page.getByRole('button', { name: 'Confirm block' }).click()
  await expect(page.getByRole('dialog').getByText('Please try again later')).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(block).toBeFocused()
  await expect(page.getByRole('heading', { name: alice.name })).toBeVisible()
  await expect(page.getByText(alice.phone)).toBeVisible()
})

test('Studio ignores a stale peer read after block completion and isolates the next peer', async ({ page }) => {
  await mockProfileApi(page)
  const lateRead = deferred<void>()
  let explanationStarted = false
  await page.route('**/api/matches/explain/24', async route => {
    explanationStarted = true
    await lateRead.promise
    await route.fulfill({ json: { matchPercent: 99, whyMatched: ['Stale explanation'] } }).catch(() => {})
  })
  await page.route('**/api/safety/block/24', route => route.fulfill({ json: { blockedUserId: 24 } }))
  await page.goto('/welcome/people/24')
  await expect.poll(() => explanationStarted).toBe(true)
  await page.getByRole('button', { name: 'Block', exact: true }).click()
  await page.getByRole('button', { name: 'Confirm block' }).click()
  await expect(page.getByRole('heading', { name: 'Student blocked' })).toBeVisible()
  lateRead.resolve()
  await expect(page.getByText('Stale explanation')).toHaveCount(0)
  await expect(page.getByText(alice.name)).toHaveCount(0)
  await visitNextPeer(page)
  await expect(page.getByRole('heading', { name: 'Next Studio Fixture' })).toBeVisible()
  await expect(page.getByText(alice.phone)).toHaveCount(0)
  await expect(page.getByText('Student blocked')).toHaveCount(0)
})

test('Studio retries transient reads and distinguishes unknown relationship from no relationship', async ({ page }) => {
  await mockProfileApi(page)
  await page.route('**/api/profiles/24', route => route.fulfill({ status: 503, json: {} }), { times: 1 })
  await page.route('**/api/friends', route => route.fulfill({ status: 503, json: {} }), { times: 1 })
  await page.goto('/welcome/people/24')
  await expect(page.getByRole('heading', { name: 'Profile unavailable' })).toBeVisible()
  await page.getByRole('button', { name: 'Retry', exact: true }).click()
  await expect(page.getByRole('heading', { name: alice.name })).toBeVisible()
  const retry = page.getByRole('button', { name: 'Retry connection status' })
  await expect(retry).toBeVisible()
  await expect(page.getByRole('button', { name: 'Send friend request' })).toHaveCount(0)
  await retry.click()
  await expect(page.getByRole('button', { name: 'Send friend request' })).toBeVisible()
})

test('Studio self preview uses a single heading and only the existing edit action', async ({ page }) => {
  await mockProfileApi(page)
  await page.goto('/welcome/people/11')
  await expect(page.getByRole('heading', { level: 1 })).toHaveText(viewer.name)
  await expect(page.getByRole('link', { name: 'Edit my profile' })).toHaveAttribute('href', '/welcome/profile')
  await expect(page.getByRole('button', { name: /block|report|friend request/i })).toHaveCount(0)
  await expect(page.getByText('Not shared', { exact: true })).toBeVisible()
})

test('Studio never restores an obsolete profile response after navigation', async ({ page }) => {
  await mockProfileApi(page)
  const obsolete = deferred<void>()
  let readStarted = false
  await page.route('**/api/profiles/24', async route => {
    readStarted = true
    await obsolete.promise
    await route.fulfill({ json: alice }).catch(() => {})
  })
  await page.goto('/welcome/people/24')
  await expect.poll(() => readStarted).toBe(true)
  await expect(page.getByText('Loading student profile…')).toBeVisible()
  await visitNextPeer(page)
  await expect(page.getByRole('heading', { name: 'Next Studio Fixture' })).toBeVisible()
  obsolete.resolve()
  await expect(page.getByText(alice.name)).toHaveCount(0)
  await expect(page.getByText(alice.phone)).toHaveCount(0)
})
