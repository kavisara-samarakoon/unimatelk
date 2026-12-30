# UniMateLK Frontend API Contract — Profiles, Preferences, and Matching

This document defines the verified backend contract for the React + TypeScript frontend (`B02` scope).

## 1. Authentication, Sessions, and CSRF

- **Session Authentication**: Cookie-based Spring Security session (`JSESSIONID`, `SameSite=Lax`). All `fetch` calls must include `credentials: "same-origin"` (or `"include"`).
- **CSRF Protection**: Enabled for all unsafe HTTP methods (`POST`, `PUT`, `PATCH`, `DELETE`).
  - Call `GET /api/csrf` (`permitAll`) to obtain `{ token, headerName, parameterName }` and set the `XSRF-TOKEN` cookie.
  - Send the returned `token` in the `headerName` header (`X-XSRF-TOKEN`) on every write request.
- **Common Auth/Security Errors**:
  - `401 Unauthorized`: Anonymous caller, missing/invalid session, or stale local `credentialVersion` (after password reset).
  - `403 Forbidden`: Missing/invalid CSRF token, or account `status` is not `ACTIVE` (`TEMP_BLOCKED`, `BANNED`).
  - `400 Bad Request`: Validation failure (`{ "message": "Validation failed", "errors": { "<field>": "<reason>" } }`), malformed JSON, or invalid business rule (`{ "message": "..." }`).
  - `413 Payload Too Large`: Multipart image exceeds `5MB` (`25MB` request ceiling).

---

## 2. Preferences API

### Canonical Endpoints (Recommended)

#### `GET /api/my/prefs`
- **Auth**: Authenticated `ACTIVE` user. Ensures a preferences row exists.
- **Response (`200 OK`)**:
  ```json
  {
    "sleepSchedule": 3,
    "cleanliness": 4,
    "noiseTolerance": 2,
    "guests": 3,
    "smokingOk": false,
    "drinkingOk": true,
    "introvert": 4
  }
  ```
  All fields are nullable (`null` until configured).

#### `PUT /api/my/prefs`
- **Auth + CSRF**: Required.
- **Semantics**: Omitted fields keep their existing values. Explicit `null` clears an optional preference. A supplied non-null value is validated and saved. All validation runs before any database write (zero partial persistence on error).
- **Validation Rules**:
  - `sleepSchedule`, `cleanliness`, `noiseTolerance`, `guests`, `introvert`: optional (`Integer | null`); if non-null, must be `1..5` (`@Min(1) @Max(5)`).
  - `smokingOk`, `drinkingOk`: optional (`Boolean | null`).
- **Response (`200 OK`)**: Updated `PrefsDto` (same shape as `GET /api/my/prefs`).

### Legacy / Alternate Endpoints (Retained for Compatibility)

- **`GET /api/preferences/me`** / **`PUT /api/preferences/me`**
  - `PUT /api/preferences/me` uses strict `@NotNull` on all 7 fields (`1..5` for the 5 integer fields, non-null booleans for `smokingOk` and `drinkingOk`) and returns the `Preference` JPA entity (including nested safe `user` summary). Prefer `/api/my/prefs` in the React frontend.

---

## 3. Profiles API

### Canonical Self-Profile Endpoints (Recommended)

#### `GET /api/my/profile`
- **Auth**: Authenticated `ACTIVE` user. Ensures a `profiles` row exists.
- **Response (`200 OK`)**:
  ```json
  {
    "userId": 11,
    "name": "Student Name",
    "campus": "University of Colombo",
    "faculty": "Computing",
    "degree": "Software Engineering",
    "yearOfStudy": 2,
    "gender": "MALE",
    "genderPreference": "ANY",
    "moveInMonth": "2026-06",
    "bio": "Quiet student",
    "profilePhotoPath": "/uploads/profile_11_...",
    "coverPhotoPath": "/uploads/profiles/11/cover-...",
    "contactVisible": false,
    "phone": "0771234567",
    "facebookUrl": "https://facebook.com/...",
    "instagramUrl": "https://instagram.com/..."
  }
  ```
  Notes:
  - `@JsonInclude(NON_NULL)` omits `null` fields from JSON.
  - If `profilePhotoPath` is null, falls back to `users.picture_url` (e.g., Google avatar).

#### `PUT /api/my/profile`
- **Auth + CSRF**: Required.
- **Semantics**: Partial-safe update (only non-null fields are updated; blank `name` leaves existing name unchanged). Unknown JSON fields are ignored.
- **Accepted Aliases**: `fullName` -> `name`, `university` -> `campus`, `year` -> `yearOfStudy`.
- **Validation Rules** (enforced upfront before DB writes):
  - `name`: max `200` chars
  - `campus`: max `120` chars
  - `faculty`: max `120` chars
  - `degree`: max `200` chars
  - `yearOfStudy`: `1..10`
  - `gender`, `genderPreference`, `moveInMonth`: max `20` chars
  - `bio`: max `800` chars
  - `phone`: max `50` chars
  - `facebookUrl`, `instagramUrl`: optional HTTPS URLs, max `300` chars. Exact hosts are `facebook.com` and `www.facebook.com` for Facebook, and `instagram.com` and `www.instagram.com` for Instagram. Credentials, ports and control characters are rejected. The partial update preserves omitted fields and accepts an empty string to clear a link. Public Profile omits invalid stored links.
  - `whatsappNumber`: optional international number with `+` or `00` and a country code. Formatting separators are removed, and the returned value uses `+` and 8–15 digits. An ordinary phone number is never reused implicitly.
  - `contactEmail`: optional separate address, max `254` chars. The server keeps the local part, lowercases the domain, and does not claim ownership verification or source it from the account email.
  - `xUrl`: optional HTTPS profile URL from `x.com` or `twitter.com`, with a single username path. The server returns the canonical `https://x.com/<username>` URL. Unsupported paths, user information, port overrides, and other hosts are rejected.
  - `shareWhatsapp`, `shareContactEmail`, `shareX`: per-field choices, all initially false. Omitted properties leave saved values unchanged. An empty string clears the value and its choice. A changed value without an explicit sharing choice is private.
  - `contactVisible`: `Boolean | null`
- **Response (`200 OK`)**: Updated `MyProfile` DTO.

#### Profile & Cover Photos
- `POST /api/my/profile/photo` (legacy UI path): Multipart form (`file`, `image`, or `photo` part, max `5MB`, PNG/JPEG/WebP verified by magic bytes/ImageIO). Updates the portrait. An empty account avatar is initialized from the legacy upload. Returns `{ "url": "/uploads/profile_<id>_<uuid>.<ext>" }`.
- `POST /api/profile/me/profile-photo` (canonical profile-photo path): Multipart form (`file` part, max `5MB`). Updates the portrait. Returns `{ "url": "/uploads/profiles/<id>/profile-<uuid>.<ext>" }`.
- `POST /api/profile/me/cover-photo` (canonical cover-photo path): Multipart form (`file` part, max `5MB`). Updates `profiles.cover_photo_path`. Returns `{ "url": "/uploads/profiles/<id>/cover-<uuid>.<ext>" }`.
- `DELETE /api/profile/me/profile-photo` clears the caller's portrait reference. `DELETE /api/profile/me/cover-photo` clears only the caller's cover reference. Both require an active session and CSRF. They take no body or target user and return `204 No Content` on success. Without a precondition, an absent photo also returns `204`.
- My Profile sends a single `If-Match` value containing the quoted, previously observed photo URL. The server compares it with the locked, persisted field and returns `412 Precondition Failed` if the photo has changed or is absent. `MyProfile.hasOwnPortrait` distinguishes a saved portrait from the existing account-avatar fallback in `profilePhotoPath`.
- Portrait replacement or removal updates an exact matching, owner-uploaded account avatar in the same transaction. Independent and external avatars are preserved. Files remain on disk. Removed URLs become inaccessible when the owner no longer has a supported reference.
- Local profile images use authenticated `GET` and `HEAD` under `/uploads/...` with `Cache-Control: no-store`. An active owner can see their currently referenced photos. For ordinary peers, the viewer and owner must both be active with no block in either direction. Connection acceptance and contact preferences do not control photo access.
- The existing approved-admin exception applies to local profile media. It requires an active local account on the approved ID list, the `ADMIN` role and a matching authenticated local principal and credential version. Both canonical and legacy routes require an exact current owner reference for every caller. A blocked or inactive owner produces an empty `404` for ordinary peers.

### Alternate Self-Profile Endpoints (Retained for Compatibility)

- **`GET /api/profile/me`** / **`PUT /api/profile/me`**
  - `PUT /api/profile/me` uses full-replacement semantics for `Profile` entity fields (`campus`, `degree`, `yearOfStudy` defaulting `null` -> `1`, `gender`, `genderPreference`, `moveInMonth`, `bio`, `phone`, `facebookUrl`, `instagramUrl`) with the same DTO validation rules, and returns the `Profile` entity. It does not edit `name` or `faculty`. Prefer `/api/my/profile` for profile details and `/api/profile/me/{profile-photo,cover-photo}` for separated avatar/cover uploads.

### Other-Student Public Profile Endpoints

#### `GET /api/users/me/public-id`

The authenticated account receives `{ "publicId": "ULK-1A2B-3C4D-5E6F-7890-ABCD" }`. An ID contains 80 random bits encoded in five groups of hexadecimal characters. It stays the same after profile and login-detail changes. Signing in again does not issue a new ID.

#### `GET /api/users/discover`

**Find friends** accepts one `publicId` for an exact lookup or one `keyword` for a case-insensitive substring search across name, campus, degree and bio. An ID lookup accepts lowercase, surrounding whitespace and a compact ID without the separator hyphens. An unavailable, blocked or self ID returns the same `404` as an unknown ID. Invalid ID syntax returns `400`.

Keyword queries require 3–100 characters, use literal wildcard characters and return up to 12 cards per page. The zero-based `page` range is 0–19. Results sort by name and account ID, with `hasNext` indicating whether a further page is available. Both search modes share a per-account and global request budget and can return `429`. Only the account owner receives their UniMateLK ID from the owner endpoint. Search cards contain the existing profile link target and public profile summary fields.

Social discovery uses peer visibility, including active status, both directions of blocking and the current identity eligibility policy. Keyword search returns profiles with the same supported declared gender (MALE or FEMALE). A missing or unsupported viewer gender produces an empty keyword result. Exact ID lookup can return an otherwise eligible profile across genders and does not require a supported gender. Both search modes work across campuses and roommate availability. It does not disclose contact information. Open a result to send a `SOCIAL` request through the existing connection workflow. Roommate discovery continues to enforce same-gender and seeking eligibility.

#### `GET /api/profiles/{userId}` (Canonical for full profile + gated contact info)
- **Auth**: Authenticated `ACTIVE` user.
- **Privacy & Visibility Rules**:
  - Returns `400 Bad Request` (`{ "message": "Profile not found" }`) if profile does not exist, or (for non-self, non-approved-admin viewers) if the target user is not `ACTIVE` or is mutually blocked.
  - `contactVisible` (`true`/`false`) and private contact fields (`phone`, `facebookUrl`, `instagramUrl`) are returned **only** when viewing your own profile, being an approved administrator, or having an `ACCEPTED` connection with a user who has enabled `contactVisible = true` (opt-out is strictly enforced server-side).
- The owner can read their configured `whatsappNumber`, `contactEmail`, and `xUrl`. Another viewer receives each field only with an accepted connection, the owner's existing `contactVisible` setting, the relevant new sharing choice, and ordinary active-target and block checks. The legacy administrator override does not grant these new values by itself. The public response omits consent flags and account email.
- **Ordinary browser view**: `?view=peer` applies the same peer visibility checks to students and staff. Existing audited moderation access remains available through the legacy request without this parameter.
- **Response (`200 OK`)**: `PublicProfile` DTO (`userId`, `name`, `campus`, `degree`, `yearOfStudy`, `gender`, `genderPreference`, `moveInMonth`, `bio`, `profilePhotoPath`, `coverPhotoPath`, `contactVisible`, plus gated contact fields).

#### `GET /api/users/{id}` (Lightweight summary)
- **Auth**: Authenticated `ACTIVE` user.
- **Visibility**: Returns `404 Not Found` if user does not exist, or (for non-self, non-approved-admin viewers) if target is not `ACTIVE` or is mutually blocked.
- **Response (`200 OK`)**: `{ id, name, pictureUrl, campus, faculty, degree, yearOfStudy, bio }`. Never exposes email or contact details.

---

## 4. Discovery and Matching API

### Roommate availability

An eligible student can read their own state with `GET /api/my/roommate-availability`. The response is `{"state":"SEEKING"}` or `{"state":"PAUSED"}`. Use the same endpoint with `PUT`, the identical JSON shape and a valid CSRF header to change it. Existing and new students default to `SEEKING`. The endpoint uses the stable account ID from the session. A change preserves login sessions and lifestyle preference values.

A paused viewer receives an empty roommate feed with `roommateSearchPaused: true`. The same field is false for other feed results. Seeking viewers receive only eligible seeking candidates. Both participants must be seeking to obtain a compatibility explanation. The existing match score and eligibility rules still apply.

#### `GET /api/matches/feed`
- **Auth**: Authenticated `ACTIVE` user.
- **Query Parameters** (all optional):
  - `campus` (`string`): Exact case-insensitive match. When omitted, suggestions without a keyword default to the caller's saved campus. A keyword search covers all campuses unless a campus is explicitly set.
  - `degree` (`string`): Case-insensitive substring match.
  - `year` (`integer`): Exact `yearOfStudy` match.
  - `genderPref` (`string`): Deprecated compatibility parameter. The server ignores it and all saved `genderPreference` values when computing eligibility.
  - `keyword` (`string`): Case-insensitive substring match across `name`, `degree`, `bio`, and `campus`.
  - `page` (`int`, default `0`): Zero-based page index (`< 0` clamped to `0`).
  - `size` (`int`, default `10`): Page size (`<= 0` or `> 50` defaults to `10`).
- **Exclusions**: Automatically excludes self, non-`ACTIVE` users, mutually blocked users, and profiles outside the caller's eligible gender. Only declared Male–Male and Female–Female pairs are eligible. A missing profile, blank gender, or unsupported value yields no recommendations. Filtering happens before scoring, total count and pagination.
- **Ordering**: Scored candidates first, by `matchPercent` descending, then by `comparablePreferenceCount` descending on equal scores and `userId` ascending. Unscored candidates follow by `userId` ascending. Eligible candidates are included in pagination and totals regardless of score availability.
- **Comparison**: Both endpoints return `matchPercent` (integer 0–100 or explicit JSON `null`), `comparablePreferenceCount`, `totalPreferenceCount` (7), and `whyMatched`. A numerical score requires at least three valid shared answers. A real 0 is a score. Match values and reasons reveal no raw preference answers.
- **Scoring**: Sleep schedule and cleanliness are worth 20 points each, noise tolerance and guests 15 each, social energy and each boolean 10. Numeric groups use the historical `round(weight × (1 − |a − b| / 4))`; observed booleans earn full weight if equal, zero otherwise. The percentage is `round(100 × earned / comparable weight)`. Null, invalid, or one-sided answers supply neither points nor comparable weight. Reasons are limited to the three highest-earning comparable groups, using their established order when points tie.
- **Response (`200 OK`)**:
  ```json
  {
    "items": [
      {
        "userId": 24,
        "name": "Achini Perera",
        "campus": "Colombo",
        "degree": "Computer Science",
        "yearOfStudy": 2,
        "gender": "FEMALE",
        "profilePhotoPath": "/uploads/profiles/24/profile-...",
        "matchPercent": 88,
        "comparablePreferenceCount": 7,
        "totalPreferenceCount": 7,
        "whyMatched": [
          "✅ Similar sleep schedule",
          "✅ Same smoking preference",
          "👍 Compatible cleanliness"
        ]
      }
    ],
    "page": 0,
    "size": 10,
    "total": 1
  }
  ```

#### `GET /api/matches/explain/{userId}`
- **Auth**: Authenticated `ACTIVE` user.
- **Exclusions**: Rejects self, non-`ACTIVE` targets, mutually blocked users and any pair that fails the same-gender policy (`400 Bad Request`, `"Profile not found"`).
- **Response (`200 OK`)**:
  ```json
  {
    "userId": 24,
    "matchPercent": null,
    "comparablePreferenceCount": 0,
    "totalPreferenceCount": 7,
    "whyMatched": []
  }
  ```

Roommate eligibility applies to discovery, explanations, and creation and acceptance of `ROOMMATE` requests. Friend requests use the explicit `SOCIAL` purpose and do not change eligibility. See [Roommate and friend requests](friends-requests-messaging.md#roommate-and-friend-requests).
