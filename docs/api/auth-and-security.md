# Authentication & Security API Contract

Use same-origin requests with cookie credentials (`credentials: "same-origin"`) for the React frontend.
The accepted private rc3 deployment enforces email/password authentication at its edge. Local development starts in compatibility mode on a schema without the durable cutover marker. See the [local setup](../local-development.md#compatibility-and-enforcing-modes).

## 1. CSRF Token Acquisition & Session Lifecycle

- **Session Cookie**: `JSESSIONID` (`HttpOnly=true`, `SameSite=Lax`, `Secure=true` in production HTTPS profile). In enforcing mode, a new LOCAL or Google student sign-in persists the cookie across browser restarts for up to 30 days. The application enforces a fixed server-side deadline from sign-in. The server keeps sessions in-process, so an application restart requires users to sign in again.
- **CSRF Endpoint (`GET /api/csrf`)**: Public (`permitAll`). Returns `{ token, headerName, parameterName }` and sets the `XSRF-TOKEN` cookie.
- **Unsafe Requests (`POST`, `PUT`, `PATCH`, `DELETE`)**: Must include the header named by `headerName` (default `X-XSRF-TOKEN`) with the current `token` (except `/ws/**` handshake paths).
- **Token Renewal**: Fetch a fresh token via `GET /api/csrf` after `/api/auth/login`, `/api/auth/signup`, or `/logout` (session ID and CSRF token rotate on authentication).
- **Tooling**: Keep the CSRF response and the cookie jar from the same origin and session. See the [disposable Postman example](../api-endpoint-inventory.md#postman-session-example).

## 2. Local Authentication

| Route | Method | Auth | Request Body | Behavior & Responses |
| --- | --- | --- | --- | --- |
| `/api/auth/signup` | `POST` | Signed out + CSRF | `{ email }` in enforcing mode | Returns neutral `202 { ok: true }`. Account creation and mailbox verification occur together through the [verification confirmation](auth-b-rollout.md#client-handoff). Sign in separately afterward. |
| `/api/auth/login` | `POST` | Signed out + CSRF | `{ email, password }` | In enforcing mode, starts a session for a verified, active LOCAL account. Returns `200 { ok: true }` and rotates session and CSRF state. Invalid credentials and Google-only accounts get `401`. A valid password for an unverified or restricted account gets `403`. Existing authenticated sessions get `409`. Staff still need a WebAuthn assertion for staff access. |
| `/logout` | `POST` | CSRF | Empty | Invalidates the session and clears `JSESSIONID` and `XSRF-TOKEN`. Spring redirects to `/index.html`, which the production edge redirects to `/welcome/`. |

Compatibility mode retains immediate signup with `{ name, email, password }`, returns `200 { ok: true }`, and returns `400` on duplicate email. New passwords require at least 8 Unicode code points and at most 72 UTF-8 bytes.

## 3. Google OAuth2 / OIDC Login

The rc3 serving edge returns `{"enabled":false}` from `/api/auth/google-availability`. Google entry and callback return `404` without redirecting. Provider configuration and existing identity bindings are retained separately. The following contract applies when Google is explicitly enabled in an authorized environment.

- `GET /api/auth/google-availability` returns a non-cacheable `{ "enabled": boolean }` based on the configured Google OIDC client. Deployments supply the `google` client ID and secret under Spring Boot's `spring.security.oauth2.client.registration.google` properties, with `openid,email,profile` scopes. A deployment-provided `oauth` profile can supply those properties. Register the same-origin HTTPS callback `/login/oauth2/code/google` with Google.
- In enforcing mode, Google accepts only the exact GET entry `/oauth2/authorization/google` and callback `/login/oauth2/code/google`. An authenticated session must explicitly sign out before either step. Compatibility sign-in retains its `/home.html` destination.
- In enforcement, Spring validates the Google ID token. An exact issuer and subject identify the account. A verified Gmail address or a verified Workspace address with a hosted-domain claim can establish the canonical mailbox. An older bound account can establish its existing mailbox under the same conditions when the claim matches the stored canonical address. For existing verified accounts, later email and name claims leave canonical email and profile data unchanged.
- New third-party Google mailboxes require a separate mailbox ceremony. Ordinary local email verification creates a local account. An email collision leaves the existing account and credentials intact. Explicit Google linking requires separate approval.
- Successful enforcement sign-in returns to `/welcome/signin`. The React session provider and real profile state determine onboarding or a safe workspace destination. Provider failures return a fixed outcome value for user feedback. Public Google enablement requires separate approval and provider qualification.

## 4. Current User & Status Semantics

### `GET /api/me`
- **Auth**: Authenticated `ACTIVE` user (`401` if anonymous, missing user, mismatched provider/binding, or stale local `credentialVersion`; `403` if status is `TEMP_BLOCKED` or `BANNED`).
- **Response (`200 OK`)**:
  ```json
  {
    "authenticated": true,
    "id": 11,
    "userId": 11,
    "name": "Student Name",
    "email": "student@example.edu",
    "picture": "/uploads/...",
    "role": "STUDENT",
    "status": "ACTIVE",
    "approvedAdmin": false
  }
  ```
- **Effective roles** are `MAIN_ADMIN`, `ADMIN` and `STUDENT`. rc3 presents the main administrator as `MAIN_ADMIN` in `/api/me` and the administrative directory while retaining the stored `ADMIN` role. Peer DTOs can expose stored roles for display. Staff eligibility requires a durable approval, verified mailbox, active LOCAL account and matching credential version. The protected owner setting and passkey pin apply to MAIN_ADMIN. Ordinary ADMIN membership is stored in the database.
- **Staff UI**: `staffMfa: true` identifies an eligible staff account that can reach the verification flow. `approvedAdmin: true` requires an authorized staff session after WebAuthn. Only `MAIN_ADMIN` can change administrator membership. See the [staff API and WebAuthn policy](../operations/sec02c-staff-mfa.md).

## 5. Password Recovery

- `app.recovery.enabled` defaults to `false` (`RECOVERY_ENABLED=false`).
- Public `GET /api/auth/recovery-availability` returns `200 { "enabled": boolean }`. The availability response exposes only the feature state.
- While disabled, recovery writes are rejected by Spring Security (`401` for signed-out callers with CSRF, `403` for authenticated callers). Recovery services are absent. Both writes require CSRF whether recovery is enabled or disabled.
- When explicitly enabled with trusted HTTPS `app.recovery.base-url` and SMTP config:
  - `POST /api/auth/forgot` (`{ email, modern?: boolean }`) returns `202 Accepted` with a generic confirmation message. `modern: true` selects `/welcome/reset-password#token=…`. Omitting it retains the existing `/reset.html#token=…` link. Both paths use the configured origin and the same token lifecycle.
  - `POST /api/auth/reset` (`{ token, newPassword }`) consumes one live token and returns `204 No Content`. It increments `credentialVersion` to revoke prior local sessions. A token is stored as a digest, is single-use, and expires. In enforcing mode, eligibility is limited to active, verified LOCAL students. Staff recovery follows the [supervised staff procedure](../operations/sec02c-staff-mfa.md#loss-replacement-and-offboarding).
- rc3 private qualification accepted Gmail SMTP delivery and the email reset ceremony. Transactional SMTP uses mandatory authenticated STARTTLS and hostname verification.
- The modern reset page replaces the URL with the fragment-free path on load and retains the token in component memory until completion, rejection or navigation. Same-origin hosting must serve the React entry at `/welcome/forgot-password` and `/welcome/reset-password`, with `Cache-Control: no-store` and `Referrer-Policy: no-referrer` on the reset route. The Vite development and preview servers send those headers.

### Signed-in account management

In enforcing mode, use CSRF for `POST /api/auth/change-password` with `{ currentPassword, newPassword, confirmPassword }`, or `POST /api/auth/logout-all` to sign out all sessions. Successful requests return 204 and require fresh sign-in. LOCAL student closure uses `POST /api/auth/account-deletion/local` with the current password and explicit acknowledgement from the account UI. Successful closure returns 204, ends the session and leaves a redacted terminal record. See the [identity lifecycle contract](auth-b-rollout.md#acc-c-closed-account-operations) for authorized history and media cleanup.

## 6. Operational & Documentation Endpoints

- `GET /actuator/health`: Spring permits the health check and hides details. The rc3 Nginx site keeps the endpoint off public ingress. Operators check the loopback listener.
- Non-health `/actuator/**` endpoints (such as `/actuator/flyway`, `/actuator/info`) are denied by security policy.
- `/swagger-ui.html`, `/swagger-ui/**`, `/v3/api-docs/**` are enabled only when `app.docs.enabled=true` (disabled in `prod` profile).
