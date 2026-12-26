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
- **Automated Threshold Rule**: Reaching `app.report-threshold` (default `5`) reports within `app.report-window-days` (default `7`) transitions an active `STUDENT` to `TEMP_BLOCKED` and opens a moderation case. Staff account status is protected from automated report restrictions.

---

## 3. Administrator API (`/api/admin/**`)

Administration requires an active `MAIN_ADMIN` or `ADMIN` staff session. The server checks the verified LOCAL identity, current credential version, durable approval and valid WebAuthn assertion. Only MAIN_ADMIN can grant or remove ADMIN membership. Its protected configuration binds the owner and designated passkey. Ordinary ADMIN membership comes from the database, and STUDENT accounts have no staff authority. Sensitive writes to an account require a fresh assertion once the affected rows are locked and return `428` when step-up is required.

Anonymous or stale sessions receive `401`. An authenticated session without the required staff authority receives `403`. See the [staff onboarding and recovery runbook](../operations/sec02c-staff-mfa.md).

### User Management
- **`GET /api/admin/users?query=&status=&role=&page=0&size=20`**
  - Filters optionally by name/email substring (`query`), `status` (`ACTIVE`, `TEMP_BLOCKED`, `BANNED`) and effective `role` (`STUDENT`, `ADMIN`, `MAIN_ADMIN`), ordered by `id ASC`. `page` is zero-based and `size` is 1 through 100.
  - Response (`200 OK`): `{ "items": [{ id, name, email, role, eligibleForAdminAccess, status, authProvider, createdAt, lastActiveAt }], page, size, totalItems, totalPages }`. `role` is the effective role. `eligibleForAdminAccess` reflects account eligibility before a live staff assertion.
- **`GET /api/admin/users/{id}`**
  - Returns a single user object (`404` if not found).
- **`PATCH /api/admin/users/{id}/role`**
  - MAIN_ADMIN and fresh WebAuthn only. The body accepts `{ "role": "STUDENT" | "ADMIN" }`. MAIN_ADMIN membership is protected. Granting ADMIN requires an active, verified LOCAL account. Role, durable approval and the audit event commit together. Removing membership invalidates old sessions and retires staff credentials. A subsequent grant requires supervised enrollment again.
  - Returns `{ "ok": true, "eligibleForAdminAccess": boolean }`, `400` for an unsupported role, `403` for unauthorized changes, `404` for a missing account, or `409` for a closed account or an ineligible grant target.
- **`PATCH /api/admin/users/{id}/status`**
  - Body: `{ "status": "ACTIVE" | "TEMP_BLOCKED" | "BANNED" }`. ADMIN may moderate students. Only MAIN_ADMIN can change another administrator's status. MAIN_ADMIN is protected from these status changes. Temporary restrictions remain until authorized restoration. Returns `{ "ok": true, "eligibleForAdminAccess": boolean }`.

### Reports & Moderation Cases
- **`GET /api/admin/reports?status=OPEN&query=&page=0&size=20`**
  - `status`: `OPEN` | `RESOLVED` (`400` otherwise). `size` is clamped to `1..100` (defaults to `20`).
  - `query`: optional case-insensitive search on `reason` and `details`.
  - Response (`200 OK`): `{ items: [{ id, reporterUserId, reporterEmail, reportedUserId, reportedEmail, reportedRole, reason, details, status, createdAt, resolvedAt, resolvedByUserId }], page, size, totalItems, totalPages }`.
- **`POST /api/admin/reports/{id}/resolve`**
  - Optional Body: `{ "action": "NO_ACTION" | "TEMP_BLOCK" | "BAN" | "UNBLOCK", "note": "..." }` (defaults `action` to `"NO_ACTION"`; `note` max `1000` chars).
  - Transitions one `OPEN` report to `RESOLVED` and applies the selected account and moderation case changes in the same transaction. Account restrictions use the same staff-target protection as the status endpoint. Returns `200 { "ok": true }`. A competing or repeated resolution of the same resolved report returns `409 Conflict` with no changes from that request.
- **`GET /api/admin/cases?status=OPEN&page=0&size=20`**
  - `status`: `OPEN` | `RESOLVED`.
  - Response (`200 OK`): `{ items: [{ id, reportedUserId, reportedEmail, reportedName, userStatus, caseStatus, action, resolutionNote, createdAt, resolvedAt, resolvedBy }], page, size, totalItems, totalPages }`.

Privileged mutations and sensitive reads use the [privileged audit contract](../operations/sec02b-privileged-audit.md). A required audit write that fails returns `503` and prevents the associated mutation or disclosure.
