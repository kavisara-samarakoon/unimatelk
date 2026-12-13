# UniMateLK

**A university roommate matching, social connection and real-time communication platform with security-focused engineering.**

![Java](https://img.shields.io/badge/Java-25-E76F00?style=flat-square&logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-4.0.10-6DB33F?style=flat-square&logo=springboot&logoColor=white)
![React](https://img.shields.io/badge/React-19-61DAFB?style=flat-square&logo=react&logoColor=black)
![TypeScript](https://img.shields.io/badge/TypeScript-3178C6?style=flat-square&logo=typescript&logoColor=white)
![MySQL](https://img.shields.io/badge/MySQL-8.4-4479A1?style=flat-square&logo=mysql&logoColor=white)
![Status](https://img.shields.io/badge/V1-Locally_Accepted-2EA44F?style=flat-square)

UniMateLK helps university students discover compatible roommates,
manage accommodation preferences, build social connections and
communicate through a dedicated university-focused platform.

Originally developed as a collaborative university group project
for the DEA module, UniMateLK has undergone an extensive revival
focused on user experience, reliability, privacy and application security.

## Project Status

**V1 development is complete and independently accepted for local
technical qualification, with documented non-blocking findings.**

Production qualification and deployment preparation remain outstanding.
Public launch remains on hold.

## Features

### Student Experience

- Local registration and email verification.
- Google OAuth2 / OpenID Connect authentication.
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

## User Experience

The Coastal Aurora interface provides responsive desktop,
tablet and mobile layouts, light and dark themes, glass-inspired
visual design, mobile navigation and reduced-motion support.

## Technology Stack

| Layer | Technologies |
| --- | --- |
| Frontend | React 19, TypeScript, Vite, Tailwind CSS |
| Backend | Java 25, Spring Boot 4.0.10 |
| Security | Spring Security, OAuth2/OIDC, WebAuthn4J |
| Database | MySQL 8.4, Spring Data JPA, Hibernate |
| Migrations | Flyway |
| Communication | WebSocket, STOMP, SockJS |
| Email | SMTP with STARTTLS |
| Backend testing | JUnit, Spring Boot Test |
| Frontend testing | Node.js, Playwright, axe-core |
| Build tools | Maven Wrapper, npm, Vite |

## Architecture

    Browser
       |
       v
    Same-origin frontend and application routes
       |
       v
    Spring Security / REST API / WebSocket
       |
       v
    Application services
       |
       v
    MySQL database

The application also includes private media storage,
security email processing, persistent notifications
and privileged audit records.

Database migration authority is separated from normal
application runtime authority.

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

### Frontend Preview

    cd frontend
    npm ci
    npm run build
    npm run preview -- --port 4184

Open http://127.0.0.1:4184/welcome/ in your browser.

For development with hot reload:

    npm run dev

Authenticated application functionality requires a configured
Spring Boot backend.

See the [frontend development guide](frontend/README.md)
for backend proxy and same-origin hosting requirements.

### Database and Backend Configuration

Normal application startup expects an appropriately prepared
database schema. Automatic Flyway migration is disabled by default.

Review these operational guides before configuring a database:

- [One-shot migration runner](docs/operations/f04-c1-migration-runner.md)
- [Database runtime grants](docs/operations/f04-c3-runtime-grants.md)
- [Migration grant lifecycle](docs/operations/f04-c2-grant-lifecycle.md)
- [Database recovery](docs/operations/f04-c4-database-recovery.md)

Database configuration uses the following environment variables:

| Variable | Purpose |
| --- | --- |
| DB_URL | JDBC connection URL |
| DB_USERNAME | Database application account |
| DB_PASSWORD | Private database password |

The explicit local-migrate Spring profile supports local
development migrations where appropriate.

After preparing the schema and required application configuration,
start the backend locally from the repository root:

    ./mvnw spring-boot:run -Dspring-boot.run.arguments=--server.address=127.0.0.1

Do not expose this development configuration publicly.

Enforcing identity behavior requires the corresponding database
cutover and configuration documented in the
[identity rollout guide](docs/api/auth-b-rollout.md).

## Testing

Use isolated development databases and synthetic accounts.

### Backend

    ./mvnw test

Additional integration and enforcing-mode suites require their
documented disposable database fixtures.

### Frontend

    cd frontend
    npm ci
    npm run typecheck
    npm run lint
    npm test
    npm run build
    npm run test:browser

Browser testing requires the appropriate installed browser
and Playwright configuration.

### V1 Local Qualification

The independently accepted local V1 candidate recorded:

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

Report sensitive security findings privately to the maintainer.

## Documentation

- [API endpoint inventory](docs/api-endpoint-inventory.md)
- [Manual QA smoke checklist](docs/qa/manual-smoke-checklist.md)
- [Profiles, preferences and matching](docs/api/profiles-preferences-matching.md)
- [Connections and messaging](docs/api/friends-requests-messaging.md)
- [Safety and administration](docs/api/safety-and-admin.md)

The original endpoint inventory and manual smoke checklist preserve
earlier contributor work. Consult current API contracts and
implementation when historical documentation differs.

## Development Roadmap

| Milestone | Status |
| --- | --- |
| Project recovery and revival | Complete |
| Coastal Aurora UI/UX redesign | Complete |
| Authentication and identity security | Locally accepted |
| Account lifecycle management | Locally accepted |
| Database security and recovery | Locally accepted |
| Staff MFA and privileged auditing | Locally accepted |
| Security notices and notifications | Locally accepted |
| Performance optimization | Locally accepted |
| Integrated quality assurance | Locally accepted |
| Production release preparation | Pending |
| Deployment and controlled pilot | Pending |

Production qualification includes hosting, HTTPS, database
provider compatibility, SMTP delivery, native Safari,
physical authenticators, operational security and backup recovery.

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
