# UniMateLK frontend

Use Node.js 22.18 or newer and npm. Vite previews the compiled UI without a backend. Authentication and signed-in workflows require Spring and a prepared database.

## UI-only preview

```sh
cd frontend
npm ci
npm run build
npm run preview -- --port 4184
```

Open the [local preview](http://127.0.0.1:4184/welcome/). Leave `LEGACY_ORIGIN` unset in both the shell and Vite environment files for a UI-only session. Sign-in, registration, discovery and administration are React routes under `/welcome/`. Privacy and terms are standalone documents at `/welcome/privacy` and `/welcome/terms`.

## Connected development

Start Spring using the [local development guide](../docs/local-development.md). From `frontend`, run:

```sh
npm ci
LEGACY_ORIGIN=http://127.0.0.1:8080 npm run dev
```

Open [the development URL](http://127.0.0.1:5173/welcome/). The same proxy setting works for preview and can also be set in `.env.local`. The proxy forwards API, auth, private media, WebSocket and compatibility paths. Use one browser origin throughout a session.

## Serving and authentication

The accepted Azure deployment mounts `dist` at `/welcome/` and forwards API, protected media and WebSocket routes to Spring on the same origin. Before the app fallback, serve `dist/verification.html` for `/welcome/verify-email`, `/welcome/migrate-account`, `/welcome/confirm-email-change` and `/welcome/confirm-account-deletion`, including trailing-slash variants. Serve these documents and `/welcome/verification.html` with `Cache-Control: no-store` and `Referrer-Policy: no-referrer`. Use the Content Security Policy with the SHA-256 hash of the inline `verification-bootstrap` script from the deployed artifact. Keep these routes free of injected scripts. Serve `/welcome/reset-password` through the React entry with the same cache and referrer protections. Unknown routes return 404.

Registration follows the backend mode reached through the same-origin proxy. Production uses email-first enrollment in enforcing mode. The verification page requires a signed-out session and sends the grant only in the confirmation POST. Compatibility development retains direct name, email and password registration. Use a disposable enforcing backend with `app.identity.base-url` set to the trusted HTTPS frontend origin to exercise mailbox verification. The production edge disables Google entry and callback, independently of any local provider configuration.

Theme selection follows the system until Light or Dark is chosen. The persistent setting only contains the theme. A classic same-origin script applies it before paint. CSS owns transitions and the single entrance and React cleans up the entrance on unmount, page hide or a change in reduced-motion preference. The background is an original SVG with a CSS fallback.

The typed API client uses same-origin cookies. It fetches CSRF before each write and refreshes it after login, signup and logout. Callers receive distinct 401 and 403 errors. Use `staffMfa` to route eligible staff to verification and `approvedAdmin` for authorized administration. Only `MAIN_ADMIN` sees controls for changing ADMIN membership. The backend enforces these permissions and authorizes protected media.

## Checks

```sh
npm run typecheck
npm run lint
npm test
npm run build
npm run test:browser
```

Browser tests use installed Chrome by default. The configured web server starts the built preview at `http://127.0.0.1:4173/welcome/`. Run `npm run build` first and leave `LEGACY_ORIGIN` unset for these fixture-based tests. To use an existing preview on port 4184, run `FRONTEND_TEST_URL=http://127.0.0.1:4184 npm run test:browser`. Set `PLAYWRIGHT_CHANNEL` when selecting another installed Chrome channel. Use the [React QA checklist](../docs/qa/manual-smoke-checklist.md) for connected, enforcing-mode tests.
