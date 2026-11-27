import { expect, test } from '@playwright/test'
import AxeBuilder from '@axe-core/playwright'

const sizes = [[320, 568], [375, 667], [390, 844], [393, 852], [768, 1024], [1024, 768],
  [1280, 800], [1440, 900], [1568, 1182], [1920, 1080], [2560, 1440]] as const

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
    await expect(page.getByRole('combobox', { name: 'Color theme' })).toBeVisible()
  })
}

test('system theme updates, explicit theme persists, and reduced motion can change at runtime', async ({ page }) => {
  await page.emulateMedia({ colorScheme: 'dark' })
  await page.goto('/welcome/')
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  await page.emulateMedia({ colorScheme: 'light' })
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'light')
  await page.getByLabel('Color theme').selectOption('dark')
  await page.reload()
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await expect(page.locator('h1')).toHaveCSS('animation-name', 'none')
  await page.getByLabel('Color theme').selectOption('system')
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
  await menu.click()
  await page.getByRole('button', { name: 'About' }).click()
  await expect(page.getByRole('dialog')).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(menu).toBeFocused()
  for (let repeat = 0; repeat < 3; repeat++) {
    await menu.click()
    await page.keyboard.press('Escape')
    await expect(menu).toHaveAttribute('aria-expanded', 'false')
  }
  await menu.click()
  await page.setViewportSize({ width: 844, height: 390 })
  await expect(menu).toBeHidden()
  await expect(page.locator('#primary-navigation')).not.toHaveClass(/is-open/)
  await page.setViewportSize({ width: 390, height: 844 })
  await expect(menu).toHaveAttribute('aria-expanded', 'false')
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
  await expect(page.getByRole('link', { name: 'Discover' })).toHaveAttribute('href', '/welcome/discover')
  await expect(page.getByRole('link', { name: 'Explore UniMateLK' })).toHaveAttribute('href', '/welcome/dashboard')
  await page.evaluate(() => document.fonts.ready)
  expect(problems).toEqual([])
  for (const path of ['/api/csrf', '/ws/info', '/uploads/no-file', '/oauth2/authorization/google', '/welcome/no-page']) {
    expect((await request.get(path)).status()).toBe(404)
  }
})

for (const theme of ['light', 'dark'] as const) {
  test(`automated accessibility in ${theme} mode`, async ({ page }) => {
    await page.emulateMedia({ colorScheme: theme, reducedMotion: 'reduce' })
    await page.goto('/welcome/')
    expect((await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag22aa']).analyze()).violations).toEqual([])
  })
}

test('aurora uses its fallback when the artwork cannot load', async ({ page }) => {
  await page.route('**/aurora.svg', route => route.abort())
  await page.goto('/welcome/')
  await expect(page.getByRole('heading', { level: 1 })).toBeVisible()
  await expect(page.getByRole('link', { name: 'Find your roommate' })).toBeEnabled()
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
  await expect(page.locator('h1')).toHaveCSS('animation-name', 'none')
  await expect(page.getByRole('link', { name: 'Find your roommate' })).toBeVisible()
})

test.describe('Chrome touch emulation', () => {
  test.use({ isMobile: true, hasTouch: true, viewport: { width: 320, height: 568 } })

  test('touch navigation and the skip link work in a narrow scrollable viewport', async ({ page }) => {
    await page.goto('/welcome/')
    expect(await page.evaluate(() => matchMedia('(hover: none) and (pointer: coarse)').matches)).toBe(true)
    await page.getByRole('button', { name: 'Menu' }).tap()
    await page.getByRole('button', { name: 'About' }).tap()
    await expect(page.getByRole('dialog')).toBeVisible()
    await page.getByRole('button', { name: 'Close' }).tap()
    await expect(page.getByRole('button', { name: 'Menu' })).toBeFocused()
    await page.keyboard.press('Shift+Tab')
    await page.keyboard.press('Shift+Tab')
    await expect(page.getByRole('link', { name: 'Skip to content' })).toBeFocused()
    await page.keyboard.press('Enter')
    await expect(page).toHaveURL(/#main-content$/)
    await page.goBack()
    await expect(page).toHaveURL(/\/welcome\/$/)
    await page.goForward()
    await expect(page).toHaveURL(/#main-content$/)
  })
})

for (const [width, height] of [[1280, 650], [1366, 600], [1440, 750], [1536, 740],
  [1920, 900], [1920, 1080], [1568, 1182], [2560, 1440]] as const) {
  for (const theme of ['light', 'dark'] as const) {
    test(`complete desktop frame at ${width} × ${height} in ${theme}`, async ({ page }) => {
      await page.setViewportSize({ width, height })
      await page.emulateMedia({ colorScheme: theme, reducedMotion: 'reduce' })
      await page.goto('/welcome/')
      await page.evaluate(() => document.fonts.ready)
      const dimensions = await page.evaluate(() => {
        const frame = document.querySelector('.coast')!.getBoundingClientRect()
        const controls = [...document.querySelectorAll('header a, header button:not(.menu-button), main a, footer select')]
          .map(element => element.getBoundingClientRect())
        return {
          width: document.documentElement.scrollWidth,
          height: document.documentElement.scrollHeight,
          frame: { top: frame.top, bottom: frame.bottom },
          controls: controls.map(box => ({ top: box.top, bottom: box.bottom, height: box.height })),
        }
      })
      expect(dimensions.width).toBe(width)
      expect(dimensions.height).toBeLessThanOrEqual(height)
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
  const footer = page.getByRole('combobox', { name: 'Color theme' })
  await footer.scrollIntoViewIfNeeded()
  await expect(footer).toBeInViewport()
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(683)
  await cdp.detach()
})
