# F04-C2 least-privilege grant lifecycle proposal

**Historical C1 proposal.** See the [implemented C2 DBA lifecycle](f04-c2-grant-lifecycle.md) for the disposable procedure. Provider-specific qualification is outstanding.

The proposal uses the F04-B disposable results and the C1 runner. The DBA provisions and revokes access outside both the serving application and the runner. Keep separate principals for migration/trigger definition, runtime, and approved recovery or identity operations. Give the migration and runtime paths separate credentials and use independently verified TLS and network boundaries on the actual provider.

## Bootstrap and migration windows

1. Record the target vendor build, server identity, binary-log settings, exact schema and expected history, account identities including their MySQL host parts, and every effective direct and role-derived grant. Pin Flyway 11.14.1, Connector/J 26.10.0, and the released migration checksums. Use an explicitly pre-created schema. Require ROW logging with the trust flag off.
2. Provide the migration principal with CREATE, ALTER, INSERT, INDEX, REFERENCES, and SELECT on the exact schema. Scope UPDATE on users to the migration phases requiring it. For a fresh install, use C1's history bootstrap boundary. Verify the empty Flyway history and absence of application objects before granting UPDATE (installed_rank) on that one table. Verify the locking read using the actual principal. A committed V1 with empty history is a recovery case and needs separate approval.
3. Run through 20261210.01 without SUPER. For .02–.04, grant table TRIGGER where the subject exists. Use a time-bounded schema TRIGGER grant for .03, which creates its subject and triggers together. Before removing schema TRIGGER, grant the required permanent table TRIGGER permissions on the newly created tables. With a fresh session, grant only the DBA-approved window of global SUPER for trigger creation when target policy and the exact server build require it. Run the immutable versions in order. Close and verify all elevated sessions, revoke, and reconnect without SUPER. Run .05 without elevation.
4. Open the second window for .06 with TRIGGER on users, then revoke and verify again. Apply 20261211.01 without SUPER. When starting from a verified ACC-C checkpoint, the availability migration should need no SUPER window. Verify final history, checksums and all nine trigger definitions.

## Definers and runtime

The original scripts use the creating account as definer. Preserve the exact user@host account and lock its login after migration. Keep table TRIGGER on each of the five subject tables and retain the following column privileges.

| Table | SELECT columns |
|---|---|
| auth_identity_cutover | id, enforcement_at |
| auth_staff_approval | account_id |
| auth_legacy_recovery_barrier | account_id, cleared_at |
| auth_migration_baseline | account_id, email, baseline_version, captured_at, provenance_reference, completed_at |
| users | id, sign_in_email, credential_version, account_row_version, reset_token, reset_token_expires_at, reset_token_digest, reset_digest_expires_at, identity_hold, email_verified_at, auth_provider, role, status, deleted_at |

Retain UPDATE on users.credential_version, account_row_version, reset_token, reset_token_expires_at, reset_token_digest, and reset_digest_expires_at for the staff approval triggers. Verify all nine triggers under normal writers after removing temporary grants. Preserve the definer identity and lock state on restores and promotion targets.

Treat F04-B's runtime matrix as the tested input to C3. Give table-scoped DML, including DELETE on chat_message_reads for account closure. Withhold direct DELETE on users, Flyway history, schema and trigger DDL, global privileges, and writes to protected control data outside the approved application paths. Keep the application startup path on its runtime credential and the one-shot command on its separate migration credential.

## Audit, revocation and failure

Record the approval, artifact digest, target and account identities, exact grants, timestamps, issuing DBA, connection IDs, migration outcome, and pre/post history and trigger inventory. Verify after revocation with a new session and confirm all formerly elevated sessions are closed. MySQL static global privileges can remain effective for sessions that were already connected.

If revocation or session termination cannot be proved, keep the application in maintenance and stop subsequent migration phases. Remove the runner's connection access, retain the exact grants, active sessions, history and migration evidence, and escalate to the DBA. Verify the privilege is absent after corrective action and independently check trigger execution before allowing writers. Recovery authority and any Flyway repair are separate approvals.

The production provider, exact patch, supported elevation mechanism, replica promotion behavior, definer lifecycle, and point-in-time recovery are outstanding. Rehearse them on the same provider configuration before permitting production access. Where the provider cannot supply the required execution path under the verified settings, keep F04 open and bring the provider's supported design back for approval.

[MySQL 8.4 trigger privileges](https://dev.mysql.com/doc/refman/8.4/en/create-trigger.html) · [Privilege changes](https://dev.mysql.com/doc/refman/8.4/en/privilege-changes.html) · [Definer account security](https://dev.mysql.com/doc/refman/8.4/en/stored-objects-security.html)

