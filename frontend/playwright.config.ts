import { defineConfig } from '@playwright/test'

const runningPreview = process.env.FRONTEND_TEST_URL
const baseURL = runningPreview || 'http://127.0.0.1:4173'

export default defineConfig({
  testDir: './tests',
  testMatch: '**/*.spec.ts',
  use: {
    baseURL,
    channel: process.env.PLAYWRIGHT_CHANNEL || 'chrome',
    trace: 'retain-on-failure',
  },
  webServer: runningPreview ? undefined : {
    command: 'npm run preview',
    url: 'http://127.0.0.1:4173/welcome/',
  },
})
