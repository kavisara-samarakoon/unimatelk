# UniMateLK

**A university roommate matching, social connection and real-time communication platform with security-focused engineering.**

![Java](https://img.shields.io/badge/Java-25-E76F00?style=flat-square&logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-4.0.10-6DB33F?style=flat-square&logo=springboot&logoColor=white)
![React](https://img.shields.io/badge/React-19-61DAFB?style=flat-square&logo=react&logoColor=black)
![TypeScript](https://img.shields.io/badge/TypeScript-3178C6?style=flat-square&logo=typescript&logoColor=white)
![MySQL](https://img.shields.io/badge/MySQL-8.4-4479A1?style=flat-square&logo=mysql&logoColor=white)

UniMateLK helps university students discover compatible roommates,
manage accommodation preferences, build social connections and
communicate through a dedicated university-focused platform.

Originally developed as a collaborative university group project
for the DEA module, UniMateLK is now an independently operated student platform.

## Project Status

**UNI-LR-05 rc3 (`UNI-LR-05-rc3-09a91fdd1fb2`) is deployed and accepted on private Azure ingress.**
The private release uses email and password. Google sign-in remains disabled at the serving edge.
The public launch is pending. This guide describes the rc3 contract where identified.
Use the release manifest to identify the deployed bytes and use Git to identify the source checkout.

## Features

### Student Experience

- Local registration and email verification.
- Student profiles with portrait and cover images.
- Seven Living Preferences sections.
- Preference-based roommate matching and compatibility.
- Separate roommate and social connection requests.
- Roommate seeking and paused availability.
- Persistent notifications and unread indicators.
- Real-time private messaging and image sharing.
- Conversation history and reconnect recovery.
- Blocking, reporting and account safety controls.

### Account Management

- Secure password change and recovery.
- Verified email address changes.
- Sign out of all sessions.
- Account closure with identity redaction.
- Preservation of authorized conversation history.

### Administration and Security

- Staff-only WebAuthn multi-factor authentication.
- Supervised authenticator enrollment and recovery.
- Sensitive-action verification and staff session controls.
- Administrative moderation and account restrictions.
- Durable privileged-action auditing.
- Transactional security email outbox.
- Request and report abuse prevention.
- Protected private media and WebSocket authorization.
- Least-privilege database access.
- Controlled database migrations and recovery procedures.

UniMateLK presents three roles. `STUDENT` has student permissions. `ADMIN` moderates
student accounts and reports. `MAIN_ADMIN` has full staff access and is the only role
that can grant or remove administrator membership. Staff use verified LOCAL sign-in and
one operator-verified WebAuthn passkey. The main administrator uses the designated Apple
Passwords passkey. Sensitive operations require a fresh assertion.
See the [authorization contract](docs/api/safety-and-admin.md)
and [staff enrollment and recovery](docs/operations/sec02c-staff-mfa.md).

## User Experience

The Coastal Aurora interface provides responsive desktop,
tablet and mobile layouts, light and dark themes, glass-inspired
visual design, mobile navigation and reduced-motion support.

## Technology Stack

| Layer | Technologies |
| --- | --- |
| Frontend | React 19, TypeScript, Vite, Tailwind CSS |
| Backend | Java 25, Spring Boot 4.0.10 |
| Security | Spring Security, server-side sessions and CSRF, WebAuthn4J, optional Google OIDC |
| Database | MySQL 8.4.13, Spring Data JPA, Hibernate |
| Migrations | Flyway |
| Communication | WebSocket, STOMP, SockJS |
| Serving | Nginx and systemd on Azure Ubuntu ARM64 application VM, separate Ubuntu AMD64 database VM |
| Email | Authenticated Gmail SMTP with required STARTTLS in production |
| Recovery | GPG-encrypted database and upload checkpoints, rclone to Google Drive |
| Backend testing | JUnit, Spring Boot Test |
| Frontend testing | Node.js, Playwright, axe-core |
| Build tools | Maven Wrapper, npm, Vite |

## Architecture

    Browser
       |
       v
    Nginx HTTPS on the application VM
       |-- /welcome/ serves the compiled frontend
       |
       v
    Loopback-only Spring Boot REST API / WebSocket / SockJS
       |
       v
    MySQL over the private Azure network with TLS identity verification

The application also includes private media storage,
security email processing, persistent notifications
and privileged audit records.

Database migration authority is separate from runtime access. Nginx overwrites forwarded client
headers, and Spring trusts only the loopback proxy. The private HTTPS allowlist is an ingress
control. Staff authorization uses account, session and passkey state.

## Project Structure

    unimatelk/
    ├── frontend/
    │   ├── src/
    │   ├── tests/
    │   └── package.json
    ├── src/
    │   ├── main/
    │   │   ├── java/com/unimatelk/
    │   │   └── resources/
    │   │       ├── db/migration/
    │   │       └── static/
    │   └── test/
    ├── scripts/db/
    ├── docs/
    ├── pom.xml
    ├── mvnw
    └── mvnw.cmd

The React frontend is maintained separately from the
Spring Boot static resources and compatibility routes.

## Getting Started

### Prerequisites

- Git
- JDK 25
- Node.js 22.18 or newer
- npm
- MySQL 8.4.13 for the qualified local database environment

The Maven Wrapper is included.

### Clone the Repository

    git clone https://github.com/kavisara-samarakoon/unimatelk.git
    cd unimatelk

### Local development

For a UI-only session, follow the [frontend preview](frontend/README.md). For signed-in
development, prepare a loopback-only disposable MySQL 8.4.13 instance and follow the
[local setup and database guide](docs/local-development.md). It covers separate migration
and runtime accounts, the default compatibility mode, and the extra requirements for an
enforcing-mode fixture with email verification or WebAuthn.

### Database and migrations

[Versioned SQL](src/main/resources/db/migration) is the schema authority. The
[schema map](docs/local-development.md#schema-and-migration-map) locates identity
and closure, profiles and messaging, moderation, staff approval, audit and notifications.
Normal serving startup leaves Flyway disabled. Local development, empty production
first install, and a populated release migration each have a separate entry point.

## Testing

Use isolated development databases and synthetic accounts.

### Backend

    ./mvnw test

MySQL integration suites are opt-in. See the
[disposable fixture requirements](docs/local-development.md#backend-tests) and the
[current QA checklist](docs/qa/manual-smoke-checklist.md).

### Frontend

    cd frontend
    npm ci
    npm run typecheck
    npm run lint
    npm test
    npm run build
    npm run test:browser

Run the build before the browser suite. The [frontend guide](frontend/README.md#checks)
documents the installed Chrome channel and preview requirements.

### V1 Local Qualification

The historical local V1 candidate recorded:

| Qualification | Result |
| --- | --- |
| Backend test invocations | 617 passed |
| Backend method identities | 378 |
| Frontend unit tests | 33 passed |
| Chromium and WebKit results | 79 passed |
| Targeted accessibility and layout checks | 30 passed |
| Database migrations | 22 successfully qualified |

Browser results combine retained passes and focused final reruns.
Accessibility coverage overlaps some browser scenarios.
One Chromium-specific zoom test was intentionally skipped in WebKit.

These are recorded local qualification results, not live CI
results or production benchmarks.

## Security and Privacy

UniMateLK incorporates defense-in-depth controls across identity,
application authorization, database privileges, private media,
real-time communication and administrative operations.

Operational documentation:

- [Authentication and security](docs/api/auth-and-security.md)
- [Identity rollout](docs/api/auth-b-rollout.md)
- [Privileged auditing](docs/operations/sec02b-privileged-audit.md)
- [Staff MFA](docs/operations/sec02c-staff-mfa.md)
- [Security email](docs/operations/sec02d-security-notices.md)
- [Notifications and abuse prevention](docs/operations/sec02e-notifications.md)
- [Performance engineering](docs/operations/v1-performance.md)

Never commit credentials, private configuration, authentication
tokens, database dumps or runtime user uploads.

Report sensitive security findings privately to
[unimatelk.official@gmail.com](mailto:unimatelk.official@gmail.com).
The privacy and terms pages are served at `/welcome/privacy` and `/welcome/terms`.

## Documentation

- [API route guide and historical inventory](docs/api-endpoint-inventory.md)
- [Current React QA and historical checklist](docs/qa/manual-smoke-checklist.md)
- [Profiles, preferences and matching](docs/api/profiles-preferences-matching.md)
- [Connections and messaging](docs/api/friends-requests-messaging.md)
- [Safety and administration](docs/api/safety-and-admin.md)

The API guide includes a disposable Postman session example. The original endpoint
inventory and static-frontend QA cases remain available as historical records.

## Release and Operations Records

The production first install and identity cutover are closed. rc3 required no new
schema migration. This repository contains the reusable [first-install authority](docs/operations/first-install.md),
[populated-database release admission](docs/operations/release-migration.md), and
[database and serving recovery guidance](docs/operations/f04-c4-database-recovery.md).
Use the protected rc3 operations record for the active release, public launch approvals
and exact private ingress rollback.

The operator-held package has three separate verification records.
`CANDIDATE.json` identifies its source baseline and artifact. `CANDIDATE.SHA256SUMS`
seals the package, and `SERVING.SHA256SUMS` verifies the serving payload.
Exact access procedures, recovery custody, approval records and production evidence
stay in the protected operations record outside Git.

## Contributing

- Use the branch and scope agreed with the maintainer.
- Keep changes focused and independently reviewable.
- Preserve historical database migrations.
- Include actual validation results and known limitations.
- Submit changes through pull requests.
- Obtain maintainer approval before merging.

## Acknowledgments

UniMateLK originated as a collaborative university group project.
The original contributors' work forms the foundation of the
application and its ongoing evolution.

See the [contributors](https://github.com/kavisara-samarakoon/unimatelk/graphs/contributors)
and [development issues](https://github.com/kavisara-samarakoon/unimatelk/issues)
for project history and activity.
