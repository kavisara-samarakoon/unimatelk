import { expect, test } from '@playwright/test'
import AxeBuilder from '@axe-core/playwright'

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
  await page.getByRole('navigation', { name: 'Main navigation' }).getByRole('button', { name: 'About' }).click()
  await expect(page.getByRole('dialog')).toBeVisible()
  await page.keyboard.press('Escape')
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
})

test('local navigation targets, clean runtime, and isolation from Spring routes', async ({ page, request, baseURL }) => {
  const problems: string[] = []
  page.on('pageerror', error => problems.push(error.message))
  page.on('console', message => { if (message.type() === 'error') problems.push(message.text()) })
  page.on('request', outgoing => {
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
    await page.getByRole('button', { name: 'Menu' }).tap()
    await page.getByRole('navigation', { name: 'Main navigation' }).getByRole('button', { name: 'About' }).tap()
    await expect(page.getByRole('dialog')).toBeVisible()
    await page.getByRole('button', { name: 'Close' }).tap()
    await expect(page.getByRole('button', { name: 'Menu' })).toBeFocused()
    for (let step = 0; step < 3; step++) await page.keyboard.press('Shift+Tab')
    await expect(page.getByRole('link', { name: 'Skip to content' })).toBeFocused()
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

for (const { width, height, theme, variant } of [
  { width: 390, height: 844, theme: 'light', variant: 768 },
  { width: 1280, height: 650, theme: 'dark', variant: 1280 },
  { width: 1440, height: 900, theme: 'light', variant: 1672 },
] as const) {
  test(`only the selected campus asset loads initially at ${width} × ${height} in ${theme}`, async ({ page }) => {
    await page.setViewportSize({ width, height })
    await page.addInitScript(value => localStorage.setItem('unimatelk-theme', value), theme)
    await page.emulateMedia({ colorScheme: theme })
    const requests: string[] = []
    page.on('request', request => {
      const path = new URL(request.url()).pathname
      if (path.includes('/coastal-aurora/')) requests.push(path.split('/').at(-1)!)
    })
    await page.goto('/welcome/')
    const campus = page.locator('.coast-art img')
    await campus.evaluate((img: HTMLImageElement) => img.decode())
    expect(requests).toEqual([`campus-${theme}-${variant}.avif`])
    const other = theme === 'light' ? 'dark' : 'light'
    await page.getByRole('button', { name: `Switch to ${other} theme` }).click()
    await expect.poll(() => campus.evaluate((img: HTMLImageElement) => img.currentSrc))
      .toContain(`campus-${other}-${variant}.avif`)
    await campus.evaluate((img: HTMLImageElement) => img.decode())
    expect(requests).toEqual([`campus-${theme}-${variant}.avif`, `campus-${other}-${variant}.avif`])
  })
}

test.describe('high-density mobile artwork', () => {
  test.use({ viewport: { width: 390, height: 844 }, deviceScaleFactor: 3 })

  test('a portrait phone loads one mid-sized illustration', async ({ page }) => {
    const requests: string[] = []
    page.on('request', request => {
      if (request.url().includes('/coastal-aurora/')) requests.push(request.url().split('/').at(-1)!)
    })
    await page.emulateMedia({ colorScheme: 'dark' })
    await page.goto('/welcome/')
    await page.locator('.coast-art img').evaluate((img: HTMLImageElement) => img.decode())
    expect(requests).toEqual(['campus-dark-1280.avif'])
  })
})
