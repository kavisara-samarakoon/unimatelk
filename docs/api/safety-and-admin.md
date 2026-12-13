# Safety, Reporting & Administration API Contract

All routes require an authenticated `ACTIVE` Spring Security session (`401` if unauthenticated or stale `credentialVersion`, `403` if `TEMP_BLOCKED`/`BANNED`). Write operations (`POST`, `PATCH`, `DELETE`) require a valid CSRF header from `GET /api/csrf`.

---

## 1. User Blocking (`/api/safety`)

| Route | Method | Behavior & Responses |
| --- | --- | --- |
| `/api/safety/block/{userId}` | `POST` | Blocks `userId`. Rejects self-block, missing target, or duplicate block (`400`). Suppresses ordinary peer visibility in discovery, profiles, local profile media, `/api/friends`, `/api/chat/rooms`, match requests, history, attachments, and WebSocket sends without deleting historical records. Returns `200 { blockedUserId, blockedName, createdAt }`. |
| `/api/safety/block/{userId}` | `DELETE` | Removes the caller's own block against `userId`. Does not remove a block placed by the other user and does not recreate cancelled/rejected requests. Returns `200 { ok: true }`. |
| `/api/safety/blocks` | `GET` | Returns the caller's active blocks ordered newest first: `[{ blockedUserId, blockedName, createdAt }]`. |

---

## 2. User Reporting

- **Canonical Route**: `POST /api/safety/report/{userId}`
- **Retained Alias**: `POST /api/reports/{reportedUserId}` (identical persistence and validation rules)
- **Request Body**: `{ "reason": "...", "details": "..." }`
  - `reason`: required, non-blank, max `500` characters (`400` if missing/blank/overlong).
  - `details`: optional, max `4000` characters.
  - Reporter identity is always taken from the trusted authenticated session; duplicate `(reporter, reported)` reports and self-reports return `400`.
- **Response (`200 OK`)**: `{ "ok": true, "reportId": 12 }`
- **Automated Threshold Rule**: Reaching `app.report-threshold` (default `5`) reports within `app.report-window-days` (default `7`) transitions an `ACTIVE` reported account to `TEMP_BLOCKED` and opens a `ModerationCase`.

---

## 3. Administrator API (`/api/admin/**`)

All `/api/admin/**` routes enforce `AdminAuthorization.requireAdmin`:
- Authenticated `LOCAL` session with valid `credentialVersion`, `ACTIVE` status, database `role === "ADMIN"`, and account ID present in `app.approved-admin-account-ids`.
- Unauthenticated callers receive `401`; non-approved students, Google accounts, inactive accounts, and unapproved `ADMIN`-role rows receive `403`. Authentication secrets are never returned.

### User Management
- **`GET /api/admin/users?query=&status=&role=&page=0&size=20`**
  - Filters optionally by name/email substring (`query`), `status` (`ACTIVE`, `TEMP_BLOCKED`, `BANNED`), and `role` (`STUDENT`, `ADMIN`), ordered by `id ASC`. `page` is zero-based and `size` is 1 through 100.
  - Response (`200 OK`): `{ "items": [{ id, name, email, role, eligibleForAdminAccess, status, authProvider, createdAt, lastActiveAt }], page, size, totalItems, totalPages }`. `role` is the stored role. `eligibleForAdminAccess` reflects the account-level requirements from `AdminAuthorization`. A requesting administrator must also have a valid current local session.
- **`GET /api/admin/users/{id}`**
  - Returns a single user object (`404` if not found).
- **`PATCH /api/admin/users/{id}/role`**
  - Body: `{ "role": "STUDENT" | "ADMIN" }` (`400` for unsupported roles or self-demotion; `404` if user missing). Returns `{ "ok": true, "eligibleForAdminAccess": boolean }`.
- **`PATCH /api/admin/users/{id}/status`**
  - Body: `{ "status": "ACTIVE" | "TEMP_BLOCKED" | "BANNED" }` (`400` for unsupported status or self-restriction; `404` if user missing). Temporary restrictions remain in force until an authorized administrator sets the account to `ACTIVE`. Returns `{ "ok": true, "eligibleForAdminAccess": boolean }`.

### Reports & Moderation Cases
- **`GET /api/admin/reports?status=OPEN&query=&page=0&size=20`**
  - `status`: `OPEN` | `RESOLVED` (`400` otherwise). `size` is clamped to `1..100` (defaults to `20`).
  - `query`: optional case-insensitive search on `reason` and `details`.
  - Response (`200 OK`): `{ items: [{ id, reporterUserId, reporterEmail, reportedUserId, reportedEmail, reason, details, status, createdAt, resolvedAt, resolvedByUserId }], page, size, totalItems, totalPages }`.
- **`POST /api/admin/reports/{id}/resolve`**
  - Optional Body: `{ "action": "NO_ACTION" | "TEMP_BLOCK" | "BAN" | "UNBLOCK", "note": "..." }` (defaults `action` to `"NO_ACTION"`; `note` max `1000` chars).
  - Transitions one `OPEN` report to `RESOLVED` and applies the selected account and moderation case changes in the same transaction. Returns `200 { "ok": true }`. A competing or repeated resolution of the same resolved report returns `409 Conflict` with no changes from that request.
- **`GET /api/admin/cases?status=OPEN&page=0&size=20`**
  - `status`: `OPEN` | `RESOLVED`.
  - Response (`200 OK`): `{ items: [{ id, reportedUserId, reportedEmail, reportedName, userStatus, caseStatus, action, resolutionNote, createdAt, resolvedAt, resolvedBy }], page, size, totalItems, totalPages }`.

Privileged mutations and sensitive reads use the [privileged audit contract](../operations/sec02b-privileged-audit.md). A required audit write that fails returns `503` and prevents the associated mutation or disclosure.
