# F04-C4 database migration recovery runbook

This procedure governs recovery decisions for the UniMateLK migration chain. C4 qualifies disposable MySQL 8.4.13 ARM64, Flyway 11.14.1 and Connector/J 26.10.0 with ROW binary logging and `log_bin_trust_function_creators=OFF`. Production provider capabilities and operating commitments require separate approval. Public launch remains **HOLD**.

## 1. Establish control and freeze writers

1. The incident owner opens a record with the last approved release, migration target, symptoms, observed UTC time, scope and named decision-maker. The authorized DBA owns server access and recovery actions. The migration operator only runs the approved C1 package. A second authorized reviewer verifies the diagnosis, recovery point, action and final evidence before resumption.
2. Enter maintenance, remove traffic, pause queues and scheduled jobs, and stop runtime instances, migrations and other writers. Verify their MySQL sessions are drained on the identified server. The DBA controls any session termination after verifying the exact session and process. Keep writers stopped during inspection, restoration, elevation and validation.
3. Record the expected endpoint, server UUID, version, datadir, schema, `CURRENT_USER()`, `CURRENT_ROLE()`, binary-log settings and recovery principal. Compare the observed process, PID, socket and listener to the approved target. A different UUID, schema, port, account, or unsupported server is a stop.
4. Preserve both failed and last-successful evidence. Include the deployed artifact and candidate hashes, expected ordered migration checksums, runner stdout/stderr, actual SQL/SQLSTATE if available, the attempt marker, history, schema, triggers, rows, grants and current binlog position. Retain the failed instance or its protected snapshot until the incident owner authorizes retirement.

The combined migration and trigger-definer account, restricted runtime account and controlled DBA/recovery identity remain separate security boundaries. The DBA can delegate the qualified .02 operation to a synthetic recovery operator with exact table rights. Apply [C1 runner controls](f04-c1-migration-runner.md), the [C2 privilege lifecycle](f04-c2-grant-lifecycle.md) and the [C3-R01 runtime grants](f04-c3-runtime-grants.md).

## 2. Diagnose read-only

The DBA observation session uses a protected client option file and the independently inspected socket. Confirm that it belongs to the intended process before opening it. The following queries inspect the C4 fixture. An authorized operator must first substitute and verify the incident schema and exact account identities.

```sql
SELECT @@server_uuid, @@version, @@datadir, @@port,
       @@log_bin, @@binlog_format, @@log_bin_trust_function_creators,
       CURRENT_USER(), CURRENT_ROLE();
SELECT ID, USER, HOST, DB, COMMAND, STATE
  FROM information_schema.PROCESSLIST ORDER BY ID;
SHOW BINARY LOG STATUS;
SELECT installed_rank, version, description, type, script, checksum,
       installed_by, installed_on, execution_time, success
  FROM unimatelk_c3_disposable.flyway_schema_history ORDER BY installed_rank;
SELECT TABLE_NAME, TABLE_TYPE
  FROM information_schema.TABLES
  WHERE TABLE_SCHEMA = 'unimatelk_c3_disposable' ORDER BY TABLE_NAME;
SELECT TABLE_NAME, CONSTRAINT_NAME, COLUMN_NAME, REFERENCED_TABLE_NAME, REFERENCED_COLUMN_NAME
  FROM information_schema.KEY_COLUMN_USAGE
  WHERE TABLE_SCHEMA = 'unimatelk_c3_disposable' AND REFERENCED_TABLE_NAME IS NOT NULL
  ORDER BY TABLE_NAME, CONSTRAINT_NAME, ORDINAL_POSITION;
SELECT TRIGGER_NAME, DEFINER, EVENT_OBJECT_TABLE, ACTION_TIMING, EVENT_MANIPULATION,
       ACTION_ORDER, SQL_MODE, ACTION_STATEMENT
  FROM information_schema.TRIGGERS
  WHERE TRIGGER_SCHEMA = 'unimatelk_c3_disposable' ORDER BY TRIGGER_NAME;
SHOW GRANTS FOR 'f04c3_migrator'@'127.0.0.1';
SHOW GRANTS FOR 'f04c3_runtime'@'127.0.0.1';
```

If history is absent, first verify the table inventory and capture that fact. Inspect `SHOW CREATE TABLE` for each involved table and foreign-key target. Capture keyed rows in a consistent read-only transaction where supported. Retain the canonical JSON with exact identifiers, sorted rows and a SHA-256 digest. Redact secrets at the projection boundary. Keep the same projection and ordering for every subsequent comparison.

Inspect the task-owned marker beside the datadir under `.flyway-<server-uuid>-<schema>.in-progress`. Record its mode, content, hash and the precise version marked as starting. Confirm the owning runner has stopped before any authorized relocation. Retain the marker while diagnosis, repair and restore are in progress. A marker remains relevant after a failed run even if history has no failed row.

Use the [C2 phase verifier](../../scripts/db/f04_c2_verify.py) at a recognized checkpoint. Pass the verified socket, datadir, UUID, port, schema, migrator and every elevated connection ID applicable to that phase. It compares SQL checksums, history, triggers, grants and session state. At a partial checkpoint, preserve its nonzero diagnostic and compare the captured state to the recovery decision below.

## 3. Select exactly the recovery action the evidence supports

| Observed state | Recovery decision | Stop condition |
|---|---|---|
| **1. Failure before application DDL** | Compare the schema and history to the expected prior state. A new empty Flyway history table may be expected at bootstrap. Identify and resolve the exact cause, such as the history lock privilege, then run C1 once from the verified current version. | Unexpected objects, unexpected history, or an unexplained failure. |
| **2. Failed migration with committed DDL** | Inventory all committed objects, incoming keys, triggers, affected rows and failed history. Use the .02 surgery only if every recorded condition matches. Restore a verified checkpoint for other rehearsed states. | Any deviation from the exact surgical signature. |
| **3. Committed DDL with no history row** | Preserve the marker and prior history. Recover using the qualified restore path and compare the entire previous checkpoint. | Existing DDL plus absent history is an uncertain state. Stop ordinary migration execution and manual history insertion. |
| **4. Failed Flyway row** | Reconcile the schema and rows to the last successful checkpoint first. If the row remains and exact repair was authorized, qualify the single failed-row removal as below. A full restore already returns history to its backup point. | Successful-row checksum drift, missing sources, extra failed rows, a baseline entry or unrelated changes. |
| **5. Failed or incomplete restoration** | Keep maintenance active. Check archive byte integrity, target identity, import exit, schema and data, exact history, accounts, grants, lock state and trigger metadata. Obtain and verify another recovery point if needed. | Any import, comparison, validation, session or privilege check fails. Preserve the marker and keep writers stopped. |
| **6. Unexpected state** | Stop, preserve evidence and request separate owner and DBA authorization. | Uncertified rollback, unverified partial cleanup, unknown replay scope or any need to change an accepted component. |

MySQL DDL can cause implicit commits. Flyway repair operates on its schema history and can also realign checksums if run against mismatched inputs. It cannot undo committed application objects. [MySQL implicit commits](https://dev.mysql.com/doc/refman/8.4/en/implicit-commit.html) · [Flyway repair behavior](https://documentation.red-gate.com/flyway/reference/commands/repair)

## 4. Rehearsed cases

### A. V20261210_02 at the barrier trigger

**Preconditions.** Recorded MySQL error `1419` and SQLSTATE `HY000` on `CREATE TRIGGER auth_identity_cutover_once`. Exact C2 version `20261210.01` with 12 successful rows, then one failed .02 with its expected checksum. The retained marker identifies the attempt. The only schema changes are the empty `auth_legacy_recovery_barrier` table and the single incoming `auth_migration_baseline.fk_baseline_recovery_barrier` from `account_id` to `account_id`. Its outgoing `fk_legacy_barrier_account` references `users.id`. Verify the exact qualified `SHOW CREATE TABLE` output for both tables, unchanged application rows, and absence of the failed trigger. Verify the recovery backup hash and DBA/owner surgery authorization.

**Mutating operation, narrowly authorized disposable procedure.** Resolve and verify every target again immediately before execution. Use the scoped recovery operator with ALTER, CREATE and INSERT on the baseline table and DROP on the barrier table. Use SELECT and DELETE on `flyway_schema_history` for the separately approved, single repair. The DBA provisions and revokes these privileges.

```sql
ALTER TABLE unimatelk_c3_disposable.auth_migration_baseline
  DROP FOREIGN KEY fk_baseline_recovery_barrier;
DROP TABLE unimatelk_c3_disposable.auth_legacy_recovery_barrier;
```

Compare the schema and data to the last successful checkpoint while the failed history row is still present. If they match, run Flyway **11.14.1** repair with the exact original migration locations and naming, under the separately recorded authorization. Capture numeric exit and repair actions. Require exactly one removed failed entry and zero aligned or marked-deleted entries. Compare every prior successful history field and checksum. Revoke the operator grants, preserve the marker in the incident evidence, and authorize its removal from the runner path only after the full comparison passes. Run unchanged C1 at `20261210.01` through the accepted C2 window to `20261210.04`. There is no surgical cleanup authorization for a nonempty barrier, different incoming key, unexpected trigger or unrelated drift.

### B. V20261210_06 after committed terminal-account DDL

**Preconditions.** At `20261210.05` there are 16 successes. The rehearsed fault was `1419/HY000` on `CREATE TRIGGER auth_users_terminal_update`. The committed changes include `users.deleted_at` and terminal fields, `chat_rooms.history_blocked`, `auth_mail_admission.closure_epoch` and the new `auth_reenrollment_hold` table. The terminal trigger is absent and one failed .06 exists. C1 must reject the retained marker.

**Mutating operation.** Restore the separately approved, rehashed `20261210.05` checkpoint using the procedure below. Compare the exact pre-.06 schema, data, successful history and all eight prior triggers. After comparison and recorded marker retirement, run `.06` in C2 window 2. Verify the ninth trigger, drain captured sessions, independently verify revocation through a fresh connection, and lock the definer at ACC-C. Continue with the approved availability upgrade when authorized. Retain the original account and chat row comparisons. There is no generic reverse-DDL path for this case.

### C. V20261211_01 before the final availability constraint

**Preconditions.** ACC-C `20261210.06` has 17 successful rows. The rehearsal used a held metadata lock on the actual final ALTER and returned `1205/40001`. Verify the committed `roommate_seeking` column and first check, absence of `ck_users_deleted_roommate_seeking`, and completed backfill. Verify the failed .01 row and C1 refusal on failed history. The isolated F04-B-style fault adapter used unchanged migration SQL. An ordinary C1 failure after starting would also require marker inspection.

**Mutating operation.** Restore the rehashed ACC-C point, verify all 17 successful rows and the exact pre-upgrade schema and data, and re-establish the locked definer checkpoint. Use the documented C2 availability procedure without SUPER. Verify the final check, active and restricted defaults, the deleted account value of zero, preserved account and credential versions, and matching relationship, chat, report and moderation rows. Require a final C1 validation and no-op.

### D. V20261210_05 with DDL and no history row

**Preconditions.** The previous checkpoint is `20261210.04` with 15 successes and eight triggers. The rehearsal captured actual committed `auth_email_change_intent` DDL and a statement-level history INSERT denial `1142/42000`, with no new history row. The runner recorded and retained its attempt marker. Verify exact prior history and unchanged unrelated data.

**Mutating operation.** Restore the rehashed previous checkpoint. Confirm the email-intent table is absent, all prior history and trigger definitions match, and the retained marker still blocks C1. Preserve and retire the marker only after the approved recovery comparison. Run unchanged `.05` without SUPER, verify its one new successful row and the email-intent DDL, and proceed only under the normal C2 gate. There is no repair operation in this path.

## 5. Create, verify and restore a recovery point

1. **Backup preconditions.** All writers remain stopped. Verify the exact database, repeatable InnoDB snapshot and binlog coverage. Record the approved application artifact, migration history, server UUID, schema objects, exact definer and runtime grant inventories, lock state, keyed row snapshots and transaction-boundary binlog coordinates. Export account metadata and approved grants separately. Keep password hashes and credentials out of shared artifacts.
2. **Capture and hash.** On the qualified version, the synthetic logical backup used `mysqldump --single-transaction --source-data=2 --no-tablespaces --set-gtid-purged=OFF --skip-add-drop-table --column-statistics=0 --skip-dump-date --databases <verified-schema>` with the verified socket and protected options. With writers paused, reconcile the embedded coordinate with the before and after server coordinates. Store the original bytes, size and SHA-256 in controlled storage. Independently rehash the exact bytes before import and record the result.
3. **Restore mutates the target.** Use a separately initialized, isolated verified target wherever possible. Verify its distinct UUID, private socket and expected empty schema. Confirm approval for any replacement and preserve the failed copy first. Establish the exact locked definer identity before importing its objects through the DBA session. Use a distinct target secret. Import the verified backup without a force/continue flag, recording numeric exit. Apply the exact approved table and column privileges separately. An import with missing grants is an incomplete restore. Keep runtime locked out until the whole checkpoint is verified.
4. **Validate before replay or migration.** Compare `SHOW CREATE TABLE`, constraints, all trigger definitions and definers, history ranks, versions, success flags and original checksums, account and chat data, lock state, and exact runtime privileges. Verify no remaining migration sessions, temporary global SUPER, schema-level TRIGGER, broad or inherited privileges. Test that the locked definer cannot log in and the runtime cannot read history, run migration SQL or delete users. The runtime must retain the approved read-receipt delete.
5. **Binary-log replay mutates the target.** Verify the log file belongs to the recorded source UUID and the start and stop byte positions bracket complete transactions. In a separate read step, decode the interval with `mysqlbinlog --start-position=<inclusive> --stop-position=<exclusive> --base64-output=DECODE-ROWS -vv <verified-log-file>` and inspect every change and commit. Generate and hash the executable stream from the same interval without the decode-only option. Use the separately verified recovery socket for application. Stop on missing logs, a partial transaction, an unexpected schema, account change or row event. Record stream digest, import exit, and the exact resulting snapshot. The C4 rehearsal replayed one authorized synthetic transaction and proved a later sentinel transaction was excluded. [MySQL binary-log point-in-time recovery](https://dev.mysql.com/doc/refman/8.4/en/point-in-time-recovery.html)

## 6. Resume service only after independent sign-off

1. Require evidence that the expected source or recovery endpoint was reproduced: stable account IDs, credential and row versions, bindings, identity controls, case and moderation rows, relationship purpose, availability, archived chats, membership, messages and receipts. Compare keyed rows and check expected state changes explicitly.
2. Verify C1 final validation and a zero-migration rerun. Where C2 authorizes an unlock for validation, confine it to the exact history read, record sessions, revoke the privilege, verify closure and relock the definer. An unexpected grant, failed revoke, history mismatch or unretired marker stops progression.
3. Verify all nine trigger bodies and their operational evidence. Start the serving process with the runtime identity only and Flyway disabled. Verify TLS, actual runtime connections, migration-endpoint isolation and applicable smoke tests. Preserve output and numeric exit. The incident owner and DBA approve resuming writers only after the independent reviewer can reproduce the comparisons.
4. Record the chosen recovery point, duration observed, skipped tests and residual risk. Production backup retention, recovery time objective, recovery point objective, provider restore/replay APIs, replica promotion, audit retention, staffing and deployment gates are outstanding decisions. The disposable timings provide rehearsal evidence for this fixture.

F04-D and production-provider qualification require separate authorization.
