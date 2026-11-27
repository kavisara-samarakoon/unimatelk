# Authentication & Security API Contract

Use same-origin requests with cookie credentials (`credentials: "same-origin"`) for the React frontend.

## 1. CSRF Token Acquisition & Session Lifecycle

- **Session Cookie**: `JSESSIONID` (`HttpOnly=true`, `SameSite=Lax`, `Secure=true` in production HTTPS profile).
- **CSRF Endpoint (`GET /api/csrf`)**: Public (`permitAll`). Returns `{ token, headerName, parameterName }` and sets the `XSRF-TOKEN` cookie.
- **Unsafe Requests (`POST`, `PUT`, `PATCH`, `DELETE`)**: Must include the header named by `headerName` (default `X-XSRF-TOKEN`) with the current `token` (except `/ws/**` handshake paths).
- **Token Renewal**: Fetch a fresh token via `GET /api/csrf` after `/api/auth/login`, `/api/auth/signup`, or `/logout` (session ID and CSRF token rotate on authentication).

## 2. Local Authentication

| Route | Method | Auth | Request Body | Behavior & Responses |
| --- | --- | --- | --- | --- |
| `/api/auth/signup` | `POST` | Public + CSRF | `{ name, email, password }` | Creates an `ACTIVE` `STUDENT` local account and starts an authenticated session. Returns `200 { ok: true }`. Enforces password policy (>= 8 code points, <= 72 UTF-8 bytes). Duplicate email returns `409`. Existing authenticated session returns `409`. |
| `/api/auth/login` | `POST` | Public + CSRF | `{ email, password }` | Authenticates a `LOCAL` account, rotates session & CSRF token. Returns `200 { ok: true }`. Bad credentials return `401`. Inactive accounts (`TEMP_BLOCKED`, `BANNED`) return `403`. Google-only accounts return `400`. Existing authenticated session returns `409`. |
| `/logout` | `POST` | Authenticated + CSRF | Empty | Invalidates session, clears `JSESSIONID` and `XSRF-TOKEN`, redirects (`302`) to `/index.html`. |

## 3. Google OAuth2 / OIDC Login

- **Entry Route**: Navigate browser to `/oauth2/authorization/google` when signed out (active sessions attempting OAuth entry are blocked to prevent silent account switching).
- **Default Redirect**: `/home.html` on success.
- **Note**: Live Google OIDC callback behavior and legacy unbound Google-account recovery remain unverified against external Google services pending deployment setup.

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
- **Admin UI Gate**: Use `approvedAdmin === true` to show admin navigation. Database `role === "ADMIN"` alone is insufficient unless the account is `LOCAL`, `ACTIVE`, has a matching `credentialVersion`, and its ID is explicitly listed in `app.approved-admin-account-ids`.

## 5. Password Recovery (Disabled by Default)

- `app.recovery.enabled` defaults to `false` (`RECOVERY_ENABLED=false`).
- While disabled, `POST /api/auth/forgot` and `POST /api/auth/reset` return `401` (rejected by security filter) and recovery beans are not registered.
- When explicitly enabled with trusted HTTPS `app.recovery.base-url` and SMTP config:
  - `POST /api/auth/forgot` (`{ email }`) returns `202 Accepted` with a generic confirmation message.
  - `POST /api/auth/reset` (`{ token, newPassword }`) returns `204 No Content`, increments `credentialVersion` (revoking prior local sessions), and enforces `>= 8` chars / `<= 72` UTF-8 bytes. Live SMTP delivery remains an activation gate.

## 6. Operational & Documentation Endpoints

- `GET /actuator/health`: Public (`200 { "status": "UP" }`, details hidden).
- Non-health `/actuator/**` endpoints (such as `/actuator/flyway`, `/actuator/info`) are denied by security policy.
- `/swagger-ui.html`, `/swagger-ui/**`, `/v3/api-docs/**` are enabled only when `app.docs.enabled=true` (disabled in `prod` profile).
