import { expect, test, type Page } from '@playwright/test'
import { deferred } from './deferred.ts'

const alice = {
  userId: 24,
  name: 'Alex Studio Fixture',
  campus: 'Synthetic Campus',
  yearOfStudy: 3,
  degree: 'Software Engineering',
  bio: 'A synthetic biography.',
  contactVisible: true,
  phone: '0700000024',
  instagramUrl: 'https://www.instagram.com/studio-fixture/',
  facebookUrl: 'https://www.facebook.com/studio.fixture/',
  whatsappNumber: '+94771234567',
  contactEmail: 'contact+public@example.test',
  xUrl: 'https://x.com/studio_fixture',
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
      items: [{ userId: 25, name: 'Next Studio Fixture', matchPercent: 78, comparablePreferenceCount: 7, totalPreferenceCount: 7, whyMatched: [] }],
      page: 0, size: 10, total: 1,
    } })
    if (path === '/api/me') return route.fulfill({ json: viewer })
    if (path === '/api/csrf') return route.fulfill({ json: { headerName: 'X-CSRF-TOKEN', token: 'test' } })
    if (path === '/api/profiles/24') return route.fulfill({ json: alice })
    if (path === '/api/profiles/25') return route.fulfill({ json: { userId: 25, name: 'Next Studio Fixture', contactVisible: false } })
    if (path === '/api/profiles/11') return route.fulfill({ json: { ...viewer, contactVisible: true } })
    if (path === '/api/matches/explain/24') return route.fulfill({ json: {
      userId: 24, matchPercent: 86, comparablePreferenceCount: 7, totalPreferenceCount: 7, whyMatched: ['Similar routine'],
    } })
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
  await expect(page.getByRole('link', { name: 'Instagram' })).toBeVisible()
  await page.getByRole('button', { name: 'Block', exact: true }).click()
  await page.getByRole('button', { name: 'Confirm block' }).click()

  const confirmation = page.getByRole('heading', { name: 'Student blocked' })
  await expect(confirmation).toBeFocused()
  await expect(page.getByText(alice.name)).toHaveCount(0)
  await expect(page.getByText(alice.bio)).toHaveCount(0)
  await expect(page.getByText(alice.phone)).toHaveCount(0)
  await expect(page.getByText(alice.campus)).toHaveCount(0)
  await expect(page.getByRole('heading', { name: 'Roommate details' })).toHaveCount(0)
  await expect(page.getByRole('link', { name: /^(Instagram|Facebook|X)$/ })).toHaveCount(0)
  await expect(page.getByRole('link', { name: /Contact via WhatsApp|Send contact email/ })).toHaveCount(0)
  await expect(page.getByText(alice.contactEmail)).toHaveCount(0)
  await expect(page.locator('.identity-cover, .identity-portrait')).toHaveCount(0)
  await expect(page.getByRole('button', { name: /^(Block|Report|Send friend request)$/ })).toHaveCount(0)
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
    await route.fulfill({ json: {
      userId: 24, matchPercent: 99, comparablePreferenceCount: 7, totalPreferenceCount: 7, whyMatched: ['Stale explanation'],
    } }).catch(() => {})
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
  await page.route('**/api/profiles/24?view=peer', route => route.fulfill({ status: 503, json: {} }), { times: 1 })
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
  await page.route('**/api/profiles/24?view=peer', async route => {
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

test('Personal Editorial integrates academics and renders authorized contact actions', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await mockProfileApi(page)
  await page.goto('/welcome/people/24')
  const hero = page.locator('.identity-hero')
  await expect(hero.getByText(alice.campus)).toBeVisible()
  await expect(hero.getByText(alice.degree)).toBeVisible()
  await expect(hero.getByText('Year 3')).toBeVisible()
  await expect(hero.getByRole('heading', { name: 'About me' })).toBeVisible()
  await expect(page.getByRole('heading', { name: 'Academic details' })).toHaveCount(0)
  await expect(page.getByRole('region', { name: 'Contact information' }).getByText(alice.phone)).toBeVisible()
  const contact = page.getByRole('region', { name: 'Contact information' })
  await expect(contact.getByRole('link', { name: alice.phone })).toHaveAttribute('href', 'tel:' + alice.phone)
  await expect(contact.getByRole('link', { name: 'Contact via WhatsApp' })).toHaveAttribute('href', 'https://wa.me/94771234567')
  await expect(contact.getByRole('link', { name: 'Send contact email' })).toHaveAttribute('href', 'mailto:contact%2Bpublic@example.test')
  await expect(contact.getByText(alice.whatsappNumber)).toHaveCount(0)
  await expect(contact.getByText(alice.contactEmail)).toHaveCount(0)
  const actions = await contact.locator('.identity-contact-row a').evaluateAll(links =>
    links.map(link => link.getBoundingClientRect().top + link.getBoundingClientRect().height / 2))
  expect(Math.max(...actions) - Math.min(...actions)).toBeLessThan(2)
  for (const [name, href] of [['Instagram', alice.instagramUrl], ['Facebook', alice.facebookUrl], ['X', alice.xUrl]] as const) {
    const link = page.getByRole('region', { name: 'Social media' }).getByRole('link', { name })
    await expect(link).toHaveAttribute('href', href)
    await expect(link).toHaveAttribute('target', '_blank')
    await expect(link).toHaveAttribute('rel', 'noopener noreferrer')
  }
})

test('Personal Editorial suppresses private values and unsafe outbound links', async ({ page }) => {
  await mockProfileApi(page)
  await page.route('**/api/profiles/24?view=peer', route => route.fulfill({ json: { ...alice, contactVisible: false } }), { times: 1 })
  await page.goto('/welcome/people/24')
  const social = page.getByRole('region', { name: 'Social media' })
  await expect(social.getByText('No social links shared')).toBeVisible()
  await expect(social.getByRole('link')).toHaveCount(0)
  await expect(page.getByText(alice.phone)).toHaveCount(0)
  await expect(page.getByText(alice.contactEmail)).toHaveCount(0)
  await expect(page.getByRole('link', { name: /Contact via WhatsApp|Send contact email/ })).toHaveCount(0)
  await page.route('**/api/profiles/24?view=peer', route => route.fulfill({ json: {
    ...alice, instagramUrl: 'javascript:void(0)', facebookUrl: 'https://person:secret@example.test/',
    xUrl: 'https://x.com.example.test/studio_fixture', whatsappNumber: '0771234567', contactEmail: 'person@example.test?subject=oops',
  } }))
  await page.reload()
  await expect(social.getByText('No social links shared')).toBeVisible()
  await expect(social.getByRole('link')).toHaveCount(0)
  await expect(page.getByText(alice.phone)).toBeVisible()
})

test('Personal Editorial omits empty contact slots for an email-only profile', async ({ page }) => {
  await mockProfileApi(page)
  await page.route('**/api/profiles/24?view=peer', route => route.fulfill({ json: { ...alice, phone: null, whatsappNumber: null } }))
  await page.goto('/welcome/people/24')
  const contact = page.getByRole('region', { name: 'Contact information' })
  await expect(contact.getByRole('link', { name: 'Send contact email' })).toHaveAttribute('href', 'mailto:contact%2Bpublic@example.test')
  await expect(contact.locator('.identity-contact-row > *')).toHaveCount(1)
  await expect(contact.getByText('Not shared')).toHaveCount(0)
})

test('Personal Editorial sends a SOCIAL request and opens an existing chat', async ({ page }) => {
  await mockProfileApi(page)
  await page.route('**/api/requests/24', async route => {
    expect(route.request().method()).toBe('POST')
    expect(route.request().postDataJSON()).toEqual({ purpose: 'SOCIAL' })
    await route.fulfill({ json: { fromUserId: 11, toUserId: 24, status: 'PENDING', purpose: 'SOCIAL' } })
  })
  await page.goto('/welcome/people/24')
  await page.getByRole('button', { name: 'Send friend request' }).click()
  await expect(page.getByText('Request pending')).toBeVisible()
  await page.route('**/api/friends', route => route.fulfill({ json: [{ id: 24, email: 'private@example.test' }] }))
  await page.route('**/api/chat/rooms', route => route.fulfill({ json: [{ roomId: 73, otherUserId: 24 }] }))
  await page.reload()
  await expect(page.getByRole('link', { name: 'Open chat' })).toHaveAttribute('href', '/welcome/messages/73')
  await expect(page.getByText('private@example.test')).toHaveCount(0)
})

test('Personal Editorial keeps reserved media frames and renders plain text when images fail', async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 844 })
  await mockProfileApi(page)
  const release = deferred<void>()
  await page.route('**/uploads/profiles/24/*.png', async route => {
    await release.promise
    await route.fulfill({ status: 404 })
  })
  const bio = '<b>Plain text</b>\n' + '界'.repeat(780)
  await page.route('**/api/profiles/24?view=peer', route => route.fulfill({ json: { ...alice, name: '学生', bio } }))
  await page.goto('/welcome/people/24', { waitUntil: 'domcontentloaded' })
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('学生')
  const cover = page.locator('.identity-cover')
  const portrait = page.locator('.identity-portrait')
  const before = await Promise.all([cover.boundingBox(), portrait.boundingBox()])
  release.resolve()
  await expect(cover.locator('img')).toHaveCount(0)
  await expect(portrait.locator('img')).toHaveCount(0)
  expect(await Promise.all([cover.boundingBox(), portrait.boundingBox()])).toEqual(before)
  await expect(page.locator('.identity-bio')).toHaveText(bio)
  await expect(page.locator('.identity-bio b')).toHaveCount(0)
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(320)
})

test('Personal Editorial keeps unavailable profiles anonymous', async ({ page }) => {
  await mockProfileApi(page)
  await page.route('**/api/profiles/24?view=peer', route => route.fulfill({ status: 403 }))
  await page.goto('/welcome/people/24')
  await expect(page.getByRole('heading', { name: 'Profile unavailable' })).toBeVisible()
  await expect(page.locator('.identity-intro, .identity-facts')).toHaveCount(0)
  await expect(page.getByRole('button', { name: 'Retry' })).toHaveCount(0)
})

test('Personal Editorial reveals the contact focus ring at the desktop viewport edge', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 650 })
  await mockProfileApi(page)
  await page.goto('/welcome/people/24')
  const email = page.getByRole('link', { name: 'Send contact email' })
  await email.waitFor()
  await email.evaluate(element => window.scrollBy({
    top: element.getBoundingClientRect().bottom - window.innerHeight + 1,
    behavior: 'instant',
  }))
  await email.focus()
  await expect.poll(() => email.evaluate(element => window.innerHeight - element.getBoundingClientRect().bottom))
    .toBeGreaterThanOrEqual(6)
})

test('Personal Editorial suppresses invalid legacy platform destinations independently', async ({ page }) => {
  await mockProfileApi(page)
  await page.route('**/api/profiles/24?view=peer', route => route.fulfill({ json: {
    ...alice, instagramUrl: 'https://example.invalid/legacy', facebookUrl: 'https://WWW.FACEBOOK.COM/studio.fixture/',
  } }), { times: 1 })
  await page.goto('/welcome/people/24')
  const social = page.getByRole('region', { name: 'Social media' })
  await expect(social.getByRole('link', { name: 'Facebook' })).toHaveAttribute('href', alice.facebookUrl)
  await expect(social.getByRole('link', { name: 'Instagram' })).toHaveCount(0)

  await page.route('**/api/profiles/24?view=peer', route => route.fulfill({ json: {
    ...alice, instagramUrl: 'HTTPS://WWW.INSTAGRAM.COM/studio-fixture/', facebookUrl: 'https://example.invalid/legacy',
  } }), { times: 1 })
  await page.reload()
  await expect(social.getByRole('link', { name: 'Instagram' })).toHaveAttribute('href', alice.instagramUrl)
  await expect(social.getByRole('link', { name: 'Facebook' })).toHaveCount(0)
})

test('Find friends uses exact IDs and reuses the ordinary profile friend request', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await mockProfileApi(page)
  const id = 'ulk-a1b2-3333-4444-5555-6666'
  let requestedId: string | null = null
  await page.route('**/api/users/discover?*', route => {
    requestedId = new URL(route.request().url()).searchParams.get('publicId')
    return requestedId === id
      ? route.fulfill({ json: { items: [{ userId: alice.userId, name: alice.name, campus: alice.campus,
        degree: alice.degree, profilePhotoPath: alice.profilePhotoPath }], page: 0, hasNext: false } })
      : route.fulfill({ status: 404, json: {} })
  })
  let purpose: string | undefined
  await page.route('**/api/requests/24', route => {
    purpose = route.request().postDataJSON().purpose
    return route.fulfill({ json: { id: 18, fromUserId: viewer.userId, toUserId: alice.userId, status: 'PENDING', purpose } })
  })
  await page.goto('/welcome/discover?view=friends')
  await page.getByLabel('Search by').selectOption('publicId')
  await page.getByLabel('UniMateLK ID', { exact: true }).fill('ULK-0000-0000-0000-0000-0000')
  await page.getByRole('button', { name: 'Search', exact: true }).click()
  await expect(page.getByRole('alert')).toContainText('No available profile')
  await page.getByLabel('UniMateLK ID', { exact: true }).fill(id)
  await page.getByRole('button', { name: 'Search', exact: true }).click()
  await page.getByRole('link', { name: `Open profile for ${alice.name}` }).click()
  expect(requestedId).toBe(id)
  await expect(page.getByRole('heading', { name: alice.name })).toBeVisible()
  await page.getByRole('button', { name: 'Send friend request' }).click()
  await expect.poll(() => purpose).toBe('SOCIAL')
  await expect(page.getByRole('button', { name: 'Send friend request' })).toHaveCount(0)
})

test('Find friends searches by keyword and pages independently of roommate discovery', async ({ page }) => {
  await mockProfileApi(page)
  const queries: string[] = []
  let roommateReads = 0
  page.on('request', request => {
    if (new URL(request.url()).pathname === '/api/matches/feed') roommateReads++
  })
  await page.route('**/api/users/discover?*', route => {
    const params = new URL(route.request().url()).searchParams
    queries.push(params.get('keyword') || '')
    const second = params.get('page') === '1'
    return route.fulfill({ json: {
      items: [{ userId: second ? 25 : 24, name: second ? 'Other result' : alice.name }],
      page: second ? 1 : 0, hasNext: !second,
    } })
  })
  await page.goto('/welcome/discover?view=friends')
  await page.getByLabel('Name or keyword', { exact: true }).fill('Software')
  await page.getByRole('button', { name: 'Search', exact: true }).click()
  await expect(page.getByRole('link', { name: `Open profile for ${alice.name}` })).toBeVisible()
  await page.getByRole('button', { name: 'Next' }).click()
  await expect(page.getByRole('link', { name: 'Open profile for Other result' })).toBeVisible()
  expect(queries).toEqual(['Software', 'Software'])
  expect(roommateReads).toBe(0)
})
