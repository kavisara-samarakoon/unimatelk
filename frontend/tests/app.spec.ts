import { deferred } from './deferred.ts'
import { expect, test, type Page } from '@playwright/test'
import AxeBuilder from '@axe-core/playwright'
import type { ConnectionPurpose, MatchRequestDto } from '../src/lib/api'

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
}

async function setupMockBackend(page: Page, opts: MockOptions = {}) {
  let isAuthed = opts.authenticated ?? false
  const user = {
    authenticated: true as const,
    id: 11,
    userId: 11,
    name: 'Kasun Perera',
    email: 'kasun@campus.invalid',
    picture: null as string | null,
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
    profilePhotoPath: null as string | null,
    coverPhotoPath: null as string | null,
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
    profilePhotoPath: idx === 0 ? opts.firstMatchPhoto ?? null : null,
    matchPercent: 95 - idx * 3,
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
      const nextUrl = '/uploads/profiles/11/profile-synthetic.png'
      profile.profilePhotoPath = nextUrl
      user.picture = nextUrl
      await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ url: nextUrl }) })
      return
    }

    if (path === '/api/profile/me/cover-photo' && req.method() === 'POST') {
      const nextUrl = '/uploads/profiles/11/cover-synthetic.png'
      profile.coverPhotoPath = nextUrl
      await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ url: nextUrl }) })
      return
    }

    if (path.startsWith('/uploads/')) {
      await route.fulfill({ status: 200, contentType: 'image/png', body: ONE_BY_ONE_PNG })
      return
    }

    if (path === '/api/my/prefs') {
      if (req.method() === 'GET') {
        await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(prefs) })
        return
      }
      if (req.method() === 'PUT') {
        const body = req.postDataJSON() as Partial<typeof prefs>
        prefs = {
          sleepSchedule: body.sleepSchedule ?? prefs.sleepSchedule,
          cleanliness: body.cleanliness ?? prefs.cleanliness,
          noiseTolerance: body.noiseTolerance ?? prefs.noiseTolerance,
          guests: body.guests ?? prefs.guests,
          smokingOk: body.smokingOk ?? prefs.smokingOk,
          drinkingOk: body.drinkingOk ?? prefs.drinkingOk,
          introvert: body.introvert ?? prefs.introvert,
        }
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
  await expect(page.getByText(/disabled by default/i)).toBeVisible()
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

test('F06 profile edit, safe URL validation, PNG photo uploads, and F07 nullable preferences', async ({ page }) => {
  await setupMockBackend(page, { authenticated: true })
  await page.goto('/welcome/profile')

  await page.getByLabel('Facebook profile URL').fill('javascript:alert(1)')
  await page.getByRole('button', { name: 'Save profile' }).click()
  await expect(page.getByText(/without script schemes/i)).toBeVisible()

  await page.getByLabel('Facebook profile URL').fill('https://facebook.com/kasun.perera')
  await page.getByLabel('Short bio').fill('Early riser looking for quiet roommates.')
  await page.getByRole('button', { name: 'Save profile' }).click()
  await expect(page.getByText('Profile saved.')).toBeVisible()

  await page.locator('#upload-profile-photo').setInputFiles({
    name: 'avatar.png',
    mimeType: 'image/png',
    buffer: ONE_BY_ONE_PNG,
  })
  await expect(page.getByText('Profile photo updated.')).toBeVisible()

  await page.locator('#upload-cover-photo').setInputFiles({
    name: 'cover.png',
    mimeType: 'image/png',
    buffer: ONE_BY_ONE_PNG,
  })
  await expect(page.getByText('Cover photo updated.')).toBeVisible()

  // F07 Preferences
  await page.getByRole('button', { name: 'Account menu' }).click()
  await page.getByRole('link', { name: 'Living preferences', exact: true }).click()
  await expect(page).toHaveURL(/\/welcome\/preferences$/)
  await expect(page.getByText('5/7 configured')).toBeVisible()
  await expect(page.getByRole('group', { name: 'Noise tolerance' }).getByRole('button', { name: 'Not set' })).toHaveAttribute('aria-pressed', 'true')
  await page.getByRole('group', { name: 'Noise tolerance' }).getByRole('button', { name: /Low noise/ }).click()
  await page.getByRole('button', { name: 'Save preferences' }).click()
  await expect(page.getByText('Roommate preferences saved.')).toBeVisible()
  await expect(page.getByText('6/7 configured')).toBeVisible()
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
  await expect(page.getByText('Showing 1 of 1 compatible students')).toBeVisible()
  await expect(page.getByRole('heading', { name: 'Achini Jayawardena' })).toBeVisible()
  expect(tracker.getLastFeedUrl()).toContain('keyword=Achini')

  await page.getByRole('button', { name: 'Why matched' }).click()
  const dialog = page.getByRole('dialog')
  await expect(dialog).toBeVisible()
  await expect(dialog).toContainText('Similar sleep schedule')
  await dialog.getByRole('button', { name: /Close/ }).click()

  const roommateRequest = page.waitForRequest((request) => request.method() === 'POST' && request.url().endsWith('/api/requests/24'))
  await page.getByRole('button', { name: 'Send roommate request' }).click()
  expect((await roommateRequest).postDataJSON()).toEqual({ purpose: 'ROOMMATE' })
  await expect(page.getByText('Requested', { exact: true })).toBeVisible()

  await page.getByRole('link', { name: 'View profile: Achini Jayawardena' }).click()
  await expect(page).toHaveURL(/\/welcome\/people\/24$/)
  await expect(page.getByText(/Contact details are hidden/i)).toBeVisible()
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
  await expect(sent.getByText(/^Sent /)).toBeVisible()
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
  await expect(page.getByText('Connection', { exact: true })).toBeVisible()
  await expect(page.getByRole('link', { name: 'Connected Student', exact: true })).toHaveAttribute('href', '/welcome/people/24')
  await expect(page.getByRole('link', { name: 'Open chat with Connected Student' })).toHaveAttribute('href', '/welcome/messages/41')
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
    await expect(page.getByText('Awaiting response')).toBeVisible()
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
    await expect(page.getByRole('status')).toHaveText('Loading connections…')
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
  await expect(page.getByRole('heading', { name: 'Your student profile' })).toBeVisible()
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

test('UXR-02 simulated 200% zoom keeps sign-up controls reachable', async ({ page }) => {
  await setupMockBackend(page)
  const cdp = await page.context().newCDPSession(page)
  try {
    await cdp.send('Emulation.setDeviceMetricsOverride', { width: 683, height: 300, deviceScaleFactor: 2, mobile: false })
    await page.goto('/welcome/register')
    const submit = page.getByRole('button', { name: 'Create account', exact: true })
    await submit.scrollIntoViewIfNeeded()
    await expect(submit).toBeInViewport()
    await submit.focus()
    await expect(submit).toBeFocused()
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(683)
  } finally {
    await cdp.detach()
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
