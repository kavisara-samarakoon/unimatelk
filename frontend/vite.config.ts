import { defineConfig, loadEnv } from 'vite'
import react from '@vitejs/plugin-react'
import tailwind from '@tailwindcss/vite'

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
    plugins: [react(), tailwind()],
    server: { host: '127.0.0.1', proxy },
    preview: { host: '127.0.0.1', proxy },
  }
})
