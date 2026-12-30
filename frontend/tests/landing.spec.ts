import { expect, test, type Locator, type Page } from '@playwright/test'
import AxeBuilder from '@axe-core/playwright'
import { createServer, request as httpRequest } from 'node:http'
import { request as httpsRequest } from 'node:https'
import { deferred } from './deferred.ts'

const sizes = [[320, 568], [375, 667], [390, 844], [393, 852], [667, 375], [768, 1024], [1024, 768],
  [1280, 650], [1366, 600], [1440, 900], [1568, 1182], [1920, 1080], [2560, 1440]] as const

for (const [width, height] of sizes) {
  test(`layout fits at ${width} × ${height}`, async ({ page }) => {
    await page.setViewportSize({ width, height })
    await page.emulateMedia({ reducedMotion: 'reduce' })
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

async function expectCompactLandingReachability(page: Page) {
  await page.goto('/welcome/')
  await expect(page.getByRole('heading', { level: 1 })).toBeVisible()
  const footer = page.getByRole('contentinfo').getByRole('button', { name: 'About' })
  await page.mouse.move(10, 150)
  await page.mouse.wheel(0, 250)
  await expect.poll(() => page.evaluate(() => window.scrollY)).toBeGreaterThan(0)
  await footer.scrollIntoViewIfNeeded()
  await expect(footer).toBeInViewport()
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(683)
}

test('narrow viewport preserves reachability and native scrolling', async ({ page }) => {
  await page.setViewportSize({ width: 683, height: 300 })
  await expectCompactLandingReachability(page)
})

test('Chromium 200% zoom emulation preserves reachability and native scrolling', async ({ page, browserName }) => {
  test.skip(browserName !== 'chromium', 'CDP zoom emulation is Chromium-only')
  await page.setViewportSize({ width: 1366, height: 600 })
  const cdp = await page.context().newCDPSession(page)
  try {
    await cdp.send('Emulation.setDeviceMetricsOverride', {
      width: 683, height: 300, deviceScaleFactor: 2, mobile: false,
    })
    await expectCompactLandingReachability(page)
  } finally {
    await cdp.detach()
  }
})

function campusRequests(page: Page) {
  const files: string[] = []
  page.on('request', request => {
    const file = new URL(request.url()).pathname.match(/\/coastal-aurora\/([^/]+)$/)?.[1]
    if (file) files.push(file)
  })
  return files
}

async function expectCampusArtwork(campus: Locator, asset: string, format = 'avif') {
  await expect.poll(() => campus.evaluate((image: HTMLImageElement) => new URL(image.currentSrc, document.baseURI).pathname))
    .toBe(`/welcome/coastal-aurora/${asset}.${format}`)
  await expect(campus).toBeVisible()
  const decoded = await campus.evaluate(async (image: HTMLImageElement) => {
    await image.decode()
    const { width, height } = image.getBoundingClientRect()
    return { naturalWidth: image.naturalWidth, naturalHeight: image.naturalHeight, width, height }
  })
  for (const dimension of Object.values(decoded)) expect(dimension).toBeGreaterThan(0)
  return { width: decoded.width, height: decoded.height }
}

type ArtworkOrigin = { url: string; bodies: string[] }

const artworkTest = test.extend<{ artworkOrigin: ArtworkOrigin }>({
  artworkOrigin: async ({ baseURL }, use) => {
    if (!baseURL) throw new Error('An application preview is required')
    const upstream = new URL(baseURL)
    const request = upstream.protocol === 'https:' ? httpsRequest : httpRequest
    const bodies: string[] = []
    // Leave browser caching enabled. Count body bytes on the origin connection because
    // browser request events and WebKit Resource Timing can repeat a cached resource.
    const server = createServer((incoming, outgoing) => {
      const route = new URL(incoming.url ?? '/', 'http://127.0.0.1')
      const url = new URL(upstream)
      url.pathname = route.pathname
      url.search = route.search
      const name = url.pathname.match(/\/coastal-aurora\/([^/]+)$/)?.[1]
      const proxy = request(url, {
        method: incoming.method,
        headers: { ...incoming.headers, host: upstream.host },
      }, response => {
        if (name && incoming.method === 'GET') {
          let bytes = 0
          response.on('data', (chunk: Buffer) => { bytes += chunk.length })
          response.on('end', () => { if (bytes) bodies.push(name) })
        }
        outgoing.writeHead(response.statusCode ?? 502, response.headers)
        response.pipe(outgoing)
      })
      proxy.on('error', () => {
        if (!outgoing.headersSent) outgoing.writeHead(502)
        outgoing.end()
      })
      incoming.pipe(proxy)
    })
    await new Promise<void>(resolve => server.listen(0, '127.0.0.1', resolve))
    try {
      const address = server.address()
      if (!address || typeof address === 'string') throw new Error('Missing artwork test origin')
      await use({ url: `http://127.0.0.1:${address.port}`, bodies })
    } finally {
      server.closeAllConnections()
      await new Promise<void>(resolve => server.close(() => resolve()))
    }
  },
})

async function expectCampusTransfers(origin: ArtworkOrigin, requests: string[], required: string[], optional: string[]) {
  for (const name of required) await expect.poll(() => origin.bodies).toContain(name)
  const allowed = [...required, ...optional]
  expect(requests.filter(name => !allowed.includes(name))).toEqual([])
  expect(origin.bodies.filter(name => !allowed.includes(name))).toEqual([])
  for (const name of new Set(origin.bodies)) expect(origin.bodies.filter(body => body === name), name).toHaveLength(1)
}

for (const { width, height, theme, variant } of [
  { width: 390, height: 844, theme: 'light', variant: 768 },
  { width: 1280, height: 650, theme: 'dark', variant: 1280 },
  { width: 1440, height: 900, theme: 'light', variant: 1672 },
] as const) {
  for (const enabled of [true, false]) {
    artworkTest(`decodes and reuses campus artwork at ${width} × ${height} in ${theme}, motion ${enabled ? 'on' : 'off'}`, async ({ page, browserName, artworkOrigin }) => {
      await page.setViewportSize({ width, height })
      await page.addInitScript(({ theme, enabled }) => {
        localStorage.setItem('unimatelk-theme', theme)
        localStorage.setItem('unimatelk-interface-animations', enabled ? 'on' : 'off')
      }, { theme, enabled })
      const requests = campusRequests(page)
      await page.goto(artworkOrigin.url + '/welcome/')
      const campus = page.locator('.coast-art img')
      const other = theme === 'light' ? 'dark' : 'light'
      const startAsset = `campus-${theme}-${variant}`
      const otherAsset = `campus-${other}-${variant}`
      const optional = browserName === 'webkit' ? [`${startAsset}.webp`] : []
      const before = await expectCampusArtwork(campus, startAsset)
      if (enabled) await expect.poll(() => requests).toContain(`${otherAsset}.avif`)
      else {
        await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
        expect(requests.filter(name => name.startsWith(`campus-${other}-`))).toEqual([])
      }
      await expectCampusTransfers(artworkOrigin, requests,
        enabled ? [`${startAsset}.avif`, `${otherAsset}.avif`] : [`${startAsset}.avif`], optional)
      await page.getByRole('button', { name: `Switch to ${other} theme` }).click()
      expect(await expectCampusArtwork(campus, otherAsset)).toEqual(before)
      await page.getByRole('button', { name: `Switch to ${theme} theme` }).click()
      expect(await expectCampusArtwork(campus, startAsset)).toEqual(before)
      await expectCampusTransfers(artworkOrigin, requests, [`${startAsset}.avif`, `${otherAsset}.avif`],
        browserName === 'webkit' ? [...optional, `${otherAsset}.webp`] : [])
    })
  }
}

artworkTest.describe('high-density mobile artwork', () => {
  artworkTest.use({ viewport: { width: 390, height: 844 }, deviceScaleFactor: 3 })

  artworkTest('a portrait phone decodes the mid-sized AVIF illustration and forced WebP fallback', async ({ page, browserName, artworkOrigin }) => {
    const requests = campusRequests(page)
    await page.goto(artworkOrigin.url + '/welcome/')
    const campus = page.locator('.coast-art img')
    const before = await expectCampusArtwork(campus, 'campus-dark-1280')
    await expect.poll(() => requests).toContain('campus-light-1280.avif')
    await expectCampusTransfers(artworkOrigin, requests, ['campus-dark-1280.avif', 'campus-light-1280.avif'],
      browserName === 'webkit' ? ['campus-dark-1280.webp'] : [])
    await page.locator('.coast-art source[type="image/avif"]').evaluate(source => source.setAttribute('type', 'image/unsupported'))
    expect(await expectCampusArtwork(campus, 'campus-dark-1280', 'webp')).toEqual(before)
    await expectCampusTransfers(artworkOrigin, requests, ['campus-dark-1280.avif', 'campus-light-1280.avif', 'campus-dark-1280.webp'], [])
  })
})

for (const width of [390, 1440]) {
  for (const name of ['Discover roommates', 'Explore safety controls']) {
    test(`Coastal Scroll preserves the ${name} pointer target at ${width}px`, async ({ page }) => {
      await page.setViewportSize({ width, height: 844 })
      await page.goto('/welcome/')
      const link = page.locator('.coast-details').getByRole('link', { name })
      await link.evaluate(element => window.scrollTo({
        top: scrollY + element.getBoundingClientRect().top - innerHeight / 2,
        behavior: 'instant',
      }))
      const point = await link.evaluate(async element => {
        const article = element.closest('article')!
        const deadline = performance.now() + 3000
        let entrance: Animation | undefined
        while (!entrance && performance.now() < deadline) {
          entrance = article.getAnimations().find(animation => animation.effect?.getTiming().duration === 900)
          if (!entrance) await new Promise(resolve => requestAnimationFrame(resolve))
        }
        if (!entrance) throw new Error('Coastal Scroll did not start')
        entrance.pause()
        entrance.currentTime = Number(entrance.effect?.getTiming().delay)
        await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))
        const { left, top, width, height } = element.getBoundingClientRect()
        const x = left + width / 2
        const y = top + height / 2
        return { x, y: y + 21.99, height,
          upper: document.elementFromPoint(x, y - 21.99)?.closest('a') === element,
          lower: document.elementFromPoint(x, y + 21.99)?.closest('a') === element }
      })
      expect(point.height).toBeCloseTo(43.12, 1)
      expect(point.upper && point.lower).toBe(true)
      const destination = await link.getAttribute('href')
      await page.mouse.click(point.x, point.y)
      await expect.poll(() => {
        const url = new URL(page.url())
        const next = url.searchParams.get('next')
        return next ? '/welcome' + next : url.pathname
      }).toBe(destination)
    })
  }
}

test('footer information dialogs preserve the route, scroll and keyboard focus', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 568 })
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await page.goto('/welcome/')
  const footer = page.getByRole('contentinfo')
  await expect(footer.getByText('Designed & developed by UniMateLK Team', { exact: true })).toBeVisible()
  await expect(footer.getByText(`© ${new Date().getFullYear()} UniMateLK`)).toBeVisible()
  await expect(footer.getByRole('link', { name: 'Privacy', exact: true })).toHaveAttribute('href', '/welcome/privacy')
  await expect(footer.getByRole('link', { name: 'Terms', exact: true })).toHaveAttribute('href', '/welcome/terms')
  for (const [label, title] of [
    ['About', 'About UniMateLK'], ['Contact', 'Contact us'],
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
    const support = modal.getByRole('link', { name: 'unimatelk.official@gmail.com' })
    await page.keyboard.press('Shift+Tab')
    if (label === 'Contact') {
      await expect(support).toBeFocused()
      await page.keyboard.press('Shift+Tab')
    }
    await expect(reading).toBeFocused()
    await page.keyboard.press('Tab')
    if (label === 'Contact') {
      await expect(support).toBeFocused()
      await page.keyboard.press('Tab')
    }
    await expect(close).toBeFocused()
    await page.mouse.click(1, 1)
    await expect(modal).toBeVisible()
    await page.mouse.wheel(0, -550)
    expect(await page.evaluate(() => scrollY)).toBe(before.y)
    if (label === 'Contact') {
      await expect(support).toHaveAttribute('href', 'mailto:unimatelk.official@gmail.com')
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

test('standalone legal pages work without JavaScript from the home links or direct URLs', async ({ browser, baseURL, request }) => {
  const context = await browser.newContext({ baseURL, javaScriptEnabled: false, viewport: { width: 320, height: 568 } })
  try {
    const page = await context.newPage()
    await page.goto('/welcome/')
    await page.getByRole('link', { name: 'Privacy Policy' }).click()
    await expect(page).toHaveURL(/\/welcome\/privacy$/)
    await expect(page.getByRole('heading', { name: 'Privacy Policy', exact: true })).toBeVisible()
    await expect(page.getByRole('heading', { name: 'Closing your account' })).toBeVisible()
    const response = await page.goto('/welcome/terms')
    expect(response?.status()).toBe(200)
    await expect(page.getByRole('heading', { name: 'Terms of Service', exact: true })).toBeVisible()
    await expect(page.getByRole('link', { name: 'unimatelk.official@gmail.com' }))
      .toHaveAttribute('href', 'mailto:unimatelk.official@gmail.com')
    for (const route of ['/welcome/privacy', '/welcome/terms']) {
      const head = await request.head(route)
      expect(head.ok()).toBe(true)
      expect(head.headers()['content-type']).toContain('text/html')
    }
  } finally {
    await context.close()
  }
})

for (const [theme, width] of [['light', 320], ['dark', 1280]] as const) {
  test(`legal pages are accessible at ${width}px in ${theme} mode`, async ({ page }) => {
    await page.setViewportSize({ width, height: 760 })
    await page.addInitScript(value => localStorage.setItem('unimatelk-theme', value), theme)
    for (const route of ['/welcome/privacy', '/welcome/terms']) {
      await page.goto(route)
      await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
      await expect(page.getByRole('heading', { level: 1 })).toBeVisible()
      expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(width)
      expect((await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag22aa']).analyze()).violations).toEqual([])
    }
  })
}

test('original star mark and favicon load on the homepage, legal and authentication screens', async ({ page, request }) => {
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/auth/session') return route.fulfill({ json: { state: 'anonymous' } })
    if (path === '/api/auth/recovery-availability') return route.fulfill({ json: { enabled: true } })
    if (path === '/api/auth/google-availability') return route.fulfill({ json: { enabled: true } })
    return route.fulfill({ status: 401 })
  })
  for (const route of [
    '/welcome/', '/welcome/signin', '/welcome/register', '/welcome/forgot-password',
    '/welcome/verify-email', '/welcome/privacy', '/welcome/terms',
  ]) {
    await page.goto(route)
    const brand = page.getByRole('link', { name: 'UniMateLK home' }).first().locator('svg.app-brand-mark, svg.legal-brand-mark')
    await expect(brand).toBeVisible()
    await expect(brand).toHaveAttribute('aria-hidden', 'true')
    await expect(brand.locator('path')).toHaveAttribute('d', 'M19 2v34M2 19h34M7 7l24 24M7 31 31 7')
    await expect(page.locator('link[rel="icon"]')).toHaveAttribute('href', '/welcome/favicon.svg')
    if (route === '/welcome/signin') await expect(page.getByRole('link', { name: 'Continue with Google' })).toBeVisible()
  }
  const favicon = await request.get('/welcome/favicon.svg')
  expect(favicon.ok()).toBe(true)
  expect(favicon.headers()['content-type']).toContain('image/svg+xml')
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

for (const authenticated of [true, false]) {
  test(`public Home waits for the existing session result (${authenticated ? 'student' : 'guest'})`, async ({ page }) => {
    const release = deferred<void>()
    let sessionReads = 0
    await page.route('**/api/**', async route => {
      const { pathname } = new URL(route.request().url())
      if (pathname === '/api/me') {
        sessionReads++
        await release.promise
        return authenticated
          ? route.fulfill({ json: { id: 42, userId: 42, name: 'Preview Student', role: 'STUDENT', status: 'ACTIVE' } })
          : route.fulfill({ status: 401 })
      }
      return route.fulfill({ json: pathname === '/api/matches/feed' ? { items: [] } : [] })
    })

    try {
      await page.setViewportSize({ width: 1440, height: 900 })
      await page.goto('/welcome/')
      const home = page.getByRole('navigation', { name: 'Main navigation' }).getByRole('link', { name: 'Home', exact: true })
      const nav = page.getByRole('navigation', { name: 'Main navigation' })
      await expect(nav.locator('[aria-current], .flow-nav-indicator')).toHaveCount(0)
      await home.click()
      await expect(page).toHaveURL(/\/welcome\/$/)
      await expect(page.locator('.flow-welcome')).toHaveCount(0)
      release.resolve()
      if (authenticated) {
        await expect(page).toHaveURL(/\/welcome\/dashboard$/)
        await page.getByRole('link', { name: 'UniMateLK home', exact: true }).click()
        await expect(page).toHaveURL(/\/welcome\/$/)
        await expect(nav.locator('[aria-current], .flow-nav-indicator')).toHaveCount(0)
        await home.focus()
        await home.press('Enter')
        await expect(page).toHaveURL(/\/welcome\/dashboard$/)
      } else {
        await expect(home).toHaveAttribute('href', '/welcome/')
        await expect(home).toHaveAttribute('aria-current', 'page')
        await expect(nav.locator('.flow-nav-indicator')).toBeVisible()
        await expect(page).toHaveURL(/\/welcome\/$/)
      }
      expect(sessionReads).toBe(1)
    } finally {
      release.resolve()
    }
  })
}

for (const theme of ['light', 'dark'] as const) {
  test(`P07 landing accent stays solid with and without the wave in ${theme}`, async ({ page }) => {
    await page.addInitScript(t => localStorage.setItem('unimatelk-theme', t), theme)
    await page.emulateMedia({ reducedMotion: 'no-preference' })
    await page.goto('/welcome/')
    const heading = page.locator('#coast-title')
    const accent = heading.locator('span')
    await expect(heading).toHaveCSS('animation-name', 'coast-sea-wave')
    await expect(accent).toHaveText('university roommate.')
    for (const reducedMotion of ['no-preference', 'reduce'] as const) {
      await page.emulateMedia({ reducedMotion })
      if (reducedMotion === 'reduce') await expect(heading).toHaveCSS('animation-name', 'none')
      for (const width of [320, 1440]) {
        await page.setViewportSize({ width, height: 800 })
        await expect(accent).toBeInViewport({ ratio: 1 })
        const [fill, color] = await accent.evaluate(el => {
          const style = getComputedStyle(el)
          return [style.webkitTextFillColor, style.color]
        })
        expect(fill).toBe(color)
        expect(fill).not.toBe('rgba(0, 0, 0, 0)')
      }
    }
    await page.evaluate(() => localStorage.setItem('unimatelk-interface-animations', 'off'))
    await page.emulateMedia({ reducedMotion: 'no-preference' })
    await page.reload()
    await expect(page.locator('html')).toHaveAttribute('data-interface-motion', 'off')
    await expect(heading).toHaveCSS('animation-name', 'none')
    await expect(accent).toBeInViewport({ ratio: 1 })
    expect(await accent.evaluate(el => getComputedStyle(el).webkitTextFillColor)).toBe(
      await accent.evaluate(el => getComputedStyle(el).color),
    )
  })
}
