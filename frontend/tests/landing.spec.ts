import { expect, test, type Locator, type Page } from '@playwright/test'
import AxeBuilder from '@axe-core/playwright'
import { deferred } from './deferred.ts'

const sizes = [[320, 568], [375, 667], [390, 844], [393, 852], [667, 375], [768, 1024], [1024, 768],
  [1280, 650], [1366, 600], [1440, 900], [1568, 1182], [1920, 1080], [2560, 1440]] as const

for (const [width, height] of sizes) {
  test(`layout fits at ${width} × ${height}`, async ({ page }) => {
    await page.setViewportSize({ width, height })
    await page.goto('/welcome/')
    await expect(page.getByRole('heading', { level: 1 })).toBeVisible()
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(width)
    for (const control of await page.getByRole('main').getByRole('link').all()) {
      await control.scrollIntoViewIfNeeded()
      await expect(control).toBeInViewport()
      expect((await control.boundingBox())?.height).toBeGreaterThanOrEqual(44)
    }
    await expect(page.getByRole('button', { name: /Switch to (light|dark) theme/ })).toBeVisible()
  })
}

test('landing uses the canonical desktop capsule and university-neutral copy', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/welcome/')
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Find your ideal university roommate.')
  await expect(page.getByText('Find compatible roommates, connect with university students and make campus life easier.', { exact: true })).toBeVisible()
  const header = page.getByRole('banner')
  const box = await header.boundingBox()
  expect(box?.width).toBeCloseTo(1195.19, 1)
  expect(box?.height).toBeCloseTo(68, 1)
  await expect(header).toHaveCSS('position', 'sticky')
  const nav = header.getByRole('navigation', { name: 'Main navigation' })
  const links = nav.getByRole('link')
  await expect(links).toHaveText(['Home', 'Discover', 'Safety'])
  await expect(nav.getByRole('button', { name: 'About', exact: true })).toHaveCount(0)
  await expect(nav.getByRole('link', { name: 'Home', exact: true })).toHaveAttribute('aria-current', 'page')
  const slotWidth = (await nav.boundingBox())!.width / 3
  for (const link of await links.all()) {
    expect((await link.boundingBox())?.width).toBeCloseTo(slotWidth, 1)
  }
  expect((await nav.locator('.flow-nav-indicator').boundingBox())?.width).toBeCloseTo(slotWidth, 1)
})

test('default dark, instant keyboard toggle and persistence without system tracking', async ({ page }) => {
  await page.emulateMedia({ colorScheme: 'light' })
  await page.goto('/welcome/')
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  const toggle = page.getByRole('button', { name: 'Switch to light theme' })
  await toggle.focus()
  await page.keyboard.press('Enter')
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'light')
  await page.emulateMedia({ colorScheme: 'dark', reducedMotion: 'reduce' })
  await page.reload()
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'light')
  await expect(page.locator('.coast-hero-copy')).toHaveCSS('animation-name', 'none')
  await expect(page.getByRole('combobox')).toHaveCount(0)
  await expect(page.getByRole('option', { name: 'System' })).toHaveCount(0)
})

test('an explicit legacy system choice migrates once before the application runs', async ({ page }) => {
  await page.emulateMedia({ colorScheme: 'light' })
  await page.addInitScript(() => {
    if (!sessionStorage.getItem('migration-fixture')) {
      localStorage.setItem('unimatelk-theme', 'system')
      sessionStorage.setItem('migration-fixture', 'ready')
    }
  })
  const script = page.waitForResponse(response => response.url().endsWith('/theme-init.js'))
  await page.goto('/welcome/')
  expect((await script).ok()).toBe(true)
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'light')
  expect(await page.evaluate(() => localStorage.getItem('unimatelk-theme'))).toBe('light')
  await page.emulateMedia({ colorScheme: 'dark' })
  await page.reload()
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'light')
})

test('mobile disclosure, keyboard focus, Escape and orientation changes', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/welcome/')
  await page.keyboard.press('Tab')
  await expect(page.getByRole('link', { name: 'Skip to content' })).toBeFocused()
  await page.keyboard.press('Enter')
  await expect(page.getByRole('main')).toBeFocused()
  const menu = page.getByRole('button', { name: 'Menu' })
  await menu.focus()
  await page.keyboard.press('Enter')
  await expect(page.getByRole('link', { name: 'Home', exact: true })).toBeFocused()
  await page.keyboard.press('Escape')
  await expect(menu).toBeFocused()
  await menu.click()
  const nav = page.getByRole('navigation', { name: 'Main navigation' })
  await expect(nav.getByRole('link')).toHaveText(['Home', 'Discover', 'Safety', 'Sign in', 'Create account'])
  await expect(nav.getByRole('button', { name: 'About', exact: true })).toHaveCount(0)
  await nav.getByRole('link', { name: 'Home', exact: true }).click()
  await expect(menu).toHaveAttribute('aria-expanded', 'false')
  await expect(menu).toBeFocused()
  for (let repeat = 0; repeat < 3; repeat++) {
    await menu.click()
    await page.keyboard.press('Escape')
    await expect(menu).toHaveAttribute('aria-expanded', 'false')
  }
  await menu.click()
  await page.setViewportSize({ width: 1024, height: 768 })
  await expect(menu).toBeHidden()
  await expect(page.locator('#primary-navigation')).not.toHaveClass(/is-open/)
  await page.setViewportSize({ width: 390, height: 844 })
  await expect(menu).toHaveAttribute('aria-expanded', 'false')
})

test('returning to the homepage within a signed-in session offers the dashboard', async ({ page }) => {
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/me') {
      return route.fulfill({ json: { userId: 42, name: 'Sample Student', role: 'STUDENT', status: 'ACTIVE' } })
    }
    return route.fulfill({ json: path === '/api/matches/feed' ? { items: [] } : [] })
  })
  await page.goto('/welcome/dashboard')
  await page.getByRole('button', { name: 'Account menu' }).click()
  await page.getByRole('link', { name: 'Landing page' }).click()
  await expect(page.getByRole('banner').getByRole('link', { name: 'Open dashboard' })).toHaveAttribute('href', '/welcome/dashboard')
  await expect(page.getByRole('link', { name: 'Sign in', exact: true })).toHaveCount(0)
  await expect(page).toHaveTitle('UniMateLK — Find your people')
})

test('direct landing and reload offer the dashboard after session confirmation', async ({ page }) => {
  const release = deferred<void>()
  const started = deferred<void>()
  let status = 200
  await page.route('**/api/me', async route => {
    started.resolve()
    await release.promise
    return route.fulfill({ status, json: status === 200
      ? { userId: 42, name: 'Sample Student', role: 'STUDENT', status: 'ACTIVE' }
      : {} })
  })
  try {
    const banner = page.getByRole('banner')
    const guest = banner.getByRole('link', { name: 'Create account', exact: true })
    const dashboard = banner.getByRole('link', { name: 'Open dashboard' })
    await page.goto('/welcome/', { waitUntil: 'domcontentloaded' })
    await started.promise
    await expect(guest).toBeVisible()
    await expect(dashboard).toHaveCount(0)
    release.resolve()
    await expect(dashboard).toHaveAttribute('href', '/welcome/dashboard')
    await expect(guest).toHaveCount(0)
    await page.reload()
    await expect(dashboard).toBeVisible()

    for (const failure of [503, 401]) {
      status = failure
      const read = page.waitForResponse(response => new URL(response.url()).pathname === '/api/me' && response.status() === failure)
      await page.reload()
      await read
      await expect(guest).toBeVisible()
      await expect(dashboard).toHaveCount(0)
      await expect(page).toHaveURL(/\/welcome\/$/)
    }
  } finally { release.resolve() }
})

test('local navigation targets, clean runtime, and isolation from Spring routes', async ({ page, request, baseURL }) => {
  const problems: string[] = []
  page.on('pageerror', error => problems.push(error.message))
  await page.route('**/api/me', route => route.fulfill({ status: 401, json: {} }))
  page.on('console', message => {
    if (message.type() !== 'error') return
    if (message.location().url === baseURL + '/api/me' && /401/.test(message.text())) return
    problems.push(message.text())
  })
  page.on('request', outgoing => {
    if (outgoing.method() === 'GET' && outgoing.url() === baseURL + '/api/me') return
    if (!outgoing.url().startsWith(baseURL + '/welcome/')) problems.push(outgoing.url())
  })
  await page.goto('/welcome/')
  await expect(page.getByRole('link', { name: 'Sign in' })).toHaveAttribute('href', '/welcome/signin')
  await expect(page.getByRole('link', { name: 'Discover', exact: true })).toHaveAttribute('href', '/welcome/discover')
  await expect(page.getByRole('link', { name: 'Safety', exact: true })).toHaveAttribute('href', '/welcome/safety')
  await expect(page.getByRole('link', { name: 'Get started' })).toHaveAttribute('href', '/welcome/register')
  await expect(page.getByRole('banner').getByRole('link', { name: 'Create account' })).toHaveAttribute('href', '/welcome/register')
  await page.getByRole('link', { name: 'See how it works' }).click()
  await expect(page).toHaveURL(/#how-it-works$/)
  await expect(page.locator('#how-it-works')).toBeFocused()
  await expect(page.getByRole('heading', { name: 'Find someone who fits your routine.' })).toBeInViewport()
  await page.evaluate(() => document.fonts.ready)
  expect(problems).toEqual([])
  for (const path of ['/api/csrf', '/ws/info', '/uploads/no-file', '/oauth2/authorization/google', '/welcome/no-page']) {
    expect((await request.get(path)).status()).toBe(404)
  }
})

for (const theme of ['light', 'dark'] as const) {
  test(`automated accessibility in ${theme} mode`, async ({ page }) => {
    await page.addInitScript(value => localStorage.setItem('unimatelk-theme', value), theme)
    await page.emulateMedia({ colorScheme: theme, reducedMotion: 'reduce' })
    await page.goto('/welcome/')
    expect((await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag22aa']).analyze()).violations).toEqual([])
  })
}

test('campus uses its fallback when the artwork cannot load', async ({ page }) => {
  await page.route('**/coastal-aurora/*', route => route.abort())
  await page.goto('/welcome/')
  await expect(page.getByRole('heading', { level: 1 })).toBeVisible()
  await expect(page.getByRole('link', { name: 'Get started' })).toBeEnabled()
  await expect.poll(() => page.locator('.coast-art img').evaluate((img: HTMLImageElement) => img.complete && img.naturalWidth === 0)).toBe(true)
})

test('a visibility interruption settles the hero without replaying the entrance', async ({ page }) => {
  await page.emulateMedia({ reducedMotion: 'no-preference' })
  await page.goto('/welcome/')
  await expect(page.locator('[data-entering]')).toHaveCount(1)
  // Headless window backgrounds are not reliable across browsers. Exercise the visibility event explicitly.
  await page.evaluate(() => {
    Object.defineProperty(document, 'hidden', { configurable: true, value: true })
    document.dispatchEvent(new Event('visibilitychange'))
    Reflect.deleteProperty(document, 'hidden')
    document.dispatchEvent(new Event('visibilitychange'))
  })
  await expect(page.locator('[data-entering]')).toHaveCount(0)
  await expect(page.locator('.coast-hero-copy')).toHaveCSS('animation-name', 'none')
  await expect(page.getByRole('link', { name: 'Get started' })).toBeVisible()
})

test.describe('Chrome touch emulation', () => {
  test.use({ isMobile: true, hasTouch: true, viewport: { width: 320, height: 568 } })

  test('touch navigation and the skip link work in a narrow scrollable viewport', async ({ page }) => {
    await page.goto('/welcome/')
    expect(await page.evaluate(() => matchMedia('(hover: none) and (pointer: coarse)').matches)).toBe(true)
    const menu = page.getByRole('button', { name: 'Menu' })
    await menu.tap()
    const nav = page.getByRole('navigation', { name: 'Main navigation' })
    await nav.getByRole('link', { name: 'Home', exact: true }).tap()
    await expect(page).toHaveURL(/\/welcome\/$/)
    await expect(menu).toHaveAttribute('aria-expanded', 'false')
    await expect(menu).toBeFocused()
    const skip = page.getByRole('link', { name: 'Skip to content' })
    await skip.focus()
    await expect(skip).toBeFocused()
    await page.keyboard.press('Enter')
    await expect(page).toHaveURL(/#main-content$/)
    await page.goBack()
    await expect(page).toHaveURL(/\/welcome\/$/)
    await page.goForward()
    await expect(page).toHaveURL(/#main-content$/)
  })
})

for (const [width, height] of [[1024, 768], [1280, 650], [1366, 600], [1440, 750], [1440, 900], [1536, 740],
  [1920, 900], [1920, 1080], [1568, 1182], [2560, 1440]] as const) {
  for (const theme of ['light', 'dark'] as const) {
    test(`complete desktop hero at ${width} × ${height} in ${theme}`, async ({ page }) => {
      await page.setViewportSize({ width, height })
      await page.addInitScript(value => localStorage.setItem('unimatelk-theme', value), theme)
      await page.emulateMedia({ colorScheme: theme, reducedMotion: 'reduce' })
      await page.goto('/welcome/')
      await page.evaluate(() => document.fonts.ready)
      const dimensions = await page.evaluate(() => {
        const frame = document.querySelector('.coast-scene')!.getBoundingClientRect()
        const controls = [...document.querySelectorAll('.coast-header a, .coast-header button, .coast-theme, .coast-scene a')]
          .map(element => element.getBoundingClientRect()).filter(box => box.height > 0)
        const panel = document.querySelector('.coast-features')!.getBoundingClientRect()
        const copy = document.querySelector('.coast-hero-copy')!.getBoundingClientRect()
        return {
          width: document.documentElement.scrollWidth,
          height: document.documentElement.scrollHeight,
          frame: { top: frame.top, bottom: frame.bottom },
          columns: { copyRight: copy.right, panelLeft: panel.left, panelBottom: panel.bottom },
          controls: controls.map(box => ({ top: box.top, bottom: box.bottom, height: box.height })),
        }
      })
      expect(dimensions.width).toBe(width)
      expect(dimensions.height).toBeGreaterThan(height)
      expect(dimensions.columns.copyRight).toBeLessThan(dimensions.columns.panelLeft)
      expect(dimensions.columns.panelBottom).toBeLessThanOrEqual(height)
      expect(dimensions.frame.top).toBeGreaterThanOrEqual(0)
      expect(dimensions.frame.bottom).toBeLessThanOrEqual(height)
      for (const control of dimensions.controls) {
        expect(control.top).toBeGreaterThanOrEqual(0)
        expect(control.bottom).toBeLessThanOrEqual(height)
        expect(control.height).toBeGreaterThanOrEqual(44)
      }
    })
  }
}

test('200% browser zoom retains reachable content and native scrolling', async ({ page }) => {
  await page.setViewportSize({ width: 1366, height: 600 })
  const cdp = await page.context().newCDPSession(page)
  await cdp.send('Emulation.setDeviceMetricsOverride', {
    width: 683, height: 300, deviceScaleFactor: 2, mobile: false,
  })
  await page.goto('/welcome/')
  await expect(page.getByRole('heading', { level: 1 })).toBeVisible()
  const footer = page.getByRole('contentinfo').getByRole('button', { name: 'About' })
  await footer.scrollIntoViewIfNeeded()
  await expect(footer).toBeInViewport()
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(683)
  await cdp.detach()
})

function campusRequests(page: Page) {
  const files: string[] = []
  page.on('request', request => {
    const file = new URL(request.url()).pathname.match(/\/coastal-aurora\/([^/]+)$/)?.[1]
    if (file) files.push(file)
  })
  return files
}

async function expectCampusArtwork(campus: Locator, asset: string, requests: string[], browserName: string) {
  await expect.poll(() => campus.evaluate((image: HTMLImageElement) => new URL(image.currentSrc, document.baseURI).pathname))
    .toBe(`/welcome/coastal-aurora/${asset}.avif`)
  await expect(campus).toBeVisible()
  const decoded = await campus.evaluate(async (image: HTMLImageElement) => {
    await image.decode()
    const { width, height } = image.getBoundingClientRect()
    return { naturalWidth: image.naturalWidth, naturalHeight: image.naturalHeight, width, height }
  })
  expect(decoded.naturalWidth).toBeGreaterThan(0)
  expect(decoded.naturalHeight).toBeGreaterThan(0)
  expect(decoded.width).toBeGreaterThan(0)
  expect(decoded.height).toBeGreaterThan(0)
  expect(requests.filter(file => file === `${asset}.avif`)).toHaveLength(1)
  // WebKit can request the matching WebP before the picture source selection settles.
  const fallback = requests.filter(file => file !== `${asset}.avif`)
  if (browserName === 'webkit' && fallback.length) expect(fallback).toEqual([`${asset}.webp`])
  else expect(fallback).toEqual([])
  return { width: decoded.width, height: decoded.height }
}

for (const { width, height, theme, variant } of [
  { width: 390, height: 844, theme: 'light', variant: 768 },
  { width: 1280, height: 650, theme: 'dark', variant: 1280 },
  { width: 1440, height: 900, theme: 'light', variant: 1672 },
] as const) {
  test(`decodes the selected campus artwork at ${width} × ${height} in ${theme}`, async ({ page, browserName }) => {
    await page.setViewportSize({ width, height })
    await page.addInitScript(value => localStorage.setItem('unimatelk-theme', value), theme)
    await page.emulateMedia({ colorScheme: theme })
    const requests = campusRequests(page)
    await page.goto('/welcome/')
    const campus = page.locator('.coast-art img')
    const before = await expectCampusArtwork(campus, `campus-${theme}-${variant}`, requests, browserName)
    requests.length = 0
    const other = theme === 'light' ? 'dark' : 'light'
    await page.getByRole('button', { name: `Switch to ${other} theme` }).click()
    await expect(page.locator('html')).toHaveAttribute('data-theme', other)
    const after = await expectCampusArtwork(campus, `campus-${other}-${variant}`, requests, browserName)
    expect(after).toEqual(before)
  })
}

test.describe('high-density mobile artwork', () => {
  test.use({ viewport: { width: 390, height: 844 }, deviceScaleFactor: 3 })

  test('a portrait phone decodes the mid-sized illustration and its WebP fallback', async ({ page, browserName }) => {
    const requests = campusRequests(page)
    await page.emulateMedia({ colorScheme: 'dark' })
    await page.goto('/welcome/')
    const campus = page.locator('.coast-art img')
    await expectCampusArtwork(campus, 'campus-dark-1280', requests, browserName)
    await page.locator('.coast-art source[type="image/avif"]').evaluate(source => source.setAttribute('type', 'image/unsupported'))
    await expect.poll(() => campus.evaluate((image: HTMLImageElement) => image.currentSrc)).toMatch(/\/campus-dark-1280\.webp$/)
    await campus.evaluate((image: HTMLImageElement) => image.decode())
    await expect(campus).toBeVisible()
  })
})

test('footer information dialogs preserve the route, scroll and keyboard focus', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 568 })
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await page.goto('/welcome/')
  const footer = page.getByRole('contentinfo')
  await expect(footer.getByText('Designed & developed by UniMateLK Team', { exact: true })).toBeVisible()
  await expect(footer.getByText(`© ${new Date().getFullYear()} UniMateLK`)).toBeVisible()
  for (const [label, title] of [
    ['About', 'About UniMateLK'], ['Privacy', 'Privacy Policy'],
    ['Terms', 'Terms of Service'], ['Contact', 'Contact us'],
  ]) {
    const trigger = footer.getByRole('button', { name: label, exact: true })
    await trigger.scrollIntoViewIfNeeded()
    await trigger.focus()
    const before = await page.evaluate(() => ({ y: scrollY, history: history.length }))
    await trigger.press('Enter')
    const modal = page.getByRole('dialog', { name: title, exact: true })
    await expect(modal).toBeVisible()
    await expect(page.getByRole('dialog')).toHaveCount(1)
    const close = modal.getByRole('button', { name: 'Close' })
    await expect(close).toBeFocused()
    const reading = modal.getByRole('region', { name: 'Information text' })
    await page.keyboard.press('Shift+Tab')
    await expect(reading).toBeFocused()
    await page.keyboard.press('Tab')
    await expect(close).toBeFocused()
    await page.mouse.click(1, 1)
    await expect(modal).toBeVisible()
    await page.mouse.wheel(0, -550)
    expect(await page.evaluate(() => scrollY)).toBe(before.y)
    if (label === 'Terms' || label === 'Privacy') {
      await reading.focus()
      await reading.press('End')
      await expect.poll(() => reading.evaluate(el => el.scrollTop)).toBeGreaterThan(0)
      await expect(modal.getByText(/preliminary/i)).toBeVisible()
    }
    if (label === 'Contact') {
      await expect(modal.getByText(/support@example\.invalid/)).toBeVisible()
      await expect(modal.getByRole('link')).toHaveCount(0)
      await close.click()
    } else {
      await page.keyboard.press('Escape')
    }
    await expect(modal).toBeHidden()
    await expect(trigger).toBeFocused()
    await expect(page).toHaveURL(/\/welcome\/$/)
    expect(await page.evaluate(() => ({ y: scrollY, history: history.length }))).toEqual(before)
  }
})

test('main brand opens the public landing page with the session and theme intact', async ({ page }) => {
  await page.route('**/api/**', route => {
    const { pathname } = new URL(route.request().url())
    if (pathname === '/api/me') {
      return route.fulfill({ json: { id: 42, userId: 42, name: 'Preview Admin', role: 'ADMIN', status: 'ACTIVE', approvedAdmin: true } })
    }
    return route.fulfill({ json: pathname.startsWith('/api/admin/') || pathname === '/api/matches/feed'
      ? { items: [], totalItems: 0, totalPages: 0 } : [] })
  })
  await page.addInitScript(() => localStorage.setItem('unimatelk-theme', 'light'))
  for (const [width, height, path] of [[1440, 900, 'admin'], [390, 844, 'dashboard'], [390, 844, 'onboarding']] as const) {
    await page.setViewportSize({ width, height })
    await page.goto(`/welcome/${path}`)
    const brand = page.getByRole('link', { name: 'UniMateLK home', exact: true })
    await expect(brand).toHaveAttribute('href', '/welcome/')
    await brand.click()
    await expect(page).toHaveURL(/\/welcome\/$/)
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'light')
    await expect(page.getByRole('link', { name: 'Sign in', exact: true })).toHaveCount(0)
    await page.getByRole('main').getByRole('link', { name: 'Open dashboard' }).first().click()
    await expect(page).toHaveURL(/\/welcome\/dashboard$/)
    await page.getByRole('navigation', { name: 'Application navigation' }).getByRole('link', { name: 'Home' }).click()
    await expect(page).toHaveURL(/\/welcome\/dashboard$/)
  }
})

test('public brand remains available to guests and protected pages still require sign-in', async ({ page }) => {
  await page.route('**/api/me', route => route.fulfill({ status: 401 }))
  await page.goto('/welcome/')
  const brand = page.getByRole('banner').getByRole('link', { name: 'UniMateLK home', exact: true })
  await brand.click()
  await expect(page).toHaveURL(/\/welcome\/$/)
  for (const path of ['dashboard', 'admin']) {
    await page.goto(`/welcome/${path}`)
    await expect(page).toHaveURL(/\/welcome\/signin\?next=/)
    const signInBrand = page.getByRole('link', { name: 'UniMateLK home', exact: true })
    await signInBrand.click()
    await expect(page).toHaveURL(/\/welcome\/$/)
  }
})
