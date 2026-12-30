<div align="center">

  <img src="frontend/public/favicon.svg" alt="UniMateLK" width="96" />

  <h1>UniMateLK</h1>

  <p><strong>Find your roommate. Build your circle. Stay connected.</strong></p>
  <p>Campus connections, thoughtfully designed.<br />Full-stack engineering on Microsoft Azure, with security at its core.</p>

  <a href="https://unimatelk.centralindia.cloudapp.azure.com/"><img alt="Visit the live website" src="https://img.shields.io/badge/Visit_the_live_site-UniMateLK-153C60?style=for-the-badge" /></a>
  <a href="#architecture"><img alt="Explore Azure cloud architecture" src="https://img.shields.io/badge/Explore-Cloud_Architecture-0078D4?style=for-the-badge" /></a>

  <p>
    <img alt="Public launch accepted" src="https://img.shields.io/badge/Production-Publicly_Launched-16836A?style=flat-square" />
    <img alt="Production release P08" src="https://img.shields.io/badge/Production-UNI--P08--FU02-153C60?style=flat-square" />
    <img alt="HTTPS enabled" src="https://img.shields.io/badge/HTTPS-TLS-16836A?style=flat-square" />
    <img alt="Google Sign-In enabled" src="https://img.shields.io/badge/Google_Sign--In-Enabled-4285F4?style=flat-square&logo=google&logoColor=white" />
  </p>

  <p>
    <a href="#overview">Overview</a> ·
    <a href="#architecture">Cloud architecture</a> ·
    <a href="#features">Features</a> ·
    <a href="#security-and-privacy">Security</a> ·
    <a href="#getting-started">Quick start</a> ·
    <a href="#documentation">Documentation</a>
  </p>

  <img alt="Java 25" src="https://img.shields.io/badge/Java-25-E76F00?style=flat-square&logo=openjdk&logoColor=white" />
  <img alt="Spring Boot 4.0.10" src="https://img.shields.io/badge/Spring_Boot-4.0.10-6DB33F?style=flat-square&logo=springboot&logoColor=white" />
  <img alt="React 19" src="https://img.shields.io/badge/React-19-61DAFB?style=flat-square&logo=react&logoColor=black" />
  <img alt="TypeScript" src="https://img.shields.io/badge/TypeScript-3178C6?style=flat-square&logo=typescript&logoColor=white" />
  <img alt="MySQL 8.4" src="https://img.shields.io/badge/MySQL-8.4-4479A1?style=flat-square&logo=mysql&logoColor=white" />
  <br />
  <img alt="Microsoft Azure" src="https://img.shields.io/badge/Cloud-Microsoft_Azure-0078D4?style=flat-square" />
  <img alt="Ubuntu" src="https://img.shields.io/badge/Ubuntu-Linux-E95420?style=flat-square&logo=ubuntu&logoColor=white" />
  <img alt="Nginx" src="https://img.shields.io/badge/Nginx-HTTPS-009639?style=flat-square&logo=nginx&logoColor=white" />
  <img alt="WebAuthn" src="https://img.shields.io/badge/WebAuthn-Passkeys-6D4AFF?style=flat-square" />
  <img alt="GnuPG" src="https://img.shields.io/badge/GnuPG-Encrypted_Backups-0093DD?style=flat-square&logo=gnuprivacyguard&logoColor=white" />

</div>

---

## Overview

Finding a compatible roommate involves more than finding someone looking for accommodation. UniMateLK brings student profiles, lifestyle preferences, compatibility-based discovery and communication into one dedicated platform.

Originally developed as a collaborative university group project for the DEA module, UniMateLK has evolved into a full-stack student platform with a responsive interface, real-time communication, security-focused account management and independently managed cloud infrastructure.

<div align="center">
  <table>
    <tr>
      <td align="center" width="33%"><h3>2 Azure VMs</h3>Application and database isolation</td>
      <td align="center" width="33%"><h3>3 Access roles</h3>Student, admin and main admin</td>
      <td align="center" width="33%"><h3>27 Migrations</h3>Validated production schema</td>
    </tr>
  </table>
</div>

**Production status (30 December 2026):** [UniMateLK](https://unimatelk.centralindia.cloudapp.azure.com/) is publicly deployed on release candidate `UNI-P08-FU02-e1771aab608a`. The production cutover completed, all five release migrations succeeded, and Flyway validated all 27 migrations through `20261227.05`. The guarded application is healthy and public HTTPS returned 200 with valid TLS at cutover. Google Sign-In remains enabled. Manual browser acceptance for Google sign-in, MAIN_ADMIN passkey step-up, Student ID lookup, and chat replies with attachment access remains deferred and must not be treated as passed. The sealed production artifact and the repository's source history are tracked separately; this README does not claim that the deployed artifact is reproducibly built from the current `main` commit.

## Architecture

### Microsoft Azure cloud infrastructure

UniMateLK is a practical cloud engineering project as well as a full-stack application. Its Azure deployment uses separate Linux compute instances for the application and database, a segmented virtual network, a hardened HTTPS edge and an independently protected backup destination.


```mermaid
flowchart TB
    U["Student / Staff browser"] -->|HTTPS| EDGE
    subgraph AZ["Microsoft Azure · Virtual network"]
        EDGE["Azure NSG / host firewall"] --> N
        subgraph APP["Application VM · Ubuntu ARM64"]
            N["Nginx · TLS termination"]
            N -->|/welcome/| F["React frontend"]
            N -->|Loopback REST / WebSocket| S["Spring Boot · systemd"]
            S --> M["Protected media"]
        end
        subgraph DB["Database VM · Ubuntu AMD64"]
            D[("MySQL 8.4 · private access")]
        end
        S -->|Private network / verified TLS| D
        D -.-> B["Encrypted checkpoint process"]
        M -.-> B
    end
    S -->|OIDC identity / token revocation| O["Google Identity"]
    S -->|Authenticated STARTTLS| E["Email delivery"]
    B -->|Encrypted off-host copy| G["Google Drive"]
    classDef edge fill:#153C60,color:#FFFFFF,stroke:#5B8FA8;
    classDef platform fill:#EAF3F8,color:#153C60,stroke:#7099AC;
    classDef secure fill:#0F766E,color:#FFFFFF,stroke:#0D9488;
    classDef external fill:#F6E5DF,color:#573D35,stroke:#D59B88;
    class EDGE,N,S edge;
    class U,F,M platform;
    class D,B secure;
    class E,G,O external;
```

### Cloud engineering and security

| Engineering area | Implemented design |
| --- | --- |
| **Compute and Linux** | Separate Azure VMs for application and data services, Ubuntu, ARM64 and AMD64 workloads, systemd service management. |
| **Network security** | Azure network security groups, guest firewall rules, private database connectivity and no public database IP. |
| **Web serving and TLS** | Canonical HTTPS endpoint, Nginx reverse proxy, loopback-only Spring Boot, trusted proxy boundaries and certificate renewal. |
| **Identity and access** | Google OIDC and verified email/password for students, passkey-backed staff authentication, role-based authorization and separate database privileges. |
| **Operational visibility** | Health checks, security and audit events, query-free edge logging and service-level troubleshooting. |
| **Backup and recovery** | Encrypted database and upload checkpoints copied off-host, verified read-back, isolated restoration and offline key custody. |
| **Release engineering** | Versioned schema changes, verified release artifacts, controlled ingress changes and a tested private-ingress rollback. |

The infrastructure follows a layered approach: protect the network edge, limit service exposure, enforce identity and authorization in the application, isolate database access, and maintain a recoverable release. Staff authority is based on verified account, session and passkey state rather than a fixed client IP.

See the [database recovery guide](docs/operations/f04-c4-database-recovery.md), [release migration runbook](docs/operations/release-migration.md) and [runtime database grants](docs/operations/f04-c3-runtime-grants.md) for the operational design.

## Features

<table>
  <tr>
    <td width="50%" valign="top">
      <h3>Roommate discovery</h3>
      Find compatible roommates through lifestyle preferences, availability settings and dedicated roommate requests.
    </td>
    <td width="50%" valign="top">
      <h3>Profiles and preferences</h3>
      Personalize portrait and cover images and explore seven Living Preferences sections.
    </td>
  </tr>
  <tr>
    <td valign="top">
      <h3>Social connections</h3>
      Discover other students and build social connections independently of roommate matching.
    </td>
    <td valign="top">
      <h3>Real-time messaging</h3>
      Private conversations, replies, image attachments, conversation history, reconnect recovery and unread indicators. Post-deployment manual acceptance of reply and attachment access remains outstanding.
    </td>
  </tr>
  <tr>
    <td valign="top">
      <h3>Notifications and account management</h3>
      Persistent in-app notifications, Google Sign-In, Student ID lookup, email verification, password recovery, verified email changes and global sign-out. Student ID lookup is deployed; its manual browser acceptance remains outstanding.
    </td>
    <td valign="top">
      <h3>Safety and administration</h3>
      Blocking, reporting, account closure, protected media, moderation, passkey verification and privileged-action auditing.
    </td>
  </tr>
</table>

### Coastal Aurora

The interface combines a glass-inspired visual language with responsive layouts for desktop, tablet and mobile. Light and dark themes, mobile navigation, accessible interaction patterns and reduced-motion support provide a consistent experience across the platform.

<table>
  <tr>
    <td align="center" width="50%"><img src="frontend/public/coastal-library/library-dark-1280.webp" alt="Coastal Aurora dark library background" width="100%" /><br /><strong>Dark theme artwork</strong></td>
    <td align="center" width="50%"><img src="frontend/public/coastal-library/library-light-1280.webp" alt="Coastal Aurora light library background" width="100%" /><br /><strong>Light theme artwork</strong></td>
  </tr>
</table>

<p align="center"><em>Original Coastal Aurora background artwork used in the UniMateLK interface.</em></p>

## Technology stack

| Layer | Technologies |
| --- | --- |
| **Frontend** | React 19, TypeScript, Vite, Tailwind CSS |
| **Backend** | Java 25, Spring Boot 4.0.10, Spring Data JPA, Hibernate |
| **Database** | MySQL 8.4.13, Flyway |
| **Authentication** | Spring Security, Google OAuth 2.0 / OpenID Connect, verified email/password, server-side sessions, CSRF protection, WebAuthn4J |
| **Real-time communication** | WebSocket, STOMP, SockJS |
| **Cloud and infrastructure** | Microsoft Azure, Ubuntu, Nginx, systemd |
| **Transactional email** | Authenticated Gmail SMTP with STARTTLS |
| **Backup and recovery** | GPG-encrypted database and upload checkpoints, rclone, Google Drive |
| **Quality engineering** | JUnit, Spring Boot Test, Node.js, Playwright, axe-core, ESLint |
| **Build tools** | Maven Wrapper, npm, Vite |

## Security and privacy

### Access model

| Role | Responsibility |
| --- | --- |
| `STUDENT` | Manage a personal profile, discover roommates, connect, communicate and use safety controls. |
| `ADMIN` | Moderate student accounts and reports under staff authorization. |
| `MAIN_ADMIN` | Full administrative authority, including granting and removing administrator membership. |

Staff use a verified local account and an operator-verified WebAuthn passkey. MAIN_ADMIN authentication is bound to the designated credential, and sensitive staff operations require fresh verification. Enrollment, credential replacement and recovery are supervised.

Security controls include:

- Server-side sessions, CSRF protection and authorization checks.
- Verified email enrollment and single-use password recovery.
- Passkey-backed staff authentication and session invalidation.
- Protected media, WebSocket authorization, abuse prevention and account closure with identity redaction.
- Durable privileged-action auditing and transactional security email.
- Least-privilege database access, controlled migrations and verified encrypted recovery checkpoints.

### Student sign-in

Students can choose Google Sign-In or verified email/password registration and login. The Google flow uses OpenID Connect with basic identity scopes, state and nonce validation, issuer/subject identity binding and session rotation. It rejects collisions with an existing LOCAL identity rather than silently linking accounts. In the deployed Google release, provider grants are revoked after identity verification before establishing the application session; UniMateLK does not use downstream Google APIs. Google authentication cannot grant staff authority.

Report sensitive security findings privately to [unimatelk.official@gmail.com](mailto:unimatelk.official@gmail.com). Never publish credentials, tokens, protected configurations, database exports or user media.

See the [authentication contract](docs/api/auth-and-security.md), [staff MFA runbook](docs/operations/sec02c-staff-mfa.md) and [authorization contract](docs/api/safety-and-admin.md).

## Getting started

### Prerequisites

| Requirement | Version |
| --- | --- |
| JDK | 25 |
| Node.js | 22.18 or newer |
| MySQL | 8.4.13 for connected local development |
| Git and npm | Installed |
| Maven | Wrapper included in the repository |

Clone the repository:

```sh
git clone https://github.com/kavisara-samarakoon/unimatelk.git
cd unimatelk
```

### Quick UI preview

Preview the compiled frontend without a database or running backend:

```sh
cd frontend
npm ci
npm run build
npm run preview -- --port 4184
```

Open [http://127.0.0.1:4184/welcome/](http://127.0.0.1:4184/welcome/). Keep `LEGACY_ORIGIN` unset for a UI-only preview. Signed-in features require the connected application.

### Full-stack development

1. Follow the [local development guide](docs/local-development.md) to prepare a disposable, loopback-only MySQL database and separate migration and runtime accounts.
2. Apply the schema using the documented `local-migrate` profile, then start Spring Boot with the runtime account.
3. In a second terminal, run:

```sh
cd frontend
npm ci
LEGACY_ORIGIN=http://127.0.0.1:8080 npm run dev
```

Open [http://127.0.0.1:5173/welcome/](http://127.0.0.1:5173/welcome/). The development proxy connects the frontend and backend through one browser origin.

Local compatibility mode supports synthetic direct signup. Email verification and WebAuthn ceremonies use dedicated enforcing-mode fixtures as described in the development guide.

The [versioned SQL migrations](src/main/resources/db/migration) are the schema authority. Normal serving startup leaves Flyway disabled. See the [schema map](docs/local-development.md#schema-and-migration-map) for identity, profiles, messaging, moderation, audit and notification tables.

## Project structure

```text
unimatelk/
├── frontend/
│   ├── public/                     # Brand and visual assets
│   ├── src/                        # React application
│   ├── tests/                      # Unit and browser tests
│   └── package.json
├── src/
│   ├── main/
│   │   ├── java/com/unimatelk/      # Spring Boot application
│   │   └── resources/
│   │       ├── db/migration/       # Versioned SQL migrations
│   │       └── static/             # Compatibility frontend
│   └── test/                       # Backend and integration tests
├── scripts/db/                     # Database and release tooling
├── docs/                           # API, QA and operations guides
├── UniMateLK.postman_collection.json
├── pom.xml
├── mvnw
└── mvnw.cmd
```

## Testing

Run checks against isolated development databases and synthetic accounts, not production.

**Backend**

```sh
./mvnw test
```

The MySQL integration suites are opt-in. See [backend fixture requirements](docs/local-development.md#backend-tests).

**Frontend**

```sh
cd frontend
npm ci
npm run typecheck
npm run lint
npm test
npm run build
npm run test:browser
```

Build before running the browser suite. The [frontend guide](frontend/README.md#checks) documents the installed Chrome channel and preview configuration.

### Release verification

The following table records the historical rc3 source-integration qualification. It is not a test report for the later P08 production artifact:

| Check | Result |
| --- | --- |
| Maven backend tests | 51 passed |
| Focused frontend API unit tests | 18 passed |
| Chrome Playwright tests | 38 passed |
| TypeScript, ESLint, frontend build and Maven packaging | Passed |
| Rebuilt frontend serving files | 195 matched the accepted release |
| Historical SQL migrations | 22 preserved |

These are recorded release qualification results, not a live CI badge or production benchmark. The baseline rc3 local rebuild differed from its sealed artifact in archive metadata and classpath index ordering; application classes and nested dependencies matched.

The subsequent Google Sign-In candidate passed **33 focused Maven tests** (including 12 disposable MySQL integration tests) and **2 focused Chromium Playwright tests**, reused all 195 accepted frontend files, and passed package integrity and native Nginx validation. Public availability and authorization redirect probes passed after deployment. Real-browser Google sign-in acceptance is tracked separately.

**P08 production deployment:** The sealed `UNI-P08-FU02-e1771aab608a` release was deployed on 30 December 2026. All five production migrations completed, and Flyway validated the complete 27-migration history at `20261227.05`. A matched database and uploads checkpoint was restored in isolation before migration. The systemd startup guard passed, private HTTPS acceptance checks passed, and public cutover completed. The following manual browser checks remain deferred: Google sign-in, MAIN_ADMIN passkey step-up, Student ID lookup, and chat reply with attachment access. No results are claimed for those deferred checks.

<details>
<summary>Historical V1 qualification baseline</summary>

| Check | Recorded result |
| --- | --- |
| Backend test invocations | 617 passed, 378 method identities |
| Frontend unit tests | 33 passed |
| Chromium and WebKit results | 79 passed |
| Targeted accessibility and layout checks | 30 passed |
| Database migrations | 22 qualified |

Browser results include retained passes and focused reruns. Accessibility checks overlap some browser scenarios; one Chromium-specific zoom test was intentionally skipped in WebKit.

</details>

## Documentation

| Guide | Purpose |
| --- | --- |
| [Local development](docs/local-development.md) · [Frontend guide](frontend/README.md) | Environment setup, schema navigation, preview and development modes |
| [API route guide](docs/api-endpoint-inventory.md) · [Postman collection](UniMateLK.postman_collection.json) | Endpoint navigation, request examples and session handling |
| [Authentication and security](docs/api/auth-and-security.md) · [Identity rollout](docs/api/auth-b-rollout.md) | Account lifecycle, authentication and identity migration |
| [Profiles and matching](docs/api/profiles-preferences-matching.md) · [Connections and messaging](docs/api/friends-requests-messaging.md) | Student profile, discovery, connection and chat behavior |
| [Safety and administration](docs/api/safety-and-admin.md) · [Staff MFA](docs/operations/sec02c-staff-mfa.md) | Moderation, role permissions and staff recovery |
| [Privileged audit](docs/operations/sec02b-privileged-audit.md) · [Security notices](docs/operations/sec02d-security-notices.md) · [Notifications](docs/operations/sec02e-notifications.md) | Audit, security email and notification controls |
| [QA checklist](docs/qa/manual-smoke-checklist.md) · [Performance engineering](docs/operations/v1-performance.md) | Testing, usability and performance |
| [First installation](docs/operations/first-install.md) · [Release migration](docs/operations/release-migration.md) · [Database recovery](docs/operations/f04-c4-database-recovery.md) | Deployment, migration and recovery procedures |

The endpoint inventory and QA guide preserve their historical baselines alongside the maintained implementation guidance. The baseline rc3 guides may describe the original email-only launch; the Google-enabled production update is recorded here.

## Deployment and operations

The Azure environment is independently operated and maintains a separation between application releases, database migrations and ingress changes. The P08 production release is deployed. Its five successor migrations completed against the existing production database, and Flyway validated all 27 migrations at `20261227.05`.

| Production milestone | Recorded outcome |
| --- | --- |
| P08 sealed production deployment | Deployed |
| Five successor database migrations | Passed |
| Flyway history | 27/27 validated at `20261227.05` |
| Matched database and uploads checkpoint | Restored successfully in isolation before migration |
| Systemd startup guard and private HTTPS acceptance | Passed |
| Public HTTPS cutover | Complete; HTTPS 200 and valid TLS reported |
| Google Sign-In | Enabled; manual browser acceptance deferred |
| MAIN_ADMIN passkey, Student ID lookup, chat reply and attachment access | Manual browser acceptance deferred |

The deferred browser checks above are the remaining user-facing acceptance items. They are not represented as passed.

Release manifests, credential material, exact access procedures, recovery custody and operational approval records are kept in protected operator storage rather than the public repository. Deployments use verified serving artifacts; source and artifact provenance remain distinct. The P08 sealed artifact is the production deployment identity; do not infer source-to-artifact reproducibility from the current `main` commit.

## Contributing

UniMateLK welcomes constructive feedback through [GitHub issues](https://github.com/kavisara-samarakoon/unimatelk/issues). Coordinate implementation scope with the maintainer, keep changes focused, preserve historical migrations, and include actual test results and known limitations in pull requests.

See the [contributors](https://github.com/kavisara-samarakoon/unimatelk/graphs/contributors) who laid the foundation for the project and its continued development.

---

<div align="center">
  <strong>UniMateLK</strong>
  <p>Connecting university students through smarter roommate discovery and meaningful connections.</p>
  <p><em>Full-stack engineering · Microsoft Azure · Security-focused design</em></p>
  <a href="mailto:unimatelk.official@gmail.com">Contact</a> ·
  <a href="https://github.com/kavisara-samarakoon/unimatelk/issues">Report an issue</a> ·
  <a href="https://github.com/kavisara-samarakoon/unimatelk">GitHub</a>
</div>
