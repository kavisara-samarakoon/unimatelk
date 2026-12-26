# UniMateLK — Manual QA smoke-test checklist

## Current React and enforcing-mode checks

This is a checklist for a new test run. Earlier accepted qualification belongs to its own release record. Run only against an approved disposable environment with synthetic accounts, a trusted HTTPS origin and isolated test inboxes. Prepare it with the [local development guide](../local-development.md#compatibility-and-enforcing-modes). Use separate browser profiles for two students, a peer without access, and any authorized staff fixture. Keep mail links, passwords, CSRF values, cookies and WebAuthn payloads out of screenshots, traces and reports.

| Check | Action and expected result |
| --- | --- |
| Routing and accessibility | Open `/welcome/`, `/welcome/signin`, `/welcome/register`, `/welcome/privacy` and `/welcome/terms`. Verify direct loads, responsive navigation, keyboard focus, and light and dark themes. Privacy and terms render without JavaScript. |
| Registration and verification | Start from `/welcome/register`. The request acknowledges generically and leaves the browser signed out. Open `/welcome/verify-email` from the delivered message. The page removes the token fragment, and loading it alone does not create an account. Completing confirmation creates one verified LOCAL student. Reusing the link fails and separate login succeeds. |
| Login, session and CSRF | Check the anonymous result from `GET /api/auth/session`; `GET /api/me` denies anonymous access. Sign in through the React form. Confirm protected pages work and an ordinary synthetic write needs a current CSRF token. Verify logout and sign-out-all with a second browser session. |
| Password recovery | Use `/welcome/forgot-password` and the email link to `/welcome/reset-password`. Check generic request acknowledgement, single-use completion, old password and stale session rejection, and login with the new password. Use an active verified LOCAL STUDENT fixture. Staff complete supervised recovery. |
| Profile, discovery and media | Update a synthetic profile, preferences and roommate availability. Verify discoverability changes as expected and check the profile and private media as the owner, an eligible peer and a denied caller. Use synthetic images only. |
| Requests, messaging and safety | Accept a synthetic request, exchange a message and image, and verify unread state and authorized reconnect. Block the peer and verify access is restricted. Report a separate synthetic account and use an approved disposable moderation fixture for resolution. |
| Staff roles and fresh assertion | Confirm STUDENT is denied. A password-only ADMIN or MAIN_ADMIN must complete staff WebAuthn before the admin API succeeds. Use `/welcome/staff-security` and `/welcome/admin`. Verify fresh step-up for sensitive writes and that only MAIN_ADMIN can change ordinary ADMIN membership. A removed ADMIN’s old session must fail. |
| Email-only edge | On a representative edge configured for the email-only release, Google availability is false. The exact Google entry and callback return 404 without redirects. Verify protected uploads and staff APIs deny anonymous access. Check no-store and no-referrer headers on sensitive mail routes and keep actual tokens out of access-log probes. |

Use `PASS`, `FAIL`, `BLOCKED` or `NOT RUN` for the new run. Record the artifact identity, environment, UTC timestamp and sanitized observations. These rows supply expected results only.

## Historical static frontend checklist

This section preserves the original plan and its recorded execution status. Its legacy page names, startup assumptions and expected behaviors apply to its pinned source baseline.

**Issue:** [#72](https://github.com/kavisara-samarakoon/unimatelk/issues/72)
**Scope:** Future manual smoke testing of the existing static HTML/JavaScript frontend and Spring Boot backend.
**Source baseline:** `main` at [`59403d057fa7ad1920f0fbef19d761a587754cab`](https://github.com/kavisara-samarakoon/unimatelk/commit/59403d057fa7ad1920f0fbef19d761a587754cab).

## Execution guidance

- This is a test plan, not a test execution report. All 18 cases are **NOT EXECUTED**; no application or database was started, no accounts were created and no attachments were accessed.
- Execute later only in an owner-approved, isolated test environment using synthetic accounts and generated, non-personal fixtures. Never use production services, real student identities, private files or shared credentials.
- A tester may use separate browser profiles for synthetic Student A, Student B, Student C (unrelated) and an owner-provisioned test administrator. Use a fresh synthetic account for registration and reset fixtures between destructive scenarios using an owner-approved process. No direct database access is required.
- Follow the numbered sections in order where dependencies permit. Reuse the accepted A/B match and chat for chat tests; use independent synthetic pairs for rejection/cancellation and report/block tests so moderation does not invalidate later scenarios.
- Expected results express intended behavior and security requirements, not observed results. `BLOCKED / TO VERIFY` notes indicate dependencies or uncertainties for owner review; they do not indicate a failed or executed test. Do not run those checks until the owner confirms the relevant feature, policy and safe fixture.
- On future execution, record the actual result, status (PASS, FAIL, BLOCKED or NOT EXECUTED) and sanitized evidence or defect reference. Never capture credentials, tokens, private messages or personal data. Stop and report unexpected data exposure without investigating further.
- The owner must reconcile this checklist with the latest local revival/security changes before execution. React/Coastal Aurora is a future redesign and is not part of this baseline.

## 1. Entry, authentication and session

### AUTH-01 — Anonymous visitor opens sign-in page
- Preconditions: Dedicated test environment; browser with no active session.
- Steps: Open `index.html`; switch from Sign In to Sign Up and back; inspect the visible form controls.
- Expected: Both forms can be displayed; sign-in and registration fields are available and protected account data is not shown. Disabled social sign-in options are not presented as working integrations.
- Source: `index.html`, `auth.js`, `AuthController#me`.
- Actual:
- Status: NOT EXECUTED
- Evidence:

### AUTH-02 — Register a synthetic account
- Preconditions: Owner-approved local signup enabled; unused synthetic identity and valid dummy password available.
- Steps: Open Sign Up; enter a synthetic name, valid test email and password meeting the source validation rules; submit once; observe navigation and session state.
- Expected: Registration establishes a session and opens `profile.html` for profile setup, without creating duplicate accounts or exposing credentials.
- Source: `auth.js`, `LocalAuthController#signup` (`POST /api/auth/signup`).
- Note: BLOCKED / TO VERIFY — owner must confirm that local registration and session creation are enabled in the repaired backend.
- Actual:
- Status: NOT EXECUTED
- Evidence:

### AUTH-03 — Reject invalid signup and login input
- Preconditions: Isolated test environment; anonymous browser; synthetic test data only.
- Steps: Submit the sign-in and signup forms with required fields empty; try a malformed email and a signup password shorter than eight characters; attempt sign-in once with an incorrect dummy password for a synthetic account.
- Expected: Invalid inputs are rejected with understandable feedback; no unintended registration or authenticated session occurs. No password or sensitive internal details are displayed.
- Source: `index.html`, `auth.js`, `LocalAuthController#signup`, `LocalAuthController#login`.
- Note: BLOCKED / TO VERIFY — confirm repaired authentication validation and error handling before execution. The source declares signup password length 8–72 characters.
- Actual:
- Status: NOT EXECUTED
- Evidence:

### AUTH-04 — Sign in and retain the session
- Preconditions: Owner-approved synthetic student account; local login enabled; anonymous browser.
- Steps: Sign in with valid dummy credentials from `index.html` without a custom continuation URL; open Home and Profile; refresh the page and navigate to Preferences.
- Expected: Sign-in opens `home.html`; authenticated navigation and the correct synthetic account remain available across refresh and normal navigation.
- Source: `auth.js`, `navbar.js`, `LocalAuthController#login`, `AuthController#me` (`GET /api/me`).
- Note: BLOCKED / TO VERIFY — session establishment, account status enforcement and local login depend on the owner's security repair.
- Actual:
- Status: NOT EXECUTED
- Evidence:

### AUTH-05 — Logout terminates the session
- Preconditions: Synthetic student signed in; protected Profile page accessible.
- Steps: Use the navigation Logout action; refresh the sign-in page; revisit Profile through normal navigation or browser history.
- Expected: The user returns to the sign-in interface; the prior session no longer grants protected account access and protected information is not displayed after refresh.
- Source: `navbar.js`, `AuthController#me`, `SecurityConfig#securityFilterChain` (configured `/logout`).
- Note: BLOCKED / TO VERIFY — owner must confirm the effective logout method, session invalidation and CSRF policy.
- Actual:
- Status: NOT EXECUTED
- Evidence:

## 2. Profile and preferences

### PROF-01 — Create or update My Profile
- Preconditions: Signed-in synthetic student with a new or existing profile; generated non-personal image fixture available.
- Steps: Open My Profile; select Edit Profile; enter synthetic name, university, faculty, degree, year, phone and bio values; select Save Profile; refresh and compare saved values. Enter edit mode, change a field and select Cancel; verify the saved value remains. In edit mode, select the generated profile image using the available photo control and refresh after upload.
- Expected: The student's own profile is loaded or initialized; supported edits persist, cancelled edits do not persist, and the uploaded synthetic profile image is shown. No other user's profile changes.
- Source: `profile.html`, `profile.js`, `MyProfileController#getMyProfile`, `MyProfileController#updateMyProfile`, `MyProfileController#uploadProfilePhoto` (`/api/my/profile`, `/api/my/profile/photo`).
- Note: TO VERIFY — optional faculty/schema support and upload validation depend on the owner-approved test baseline.
- Actual:
- Status: NOT EXECUTED
- Evidence:

### PREF-01 — Save roommate preferences
- Preconditions: Signed-in synthetic student with a profile.
- Steps: Open My Preferences; select Edit Preferences; choose supported values for sleep schedule, cleanliness, noise tolerance, guests, smoking, drinking and introversion; select Save Preferences; refresh. Enter edit mode again, change one selection and cancel.
- Expected: Supported selections persist after refresh; cancelled changes do not overwrite saved preferences and another student's preferences remain unaffected.
- Source: `preferences.html`, `preferences.js`, `MyPreferencesController#get`, `MyPreferencesController#save` (`GET/PUT /api/my/prefs`).
- Actual:
- Status: NOT EXECUTED
- Evidence:

## 3. Discovery, match requests and friends

### MATCH-01 — Suggested Matches, filters and explanations
- Preconditions: Synthetic Student A signed in; compatible and differing synthetic profiles/preferences provisioned by the owner.
- Steps: Open Suggested Matches; inspect the displayed compatibility information and reason chips; use Search with campus, degree, year or keyword filters; use Reset; try Prev/Next when enough results exist; open View Profile for a synthetic match.
- Expected: The feed displays eligible synthetic candidates with source-supported compatibility information and explanations where available; filters, reset and pagination behave consistently; View Profile opens the intended synthetic user. Empty results are handled without exposing unrelated account data.
- Source: `matches.html`, `matches.js`, `user.js`, `MatchingController#feed`, `MatchingController#explain`, `UsersController#getUser`.
- Note: TO VERIFY — standalone explanation route `/api/matches/explain/{userId}` exists, but this UI renders feed-provided `whyMatched` reasons; do not assume a separate explanation button or exact score.
- Actual:
- Status: NOT EXECUTED
- Evidence:

### REQ-01 — Send and accept a match request; confirm Friends
- Preconditions: Active synthetic Students A and B with no existing request or block between them; two separate browser profiles.
- Steps: As A, use the request action on B's Suggested Matches card; check Outgoing Requests. As B, open Incoming Requests and accept the request. Refresh both accounts' Requests, Friends and Chat pages.
- Expected: One pending request appears for the correct sender and recipient; accepting removes it from pending lists, establishes the accepted match and makes the corresponding friend/chat relationship available to both users.
- Source: `matches.js`, `requests.js`, `friends.js`, `MatchRequestController#create`, `#incoming`, `#outgoing`, `#accept`, `MatchRequestService`, `ChatService`.
- Note: BLOCKED / TO VERIFY — the separate `user.js` profile request action uses a different route from the controller; owner must reconcile it. Use the Suggested Matches flow only after owner confirmation. Friends UI obtains rooms from the chat API rather than `/api/friends`.
- Actual:
- Status: NOT EXECUTED
- Evidence:

### REQ-02 — Reject and cancel pending requests
- Preconditions: Two independent synthetic pending requests prepared through the approved match flow; sender and recipient sessions available.
- Steps: As the recipient of the first request, select Reject in Incoming Requests. As the sender of the second, select Cancel in Outgoing Requests. Refresh both accounts' lists for each pair and check Friends/Chat.
- Expected: Rejected and cancelled requests disappear from pending lists; neither action creates an accepted match or unlocks a new chat relationship. Only the appropriate participant can perform the relevant action.
- Source: `requests.html`, `requests.js`, `MatchRequestController#reject`, `#cancel`, `MatchRequestService`.
- Actual:
- Status: NOT EXECUTED
- Evidence:

## 4. Chat and image attachments

### CHAT-01 — Open an accepted chat and exchange text messages
- Preconditions: Accepted synthetic A/B match from REQ-01; both accounts active and unblocked; owner-approved WebSocket service available.
- Steps: Open Chat as both participants; select their shared room; send a harmless dummy message from A and observe B's view; reply from B; refresh and reopen the room; try sending a blank message.
- Expected: Both authorized participants see the correct room, exchanged text and retained history; blank messages are not added. No unrelated room content is shown.
- Source: `chat.html`, `chat.js`, `ChatRestController#rooms`, `#messages`, `ChatWsController#send`, `ChatService`, `WebSocketConfig`.
- Note: BLOCKED / TO VERIFY — owner must confirm WebSocket connectivity, membership and session enforcement before execution.
- Actual:
- Status: NOT EXECUTED
- Evidence:

### CHAT-02 — Send an image and validate attachment input
- Preconditions: Authorized synthetic A/B chat; generated PNG/JPEG/WebP image under 5 MB, generated oversized image and harmless unsupported-type fixture approved by the owner.
- Steps: Select a valid generated image in Chat, preview it, then use Remove to cancel selection; reselect and use Send Image. Confirm receipt in the other participant's room and refresh. Through the normal file picker, attempt an oversized image and, if selectable, the unsupported-type fixture; do not bypass picker restrictions.
- Expected: Removing the preview does not send a message; a supported valid image is visible to both room members and in history. Oversized or unsupported files are rejected by the UI or server; no invalid image message is created.
- Source: `chat.html`, `chat.js`, `ChatRestController#uploadImage`, `ChatService#sendImage`, `StorageService#storeChatImage` (PNG/JPEG/WebP; source size limit 5 MB).
- Note: BLOCKED / TO VERIFY — upload validation, authorization and storage behavior need owner confirmation. If the normal picker prevents an invalid selection, record that restriction rather than forcing an upload.
- Actual:
- Status: NOT EXECUTED
- Evidence:

## 5. Reporting and blocking

### SAFE-01 — Report a synthetic user and validate the reason
- Preconditions: Independent synthetic pair with no existing report; owner-approved moderation test fixtures; no impact on other cases.
- Steps: Open the synthetic target from Friends or User view; attempt to submit a blank report reason; enter a harmless synthetic reason and submit once; have the test administrator check the report list during ADMIN-01.
- Expected: Blank reasons are rejected; a valid report is acknowledged and is available to authorized moderation staff for the correct synthetic target. No real personal information is submitted.
- Source: `friends.js`, `user.js`, `report.js`, `SafetyController#report`, `ReportController#reportUser`, `SafetyService#report`, `AdminReportController#list`.
- Note: BLOCKED / TO VERIFY — the owner must confirm the active reporting route, moderation side effects and safe fixture reset procedure.
- Actual:
- Status: NOT EXECUTED
- Evidence:

### SAFE-02 — Block a synthetic user and verify interaction restrictions
- Preconditions: Independent synthetic pair, initially unblocked; approved match/chat fixture if available.
- Steps: Use Block in Friends or User view and confirm if prompted; revisit the pair's matching and chat views and observe whether new requests and text messages are prevented. Check whether an owner-approved unblock interface is available; if available, unblock and verify the block is removed.
- Expected: A block is recorded for the selected synthetic user and restricted interactions are prevented according to the repaired policy. Where unblocking is supported, the block is removed without changing unrelated relationships.
- Source: `friends.js`, `user.js`, `SafetyController#block`, `#unblock`, `#blocks`, `SafetyService`, `MatchRequestService`, `ChatService`.
- Note: BLOCKED / TO VERIFY — no corresponding unblock control was identified in the inspected frontend. Do not invent a UI action or bypass it; owner should verify backend-only behavior separately. Image restrictions are subject to owner policy review.
- Actual:
- Status: NOT EXECUTED
- Evidence:

## 6. Administration

### ADMIN-01 — Separate student and administrator access
- Preconditions: Owner-provisioned synthetic student and administrator accounts in separate browser profiles; synthetic report from SAFE-01 or an approved fixture.
- Steps: As the student, inspect navigation and open the Admin page through its normal URL; observe the access response without attempting mutations. As the administrator, open Admin Dashboard, inspect the synthetic report list, and resolve the approved synthetic report if the owner authorizes this action.
- Expected: Student accounts cannot view administrative report data or perform administrative actions. Authorized administrator can view the appropriate synthetic report and, where approved, resolve it with the updated status reflected in the dashboard.
- Source: `admin.html`, `admin.js`, `navbar.js`, `AdminReportController#list`, `#resolve`, `AdminController`, `AdminService`.
- Note: BLOCKED / TO VERIFY — UI role checks alone are insufficient; owner must confirm server-side role enforcement for report and user-management routes. No role or account-status changes are required for this smoke case.
- Actual:
- Status: NOT EXECUTED
- Evidence:

## 7. Owner-approved negative security checks

### SEC-01 — Deny unauthorized account and chat access
- Preconditions: Owner-approved isolated environment; anonymous browser and unrelated synthetic Student C; owner-provided test resource identifiers for the A/B room only.
- Steps: As an anonymous visitor, open Profile and Chat through normal navigation and observe the approved protected account API check. As Student C, ask the owner to provide a safe negative-access check for the synthetic A/B chat room history and subscription; observe the denial outcome without browsing or accessing real data.
- Expected: Anonymous sessions cannot retrieve protected account data; unrelated accounts cannot read or subscribe to the synthetic private room. No private content is returned and no unauthorized state change occurs.
- Source: `AuthController#me`, `MyProfileController`, `ChatRestController#messages`, `ChatService#listMessages`, `ChatChannelInterceptor`, `SecurityConfig`.
- Note: BLOCKED / TO VERIFY — owner must approve exact test procedure, expected denial behavior and repaired authorization policy. Do not enumerate resources or bypass controls.
- Actual:
- Status: NOT EXECUTED
- Evidence:

### SEC-02 — Verify CSRF protection on state-changing operations
- Preconditions: Owner-approved repaired security configuration and synthetic test account; an approved harmless preference update as the test operation.
- Steps: Observe a normal authorized preference save through the existing UI. Ask the owner to run the corresponding controlled negative CSRF check using the approved test procedure; compare the result and confirm persisted preferences through normal navigation.
- Expected: Authorized updates succeed when the applicable CSRF requirements are satisfied; requests failing the required CSRF checks are rejected without persisting changes. No token values appear in recorded evidence.
- Source: `api.js`, `CsrfController#csrf`, `SecurityConfig#securityFilterChain`, `MyPreferencesController#save`.
- Note: BLOCKED / TO VERIFY — current source excludes API routes from CSRF enforcement and the owner is revising security. This is a future policy check, not a claim about current runtime protection; do not disable security or manipulate live sessions.
- Actual:
- Status: NOT EXECUTED
- Evidence:

### SEC-03 — Restrict private chat attachment access
- Preconditions: Owner-approved repaired attachment access policy; synthetic A/B chat with a generated image; unrelated synthetic Student C and anonymous test session.
- Steps: Confirm an authorized participant can view the generated image through Chat. Ask the owner to perform a controlled negative-access check for the same synthetic fixture with the unrelated and anonymous sessions; record only the allowed/denied outcome.
- Expected: The generated private chat attachment is available only to authorized participants under the approved policy; unrelated and anonymous sessions receive no private image content.
- Source: `ChatRestController#uploadImage`, `StorageService#storeChatImage`, `StaticResourceConfig`, `WebConfig`, `SecurityConfig`.
- Note: BLOCKED / TO VERIFY — the current static upload mapping and security configuration require owner reconciliation. Do not retrieve private files, enumerate uploads or use real attachments.
- Actual:
- Status: NOT EXECUTED
- Evidence:

## Owner review notes

- Local sign-in/signup and session/logout behavior require confirmation on the repaired backend. The current Forgot Password control reports unavailability despite backend recovery mappings and a reset page; password recovery is not treated as an executable positive journey in this smoke plan.
- `user.js` match-request routing differs from the controller mapping; the Suggested Matches request flow is the selected source-grounded journey.
- The source contains overlapping reporting routes and profile/preference routes. This checklist follows the inspected UI calls rather than assuming all alternative API routes are equivalent.
- CSRF, chat authorization, static attachment privacy and moderation policy are owner review dependencies, not confirmed defects or tested outcomes.

## Source references

- [Existing frontend pages and scripts](https://github.com/kavisara-samarakoon/unimatelk/tree/59403d057fa7ad1920f0fbef19d761a587754cab/src/main/resources/static)
- [API controllers](https://github.com/kavisara-samarakoon/unimatelk/tree/59403d057fa7ad1920f0fbef19d761a587754cab/src/main/java/com/unimatelk/api)
- [Service classes](https://github.com/kavisara-samarakoon/unimatelk/tree/59403d057fa7ad1920f0fbef19d761a587754cab/src/main/java/com/unimatelk/service)
- [Security and WebSocket configuration](https://github.com/kavisara-samarakoon/unimatelk/tree/59403d057fa7ad1920f0fbef19d761a587754cab/src/main/java/com/unimatelk/config)
- [Existing API endpoint inventory](../api-endpoint-inventory.md)

## Execution sign-off (complete later)

| Field | Record |
| --- | --- |
| Tester / date | |
| Approved test environment | |
| Application version / tested commit | |
| Browser / version | |
| Owner-approved security baseline | |
| Executed / passed / failed / blocked | |
| Defect links / sanitized evidence references | |
| Outstanding owner review notes | |
| Owner sign-off / date | |

**Initial status:** 18 planned, 0 executed. No runtime results or sign-off are claimed.
