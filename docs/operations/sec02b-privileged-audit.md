# UNI-SEC-02-B privileged audit

The database records privileged actions independently of case notes and account lifecycle data. Public launch remains on hold. Production identities, audit readers, retention activation, and provider qualification require separate owner approval.

## Event contract

`privileged_audit_event` stores a random event ID, a server-generated correlation ID, UTC database time, actor classification and stable ID, target type and ID, optional affected account ID, action, outcome, transition states, and reason code. It has no foreign keys to personal data or cascading deletion paths. `SYSTEM` is the application system actor and has no numeric ID. `STAFF` uses the stable account ID. `OPERATOR` uses a stable numeric identity from the approved operator roster. The roster is maintained independently of the application and must identify the person who executed the change. Failed unauthenticated or non-staff attempts are recorded by the system without attribution to a staff ID.

| Event | Record |
|---|---|
| `ACCOUNT_ROLE_CHANGE`, `ACCOUNT_STATUS_CHANGE` | Staff and account IDs, prior and resulting states. Repeated unchanged settings use `NO_CHANGE`. Restrictions and restorations through report resolution share the report's correlation ID. |
| `AUTOMATED_RESTRICTION` | System actor, affected account, `ACTIVE` to `TEMP_BLOCKED`, and `REPORT_THRESHOLD`. Both report routes share this behavior. |
| `REPORT_RESOLVE`, `MODERATION_DECISION` | Staff, report or case ID, affected account, and an allowlisted decision of `NO_ACTION`, `TEMP_BLOCK`, `BAN`, or `UNBLOCK`. One committed resolution can record the report, case, and account transition. A rejected competing resolution produces no successful transition. Separate reports for the same account can each resolve. The current open case is selected under the account lock and updated only while it is open. When the earlier report already finalized that case, a later report follows the existing new-case path and records no previous case state. |
| `HOLD_PLACE`, `HOLD_RELEASE` | Staff, case, and affected account. One event covers all identifier rows changed for a hold operation. |
| `USER_LIST_READ`, `USER_DETAIL_READ`, `REPORT_LIST_READ`, `CASE_LIST_READ` | One `DISCLOSURE_INITIATED` event per successful GET or HEAD operation. List events identify the collection. Detail reads carry the target account. Filters and list contents stay out of the event. |
| `PROFILE_EXCEPTION_READ`, `USER_SUMMARY_EXCEPTION_READ`, `PROFILE_MEDIA_EXCEPTION_READ` | Staff and affected account when the response relies on the staff exception. Ordinary self and peer access, chat media, and profile media authorized by the ordinary peer policy generate zero audit rows. Media records only the decision to initiate the response, including headers on a HEAD request. Client receipt cannot be inferred from this event. A missing reference, unavailable file, or other failure after the staff-specific media gate uses the same bounded denial recorder. |
| `STAFF_APPROVAL_GRANT`, `STAFF_APPROVAL_REVOKE` | Authorized operator, affected staff account, and change outcome. Use the maintenance procedure below. |
| `DENIED`, `FAILED` outcomes | Known administration routes, including their supported HEAD requests, and errors after the staff-specific profile media gate. Record a fixed failure classification and ID when available. The application bounds this best-effort path to 30 attempts per minute and one concurrent writer per process. An untrusted caller cannot create unbounded failure writes or supply a correlation ID. |
| Reserved staff lifecycle codes | The schema reserves MFA enrollment, authenticator removal, recovery, staff session revocation, and offboarding codes for SEC-02-C. |

The schema and writer use fixed codes and IDs. Passwords or hashes, authentication secrets, WebAuthn assertions and challenges, tokens, session identifiers, mailbox addresses, report narratives, case notes, IP addresses, media names and bytes, messages, search terms, and request bodies are excluded. Audit persistence errors emit a fixed warning with action and server correlation. Database diagnostics and submitted values stay out of the warning and the 503 response.

## Transactions and failure handling

Mutation events use the same write transaction as the domain change. A required insert failure returns 503 and rolls back the state change. The existing account revocation listener is after-commit, so a rolled-back transition does not revoke sessions. Automated restriction and report-driven account changes use the current locked status and credential version in the same guarded update. Report writes lock accounts before report and case rows. Normal requests use READ COMMITTED to avoid case-index gap locks when unrelated accounts open cases. The current-state writes also work within an enclosing REPEATABLE READ transaction. A sensitive read commits its audit event before returning to the response writer. Availability failures prevent disclosure. Login and ordinary student reads do not depend on audit writes.

The administration-route failure writer runs after the request transaction has finished and uses an independent bounded transaction. It records the authentication, access, input, missing-object, conflict, or server-failure category. A required audit-store failure produces a sanitized warning and suppresses a repeat insert on that request. Under saturation, outcome attempts can be omitted by design. Successful privileged changes and disclosure initiation always require the durable insert.

The user directory applies filters in the database and pages by stable ID. It defaults to 20 rows and accepts sizes from 1 through 100. Page requests each record one event regardless of the number of rows disclosed.

## Migration and grants

Use the [F04 one-shot migration runner](f04-c1-migration-runner.md) for `20261211.01` to `20261213.01`. Verify all 18 preceding checksums and all nine original trigger definers. During the DBA-controlled migration window, the combined principal needs CREATE on the new table and SELECT and INSERT on Flyway history, plus UPDATE on its `installed_rank` column. Run a zero-migration validation with the scoped rights and revoke the temporary grants before relocking. The audit migration creates one InnoDB table and needs no trigger or global privilege.

Apply the [column-scoped runtime delta](../../scripts/db/sec02b-audit-runtime-grant.sql) after migration and alongside the exact existing F04 grants. The database sets the timestamp. The runtime can append using the named columns. Verify runtime denials for SELECT, UPDATE, DELETE, TRUNCATE, ALTER, CREATE, privilege grants, and a caller-supplied timestamp. Audit review remains read-only for the owner-designated operator. An application credential with INSERT can append a false event. Historical rows are protected from runtime mutation by the database grants.

On a failed or interrupted migration, freeze writers and follow [F04 recovery](f04-c4-database-recovery.md). Review the marker, exact history, audit table definition and contents, and grant inventory. A created table with absent or failed history is an uncertain state. Retain evidence and restore the verified pre-change checkpoint or obtain authorization for an exact forward reconciliation. Preserve any committed audit records before restoring a checkpoint after application traffic has run. Keep a restored schema offline until it passes history, definer, grants, and application checks.

## Operator approval and revocation

Use the existing [drained staff approval procedure](../api/auth-b-rollout.md#cutover-and-rollback). Authenticate to the existing authorized DBA/identity-operations path and verify the target database and named operator ID. Reconcile the identical config and database approval sets before serving traffic. Keep application sessions drained for the entire change. An insert or delete on `auth_staff_approval` advances versions and clears old recovery material through the accepted triggers.

Use a single transaction for each operation. Lock the affected user by stable ID, check the expected approval state, and execute an ordinary insert for grant or a delete for revoke. In the same connection, immediately append the corresponding audit event from that statement's affected-row count. The following illustrates the grant using bound or verified numeric input. For revoke, substitute `DELETE FROM auth_staff_approval WHERE account_id = @staff_id` and `STAFF_APPROVAL_REVOKE`.

~~~sql
SET @operation = UUID_TO_BIN(UUID());
START TRANSACTION;
SELECT id FROM users WHERE id = @staff_id FOR UPDATE;
-- Verify one expected account and the current approval state before proceeding.
INSERT INTO auth_staff_approval (account_id) VALUES (@staff_id);
INSERT INTO privileged_audit_event
    (event_id, correlation_id, actor_kind, actor_id, target_kind, target_id, action, outcome)
SELECT UUID_TO_BIN(UUID()), @operation, 'OPERATOR', @operator_id,
       'ACCOUNT', @staff_id, 'STAFF_APPROVAL_GRANT', 'SUCCESS'
WHERE ROW_COUNT() = 1;
SELECT ROW_COUNT(), BIN_TO_UUID(@operation);
~~~

Commit only after the audit insert succeeds and the final SELECT reports exactly one inserted event. Roll back on any unexpected state, affected-row count, or SQL failure. A batch client must abort on error and must not use a continue-on-error option. Verify the version and approval result from an independent read path. Record the correlation ID, affected stable ID, authenticated operator identity, and the verified configuration reconciliation in the maintenance evidence. For a security-relevant denied or failed operation, the authorized operator can record a separate fixed-code event after rollback when the audit store is available.

## Retention and review

The approved retention interval is **365 days**. Purging requires separate DBA authorization and no automatic purge is configured. Before an authorized purge, verify the target, compute and record one fixed UTC cutoff, confirm backup and restore obligations, check applicable holds, and count the exact eligible rows. Delete bounded chronological batches through the approved DBA path using that cutoff. Verify affected counts and record the identity, cutoff and outcome in maintenance evidence. Audit reads and evidence exports are limited to the approved reader and follow the same retention and access controls.

Production decisions still pending include the operator roster, named audit readers, activation date for retention, deployment topology, production WebAuthn configuration for the later batch, and provider backup/restore and replica qualification.
