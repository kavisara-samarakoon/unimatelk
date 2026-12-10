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

For future same-origin hosting, mount `dist` at `/welcome/` and forward Spring routes at their existing root paths. Before the regular app fallback, serve `dist/verification.html` for `/welcome/verify-email` and `/welcome/migrate-account`, including trailing slashes. Serve these documents and the direct `/welcome/verification.html` path with `Cache-Control: no-store` and `Referrer-Policy: no-referrer`. Carry over the production preview’s Content Security Policy, including the SHA-256 hash of the inline `verification-bootstrap` script from the deployed artifact. Keep these routes free of hosting-injected scripts. Unknown paths should return 404. Spring alone does not serve the Vite bundle.

Registration uses the backend mode reached through the same-origin proxy. An AUTH-B session response selects email-first registration. In compatibility mode the session route is absent and returns 401 signed out or 404 signed in, so the existing name, email and password registration remains available. The enforcing verification page requires a signed-out session, then sends the grant only in the confirmation POST. Point `app.identity.base-url` at the HTTPS origin serving this frontend when qualifying a disposable enforcing backend. The migration URL only displays a fallback until AUTH-D is available.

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
