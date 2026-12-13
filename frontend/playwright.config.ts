import { defineConfig } from '@playwright/test'

const runningPreview = process.env.FRONTEND_TEST_URL
const baseURL = runningPreview || 'http://127.0.0.1:4173'
const localCertificatePin = process.env.PLAYWRIGHT_LOCAL_CERT_PIN

export default defineConfig({
  testDir: './tests',
  testMatch: '**/*.spec.ts',
  use: {
    baseURL,
    channel: process.env.PLAYWRIGHT_CHANNEL || 'chrome',
    trace: 'retain-on-failure',
    launchOptions: localCertificatePin ? { args: ['--ignore-certificate-errors-spki-list=' + localCertificatePin] } : undefined,
  },
  webServer: runningPreview ? undefined : {
    command: 'npm run preview',
    url: 'http://127.0.0.1:4173/welcome/',
  },
})
