import { defineConfig, loadEnv, type Plugin } from 'vite'
import react from '@vitejs/plugin-react'
import tailwind from '@tailwindcss/vite'
import { createHash } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import type { ServerResponse } from 'node:http'
import { fileURLToPath } from 'node:url'

const APP_ROUTE_PATTERN =
  /^\/welcome\/(?:signin|forgot-password|reset-password|register|onboarding|dashboard|profile|preferences|discover|friends|requests|messages(?:\/[1-9]\d*)?|notifications|safety|staff-security|admin|people\/[1-9]\d*)\/?$/
const CEREMONY_ROUTE_PATTERN = /^\/welcome\/(?:(?:verify-email|migrate-account|confirm-email-change|confirm-account-deletion)\/?|verification\.html)$/
const LEGAL_ROUTE_PATTERN = /^\/welcome\/(privacy|terms)$/
const verificationDocument = new URL('./verification.html', import.meta.url)

function verificationScriptHash(html: string) {
  const bootstrap = html.match(/<script id="verification-bootstrap">([\s\S]*?)<\/script>/)?.[1]
  if (!bootstrap) throw new Error('Verification bootstrap script is missing.')
  return createHash('sha256').update(bootstrap).digest('base64')
}

function spaRouteFallback(): Plugin {
  const rewrite = (
    middlewares: { use: (fn: (req: { method?: string; url?: string }, res: ServerResponse, next: () => void) => void) => void },
    scriptPolicy: string,
  ) => {
    middlewares.use((req, res, next) => {
      if ((req.method === 'GET' || req.method === 'HEAD') && req.url) {
        const pathname = req.url.split('?')[0] ?? ''
        const legal = LEGAL_ROUTE_PATTERN.exec(pathname)
        if (legal) {
          req.url = `/welcome/${legal[1]}.html`
        } else if (CEREMONY_ROUTE_PATTERN.test(pathname)) {
          res.setHeader('Referrer-Policy', 'no-referrer')
          res.setHeader('Cache-Control', 'no-store')
          res.setHeader('Content-Security-Policy', [
            "default-src 'self'", scriptPolicy,
            "style-src 'self' 'unsafe-inline'", "base-uri 'none'", "object-src 'none'",
            "frame-ancestors 'none'", "form-action 'self'",
          ].join('; '))
          req.url = '/welcome/verification.html'
        } else if (APP_ROUTE_PATTERN.test(pathname)) {
          if (pathname === '/welcome/reset-password' || pathname === '/welcome/reset-password/') {
            res.setHeader('Referrer-Policy', 'no-referrer')
            res.setHeader('Cache-Control', 'no-store')
          }
          req.url = '/welcome/index.html'
        }
      }
      next()
    })
  }

  return {
    name: 'unimatelk-spa-route-fallback',
    configureServer(server) {
      rewrite(server.middlewares, "script-src 'self' 'unsafe-inline'")
    },
    configurePreviewServer(server) {
      const html = readFileSync(resolve(server.config.root, server.config.build.outDir, 'verification.html'), 'utf8')
      rewrite(server.middlewares, `script-src 'self' 'sha256-${verificationScriptHash(html)}'`)
    },
  }
}

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), 'LEGACY_')
  const target = env.LEGACY_ORIGIN
  const proxy = target ? {
    '^/(?:api|uploads|oauth2|login|logout|css|js|images|webjars)(?:/|$|\\?)': { target },
    '^/ws(?:/|$|\\?)': { target, ws: true },
    '^/[a-z-]+\\.html(?:$|\\?)': { target },
  } : undefined

  return {
    base: '/welcome/',
    appType: 'mpa',
    build: { rolldownOptions: { input: {
      app: fileURLToPath(new URL('./index.html', import.meta.url)),
      verification: fileURLToPath(verificationDocument),
      privacy: fileURLToPath(new URL('./privacy.html', import.meta.url)),
      terms: fileURLToPath(new URL('./terms.html', import.meta.url)),
    } } },
    plugins: [spaRouteFallback(), react(), tailwind()],
    server: { host: '127.0.0.1', proxy },
    preview: { host: '127.0.0.1', proxy },
  }
})
