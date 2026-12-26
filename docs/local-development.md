# Local development

Use Git, JDK 25, Node.js 22.18 or newer with npm, and MySQL 8.4.13. This guide uses the Maven Wrapper. The [frontend guide](../frontend/README.md) also covers a database-free UI preview.

## Create a disposable database

Provision a separate, loopback-only MySQL instance with a private datadir and socket. This example uses TCP port `3307`, an empty `unimatelk_dev_disposable` schema, and fresh accounts. Run the SQL as the administrator of that instance. First confirm that the instance and port are yours and that binary logging is off. The local Flyway profile creates historical triggers, and a server with binary logging and the trust-creators flag off can reject that operation. Keep the existing production logging and privilege policy separate.

```sql
SELECT @@version, @@port, @@datadir, @@log_bin;

CREATE DATABASE unimatelk_dev_disposable
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER 'uml_dev_migrate'@'127.0.0.1' IDENTIFIED BY RANDOM PASSWORD;
CREATE USER 'uml_dev_runtime'@'127.0.0.1' IDENTIFIED BY RANDOM PASSWORD;
GRANT ALL PRIVILEGES ON unimatelk_dev_disposable.* TO 'uml_dev_migrate'@'127.0.0.1';
GRANT SELECT, INSERT, UPDATE, DELETE ON unimatelk_dev_disposable.* TO 'uml_dev_runtime'@'127.0.0.1';
```

The example grants are scoped to this disposable development schema. The production runtime uses separate, narrower grants. Store each generated password in your local secret mechanism. Keep it out of command history and Git.

In the repository root, export the migration account password as `DB_PASSWORD` through your secret mechanism, then run:

```sh
export DB_URL=jdbc:mysql://127.0.0.1:3307/unimatelk_dev_disposable
export DB_USERNAME=uml_dev_migrate
export APP_UPLOADS_DIR="$(mktemp -d "${TMPDIR:-/tmp}/unimatelk-dev-uploads.XXXXXXXX")"
./mvnw spring-boot:run -Dspring-boot.run.profiles=local-migrate -Dspring-boot.run.arguments=--server.address=127.0.0.1
```

Wait for Flyway and Spring startup to finish. From a second terminal, check the local listener with `curl -fsS http://127.0.0.1:8080/actuator/health`. Stop the process with Ctrl-C before using the separate runtime account. Retain the migration account as the trigger definer. Replace `DB_PASSWORD` with the runtime account password in your environment and start the server without the migration profile:

```sh
export DB_USERNAME=uml_dev_runtime
./mvnw spring-boot:run -Dspring-boot.run.arguments=--server.address=127.0.0.1
```

From another terminal, start the [frontend development server](../frontend/README.md#connected-development). Normal serving startup leaves Flyway disabled. Store uploads in the scratch directory above and restrict both development listeners to loopback.

## Compatibility and enforcing modes

The new schema starts without an identity cutover marker. The default compatibility mode supports direct LOCAL signup with name, email and password. Use synthetic accounts. This can exercise signed-in functionality without a mail service.

To exercise enforcing mode, use a separate disposable fixture with the durable cutover marker. Follow the [identity preparation and cutover contract](api/auth-b-rollout.md#cutover-and-rollback). The application refuses to start when `app.identity.mode` and the marker disagree. Browser mail ceremonies require a trusted HTTPS frontend origin, an isolated SMTP path and inbox, and the matching `app.identity.base-url`. Password recovery is separately opt-in and uses its own base origin and SMTP configuration. See the [authentication contract](api/auth-and-security.md) and the [QA checklist](qa/manual-smoke-checklist.md).

Use the [staff fixture and WebAuthn settings](operations/sec02c-staff-mfa.md#local-configuration) for staff tests. The explicit loopback WebAuthn setting applies to the authenticator ceremony. Identity mail links still require an HTTPS origin.

## Schema and migration map

| Domain | Source of truth |
| --- | --- |
| Users, profiles, preferences, matching, messaging and safety | [Initial schema](../src/main/resources/db/migration/V1__init.sql) and later versioned migrations in the same directory |
| Identity, verification and re-enrollment | [Identity foundation](../src/main/resources/db/migration/V20261210_01__identity_foundation.sql), [email change](../src/main/resources/db/migration/V20261210_05__account_email_change_intent.sql), and [terminal account constraints](../src/main/resources/db/migration/V20261210_06__terminal_student_accounts.sql) |
| Staff approval, passkeys and audit | [Approval lifecycle](../src/main/resources/db/migration/V20261210_03__staff_approval_revocation.sql), [privileged audit](../src/main/resources/db/migration/V20261213_01__privileged_audit_event.sql), and [staff MFA](../src/main/resources/db/migration/V20261213_02__staff_mfa.sql) |
| Security email and notifications | [Security notice outbox](../src/main/resources/db/migration/V20261213_03__security_notice_outbox.sql) and [essential notifications](../src/main/resources/db/migration/V20261213_04__essential_notifications.sql) |

Preserve applied migration files and checksums. Use the [empty production first-install authority](operations/first-install.md) for an empty production target and the [release migration admission procedure](operations/release-migration.md) for populated targets. The [grant lifecycle](operations/f04-c2-grant-lifecycle.md) and [database recovery runbook](operations/f04-c4-database-recovery.md) cover trigger definers and interrupted migrations.

## Backend tests

```sh
./mvnw test
```

The [disposable MySQL guard](../src/test/java/com/unimatelk/integration/B02MySqlIntegrationTest.java) requires `UNIMATELK_DISPOSABLE_MYSQL_TEST=true`, `UNIMATELK_TEST_DB_URL`, `UNIMATELK_TEST_DB_USERNAME`, and `UNIMATELK_TEST_DB_PASSWORD`. Use a fresh, separate schema with `disposable` in its name, a loopback host on a non-default port, a plain JDBC URL without query parameters, and a synthetic non-admin account with the migration and fixture permissions.

For the [enforcing-mode MySQL suite](../src/test/java/com/unimatelk/integration/AuthBMySqlIntegrationTest.java), also set the suite flag and select the test explicitly after supplying those fixture settings:

```sh
UNIMATELK_DISPOSABLE_MYSQL_TEST=true UNIMATELK_AUTHB_ENFORCING_TEST=true ./mvnw -Dtest=AuthBMySqlIntegrationTest test
```

That suite uses test mail fixtures. It exercises the enforcing identity contract without qualifying external SMTP or browser delivery. Use a separate disposable schema when a suite changes the cutover marker. Other opt-in suites document their fixture requirements in their test classes.
