# F04-C2 DBA grant lifecycle

C2 uses the packaged [C1 runner](f04-c1-migration-runner.md) and a [read-only phase verifier](../../scripts/db/f04_c2_verify.py). The DBA issues each SQL operation and decides whether to advance. The verifier emits a JSON snapshot and exits nonzero when the account, grants, sessions, schema, trigger metadata, or migration history differ. The runner prints each verified connection ID for the DBA to reconcile. Main application startup continues to use the separate runtime datasource.

These instructions cover the qualified disposable Oracle MySQL 8.4.13 ARM64 configuration with ROW binary logging and trust off. Production stays in HOLD pending separate authorization and provider qualification. The [trigger matrix](f04-c2-trigger-matrix.md) and [future-definer decision](f04-c2-definer-adr.md) describe the retained rights and identity options.

## Start with a verified target

1. Pause serving traffic, background jobs, and other schema writers. Give one DBA control of the fixture and one authorized operator control of the runner. Keep the audit socket private, confirm its owning process and datadir, and check the port is bound only to 127.0.0.1. Capture MySQL version and vendor, server UUID, port, datadir, exact database, SQL mode, binary-log settings, and the artifact and candidate-manifest SHA-256.
2. Confirm the exact migrator and definer account, separate application and identity-operations accounts, and active role state. The scripts omit a DEFINER clause, so the authenticated migration account becomes the definer. Preserve its exact account including the MySQL host. Use TLS for the TCP clients. The read-only audit command uses the private Unix socket, requires visibility into other sessions through direct PROCESS, and reads account metadata, role/proxy assignments, grant inventory, history, and trigger metadata. Keep all credential files private.
3. Pre-create the named database. In the commands below, examples use unimatelk_c2_disposable and f04c2_migrator@127.0.0.1. Substitute the separately verified fixture values. For MySQL's default schema grant behavior, escape underscores in schema-level GRANT and REVOKE names. Verify the effective grant rendering on both sides of every change. The verifier deliberately expects the exact qualified grants and rejects inherited, mandatory, or proxy roles.

Run the verifier after each named phase. Save its JSON output before advancing and supply every connection ID from that elevated window to the drain and revoke checks.

~~~sh
python3 -B scripts/db/f04_c2_verify.py "$PHASE" \
  --mysql "$MYSQL_BIN" --defaults-file "$DBA_CLIENT_FILE" \
  --socket "$MYSQL_SOCKET" --datadir "$MYSQL_DATADIR" \
  --port "$MYSQL_PORT" --server-uuid "$MYSQL_SERVER_UUID" \
  --schema "$MIGRATION_SCHEMA" --user "$MIGRATION_USERNAME" \
  --closed-id "$CAPTURED_CONNECTION_ID"
~~~

Omit the last option before there are captured IDs. Repeat it for each known ID. The client option file has a single client section containing only user and password. The gate sees a snapshot, so exclusive DBA control and paused writers must hold between it and the next operation. A failed gate leaves the fixture and audit evidence available for investigation.

## Fresh-install checkpoints

| Step | DBA action and verification | C1 invocation |
|---|---|---|
| Bootstrap | Apply the initial schema grant. Run bootstrap and require no application objects. A first C1 invocation without the column grant may create the empty history table and safely stop with 1142. Verify the table, zero rows, and absence of application objects before granting UPDATE (installed_rank). Run history-ready. | empty → 1 |
| Legacy reset | Run v3-ready after V1. After V3 has added the reset columns, grant UPDATE only on reset_token and reset_token_expires_at and run foundation-ready. Revoke these two grants at .01. | 1 → 3, then 3 → 20261210.01 |
| Window 1 | Add table TRIGGER on auth_identity_cutover and auth_migration_baseline and install the six permanent users UPDATE column grants for the staff triggers. Run window1-closed, then apply schema TRIGGER and temporary SUPER. Run window1-open. After migration install table TRIGGER on auth_staff_approval and auth_legacy_recovery_barrier before removing schema TRIGGER. Drain, run window1-drained, revoke SUPER and schema TRIGGER, reconnect and confirm SUPER is absent, then run window1-revoked. Independently exercise the eight installed trigger operations before moving on. | 20261210.01 → 20261210.04 |
| Email change | Keep SUPER absent. After .05, grant table TRIGGER on users and run window2-closed. | 20261210.04 → 20261210.05 |
| Window 2 | Apply temporary SUPER and run window2-open. Drain, run window2-drained, revoke SUPER, reconnect and confirm it is absent, then run window2-revoked. Independently verify terminal trigger behavior. | 20261210.05 → 20261210.06 |
| ACC-C checkpoint | Install permanent column grants from the matrix, and remove initial schema grants and the history-column grant. Lock login and run acc-c-locked. Record all nine trigger definitions and definer, and verify activation. | — |
| Availability | Use the same locked-ACC-C upgrade procedure below. | 20261210.06 → 20261211.01 |

The exact bootstrap and window SQL is shown below with qualified disposable identifiers. Treat an existing application table with empty history as partial DDL and stop under C1. Preserve objects and history for the approved recovery operator.

~~~sql
GRANT CREATE, ALTER, INSERT, INDEX, REFERENCES, SELECT
  ON `unimatelk\_c2\_disposable`.* TO 'f04c2_migrator'@'127.0.0.1';
GRANT UPDATE (installed_rank) ON unimatelk_c2_disposable.flyway_schema_history TO 'f04c2_migrator'@'127.0.0.1';
GRANT UPDATE (reset_token, reset_token_expires_at) ON unimatelk_c2_disposable.users TO 'f04c2_migrator'@'127.0.0.1';
REVOKE UPDATE (reset_token, reset_token_expires_at) ON unimatelk_c2_disposable.users FROM 'f04c2_migrator'@'127.0.0.1';

GRANT TRIGGER ON unimatelk_c2_disposable.auth_identity_cutover TO 'f04c2_migrator'@'127.0.0.1';
GRANT TRIGGER ON unimatelk_c2_disposable.auth_migration_baseline TO 'f04c2_migrator'@'127.0.0.1';
GRANT UPDATE (credential_version, account_row_version, reset_token, reset_token_expires_at,
              reset_token_digest, reset_digest_expires_at) ON unimatelk_c2_disposable.users TO 'f04c2_migrator'@'127.0.0.1';
GRANT TRIGGER ON `unimatelk\_c2\_disposable`.* TO 'f04c2_migrator'@'127.0.0.1';
GRANT SUPER ON *.* TO 'f04c2_migrator'@'127.0.0.1';
-- .02 through .04 run here
GRANT TRIGGER ON unimatelk_c2_disposable.auth_staff_approval TO 'f04c2_migrator'@'127.0.0.1';
GRANT TRIGGER ON unimatelk_c2_disposable.auth_legacy_recovery_barrier TO 'f04c2_migrator'@'127.0.0.1';
-- Verify session closure before each revocation
REVOKE SUPER ON *.* FROM 'f04c2_migrator'@'127.0.0.1';
REVOKE TRIGGER ON `unimatelk\_c2\_disposable`.* FROM 'f04c2_migrator'@'127.0.0.1';

-- .05 runs without SUPER
GRANT TRIGGER ON unimatelk_c2_disposable.users TO 'f04c2_migrator'@'127.0.0.1';
GRANT SUPER ON *.* TO 'f04c2_migrator'@'127.0.0.1';
-- .06 runs here, then close the elevated sessions
REVOKE SUPER ON *.* FROM 'f04c2_migrator'@'127.0.0.1';
-- Install the permanent column grants from the trigger matrix before removing broad rights
REVOKE CREATE, ALTER, INSERT, INDEX, REFERENCES, SELECT
  ON `unimatelk\_c2\_disposable`.* FROM 'f04c2_migrator'@'127.0.0.1';
REVOKE UPDATE (installed_rank) ON unimatelk_c2_disposable.flyway_schema_history FROM 'f04c2_migrator'@'127.0.0.1';
ALTER USER 'f04c2_migrator'@'127.0.0.1' ACCOUNT LOCK;
~~~

## Upgrade from a locked ACC-C checkpoint

Verify acc-c-locked and all 17 history rows. With writers still stopped, unlock the same account and grant ALTER, CREATE, and INSERT on users for ALTER TABLE, temporary UPDATE on that table for the backfill, and SELECT, INSERT and UPDATE (installed_rank) on history. Keep schema-wide migration privileges and SUPER absent. MySQL column grants require the column to exist, and the single immutable availability script creates roommate_seeking and backfills it in one migration. Table UPDATE is limited to this one phase and exact table.

~~~sql
ALTER USER 'f04c2_migrator'@'127.0.0.1' ACCOUNT UNLOCK;
GRANT ALTER, CREATE, INSERT, UPDATE ON unimatelk_c2_disposable.users TO 'f04c2_migrator'@'127.0.0.1';
GRANT SELECT, INSERT, UPDATE (installed_rank) ON unimatelk_c2_disposable.flyway_schema_history TO 'f04c2_migrator'@'127.0.0.1';
-- Run availability-ready, then 20261210.06 -> 20261211.01 with C1.
REVOKE ALTER, CREATE, INSERT, UPDATE ON unimatelk_c2_disposable.users FROM 'f04c2_migrator'@'127.0.0.1';
GRANT UPDATE (credential_version, account_row_version, reset_token, reset_token_expires_at,
              reset_token_digest, reset_digest_expires_at) ON unimatelk_c2_disposable.users TO 'f04c2_migrator'@'127.0.0.1';
REVOKE INSERT, UPDATE (installed_rank) ON unimatelk_c2_disposable.flyway_schema_history FROM 'f04c2_migrator'@'127.0.0.1';
-- Run validate-latest, then 20261211.01 -> 20261211.01 with C1. Require zero migrations.
REVOKE SELECT ON unimatelk_c2_disposable.flyway_schema_history FROM 'f04c2_migrator'@'127.0.0.1';
-- Run pre-lock and require no open migration sessions.
ALTER USER 'f04c2_migrator'@'127.0.0.1' ACCOUNT LOCK;
-- Run locked. Confirm login denial and test trigger effects from separate application and operator sessions.
~~~

Reassert the six qualified column writes after table UPDATE is revoked and verify the exact final grant inventory. Retain neither schema-wide rights nor Flyway access on the locked definer. The runtime DML matrix, including DELETE on chat_message_reads and the absence of DELETE on users, remains the F04-B input to C3.

## Close and prove each elevation window

Record the issuing DBA, account, grants and timestamps, current and target migration versions, C1 connection IDs, and pre/post history and trigger inventory. Match all captured IDs against the verified server and list every session for the migration username, including concurrent sessions from other connection pools. Close the known runner sessions normally. An orphan may be terminated only by the DBA, after verifying the ID, user and client endpoint against the very same instance and recording the termination. A reused ID or uncertain identity stops the procedure.

Require zero open sessions before REVOKE. Then verify every captured ID is absent, SHOW GRANTS has no SUPER or unexpected path, and a fresh connection returns the exact CURRENT_USER() and the expected grants. Close that connection and confirm it drains too. Test trigger effects under independent fixture writers. Static global privileges can remain effective for already open sessions, so a successful REVOKE or FLUSH PRIVILEGES is insufficient evidence. [MySQL privilege changes](https://dev.mysql.com/doc/refman/8.4/en/privilege-changes.html)

If provisioning fails, a session remains open, or revocation cannot be verified, stop before the next migration, maintain the writer hold, preserve the exception, grants, connection list, history and trigger state, and escalate to the named DBA. Restart only from a verified phase after independent approval. Neither the runner nor the verifier repairs the history or changes account state.

## Backup and provider boundary

Back up schema, data, and history, and export the exact definer identity, lock, TLS policy and grants separately through the DBA. A schema-only dump includes the trigger definitions but does not recreate user accounts. On an approved restore target, create the exact account identity, restore the SQL, apply its exact grants and lock state, and verify activation before allowing writers. Preserve the identity on promotion targets. [MySQL stored-object control](https://dev.mysql.com/doc/refman/8.4/en/stored-objects-security.html)

For production, separately verify distribution and patch, permitted elevation and global privilege constraints, TLS and network isolation, definer creation and locking, replica login and promotion, restore and point-in-time recovery, and provider audit visibility. The disposable policy verifier deliberately recognizes only the qualified local configuration. Production elevation or a different definer strategy requires a separately approved decision.

