# F04-C3 runtime DBA runbook

This procedure covers the disposable Oracle MySQL 8.4.13 ARM64 qualification. The exact runtime account is `'f04c3_runtime'@'127.0.0.1'` and the exact schema is `unimatelk_c3_disposable`. The combined migration and trigger-definer account is `'f04c3_migrator'@'127.0.0.1'`. The DBA used `'root'@'localhost'` through the private socket. The exercise also used an independently credentialed synthetic identity operator for authorized staff approvals. The owner approved the f04c3 accounts as disposable equivalents of the C2 security roles. Production identities require separate qualification.

## Provision and verify

1. Verify the disposable instance version, UUID, task-owned datadir, private socket and TCP listener at `127.0.0.1`. Confirm the exact schema and the final 18-row C2 migration checkpoint. Follow the [C2 DBA lifecycle](f04-c2-grant-lifecycle.md) for migration and definer privileges.
2. Use the DBA session to create `'f04c3_runtime'@'127.0.0.1'` with a unique secret delivered through the private provisioning channel and enforce `REQUIRE SSL`. Use a protected client option file or secret injection supported by the environment. Keep secrets out of shell arguments, logs, code and evidence. Give the application only its runtime JDBC URL, username and password. Keep the C1 runner password file and the DBA socket credentials separate.
3. Apply [the exact disposable grants](../../scripts/db/f04-c3-runtime-grants.sql). Each statement targets the named schema and the exact user and host. A fresh account starts with implicit global `USAGE`.
4. Compare `SHOW GRANTS FOR 'f04c3_runtime'@'127.0.0.1'` with the reference. Check `mysql.user` for alternate host entries, `mysql.role_edges`, `mysql.default_roles`, `mysql.proxies_priv`, and `@@GLOBAL.mandatory_roles`. Require zero indirect privilege paths. From a new TLS connection, verify `CURRENT_USER()`, `CURRENT_ROLE()`, the session TLS cipher, and the exact schema.
5. Hold application traffic until verification completes. Check normal and production-profile startup, restart, and the [workflow and privilege matrix](f04-c3-runtime-sql-inventory.md). Run denial tests only on a disposable schema for which those probes are authorized. Capture the SQL, MySQL error number and an independent before-and-after state comparison.

## Adopt C3 from the verified F04-B grant set

Hold application traffic and confirm all runtime connections have drained. Confirm the exact F04-B grants before this lifecycle. Apply both revocation blocks below, then apply the reference grants. Revoking broad grants and applying column grants are separate MySQL operations. Keep the writer hold in effect until the final inventory and application checks pass.

```sql
REVOKE UPDATE ON unimatelk_c3_disposable.auth_email_change_intent FROM 'f04c3_runtime'@'127.0.0.1';
REVOKE UPDATE ON unimatelk_c3_disposable.chat_rooms FROM 'f04c3_runtime'@'127.0.0.1';
REVOKE UPDATE ON unimatelk_c3_disposable.match_requests FROM 'f04c3_runtime'@'127.0.0.1';
REVOKE UPDATE ON unimatelk_c3_disposable.moderation_cases FROM 'f04c3_runtime'@'127.0.0.1';
REVOKE UPDATE ON unimatelk_c3_disposable.preferences FROM 'f04c3_runtime'@'127.0.0.1';
REVOKE UPDATE ON unimatelk_c3_disposable.profiles FROM 'f04c3_runtime'@'127.0.0.1';
REVOKE UPDATE ON unimatelk_c3_disposable.reports FROM 'f04c3_runtime'@'127.0.0.1';
REVOKE INSERT, UPDATE ON unimatelk_c3_disposable.users FROM 'f04c3_runtime'@'127.0.0.1';
```

## Adopt R01 from the verified C3 grant set

For an exact C3 baseline, perform only this block, then apply the reference grants. The users INSERT already has its final column scope. Drain runtime sessions before starting and verify the final inventory and application checks before resuming traffic.

```sql
REVOKE INSERT ON unimatelk_c3_disposable.auth_email_change_intent FROM 'f04c3_runtime'@'127.0.0.1';
REVOKE INSERT ON unimatelk_c3_disposable.auth_migration_proof FROM 'f04c3_runtime'@'127.0.0.1';
REVOKE INSERT ON unimatelk_c3_disposable.auth_reenrollment_hold FROM 'f04c3_runtime'@'127.0.0.1';
REVOKE INSERT ON unimatelk_c3_disposable.auth_verification_address FROM 'f04c3_runtime'@'127.0.0.1';
REVOKE INSERT ON unimatelk_c3_disposable.auth_verification_challenge FROM 'f04c3_runtime'@'127.0.0.1';
REVOKE INSERT ON unimatelk_c3_disposable.auth_verification_family FROM 'f04c3_runtime'@'127.0.0.1';
REVOKE INSERT ON unimatelk_c3_disposable.blocks FROM 'f04c3_runtime'@'127.0.0.1';
REVOKE INSERT ON unimatelk_c3_disposable.chat_members FROM 'f04c3_runtime'@'127.0.0.1';
REVOKE INSERT ON unimatelk_c3_disposable.chat_message_reads FROM 'f04c3_runtime'@'127.0.0.1';
REVOKE INSERT ON unimatelk_c3_disposable.chat_rooms FROM 'f04c3_runtime'@'127.0.0.1';
REVOKE INSERT ON unimatelk_c3_disposable.match_requests FROM 'f04c3_runtime'@'127.0.0.1';
REVOKE INSERT ON unimatelk_c3_disposable.messages FROM 'f04c3_runtime'@'127.0.0.1';
REVOKE INSERT ON unimatelk_c3_disposable.moderation_cases FROM 'f04c3_runtime'@'127.0.0.1';
REVOKE INSERT ON unimatelk_c3_disposable.preferences FROM 'f04c3_runtime'@'127.0.0.1';
REVOKE INSERT ON unimatelk_c3_disposable.profiles FROM 'f04c3_runtime'@'127.0.0.1';
REVOKE INSERT ON unimatelk_c3_disposable.reports FROM 'f04c3_runtime'@'127.0.0.1';
```

If provisioning fails midway, keep traffic paused and the runtime account locked while the DBA reconciles direct grants and roles against the reference. Restart from the actual recorded grant inventory. Verify the exact final grants and current identity from a fresh TLS connection. Resume traffic after the qualified grant and application checks pass. A privilege denial during normal operation calls for the failed SQL, exact privilege scope and a focused regression before any grant change.

## Rotate or revoke runtime access

- **Routine rotation.** Provision a separately named replacement at the verified host with a unique secret and the same reviewed grants. Verify the replacement over TLS, cut over the application configuration, restart and verify its connections. Drain the retired account. Lock it and revoke its grants after the replacement passes the checks. Account creation, cutover and revocation are DBA-controlled.
- **Emergency revocation.** Pause traffic, lock the exact affected account, identify and terminate its remaining sessions on the verified instance, and revoke its privileges. Check that the account is locked, no session remains, and its roles, proxy paths and grants are empty apart from implicit `USAGE`. Where role assignments exist, revoke them separately and verify zero role and proxy paths. Retain the audit records.

```sql
ALTER USER 'f04c3_runtime'@'127.0.0.1' ACCOUNT LOCK;
REVOKE ALL PRIVILEGES, GRANT OPTION FROM 'f04c3_runtime'@'127.0.0.1';
```

C3 qualifies the named local fixture only. Production provider, patch, supported grant provisioning, TLS identity and network boundaries, rotation, backup and restore, replica promotion and DBA procedures require separate approval and qualification.
