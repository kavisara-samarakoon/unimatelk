# UniMateLK backend API endpoint inventory

## Current route guide

Use these canonical routes for the React client and the reviewed rc3 contract. Implementation and deployment have separate baselines. The accepted private Azure edge has Google entry and callback blocked, serves the React app at `/welcome/`, and keeps operational endpoints off ingress. Controller mappings alone do not establish public reachability.

| Area | Canonical routes | Contract |
| --- | --- | --- |
| Session | `GET /api/csrf`, `GET /api/auth/session` (enforcing), `GET /api/me`, `POST /logout` | [Authentication and CSRF](api/auth-and-security.md) |
| Enrollment and login | `POST /api/auth/signup`, `POST /api/auth/verification/resend`, `POST /api/auth/verification/confirm`, `POST /api/auth/login` | [Enforcing signup and compatibility differences](api/auth-b-rollout.md#client-handoff) |
| Account recovery and lifecycle | `GET /api/auth/recovery-availability`, `POST /api/auth/forgot`, `POST /api/auth/reset`, `POST /api/auth/change-password`, `POST /api/auth/logout-all`, `POST /api/auth/account-deletion/local` | [Password recovery and account management](api/auth-and-security.md#5-password-recovery) |
| Staff authentication | `GET /api/auth/staff`, `POST /api/auth/staff/register/options`, `POST /api/auth/staff/register/finish`, `POST /api/auth/staff/sign-in/options`, `POST /api/auth/staff/sign-in/finish`, `POST /api/auth/staff/step-up/options`, `POST /api/auth/staff/step-up/finish`, `POST /api/auth/staff/remove` | [Staff eligibility, WebAuthn and recovery](operations/sec02c-staff-mfa.md#staff-api) |
| Profile and discovery | `GET/PUT /api/my/profile`, `GET/PUT /api/my/prefs`, `GET/PUT /api/my/roommate-availability`, `GET /api/profiles/{userId}`, `GET /api/matches/feed`, `GET /api/matches/explain/{userId}` | [Profiles, preferences and matching](api/profiles-preferences-matching.md) |
| Connections and chat | `GET /api/friends`, `GET /api/requests/incoming`, `GET /api/requests/outgoing`, `POST /api/requests/{toUserId}`, `GET /api/chat/rooms`, `GET /api/chat/rooms/{roomId}/messages` | [Requests, messaging and WebSocket/STOMP](api/friends-requests-messaging.md) |
| Notifications | `GET /api/notifications`, `GET /api/notifications/unread`, `POST /api/notifications/{id}/read` | [Essential notifications](operations/sec02e-notifications.md) |
| Safety and moderation | `GET /api/safety/blocks`, `POST /api/safety/report/{userId}`, `GET /api/admin/reports`, `POST /api/admin/reports/{id}/resolve`, `GET /api/admin/cases` | [Safety and moderation](api/safety-and-admin.md) |
| Staff membership | `GET /api/admin/users`, `PATCH /api/admin/users/{id}/role`, `PATCH /api/admin/users/{id}/status` | [Role and step-up requirements](api/safety-and-admin.md#3-administrator-api-apiadmin) |

Protected media under `/uploads/` uses session and resource-specific authorization. OpenAPI and Swagger UI depend on local configuration. See the [operational endpoint contract](api/auth-and-security.md#6-operational--documentation-endpoints).

### Postman session example

Import the [collection](../UniMateLK.postman_collection.json) for individual requests against a disposable instance. Its default `baseUrl` is loopback Spring. For enforcing-mode mail tests, set the base URL to the disposable HTTPS origin and use that same host and scheme throughout. Retain the cookie jar. Remove old cookies before a signed-out flow. Keep synthetic mailbox credentials and live CSRF or email tokens only in local input. Leave exported collection and environment values empty.

1. Send **Get CSRF** and copy the response's `headerName` and `token` into the local `csrfHeader` and `csrfToken` values. Each sample write uses that header. Keep its cookies with the request.
2. Choose **Start enforcing signup** for a mailbox flow or **Compatibility signup** for direct enrollment on a compatibility-only fixture. Enforcing signup returns 202 and leaves the browser signed out. Use the normal browser verification page with the delivered email, or use **Confirm enforcing signup** with a disposable token and current CSRF. Success returns 204 and requires a separate login. Compatibility signup establishes a session immediately.
3. When signed out, fetch CSRF and send **Local login**. After login, compatibility signup, or logout, fetch CSRF again because authentication changes can rotate session and token state. Use **Current account** to confirm the session. **Session state (enforcing)** returns the smaller ceremony state.
4. Use **Request password reset (student)** and **Complete password reset (student)** only when recovery is configured and you control the synthetic inbox. Refresh CSRF before writes and sign in separately after reset. Staff administration still requires a live WebAuthn ceremony in the browser. Run staff reads only in an approved disposable staff session. Use an authorized synthetic report if exercising the resolution request.

## Historical inventory

The following section preserves the original controller inventory and verification status for its pinned pre-React baseline. Use the current guide above for integration.

Related issue: [#71](https://github.com/kavisara-samarakoon/unimatelk/issues/71)

## Scope and verification status

**NOT RUNTIME VERIFIED.** This inventory describes explicit HTTP controller mappings and separately identified WebSocket/STOMP and configuration-level routes in the inspected GitHub `main` snapshot. It is intended to support owner review before the planned React redesign. It does not establish that the application starts, that requests succeed, that routes are reachable, or that authorization is enforced correctly.

The owner's ongoing revival/security changes, including any unpublished local changes on `feature/unimatelk-revival`, are outside this baseline. The owner should reconcile this inventory with the latest security modifications before using it as an integration contract.

Source inspection covered every `*Controller.java` file under `src/main/java/com/unimatelk/` in the pinned tree. Class-level and method-level mapping paths were combined; path variables are preserved as declared. Counts represent explicit HTTP method-and-route mappings, not implicit HEAD/OPTIONS handling, framework-generated endpoints, or static resources.

### How to read the tables

- **Unverified**: source identifies an intended operation, but actual access, authorization and execution have not been tested.
- **Requires review**: access remains unverified and the operation has a specific security, privacy, state-change or access-control concern for the owner to review. This is not a confirmed vulnerability.
- `Controller#method` identifies the Java handler. All listed controllers are in `src/main/java/com/unimatelk/api/` ([pinned source directory](https://github.com/kavisara-samarakoon/unimatelk/tree/96304ec74a1b427a62375ee1bde93feac534d7be/src/main/java/com/unimatelk/api)).

## HTTP endpoint inventory

### 1. Authentication and session (6)

| Area | Method | Full route | Controller#method | Intended purpose (source-based) | Access: unverified / requires review | Notes |
| --- | --- | --- | --- | --- | --- | --- |
| Authentication | GET | `/api/me` | `AuthController#me` | Return current session/account information. | Requires review | Uses an OAuth2-shaped principal; may create an account record and update last-active time. Review identity handling and response fields. |
| Authentication | POST | `/api/auth/signup` | `LocalAuthController#signup` | Register a local account and establish a session. | Requires review | Source validates input and hashes the password; review registration and session controls. |
| Authentication | POST | `/api/auth/login` | `LocalAuthController#login` | Authenticate local credentials and establish a session. | Requires review | Source checks password and account status; review session lifecycle and abuse protections. |
| Authentication | POST | `/api/auth/forgot` | `LocalAuthController#forgot` | Generate password recovery information for an account. | Requires review | Source returns a generated recovery link; owner review of recovery delivery, disclosure and abuse controls is needed. |
| Authentication | POST | `/api/auth/reset` | `LocalAuthController#reset` | Reset a password using recovery information. | Requires review | Source checks token expiry, updates password hash and clears recovery state; review lifecycle and session invalidation. |
| Session | GET | `/api/csrf` | `CsrfController#csrf` | Provide CSRF token metadata when available. | Requires review | Reconcile token availability and enforcement with revised security configuration. |

### 2. Profiles and preferences (13)

| Area | Method | Full route | Controller#method | Intended purpose (source-based) | Access: unverified / requires review | Notes |
| --- | --- | --- | --- | --- | --- | --- |
| Profiles | GET | `/api/profile/me` | `ProfileController#me` | Retrieve or create the current user's profile through the profile service. | Requires review | May initialize persisted state on GET; review entity serialization and identity checks. |
| Profiles | PUT | `/api/profile/me` | `ProfileController#updateMe` | Update the current user's profile fields. | Requires review | Source copies selected academic, personal and contact fields; review validation and privacy. |
| Profiles | POST | `/api/profile/me/profile-photo` | `ProfileController#uploadProfile` | Upload and associate a profile photo. | Requires review | Multipart upload via `StorageService`; review file validation and visibility. |
| Profiles | POST | `/api/profile/me/cover-photo` | `ProfileController#uploadCover` | Upload and associate a cover photo. | Requires review | Multipart upload via `StorageService`; review file validation and visibility. |
| Profiles | GET | `/api/my/profile` | `MyProfileController#getMyProfile` | Retrieve the current user's profile and account display information. | Requires review | Initializes profile row and has schema fallbacks; review returned personal fields. |
| Profiles | PUT | `/api/my/profile` | `MyProfileController#updateMyProfile` | Update supplied current-user account and profile fields. | Requires review | Uses native SQL for selected fields; differs from `ProfileController#updateMe`. |
| Profiles | POST | `/api/my/profile/photo` | `MyProfileController#uploadProfilePhoto` | Upload a profile photo and update associated profile/account image references. | Requires review | Separate filesystem upload implementation; review validation, storage and resource access. |
| Preferences | GET | `/api/preferences/me` | `PreferenceController#me` | Retrieve or create the current user's preferences through the preference service. | Requires review | May initialize persisted state on GET; review entity serialization and identity checks. |
| Preferences | PUT | `/api/preferences/me` | `PreferenceController#update` | Update the current user's lifestyle preferences. | Requires review | Uses a validated request DTO and preference service; compare semantics with `/api/my/prefs`. |
| Preferences | GET | `/api/my/prefs` | `MyPreferencesController#get` | Retrieve the current user's preferences. | Requires review | Native SQL implementation initializes a preferences row if needed. |
| Preferences | PUT | `/api/my/prefs` | `MyPreferencesController#save` | Update supplied current-user preference fields. | Requires review | Native SQL implementation updates non-null fields; review validation consistency. |
| Profiles | GET | `/api/profiles/{userId}` | `PublicProfileController#get` | Retrieve another user's profile with conditional contact information. | Requires review | Source computes contact visibility using self, admin or matched-user conditions; review privacy and blocking policy. |
| Profiles | GET | `/api/users/{id}` | `UsersController#getUser` | Retrieve a user's display and academic profile summary. | Requires review | Uses a separate DTO and native SQL; review visibility and access consistency. |

### 3. Discovery, matching and requests (8)

| Area | Method | Full route | Controller#method | Intended purpose (source-based) | Access: unverified / requires review | Notes |
| --- | --- | --- | --- | --- | --- | --- |
| Matching | GET | `/api/matches/feed` | `MatchingController#feed` | Retrieve a filtered, paginated compatibility feed. | Requires review | Delegates to `MatchingService`; review visibility, filtering and pagination constraints. |
| Matching | GET | `/api/matches/explain/{userId}` | `MatchingController#explain` | Retrieve a compatibility explanation for a specified user. | Requires review | Loads the target profile; review target visibility and disclosure. |
| Requests | POST | `/api/requests/{toUserId}` | `MatchRequestController#create` | Create a match request to another user. | Requires review | Delegates to `MatchRequestService`; review identity and permitted request transitions. |
| Requests | GET | `/api/requests/incoming` | `MatchRequestController#incoming` | List incoming requests for the current user. | Requires review | Review user scoping and response visibility. |
| Requests | GET | `/api/requests/outgoing` | `MatchRequestController#outgoing` | List outgoing requests for the current user. | Requires review | Review user scoping and response visibility. |
| Requests | POST | `/api/requests/{requestId}/accept` | `MatchRequestController#accept` | Accept a match request. | Requires review | Review recipient authorization and state transitions. |
| Requests | POST | `/api/requests/{requestId}/reject` | `MatchRequestController#reject` | Reject a match request. | Requires review | Review recipient authorization and state transitions. |
| Requests | DELETE | `/api/requests/{requestId}` | `MatchRequestController#cancel` | Cancel a match request. | Requires review | Review requester authorization and allowed cancellation states. |

### 4. Chat and files (3)

| Area | Method | Full route | Controller#method | Intended purpose (source-based) | Access: unverified / requires review | Notes |
| --- | --- | --- | --- | --- | --- | --- |
| Chat | GET | `/api/chat/rooms` | `ChatRestController#rooms` | List chat rooms for the current user. | Requires review | Delegates to `ChatService`; review membership and account status controls. |
| Chat | GET | `/api/chat/rooms/{roomId}/messages` | `ChatRestController#messages` | Retrieve paginated message history for a room. | Requires review | Source normalizes pagination parameters; review room membership and history access. |
| Chat | POST | `/api/chat/rooms/{roomId}/image` | `ChatRestController#uploadImage` | Upload an image, create an image message and broadcast it to the room. | Requires review | Uses storage, chat service and messaging; review membership checks, upload handling and file visibility. |

### 5. Friends (1)

| Area | Method | Full route | Controller#method | Intended purpose (source-based) | Access: unverified / requires review | Notes |
| --- | --- | --- | --- | --- | --- | --- |
| Friends | GET | `/api/friends` | `FriendController#friends` | List users connected through accepted match requests. | Requires review | Review user scoping, blocked-user behavior and personal information returned. |

### 6. Reporting and blocking (5)

| Area | Method | Full route | Controller#method | Intended purpose (source-based) | Access: unverified / requires review | Notes |
| --- | --- | --- | --- | --- | --- | --- |
| Reporting | POST | `/api/reports/{reportedUserId}` | `ReportController#reportUser` | Submit a report about another user. | Requires review | Requires a nonblank reason in the controller; delegates to `SafetyService`. |
| Blocking | POST | `/api/safety/block/{userId}` | `SafetyController#block` | Block a specified user. | Requires review | Review permitted targets, ownership and downstream enforcement. |
| Blocking | DELETE | `/api/safety/block/{userId}` | `SafetyController#unblock` | Remove a block on a specified user. | Requires review | Review ownership and permitted state changes. |
| Blocking | GET | `/api/safety/blocks` | `SafetyController#blocks` | List the current user's blocked users. | Requires review | Review user scoping and visibility of returned information. |
| Reporting | POST | `/api/safety/report/{userId}` | `SafetyController#report` | Submit a report about a specified user through the safety API. | Requires review | Shares the safety service with the other reporting controller; review validation consistency and abuse controls. |

### 7. Administration (5)

| Area | Method | Full route | Controller#method | Intended purpose (source-based) | Access: unverified / requires review | Notes |
| --- | --- | --- | --- | --- | --- | --- |
| Admin | GET | `/api/admin/users` | `AdminController#users` | List or search user accounts for administration. | Requires review | Source invokes a database-role guard; review authorization and personal data exposure. |
| Admin | PATCH | `/api/admin/users/{id}/role` | `AdminController#setRole` | Change a specified user's role. | Requires review | Source invokes the admin guard; review role validation, privilege changes and auditability. |
| Admin | PATCH | `/api/admin/users/{id}/status` | `AdminController#setStatus` | Change a specified user's account status. | Requires review | Source invokes the admin guard; review status validation and enforcement across sessions. |
| Admin | GET | `/api/admin/reports` | `AdminReportController#list` | List, filter or search reports with pagination. | Requires review | Uses a separate admin guard and report repository; review moderation data access and pagination. |
| Admin | POST | `/api/admin/reports/{id}/resolve` | `AdminReportController#resolve` | Mark a report resolved and record resolution metadata. | Requires review | Source invokes the admin guard; review permitted transitions and moderation auditability. |

### 8. Health and status (2)

| Area | Method | Full route | Controller#method | Intended purpose (source-based) | Access: unverified / requires review | Notes |
| --- | --- | --- | --- | --- | --- | --- |
| Diagnostics | GET | `/api/health` | `HealthController#health` | Return a basic health indicator. | Unverified | Controller returns a constant; this is not a database or dependency health test. |
| Diagnostics | GET | `/api/status` | `StatusController#status` | Return a basic application status indicator. | Unverified | Controller returns a constant status; this does not establish operational readiness. |

## WebSocket and STOMP (separate from HTTP count)

| Kind | Endpoint or destination | Source reference | Intended purpose / notes | Access |
| --- | --- | --- | --- | --- |
| Transport | `/ws` | `WebSocketConfig#registerStompEndpoints` | Register the WebSocket/SockJS transport endpoint. Review allowed origins and session handling. | Requires review; unverified |
| STOMP application SEND | `/app/chat.send/{roomId}` | `ChatWsController#send`; `WebSocketConfig#configureMessageBroker` | Handle text message submissions; `/app` is the configured application prefix. | Requires review; unverified |
| STOMP room topic | `/topic/rooms/{roomId}` | `ChatWsController#send`; `ChatRestController#uploadImage` | Broadcast room text/image messages; client subscriptions are intended to receive room messages. | Requires review; unverified |
| Broker prefixes | `/topic`, `/queue` | `WebSocketConfig#configureMessageBroker` | Configured simple broker prefixes, not additional concrete controller handlers. | Unverified |
| User destination prefix | `/user` | `WebSocketConfig#configureMessageBroker` | Configured user-destination prefix; no additional concrete user destination identified in the inspected controllers. | Unverified |
| Inbound interception | SEND and SUBSCRIBE for room destinations | `WebSocketConfig#configureClientInboundChannel`; `ChatChannelInterceptor#preSend` | Source includes account status and room membership checks; review destination matching and effective authorization. | Requires review; unverified |

## Other source-configured routes (not controller HTTP mappings)

| Route or pattern | Source reference | Notes |
| --- | --- | --- |
| `/logout` | `SecurityConfig#securityFilterChain` | Configured Spring Security logout URL. Effective HTTP method, CSRF behavior and session invalidation are not runtime verified. |
| `/uploads/**` | `StaticResourceConfig#addResourceHandlers`; `WebConfig#addResourceHandlers` | Two source configurations register this static resource pattern. Review effective mapping, caching and access policy. |

The Maven dependencies also include Actuator and Springdoc OpenAPI. Framework-provided endpoint availability, exposure and effective paths were not established by controller inspection and are not counted or asserted here.

## Overlapping functionality and owner review observations

No exact duplicate HTTP method-and-path pattern was identified among the 43 explicit controller mappings, including normalization of path-variable names. This does not rule out framework routing conflicts or runtime ambiguity.

| Related source routes | Observation for owner review |
| --- | --- |
| `/api/profile/me` and `/api/my/profile` | Parallel profile read/update operations use different implementation and update semantics. Confirm the intended React integration route and contract. |
| `/api/profile/me/profile-photo` and `/api/my/profile/photo` | Parallel profile photo uploads use different storage/update implementations. Reconcile upload validation and access rules. |
| `/api/preferences/me` and `/api/my/prefs` | Parallel preference read/update operations use different persistence and update semantics. Review validation and canonical route selection. |
| `/api/profiles/{userId}` and `/api/users/{id}` | Both retrieve user/profile information using different DTOs and visibility logic. Review intended disclosure policy. |
| `/api/reports/{reportedUserId}` and `/api/safety/report/{userId}` | Both submit reports through the safety service but differ in request handling. Confirm intended contract and validation. |
| `/api/health` and `/api/status` | Both provide basic status indicators; neither controller establishes dependency health. |
| `/uploads/**` | Two configuration classes register the same resource pattern. Confirm effective mapping and owner-approved access policy. |

### Security review checklist

- Authentication and session management: review registration, local/OAuth-shaped identity handling, account status and session lifecycle.
- Password recovery and CSRF: review recovery delivery, token handling, abuse controls and effective CSRF policy against the revised security configuration.
- Profiles, discovery and friends: verify personal-data visibility, target-user authorization and consistent blocking/contact policies.
- Requests and safety: verify ownership, authorized state transitions, reporting validation and consistent blocking behavior.
- Uploads and chat: verify room membership enforcement, file validation, storage access and message-history authorization.
- WebSocket/STOMP: verify origin restrictions, authenticated sessions, destination handling and room subscription/send authorization.
- Administration: reconcile admin guards and verify role/status validation, report access and audit requirements.
- GET side effects: review account/profile/preference initialization and last-active updates in read-oriented handlers.

These are source-based review questions only. No security implementation, exploit testing, endpoint invocation, application startup, database access or production-code changes are part of this inventory.

## Coverage and reconciliation

| Controller | Explicit HTTP mappings | STOMP handler mappings |
| --- | ---: | ---: |
| `AdminController` | 3 | 0 |
| `AdminReportController` | 2 | 0 |
| `AuthController` | 1 | 0 |
| `ChatRestController` | 3 | 0 |
| `ChatWsController` | 0 | 1 |
| `CsrfController` | 1 | 0 |
| `FriendController` | 1 | 0 |
| `HealthController` | 1 | 0 |
| `LocalAuthController` | 4 | 0 |
| `MatchRequestController` | 6 | 0 |
| `MatchingController` | 2 | 0 |
| `MyPreferencesController` | 2 | 0 |
| `MyProfileController` | 3 | 0 |
| `PreferenceController` | 2 | 0 |
| `ProfileController` | 4 | 0 |
| `PublicProfileController` | 1 | 0 |
| `ReportController` | 1 | 0 |
| `SafetyController` | 4 | 0 |
| `StatusController` | 1 | 0 |
| `UsersController` | 1 | 0 |
| **Total (20 controller classes)** | **43** | **1** |

HTTP method totals: GET 20; POST 15; PUT 4; PATCH 2; DELETE 2. All 43 mappings are source-identified and zero are runtime verified. The transport endpoint, broker destinations and configuration-level routes are recorded separately.

## Source baseline

- Repository: [`kavisara-samarakoon/unimatelk`](https://github.com/kavisara-samarakoon/unimatelk).
- Inspected branch: `main`.
- Inspected commit: [`96304ec74a1b427a62375ee1bde93feac534d7be`](https://github.com/kavisara-samarakoon/unimatelk/commit/96304ec74a1b427a62375ee1bde93feac534d7be).
- Commit subject: `docs: refresh UniMateLK project overview and development roadmap`.
- Source references: [API controllers](https://github.com/kavisara-samarakoon/unimatelk/tree/96304ec74a1b427a62375ee1bde93feac534d7be/src/main/java/com/unimatelk/api), [configuration classes](https://github.com/kavisara-samarakoon/unimatelk/tree/96304ec74a1b427a62375ee1bde93feac534d7be/src/main/java/com/unimatelk/config), [Maven configuration](https://github.com/kavisara-samarakoon/unimatelk/blob/96304ec74a1b427a62375ee1bde93feac534d7be/pom.xml).
- Verification status: **NOT RUNTIME VERIFIED**. Effective routes, access, authorization and behavior must be reconciled by the owner with the latest security changes before integration.
