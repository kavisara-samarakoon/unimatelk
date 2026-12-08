import { defineConfig, loadEnv, type Plugin } from 'vite'
import react from '@vitejs/plugin-react'
import tailwind from '@tailwindcss/vite'
import type { ServerResponse } from 'node:http'

const APP_ROUTE_PATTERN =
  /^\/welcome\/(?:signin|forgot-password|reset-password|register|onboarding|dashboard|profile|preferences|discover|friends|requests|messages(?:\/[1-9]\d*)?|safety|admin|people\/[1-9]\d*)\/?$/

function spaRouteFallback(): Plugin {
  const rewrite = (
    middlewares: { use: (fn: (req: { method?: string; url?: string }, res: ServerResponse, next: () => void) => void) => void },
  ) => {
    middlewares.use((req, res, next) => {
      if ((req.method === 'GET' || req.method === 'HEAD') && req.url) {
        const pathname = req.url.split('?')[0] ?? ''
        if (APP_ROUTE_PATTERN.test(pathname)) {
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
      rewrite(server.middlewares)
    },
    configurePreviewServer(server) {
      rewrite(server.middlewares)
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
    plugins: [spaRouteFallback(), react(), tailwind()],
    server: { host: '127.0.0.1', proxy },
    preview: { host: '127.0.0.1', proxy },
  }
})
