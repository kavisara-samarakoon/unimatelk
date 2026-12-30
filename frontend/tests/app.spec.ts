import { deferred } from './deferred.ts'
import { expect, test, type Page } from '@playwright/test'
import AxeBuilder from '@axe-core/playwright'
import type { ConnectionPurpose, MatchCard, MatchRequestDto } from '../src/lib/api'

const ONE_BY_ONE_PNG = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==',
  'base64',
)

type MockOptions = {
  authenticated?: boolean
  approvedAdmin?: boolean
  restrictedLogin?: boolean
  conflictLogin?: boolean
  contactVisiblePeer?: boolean
  firstMatchPhoto?: string
  secondMatchPhoto?: string
  accountPicture?: string | null
  linkedPortrait?: string
  savedPhotos?: boolean
}

async function setupMockBackend(page: Page, opts: MockOptions = {}) {
  let isAuthed = opts.authenticated ?? false
  const initialPortrait = opts.linkedPortrait ?? (opts.savedPhotos ? '/uploads/profiles/11/profile-11.png' : null)
  const user = {
    authenticated: true as const,
    id: 11,
    userId: 11,
    name: 'Kasun Perera',
    email: 'kasun@campus.invalid',
    picture: opts.accountPicture === undefined ? initialPortrait : opts.accountPicture,
    role: opts.approvedAdmin ? 'ADMIN' : 'STUDENT',
    status: 'ACTIVE' as const,
    approvedAdmin: opts.approvedAdmin ?? false,
  }

  let profile = {
    userId: 11,
    name: 'Kasun Perera',
    campus: 'University of Colombo',
    faculty: 'Computing',
    degree: 'Computer Science',
    yearOfStudy: 2,
    gender: 'MALE',
    genderPreference: 'ANY',
    moveInMonth: '2026-09',
    bio: 'Quiet student focused on coursework.',
    profilePhotoPath: initialPortrait ?? opts.accountPicture ?? null,
    coverPhotoPath: opts.savedPhotos ? '/uploads/profiles/11/cover-11.png' : null,
    hasOwnPortrait: initialPortrait !== null,
    contactVisible: false,
    phone: '0770001122',
    facebookUrl: 'https://facebook.com/kasun',
    instagramUrl: 'https://instagram.com/kasun',
  }

  let prefs = {
    sleepSchedule: 3 as number | null,
    cleanliness: 4 as number | null,
    noiseTolerance: null as number | null,
    guests: 2 as number | null,
    smokingOk: false as boolean | null,
    drinkingOk: null as boolean | null,
    introvert: 4 as number | null,
  }

  const allCandidates = Array.from({ length: 12 }, (_, idx) => ({
    userId: 20 + idx,
    name: idx === 4 ? 'Achini Jayawardena' : `Student Match ${idx + 1}`,
    campus: idx === 11 ? 'University of Moratuwa' : 'University of Colombo',
    degree: idx === 4 ? 'Software Engineering' : 'Computer Science',
    yearOfStudy: (idx % 4) + 1,
    gender: idx % 2 === 0 ? 'FEMALE' : 'MALE',
    profilePhotoPath: [opts.firstMatchPhoto, opts.secondMatchPhoto][idx] ?? null,
    matchPercent: 95 - idx * 3,
    comparablePreferenceCount: 7,
    totalPreferenceCount: 7,
    whyMatched: ['Similar sleep schedule', 'Same non-smoking preference', 'Compatible cleanliness'],
  }))

  const outgoing: {
    id: number
    fromUserId: number
    fromName: string
    fromPicture: null
    toUserId: number
    toName: string
    purpose: ConnectionPurpose
    status: 'PENDING'
    createdAt: string
  }[] = []

  let forgotCalled = false
  let lastFeedUrl = ''

  await page.route('**/*', async (route) => {
    const req = route.request()
    const url = new URL(req.url())
    const path = url.pathname

    if (path === '/api/auth/recovery-availability') {
      await route.fulfill({ json: { enabled: false } })
      return
    }

    if (path === '/api/auth/google-availability') {
      await route.fulfill({ json: { enabled: true } })
      return
    }

    if (path === '/api/notifications/unread') {
      await route.fulfill({ json: { unreadCount: 0 } })
      return
    }

    if (path === '/api/auth/forgot' || path === '/api/auth/reset') {
      forgotCalled = true
      await route.fulfill({ status: 401, contentType: 'application/json', body: JSON.stringify({ message: 'Disabled' }) })
      return
    }

    if (path === '/api/csrf') {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ headerName: 'X-XSRF-TOKEN', token: 'synthetic-csrf-token', parameterName: '_csrf' }),
      })
      return
    }

    if (path === '/api/me') {
      if (!isAuthed) {
        await route.fulfill({ status: 401, contentType: 'application/json', body: JSON.stringify({ message: 'Unauthorized' }) })
        return
      }
      await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(user) })
      return
    }

    if (path === '/api/auth/login' && req.method() === 'POST') {
      if (opts.conflictLogin && !isAuthed) {
        await route.fulfill({
          status: 409,
          contentType: 'application/json',
          body: JSON.stringify({ message: 'An active session is already open in this browser.' }),
        })
        return
      }
      if (opts.restrictedLogin) {
        await route.fulfill({
          status: 403,
          contentType: 'application/json',
          body: JSON.stringify({ message: 'Account is temporarily blocked.' }),
        })
        return
      }
      const payload = req.postDataJSON() as { email: string; password: string }
      if (payload.password === 'wrongpass') {
        await route.fulfill({
          status: 401,
          contentType: 'application/json',
          body: JSON.stringify({ message: 'Invalid email or password' }),
        })
        return
      }
      isAuthed = true
      await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ ok: true }) })
      return
    }

    if (path === '/api/auth/signup' && req.method() === 'POST') {
      const payload = req.postDataJSON() as { name: string; email: string }
      user.name = payload.name
      user.email = payload.email
      profile = { ...profile, name: payload.name, campus: '', degree: '', gender: '' }
      isAuthed = true
      await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ ok: true }) })
      return
    }

    if (path === '/logout' && req.method() === 'POST') {
      isAuthed = false
      opts.conflictLogin = false
      await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ ok: true }) })
      return
    }

    if (path.startsWith('/api/') && !isAuthed) {
      await route.fulfill({ status: 401, contentType: 'application/json', body: JSON.stringify({ message: 'Unauthorized' }) })
      return
    }

    if (path === '/api/my/profile') {
      if (req.method() === 'GET') {
        await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(profile) })
        return
      }
      if (req.method() === 'PUT') {
        const body = req.postDataJSON() as Partial<typeof profile>
        profile = {
          ...profile,
          ...body,
          name: body.name?.trim() ? body.name.trim() : profile.name,
        }
        user.name = profile.name
        await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(profile) })
        return
      }
    }

    if (path === '/api/profile/me/profile-photo' && req.method() === 'POST') {
      const nextUrl = '/uploads/profiles/11/profile-11.png'
      if (profile.hasOwnPortrait && user.picture === profile.profilePhotoPath) user.picture = nextUrl
      profile.profilePhotoPath = nextUrl
      profile.hasOwnPortrait = true
      await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ url: nextUrl }) })
      return
    }

    if (path === '/api/profile/me/cover-photo' && req.method() === 'POST') {
      const nextUrl = '/uploads/profiles/11/cover-11.png'
      profile.coverPhotoPath = nextUrl
      await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ url: nextUrl }) })
      return
    }

    if (req.method() === 'DELETE' && /^\/api\/profile\/me\/(profile|cover)-photo$/.test(path)) {
      if (path.endsWith('/profile-photo')) {
        if (user.picture === profile.profilePhotoPath) user.picture = null
        profile.profilePhotoPath = user.picture
        profile.hasOwnPortrait = false
      } else {
        profile.coverPhotoPath = null
      }
      await route.fulfill({ status: 204 })
      return
    }

    if (path.startsWith('/uploads/')) {
      await route.fulfill({ status: 200, contentType: 'image/png', body: ONE_BY_ONE_PNG })
      return
    }

    if (path === '/api/my/roommate-availability') {
      await route.fulfill({ json: { state: 'SEEKING' } })
      return
    }

    if (path === '/api/my/prefs') {
      if (req.method() === 'GET') {
        await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(prefs) })
        return
      }
      if (req.method() === 'PUT') {
        const body = req.postDataJSON() as Partial<typeof prefs>
        prefs = { ...prefs, ...body }
        await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(prefs) })
        return
      }
    }

    if (path === '/api/matches/feed') {
      lastFeedUrl = url.search
      const campus = (url.searchParams.get('campus') ?? profile.campus ?? '').trim().toLowerCase()
      const degree = (url.searchParams.get('degree') ?? '').trim().toLowerCase()
      const year = url.searchParams.get('year')
      const keyword = (url.searchParams.get('keyword') ?? '').trim().toLowerCase()
      const pageNum = Number.parseInt(url.searchParams.get('page') ?? '0', 10) || 0
      const sizeNum = Number.parseInt(url.searchParams.get('size') ?? '10', 10) || 10

      const filtered = allCandidates.filter((item) => {
        if (campus && item.campus.toLowerCase() !== campus) return false
        if (degree && !item.degree.toLowerCase().includes(degree)) return false
        if (year && String(item.yearOfStudy) !== year) return false
        if (keyword && !`${item.name} ${item.degree} ${item.campus}`.toLowerCase().includes(keyword)) return false
        return true
      })

      const start = pageNum * sizeNum
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          items: filtered.slice(start, start + sizeNum),
          page: pageNum,
          size: sizeNum,
          total: filtered.length,
        }),
      })
      return
    }

    if (path.startsWith('/api/matches/explain/')) {
      const id = Number(path.split('/').pop())
      const found = allCandidates.find((c) => c.userId === id) ?? allCandidates[0]
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          userId: id,
          matchPercent: found?.matchPercent ?? 82,
          comparablePreferenceCount: found?.comparablePreferenceCount ?? 7,
          totalPreferenceCount: 7,
          whyMatched: found?.whyMatched ?? ['Compatible daily rhythm'],
        }),
      })
      return
    }

    if (path.startsWith('/api/profiles/')) {
      const id = Number(path.split('/').pop())
      const found = allCandidates.find((c) => c.userId === id) ?? allCandidates[0]
      const showContact = opts.contactVisiblePeer ?? false
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          userId: id,
          name: found?.name ?? 'Achini Jayawardena',
          campus: found?.campus ?? 'University of Colombo',
          faculty: 'Engineering',
          degree: found?.degree ?? 'Software Engineering',
          yearOfStudy: found?.yearOfStudy ?? 2,
          gender: found?.gender ?? 'FEMALE',
          genderPreference: 'ANY',
          moveInMonth: '2026-09',
          bio: 'Organised roommate looking near Reid Avenue.',
          profilePhotoPath: null,
          coverPhotoPath: null,
          contactVisible: showContact,
          ...(showContact ? { phone: '0779998877', instagramUrl: 'https://instagram.com/achini' } : {}),
        }),
      })
      return
    }

    if (path === '/api/requests/incoming') {
      await route.fulfill({ status: 200, contentType: 'application/json', body: '[]' })
      return
    }

    if (path === '/api/requests/outgoing') {
      await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(outgoing) })
      return
    }

    if (path.startsWith('/api/requests/') && req.method() === 'POST') {
      const id = Number(path.split('/').pop())
      const candidate = allCandidates.find((c) => c.userId === id)
      const { purpose } = req.postDataJSON() as { purpose: ConnectionPurpose }
      const created = {
        id: outgoing.length + 50,
        fromUserId: user.userId,
        fromName: user.name,
        fromPicture: null,
        toUserId: id,
        toName: candidate?.name ?? 'Peer',
        purpose,
        status: 'PENDING' as const,
        createdAt: new Date().toISOString(),
      }
      outgoing.push(created)
      await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(created) })
      return
    }

    if (path === '/api/friends' || path === '/api/chat/rooms') {
      await route.fulfill({ status: 200, contentType: 'application/json', body: '[]' })
      return
    }

    await route.continue()
  })

  return {
    getForgotCalled: () => forgotCalled,
    getLastFeedUrl: () => lastFeedUrl,
  }
}

test('F04 auth guard, sign-in errors, disabled recovery honesty, signup byte limit, and onboarding flow', async ({ page }) => {
  const tracker = await setupMockBackend(page, { authenticated: false })

  await page.goto('/welcome/dashboard')
  await expect(page).toHaveURL(/\/welcome\/signin\?next=%2Fdashboard$/)

  // Google OAuth handoff only rendered signed out, and recovery disclosure does not hit /api/auth/forgot
  await expect(page.getByRole('link', { name: 'Continue with Google' })).toHaveAttribute('href', '/oauth2/authorization/google')
  await page.getByText('Forgot password?').click()
  await expect(page.getByText('Email password recovery is unavailable right now.')).toBeVisible()
  expect(tracker.getForgotCalled()).toBe(false)

  // Invalid password surfaces 401 feedback
  await page.getByLabel('Email').fill('kasun@campus.invalid')
  await page.getByLabel('Password', { exact: true }).fill('wrongpass')
  await page.getByRole('button', { name: 'Sign in' }).click()
  await expect(page.getByRole('alert')).toContainText('Invalid email or password')

  // Register validates UTF-8 72-byte BCrypt ceiling then completes onboarding
  await page.getByRole('link', { name: 'Create a student account' }).click()
  await expect(page).toHaveURL(/\/welcome\/register$/)

  await page.getByLabel('Full name').fill('Nethmi Silva')
  await page.getByLabel('Email').fill('nethmi@campus.invalid')
  await page.getByLabel('Password', { exact: true }).fill('ස'.repeat(25))
  await page.getByLabel('Confirm password').fill('ස'.repeat(25))
  await page.getByRole('button', { name: 'Create account' }).click()
  await expect(page.getByText(/exceeds the 72-byte BCrypt limit/i)).toBeVisible()

  await page.getByLabel('Password', { exact: true }).fill('StrongPass123!')
  await page.getByLabel('Confirm password').fill('StrongPass123!')
  await page.getByRole('button', { name: 'Create account' }).click()

  await expect(page).toHaveURL(/\/welcome\/onboarding$/)
  await page.getByLabel('Campus / University').fill('University of Colombo')
  await page.getByLabel('Degree / Programme').fill('Software Engineering')
  await page.getByLabel('Gender', { exact: true }).selectOption('FEMALE')
  await page.getByRole('button', { name: 'Continue', exact: true }).click()
  await page.getByRole('group', { name: 'Sleep schedule' }).getByRole('button', { name: /Balanced/ }).click()
  await page.getByRole('button', { name: 'Save and continue' }).click()

  await expect(page).toHaveURL(/\/welcome\/dashboard$/)
  await expect(page.getByRole('heading', { name: /Welcome back, Nethmi/ })).toBeVisible()
})

test('F04 handles 409 session conflict and 403 restricted sign-in', async ({ page }) => {
  await setupMockBackend(page, { authenticated: false, conflictLogin: true })
  await page.goto('/welcome/signin')
  await page.getByLabel('Email').fill('kasun@campus.invalid')
  await page.getByLabel('Password', { exact: true }).fill('ValidPass123!')
  await page.getByRole('button', { name: 'Sign in' }).click()
  await expect(page.getByRole('button', { name: 'Sign out active session' })).toBeVisible()
  await page.getByRole('button', { name: 'Sign out active session' }).click()
  await page.getByRole('button', { name: 'Sign in' }).click()
  await expect(page).toHaveURL(/\/welcome\/dashboard$/)
})

test('F05 application navigation, approved admin gate and mobile account focus', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true, approvedAdmin: false })
  await page.goto('/welcome/dashboard')
  const nav = page.getByRole('navigation', { name: 'Application navigation' })
  await expect(nav.getByRole('link', { name: 'Home', exact: true })).toHaveAttribute('aria-current', 'page')
  await expect(nav.getByRole('link', { name: 'Messages', exact: true })).toHaveAttribute('href', '/welcome/messages')
  await nav.getByRole('link', { name: 'Connections', exact: true }).click()
  const connections = page.getByRole('navigation', { name: 'Connections pages' })
  await expect(connections.getByRole('link', { name: 'Friends', exact: true })).toHaveAttribute('href', '/welcome/friends')
  await expect(connections.getByRole('link', { name: 'Incoming', exact: true })).toHaveAttribute('href', '/welcome/requests')
  await expect(connections.getByRole('link', { name: 'Sent', exact: true })).toHaveAttribute('href', '/welcome/requests?view=sent')
  await page.getByRole('button', { name: 'Account menu' }).click()
  await expect(page.getByRole('link', { name: 'Privacy & safety' })).toHaveAttribute('href', '/welcome/safety')
  await expect(page.getByRole('link', { name: 'Administration', exact: true })).toHaveCount(0)

  await setupMockBackend(page, { authenticated: true, approvedAdmin: true })
  await page.reload()
  await page.getByRole('button', { name: 'Account menu' }).click()
  await expect(page.getByRole('link', { name: 'Administration', exact: true })).toHaveAttribute('href', '/welcome/admin')
  await page.keyboard.press('Escape')

  await page.setViewportSize({ width: 390, height: 844 })
  const you = nav.getByRole('button', { name: 'You', exact: true })
  await you.click()
  await expect(page.getByRole('link', { name: 'My profile' })).toBeFocused()
  await expect(you).toHaveAttribute('aria-expanded', 'true')
  await page.keyboard.press('Escape')
  await expect(page.getByRole('group', { name: 'Account options' })).toHaveCount(0)
  await expect(you).toBeFocused()
})

for (const failure of ['404', 'decode', 'network'] as const) {
  test(`UNI-QA-01-F002 Dashboard portrait fallback on ${failure}`, async ({ page }) => {
    const broken = '/uploads/profiles/20/profile-1.png'
    const valid = '/uploads/profiles/21/profile-1.png'
    await setupMockBackend(page, { authenticated: true, firstMatchPhoto: broken, secondMatchPhoto: valid })
    await page.route(`**${valid}`, route => route.fulfill({ contentType: 'image/png', body: ONE_BY_ONE_PNG }))
    await page.route(`**${broken}`, route => failure === 'network' ? route.abort('failed') : route.fulfill(
      failure === '404' ? { status: 404 } : { contentType: 'image/png', body: 'Invalid image bytes' },
    ))

    await page.goto('/welcome/dashboard')
    const card = (name: string) => page.locator('.flow-peer').filter({ has: page.getByRole('heading', { name, exact: true }) })
    const failedAvatar = card('Student Match 1').locator('.avatar')
    await expect(failedAvatar).toHaveText('SM')
    await expect(failedAvatar).toHaveAttribute('aria-hidden', 'true')
    await expect(failedAvatar.locator('img')).toHaveCount(0)
    const validAvatar = card('Student Match 2').locator('.flow-peer-portrait img')
    await expect(validAvatar).toHaveJSProperty('naturalWidth', 1)
    await expect(validAvatar).toHaveCSS('object-fit', 'cover')
    await expect(card('Student Match 3').locator('.avatar')).toHaveText('SM')
  })
}

for (const width of [1440, 390]) {
  test(`navigation portrait follows the uploaded profile across upload, refresh and sign-in at ${width}px`, async ({ page }) => {
    await page.setViewportSize({ width, height: 900 })
    const first = '/uploads/profiles/11/profile-10.png'
    const updated = '/uploads/profiles/11/profile-11.png'
    await setupMockBackend(page, { authenticated: true, accountPicture: null, linkedPortrait: first })
    let profileReads = 0
    let firstImageReads = 0
    page.on('request', request => {
      if (request.method() !== 'GET') return
      const path = new URL(request.url()).pathname
      if (path === '/api/my/profile') profileReads++
      if (path === first) firstImageReads++
    })
    const header = page.getByRole('button', { name: 'Account menu', exact: true })
    const dock = page.getByRole('button', { name: 'You', exact: true })
    const avatar = header.locator('.avatar img')
    const dockAvatar = dock.locator('.avatar img')
    await page.goto('/welcome/dashboard')
    await expect(avatar).toHaveAttribute('src', first)
    await expect(avatar).toHaveJSProperty('naturalWidth', 1)
    await expect(avatar).toHaveCSS('object-fit', 'cover')
    if (width === 390) {
      await expect(dockAvatar).toHaveAttribute('src', first)
      await expect(dockAvatar).toHaveJSProperty('naturalWidth', 1)
      await expect(dockAvatar).toHaveCSS('object-fit', 'cover')
    }
    expect(profileReads).toBe(1)
    expect(firstImageReads).toBe(1)

    await (width === 390 ? dock : header).click()
    await page.getByRole('link', { name: 'My profile', exact: true }).click()
    const portrait = page.locator('.skybridge-portrait img')
    await expect(portrait).toHaveAttribute('src', first)
    await page.getByRole('button', { name: 'Academic & photographs' }).click()
    await page.locator('#upload-profile-photo').setInputFiles({
      name: 'replacement.png', mimeType: 'image/png', buffer: ONE_BY_ONE_PNG,
    })
    await expect(portrait).toHaveAttribute('src', updated)
    await expect(avatar).toHaveAttribute('src', updated)
    await expect(avatar).toHaveJSProperty('naturalWidth', 1)
    if (width === 390) await expect(dockAvatar).toHaveAttribute('src', updated)
    expect(profileReads).toBe(2)

    await page.reload()
    await expect(portrait).toHaveAttribute('src', updated)
    await expect(avatar).toHaveAttribute('src', updated)
    if (width === 390) await expect(dockAvatar).toHaveAttribute('src', updated)
    expect(profileReads).toBe(3)

    await header.click()
    await page.getByRole('button', { name: 'Sign out', exact: true }).click()
    await expect(page).toHaveURL(/\/welcome\/signin$/)
    await page.locator('#signin-email').fill('kasun@campus.invalid')
    await page.locator('#signin-password').fill('synthetic-password')
    await page.getByRole('button', { name: 'Sign in', exact: true }).click()
    await expect(page).toHaveURL(/\/welcome\/dashboard$/)
    await expect(avatar).toHaveAttribute('src', updated)
    if (width === 390) await expect(dockAvatar).toHaveAttribute('src', updated)
    expect(profileReads).toBe(4)
  })
}

test('mobile navigation uses initials when the authenticated profile has no portrait', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 900 })
  await setupMockBackend(page, { authenticated: true, accountPicture: null })
  await page.goto('/welcome/dashboard')
  for (const name of ['Account menu', 'You']) {
    const avatar = page.getByRole('button', { name, exact: true }).locator('.avatar')
    await expect(avatar).toBeVisible()
    await expect(avatar).toHaveText('KP')
    await expect(avatar.locator('img')).toHaveCount(0)
  }
})

for (const previous of ['failed', 'pending'] as const) {
  test(`UNI-QA-01-F002 account avatar accepts a new source after a ${previous} image`, async ({ page }) => {
    const oldUrl = '/uploads/profiles/11/profile-10.png'
    const release = deferred<void>()
    const settled = deferred<void>()
    await setupMockBackend(page, { authenticated: true, linkedPortrait: oldUrl })
    await page.route(`**${oldUrl}`, async route => {
      if (previous === 'pending') await release.promise
      await route.fulfill({ status: 404 }).catch(() => undefined)
      settled.resolve()
    })
    try {
      await page.goto('/welcome/profile', { waitUntil: 'domcontentloaded' })
      const avatar = page.getByRole('button', { name: 'Account menu' }).locator('.avatar')
      if (previous === 'failed') await expect(avatar).toHaveText('KP')
      else await expect(avatar.locator('img')).toHaveAttribute('src', oldUrl)
      await page.getByRole('button', { name: 'Academic & photographs' }).click()
      await page.locator('#upload-profile-photo').setInputFiles({
        name: 'replacement.png', mimeType: 'image/png', buffer: ONE_BY_ONE_PNG,
      })
      const replacement = avatar.locator('img')
      await expect(replacement).toHaveJSProperty('naturalWidth', 1)
      release.resolve()
      await settled.promise
      await expect(replacement).toHaveAttribute('src', '/uploads/profiles/11/profile-11.png')
      await expect(replacement).toHaveJSProperty('naturalWidth', 1)
    } finally {
      release.resolve()
    }
  })
}

test('UNI-QA-01-F003 confirms removal, preserves a failed photo and profile draft, and restores focus', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true, savedPhotos: true })
  const release = deferred<void>()
  const requested: (string | undefined)[] = []
  let fail = true
  await page.route('**/api/profile/me/*-photo', async route => {
    if (route.request().method() !== 'DELETE') return route.fallback()
    requested.push(route.request().headers()['if-match'])
    if (!fail) return route.fallback()
    await release.promise
    await route.fulfill({ status: 503, json: { message: 'Temporarily unavailable' } })
  })
  try {
    await page.goto('/welcome/profile')
    await page.locator('#prof-bio').fill('A local edit that should survive photo actions.')
    await page.getByRole('button', { name: 'Academic & photographs' }).click()
    const removePortrait = page.getByRole('button', { name: 'Remove portrait', exact: true })
    const confirmPortrait = page.getByRole('dialog', { name: 'Remove portrait?' })
    await removePortrait.press('Enter')
    await confirmPortrait.getByRole('button', { name: 'Cancel' }).click()
    await expect(removePortrait).toBeFocused()
    expect(requested).toEqual([])

    await removePortrait.click()
    await confirmPortrait.getByRole('button', { name: 'Remove portrait', exact: true }).click()
    await expect(page.getByRole('status').filter({ hasText: 'Removing portrait' })).toBeVisible()
    await expect(page.getByLabel('Upload profile photo')).toBeDisabled()
    await expect(removePortrait).toBeDisabled()
    await expect(page.locator('.skybridge-portrait img')).toBeVisible()
    release.resolve()
    await expect(page.getByRole('alert')).toContainText('We couldn’t confirm removal of your portrait.')
    await expect(page.locator('.skybridge-portrait img')).toBeVisible()

    fail = false
    await removePortrait.click()
    await confirmPortrait.getByRole('button', { name: 'Remove portrait', exact: true }).click()
    await expect(page.getByText('Portrait removed.')).toBeAttached()
    await expect(page.getByLabel('Upload profile photo')).toBeFocused()
    await expect(page.locator('.skybridge-portrait img')).toHaveCount(0)
    await expect(page.locator('.flow-account .avatar')).toHaveText('KP')
    await expect(page.locator('.skybridge-cover img')).toBeVisible()
    await page.getByRole('button', { name: 'Remove cover', exact: true }).click()
    await page.getByRole('dialog', { name: 'Remove cover?' }).getByRole('button', { name: 'Remove cover', exact: true }).click()
    await expect(page.getByRole('img', { name: 'No cover photograph' })).toBeVisible()
    await expect(page.locator('#prof-bio')).toHaveValue('A local edit that should survive photo actions.')
    expect(requested).toEqual([
      '"/uploads/profiles/11/profile-11.png"',
      '"/uploads/profiles/11/profile-11.png"',
      '"/uploads/profiles/11/cover-11.png"',
    ])
  } finally {
    release.resolve()
  }
})

test('UNI-QA-01-F003 offers no portrait removal for an account fallback', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true, accountPicture: 'https://example.invalid/avatar.png' })
  await page.route('https://example.invalid/avatar.png', route => route.fulfill({ contentType: 'image/png', body: ONE_BY_ONE_PNG }))
  await page.goto('/welcome/profile')
  await page.getByRole('button', { name: 'Academic & photographs' }).click()
  await expect(page.locator('.skybridge-portrait img')).toBeVisible()
  await expect(page.getByRole('button', { name: 'Remove portrait' })).toHaveCount(0)
})

test('F06 profile edit, safe URL validation, and PNG photo uploads', async ({ page }) => {
  const linkedPortrait = '/uploads/profiles/11/profile-10.png'
  await setupMockBackend(page, { authenticated: true, linkedPortrait })
  const profileWrites: unknown[] = []
  await page.route('**/api/my/profile', route => {
    if (route.request().method() === 'PUT') profileWrites.push(route.request().postDataJSON())
    return route.fallback()
  })
  await page.goto('/welcome/profile')

  const bio = 'Early riser looking for quiet roommates.'
  const facebook = page.getByLabel('Facebook profile URL')
  const save = page.getByRole('button', { name: 'Save profile' })
  await page.getByLabel('Short bio').fill(bio)
  await page.getByRole('button', { name: 'Contact preferences' }).click()
  for (const invalid of ['javascript:alert(1)', 'http://facebook.com/kasun', 'https://facebook.com.example.invalid/kasun']) {
    await facebook.fill(invalid)
    await save.click()
    await expect(facebook).toHaveAttribute('aria-invalid', 'true')
    await expect(facebook).toHaveAccessibleDescription('Enter a valid link from facebook.com using HTTPS.')
    await expect(facebook).toBeFocused()
    await expect(page.getByRole('alert').filter({ hasText: 'Enter a valid link from facebook.com using HTTPS.' })).toBeVisible()
    expect(profileWrites).toEqual([])
  }

  const valid = 'https://facebook.com/kasun.perera'
  await facebook.fill(valid)
  await save.click()
  await expect(page.getByText('Profile saved.')).toBeVisible()
  await expect(facebook).not.toHaveAttribute('aria-invalid', 'true')
  expect(profileWrites).toEqual([expect.objectContaining({ bio, facebookUrl: valid })])

  const portrait = page.locator('.skybridge-portrait img')
  const cover = page.getByRole('img', { name: 'Profile cover photograph' })
  const accountAvatar = page.getByRole('button', { name: 'Account menu' }).locator('img')
  const assertPhoto = async (image: typeof portrait, path: string) => {
    await expect(image).toHaveAttribute('src', path)
    await expect(image).toBeVisible()
    await expect.poll(() => image.evaluate((element: HTMLImageElement) => element.naturalWidth)).toBe(1)
    await image.evaluate((element: HTMLImageElement) => element.decode())
  }
  await assertPhoto(accountAvatar, linkedPortrait)

  await page.getByRole('button', { name: 'Academic & photographs', exact: true }).click()
  await page.locator('#upload-profile-photo').setInputFiles({
    name: 'avatar.png',
    mimeType: 'image/png',
    buffer: ONE_BY_ONE_PNG,
  })
  await expect(page.locator('.skybridge-upload-announcement').filter({ hasText: 'Profile photo updated.' })).toHaveAttribute('role', 'status')
  await expect(page.locator('.skybridge-photo-status')).toHaveCount(0)
  await assertPhoto(portrait, '/uploads/profiles/11/profile-11.png')
  await assertPhoto(accountAvatar, '/uploads/profiles/11/profile-11.png')

  await page.locator('#upload-cover-photo').setInputFiles({
    name: 'cover.png',
    mimeType: 'image/png',
    buffer: ONE_BY_ONE_PNG,
  })
  await expect(page.locator('.skybridge-upload-announcement').filter({ hasText: 'Cover photo updated.' })).toHaveAttribute('role', 'status')
  await expect(page.locator('.skybridge-photo-status')).toHaveCount(0)
  await assertPhoto(cover, '/uploads/profiles/11/cover-11.png')

  await page.reload()
  await expect(page.getByLabel('Short bio')).toHaveValue(bio)
  await page.getByRole('button', { name: 'Contact preferences' }).click()
  await expect(facebook).toHaveValue(valid)
  await assertPhoto(portrait, '/uploads/profiles/11/profile-11.png')
  await assertPhoto(accountAvatar, '/uploads/profiles/11/profile-11.png')
  await assertPhoto(cover, '/uploads/profiles/11/cover-11.png')
})

test.describe('F02 compact availability feedback', () => {
  test.use({ hasTouch: true, isMobile: true, reducedMotion: 'reduce' })
  for (const [width, height] of [[320, 568], [375, 667], [390, 664]] as const) {
    for (const theme of ['light', 'dark'] as const) {
      test(`${width}x${height} ${theme} keeps save feedback above the dock`, async ({ page }) => {
        await page.setViewportSize({ width, height })
        await page.addInitScript(value => localStorage.setItem('unimatelk-theme', value), theme)
        await setupMockBackend(page, { authenticated: true })
        const writes: string[] = []
        await page.route('**/api/my/roommate-availability', route => {
          if (route.request().method() !== 'PUT') return route.fallback()
          const { state } = route.request().postDataJSON()
          writes.push(state)
          return writes.length === 2 ? route.fulfill({ status: 503, json: {} }) : route.fulfill({ json: { state } })
        })
        await page.goto('/welcome/preferences')
        await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
        const form = page.getByRole('form', { name: 'Roommate availability' })
        const save = form.getByRole('button', { name: 'Save availability' })
        const status = form.getByRole('status')
        const alert = form.getByRole('alert')
        const paused = form.getByRole('radio', { name: 'Paused' })
        const dock = page.getByRole('navigation', { name: 'Application navigation' })

        async function checkFeedback(kind: 'paused' | 'error' | 'resumed') {
          const feedback = kind === 'error' ? alert : status
          if (kind === 'error') await expect(alert).toContainText('Couldn’t confirm the change')
          else await expect(status).toHaveText(`Roommate search ${kind}.`)
          const directory = process.env.ACC_D_SCREENSHOTS
          if (directory) await page.screenshot({ path: `${directory}/${width}x${height}-${theme}-${kind}.png` })
          const dockTop = (await dock.boundingBox())!.y
          for (const control of [save, feedback]) {
            await expect(control).toBeInViewport({ ratio: 1 })
            const box = (await control.boundingBox())!
            expect(box.y + box.height).toBeLessThanOrEqual(dockTop)
            expect(await control.evaluate(el => {
              const { left, top, width, height } = el.getBoundingClientRect()
              return el.contains(document.elementFromPoint(left + width / 2, top + height / 2))
            })).toBe(true)
          }
        }

        await form.getByText('Paused', { exact: true }).tap()
        await save.tap()
        await checkFeedback('paused')
        await expect(save).toBeDisabled()
        await paused.press('ArrowLeft')
        await expect(form.getByRole('radio', { name: 'Seeking roommate' })).toBeChecked()
        await page.keyboard.press('Tab')
        await expect(save).toBeFocused()
        await page.keyboard.press('Enter')
        await checkFeedback('error')
        await expect(save).toBeFocused()
        await expect(status).toBeEmpty()
        await page.keyboard.press('Space')
        await checkFeedback('resumed')
        await expect(save).toBeFocused()
        await expect(alert).toHaveCount(0)
        await expect(status).toHaveAttribute('aria-live', 'polite')
        expect(writes).toEqual(['PAUSED', 'SEEKING', 'SEEKING'])
        const axe = await new AxeBuilder({ page }).include('.living-availability')
          .withTags(['wcag2a', 'wcag2aa', 'wcag21aa', 'wcag22aa']).analyze()
        expect(axe.violations).toEqual([])
      })
    }
  }
})

for (const theme of ['light', 'dark'] as const) {
  for (const width of [390, 1440]) {
    test(`navbar keeps icon controls aligned with accessible labels at ${width}px in ${theme} mode`, async ({ page, browserName }) => {
      await page.setViewportSize({ width, height: 900 })
      await page.emulateMedia({ reducedMotion: 'reduce' })
      await page.addInitScript(value => localStorage.setItem('unimatelk-theme', value), theme)
      await setupMockBackend(page, { authenticated: true })
      await page.goto('/welcome/dashboard')

      const header = page.locator('.flow-header')
      const bell = header.getByRole('link', { name: 'Notifications', exact: true })
      const toggle = header.getByRole('button', { name: theme === 'light' ? 'Switch to dark theme' : 'Switch to light theme' })
      const account = header.getByRole('button', { name: 'Account menu', exact: true })
      for (const control of [bell, account]) {
        const label = control.locator('.app-sr-only')
        await expect(label).toHaveCSS('position', 'absolute')
        await expect(label).toHaveCSS('clip', 'rect(0px, 0px, 0px, 0px)')
        await expect(label).toHaveCSS('width', '1px')
      }
      const bellBox = (await bell.boundingBox())!
      const toggleBox = (await toggle.boundingBox())!
      const accountBox = (await account.boundingBox())!
      expect(bellBox.width).toBe(44)
      expect(accountBox.width).toBeLessThan(80)
      expect(toggleBox.x - bellBox.x - bellBox.width).toBeGreaterThan(0)
      expect(accountBox.x - toggleBox.x - toggleBox.width).toBeGreaterThan(0)
      const centerY = (box: typeof bellBox) => box.y + box.height / 2
      expect(Math.abs(centerY(toggleBox) - centerY(bellBox))).toBeLessThan(1)
      expect(Math.abs(centerY(accountBox) - centerY(bellBox))).toBeLessThan(1)
      await expect(account.locator('.avatar')).toBeVisible()

      // macOS WebKit uses Option-Tab for full keyboard navigation by default.
      const tab = browserName === 'webkit' && process.platform === 'darwin' ? 'Alt+Tab' : 'Tab'
      await bell.focus()
      await page.keyboard.press(tab)
      await expect(toggle).toBeFocused()
      await page.keyboard.press(tab)
      await expect(account).toBeFocused()
      expect(await account.evaluate(button => button.matches(':focus-visible'))).toBe(true)
      const trigger = width === 390 ? header.getByRole('button', { name: 'You' }) : account
      await trigger.focus()
      await page.keyboard.press('Space')
      const menu = header.getByRole('group', { name: 'Account options' })
      await expect(menu.getByRole('link', { name: 'My profile' })).toBeFocused()
      await page.keyboard.press('Escape')
      await expect(menu).toBeHidden()
      await expect(trigger).toBeFocused()
    })
  }
}

test('Living preferences opens from the account menu and saves a new rating', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  await page.goto('/welcome/dashboard')
  await page.getByRole('button', { name: 'Account menu' }).click()
  await page.getByRole('link', { name: 'Living preferences', exact: true }).click()
  await expect(page).toHaveURL(/\/welcome\/preferences$/)
  await expect(page.getByRole('status').filter({ hasText: 'Preferences configured' })).toContainText('5/7')
  const noise = page.getByRole('radiogroup', { name: 'Noise tolerance' })
  await expect(noise.getByRole('radio', { name: 'Not set' })).toBeChecked()
  await noise.getByText('Low noise', { exact: true }).click()
  await page.getByRole('button', { name: 'Save preferences' }).click()
  await expect(page.getByText('Roommate preferences saved.')).toBeVisible()
  await expect(page.getByRole('status').filter({ hasText: 'Preferences configured' })).toContainText('6/7')
})

test('Living preferences keyboard choices preserve unset, saved values and reset', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  await page.goto('/welcome/preferences')

  const count = page.getByRole('status').filter({ hasText: 'Preferences configured' })
  const noise = page.getByRole('radiogroup', { name: 'Noise tolerance' })
  const unset = noise.getByRole('radio', { name: 'Not set' })
  const reset = page.getByRole('button', { name: 'Reset changes' })
  await expect(count).toContainText('5/7')
  await expect(reset).toBeDisabled()
  await expect(page.getByRole('radiogroup', { name: 'Sleep schedule' }).getByRole('radio', { name: 'Not set' })).not.toBeChecked()
  await unset.focus()
  await unset.press('ArrowRight')
  await expect(noise.getByRole('radio', { name: 'Silent' })).toBeFocused()
  await expect(noise.getByRole('radio', { name: 'Silent' })).toBeChecked()
  await expect(count).toContainText('6/7')
  await noise.getByRole('radio', { name: 'Silent' }).press('ArrowLeft')
  await expect(unset).toBeChecked()
  await expect(reset).toBeDisabled()
  await noise.getByText('Moderate', { exact: true }).click()
  await reset.click()
  await expect(unset).toBeChecked()

  const alcohol = page.getByRole('radiogroup', { name: 'Alcohol tolerance' })
  await alcohol.getByText('No drinking', { exact: true }).click()
  await expect(count).toContainText('6/7')
  await page.getByRole('button', { name: 'Save preferences' }).click()
  await expect(page.getByText('Roommate preferences saved.')).toBeVisible()
  await page.reload()
  await expect(alcohol.getByRole('radio', { name: 'No drinking' })).toBeChecked()
  await expect(alcohol.getByRole('radio', { name: 'Not set' })).not.toBeChecked()
  await expect(unset).toBeChecked()
  await page.getByRole('link', { name: 'View matches' }).click()
  await expect(page).toHaveURL(/\/welcome\/discover$/)
})

test('Living preferences sends only edited fields and explicitly clears a saved answer', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  const writes: unknown[] = []
  await page.route('**/api/my/prefs', async (route) => {
    if (route.request().method() === 'PUT') writes.push(route.request().postDataJSON())
    await route.fallback()
  })
  await page.goto('/welcome/preferences')
  const sleep = page.getByRole('radiogroup', { name: 'Sleep schedule' })
  const save = page.getByRole('button', { name: 'Save preferences' })
  await expect(sleep.getByRole('radio', { name: 'Balanced' })).toBeChecked()
  await expect(save).toBeDisabled()

  await sleep.getByText('Not set', { exact: true }).click()
  await expect(sleep.getByRole('radio', { name: 'Not set' })).toBeChecked()
  await page.getByRole('button', { name: 'Reset changes' }).click()
  await expect(sleep.getByRole('radio', { name: 'Balanced' })).toBeChecked()
  await expect(save).toBeDisabled()
  expect(writes).toEqual([])

  await sleep.getByText('Not set', { exact: true }).click()
  await save.click()
  await expect(page.getByText('Roommate preferences saved.')).toBeVisible()
  expect(writes).toEqual([{ sleepSchedule: null }])
  await page.reload()
  await expect(sleep.getByRole('radio', { name: 'Not set' })).toBeChecked()
  await expect(page.getByRole('radio', { name: 'Very tidy' })).toBeChecked()
  await expect(page.getByRole('radio', { name: 'No smoking' })).toBeChecked()
  await expect(save).toBeDisabled()
})

test('Living preferences exposes loading, saving and errors accessibly', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  const load = deferred<void>()
  await page.route('**/api/my/prefs', async (route) => {
    await load.promise
    await route.fallback()
  })
  await page.goto('/welcome/preferences')
  await expect(page.getByRole('status').filter({ hasText: 'Loading preferences' })).toBeVisible()
  load.resolve()
  const noise = page.getByRole('radiogroup', { name: 'Noise tolerance' })
  await noise.getByText('Low noise', { exact: true }).click()

  const save = deferred<void>()
  await page.route('**/api/my/prefs', async (route) => {
    if (route.request().method() !== 'PUT') return route.fallback()
    await save.promise
    await route.fulfill({ status: 500, json: { message: 'Preferences could not be saved.' } })
  })
  await page.getByRole('button', { name: 'Save preferences' }).click()
  await expect(page.getByRole('button', { name: 'Saving preferences…' })).toBeDisabled()
  await expect(page.getByRole('button', { name: 'Reset changes' })).toBeDisabled()
  await expect(noise.getByRole('radio', { name: 'Moderate' })).toBeDisabled()
  save.resolve()
  await expect(page.getByRole('alert')).toContainText('Preferences could not be saved.')
  await expect(noise.getByRole('radio', { name: 'Low noise' })).toBeChecked()
  await expect(page.getByRole('button', { name: 'Save preferences' })).toBeEnabled()

  await page.route('**/api/my/prefs', route => route.fulfill({
    status: 503, json: { message: 'Preferences could not be loaded.' },
  }))
  await page.reload()
  await expect(page.getByRole('alert')).toContainText('Preferences could not be loaded.')
})

test('UNI-QA-01-F011 keeps the editor and count unavailable until an in-page retry succeeds', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  const initial = deferred<void>()
  let reads = 0
  let writes = 0
  await page.route('**/api/my/prefs', async route => {
    if (route.request().method() === 'PUT') {
      writes++
      return route.fallback()
    }
    const read = ++reads
    if (read === 1) await initial.promise
    if (read < 3) return route.fulfill({ status: 503, json: { message: 'Preferences are temporarily unavailable.' } })
    return route.fallback()
  })
  try {
    await page.goto('/welcome/preferences')
    const choices = page.getByRole('form', { name: 'Habits & household norms' }).getByRole('radiogroup')
    const count = page.getByText('Preferences configured', { exact: true })
    const save = page.getByRole('button', { name: 'Save preferences' })
    await expect(page.getByRole('status').filter({ hasText: 'Loading preferences' })).toBeVisible()
    await expect(choices).toHaveCount(0)
    await expect(count).toHaveCount(0)
    initial.resolve()
    const retry = page.getByRole('button', { name: 'Retry', exact: true })
    await expect(retry).toBeVisible()
    await expect(save).toHaveCount(0)
    await retry.click()
    await expect(retry).toBeVisible()
    await expect(page.getByRole('alert')).toContainText('Preferences are temporarily unavailable.')
    await expect(choices).toHaveCount(0)
    await expect(save).toHaveCount(0)
    expect(writes).toBe(0)
    await retry.click()
    await expect(choices).toHaveCount(7)
    await expect(page.getByRole('status').filter({ hasText: 'Preferences configured' })).toContainText('5/7')
    await expect(page.getByRole('radio', { name: 'No smoking' })).toBeChecked()
    const noise = page.getByRole('radiogroup', { name: 'Noise tolerance' })
    await expect(noise.getByRole('radio', { name: 'Not set' })).toBeChecked()
    expect(writes).toBe(0)
    await noise.getByText('Low noise', { exact: true }).click()
    await save.click()
    await expect(page.getByText('Roommate preferences saved.')).toBeVisible()
    await page.reload()
    await expect(noise.getByRole('radio', { name: 'Low noise' })).toBeChecked()
    await expect(page.getByRole('status').filter({ hasText: 'Preferences configured' })).toContainText('6/7')
    expect(writes).toBe(1)
  } finally { initial.resolve() }
})

test('UNI-QA-01-F011 a stale initial read cannot replace a newer draft', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  const started = deferred<void>()
  const release = deferred<void>()
  const settled = deferred<void>()
  await page.route('**/api/my/prefs', async route => {
    started.resolve()
    await release.promise
    await route.fulfill({ json: { noiseTolerance: 5, smokingOk: true } }).catch(() => undefined)
    settled.resolve()
  }, { times: 1 })
  try {
    await page.goto('/welcome/preferences')
    await started.promise
    await page.getByRole('link', { name: 'View matches' }).click()
    await page.getByRole('link', { name: 'Adjust preferences' }).click()
    const noise = page.getByRole('radiogroup', { name: 'Noise tolerance' })
    await noise.getByText('Low noise', { exact: true }).click()
    release.resolve()
    await settled.promise
    await expect(noise.getByRole('radio', { name: 'Low noise' })).toBeChecked()
    await expect(page.getByRole('radio', { name: 'No smoking' })).toBeChecked()
    await page.getByRole('button', { name: 'Reset changes' }).click()
    await expect(noise.getByRole('radio', { name: 'Not set' })).toBeChecked()
  } finally { release.resolve() }
})

test('Living preferences passes focused accessibility checks in both themes', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  await page.goto('/welcome/preferences')
  await page.emulateMedia({ reducedMotion: 'reduce' })
  for (const [width, height] of [[1366, 768], [390, 844], [320, 568]] as const) {
    await page.setViewportSize({ width, height })
    for (const mode of ['dark', 'light']) {
      const html = page.locator('html')
      if (await html.getAttribute('data-theme') !== mode) {
        await page.getByRole('button', { name: `Switch to ${mode} theme` }).click()
      }
      await expect(html).toHaveAttribute('data-theme', mode)
      await expect(page.getByRole('form', { name: 'Habits & household norms' }).getByRole('radiogroup')).toHaveCount(7)
      await expect(page.getByRole('form', { name: 'Roommate availability' })
        .getByRole('radio', { name: 'Seeking roommate' })).toBeChecked()
      expect(await html.evaluate(element => element.scrollWidth)).toBe(width)
      const axe = await new AxeBuilder({ page }).include('.living-preferences')
        .withTags(['wcag2a', 'wcag2aa', 'wcag21aa', 'wcag22aa']).analyze()
      expect(axe.violations, `${width}px ${mode}`).toEqual([])
    }
  }
})

for (const failedSources of [['friends'], ['incoming'], ['outgoing'], ['friends', 'incoming', 'outgoing']]) {
  test(`UNI-QA-01-F010 Discover retries unavailable ${failedSources.join(', ')} relationships`, async ({ page }) => {
    await setupMockBackend(page, { authenticated: true })
    let failed = true
    const results = {
      friends: [{ id: 20 }],
      incoming: [{ fromUserId: 21, status: 'PENDING', purpose: 'SOCIAL' }],
      outgoing: [{ toUserId: 22, status: 'PENDING', purpose: 'ROOMMATE' }],
    }
    for (const [source, rows] of Object.entries(results)) {
      const path = source === 'friends' ? 'friends' : 'requests/' + source
      await page.route('**/api/' + path, route => failed && failedSources.includes(source)
        ? route.fulfill({ status: 503, json: {} })
        : route.fulfill({ json: rows }))
    }
    await page.goto('/welcome/discover')
    const tile = (index: number) => page.getByRole('article').filter({
      has: page.getByRole('heading', { name: `Student Match ${index}`, exact: true }),
    })
    const retry = page.getByRole('button', { name: 'Retry relationship check' })
    await expect(retry).toBeVisible()
    await expect(tile(4).getByText('Relationship unavailable')).toBeVisible()
    await expect(page.getByRole('button', { name: 'Send request to be roommates' })).toHaveCount(0)
    if (!failedSources.includes('friends')) await expect(tile(1).getByRole('link', { name: 'Open chat' })).toBeVisible()
    if (failedSources.length === 1 && failedSources[0] === 'outgoing') {
      await expect(tile(2).getByRole('link', { name: 'Respond' })).toBeVisible()
    }
    await retry.click()
    await expect(retry).toBeVisible()
    await expect(tile(4).getByText('Relationship unavailable')).toBeVisible()
    failed = false
    await retry.click()
    await expect(tile(1).getByRole('link', { name: 'Open chat' })).toBeVisible()
    await expect(tile(2).getByRole('link', { name: 'Respond' })).toBeVisible()
    await expect(tile(3).getByText('Requested', { exact: true })).toBeVisible()
    await expect(tile(4).getByRole('button', { name: 'Send request to be roommates' })).toBeVisible()
    await expect(retry).toHaveCount(0)
  })
}

test('UNI-QA-01-F010 an earlier pending read cannot overwrite a retry', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  const release = deferred<void>()
  const settled = deferred<void>()
  let failFriends = true
  let outgoingReads = 0
  await page.route('**/api/friends', route => route.fulfill(failFriends ? { status: 503, json: {} } : { json: [] }))
  await page.route('**/api/requests/outgoing', async route => {
    if (++outgoingReads > 1) return route.fulfill({ json: [] })
    await release.promise
    await route.fulfill({ json: [{ toUserId: 20, status: 'PENDING' }] }).catch(() => undefined)
    settled.resolve()
  })
  try {
    await page.goto('/welcome/discover')
    const tile = page.getByRole('article').filter({ has: page.getByRole('heading', { name: 'Student Match 1', exact: true }) })
    await expect(tile.getByText('Relationship unavailable')).toBeVisible()
    failFriends = false
    await page.getByRole('button', { name: 'Retry relationship check' }).click()
    await expect(tile.getByRole('button', { name: 'Send request to be roommates' })).toBeVisible()
    release.resolve()
    await settled.promise
    await expect(tile.getByRole('button', { name: 'Send request to be roommates' })).toBeVisible()
    await expect(tile.getByText('Requested', { exact: true })).toHaveCount(0)
  } finally { release.resolve() }
})

test('UNI-QA-01-F010 an earlier session cannot publish a delayed relationship read', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  const release = deferred<void>()
  const settled = deferred<void>()
  await page.route('**/api/friends', async route => {
    await release.promise
    await route.fulfill({ json: [{ id: 20 }] }).catch(() => undefined)
    settled.resolve()
  }, { times: 1 })
  try {
    await page.goto('/welcome/discover')
    await expect(page.getByText('Checking relationship…').first()).toBeVisible()
    await expect(page.getByRole('button', { name: 'Send request to be roommates' })).toHaveCount(0)
    await page.getByRole('button', { name: 'Account menu' }).click()
    await page.getByRole('button', { name: 'Sign out', exact: true }).click()
    await expect(page).toHaveURL(/\/welcome\/signin/)
    await page.getByLabel('Email').fill('new-session@campus.invalid')
    await page.getByLabel('Password', { exact: true }).fill('ValidPass123!')
    await page.getByRole('button', { name: 'Sign in', exact: true }).click()
    await expect(page).toHaveURL(/\/welcome\/dashboard/)
    await page.getByRole('link', { name: 'Discover roommates' }).click()
    const tile = page.getByRole('article').filter({ has: page.getByRole('heading', { name: 'Student Match 1', exact: true }) })
    await expect(tile.getByRole('button', { name: 'Send request to be roommates' })).toBeVisible()
    release.resolve()
    await settled.promise
    await expect(tile.getByRole('link', { name: 'Open chat' })).toHaveCount(0)
  } finally { release.resolve() }
})

test('F08 discovery filters, Why matched modal, send request, pagination, and F06 contact privacy', async ({ page }) => {
  const tracker = await setupMockBackend(page, { authenticated: true, contactVisiblePeer: false })
  await page.goto('/welcome/discover')

  await expect(page.getByText('Page 1 of 2', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: 'Next page' }).click()
  await expect(page.getByText('Page 2 of 2', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: 'Previous page' }).click()
  await expect(page.getByText('Page 1 of 2', { exact: true })).toBeVisible()

  await page.getByRole('textbox', { name: 'Keyword', exact: true }).fill('Achini')
  await page.getByLabel('Campus').fill('University of Colombo')
  await page.getByRole('button', { name: 'Search roommates', exact: true }).click()

  await expect(page).toHaveURL(/keyword=Achini/)
  await expect(page.getByText('Showing 1 of 1 eligible students')).toBeVisible()
  await expect(page.getByRole('heading', { name: 'Achini Jayawardena' })).toBeVisible()
  expect(tracker.getLastFeedUrl()).toContain('keyword=Achini')

  await page.getByRole('button', { name: 'Why matched' }).click()
  const dialog = page.getByRole('dialog')
  await expect(dialog).toBeVisible()
  await expect(dialog).toContainText('Similar sleep schedule')
  await dialog.getByRole('button', { name: /Close/ }).click()

  const roommateRequest = page.waitForRequest((request) => request.method() === 'POST' && request.url().endsWith('/api/requests/24'))
  await page.getByRole('button', { name: 'Send request to be roommates' }).click()
  expect((await roommateRequest).postDataJSON()).toEqual({ purpose: 'ROOMMATE' })
  await expect(page.getByText('Requested', { exact: true })).toBeVisible()

  await page.getByRole('link', { name: 'View profile: Achini Jayawardena' }).click()
  await expect(page).toHaveURL(/\/welcome\/people\/24$/)
  await expect(page.getByText(/Contact details are hidden/i)).toBeVisible()
})

test('QA02 comparison coverage separates unavailable scores from genuine zero and uses fresh explanations', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  await page.route('**/api/matches/feed?*', route => route.fulfill({ json: {
    items: [
      { userId: 20, name: 'Zero fixture', matchPercent: 0, comparablePreferenceCount: 3, totalPreferenceCount: 7, whyMatched: [] },
      { userId: 21, name: 'Unset fixture', matchPercent: null, comparablePreferenceCount: 0, totalPreferenceCount: 7, whyMatched: [] },
    ], page: 0, size: 9, total: 2,
  } }))
  await page.route('**/api/matches/explain/20', route => route.fulfill({ json: {
    userId: 20, matchPercent: null, comparablePreferenceCount: 2, totalPreferenceCount: 7, whyMatched: ['Similar sleep schedule'],
  } }))

  await page.goto('/welcome/dashboard')
  const suggestions = page.getByRole('region', { name: 'Roommate suggestions' })
  await expect(suggestions.getByText('0% match', { exact: true })).toBeVisible()
  await expect(suggestions.getByRole('link', { name: /Zero fixture.*0% match.*3 of 7 living preferences compared/ })).toBeVisible()
  await expect(suggestions.getByRole('link', { name: /Unset fixture.*Insufficient preference data.*0 of 7 living preferences compared/ })).toBeVisible()
  await expect(suggestions.getByText('Insufficient data', { exact: true })).toBeVisible()

  await page.goto('/welcome/discover')
  const zero = page.locator('.gallery-tile').filter({ hasText: 'Zero fixture' })
  const unset = page.locator('.gallery-tile').filter({ hasText: 'Unset fixture' })
  await expect(zero.getByText('0% match', { exact: true })).toBeVisible()
  await expect(unset.getByText('Insufficient data', { exact: true })).toBeVisible()
  await expect(unset.getByRole('button', { name: 'Why matched' })).toHaveAccessibleDescription(
    'Insufficient preference data. 0 of 7 preferences compared',
  )
  const why = zero.getByRole('button', { name: 'Why matched' })
  await expect(why).toHaveAccessibleDescription('0% match. 3 of 7 preferences compared · Based on shared answers')
  await why.focus()
  await page.keyboard.press('Enter')
  const dialog = page.getByRole('dialog')
  await expect(dialog.getByText('Limited preference data', { exact: true })).toBeVisible()
  await expect(dialog.getByText('2 of 7 preferences compared')).toBeVisible()
  await expect(dialog.getByText('Similar sleep schedule')).toBeVisible()
  await expect(dialog.getByText(/0%|null%/)).toHaveCount(0)
})

test('student profiles send explicit friend requests and Requests labels the purpose', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  await page.goto('/welcome/people/24')
  const friendRequest = page.waitForRequest((request) => request.method() === 'POST' && request.url().endsWith('/api/requests/24'))
  await page.getByRole('button', { name: 'Send friend request' }).click()
  expect((await friendRequest).postDataJSON()).toEqual({ purpose: 'SOCIAL' })
  await expect(page.getByText('Request pending', { exact: true })).toBeVisible()
  await page.goto('/welcome/requests')
  await page.getByRole('link', { name: 'Sent', exact: true }).click()
  const sent = page.getByRole('article').filter({ hasText: 'Achini Jayawardena' })
  await expect(sent.getByText('Friend request', { exact: true })).toBeVisible()
  await expect(sent).toHaveAccessibleDescription(/Friend request.*Awaiting response.*Sent /)
})

function circleRequest(id: number, name: string, purpose: MatchRequestDto['purpose']): MatchRequestDto {
  return { id, fromUserId: id + 20, fromName: name, toUserId: 11, toName: 'Kasun Perera', purpose,
    status: 'PENDING', createdAt: '2026-11-20T12:00:00Z' }
}

test('Social Circle shows supported friend data, chat access, and navigable request views', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  await page.route('**/api/friends', route => route.fulfill({ json: [{ id: 24, name: 'Connected Student', status: 'ACTIVE' }] }))
  await page.route('**/api/chat/rooms', route => route.fulfill({ json: [{ roomId: 41, otherUserId: 24 }] }))
  await page.route('**/api/requests/incoming', route => route.fulfill({ json: [circleRequest(2, 'Historical Student', null)] }))
  await page.goto('/welcome/friends')
  const nav = page.getByRole('navigation', { name: 'Connections pages' })
  await expect(page.getByRole('heading', { name: 'Friends · 1' })).toBeVisible()
  const friend = page.getByRole('article', { name: 'Connected Student' })
  await expect(friend).toHaveAccessibleDescription(/Connection/)
  await expect(friend.getByRole('link', { name: 'Connected Student', exact: true })).toHaveAttribute('href', '/welcome/people/24')
  await expect(friend.getByRole('link', { name: 'Message Connected Student' })).toHaveAttribute('href', '/welcome/messages/41')
  await expect(friend).toHaveCSS('aspect-ratio', '4 / 5')
  await nav.getByRole('link', { name: 'Incoming' }).click()
  await expect(page.getByText('Older request', { exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Accept' })).toHaveCount(0)
  await expect(page.getByRole('button', { name: 'Decline' })).toBeVisible()
  await expect(page.getByRole('link', { name: /Open chat/ })).toHaveCount(0)
  await nav.getByRole('link', { name: 'Sent' }).click()
  await expect(nav.getByRole('link', { name: 'Sent' })).toHaveAttribute('aria-current', 'page')
  await expect(page.getByRole('heading', { name: 'No pending requests.' })).toBeVisible()
  await page.reload()
  await expect(nav.getByRole('link', { name: 'Sent' })).toHaveAttribute('aria-current', 'page')
  await page.goBack()
  await expect(nav.getByRole('link', { name: 'Incoming' })).toHaveAttribute('aria-current', 'page')
})

test('Social Circle waits for confirmed accept and guards duplicate actions', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  const item = circleRequest(3, 'Roommate Student', 'ROOMMATE')
  let confirmed = false
  let writes = 0
  const response = deferred<void>()
  const started = deferred<void>()
  await page.route('**/api/requests/incoming', route => route.fulfill({ json: confirmed ? [] : [item] }))
  await page.route('**/api/requests/3/accept', async route => {
    writes++
    started.resolve()
    await response.promise
    confirmed = true
    await route.fulfill({ json: { ...item, status: 'ACCEPTED' } })
  })
  await page.route('**/api/chat/rooms', route => route.fulfill({ json: [{ roomId: 42, otherUserId: item.fromUserId }] }))
  try {
    await page.goto('/welcome/requests')
    const accept = page.getByRole('button', { name: 'Accept', exact: true })
    await accept.focus()
    await accept.press('Enter')
    await started.promise
    const accepting = page.getByRole('button', { name: 'Accepting…' })
    await expect(accepting).toBeDisabled()
    await accepting.press('Enter')
    await expect(page.getByText(/Accepted roommate request/)).toHaveCount(0)
    response.resolve()
    await expect(page.getByText(/Accepted roommate request from Roommate Student/)).toBeVisible()
    await expect(page.getByRole('link', { name: 'Message Roommate Student' })).toHaveAttribute('href', '/welcome/messages/42')
    await expect(page.getByRole('heading', { name: /^Incoming requests/ })).toBeFocused()
    expect(writes).toBe(1)
  } finally {
    response.resolve()
  }
})

test('Social Circle reconciles a failed cancel without replaying the write', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  const sent = { ...circleRequest(4, 'Kasun Perera', 'SOCIAL'), fromUserId: 11, toUserId: 24, toName: 'Sent Student' }
  let reads = 0
  let writes = 0
  const release = deferred<void>()
  await page.route('**/api/requests/outgoing', async route => {
    if (++reads > 1) await release.promise
    await route.fulfill({ json: [sent] })
  })
  await page.route('**/api/requests/4', async route => {
    writes++
    expect(route.request().method()).toBe('DELETE')
    await route.fulfill({ status: 503, json: { message: 'Temporary failure' } })
  })
  try {
    await page.goto('/welcome/requests?view=sent')
    const cancel = page.getByRole('button', { name: 'Cancel request' })
    await cancel.click()
    await expect(page.getByRole('alert')).toContainText('couldn’t confirm')
    await expect(cancel).toBeDisabled()
    await expect(page.getByText('Awaiting response', { exact: true })).toBeVisible()
    release.resolve()
    await expect(cancel).toBeEnabled()
    expect(writes).toBe(1)
    expect(reads).toBe(2)
  } finally {
    release.resolve()
  }
})

test('Social Circle keeps stale reads out of the active view and retries list errors', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  const before = deferred<void>()
  const release = deferred<void>()
  let fail = true
  await page.route('**/api/requests/incoming', async route => {
    before.resolve()
    await release.promise
    await route.fulfill({ json: [circleRequest(5, 'Obsolete Student', 'SOCIAL')] }).catch(() => undefined)
  })
  await page.route('**/api/requests/outgoing', route => fail ? route.fulfill({ status: 503, json: {} }) : route.fulfill({ json: [] }))
  try {
    await page.goto('/welcome/requests')
    await before.promise
    await expect(page.getByRole('main').getByRole('status')).toHaveText('Loading connections…')
    await page.getByRole('link', { name: 'Sent', exact: true }).click()
    await expect(page.getByRole('heading', { name: 'Couldn’t load your connections.' })).toBeVisible()
    await expect(page.getByRole('heading', { name: 'No pending requests.' })).toHaveCount(0)
    release.resolve()
    fail = false
    await page.getByRole('button', { name: 'Retry' }).click()
    await expect(page.getByRole('heading', { name: 'No pending requests.' })).toBeVisible()
    await expect(page.getByText('Obsolete Student')).toHaveCount(0)
  } finally {
    release.resolve()
  }
})

const VIEWPORTS = [
  [320, 568], [375, 667], [390, 844], [393, 852], [768, 1024], [1024, 768],
  [1280, 650], [1366, 600], [1440, 750], [1440, 900], [1536, 740], [2560, 1440],
] as const

for (const [width, height] of VIEWPORTS) {
  test(`dashboard layout and typography bounds hold at ${width} × ${height}`, async ({ page }) => {
    await setupMockBackend(page, { authenticated: true })
    await page.setViewportSize({ width, height })
    await page.goto('/welcome/dashboard')
    await expect(page.getByRole('heading', { level: 1 })).toBeVisible()

    const metrics = await page.evaluate(() => {
      const h1 = document.querySelector('h1')
      const h2 = document.querySelector('#flow-suggestions-title')
      const body = document.body
      return {
        headerCount: document.querySelectorAll('header').length,
        scrollWidth: document.documentElement.scrollWidth,
        clientWidth: document.documentElement.clientWidth,
        h1Size: h1 ? Number.parseFloat(getComputedStyle(h1).fontSize) : 0,
        h2Size: h2 ? Number.parseFloat(getComputedStyle(h2).fontSize) : 0,
        bodySize: Number.parseFloat(getComputedStyle(body).fontSize),
      }
    })

    expect(metrics.headerCount).toBe(1)
    expect(metrics.scrollWidth).toBe(metrics.clientWidth)
    expect(metrics.bodySize).toBeGreaterThanOrEqual(14)
    expect(metrics.bodySize).toBeLessThanOrEqual(16)
    if (width < 640) {
      expect(metrics.h1Size).toBeGreaterThanOrEqual(38)
      expect(metrics.h1Size).toBeLessThanOrEqual(57)
      expect(metrics.h2Size).toBeGreaterThanOrEqual(18)
      expect(metrics.h2Size).toBeLessThanOrEqual(22)
    } else if (width >= 1024) {
      expect(metrics.h1Size).toBeGreaterThanOrEqual(52)
      expect(metrics.h1Size).toBeLessThanOrEqual(86)
      expect(metrics.h2Size).toBeGreaterThanOrEqual(18)
      expect(metrics.h2Size).toBeLessThanOrEqual(28)
    }
  })
}

test('FU01 Dashboard suggestions keep score and identity readable across the supported widths', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  await page.emulateMedia({ reducedMotion: 'reduce' })
  const student = {
    campus: 'Synthetic University of Applied Science and Community Research',
    yearOfStudy: 4,
    totalPreferenceCount: 7,
    whyMatched: [],
  }
  const complete = { ...student, userId: 20, name: 'Alexandra Genevieve Samarawickrama',
    matchPercent: 100, comparablePreferenceCount: 7, profilePhotoPath: '/uploads/profiles/20/profile-20.png' }
  const limited = { ...student, userId: 21, name: 'Priya Longname', matchPercent: null, comparablePreferenceCount: 2,
    profilePhotoPath: '/uploads/profiles/21/profile-21.png' }
  const zero = { ...student, userId: 22, name: 'Jordan Taylor', matchPercent: 0, comparablePreferenceCount: 3 }
  let items: MatchCard[] = [complete, limited, zero]
  let unavailable = false
  await page.route('**/api/matches/feed?*', route => unavailable ? route.fulfill({ status: 503, json: {} })
    : route.fulfill({ json: { items } }))
  await page.route('**/uploads/profiles/21/profile-21.png', route => route.fulfill({ status: 404 }))
  await page.goto('/welcome/dashboard')
  const region = page.getByRole('region', { name: 'Roommate suggestions' })
  await expect(region.getByRole('heading', { level: 3 })).toHaveText([complete.name, limited.name, zero.name])
  await expect(region.getByText('100% match', { exact: true })).toBeVisible()
  await expect(region.getByText('0% match', { exact: true })).toBeVisible()
  await expect(region.getByText('Limited data', { exact: true })).toBeVisible()
  for (const [name, label, status, count] of [
    [complete.name, '100% match', '100% match', 7],
    [limited.name, 'Limited data', 'Limited preference data', 2],
    [zero.name, '0% match', '0% match', 3],
  ] as const) {
    const card = region.getByRole('link', { name: new RegExp(name) })
    await expect(card.locator('.flow-peer-identity > :not(.app-sr-only)')).toHaveText([name, label])
    await expect(card).toHaveAccessibleName(new RegExp(`${name}.*${student.campus}.*Year 4.*${status}.*${count} of 7 living preferences compared`))
  }
  await expect(region.locator('.flow-peer-portrait img')).toHaveJSProperty('naturalWidth', 1)
  await expect(region.locator('.avatar').filter({ hasText: /^PL$/ })).toBeVisible()
  for (const [width, height, expectedCardWidth, nameSize, matchSize] of [
    [1440, 900, 176, 15, 13], [1366, 768, 144.3, 13.8, 12.05],
    [1366, 600, 112, 13, 11.5], [1024, 768, 144.3, 13.8, 12.05],
    [768, 1024, 152, 13, 11.5], [390, 844, 110.3, 13, 11.5], [320, 568, 89.3, 13, 11.5],
  ] as const) {
    await page.setViewportSize({ width, height })
    for (const theme of ['dark', 'light']) {
      const html = page.locator('html')
      if (await html.getAttribute('data-theme') !== theme) {
        await page.getByRole('button', { name: 'Switch to ' + theme + ' theme' }).click()
      }
      await expect(html).toHaveAttribute('data-theme', theme)
      expect(await html.evaluate(element => element.scrollWidth)).toBe(width)
      const accessibleDetails = region.locator('.flow-peer .app-sr-only').first()
      await expect(accessibleDetails).toHaveCSS('position', 'absolute')
      await expect(accessibleDetails).toHaveCSS('clip-path', 'inset(50%)')
      await expect(region.getByRole('heading', { name: complete.name })).toHaveCSS('color', 'rgb(255, 249, 245)')
      await expect(region.getByText('Limited data', { exact: true })).toHaveCSS('color', 'rgb(255, 249, 245)')
      const sizes = await region.locator('.flow-peer').evaluateAll(cards =>
        cards.map(card => {
          const { x, y, width, height, bottom } = card.getBoundingClientRect()
          const portrait = card.querySelector('.avatar')!.getBoundingClientRect()
          const details = card.querySelector('.flow-peer-identity')!.getBoundingClientRect()
          const nameSize = parseFloat(getComputedStyle(card.querySelector('h3')!).fontSize)
          const matchSize = parseFloat(getComputedStyle(card.querySelector('.flow-match')!).fontSize)
          return { x, y, width, height, bottom, portrait: portrait.toJSON(), detailsBottom: details.bottom, nameSize, matchSize }
        }))
      expect(sizes).toHaveLength(3)
      for (const [index, size] of sizes.entries()) {
        expect(size.portrait).toMatchObject({ x: size.x, y: size.y, width: size.width, height: size.height })
        expect(size.detailsBottom).toBeCloseTo(size.bottom)
        expect(size.width / size.height).toBeCloseTo(4 / 5)
        expect(size.width).toBeCloseTo(expectedCardWidth, 0)
        expect(size.nameSize).toBeCloseTo(nameSize, 1)
        expect(size.matchSize).toBeCloseTo(matchSize, 1)
        const previous = sizes[index - 1]
        if (previous) {
          expect(size.y).toBeCloseTo(previous.y)
          expect(size.x - (previous.x + previous.width)).toBeCloseTo(width <= 576 ? 10 : 12)
        }
      }
      if ([900, 768].includes(height)) expect(sizes.every(card => card.y >= 0 && card.bottom <= height)).toBe(true)
    }
  }
  const link = region.getByRole('link', { name: new RegExp(complete.name) })
  await page.keyboard.press('Tab')
  await link.focus()
  await expect(link).toBeFocused()
  await expect(link).toHaveCSS('outline-style', 'solid')
  await expect(link).toHaveAttribute('href', '/welcome/people/20')
  items = [{ ...zero, yearOfStudy: 0, matchPercent: null, comparablePreferenceCount: 0 }]
  await page.reload()
  await expect(region.getByRole('heading', { level: 3 })).toHaveCount(1)
  await expect(region.getByText('Insufficient data', { exact: true })).toBeVisible()
  await expect(region.getByRole('link', { name: new RegExp(zero.name) })).toHaveAccessibleName(
    `${zero.name} ${student.campus}. Insufficient preference data. 0 of 7 living preferences compared`,
  )
  items = []
  await page.reload()
  await expect(region.getByText('No roommate suggestions yet.')).toBeVisible()
  unavailable = true
  await page.reload()
  await expect(region.getByText('Suggestions are unavailable right now.')).toBeVisible()
})

test('FU08 Dashboard keeps the ranked zero-to-five response and requests only five', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  await page.setViewportSize({ width: 2560, height: 1440 })
  const matches = Array.from({ length: 5 }, (_, index) => ({
    userId: 20 + index, name: `Ranked student ${index + 1}`, matchPercent: 100 - index,
    comparablePreferenceCount: 7, totalPreferenceCount: 7, whyMatched: [],
  }))
  let returned = 0
  await page.route('**/api/matches/feed?*', route => {
    const params = new URL(route.request().url()).searchParams
    expect(params.get('page')).toBe('0')
    expect(params.get('size')).toBe('5')
    return route.fulfill({ json: { items: matches.slice(0, returned), total: returned, page: 0, size: 5 } })
  })
  const region = page.getByRole('region', { name: 'Roommate suggestions' })
  for (returned = 0; returned <= matches.length; returned++) {
    await page.goto('/welcome/dashboard')
    if (returned === 0) {
      await expect(region.getByText('No roommate suggestions yet.')).toBeVisible()
      await expect(region.getByRole('link', { name: 'View all' })).toHaveCount(0)
    } else {
      await expect(region.getByRole('heading', { level: 3 })).toHaveText(matches.slice(0, returned).map(item => item.name))
    }
  }
})

test('FU08 Dashboard resizes the ranked prefix without refetching and retains keyboard focus', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  await page.setViewportSize({ width: 2560, height: 1440 })
  await page.emulateMedia({ reducedMotion: 'reduce' })
  const matches = Array.from({ length: 5 }, (_, index) => ({
    userId: 20 + index, name: `Ranked student ${index + 1}`, matchPercent: 100 - index,
    comparablePreferenceCount: 7, totalPreferenceCount: 7, whyMatched: [],
  }))
  let reads = 0
  await page.route('**/api/matches/feed?*', route => {
    reads++
    return route.fulfill({ json: { items: matches, total: 6, page: 0, size: 5 } })
  })
  await page.goto('/welcome/dashboard')
  const region = page.getByRole('region', { name: 'Roommate suggestions' })
  const checkPrefix = async (count: number) => {
    await expect(region.getByRole('heading', { level: 3 })).toHaveText(matches.slice(0, count).map(item => item.name))
    expect(await region.locator('.flow-peer').evaluateAll(cards => cards.every(card =>
      card.getBoundingClientRect().top === cards[0]?.getBoundingClientRect().top))).toBe(true)
  }
  await checkPrefix(5)
  await region.getByRole('link', { name: /Ranked student 5/ }).focus()
  const list = region.getByRole('list')
  for (const available of [927.875, 928, 927.875, 928]) {
    await list.evaluate((element, width) => { element.style.width = `${width}px` }, available)
    await checkPrefix(available < 928 ? 4 : 5)
    await expect(region.getByRole('link', { name: /Ranked student 4/ })).toBeFocused()
  }
  await list.evaluate(element => { element.style.removeProperty('width') })
  for (const [width, height, count] of [[1440, 900, 4], [1366, 768, 5], [1024, 768, 3], [390, 844, 3], [2560, 1440, 5]] as const) {
    await page.setViewportSize({ width, height })
    await checkPrefix(count)
  }
  expect(reads).toBe(1)
  await expect(region.getByRole('link', { name: 'View all' })).toHaveAttribute('href', '/welcome/discover')
  await region.getByRole('link', { name: /Ranked student 5/ }).press('Enter')
  await expect(page).toHaveURL(/\/welcome\/people\/24$/)
})

for (const mode of ['light', 'dark'] as const) {
  test(`WCAG 2.2 AA axe audit and runtime errors stay clean across app routes in ${mode} mode`, async ({ page }) => {
    const errors: string[] = []
    page.on('pageerror', (err) => errors.push(err.message))
    page.on('console', (msg) => {
      if (msg.type() === 'error') errors.push(msg.text())
    })

    await page.addInitScript(value => localStorage.setItem('unimatelk-theme', value), mode)
    await page.emulateMedia({ colorScheme: mode, reducedMotion: 'reduce' })
    await setupMockBackend(page, { authenticated: false })
    await page.goto('/welcome/signin')
    await expect(page.locator('html')).toHaveAttribute('data-theme', mode)

    let axe = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21aa', 'wcag22aa']).analyze()
    expect(axe.violations).toEqual([])

    // Clear the expected 401 status console log from the anonymous /api/me check on /signin
    errors.length = 0
    await setupMockBackend(page, { authenticated: true })
    for (const route of ['/welcome/dashboard', '/welcome/profile', '/welcome/preferences', '/welcome/discover', '/welcome/people/24']) {
      await page.goto(route)
      await expect(page.getByRole('heading', { level: 1 })).toBeVisible()
      axe = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21aa', 'wcag22aa']).analyze()
      expect(axe.violations, `Axe violations on ${route} in ${mode} mode`).toEqual([])
    }

    expect(errors).toEqual([])
  })
}

test('F08 mobile search sheet applies and resets, while Escape cancels drafts and restores focus', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/welcome/discover')

  const toggle = page.getByRole('button', { name: /^Filters/ })
  const sheet = page.getByRole('dialog', { name: 'Filter students' })
  await expect(toggle).toHaveAttribute('aria-expanded', 'false')
  await expect(sheet).toBeHidden()
  await expect(page.getByRole('heading', { name: 'Student Match 1' })).toBeVisible()

  await toggle.click()
  await expect(sheet).toBeVisible()
  await sheet.getByLabel('Campus').fill('An unapplied campus')
  await page.keyboard.press('Escape')
  await expect(sheet).toBeHidden()
  await expect(toggle).toBeFocused()
  await expect(page).toHaveURL(/\/welcome\/discover$/)

  await toggle.click()
  await expect(sheet.getByLabel('Campus')).toHaveValue('')
  await sheet.getByLabel('Keyword').fill('Achini')
  await sheet.getByRole('button', { name: 'Apply filters' }).click()
  await expect(page).toHaveURL(/\/welcome\/discover\?keyword=Achini$/)
  await expect(page.getByRole('heading', { name: 'Achini Jayawardena' })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Filters (1)' })).toHaveAttribute('aria-expanded', 'false')

  await page.getByRole('button', { name: 'Clear filters', exact: true }).click()
  await expect(page).toHaveURL(/\/welcome\/discover$/)
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(390)
})

test('UXR-04-A distinguishes failed, empty and filtered results and retries the existing query', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  let error = true
  await page.route('**/api/matches/feed?*', route => route.fulfill(error
    ? { status: 503, json: { message: 'Temporarily unavailable' } }
    : { status: 200, json: { items: [], total: 0, page: 0, size: 9 } }))
  await page.goto('/welcome/discover')
  await expect(page.getByRole('heading', { name: 'Could not load roommate recommendations.' })).toBeVisible()
  await expect(page.getByText('No compatible roommates found right now.')).toHaveCount(0)
  error = false
  await page.getByRole('button', { name: 'Retry', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'No compatible roommates found right now.' })).toBeVisible()
  await page.getByLabel('Keyword', { exact: true }).fill('Nothing here')
  await page.getByRole('button', { name: 'Search roommates', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'No matching students found.' })).toBeVisible()
  await expect(page.getByText('Keyword: Nothing here')).toBeVisible()
})

test('UXR-04-A an obsolete filter response cannot replace the current gallery', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  const started = deferred<void>()
  const release = deferred<void>()
  await page.route('**/api/matches/feed?*', async route => {
    if (new URL(route.request().url()).searchParams.get('keyword') === 'Old draft') {
      started.resolve()
      await release.promise
    }
    await route.fallback()
  })
  try {
    await page.goto('/welcome/discover')
    const keyword = page.getByLabel('Keyword', { exact: true })
    await keyword.fill('Old draft')
    await keyword.press('Enter')
    await started.promise
    await expect(page.getByRole('status')).toContainText('Refreshing roommate results')
    await keyword.fill('Achini')
    await keyword.press('Enter')
    await expect(page.getByRole('heading', { name: 'Achini Jayawardena' })).toBeVisible()
    release.resolve()
    await expect(page.getByRole('heading', { name: 'No matching students found.' })).toHaveCount(0)
  } finally {
    release.resolve()
  }
})

for (const viewport of [{ width: 1440, height: 900 }, { width: 390, height: 844 }]) {
  test(`Discover portrait fits its crop without moving tiles at ${viewport.width}px`, async ({ page }) => {
    const path = '/uploads/profiles/20/profile-1.png'
    const release = deferred<void>()
    const png = await page.evaluate(() => {
      const canvas = document.createElement('canvas')
      canvas.width = 600
      canvas.height = 1200
      const ctx = canvas.getContext('2d')!
      ctx.fillStyle = '#24668a'
      ctx.fillRect(0, 0, 600, 1200)
      return canvas.toDataURL('image/png').slice('data:image/png;base64,'.length)
    })
    await page.setViewportSize(viewport)
    await page.emulateMedia({ reducedMotion: 'reduce' })
    await setupMockBackend(page, { authenticated: true, firstMatchPhoto: path })
    await page.route(`**${path}`, async route => {
      await release.promise
      await route.fulfill({ contentType: 'image/png', body: Buffer.from(png, 'base64') })
    })

    try {
      await page.goto('/welcome/discover', { waitUntil: 'domcontentloaded' })
      const first = page.locator('.gallery-tile').filter({ has: page.getByRole('heading', { name: 'Student Match 1', exact: true }) })
      const next = page.locator('.gallery-tile').filter({ has: page.getByRole('heading', { name: 'Student Match 2', exact: true }) })
      const crop = first.locator('.gallery-portrait')
      const photo = crop.locator('img')
      await expect(photo).toBeAttached()
      await page.evaluate(() => document.fonts.ready)
      const tracked = [first, crop, first.getByRole('link', { name: /View profile/ }), next]
      const before = await Promise.all(tracked.map(node => node.boundingBox()))
      expect(before[1]!.width / before[1]!.height).toBeCloseTo(4 / 5, 2)

      release.resolve()
      await photo.evaluate(img => (img as HTMLImageElement).decode())
      expect(await photo.evaluate(img => (img as HTMLImageElement).naturalHeight)).toBe(1200)
      await expect(photo).toHaveCSS('object-fit', 'cover')
      const after = await Promise.all(tracked.map(node => node.boundingBox()))
      expect(await photo.boundingBox()).toEqual(after[1])
      for (const [i, box] of after.entries()) {
        for (const edge of ['x', 'y', 'width', 'height'] as const) {
          expect(Math.abs(box![edge] - before[i]![edge])).toBeLessThanOrEqual(1)
        }
      }
    } finally {
      release.resolve()
    }
  })
}

test('T04-02 & T04-03 session logout stays truthful on failure/ambiguity and rejects stale /api/me after logout', async ({ page }) => {
  type Scenario = {
    logoutStatus: number | 'abort'
    postLogoutMeStatus: number | 'abort'
    postLogoutCsrfStatus?: number
    delayedPreLogoutMe?: boolean
  }
  let scenario: Scenario = { logoutStatus: 200, postLogoutMeStatus: 200 }
  let serverAuthed = true
  let logoutAttempts = 0
  let releaseDelayedMe: () => void = () => {}
  const releasePostLogoutCsrf = deferred<void>()
  let postLogoutCsrfReads = 0

  await page.route('**/*', async (route) => {
    const req = route.request()
    const path = new URL(req.url()).pathname

    if (path === '/api/csrf') {
      const st = !serverAuthed && scenario.postLogoutCsrfStatus ? scenario.postLogoutCsrfStatus : 200
      if (st === 500) {
        postLogoutCsrfReads += 1
        await releasePostLogoutCsrf.promise
      }
      return route.fulfill({
        status: st,
        contentType: 'application/json',
        body: JSON.stringify(st === 200 ? { headerName: 'X-XSRF-TOKEN', token: 'tok' } : { error: 'unavailable' }),
      })
    }

    if (path === '/logout' && req.method() === 'POST') {
      logoutAttempts += 1
      if (scenario.logoutStatus === 'abort') {
        return route.abort('failed')
      }
      if (scenario.logoutStatus === 200) {
        serverAuthed = false
      } else if (scenario.postLogoutMeStatus === 401) {
        // Simulates response lost/error after server already invalidated session.
        serverAuthed = false
      }
      return route.fulfill({
        status: scenario.logoutStatus,
        contentType: 'application/json',
        body: JSON.stringify(scenario.logoutStatus === 200 ? { ok: true } : { message: `Logout ${scenario.logoutStatus}` }),
      })
    }

    if (path === '/api/me') {
      if (scenario.delayedPreLogoutMe) {
        scenario.delayedPreLogoutMe = false
        await new Promise<void>((resolve) => { releaseDelayedMe = resolve })
      }
      const st = scenario.postLogoutMeStatus
      if (st === 'abort') return route.abort('failed')
      if (!serverAuthed || st === 401) {
        return route.fulfill({ status: 401, contentType: 'application/json', body: JSON.stringify({ message: 'Unauthorized' }) })
      }
      if (st >= 500 || st === 403) {
        return route.fulfill({ status: st, contentType: 'application/json', body: JSON.stringify({ message: `Err ${st}` }) })
      }
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          authenticated: true,
          id: 11,
          userId: 11,
          email: 'kavi@campus.invalid',
          name: 'Kavi',
          picture: null,
          role: 'STUDENT',
          status: 'ACTIVE',
          approvedAdmin: false,
        }),
      })
    }

    if (path === '/api/my/profile') {
      return route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          userId: 11, email: 'kavi@campus.invalid', name: 'Kavi',
          campus: 'Colombo', degree: 'CS', yearOfStudy: 2, gender: 'FEMALE', genderPreference: 'ANY',
          contactVisible: false,
        }),
      })
    }

    if (path === '/api/my/prefs') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({}) })
    }

    if (path === '/api/matches/feed') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ items: [], page: 0, size: 10, total: 0 }) })
    }

    if (path.startsWith('/api/')) {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify([]) })
    }

    return route.continue()
  })

  // 1) POST /logout 500 + GET /api/me 200 -> stays authenticated on dashboard with alert & retry, no replay
  await page.goto('/welcome/dashboard')
  await expect(page.getByRole('heading', { name: 'Welcome back, Kavi' })).toBeVisible()
  scenario = { logoutStatus: 500, postLogoutMeStatus: 200 }
  await page.getByRole('button', { name: 'Account menu' }).click()
  await page.getByRole('button', { name: 'Sign out', exact: true }).click()
  await expect(page.getByRole('alert')).toContainText('session is still active')
  await expect(page).toHaveURL(/\/welcome\/dashboard$/)
  expect(logoutAttempts).toBe(1)

  // 2) Retry sign out succeeds -> transitions to /signin
  scenario = { logoutStatus: 200, postLogoutMeStatus: 401 }
  await page.getByRole('button', { name: 'Retry sign out' }).click()
  await expect(page).toHaveURL(/\/welcome\/signin$/)

  // 3) Re-auth, then network abort + /api/me 200 -> stays authenticated
  serverAuthed = true
  scenario = { logoutStatus: 'abort', postLogoutMeStatus: 200 }
  await page.goto('/welcome/dashboard')
  await expect(page.getByRole('heading', { name: 'Welcome back, Kavi' })).toBeVisible()
  await page.getByRole('button', { name: 'Account menu' }).click()
  await page.getByRole('button', { name: 'Sign out', exact: true }).click()
  await expect(page.getByRole('alert')).toContainText('session is still active')
  await expect(page).toHaveURL(/\/welcome\/dashboard$/)

  // 4) POST /logout 403 + /api/me 200 -> stays authenticated with alert
  scenario = { logoutStatus: 403, postLogoutMeStatus: 200 }
  await page.getByRole('button', { name: 'Retry sign out' }).click()
  await expect(page.getByRole('alert')).toContainText('session is still active')
  await expect(page).toHaveURL(/\/welcome\/dashboard$/)

  // 5) POST /logout 500 + GET /api/me 500 -> blocks workspace on Sign-out unconfirmed screen, no /signin
  scenario = { logoutStatus: 500, postLogoutMeStatus: 500 }
  await page.getByRole('button', { name: 'Retry sign out' }).click()
  await expect(page.getByRole('heading', { name: 'Sign-out unconfirmed' })).toBeVisible()
  await expect(page).not.toHaveURL(/\/signin/)

  // 6) Recheck session when /api/me proves 401 -> transitions to /signin
  scenario = { logoutStatus: 500, postLogoutMeStatus: 401 }
  await page.getByRole('button', { name: 'Recheck session' }).click()
  await expect(page).toHaveURL(/\/welcome\/signin$/)

  // 7) POST /logout 500 + GET /api/me 401 reconciliation -> transitions cleanly to /signin
  serverAuthed = true
  scenario = { logoutStatus: 200, postLogoutMeStatus: 200 }
  await page.goto('/welcome/dashboard')
  await expect(page.getByRole('heading', { name: 'Welcome back, Kavi' })).toBeVisible()
  scenario = { logoutStatus: 500, postLogoutMeStatus: 401 }
  await page.getByRole('button', { name: 'Account menu' }).click()
  await page.getByRole('button', { name: 'Sign out', exact: true }).click()
  await expect(page).toHaveURL(/\/welcome\/signin$/)

  // 8) Confirmed logout must reach sign-in before a follow-up CSRF call could settle.
  serverAuthed = true
  scenario = { logoutStatus: 200, postLogoutMeStatus: 200 }
  await page.goto('/welcome/dashboard')
  await expect(page.getByRole('heading', { name: 'Welcome back, Kavi' })).toBeVisible()
  scenario = { logoutStatus: 200, postLogoutMeStatus: 401, postLogoutCsrfStatus: 500 }
  try {
    await page.getByRole('button', { name: 'Account menu' }).click()
    await page.getByRole('button', { name: 'Sign out', exact: true }).click()
    await expect(page).toHaveURL(/\/welcome\/signin$/)
    expect(postLogoutCsrfReads).toBe(0)
  } finally {
    releasePostLogoutCsrf.resolve()
  }

  // 9) T04-03 delayed /api/me from Profile save resolving AFTER logout MUST NOT restore session
  serverAuthed = true
  scenario = { logoutStatus: 200, postLogoutMeStatus: 200 }
  await page.goto('/welcome/profile')
  await expect(page.getByRole('heading', { name: 'Your journey. Your identity.' })).toBeVisible()
  scenario = { logoutStatus: 200, postLogoutMeStatus: 200, delayedPreLogoutMe: true }
  await page.getByRole('button', { name: 'Save profile' }).click()
  // Wait briefly for PUT /api/my/profile to start delayed refresh /api/me, then sign out
  await expect(page.getByRole('button', { name: 'Account menu' })).toBeVisible()
  await page.waitForTimeout(100)
  await page.getByRole('button', { name: 'Account menu' }).click()
  await page.getByRole('button', { name: 'Sign out', exact: true }).click()
  await expect(page).toHaveURL(/\/welcome\/signin$/)
  releaseDelayedMe()
  await page.waitForTimeout(150)
  await expect(page).toHaveURL(/\/welcome\/signin$/)
})

test('interrupted onboarding logout stays on onboarding and can be retried', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  await page.route('**/logout', route => route.abort(), { times: 1 })
  await page.goto('/welcome/onboarding')
  await page.getByRole('button', { name: 'Sign out', exact: true }).click()
  await expect(page.getByRole('alert')).toContainText('session is still active')
  await expect(page).toHaveURL(/\/welcome\/onboarding$/)
  await page.getByRole('button', { name: 'Retry sign out' }).click()
  await expect(page).toHaveURL(/\/welcome\/signin$/)
})

test('overlapping logout actions submit one server request', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  const submitted = deferred<void>()
  const respond = deferred<void>()
  let requests = 0
  await page.route('**/logout', async route => {
    requests++
    submitted.resolve()
    await respond.promise
    await route.fallback()
  })
  try {
    await page.goto('/welcome/dashboard')
    await page.getByRole('button', { name: 'Account menu' }).click()
    await page.getByRole('button', { name: 'Sign out', exact: true }).evaluate((button: HTMLButtonElement) => {
      button.click()
      button.click()
    })
    await submitted.promise
    await expect(page.getByText('Signing out and verifying server session state…')).toBeVisible()
    respond.resolve()
    await expect(page).toHaveURL(/\/welcome\/signin$/)
    expect(requests).toBe(1)
  } finally {
    respond.resolve()
  }
})

for (const outcome of ['success', 'reconcile'] as const) {
  test(`a delayed profile write cannot take ownership during logout ${outcome}`, async ({ page }) => {
    await setupMockBackend(page, { authenticated: true })
    await page.goto('/welcome/profile')
    await expect(page.getByRole('button', { name: 'Save profile' })).toBeVisible()

    const writeStarted = deferred<void>()
    const writeResponse = deferred<void>()
    const writeDelivered = deferred<void>()
    const logoutStarted = deferred<void>()
    const logoutResponse = deferred<void>()
    const reconciliationStarted = deferred<void>()
    const reconciliationResponse = deferred<void>()
    let meReads = 0

    await page.route('**/api/my/profile', async route => {
      if (route.request().method() !== 'PUT') return route.fallback()
      writeStarted.resolve()
      await writeResponse.promise
      await route.fulfill({ json: { name: 'Late profile' } })
      writeDelivered.resolve()
    })
    await page.route('**/api/me', async route => {
      meReads++
      reconciliationStarted.resolve()
      await reconciliationResponse.promise
      await route.fallback()
    })
    await page.route('**/logout', async route => {
      logoutStarted.resolve()
      await logoutResponse.promise
      if (outcome === 'reconcile') await route.abort()
      else await route.fallback()
    })
    try {
      await page.getByRole('button', { name: 'Save profile' }).click()
      await writeStarted.promise
      await page.getByRole('button', { name: 'Account menu' }).click()
      await page.getByRole('button', { name: 'Sign out', exact: true }).click()
      await logoutStarted.promise
      if (outcome === 'reconcile') {
        logoutResponse.resolve()
        await reconciliationStarted.promise
      }
      writeResponse.resolve()
      await writeDelivered.promise
      if (outcome === 'success') {
        logoutResponse.resolve()
        await expect(page).toHaveURL(/\/welcome\/signin$/)
        expect(meReads).toBe(0)
      } else {
        reconciliationResponse.resolve()
        await expect(page.getByRole('alert')).toContainText('session is still active')
        await expect(page).toHaveURL(/\/welcome\/profile$/)
        expect(meReads).toBe(1)
      }
      await expect(page.getByText(/Signing out and verifying/)).toHaveCount(0)
    } finally {
      writeResponse.resolve()
      logoutResponse.resolve()
      reconciliationResponse.resolve()
    }
  })
}

for (const entry of ['signin', 'register'] as const) {
  test(`interrupted ${entry} conflict logout leaves the form in place with a retry`, async ({ page }) => {
    await setupMockBackend(page)
    let active = false
    await page.route('**/api/me', route => active
      ? route.fulfill({ json: { authenticated: true, userId: 11, id: 11, name: 'Existing account', status: 'ACTIVE' } })
      : route.fallback())
    await page.route('**/api/auth/' + (entry === 'signin' ? 'login' : 'signup'), route => {
      active = true
      return route.fulfill({ status: 409, json: { message: 'Sign out before signing in or creating another account.' } })
    })
    await page.route('**/logout', route => route.abort())
    await page.goto('/welcome/' + entry)
    await page.getByLabel('Email', { exact: true }).fill('synthetic@example.invalid')
    await page.getByLabel('Password', { exact: true }).fill('ValidPass123!')
    if (entry === 'register') {
      await page.getByLabel('Full name').fill('Synthetic Student')
      await page.getByLabel('Confirm password').fill('ValidPass123!')
    }
    await page.getByRole('button', { name: entry === 'signin' ? 'Sign in' : 'Create account', exact: true }).click()
    await page.getByRole('button', { name: 'Sign out active session' }).click()
    await expect(page.getByText(/still active on the server/)).toBeVisible()
    await expect(page.getByRole('button', { name: 'Retry sign out' })).toBeVisible()
    await expect(page).toHaveURL(new RegExp('/welcome/' + entry + '$'))
  })
}

test('restricted-account logout failure stays restricted with a retry', async ({ page }) => {
  await setupMockBackend(page)
  await page.route('**/api/me', route => route.fulfill({ status: 403, json: { message: 'Account restricted' } }))
  await page.route('**/logout', route => route.abort())
  await page.goto('/welcome/dashboard')
  await page.getByRole('button', { name: 'Sign out', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Account restricted' })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Retry sign out' })).toBeVisible()
  await expect(page).toHaveURL(/\/welcome\/dashboard$/)
})

test('duplicate email on signup does not imply an active session', async ({ page }) => {
  await setupMockBackend(page)
  await page.route('**/api/auth/signup', route =>
    route.fulfill({ status: 409, json: { message: 'Email already registered.' } }))
  await page.goto('/welcome/register')
  await page.getByLabel('Full name').fill('Synthetic Student')
  await page.getByLabel('Email').fill('synthetic@example.invalid')
  await page.getByLabel('Password', { exact: true }).fill('ValidPass123!')
  await page.getByLabel('Confirm password').fill('ValidPass123!')
  await page.getByRole('button', { name: 'Create account', exact: true }).click()
  await expect(page.getByRole('alert')).toContainText('Email already registered.')
  await expect(page.getByRole('button', { name: 'Sign out active session' })).toHaveCount(0)
  await expect(page).toHaveURL(/\/welcome\/register$/)
})

test('UXR-02 onboarding keeps the draft across both steps and theme changes and recovers from a save failure', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  let profileWrites = 0
  let preferenceWrites = 0
  await page.route('**/api/my/profile', async route => {
    if (route.request().method() === 'PUT') profileWrites++
    await route.fallback()
  })
  await page.route('**/api/my/prefs', async route => {
    if (route.request().method() === 'PUT' && ++preferenceWrites === 1) {
      await route.fulfill({ status: 500, json: { message: 'Temporary preference failure' } })
    } else {
      await route.fallback()
    }
  })

  await page.goto('/welcome/onboarding')
  const campus = page.getByLabel('Campus / University')
  await expect(campus).not.toHaveValue('')
  await campus.fill('')
  await page.getByRole('button', { name: 'Continue', exact: true }).click()
  await expect(campus).toHaveAccessibleDescription('Enter your university or campus.')
  expect(profileWrites).toBe(0)
  await campus.fill('Synthetic Campus')
  await page.getByRole('button', { name: 'Continue', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Your living preferences' })).toBeFocused()
  expect(profileWrites).toBe(0)
  expect(preferenceWrites).toBe(0)

  const early = page.getByRole('group', { name: 'Sleep schedule' }).getByRole('button', { name: /^2 Early$/ })
  await early.click()
  await page.getByRole('button', { name: 'Switch to light theme' }).click()
  await expect(early).toHaveAttribute('aria-pressed', 'true')
  await page.getByRole('button', { name: 'Back', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Set up your student profile' })).toBeFocused()
  await expect(campus).toHaveValue('Synthetic Campus')
  await page.getByRole('button', { name: 'Continue', exact: true }).click()
  await expect(early).toHaveAttribute('aria-pressed', 'true')

  await page.locator('form').evaluate((form: HTMLFormElement) => {
    form.requestSubmit()
    form.requestSubmit()
  })
  await expect(page.getByRole('alert')).toContainText('Temporary preference failure')
  await expect(page).toHaveURL(/\/welcome\/onboarding$/)
  expect(profileWrites).toBe(1)
  expect(preferenceWrites).toBe(1)
  await page.getByRole('button', { name: 'Save and continue' }).click()
  await expect(page).toHaveURL(/\/welcome\/dashboard$/)
  expect(preferenceWrites).toBe(2)
})

test('UXR-02 password visibility retains the entered value, input label and autocomplete', async ({ page }) => {
  await setupMockBackend(page)
  await page.goto('/welcome/signin')
  const password = page.getByLabel('Password', { exact: true })
  await password.fill('Synthetic example')
  await page.getByRole('button', { name: 'Show password', exact: true }).click()
  await expect(password).toHaveAttribute('type', 'text')
  await expect(password).toHaveValue('Synthetic example')
  await expect(password).toHaveAttribute('autocomplete', 'current-password')
  await page.getByRole('button', { name: 'Hide password', exact: true }).click()
  await expect(password).toHaveAttribute('type', 'password')
  await expect(password).toHaveValue('Synthetic example')
})

test('UXR-02 rapid theme choices settle on the final campus illustration and preserve the form', async ({ page }) => {
  await setupMockBackend(page)
  await page.emulateMedia({ colorScheme: 'light', reducedMotion: 'reduce' })
  await page.goto('/welcome/register')
  await page.getByLabel('Full name').fill('Sample Student')
  const theme = page.getByRole('button', { name: /Switch to (light|dark) theme/ })
  await theme.evaluate((button: HTMLButtonElement) => { button.click(); button.click() })
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  await expect.poll(() => page.locator('.entry-art img').evaluate((image: HTMLImageElement) => image.currentSrc))
    .toContain('/campus-dark-')
  await expect(page.getByLabel('Full name')).toHaveValue('Sample Student')
  expect(await page.locator('.entry-art').evaluate(element => getComputedStyle(element, '::before').transitionDuration)).toBe('0s')
})

test('UXR-02 simulated 200% zoom keeps sign-up controls reachable', async ({ page, browserName }) => {
  await setupMockBackend(page)
  // Match the CSS viewport of a 1366 × 600 window at 200% for cross-engine reflow coverage.
  await page.setViewportSize({ width: 683, height: 300 })
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await page.goto('/welcome/register')
  for (const theme of ['dark', 'light']) {
    if (theme === 'light') {
      await page.getByRole('button', { name: 'Switch to light theme' }).click()
      await page.reload()
    }
    await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
    const name = page.getByLabel('Full name')
    const password = page.getByLabel('Password', { exact: true })
    const submit = page.getByRole('button', { name: 'Create account', exact: true })
    await name.focus()
    await expect(name).toBeInViewport({ ratio: 1 })
    const tab = browserName === 'webkit' && process.platform === 'darwin' ? 'Alt+Tab' : 'Tab'
    for (const control of [page.getByLabel('Email', { exact: true }), password,
      page.getByRole('button', { name: 'Show password', exact: true }),
      page.getByLabel('Confirm password', { exact: true }),
      page.getByRole('button', { name: 'Show password confirmation', exact: true }), submit]) {
      await page.keyboard.press(tab)
      await expect(control).toBeFocused()
      await expect(control).toBeInViewport({ ratio: 0.5 })
      await control.scrollIntoViewIfNeeded()
      await expect(control).toBeInViewport({ ratio: 1 })
    }
    await expect(submit).toBeEnabled()
    await page.keyboard.press('Enter')
    await expect(name).toHaveAttribute('aria-invalid', 'true')
    await expect(password).toHaveAccessibleDescription(/at least 8 characters/i)
    const passwordFeedback = page.getByRole('alert').filter({ hasText: /at least 8 characters/i })
    await passwordFeedback.scrollIntoViewIfNeeded()
    await expect(passwordFeedback).toBeInViewport({ ratio: 1 })
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(683)
  }
})

test.describe('UXR-02 touch onboarding', () => {
  test.use({ isMobile: true, hasTouch: true, viewport: { width: 320, height: 568 } })

  test('tap reaches the optional step and the final action in a narrow viewport', async ({ page }) => {
    await setupMockBackend(page, { authenticated: true })
    await page.goto('/welcome/onboarding')
    expect(await page.evaluate(() => matchMedia('(pointer: coarse)').matches)).toBe(true)
    await page.getByRole('button', { name: 'Continue', exact: true }).tap()
    await expect(page.getByRole('heading', { name: 'Your living preferences' })).toBeFocused()
    await page.getByRole('button', { name: 'Save and continue' }).tap()
    await expect(page).toHaveURL(/\/welcome\/dashboard$/)
  })
})

test('UXR-02 registration reserves provider space while checking the session', async ({ page }) => {
  await setupMockBackend(page)
  const release = deferred<void>()
  await page.route('**/api/me', async route => {
    await release.promise
    await route.fallback()
  })
  try {
    await page.setViewportSize({ width: 390, height: 844 })
    await page.goto('/welcome/register')
    await page.evaluate(() => document.fonts.ready)
    const signin = page.getByRole('link', { name: 'Sign in', exact: true })
    const top = (await signin.boundingBox())?.y
    expect(top).toBeDefined()
    await expect(page.getByRole('link', { name: 'Continue with Google' })).toHaveCount(0)
    release.resolve()
    await expect(page.getByRole('link', { name: 'Continue with Google' })).toBeVisible()
    expect((await signin.boundingBox())?.y).toBe(top)
  } finally {
    release.resolve()
  }
})

test('FU01 uses Email labels and an accessible branded Google handoff', async ({ page }) => {
  await setupMockBackend(page)
  for (const entry of ['signin', 'register']) {
    await page.goto(`/welcome/${entry}`)
    const email = page.getByRole('textbox', { name: 'Email', exact: true })
    await expect(email).toHaveAttribute('placeholder', 'Enter your email')
    await expect(email).toHaveAttribute('autocomplete', 'email')
    const google = page.getByRole('link', { name: 'Continue with Google', exact: true })
    await expect(google).toHaveAttribute('href', '/oauth2/authorization/google')
    await expect(google.locator('img')).toHaveAttribute('alt', '')
    await google.focus()
    await expect(google).toBeFocused()
  }
})

test('FU01 shell theme changes apply immediately and carry from Dashboard to Profile', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  await page.goto('/welcome/dashboard')
  await page.getByRole('button', { name: 'Switch to light theme' }).click()
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'light')
  await page.getByRole('button', { name: 'Account menu' }).click()
  await page.getByRole('link', { name: 'My profile', exact: true }).click()
  await expect(page.getByRole('button', { name: 'Switch to dark theme' })).toBeVisible()
  await page.getByRole('button', { name: 'Switch to dark theme' }).click()
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
})

test('FU02 removes roommate gender overrides from profile and discovery', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  await page.goto('/welcome/profile')
  await expect(page.getByLabel('Gender', { exact: true })).toBeVisible()
  await expect(page.getByLabel('Preferred roommate gender')).toHaveCount(0)

  const feed = page.waitForRequest(request => new URL(request.url()).pathname === '/api/matches/feed')
  await page.goto('/welcome/discover?genderPref=ANY')
  expect(new URL((await feed).url()).searchParams.has('genderPref')).toBe(false)
  await expect(page.getByText('Roommate recommendations are limited to students of the same gender.')).toBeVisible()
  await expect(page.getByLabel('Gender filter')).toHaveCount(0)
})

test('UXR-03 keeps available dashboard activity visible when recommendations fail', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  await page.route('**/api/matches/feed?*', route => route.fulfill({ status: 503, json: { message: 'Unavailable' } }))
  await page.goto('/welcome/dashboard')
  await expect(page.getByText('Suggestions are unavailable right now.')).toBeVisible()
  await expect(page.getByRole('progressbar', { name: 'Profile completion' })).toBeVisible()
  await expect(page.getByRole('link', { name: /Connection requests/ })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Retry', exact: true })).toBeVisible()
})

test('Skybridge keeps a single draft across sections, theme, navigation and public preview', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  await page.route('**/api/profiles/11?view=peer', route => route.fulfill({
    json: { userId: 11, name: 'Confirmed profile', gender: 'MALE', bio: 'Previously saved bio' },
  }))
  await page.goto('/welcome/profile')
  const name = page.getByLabel('Display name')
  await expect(name).toHaveValue('Kasun Perera')
  await expect(page.getByText('No unsaved changes', { exact: true })).toBeVisible()
  await name.fill('Unpublished replacement')
  await page.getByRole('button', { name: 'Academic & photographs' }).click()
  await page.getByLabel('Faculty').fill('Unpublished faculty')
  await page.getByRole('button', { name: /switch to .* theme/i }).click()
  await expect(page.getByLabel('Faculty')).toHaveValue('Unpublished faculty')
  await page.getByRole('link', { name: 'Preview public view' }).click()
  await expect(page.getByRole('heading', { name: 'Confirmed profile' })).toBeVisible()
  await expect(page.getByText('Unpublished replacement')).toHaveCount(0)
  await page.goBack()
  await expect(name).toHaveValue('Unpublished replacement')
  await page.getByRole('button', { name: 'Academic & photographs' }).click()
  await expect(page.getByLabel('Faculty')).toHaveValue('Unpublished faculty')
  await page.getByRole('link', { name: 'Discover', exact: true }).first().click()
  await page.goBack()
  await expect(name).toHaveValue('Unpublished replacement')
  await expect(page.getByText('Unsaved changes', { exact: true })).toBeVisible()
  const storage = await page.evaluate(() => JSON.stringify({ ...localStorage, ...sessionStorage }))
  expect(storage).not.toContain('Unpublished replacement')
  await page.reload()
  await expect(name).toHaveValue('Kasun Perera')
})

test('Skybridge identity photograph actions reuse uploads and keep geometry stable', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  await page.goto('/welcome/profile')
  const identity = page.getByRole('complementary', { name: /Your journey/ })
  const pair = identity.locator('.skybridge-photo-pair')
  const portrait = pair.locator('.skybridge-portrait')
  const cover = pair.locator('.skybridge-cover')
  await expect(portrait).toHaveText('KP')
  await expect(cover.getByRole('img', { name: 'No cover photograph' })).toBeVisible()
  const sizes = await pair.locator('.skybridge-portrait, .skybridge-cover').evaluateAll(elements =>
    elements.map(element => [element.getBoundingClientRect().width, element.getBoundingClientRect().height]))
  const portraitHeight = await portrait.evaluate(element => element.getBoundingClientRect().height)
  expect(sizes.map(([, height]) => height)).toEqual([portraitHeight, portraitHeight])
  const image = { name: 'profile-picture.png', mimeType: 'image/png', buffer: ONE_BY_ONE_PNG }

  await identity.getByRole('button', { name: 'Edit cover photograph' }).click()
  const uploadCover = page.getByLabel('Upload cover photo')
  await expect(uploadCover).toBeFocused()
  await uploadCover.setInputFiles(image)
  await expect(cover.getByRole('img', { name: 'Profile cover photograph' })).toHaveAttribute('src', '/uploads/profiles/11/cover-11.png')
  await expect(page.locator('.skybridge-work img')).toHaveCount(0)

  await identity.getByRole('button', { name: 'Edit profile photograph' }).click()
  const uploadPortrait = page.getByLabel('Upload profile photo')
  await expect(uploadPortrait).toBeFocused()
  await uploadPortrait.setInputFiles(image)
  await expect(portrait.getByRole('img', { name: 'Kasun Perera avatar' })).toHaveAttribute('src', '/uploads/profiles/11/profile-11.png')
  await expect.poll(() => pair.locator('img').evaluateAll(images =>
    images.every(imageNode => (imageNode as HTMLImageElement).naturalWidth > 0))).toBe(true)
  expect(await pair.locator('.skybridge-portrait, .skybridge-cover').evaluateAll(elements =>
    elements.map(element => [element.getBoundingClientRect().width, element.getBoundingClientRect().height]))).toEqual(sizes)
})

test('Skybridge glass sections retain a single draft and the academic university field', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  await page.goto('/welcome/profile')
  const identity = page.getByRole('complementary', { name: /Your journey/ })
  const sections = page.getByRole('navigation', { name: 'Profile editing sections' })
  const personal = sections.getByRole('button', { name: 'Personal details' })
  const academic = sections.getByRole('button', { name: 'Academic & photographs' })
  await expect(sections.getByRole('button')).toHaveCount(3)
  await expect(sections.getByRole('button').locator('span[aria-hidden=true]')).toHaveText(['01', '02', '03'])
  await expect(sections.getByRole('button', { name: 'Photographs', exact: true })).toHaveCount(0)
  await expect(identity.getByRole('heading', { name: 'Kasun Perera' })).toBeVisible()
  await expect(identity.getByText('University of Colombo')).toHaveCount(0)
  await expect(personal).toHaveAttribute('aria-pressed', 'true')
  const name = page.getByLabel('Display name')
  expect(parseFloat(await name.evaluate(el => getComputedStyle(el).borderTopLeftRadius))).toBeGreaterThan(0)
  await name.fill('Unsaved display name')
  await page.getByLabel('Gender', { exact: true }).selectOption('FEMALE')
  await academic.focus()
  await page.keyboard.press('Enter')
  await expect(academic).toHaveAttribute('aria-pressed', 'true')
  await expect(personal).toHaveAttribute('aria-pressed', 'false')
  await expect(page.getByRole('heading', { name: 'Academic details & photographs' })).toBeFocused()
  await expect(page.getByLabel('Campus / University')).toHaveValue('University of Colombo')
  for (const label of ['Faculty', 'Degree / Programme', 'Year of study', 'Upload profile photo', 'Upload cover photo']) {
    await expect(page.getByLabel(label, { exact: true })).toBeAttached()
  }
  await expect(page.locator('.skybridge-work .skybridge-cover, .skybridge-work .skybridge-portrait')).toHaveCount(0)
  await page.getByLabel('Year of study').fill('11')
  await personal.click()
  await expect(name).toHaveValue('Unsaved display name')
  await expect(page.getByLabel('Gender', { exact: true })).toHaveValue('FEMALE')
  await page.getByRole('button', { name: 'Save profile' }).click()
  await expect(page.getByLabel('Year of study')).toBeFocused()
  await expect(page.getByLabel('Year of study')).toHaveAccessibleDescription('Study year must be between 1 and 10.')
})

test('Skybridge combined workspace retains a saved cover and academic draft when replacement fails', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  const release = deferred<void>()
  const started = deferred<void>()
  let attempts = 0
  await page.route('**/api/profile/me/cover-photo', async route => {
    if (++attempts === 1) return route.fallback()
    started.resolve()
    await release.promise
    await route.fulfill({ status: 422, json: { message: 'Cover photo rejected.' } })
  })
  const coverFile = { name: 'review-cover.png', mimeType: 'image/png', buffer: ONE_BY_ONE_PNG }
  try {
    await page.goto('/welcome/profile')
    await page.getByRole('button', { name: 'Edit cover photograph' }).click()
    const coverInput = page.getByLabel('Upload cover photo', { exact: true })
    await expect(coverInput).toBeFocused()
    await coverInput.setInputFiles(coverFile)
    const cover = page.getByRole('img', { name: 'Profile cover photograph' })
    await expect(cover).toHaveAttribute('src', '/uploads/profiles/11/cover-11.png')
    const faculty = page.getByLabel('Faculty')
    await faculty.fill('Faculty draft')
    await coverInput.setInputFiles({ ...coverFile, name: 'replacement-cover.png' })
    await started.promise
    await expect(coverInput).toBeDisabled()
    await expect(page.getByText('replacement-cover.png', { exact: true })).toBeVisible()
    await expect(page.getByRole('status').filter({ hasText: 'Uploading cover photograph' })).toBeVisible()
    release.resolve()
    await expect(page.getByRole('alert').filter({ hasText: 'Cover photo rejected.' })).toBeVisible()
    await expect(cover).toHaveAttribute('src', '/uploads/profiles/11/cover-11.png')
    await expect(faculty).toHaveValue('Faculty draft')
    await page.getByRole('button', { name: 'Save profile' }).click()
    await expect(page.getByText('Profile saved.', { exact: true })).toBeVisible()
    await expect(faculty).toHaveValue('Faculty draft')
  } finally {
    release.resolve()
  }
})

for (const status of [200, 503]) {
  test(`Skybridge preserves newer edits during a delayed ${status} save`, async ({ page }) => {
    await setupMockBackend(page, { authenticated: true })
    const started = deferred<void>()
    const release = deferred<void>()
    const writes: { name: string; bio: string }[] = []
    await page.route('**/api/my/profile', async route => {
      if (route.request().method() !== 'PUT') return route.fallback()
      const input = route.request().postDataJSON() as { name: string; bio: string }
      writes.push(input)
      if (writes.length === 1) {
        started.resolve()
        await release.promise
      }
      const code = writes.length === 1 ? status : 200
      await route.fulfill({ status: code, json: code === 200 ? {
        ...input, userId: 11, name: input.name.toUpperCase(),
      } : {} })
    })
    try {
      await page.goto('/welcome/profile')
      const name = page.getByLabel('Display name')
      const bio = page.getByLabel('Short bio')
      const save = page.getByRole('button', { name: 'Save profile' })
      await name.fill('   initial write   ')
      await bio.fill('Initial bio')
      await save.click()
      await started.promise
      await expect(save).toBeDisabled()
      await bio.fill('Newer bio')
      await expect(bio).toBeEnabled()
      release.resolve()
      await expect(page.getByText(status === 200
        ? 'Profile saved. Newer edits remain unsaved.' : 'The save could not be confirmed. Your edits are still here.')).toBeVisible()
      await expect(name).toHaveValue(status === 200 ? 'INITIAL WRITE' : '   initial write   ')
      await expect(bio).toHaveValue('Newer bio')
      expect(writes.map(write => write.bio)).toEqual(['Initial bio'])
      await save.click()
      await expect(page.getByText('Profile saved.', { exact: true })).toBeVisible()
      expect(writes.map(write => write.bio)).toEqual(['Initial bio', 'Newer bio'])
    } finally {
      release.resolve()
    }
  })
}

test('Skybridge Contact preferences keep newer destinations and consent through a delayed save', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  const release = deferred<void>()
  const started = deferred<void>()
  const writes: { whatsappNumber: string; shareWhatsapp: boolean; contactEmail: string; shareContactEmail: boolean }[] = []
  await page.route('**/api/my/profile', async route => {
    if (route.request().method() !== 'PUT') return route.fallback()
    const input = route.request().postDataJSON()
    writes.push(input)
    if (writes.length === 1) {
      started.resolve()
      await release.promise
    }
    await route.fulfill({ json: { ...input, userId: 11, whatsappNumber: '+94771234567' } })
  })
  try {
    await page.goto('/welcome/profile')
    await page.getByRole('button', { name: 'Contact preferences' }).click()
    const whatsapp = page.getByLabel('WhatsApp number', { exact: true })
    const email = page.getByLabel('Contact email', { exact: true })
    const shareWhatsapp = page.getByLabel('Share WhatsApp number')
    const shareEmail = page.getByLabel('Share contact email')
    const save = page.getByRole('button', { name: 'Save profile' })
    await whatsapp.fill('0771234567')
    await save.click()
    await expect(whatsapp).toBeFocused()
    await expect(whatsapp).toHaveAccessibleDescription('Enter a WhatsApp number with a country code.')
    await whatsapp.fill('+94 (77) 123-4567')
    await email.fill('saved+contact@example.test')
    await shareWhatsapp.check()
    await shareEmail.check()
    await save.click()
    await started.promise
    await email.fill('newer@example.test')
    await expect(shareEmail).not.toBeChecked()
    release.resolve()
    await expect(whatsapp).toHaveValue('+94771234567')
    await expect(email).toHaveValue('newer@example.test')
    await expect(shareWhatsapp).toBeChecked()
    await expect(shareEmail).not.toBeChecked()
    await expect(page.getByText('Profile saved. Newer edits remain unsaved.')).toBeVisible()
    await save.click()
    await expect(page.getByText('Profile saved.', { exact: true })).toBeVisible()
    expect(writes.map(({ contactEmail, shareContactEmail }) => [contactEmail, shareContactEmail])).toEqual([
      ['saved+contact@example.test', true], ['newer@example.test', false],
    ])
  } finally {
    release.resolve()
  }
})

test('Skybridge keeps the compact contact panel stable after both photo uploads', async ({ page }) => {
  await page.setViewportSize({ width: 1366, height: 768 })
  await setupMockBackend(page, { authenticated: true })
  await page.goto('/welcome/profile')
  const contacts = page.getByRole('button', { name: 'Contact preferences' })
  await contacts.click()
  await page.evaluate(() => document.fonts.ready)
  const panel = page.locator('.skybridge-work')
  const original = await panel.boundingBox()
  expect(original?.height).toBeLessThanOrEqual(584)
  await expect(page.getByRole('button', { name: 'Save profile' })).toBeInViewport()
  await page.getByRole('button', { name: 'Academic & photographs' }).click()
  for (const [kind, message] of [['profile', 'Profile photo updated.'], ['cover', 'Cover photo updated.']]) {
    await page.locator(`#upload-${kind}-photo`).setInputFiles({ name: 'photo.png', mimeType: 'image/png', buffer: ONE_BY_ONE_PNG })
    await expect(page.locator('.skybridge-upload-announcement').filter({ hasText: message })).toHaveAttribute('role', 'status')
  }
  await contacts.click()
  await expect(page.locator('.skybridge-photo-status')).toHaveCount(0)
  await expect.poll(async () => (await panel.boundingBox())?.height).toBe(original?.height)
  await expect(page.getByRole('button', { name: 'Save profile' })).toBeInViewport()
})

test('Skybridge retains new contact values and focuses a field rejected by the server', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  await page.route('**/api/my/profile', route => route.request().method() !== 'PUT' ? route.fallback() :
    route.fulfill({ status: 400, json: { message: 'Validation failed', errors: { contactEmail: 'Check this address.' } } }))
  await page.goto('/welcome/profile')
  await page.getByRole('button', { name: 'Contact preferences' }).click()
  const email = page.getByLabel('Contact email', { exact: true })
  await email.fill('draft@example.test')
  await page.getByLabel('Share contact email').check()
  await page.getByRole('button', { name: 'Save profile' }).click()
  await expect(email).toBeFocused()
  await expect(email).toHaveValue('draft@example.test')
  await expect(email).toHaveAccessibleDescription('Check this address.')
  await expect(page.getByLabel('Share contact email')).toBeChecked()
})

test('Skybridge focuses the first invalid field in a different section and preserves other edits', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  await page.goto('/welcome/profile')
  await page.getByRole('button', { name: 'Academic & photographs' }).click()
  await page.getByLabel('Year of study').fill('11')
  await page.getByRole('button', { name: 'Personal details' }).click()
  await page.getByLabel('Display name').fill('Still unsaved')
  await page.getByRole('button', { name: 'Save profile' }).click()
  await expect(page.getByLabel('Year of study')).toBeFocused()
  await expect(page.getByLabel('Year of study')).toHaveAccessibleDescription('Study year must be between 1 and 10.')
  await page.getByRole('button', { name: 'Personal details' }).click()
  await expect(page.getByLabel('Display name')).toHaveValue('Still unsaved')
})

test('Skybridge photo updates remain independent of the draft and report failed replacements', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  const uploaded = deferred<void>()
  const release = deferred<void>()
  let attempts = 0
  await page.route('**/api/profile/me/profile-photo', async route => {
    if (++attempts === 1) {
      uploaded.resolve()
      await release.promise
      return route.fallback()
    }
    await route.fulfill({ status: 422, json: { message: 'Invalid photo content.' } })
  })
  const image = { name: 'avatar.png', mimeType: 'image/png', buffer: ONE_BY_ONE_PNG }
  try {
    await page.goto('/welcome/profile')
    await page.getByRole('button', { name: 'Academic & photographs', exact: true }).click()
    await page.getByLabel('Faculty').fill('Unsaved academic value')
    await page.locator('#upload-profile-photo').setInputFiles(image)
    await uploaded.promise
    await expect(page.getByRole('status').filter({ hasText: 'Uploading profile photograph' })).toBeVisible()
    await page.getByRole('button', { name: 'Personal details' }).click()
    await page.getByLabel('Display name').fill('Keep this newer edit')
    release.resolve()
    await expect(page.locator('.skybridge-upload-announcement').filter({ hasText: 'Profile photo updated.' })).toHaveAttribute('role', 'status')
    await expect(page.locator('.skybridge-photo-status')).toHaveCount(0)
    await expect(page.getByLabel('Display name')).toHaveValue('Keep this newer edit')
    await page.getByRole('button', { name: 'Academic & photographs', exact: true }).click()
    await page.locator('#upload-profile-photo').setInputFiles(image)
    await expect(page.getByText('Invalid photo content.')).toBeVisible()
    await expect(page.getByLabel('Faculty')).toHaveValue('Unsaved academic value')
    await expect(page.locator('.skybridge-identity img[alt$=" avatar"]')).toHaveAttribute('src', '/uploads/profiles/11/profile-11.png')
  } finally { release.resolve() }
})

test('Skybridge isolates an old upload and draft after signing in as another account', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  const started = deferred<void>()
  const release = deferred<void>()
  const oldResponse = deferred<void>()
  let switched = false
  await page.route('**/api/profile/me/profile-photo', async route => {
    started.resolve()
    await release.promise
    try { await route.fulfill({ json: { url: '/uploads/profiles/11/profile-11.png' } }) }
    finally { oldResponse.resolve() }
  })
  await page.route('**/api/auth/login', route => {
    switched = true
    return route.fallback()
  })
  await page.route('**/api/me', route => switched
    ? route.fulfill({ json: { authenticated: true, userId: 12, id: 12, name: 'Second student', status: 'ACTIVE' } })
    : route.fallback())
  await page.route('**/api/my/profile', route => switched && route.request().method() === 'GET'
    ? route.fulfill({ json: { userId: 12, name: 'Second student', campus: 'Campus', degree: 'Computing', yearOfStudy: 2, gender: 'FEMALE' } })
    : route.fallback())

  try {
    await page.goto('/welcome/profile')
    const name = page.getByLabel('Display name')
    await name.fill('Private first account draft')
    await page.getByRole('button', { name: 'Academic & photographs', exact: true }).click()
    await page.locator('#upload-profile-photo').setInputFiles({
      name: 'avatar.png', mimeType: 'image/png', buffer: ONE_BY_ONE_PNG,
    })
    await started.promise
    await page.getByRole('button', { name: 'Account menu' }).click()
    await page.getByRole('button', { name: 'Sign out', exact: true }).click()
    await expect(page).toHaveURL(/\/welcome\/signin/)
    await page.locator('[name=email]').fill('second@campus.invalid')
    await page.locator('[name=password]').fill('synthetic-password')
    await page.getByRole('button', { name: 'Sign in', exact: true }).click()
    await expect(page).toHaveURL(/\/(?:dashboard|profile)(?:$|\?)/)
    if (!new URL(page.url()).pathname.endsWith('/profile')) {
      await page.getByRole('button', { name: 'Account menu' }).click()
      await page.getByRole('link', { name: /my profile/i }).click()
    }
    await expect(name).toHaveValue('Second student')
    release.resolve()
    await oldResponse.promise
    await expect(name).toHaveValue('Second student')
    await expect(page.getByText('Profile photo updated.')).toHaveCount(0)
    await expect(page.locator('img[src="/uploads/profiles/11/profile-11.png"]')).toHaveCount(0)
  } finally { release.resolve() }
})

test('Skybridge can retry an initial failed profile read', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  await page.route('**/api/my/profile', route => route.fulfill({ status: 503, json: {} }), { times: 1 })
  await page.goto('/welcome/profile')
  await expect(page.getByRole('button', { name: 'Save profile' })).toHaveCount(0)
  await page.getByRole('button', { name: 'Retry profile' }).click()
  await expect(page.getByLabel('Display name')).toHaveValue('Kasun Perera')
})

test('Skybridge R01 announces readable validation and focuses the invalid control in each section', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  await page.addInitScript(() => localStorage.setItem('unimatelk-theme', 'light'))
  await page.goto('/welcome/profile')

  for (const [section, field, invalid, restored, description] of [
    ['Personal details', 'Display name', '', 'Kasun Perera', 'Name cannot be blank.'],
    ['Academic & photographs', 'Year of study', '11', '2', 'Study year must be between 1 and 10.'],
    ['Contact preferences', 'Facebook profile URL', 'data:text/plain,fixture', 'https://facebook.com/kasun', 'Enter a valid link'],
  ] as const) {
    await page.getByRole('button', { name: section, exact: true }).click()
    const input = page.getByLabel(field, { exact: true })
    await input.fill(invalid)
    const otherSection = section === 'Contact preferences' ? 'Personal details' : 'Contact preferences'
    await page.getByRole('button', { name: otherSection, exact: true }).click()
    await page.getByRole('button', { name: 'Save profile' }).click()

    const alert = page.getByRole('alert').filter({ hasText: 'Fix the highlighted profile fields' })
    await expect(alert).toBeVisible()
    await expect(input).toBeFocused()
    await expect(input).toHaveAccessibleDescription(new RegExp(description))
    const contrast = await alert.evaluate(element => {
      const style = getComputedStyle(element)
      function luminance(color: string) {
        const channels = color.match(/\d+/g)?.map(Number)
        if (!channels || channels.length !== 3) throw new Error('Expected an opaque color')
        const [red, green, blue] = channels
        if (red === undefined || green === undefined || blue === undefined) throw new Error('Expected RGB channels')
        const linear = (value: number) => {
          const channel = value / 255
          return channel <= .04045 ? channel / 12.92 : ((channel + .055) / 1.055) ** 2.4
        }
        return .2126 * linear(red) + .7152 * linear(green) + .0722 * linear(blue)
      }
      const ink = luminance(style.color)
      const background = luminance(style.backgroundColor)
      return (Math.max(ink, background) + .05) / (Math.min(ink, background) + .05)
    })
    expect(contrast).toBeGreaterThanOrEqual(4.5)
    await input.fill(restored)
  }
})

test('Skybridge R02 keeps localized contrast support on upload and save announcements', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  const started = deferred<void>()
  const release = deferred<void>()
  await page.route('**/api/my/profile', async route => {
    if (route.request().method() === 'PUT') {
      started.resolve()
      await release.promise
    }
    await route.fallback()
  })
  await page.route('**/api/profile/me/cover-photo', route =>
    route.fulfill({ status: 422, json: { message: 'Cover photo rejected.' } }))

  try {
    await page.setViewportSize({ width: 1366, height: 768 })
    await page.addInitScript(() => localStorage.setItem('unimatelk-theme', 'light'))
    await page.goto('/welcome/profile')
    await page.getByRole('button', { name: 'Academic & photographs' }).click()
    const status = page.locator('.skybridge-save').getByRole('status')
    const hasLocalBacking = (element: Element) => {
      const backing = getComputedStyle(element, '::before')
      return backing.backgroundImage.match(/radial-gradient/g)?.length === 3 && backing.maskImage.includes('linear-gradient')
    }
    const guidance = page.getByText('PNG, JPEG, or WebP up to 5 MB. Photos save when uploaded.')
    await expect(guidance).toBeVisible()
    expect(await guidance.evaluate(hasLocalBacking)).toBe(true)
    await expect(status).toHaveText('No unsaved changes')
    await page.getByLabel('Faculty').fill('Draft faculty')
    await expect(status).toHaveText('Unsaved changes')
    await page.getByRole('button', { name: 'Save profile' }).click()
    await started.promise
    await expect(status).toHaveText('Saving profile…')
    expect(await status.evaluate(hasLocalBacking)).toBe(true)
    release.resolve()
    await expect(status).toHaveText('Profile saved.')

    await page.getByLabel('Upload cover photo', { exact: true }).setInputFiles({
      name: 'cover.png', mimeType: 'image/png', buffer: ONE_BY_ONE_PNG,
    })
    const error = page.getByRole('alert').filter({ hasText: 'Cover photo rejected.' })
    await expect(error).toBeVisible()
    expect(await error.evaluate(hasLocalBacking)).toBe(true)
  } finally {
    release.resolve()
  }
})

test('Skybridge R04 changes only the initials foreground across themes', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  await page.addInitScript(() => localStorage.setItem('unimatelk-theme', 'light'))
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await page.goto('/welcome/profile')
  const portrait = page.locator('.skybridge-portrait:visible')
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'light')
  await expect(portrait).toBeVisible()
  await expect(portrait).toHaveText('KP')
  await page.evaluate(() => document.fonts.ready)
  const material = (element: Element) => {
    const style = getComputedStyle(element)
    const { width, height } = element.getBoundingClientRect()
    return { color: style.color, fill: style.backgroundImage, shadow: style.boxShadow,
      radius: style.borderRadius, width, height }
  }
  await expect.poll(() => portrait.evaluate(element => {
    const { width, height } = element.getBoundingClientRect()
    return width > 0 && height > 0 && getComputedStyle(element).backgroundImage.includes('gradient(')
  })).toBe(true)
  const light = await portrait.evaluate(material)
  expect(light.width).toBeGreaterThan(0)
  expect(light.height).toBeGreaterThan(0)
  await page.getByRole('button', { name: /switch to dark theme/i }).click()
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  await expect(portrait).toBeVisible()
  await expect(portrait).not.toHaveCSS('color', light.color)
  const dark = await portrait.evaluate(material)
  expect(dark.color).not.toBe(light.color)
  expect(dark).toEqual({ ...light, color: dark.color })
})

for (const width of [320, 390]) {
  test(`Skybridge R03 and R05 keep both file inputs operable with the full focus ring visible at ${width}px`, async ({ page, browserName }) => {
    await setupMockBackend(page, { authenticated: true })
    await page.setViewportSize({ width, height: 844 })
    await page.emulateMedia({ reducedMotion: 'reduce' })
    await page.goto('/welcome/profile')
    await page.getByRole('button', { name: 'Academic & photographs' }).click()
    const tab = browserName === 'webkit' && process.platform === 'darwin' ? 'Alt+Tab' : 'Tab'
    const portrait = page.getByLabel('Upload profile photo', { exact: true })
    const cover = page.getByLabel('Upload cover photo', { exact: true })

    for (const theme of ['dark', 'light']) {
      await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
      await page.getByLabel('Year of study').focus()
      for (const [input, shortcut] of [
        [portrait, 'Edit profile photograph'],
        [cover, 'Edit cover photograph'],
      ] as const) {
        await page.keyboard.press(tab)
        await expect(input).toBeFocused()
        const measure = () => input.evaluate(element => {
          const row = (element as HTMLInputElement).labels?.[0]
          if (!row) throw new Error('Expected the visible upload label')
          const dock = document.querySelector('.flow-nav')?.getBoundingClientRect()
          const header = document.querySelector('.flow-header')?.getBoundingClientRect()
          if (!dock || !header) throw new Error('Expected the mobile dock and header')
          const bounds = row.getBoundingClientRect()
          const style = getComputedStyle(row)
          return { clearance: Math.min(dock.top - bounds.bottom, bounds.top - header.bottom),
            outline: parseFloat(style.outlineWidth), companion: style.boxShadow }
        })
        await expect.poll(async () => (await measure()).clearance).toBeGreaterThanOrEqual(6)
        expect((await measure()).outline).toBe(2)
        expect((await measure()).companion).toContain('6px')
        const chooser = page.waitForEvent('filechooser')
        await page.keyboard.press('Space')
        expect(await (await chooser).element().getAttribute('id')).toBe(await input.getAttribute('id'))

        await page.getByRole('button', { name: shortcut }).click()
        await expect(input).toBeFocused()
        await expect.poll(async () => (await measure()).clearance).toBeGreaterThanOrEqual(6)
      }
      await page.keyboard.press(tab === 'Alt+Tab' ? 'Alt+Shift+Tab' : 'Shift+Tab')
      await expect(portrait).toBeFocused()
      if (theme === 'dark') await page.getByRole('button', { name: /switch to light theme/i }).click()
    }
  })
}

test('Skybridge can save unrelated edits, replace and clear legacy social links', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  const legacy = 'https://example.invalid/legacy'
  let profile = { userId: 11, name: 'Kasun Perera', yearOfStudy: 2, facebookUrl: legacy, instagramUrl: legacy }
  const writes: Partial<typeof profile>[] = []
  await page.route('**/api/my/profile', async route => {
    if (route.request().method() === 'PUT') {
      const input = route.request().postDataJSON()
      writes.push(input)
      profile = { ...profile, ...input }
    }
    await route.fulfill({ json: profile })
  })
  await page.goto('/welcome/profile')
  const save = page.getByRole('button', { name: 'Save profile' })
  const saved = page.getByText('Profile saved.', { exact: true })
  await page.getByLabel('Display name').fill('Unrelated edit')
  await save.click()
  await expect(saved).toBeVisible()
  expect(writes[0]).not.toHaveProperty('facebookUrl')
  expect(writes[0]).not.toHaveProperty('instagramUrl')

  await page.getByRole('button', { name: 'Contact preferences' }).click()
  const facebook = page.getByLabel('Facebook profile URL')
  const instagram = page.getByLabel('Instagram profile URL')
  await expect(facebook).toHaveValue(legacy)
  await expect(instagram).toHaveValue(legacy)
  await facebook.fill('https://example.invalid/replacement')
  await save.click()
  await expect(facebook).toBeFocused()
  await expect(page.getByText('Enter a valid link from facebook.com using HTTPS.')).toBeVisible()
  expect(writes).toHaveLength(1)

  await facebook.fill('https://facebook.com/replacement')
  await instagram.clear()
  await save.click()
  await expect(saved).toBeVisible()
  expect(writes[1]).toMatchObject({ facebookUrl: 'https://facebook.com/replacement', instagramUrl: '' })
})

async function trackThemeSnapshots(page: Page) {
  await page.addInitScript(() => {
    localStorage.setItem('unimatelk-theme', 'light')
    const start = document.startViewTransition?.bind(document)
    if (!start) return
    document.startViewTransition = callback => {
      document.documentElement.dataset.testSnapshotStarted = 'true'
      return start(callback)
    }
  })
}

async function pauseArtworkReveal(page: Page) {
  await page.waitForFunction(() => {
    const picture = document.querySelector('picture[data-sunrise-artwork]')
    const animation = picture?.querySelector('img')?.getAnimations().find(candidate => {
      const effect = candidate.effect as KeyframeEffect | null
      return effect?.getTiming().duration === 800 && effect.getKeyframes().every(frame =>
        typeof frame.clipPath === 'string' && frame.clipPath.startsWith('circle('))
    })
    animation?.pause()
    return Boolean(animation)
  })
}

const temporaryThemeLayers = '[data-sunrise-bloom], [data-sunrise-artwork], [data-aurora-outgoing], [data-fluid-portrait]'

for (const scene of [
  { path: 'dashboard', artwork: '.flow-library img', content: 'Student Match 1', deny: '**/api/chat/rooms' },
  { path: 'discover', artwork: '.gallery-art img', content: 'Achini Jayawardena', deny: '**/api/requests/24' },
  { path: 'requests', artwork: '.circle-art img', content: 'Protected connection fixture', deny: '**/api/requests/39/accept' },
] as const) {
  test(`same-route authorization loss clears an active theme transition on ${scene.path}`, async ({ page }) => {
    await page.setViewportSize({ width: 1440, height: 900 })
    await setupMockBackend(page, { authenticated: true })
    await trackThemeSnapshots(page)
    if (scene.path === 'requests') {
      await page.route('**/api/requests/incoming', route =>
        route.fulfill({ json: [circleRequest(39, scene.content, 'ROOMMATE')] }))
    }
    let deniedAt: string | undefined
    await page.goto('/welcome/' + scene.path)
    const privateContent = page.getByText(scene.content, { exact: true }).first()
    await expect(privateContent).toBeVisible()
    await page.locator(scene.artwork).evaluate((image: HTMLImageElement) => image.decode())
    await expect.poll(() => page.evaluate(() => performance.getEntriesByType('resource')
      .some(entry => entry.name.match(/(?:library|courtyard|sky-terrace)-dark-\d+\.(?:avif|webp)$/)))).toBe(true)

    await page.route(scene.deny, async route => {
      deniedAt = new URL(page.url()).pathname
      await route.fulfill({ status: 401, json: {} })
    })
    await page.getByRole('button', { name: 'Switch to dark theme' }).evaluate(button => (button as HTMLButtonElement).click())
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
    await pauseArtworkReveal(page)
    expect(await page.locator('html').getAttribute('data-test-snapshot-started')).toBeNull()

    if (scene.path === 'dashboard') {
      await page.evaluate(() => window.dispatchEvent(new Event('focus')))
    } else if (scene.path === 'discover') {
      const card = privateContent.locator('xpath=ancestor::article')
      await card.getByRole('button', { name: 'Send request to be roommates', exact: true }).evaluate(button => (button as HTMLButtonElement).click())
    } else {
      await page.getByRole('button', { name: 'Accept', exact: true }).evaluate(button => (button as HTMLButtonElement).click())
    }

    await expect(page).toHaveURL(/\/welcome\/signin/)
    expect(deniedAt).toBe('/welcome/' + scene.path)
    await expect(privateContent).toHaveCount(0)
    await expect(page.locator(temporaryThemeLayers)).toHaveCount(0)
    await expect.poll(() => page.evaluate(() => document.getAnimations().some(animation =>
      (animation.effect as KeyframeEffect | null)?.pseudoElement?.startsWith('::view-transition')))).toBe(false)
  })
}

for (const { photograph, refused, label } of [
  { photograph: false, refused: false, label: 'initials only' },
  { photograph: true, refused: false, label: 'a photograph' },
  { photograph: true, refused: true, label: 'a same-route access refusal' },
]) {
  test(`same-route Connections removal discards the active theme reveal with ${label}`, async ({ page }) => {
    await page.setViewportSize({ width: 1440, height: 900 })
    await setupMockBackend(page, { authenticated: true })
    await trackThemeSnapshots(page)
    const photo = '/uploads/profiles/63/profile-63.png'
    const removed = { ...circleRequest(43, 'Protected removal fixture', 'SOCIAL'), fromPicture: photograph ? photo : null }
    const remaining = circleRequest(44, 'Remaining student fixture', 'SOCIAL')
    let declined = false
    const requestStarted = deferred<void>()
    const release = deferred<void>()
    const refresh = deferred<void>()
    await page.route('**/api/requests/incoming', async route => {
      if (declined && refused) await refresh.promise
      await route.fulfill({ json: declined ? [remaining] : [removed, remaining] })
    })
    await page.route('**/api/requests/43/reject', async route => {
      requestStarted.resolve()
      await release.promise
      declined = true
      await route.fulfill(refused ? { status: 403, json: {} } : { json: { ...removed, status: 'REJECTED' } })
    })
    if (photograph) await page.route('**' + photo, route => route.fulfill({ contentType: 'image/png', body: ONE_BY_ONE_PNG }))

    try {
      await page.goto('/welcome/requests')
      const card = page.getByRole('article', { name: removed.fromName })
      await expect(card).toBeVisible()
      if (photograph) {
        await expect(card.locator('img')).toBeVisible()
        await card.locator('img').evaluate((image: HTMLImageElement) => image.decode())
      } else {
        await expect(card.locator('img')).toHaveCount(0)
        await expect(card.getByText('PR', { exact: true })).toBeVisible()
      }
      await page.locator('.circle-art img').evaluate((image: HTMLImageElement) => image.decode())
      await expect.poll(() => page.evaluate(() => performance.getEntriesByType('resource')
        .some(entry => /sky-terrace-dark-\d+\.(avif|webp)$/.test(entry.name)))).toBe(true)
      await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
      await page.getByRole('button', { name: 'Switch to dark theme' }).evaluate(button => (button as HTMLButtonElement).click())
      await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
      await pauseArtworkReveal(page)
      expect(await page.locator('html').getAttribute('data-test-snapshot-started')).toBeNull()
      const artwork = page.locator('picture[data-sunrise-artwork]')
      expect(await artwork.evaluate(element => (element as HTMLElement).style.getPropertyValue('--sunrise-old-image')))
        .toMatch(/\/coastal-terrace\/sky-terrace-light-\d+\.(avif|webp)/)

      await card.getByRole('button', { name: 'Decline', exact: true }).evaluate(button => (button as HTMLButtonElement).click())
      await requestStarted.promise
      await expect(card).toBeVisible()
      await expect(artwork).toHaveCount(1)
      release.resolve()
      if (refused) {
        await expect(page.getByRole('alert')).toHaveText('The request could not be updated. Check its current status below.')
        await expect(card).toBeVisible()
        await expect(page.locator(temporaryThemeLayers)).toHaveCount(0)
        refresh.resolve()
      }
      await expect(card).toHaveCount(0)
      await expect(page.getByRole('article', { name: remaining.fromName })).toBeVisible()
      await expect(page).toHaveURL(/\/welcome\/requests$/)

      await expect(page.locator(temporaryThemeLayers)).toHaveCount(0)
      expect(await page.locator('html').getAttribute('data-test-snapshot-started')).toBeNull()
      expect(await page.locator('.circle-art').evaluate(element =>
        (element as HTMLElement).style.getPropertyValue('--sunrise-old-image'))).toBe('')
    } finally {
      release.resolve()
      refresh.resolve()
    }
  })
}

test('rapid workspace theme switches apply immediately and cancel the previous artwork and icon', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  await trackThemeSnapshots(page)
  await page.goto('/welcome/discover')
  await expect(page.getByText('Achini Jayawardena', { exact: true })).toBeVisible()
  await page.locator('.gallery-art img').evaluate((image: HTMLImageElement) => image.decode())
  await page.getByRole('button', { name: 'Switch to dark theme' }).evaluate(button => (button as HTMLButtonElement).click())
  await pauseArtworkReveal(page)

  const result = await page.locator('.flow-theme').evaluate(control => {
    const firstReveal = document.querySelector('picture[data-sunrise-artwork] img')?.getAnimations()[0]
    const firstIcon = control.querySelector('svg')?.getAnimations().find(animation =>
      animation.effect?.getTiming().duration === 400)
    for (const animation of [firstReveal, firstIcon]) animation?.pause()
    const chosen = []
    for (let i = 0; i < 3; i++) {
      (control as HTMLButtonElement).click()
      chosen.push([document.documentElement.dataset.theme, localStorage.getItem('unimatelk-theme')])
    }
    return {
      chosen,
      firstStopped: firstReveal?.playState === 'idle' && firstIcon?.playState === 'idle',
      icons: control.querySelector('svg')?.getAnimations().map(animation => animation.effect?.getTiming().duration),
      artworkLayers: document.querySelectorAll('[data-sunrise-artwork]').length,
    }
  })
  expect(result).toEqual({ chosen: [['light', 'light'], ['dark', 'dark'], ['light', 'light']],
    firstStopped: true, icons: [400], artworkLayers: 1 })
  await expect(page.locator(temporaryThemeLayers)).toHaveCount(0)
  expect(await page.locator('html').getAttribute('data-test-snapshot-started')).toBeNull()
})

test('signed-out Landing uses the 800ms artwork reveal and 400ms icon', async ({ page }) => {
  await setupMockBackend(page)
  await trackThemeSnapshots(page)
  await page.goto('/welcome/')
  await expect(page.getByRole('link', { name: 'Home', exact: true })).toHaveAttribute('aria-current', 'page')
  await page.locator('.coast-art img').evaluate((image: HTMLImageElement) => image.decode())
  const result = await page.getByRole('button', { name: 'Switch to dark theme' }).evaluate(control => {
    const rect = control.getBoundingClientRect()
    const button = control as HTMLButtonElement
    button.click()
    const image = document.querySelector('picture[data-sunrise-artwork] img')
    const bounds = image?.getBoundingClientRect()
    const reveal = image?.getAnimations()[0]?.effect as KeyframeEffect | undefined
    const circles = reveal?.getKeyframes() ?? []
    const origin = bounds ? [rect.left + rect.width / 2 - bounds.left, rect.top + rect.height / 2 - bounds.top] : null
    return {
      theme: document.documentElement.dataset.theme,
      preference: localStorage.getItem('unimatelk-theme'),
      artworkDuration: reveal?.getTiming().duration,
      easing: reveal?.getTiming().easing,
      actualOrigin: String(circles[0]?.clipPath).match(/at ([^ ]+) ([^)]+)/)?.slice(1).map(value => parseFloat(value)),
      origin,
      iconDuration: control.querySelector('svg')?.getAnimations()[0]?.effect?.getTiming().duration,
    }
  })
  expect(result).toMatchObject({
    theme: 'dark', preference: 'dark', artworkDuration: 800, iconDuration: 400, easing: 'cubic-bezier(0.22, 1, 0.36, 1)',
  })
  expect(result.actualOrigin?.[0]).toBeCloseTo(result.origin?.[0] ?? NaN, 2)
  expect(result.actualOrigin?.[1]).toBeCloseTo(result.origin?.[1] ?? NaN, 2)
  expect(await page.locator('html').getAttribute('data-test-snapshot-started')).toBeNull()
  await page.keyboard.press('Escape')
  await expect(page.locator(temporaryThemeLayers)).toHaveCount(0)
})

for (const signedIn of [true, false]) {
  test(`${signedIn ? 'Signed-in Landing' : 'Sign-in form'} uses artwork only for theme changes`, async ({ page }) => {
    await setupMockBackend(page, { authenticated: signedIn })
    await trackThemeSnapshots(page)
    await page.goto(signedIn ? '/welcome/' : '/welcome/signin')
    if (signedIn) await expect(page.getByRole('banner').getByRole('link', { name: 'Open dashboard' })).toBeVisible()
    else await page.getByLabel('Password', { exact: true }).fill('Synthetic untouched value')
    await page.locator(signedIn ? '.coast-art img' : '.entry-art img')
      .evaluate((image: HTMLImageElement) => image.decode())
    await page.getByRole('button', { name: 'Switch to dark theme' }).evaluate(button => (button as HTMLButtonElement).click())
    await pauseArtworkReveal(page)
    expect(await page.locator('html').getAttribute('data-test-snapshot-started')).toBeNull()
    if (!signedIn) await expect(page.getByLabel('Password', { exact: true })).toHaveValue('Synthetic untouched value')
    await page.keyboard.press('Escape')
    await expect(page.locator(temporaryThemeLayers)).toHaveCount(0)
  })
}

async function expectLandingArtworkOnly(page: Page) {
  await page.getByRole('button', { name: 'Switch to dark theme' })
    .evaluate(button => (button as HTMLButtonElement).click())
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  expect(await page.locator('html').getAttribute('data-test-snapshot-started')).toBeNull()
  await pauseArtworkReveal(page)
  await page.keyboard.press('Escape')
  await expect(page.locator(temporaryThemeLayers)).toHaveCount(0)
}

for (const result of ['pending', '503', 'network failure', 'restricted'] as const) {
  test(`Landing never captures the document when session verification is ${result}`, async ({ page }) => {
    await setupMockBackend(page)
    await trackThemeSnapshots(page)
    const started = deferred<void>()
    const release = deferred<void>()
    await page.route('**/api/me', async route => {
      started.resolve()
      if (result === 'pending') await release.promise
      if (result === 'network failure') await route.abort('failed')
      else await route.fulfill({ status: result === '503' ? 503 : result === 'restricted' ? 403 : 401, json: {} })
    })
    try {
      await page.goto('/welcome/')
      await started.promise
      const home = page.getByRole('navigation', { name: 'Main navigation' }).getByRole('link', { name: 'Home' })
      if (result === 'pending') await expect(home).toHaveAttribute('href', '/welcome/dashboard')
      else await expect(home).toHaveAttribute('aria-current', 'page')
      await page.locator('.coast-art img').evaluate((image: HTMLImageElement) => image.decode())
      await expect.poll(() => page.evaluate(() => performance.getEntriesByType('resource')
        .some(entry => /campus-dark-\d+\.(avif|webp)$/.test(entry.name)))).toBe(true)
      await expectLandingArtworkOnly(page)
    } finally {
      release.resolve()
    }
  })
}

test('a superseded Landing 401 cannot authorize capture after interrupted sign-in verification', async ({ page }) => {
  await setupMockBackend(page)
  await trackThemeSnapshots(page)
  const initialStarted = deferred<void>()
  const releaseInitial = deferred<void>()
  const initialCompleted = deferred<void>()
  let reads = 0
  await page.route('**/api/me', async route => {
    if (++reads > 1) return route.fulfill({ status: 503, json: {} })
    initialStarted.resolve()
    await releaseInitial.promise
    try {
      await route.fulfill({ status: 401, json: {} })
    } catch {
      // The old transport can already have been aborted by the identity change.
    } finally {
      initialCompleted.resolve()
    }
  })
  try {
    await page.goto('/welcome/')
    await initialStarted.promise
    await page.getByRole('banner').getByRole('link', { name: 'Sign in', exact: true }).filter({ visible: true }).click()
    await page.getByLabel('Email', { exact: true }).fill('guest@campus.invalid')
    await page.getByLabel('Password', { exact: true }).fill('Synthetic-password')
    const retry = page.waitForResponse(response => response.url().endsWith('/api/me') && response.status() === 503)
    await page.getByRole('button', { name: 'Sign in', exact: true }).click()
    await retry
    releaseInitial.resolve()
    await initialCompleted.promise
    await page.getByRole('link', { name: 'UniMateLK home' }).click()
    await expect(page).toHaveURL(/\/welcome\/$/)
    await expect(page.getByRole('link', { name: 'Home', exact: true })).toHaveAttribute('aria-current', 'page')
    await page.locator('.coast-art img').evaluate((image: HTMLImageElement) => image.decode())
    await expectLandingArtworkOnly(page)
  } finally {
    releaseInitial.resolve()
  }
})

test('entering sign-in during a guest artwork reveal clears it before the identity changes', async ({ page }) => {
  await setupMockBackend(page)
  await trackThemeSnapshots(page)
  await page.goto('/welcome/')
  await expect(page.getByRole('link', { name: 'Home', exact: true })).toHaveAttribute('aria-current', 'page')
  await page.locator('.coast-art img').evaluate((image: HTMLImageElement) => image.decode())
  await expect.poll(() => page.evaluate(() => performance.getEntriesByType('resource')
    .some(entry => /campus-dark-\d+\.(avif|webp)$/.test(entry.name)))).toBe(true)
  await page.getByRole('button', { name: 'Switch to dark theme' }).click()
  await pauseArtworkReveal(page)
  expect(await page.locator('html').getAttribute('data-test-snapshot-started')).toBeNull()

  // Bypass pointer/keyboard cancellation so the route and session cleanup are exercised.
  await page.getByRole('banner').getByRole('link', { name: 'Sign in', exact: true }).filter({ visible: true })
    .evaluate(link => (link as HTMLAnchorElement).click())
  await expect(page).toHaveURL(/\/welcome\/signin/)
  await expect(page.locator(temporaryThemeLayers)).toHaveCount(0)
  await page.getByLabel('Email', { exact: true }).fill('guest@campus.invalid')
  await page.getByLabel('Password', { exact: true }).fill('Synthetic-password')
  await page.getByRole('button', { name: 'Sign in', exact: true }).click()
  await expect(page).toHaveURL(/\/welcome\/dashboard$/)
  await page.getByRole('link', { name: 'UniMateLK home' }).click()
  await expect(page.getByRole('banner').getByRole('link', { name: 'Open dashboard' })).toBeVisible()
  await page.locator('.coast-art img').evaluate((image: HTMLImageElement) => image.decode())
  await page.getByRole('button', { name: 'Switch to light theme' }).evaluate(button => (button as HTMLButtonElement).click())
  expect(await page.locator('html').getAttribute('data-test-snapshot-started')).toBeNull()
  await pauseArtworkReveal(page)
  await page.keyboard.press('Escape')
  await expect(page.locator(temporaryThemeLayers)).toHaveCount(0)
})

test('a sign-in in another tab cannot trigger a native theme snapshot from stale Landing state', async ({ page, context }) => {
  const otherTab = await context.newPage()
  try {
    await setupMockBackend(page, { authenticated: true })
    await setupMockBackend(otherTab, { authenticated: true })
    await trackThemeSnapshots(page)
    let landingReads = 0
    let sessionCreated = false
    await page.route('**/api/me', async route => {
      landingReads++
      if (sessionCreated) return route.fallback()
      await route.fulfill({ status: 401, json: {} })
    })
    await otherTab.route('**/api/me', route => sessionCreated ? route.fallback() :
      route.fulfill({ status: 401, json: {} }))
    await otherTab.route('**/api/auth/login', async route => {
      await context.addCookies([{
        name: 'snapshot-qa', value: 'authenticated', url: new URL(route.request().url()).origin,
        httpOnly: true, sameSite: 'Lax',
      }])
      sessionCreated = true
      await route.fulfill({ json: { ok: true } })
    })

    await page.goto('/welcome/')
    const home = page.getByRole('link', { name: 'Home', exact: true })
    await expect(home).toHaveAttribute('aria-current', 'page')
    await page.locator('.coast-art img').evaluate((image: HTMLImageElement) => image.decode())
    await expect.poll(() => page.evaluate(() => performance.getEntriesByType('resource')
      .some(entry => /campus-dark-\d+\.(avif|webp)$/.test(entry.name)))).toBe(true)

    await otherTab.goto('/welcome/signin')
    await otherTab.getByLabel('Email', { exact: true }).fill('signed-in-elsewhere@campus.invalid')
    await otherTab.getByLabel('Password', { exact: true }).fill('Synthetic-password')
    await otherTab.getByRole('button', { name: 'Sign in', exact: true }).click()
    await expect(otherTab).toHaveURL(/\/welcome\/dashboard$/)
    expect((await context.cookies()).some(cookie => cookie.name === 'snapshot-qa' && cookie.value === 'authenticated')).toBe(true)

    await page.bringToFront()
    await expect(home).toHaveAttribute('aria-current', 'page')
    await expectLandingArtworkOnly(page)
    expect(landingReads).toBe(1)
  } finally {
    await otherTab.close()
  }
})

test('Sunrise Bloom keeps its icon fallback without eligible decorative artwork', async ({ page }) => {
  await setupMockBackend(page)
  await trackThemeSnapshots(page)
  await page.goto('/welcome/')
  await page.locator('.coast-art').evaluate(picture => picture.remove())
  const result = await page.getByRole('button', { name: 'Switch to dark theme' }).evaluate(control => {
    const button = control as HTMLButtonElement
    button.click()
    return {
      theme: document.documentElement.dataset.theme,
      icon: button.querySelector('svg')?.getAnimations()[0]?.effect?.getTiming().duration,
    }
  })
  expect(result).toEqual({ theme: 'dark', icon: 400 })
  expect(await page.locator('html').getAttribute('data-test-snapshot-started')).toBeNull()
  await expect(page.locator(temporaryThemeLayers)).toHaveCount(0)
})

test('My Profile displays and copies the permanent UniMateLK ID', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  const id = 'ULK-AB12-CD34-EF56-7890-1234'
  await page.route('**/api/users/me/public-id', route => route.fulfill({ json: { publicId: id } }))
  await page.addInitScript(() => {
    Object.defineProperty(navigator, 'clipboard', { value: { writeText: async (text: string) => {
      document.documentElement.dataset.copiedStudentId = text
    } } })
  })
  for (const width of [1440, 390]) {
    await page.setViewportSize({ width, height: 844 })
    await page.goto('/welcome/profile')
    const studentId = page.getByRole('region', { name: 'UniMateLK ID' })
    await expect(studentId.getByText(id)).toBeVisible()
    await studentId.getByRole('button', { name: 'Copy ID' }).click()
    await expect(studentId.getByRole('status')).toHaveText('UniMateLK ID copied.')
    await expect(page.locator('html')).toHaveAttribute('data-copied-student-id', id)
  }
})

for (const theme of ['light', 'dark']) {
  test(`FU02 shared capsule and Connections terrace in ${theme}`, async ({ page }) => {
    await setupMockBackend(page, { authenticated: true })
    await page.emulateMedia({ reducedMotion: 'reduce' })
    await page.addInitScript(value => localStorage.setItem('unimatelk-theme', value), theme)
    for (const path of ['friends', 'requests']) {
      await page.goto('/welcome/' + path)
      await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
      await page.locator('.circle-art img').evaluate((img: HTMLImageElement) => img.decode())
      const trigger = page.locator('.flow-account')
      const menu = page.locator('.flow-menu')
      for (const width of [320, 390, 430, 672, 960, 1440]) {
        await page.setViewportSize({ width, height: 800 })
        await trigger.press('Enter')
        await expect(menu).toBeVisible()
        await expect(menu.locator('a').first()).toBeFocused()
        const geometry = await page.locator('.flow-header').evaluate(header => {
          const bounds = header.getBoundingClientRect()
          const edge = getComputedStyle(header, '::before')
          const menu = header.querySelector('.flow-menu')!.getBoundingClientRect()
          return {
            art: document.querySelector('.circle-art')!.getBoundingClientRect().top + scrollY,
            border: edge.borderTopWidth, radius: edge.borderRadius, shadow: edge.boxShadow,
            aligned: Math.abs(bounds.right - menu.right) < 1,
            inside: menu.left >= 0 && menu.right <= innerWidth && menu.bottom <= innerHeight,
            inset: bounds.left > 0 && bounds.right < innerWidth,
          }
        })
        expect(geometry).toMatchObject({ art: 0, border: '1px', radius: '999px', aligned: true, inside: true, inset: true })
        expect(geometry.shadow).not.toContain('inset')
        await page.keyboard.press('Escape')
        await expect(trigger).toBeFocused()
        await expect(menu).toBeHidden()
      }
      await page.setViewportSize({ width: 320, height: 700 })
      await page.evaluate(() => { document.documentElement.style.fontSize = '125%' })
      await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth)).toBe(320)
    }
  })
}
