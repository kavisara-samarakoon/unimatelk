# UniMateLK frontend

Use Node 22.18 or newer and npm. The production preview works on its own and does not need a database.

```sh
cd frontend
npm ci
npm run build
npm run preview -- --port 4184
```

Open [the production preview](http://127.0.0.1:4184/welcome/). Use `npm run dev` for hot reload at [the development preview](http://127.0.0.1:5173/welcome/). Sign in hands off to Spring's `/index.html`. Discover and Find your roommate hand off to `/matches.html`, and Explore UniMateLK hands off to `/home.html`. These routes require Spring. About opens a local dialog.

Set `LEGACY_ORIGIN=http://127.0.0.1:8080` in `.env.local` or the launch environment to connect to an explicitly started Spring instance. The development and preview proxies forward the legacy paths, API, auth, private media and WebSocket routes. Leave it unset to review the design with no backend connection.

For future same-origin hosting, mount the contents of `dist` at `/welcome/` and serve its entry point at that path. Forward Spring routes at their existing root paths. Keep the landing's fallback within its own mount. Unknown paths should return 404. No Spring, hosting or deployment configuration is needed for this batch.

Theme selection follows the system until Light or Dark is chosen. The persistent setting only contains the theme. A classic same-origin script applies it before paint. CSS owns transitions and the single entrance and React cleans up the entrance on unmount, page hide or a change in reduced-motion preference. The background is an original SVG with a CSS fallback.

The typed API client uses same-origin cookies. It fetches CSRF through the server before each write and refreshes after login, signup and logout. Callers receive distinct 401 and 403 errors. Use the server's `approvedAdmin` for admin navigation and keep media URLs on the Spring origin so media authorization remains in effect.

```sh
npm run typecheck
npm run lint
npm test
npm run build
npm run test:browser
```

Browser tests use installed Chrome by default and start a production preview. To use a preview that is already running, set `FRONTEND_TEST_URL=http://127.0.0.1:4184`. Browser tests run with `LEGACY_ORIGIN` unset. Use `PLAYWRIGHT_CHANNEL` to select another installed Chrome channel.
