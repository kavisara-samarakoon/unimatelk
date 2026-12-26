import { expect, test, type Page } from '@playwright/test'

const authorization = 'synthetic-staff-enrollment'
const options = {
  challenge: 'AQID',
  timeout: 120000,
  rp: { id: 'localhost', name: 'UniMateLK' },
  user: { id: 'BAU', name: 'staff-99', displayName: 'staff-99' },
  pubKeyCredParams: [{ type: 'public-key', alg: -7 }],
  authenticatorSelection: { userVerification: 'required', residentKey: 'discouraged' },
  attestation: 'none',
  excludeCredentials: [{ type: 'public-key', id: 'Bgc' }],
}

async function staffFixture(page: Page, fresh = true, cancel = false, mainAdmin = false) {
  const writes: { operation: string; body: unknown; csrf: string | undefined }[] = []
  const creationRequests: unknown[] = []
  await page.route('**/api/**', async route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (request.method() === 'POST' && path.startsWith('/api/auth/staff/register/')) {
      writes.push({ operation: path.split('/').pop()!, body: request.postDataJSON(), csrf: request.headers()['x-xsrf-token'] })
      if (path.endsWith('/options')) return route.fulfill({ json: options })
      if (path.endsWith('/finish')) return route.fulfill({ status: 204 })
    }
    if (request.method() !== 'GET') return route.abort()
    if (path === '/api/me') return route.fulfill({ json: {
      authenticated: true, id: 99, userId: 99, name: 'Synthetic Staff', email: 'staff@example.invalid',
      picture: null, role: mainAdmin ? 'MAIN_ADMIN' : 'ADMIN', status: 'ACTIVE', approvedAdmin: false, staffMfa: true,
    } })
    if (path === '/api/auth/staff') return route.fulfill({ json: {
      configured: true, available: true, active: false, fresh, requiredVerifiedAuthenticators: 1,
      keys: [{ id: 'Bgc', verified: true, backupEligible: false, pinned: mainAdmin }],
    } })
    if (path === '/api/csrf') return route.fulfill({ json: { headerName: 'X-XSRF-TOKEN', token: 'synthetic-csrf' } })
    return route.fulfill({ status: 404 })
  })
  await page.exposeFunction('captureStaffRegistration', (request: unknown) => creationRequests.push(request))
  await page.addInitScript(cancel => {
    Object.defineProperty(navigator.credentials, 'create', {
      async value({ publicKey }: { publicKey: PublicKeyCredentialCreationOptions }) {
        const report = (window as unknown as { captureStaffRegistration: (request: unknown) => Promise<void> }).captureStaffRegistration
        const bytes = (value: BufferSource) => Array.from(value as Uint8Array)
        await report({
          ...publicKey,
          challenge: bytes(publicKey.challenge),
          user: { ...publicKey.user, id: bytes(publicKey.user.id) },
          excludeCredentials: publicKey.excludeCredentials?.map(key => ({ ...key, id: bytes(key.id) })),
        })
        if (cancel) throw new DOMException('Synthetic cancellation', 'NotAllowedError')
        const response = Object.create(AuthenticatorAttestationResponse.prototype, {
          attestationObject: { value: new Uint8Array([9]).buffer },
          clientDataJSON: { value: new Uint8Array([10]).buffer },
        })
        return Object.create(PublicKeyCredential.prototype, {
          rawId: { value: new Uint8Array([8]).buffer }, response: { value: response },
        })
      },
    })
  }, cancel)
  await page.goto('/welcome/staff-security')
  const code = page.getByLabel('Operator enrollment code')
  await code.fill(authorization)
  return { code, creationRequests, writes }
}

for (const method of ['default', 'android'] as const) {
  test(`${method} staff registration preserves the server challenge and enrollment contract`, async ({ page }) => {
    const { code, writes, creationRequests } = await staffFixture(page)
    await page.getByRole('button', { name: method === 'android' ? 'Register using Android' : 'Register authenticator', exact: true }).click()
    await expect(page.getByText('Authenticator registered. Contact your operator for verification.')).toBeVisible()
    await expect(code).toHaveValue('')
    expect(creationRequests).toEqual([{
      ...options,
      challenge: [1, 2, 3],
      user: { ...options.user, id: [4, 5] },
      excludeCredentials: [{ type: 'public-key', id: [6, 7] }],
      ...(method === 'android' ? {
        authenticatorSelection: { userVerification: 'required', residentKey: 'preferred', authenticatorAttachment: 'cross-platform' },
        hints: ['hybrid'],
      } : {}),
    }])
    expect(writes).toEqual([
      { operation: 'options', body: { authorization }, csrf: 'synthetic-csrf' },
      { operation: 'finish', body: { id: 'CA', attestationObject: 'CQ', clientDataJSON: 'Cg' }, csrf: 'synthetic-csrf' },
    ])
  })
}

test('both registration actions require a fresh assertion when a verified credential exists', async ({ page }) => {
  const { writes, creationRequests } = await staffFixture(page, false)
  await expect(page.getByRole('button', { name: 'Register authenticator', exact: true })).toBeDisabled()
  await expect(page.getByRole('button', { name: 'Register using Android', exact: true })).toBeDisabled()
  expect(writes).toEqual([])
  expect(creationRequests).toEqual([])
})

test('cancelling Android registration clears the code without finishing or falling back', async ({ page }) => {
  const { code, writes, creationRequests } = await staffFixture(page, true, true)
  await page.getByRole('button', { name: 'Register using Android' }).click()
  await expect(page.getByText('Authenticator verification was cancelled or timed out.')).toBeVisible()
  await expect(code).toHaveValue('')
  expect(creationRequests).toHaveLength(1)
  expect(writes.map(write => write.operation)).toEqual(['options'])
})

test('Main administrator sees the permanent Apple requirement without full access before assertion', async ({ page }) => {
  const { writes } = await staffFixture(page, false, false, true)
  await expect(page.getByText('Main administrator access requires your designated Apple Passwords passkey.')).toBeVisible()
  await expect(page.getByText(/time-limited/)).toHaveCount(0)
  await expect(page.getByRole('link', { name: 'Open administration' })).toHaveCount(0)
  await expect(page.getByRole('button', { name: 'Verify with an authenticator' })).toBeEnabled()
  expect(writes).toEqual([])
})

test('An ordinary administrator sees the one-passkey requirement and cannot remove their only passkey', async ({ page }) => {
  await staffFixture(page)
  await expect(page.getByText('Staff access requires one independently enrolled passkey verified by your operator.')).toBeVisible()
  await expect(page.getByRole('button', { name: 'Remove authenticator 1' })).toHaveCount(0)
  await expect(page.getByRole('button', { name: 'Report authenticator 1 lost' })).toHaveCount(0)
})
