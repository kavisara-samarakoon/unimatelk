# F04-C2 trigger privilege matrix

All nine migrations omit an explicit DEFINER. The qualified fixture records f04c2_migrator@127.0.0.1 for all nine. The window-only enforcement fixture used a separate disposable account. Production's exact user@host remains Outstanding. The DBA verifies existing definers against SHOW CREATE TRIGGER and preserves the actual identity.

The table below lists the SQL reads and writes of the trigger body, including references to OLD and NEW subject columns. The application or operator issues the activating statement using its own permissions. Every row requires TRIGGER on the subject at activation. The combined SELECT and UPDATE column grants are below. None of the bodies assigns a NEW column. [MySQL trigger privilege rules](https://dev.mysql.com/doc/refman/8.4/en/create-trigger.html)

| Trigger and migration | Subject and event | Body reads by table and column | Body writes | Retained rights and deliberately omitted grants |
|---|---|---|---|---|
| auth_identity_cutover_once, .02 | auth_identity_cutover, BEFORE UPDATE | auth_identity_cutover.enforcement_at (OLD, NEW) | None | Subject TRIGGER and SELECT on enforcement_at. Trigger execution needs no UPDATE or DELETE on cutover. |
| auth_staff_approval_insert, .03 | auth_staff_approval, AFTER INSERT | auth_staff_approval.account_id (NEW). users.id, credential_version, account_row_version | users.credential_version, account_row_version, reset_token, reset_token_expires_at, reset_token_digest, reset_digest_expires_at | Subject TRIGGER and SELECT, users SELECT and exact UPDATE columns. No INSERT/DELETE on subject or table-wide users UPDATE. |
| auth_staff_approval_delete, .03 | auth_staff_approval, AFTER DELETE | auth_staff_approval.account_id (OLD). users.id, credential_version, account_row_version | Same six users columns | Same retained rights as staff insert. The invoking operator holds the approved DELETE for the approval row. |
| auth_staff_approval_immutable, .03 | auth_staff_approval, BEFORE UPDATE | auth_staff_approval.account_id (OLD, NEW) | None | Subject TRIGGER and SELECT on account_id. No definer UPDATE on approval rows. |
| auth_legacy_grant_clearance, .04 | auth_legacy_recovery_barrier, BEFORE INSERT | auth_legacy_recovery_barrier.account_id and cleared_at (NEW). auth_identity_cutover.id and enforcement_at. users.id, reset_token, reset_token_expires_at, reset_token_digest, reset_digest_expires_at | None | Subject TRIGGER and the listed SELECT columns. users FOR SHARE is a locking read. No LOCK TABLES or definer INSERT on the barrier. |
| auth_legacy_baseline_capture, .04 | auth_migration_baseline, BEFORE INSERT | auth_migration_baseline.account_id, email, baseline_version, captured_at and completed_at (NEW). auth_legacy_recovery_barrier.account_id and cleared_at. users.id, sign_in_email, credential_version, identity_hold, email_verified_at, auth_provider, role, status, reset_token, reset_token_expires_at, reset_token_digest, reset_digest_expires_at | None | Subject TRIGGER and listed SELECT columns. users FOR SHARE needs SELECT. No definer INSERT or UPDATE on baselines. |
| auth_legacy_baseline_immutable, .04 | auth_migration_baseline, BEFORE UPDATE | auth_migration_baseline.account_id, email, baseline_version, captured_at, provenance_reference and completed_at (OLD, NEW as used) | None | Subject TRIGGER plus listed SELECT columns. Completion is a caller update. |
| auth_identity_cutover_keep_marker, .04 | auth_identity_cutover, BEFORE DELETE | None | None | Subject TRIGGER. It always rejects deletion, independent of other cutover SELECT grants. |
| auth_users_terminal_update, .06 | users, BEFORE UPDATE | users.status, deleted_at, id, credential_version and account_row_version (OLD, NEW) | None | Subject TRIGGER and SELECT on five columns. This trigger also runs on users updates caused by staff approval triggers. It requires no definer UPDATE beyond what those staff triggers already need. |

The combined permanent grants below are the observed exact effective grants on the locked fixture, apart from the implicit USAGE entry. Trigger permission and the column grants apply to the exact schema and table. The verifier rejects additional grants, alternate hosts, roles and proxy paths. Global SUPER, schema-wide TRIGGER and schema-wide SELECT are temporary migration permissions where shown in the runbook. None remain in the locked state. [MySQL trigger privileges](https://dev.mysql.com/doc/refman/8.4/en/create-trigger.html) · [MySQL locking reads](https://dev.mysql.com/doc/refman/8.4/en/innodb-locking-reads.html)

~~~sql
GRANT TRIGGER, SELECT (id, enforcement_at) ON unimatelk_c2_disposable.auth_identity_cutover
  TO 'f04c2_migrator'@'127.0.0.1';
GRANT TRIGGER, SELECT (account_id) ON unimatelk_c2_disposable.auth_staff_approval
  TO 'f04c2_migrator'@'127.0.0.1';
GRANT TRIGGER, SELECT (account_id, cleared_at) ON unimatelk_c2_disposable.auth_legacy_recovery_barrier
  TO 'f04c2_migrator'@'127.0.0.1';
GRANT TRIGGER, SELECT (account_id, email, baseline_version, captured_at, provenance_reference, completed_at)
  ON unimatelk_c2_disposable.auth_migration_baseline TO 'f04c2_migrator'@'127.0.0.1';
GRANT TRIGGER, SELECT (id, sign_in_email, credential_version, account_row_version, reset_token,
  reset_token_expires_at, reset_token_digest, reset_digest_expires_at, identity_hold, email_verified_at,
  auth_provider, role, status, deleted_at) ON unimatelk_c2_disposable.users TO 'f04c2_migrator'@'127.0.0.1';
GRANT UPDATE (credential_version, account_row_version, reset_token, reset_token_expires_at,
  reset_token_digest, reset_digest_expires_at) ON unimatelk_c2_disposable.users TO 'f04c2_migrator'@'127.0.0.1';
~~~

## Migration and definer privilege summary

| Phase | Migration principal effective rights | Reason |
|---|---|---|
| Fresh bootstrap to V3 | Exact database CREATE, ALTER, INSERT, INDEX, REFERENCES, SELECT. Add UPDATE (installed_rank) on the history table only after it exists and is empty. | Table and index creation, alterations, metadata reads, foreign keys, Flyway history insert and locking read. |
| V3 to identity foundation | Initial rights plus temporary UPDATE on users.reset_token and reset_token_expires_at. | Plaintext recovery fields cleared by the historical SQL. Revoke both after this phase. |
| First trigger window | Initial rights and the history-column grant, table TRIGGER on existing subjects, the six permanent users UPDATE column grants, temporary schema TRIGGER and global SUPER. | Subject scopes and trigger creation under the qualified binary-log policy. New .02/.03 subjects get table TRIGGER before schema TRIGGER is revoked. |
| .05 | Initial rights, history-column grant, four retained table TRIGGER grants and the six permanent users UPDATE columns. | Email-change intent table DDL. SUPER and schema TRIGGER have already been removed. |
| Second trigger window | Initial rights, history-column grant, all five table TRIGGER grants, the six permanent users UPDATE columns and temporary global SUPER. | Terminal trigger creation under the qualified policy. Verify no elevation afterwards. |
| Locked ACC-C and ACC-D | Exact union of retained table and column grants above, login locked. | Definer execution for all nine triggers. |
| ACC-C upgrade | Retained grants and temporary exact users ALTER, CREATE, INSERT, UPDATE, plus exact history SELECT, INSERT, UPDATE (installed_rank). Temporary history SELECT only during validation after other privileges are removed. | One immutable version creates the availability column before updating it. There is no schema-wide elevation. |

The application role follows the existing F04-B table-scoped DML inventory. That includes DELETE on chat_message_reads for closure and excludes direct DELETE on users, schema DDL, privilege management, history access, and protected control writes outside the existing matrix. C2 does not broaden the matrix. The operator identity for authorized identity work stays separate. The disposable trigger rejection tests used controlled write attempts under an independent synthetic operator. Production operator permissions need their own approval.

