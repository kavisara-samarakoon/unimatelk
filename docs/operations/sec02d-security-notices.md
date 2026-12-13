# Security email notices

Password changes, successful resets, sign-out-all, sign-in email initiation and completion, permanent closure, restriction and restoration, and in-app staff authenticator and role changes emit transactional notices to verified destinations. An initiation notice goes to the current mailbox. Completion goes to the previous mailbox and sends a minimal receipt to the replacement mailbox. Proof links continue on their original path. Resending the proof link creates no second initiation notice.

The outbox stores an event hash per domain transition and recipient slot. It stores no raw proof or recovery token, message body, moderation narrative or provider error. Closure preserves the encrypted completion destination while removing the mailbox from the account. Actions performed outside the application stay within the existing audited operator procedure. In-app staff authenticator registration, removal and role changes create email notices.

## Activation and keys

Apply the one-shot migration `20261213.02` to `20261213.03`. Grant the migration principal temporary CREATE on `security_notice_outbox` and SELECT, INSERT and UPDATE of `installed_rank` on Flyway history. Validate the same target with zero migrations. Revoke temporary privileges and relock the principal. Apply [the column-scoped runtime delta](../../scripts/db/sec02d-notice-runtime-grants.sql).

Enable `app.security-notice.enabled=true` on an enforcing application. Supply `app.security-notice.active-key` and `app.security-notice.keys` through secret configuration. The latter is a comma-separated list of `version:base64` entries for 32-byte keys. Missing or invalid encryption settings prevent startup when enabled. Keep retiring key versions available through the 24-hour ciphertext window. Leave activation off until SMTP and keys are approved. The preexisting direct email-change completion path applies while the outbox is disabled.

The worker uses the enforcing identity SMTP transport with mandatory STARTTLS and hostname verification. One scheduled worker per process claims one row per transaction with `SKIP LOCKED`. It commits the submission boundary before sending. An unstarted expired claim can be reclaimed. A submitted attempt without a definitive reply becomes uncertain and receives no automatic retry. Confirmed temporary failures can retry after one, five and thirty minutes, with at most four attempts. Permanent refusals are terminal. Acceptance records the SMTP server response. Inbox delivery remains unverified.

## Retention and recovery

Terminal processing erases the encrypted destination and key version. Worker maintenance erases expired ciphertext on the first pass after the 24-hour deadline. A DBA must cover prolonged runtime outages or activation changes with the same deadline. At the approved 30-day horizon, authorized operations may purge terminal delivery metadata by `completed_at` in bounded batches. The runtime cannot purge rows. Operational purge activation and production provider qualification remain pending.

Use the [F04 recovery procedure](f04-c4-database-recovery.md) for interrupted DDL. Preserve submission states and deadlines during recovery. Reconcile submission activity since the backup before running workers against a restored outbox. Qualification uses a local STARTTLS sink and synthetic recipients.
