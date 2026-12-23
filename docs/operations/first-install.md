# REL-B empty database first install

Production remains **HOLD** until the owner approves the release and its Linux qualification. This exception covers a new, empty schema on the existing MySQL 8.4.13 Community DB VM. Use the existing [release admission procedure](release-migration.md) for populated targets and subsequent releases. The installed first-install authority accepts one attempt, including one validation-only phase. Serve the application separately with its runtime account and the existing production Flyway exclusion.

## 1. Build and enroll

Name the DBA, independent reviewer, recovery custodian, and emergency alternate. Obtain separate owner decisions for the isolated rehearsal, production attempt, identity cutover, first admin, private staging, and public exposure. The DBA and independent reviewer verify actual resource IDs, the DB VM and its disk, package provenance, time synchronization, and the private TLS endpoint from authoritative records. Use existing resources and stop if a prerequisite requires spending.

Build on the approved workstation or existing build host with Java 25 and a clean reviewed checkout. Keep the hashes in independent custody before transfer.

```sh
mvn -o -B -DskipTests package
release_out=$(mktemp -d)
python3 -B scripts/db/first-install/build.py target/unimatelk-0.0.1-SNAPSHOT.jar \
  "$(command -v javac)" "$release_out/kit" > "$release_out/SHA256SUMS"
(cd "$release_out/kit" && shasum -a 256 -c ../SHA256SUMS)
# Use the approved transfer account, private route and independently pinned SSH host key.
scp -o StrictHostKeyChecking=yes -r "$release_out/kit" "$release_out/SHA256SUMS" "$approved_dba_transfer/"
# On the DB VM, from the private transfer directory:
(cd kit && sha256sum -c ../SHA256SUMS)
```

Use a new root-owned `/opt/unimatelk-first-install` with mode 0755, an empty mode-0755 `work` directory, and `lib` mode 0755. Install the verified release JAR mode 0600, worker JAR, library JARs and eventual `hosts` and `trust.p12` mode 0644, and the authority, reference, and plan mode 0600. Install the exact service file as `/etc/systemd/system/unimatelk-first-install.service`, root-owned mode 0644. Compare remote hashes to the independent list after installation. Verify the effective unit with `systemd-analyze verify` and `systemctl cat unimatelk-first-install.service` after `systemctl daemon-reload`. Require cgroup v2 and the exact unit with no overrides. Never enable it at boot. Prepare protected state and independent review directories mode 0700. Create `/var/lib/unimatelk-first-install/release.lock` once, root mode 0600. Preserve its inode, attempt state, and independent copy of the consumed attempt outside database and VM restore scope. Any loss or rollback of that state needs independent reconciliation. Use a disposable VM target environment or a separately initialized instance under approved isolated rehearsal custody. Keep rehearsal and production state physically separate. An approved custody transition preserves the consumed rehearsal state before enrolling the single production slot.

Install the verified Linux AMD64 JDK 25 under a protected absolute path without symlinked descendants. Verify the root-owned Python 3.11+ interpreter and MySQL 8.4.13 client/server plus native dependencies, package signatures, and permissions. Use a dedicated non-login numeric OS UID/GID for the worker with no other processes, credentials, writable classpath entries, or access to the DBA socket. Keep process namespaces, mount configuration, ACLs, kernel debugging and host diagnostics under DBA host custody. Require Yama scope 2 or 3, no core collection, and no untrusted JVM or linker overrides. The service runs the Java worker with fixed settings, a 96 MiB Java heap and a 240 MiB total cgroup limit.

On the assessed **836 MiB AMD64 DB VM**, measure actual RAM, swap, CPU/pressure, disk space and I/O while rehearsing with the intended MySQL configuration. Record `free -m`, `vmstat 1`, `/proc/pressure/memory`, `df -h`, `df -i`, MySQL responsiveness over the DBA socket, and unit `MemoryPeak`/cgroup memory events. Run backup, restore, and the migration JVM serially. Reserve headroom for the DBA and emergency path. Reject OOM, sustained swapping, missing backup space, inability to finish within the bounds, or a sluggish DBA path. Qualify the workstation fallback independently if DB-local capacity fails. The serving VM remains outside migration credential custody.

Keep MySQL TCP private and its administrative socket local. Enroll separate DBA and observer socket identities in the [existing authority and visibility policy](release-migration.md#protected-installation). DBA account management, process termination, role/grant visibility, and observer privileges must match that policy. Include explicit schema `SELECT, TRIGGER, EVENT` and global `SHOW_ROUTINE` for the metadata DBA, and separate observer `PROCESS`, `XA_RECOVER_ADMIN`, and Performance Schema visibility. Lock all other database accounts, stop writers and jobs, and verify no non-custodian logins. Enable Performance Schema metadata-lock instrumentation. Require InnoDB, UTC, secure transport, ROW logging, no trust-creators, no inherited mandatory roles, partial revokes off, name resolution off, and inactive events and replication. See [how MySQL privilege changes take effect](https://dev.mysql.com/doc/refman/8.4/en/privilege-changes.html).

Precreate only the empty `utf8mb4_0900_ai_ci` schema and two freshly locked TLS accounts. Use the exact `i02fixture@127.0.0.1` definer identity from the independently accepted structural references and pin it to that DB-local ingress. The runtime account uses the separately verified serving VM host. Name the site and TLS endpoint independently. The host file must contain exactly `<enrolled IPv4> <certificate DNS name>` and a newline. Use an enrolled local address reached from the DB VM with migration traffic sourced from loopback. Confirm the MySQL account match on the actual rehearsal. Use the dedicated verified CA and independent leaf fingerprint.

```sh
printf '%s %s\n' "$enrolled_ipv4" "$certificate_dns_name" > hosts
"$java_home/bin/keytool" -importcert -noprompt -alias unimatelk-db-ca -file "$verified_ca_pem" \
  -keystore trust.p12 -storetype PKCS12 -storepass changeit
openssl x509 -in "$verified_leaf_pem" -outform DER | sha256sum
```

Provision the reviewed schema and principals through the DBA socket. Replace the sample schema and runtime address with the enrolled values.

```sql
CREATE DATABASE `approved_schema` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER 'i02fixture'@'127.0.0.1' IDENTIFIED WITH caching_sha2_password REQUIRE SSL ACCOUNT LOCK;
CREATE USER 'unimatelk_runtime'@'192.0.2.20' IDENTIFIED WITH caching_sha2_password REQUIRE SSL ACCOUNT LOCK;
```

Install the exact generated host mapping and truststore. The truststore holds the public CA only. Confirm the dedicated trust and hostname, and compare the observed authenticated peer's leaf to the enrolled DER hash. The fixed Connector/J path uses [VERIFY_IDENTITY and no system trust fallback](https://dev.mysql.com/doc/connector-j/en/connector-j-connp-props-security.html).

Create protected `plan.json` with `formatVersion` numeric 1 and the following string fields. Rehash its exact bytes in independent custody. Use a newly generated UUID and canonical UTC seconds. `issuedAt <= admittedAt < expiresAt` and the window is at most 600 seconds. Set `admittedAt` so the DBA can start within the window after sign-off. Use canonical absolute paths, with a trailing slash on `datadir`.

| Plan fields | Approved values |
|---|---|
| `attemptId issuedAt admittedAt expiresAt` | One-time release decision and deadline |
| `admin observer runtime principal ingress schema` | Exact MySQL accounts, source address, and schema. Use `principal=i02fixture@127.0.0.1`, `ingress=127.0.0.1` |
| `socket client clientSha256 serverSha256` | Real DBA socket and canonical exact binaries. Hash the executable of the enrolled live mysqld |
| `hostname endpoint port datadir serverUuid targetEpoch sqlMode` | Live SQL, OS, socket, and independent host/disk observations. Hostname and IPv4 match the protected hosts file |
| `artifactSha256 migrationsSha256 workerSha256 authoritySha256 unitSha256` | SHA-256 of release JAR, ordered raw SQL manifest, worker JAR, authority zipapp, and installed unit. Manifest is `bf9718ac5796f2450aab562ba46dc8d471de55b0bdf99dd003d976e08295e72c` |
| `trustSha256 leafSha256 referenceSha256` | SHA-256 of truststore, observed DER leaf, and exact kit `reference.json`. The reference uses the accepted independently replayed checkpoints, including full table and trigger definitions under the exact definer |
| `javaHome javaSha256 runnerUid runnerGid lockIdentity` | JDK canonical path and tree digest, dedicated numeric UID/GID, and stable lock device:inode from `stat -c '%d:%i' /var/lib/unimatelk-first-install/release.lock` |

Use the packaged functions to compute the reviewed live epoch and Java tree digest on Linux. Compare these observations independently before incorporating them into the plan.

```sh
env -i PATH=/usr/bin:/bin /usr/bin/python3 -IS - "$mysql_socket" "$mysql_datadir" "$java_home" <<'PY'
import os, sys
from pathlib import Path
sys.path.insert(0, "/opt/unimatelk-first-install/first-install.pyz")
from launch import connect_epoch, jdk_digest
pid, epoch = connect_epoch(Path(sys.argv[1]), Path(sys.argv[2]))
print("targetEpoch", epoch, "serverExecutable", os.readlink(f"/proc/{pid}/exe"))
print("javaSha256", jdk_digest(Path(sys.argv[3])))
PY
```

## 2. Qualify on isolated Linux before approving production

Use another initialized MySQL 8.4.13 instance with a distinct UUID, datadir, socket, port, certificates, and credentials. Never point a fixture at the production listener. Run the exact build, fixed service, pinned JDBC path, admission, and separate closure below. Isolate rehearsal custody and ports from the serving system. For rehearsal, `linuxQualification` binds the independently approved Linux test plan. For production, it binds the accepted results of that rehearsal, including the host capacity and emergency steps.

Prove positive and negative TLS, wrong identity, nonempty target, replay, concurrent invocation, deadline, suspend/resume, signal interruption with committed DDL, process/boot epoch drift, durable state, credential retirement and session drain. Check all 22 history rows, 27 application tables, nine trigger bodies and definers, zero-migration validation, exact retained and runtime grants, and runtime denials. Independently verify the production startup filter even when both profiles or forced Flyway settings are supplied. Reuse accepted trigger semantics and unchanged legacy transition tests. Test emergency access with primary access unavailable, and confirm it still works under the measured resource cap. If using Azure Serial Console, verify existing boot diagnostics, guest serial login and authorized access in advance. [Azure Serial Console requirements](https://learn.microsoft.com/en-us/azure/virtual-machines/linux/serial-console)

## 3. Back up, inspect, run, and close

Stop traffic, workers, schedulers, and other writers before final inspection. Keep this hold independent of the service and persistent across restart. Record the exact pre-install checkpoint and binary-log coordinates. Use the existing encrypted off-host store and the independently verified, already available GPG recipient. An example logical backup command follows. Use a root-only, protected local shell with a verified private DBA socket and known tool paths.

```sh
set -euo pipefail
umask 077
mysqldump --no-defaults --no-login-paths --protocol=SOCKET --socket="$mysql_socket" \
  --user="$dba_user" --single-transaction --source-data=2 --no-tablespaces \
  --set-gtid-purged=OFF --skip-add-drop-table --column-statistics=0 --skip-dump-date \
  --databases "$approved_schema" | gpg --batch --encrypt --recipient "$verified_backup_key_fingerprint" \
  --output "$new_encrypted_archive"
sha256sum "$new_encrypted_archive"
# Verify the ciphertext hash against the independently retained digest and authenticate it first.
gpg --batch --decrypt "$verified_encrypted_archive" > /dev/null
# Keep the verified ciphertext under read-only custody for the isolated restore.
gpg --batch --decrypt "$verified_encrypted_archive" | \
  mysql --no-defaults --no-login-paths --protocol=SOCKET --socket="$distinct_restore_socket" \
    --user="$restore_dba_user" --skip-reconnect --binary-mode
```

Verify the restore on its distinct isolated identity before any production mutation. Record encrypted archive and restore digests, binlog coverage, and owner-approved retention/RPO/RTO. For the final recovery point, create the exact locked definer before import, reapply the reviewed table/column union and locked runtime privileges separately, and compare history, schema, trigger definitions and grants. Keep restore credentials distinct and protected. Use the [C4 recovery procedure](f04-c4-database-recovery.md) for precise closure and bounded binlog replay.

```sh
/usr/bin/python3 -IS /opt/unimatelk-first-install/first-install.pyz inspect
# Independent custodian installs admit.json only after verifying the evidence below.
# Type=exec reports startup once the process is executed. Wait for the service to finish.
systemctl start --wait unimatelk-first-install.service || exit 1
# The controller checks durable completion and process termination under
# release.lock before performing the live reconciliation.
/usr/bin/python3 -IS /opt/unimatelk-first-install/first-install.pyz reconcile || exit 1
# Independent custodian installs close.json only after verifying the evidence below.
/usr/bin/python3 -IS /opt/unimatelk-first-install/first-install.pyz close
```

Require `EMPTY_AND_FENCED` and compare the printed plan hash with the approved plan. The independent custodian installs protected `/var/lib/unimatelk-first-install-review/admit.json` with `formatVersion` 1, string `planSha256`, `observedAt`, `validUntil`, and string SHA-256 references `ownerDecision`, `emptyVerification`, `recovery`, and `linuxQualification`. Manually authenticate the provenance and contents and retain the supporting records outside common restore scope. The admission receipt is fresh for at most ten minutes and covers the plan deadline. The authority rechecks the independently scoped live fence and emptiness before creating a history table or issuing credentials.

| End target | Temporary rights and boundary |
|---|---|
| 3 | Table CREATE for the ten V1 tables, users alteration and index creation, and FK references |
| 20260303.01 | Table ALTER/CREATE/INSERT for touched reports, profiles, and users, with the reports index scope |
| 20260304.01 | Users ALTER/CREATE/INSERT and SELECT/UPDATE on the two legacy reset columns |
| 20261210.01 | Exact chat receipt, profile, user, request, and identity scopes for V20260305–V20261210.01 |
| 20261210.04 | **SUPER window 1** only for .02–.04, with table-specific TRIGGER on the four subjects, DDL, foreign-key rights, and staff-trigger user columns |
| 20261210.05 | Email-change table CREATE and users REFERENCES. Confirm SUPER absent |
| 20261210.06 | **SUPER window 2** only for .06, with users TRIGGER and exact terminal DDL and FK rights |
| 20261211.01 | Users ALTER/CREATE/INSERT and table UPDATE for the new-column backfill. Reassert the retained six column updates |
| 20261213.04 | Exact late SEC-02 table CREATE, REFERENCES and audit ALTER rights |
| 20261213.04 again | Flyway validate only. Expected zero migrations and identical ten-field history |

Migration phases also use history SELECT, INSERT and UPDATE on `installed_rank` only. This lock grant is required by the pinned Flyway history write as well as the pre-DDL check. Each fresh password is valid only during its bounded phase. The DBA supervisor checks the exact grants, locks and rotates the password, discards old passwords, drains the bound sessions, revokes SUPER, and verifies scoped grants before advancing. It retains the [exact definer table/column grants](f04-c2-trigger-matrix.md) and applies the locked runtime **C3-R01 + SEC-02B/C/D/E** union from the accepted SQL.

Before issuing SQL that changes the database, the authority durably publishes one `claim.json` under `release.lock` with the exact admitted plan and its systemd invocation ID. The stop hook takes the same lock and verifies ownership before it accesses the database or writes terminal evidence. A rejected start leaves any existing attempt intact.

The owning stop hook records `completion.json` after systemd reports a normal zero exit and the hook verifies the enrolled database, writer fence, retired credential and retained grants. The record binds `CLOSURE_PENDING` to the consumed plan, invocation ID and exact `result.json` digest. Repeated delivery of the same successful status preserves the existing completion. Reconciliation and closure require the completion record, an inactive or unloaded service, an empty or removed service cgroup, and zero processes under the dedicated runner UID. The controller checks process termination before and after live reconciliation. [systemd stop-hook status](https://www.freedesktop.org/software/systemd/man/latest/systemd.exec.html) · [cgroup v2 process tracking](https://docs.kernel.org/admin-guide/cgroup-v2.html)

Require `VERIFIED_CLOSURE_PENDING` and its result hash before preparing the closure receipt. Independently verify the phase boundaries and retirement evidence, final schema/history, all nine definers, runtime grant union, locked-account denial, and zero sessions, pending metadata locks, transactions and prepared XA. Qualify runtime positive and negative statements in rehearsal while writers remain fenced. Back up and independently restore the initialized checkpoint before closure. The independent custodian installs protected `close.json` with `formatVersion` 1, string `resultSha256`, `observedAt`, `validUntil`, and SHA-256 references `reconciliation`, `loginDenial`, and `restoredBackup`. Preserve the claim with its invocation ID, result, completion and any uncertainty record in independent custody. Only `CLOSED` qualifies the DB installation. Keep runtime locked until separate serving approval.

## 4. Contain failure

Any failure, timeout, interruption, orphaned work or target change consumes the attempt once claimed. Do not rerun, use Flyway repair, change the marker, or infer server completion from JVM exit. Maintain ingress and writer fencing and preserve the exact phase records and database/binlog evidence. MySQL can commit DDL before history is written. [MySQL implicit commits](https://dev.mysql.com/doc/refman/8.4/en/implicit-commit.html)

An owning stop hook records uncertainty and attempts credential retirement when the execution or completion evidence is uncertain. A repeat of an owning failure may retry retirement. If the hook cannot prove claim ownership, or the claim is missing despite evidence of a prior attempt, preserve the state files and journal and use independent emergency containment. A failed owning hook or an `uncertain.json` record requires independent recovery review.

A later rejected start can leave the unit in systemd's failed state. Preserve the journal and confirm that the refusal belongs to a different invocation from the completed claim. If the independent reviewer confirms the original completion is intact, uncertainty is absent, and the unit has no live processes, clear the later failure with `systemctl reset-failed unimatelk-first-install.service` and run `reconcile` on the original attempt. Keep the writer fence in place. [systemctl unit state](https://www.freedesktop.org/software/systemd/man/255/systemctl.html#reset-failed%20%5BPATTERN%E2%80%A6%5D)

Stop the service with `systemctl stop unimatelk-first-install.service` if needed. Inspect the stop-hook journal and independently confirm containment. For an unresolved attempt with a valid frozen claim, after confirming the unit and worker have stopped, the DBA can run `/usr/bin/python3 -IS /opt/unimatelk-first-install/first-install.pyz retire` under the same lock. If the command fails, the claim is missing or inconsistent, or the epoch changed, the emergency alternate verifies the live host, socket, process and UUID against independent enrollment evidence. Lock the exact account, rotate its password while locked and expired, discard the secondary password, then verify and terminate only corroborated sessions. Revoke SUPER after confirming those sessions drained. Escalate to the separately approved ingress fence or server stop when safe SQL containment is unavailable. Keep the hold at reboot. Verify zero live server work and preserve all nine definers and any already-required retained grants. A failed attempt has no automatic cleanup of application DDL. Restore to a distinct isolated target first and request a new owner and independent decision for any re-enrollment.

After accepted closure remove transfer copies, temporary rehearsal resources and secrets under approved custody. Retain hashes, phase state, approvals, backup and restore evidence, and the lock and claim off the database failure domain. Never reuse or delete the slot to enable another attempt.

## 5. Prepare external prerequisites in parallel

Use an existing domain and approved free ACME issuance and renewal. Serve the built frontend and Spring on one HTTPS origin through Nginx. Restrict private staging to the approved allowlist. Keep Spring private, proxy WebSocket and SockJS correctly, enforce protected uploads, and match the [frontend route and security headers](../../frontend/vite.config.ts) without logging secret-bearing query strings. Register the exact Google HTTPS callback `/login/oauth2/code/google`, prepare test users and publishing status, and verify existing SMTP on authenticated port 587 with mandatory STARTTLS and actual delivery. Confirm existing off-host backup custody, WebAuthn RP ID/origin and two working authenticators for first admin. [ACME challenges](https://letsencrypt.org/docs/challenge-types/) · [Google OAuth](https://developers.google.com/identity/protocols/oauth2/web-server) · [Azure SMTP](https://learn.microsoft.com/en-us/troubleshoot/azure/virtual-network/troubleshoot-outbound-smtp-connectivity)

Build and hash the serving artifacts off-VM. Use the same approved application JAR and the pinned frontend lockfile. Transfer this separate payload through the approved private app-VM route and verify hashes again before installation.

```sh
mkdir -p "$release_out/serving"
cp "$release_out/kit/release.jar" "$release_out/serving/unimatelk.jar"
(cd frontend && npm ci --offline && npm run build -- --outDir "$release_out/serving/welcome")
(cd "$release_out/serving" && find . -type f -print | LC_ALL=C sort | while IFS= read -r path; do
  shasum -a 256 "$path"
done) > "$release_out/SERVING.SHA256SUMS"
scp -o StrictHostKeyChecking=yes -r "$release_out/serving" "$release_out/SERVING.SHA256SUMS" "$approved_app_transfer/"
# On the app VM, compare to the independent digest list from the build.
(cd serving && sha256sum -c ../SERVING.SHA256SUMS)
```

Install the serving JAR and static assets under the reviewed app service and Nginx roots. Use a dedicated app user, a protected environment/secret source for `DB_USERNAME` and `DB_PASSWORD`, `SPRING_PROFILES_ACTIVE=prod` and `SERVER_ADDRESS=127.0.0.1`. Set `DB_URL` to the enrolled private DNS hostname, port and schema with `sslMode=VERIFY_IDENTITY`, `trustCertificateKeyStoreUrl` for the dedicated app-side PKCS12 CA store, `trustCertificateKeyStoreType=PKCS12`, its integrity password, and `fallbackToSystemTrustStore=false`. Set `app.identity.base-url` and WebAuthn origin/RP ID from the exact HTTPS origin. Provision notice and re-enrollment keys, approved SMTP and OAuth secrets, and a protected persistent `APP_UPLOADS_DIR` before startup. Keep the initial staff allowlist empty and verify `nginx -t` and private health after separately authorized startup.

Separately approve the [one-time identity cutover](../api/auth-b-rollout.md) on the verified empty legacy population. Start `prod` in enforcing mode with TLS-verified runtime-only database credentials, protected secrets and production startup Flyway exclusion. Qualify private staging with synthetic users, including identity and recovery, Google, notices, staff MFA and audit, account closure, chat/media authorization, rollback to a compatible enforcing build or maintenance, restart and resource headroom. Review the staging evidence and obtain explicit public-launch authorization before opening public access.
